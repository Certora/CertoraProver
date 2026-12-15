/*
 *     The Certora Prover
 *     Copyright (C) 2025  Certora Ltd.
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, version 3 of the License.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package decompiler

import analysis.CmdPointer
import analysis.Loop
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import tac.NBId
import tac.StartBlock
import tac.Tag
import utils.*
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACSymbol
import vc.data.asTACExpr
import java.math.BigInteger

class BmcUnrollTest {
    private val LOOP_COUNT = 10

    private fun guessUnrollConst(coreTACProgram: CoreTACProgram, loop: Loop, UNROLL_CONST: Int = 1): Int? {
        val bmcRunner = BMCRunner(UNROLL_CONST, coreTACProgram)
        return bmcRunner.guessUnrollConst(loop)?.safeAsInt()
    }
    @Test
    fun simpleMonotoneIncreasing() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 0)
         *                |
         *                V
         *        1. loopHeadBlock (condVar := monotoneVar < 10; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *          | ^      \
         *          | |       V
         *          | |      3. loopExitBlock (return)
         *          V |
         *   2. loopTailBlock (monotoneVar := monotoneVar + 1; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(
                TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
            )
        )
        val loopTailBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 2),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.Vec.Add(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                // JUMP to HeadBlock is added later
            )
        )
        val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Lt(monotoneVar.asSym(), TACSymbol.lift(LOOP_COUNT).asSym())),
                TACCmd.Simple.JumpiCmd(dst = loopTailBlock, cond = condVar, elseDst = loopExitBlock),
            )
        )
        patching.addBlock(
            StartBlock.copy(),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(0)),
                TACCmd.Simple.JumpCmd(loopHeadBlock),
            )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopTailBlock))
        Assertions.assertEquals(LOOP_COUNT, guessUnrollConst(coreTacProgram, loop))
    }

    @Test
    fun simpleMonotoneIncreasingSigned() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 0)
         *                |
         *                V
         *        1. loopHeadBlock (condVar := monotoneVar < 10; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *          | ^      \
         *          | |       V
         *          | |      3. loopExitBlock (return)
         *          V |
         *   2. loopTailBlock (monotoneVar := monotoneVar + 1; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 3),
                listOf(
                        TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
                )
        )
        val loopTailBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 2),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.Vec.Add(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                        // JUMP to HeadBlock is added later
                )
        )
        val loopHeadBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 1),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Slt(monotoneVar.asSym(), TACSymbol.lift(LOOP_COUNT).asSym())),
                        TACCmd.Simple.JumpiCmd(dst = loopTailBlock, cond = condVar, elseDst = loopExitBlock),
                )
        )
        patching.addBlock(
                StartBlock.copy(),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(0)),
                        TACCmd.Simple.JumpCmd(loopHeadBlock),
                )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopTailBlock))
        Assertions.assertEquals(LOOP_COUNT, guessUnrollConst(coreTacProgram, loop))
    }


    @Test
    fun simpleMonotoneIncreasingOppositeOrder() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 0)
         *                |
         *                V
         *        1. loopHeadBlock (condVar := monotoneVar < 10; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *          | ^      \
         *          | |       V
         *          | |      3. loopExitBlock (return)
         *          V |
         *   2. loopTailBlock (monotoneVar := 1 + monotoneVar; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 3),
                listOf(
                        TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
                )
        )
        val loopTailBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 2),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.Vec.Add(TACSymbol.lift(1).asSym(), monotoneVar.asSym())),
                        // JUMP to HeadBlock is added later
                )
        )
        val loopHeadBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 1),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Lt(monotoneVar.asSym(), TACSymbol.lift(LOOP_COUNT).asSym())),
                        TACCmd.Simple.JumpiCmd(dst = loopTailBlock, cond = condVar, elseDst = loopExitBlock),
                )
        )
        patching.addBlock(
                StartBlock.copy(),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(0)),
                        TACCmd.Simple.JumpCmd(loopHeadBlock),
                )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopTailBlock))
        Assertions.assertEquals(LOOP_COUNT, guessUnrollConst(coreTacProgram, loop))
    }


    @Test
    fun simpleMonotoneDecreasing() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 10)
         *                |
         *                V
         *        1. loopHeadBlock (condVar := monotoneVar > 0; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *          | ^      \
         *          | |       V
         *          | |      3. loopExitBlock (return)
         *          V |
         *   2. loopTailBlock (monotoneVar := monotoneVar - 1; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(
                TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
            )
        )
        val loopTailBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 2),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.BinOp.Sub(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                // JUMP to HeadBlock is added later
            )
        )
        val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Gt(monotoneVar.asSym(), TACSymbol.lift(0).asSym())),
                TACCmd.Simple.JumpiCmd(dst = loopTailBlock, cond = condVar, elseDst = loopExitBlock),
            )
        )
        patching.addBlock(
            StartBlock.copy(),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(LOOP_COUNT)),
                TACCmd.Simple.JumpCmd(loopHeadBlock),
            )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopTailBlock))
        Assertions.assertEquals(LOOP_COUNT, guessUnrollConst(coreTacProgram, loop))
    }

    @Test
    fun simpleMonotoneDecreasingSigned() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 10)
         *                |
         *                V
         *        1. loopHeadBlock (condVar := monotoneVar > 0; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *          | ^      \
         *          | |       V
         *          | |      3. loopExitBlock (return)
         *          V |
         *   2. loopTailBlock (monotoneVar := monotoneVar - 1; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 3),
                listOf(
                        TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
                )
        )
        val loopTailBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 2),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.BinOp.Sub(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                        // JUMP to HeadBlock is added later
                )
        )
        val loopHeadBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 1),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Sgt(monotoneVar.asSym(), TACSymbol.lift(0).asSym())),
                        TACCmd.Simple.JumpiCmd(dst = loopTailBlock, cond = condVar, elseDst = loopExitBlock),
                )
        )
        patching.addBlock(
                StartBlock.copy(),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(LOOP_COUNT)),
                        TACCmd.Simple.JumpCmd(loopHeadBlock),
                )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopTailBlock))
        Assertions.assertEquals(LOOP_COUNT, guessUnrollConst(coreTacProgram, loop))
    }


    @Test
    fun notMonotoneIncreasing() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 0)
         *                |
         *                V
         *      1. loopHeadBlock (condVar := monotoneVar < 10; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *       ^   |      \
         *      /    |       V
         *     /     |      3. loopExitBlock (return)
         *    |      V
         *    |  4. loopBodyBlock (monotoneVar := monotoneVar & 1; jumpto loopTailBlock)
         *    |     |
         *    |     V
         *   2. loopTailBlock (monotoneVar := monotoneVar + 1; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(
                TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
            )
        )
        val loopTailBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 2),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.Vec.Add(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                // JUMP to HeadBlock is added later
            )
        )
        val loopBodyBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 4),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.BinOp.BWAnd(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                TACCmd.Simple.JumpCmd(loopTailBlock),
            )
        )
        val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Lt(monotoneVar.asSym(), TACSymbol.lift(LOOP_COUNT).asSym())),
                TACCmd.Simple.JumpiCmd(dst = loopBodyBlock, cond = condVar, elseDst = loopExitBlock),
            )
        )
        patching.addBlock(
            StartBlock.copy(),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(0)),
                TACCmd.Simple.JumpCmd(loopHeadBlock),
            )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopBodyBlock, loopTailBlock))
        Assertions.assertEquals(null, guessUnrollConst(coreTacProgram, loop))
    }

    @Test
    fun notMonotoneDecreasing() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 10)
         *                |
         *                V
         *      1. loopHeadBlock (condVar := monotoneVar > 0; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *       ^   |      \
         *      /    |       V
         *     /     |      3. loopExitBlock (return)
         *    |      V
         *    |  4. loopBodyBlock (monotoneVar := monotoneVar | 1; jumpto loopTailBlock)
         *    |     |
         *    |     V
         *   2. loopTailBlock (monotoneVar := monotoneVar - 1; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(
                TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
            )
        )
        val loopTailBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 2),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.BinOp.Sub(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                // JUMP to HeadBlock is added later
            )
        )
        val loopBodyBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 4),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.BinOp.BWOr(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                TACCmd.Simple.JumpCmd(loopTailBlock),
            )
        )
        val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACExpr.BinOp.BWOr(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Gt(monotoneVar.asSym(), TACSymbol.lift(0).asSym())),
                TACCmd.Simple.JumpiCmd(dst = loopBodyBlock, cond = condVar, elseDst = loopExitBlock),
            )
        )
        patching.addBlock(
            StartBlock.copy(),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(LOOP_COUNT)),
                TACCmd.Simple.JumpCmd(loopHeadBlock),
            )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopBodyBlock, loopTailBlock))
        Assertions.assertEquals(null, guessUnrollConst(coreTacProgram, loop))
    }

    @Test
    fun advancedMonotoneIncreasing() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val monotoneVar2 = TACSymbol.Var("counter2", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, monotoneVar2, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 0)
         *                |
         *                V
         *      1. loopHeadBlock (condVar := monotoneVar < 10; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *       ^   |      \
         *      /    |       V
         *     /     |      3. loopExitBlock (return)
         *    |      V
         *    |  4. loopBodyBlock (monotonVar2 := monotoneVar + 1; jumpto loopTailBlock)
         *    |     |
         *    |     V
         *   2. loopTailBlock (monotoneVar := monotoneVar2; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(
                TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
            )
        )
        val loopTailBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 2),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, monotoneVar2),
                // JUMP to HeadBlock is added later
            )
        )
        val loopBodyBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 4),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar2, TACExpr.Vec.Add(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                TACCmd.Simple.JumpCmd(loopTailBlock),
            )
        )
        val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Lt(monotoneVar.asSym(), TACSymbol.lift(LOOP_COUNT).asSym())),
                TACCmd.Simple.JumpiCmd(dst = loopBodyBlock, cond = condVar, elseDst = loopExitBlock),
            )
        )
        patching.addBlock(
            StartBlock.copy(),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(0)),
                TACCmd.Simple.JumpCmd(loopHeadBlock),
            )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopBodyBlock, loopTailBlock))
        Assertions.assertEquals(LOOP_COUNT, guessUnrollConst(coreTacProgram, loop))
    }


    //for now we are not supporting loops where the update on the iterating variable is too
    // complicated : for instance for
    // (int y=0; y<CONST; y++)
    // ...
    // x = x+y
    // y = x
    // If we add the support, we should update the test.
    @Test
    fun tooAdvancedMonotoneIncreasing() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val monotoneVar2 = TACSymbol.Var("counter2", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, monotoneVar2, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 0)
         *                |
         *                V
         *      1. loopHeadBlock (condVar := monotoneVar < 10; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *       ^   |      \
         *      /    |       V
         *     /     |      3. loopExitBlock (return)
         *    |      V
         *    |  4. loopBodyBlock (monotoneVar2 := monotoneVar + monotoneVar2; jumpto loopTailBlock)
         *    |     |
         *    |     V
         *   2. loopTailBlock (monotoneVar := monotoneVar2; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 3),
                listOf(
                        TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
                )
        )
        val loopTailBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 2),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, monotoneVar2),
                        // JUMP to HeadBlock is added later
                )
        )
        val loopBodyBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 4),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar2, TACExpr.Vec.Add(monotoneVar.asSym(), monotoneVar2.asSym())),
                        TACCmd.Simple.JumpCmd(loopTailBlock),
                )
        )
        val loopHeadBlock = patching.addBlock(
                StartBlock.copy(origStartPc = 1),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Lt(monotoneVar.asSym(), TACSymbol.lift(LOOP_COUNT).asSym())),
                        TACCmd.Simple.JumpiCmd(dst = loopBodyBlock, cond = condVar, elseDst = loopExitBlock),
                )
        )
        patching.addBlock(
                StartBlock.copy(),
                listOf(
                        TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(0)),
                        TACCmd.Simple.JumpCmd(loopHeadBlock),
                )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopBodyBlock, loopTailBlock))
        Assertions.assertEquals(null, guessUnrollConst(coreTacProgram, loop))
    }


    @Test
    fun advancedMonotoneDecreasing() {
        var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
        var patching = coreTacProgram.toPatchingProgram()

        val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
        val monotoneVar2 = TACSymbol.Var("counter2", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        patching.addVarDecls(setOf(monotoneVar, monotoneVar2, condVar))

        /*
         * CFG:
         *        0. loopInitializerBlock (monotoneVar := 10)
         *                |
         *                V
         *      1. loopHeadBlock (condVar := monotoneVar > 1; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
         *       ^   |      \
         *      /    |       V
         *     /     |      3. loopExitBlock (return)
         *    |      V
         *    |  4. loopBodyBlock (monotoneVar2 := monotoneVar - 1; jumpto loopTailBlock)
         *    |     |
         *    |     V
         *   2. loopTailBlock (monotoneVar := monotoneVar2; jumpto loopHeadBlock)
         */
        val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(
                TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
            )
        )
        val loopTailBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 2),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, monotoneVar2),
                // JUMP to HeadBlock is added later
            )
        )
        val loopBodyBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 4),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar2, TACExpr.BinOp.Sub(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                TACCmd.Simple.JumpCmd(loopTailBlock),
            )
        )
        val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Gt(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                TACCmd.Simple.JumpiCmd(dst = loopBodyBlock, cond = condVar, elseDst = loopExitBlock),
            )
        )
        patching.addBlock(
            StartBlock.copy(),
            listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(LOOP_COUNT)),
                TACCmd.Simple.JumpCmd(loopHeadBlock),
            )
        )

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()

        // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
        patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopBodyBlock, loopTailBlock))
        Assertions.assertEquals(LOOP_COUNT - 1, guessUnrollConst(coreTacProgram, loop))
    }

//for now we are not supporting loops where the update on the iterating variable is too
// complicated : for instance for
// (int y=0; y>CONST; y++)
// ...
// x = y-x
// y = x
// If we add the support, we should update the test.
@Test
fun tooAdvancedMonotoneDecreasing() {
    var coreTacProgram = CoreTACProgram.empty("monotoneIncreasingProgram")
    var patching = coreTacProgram.toPatchingProgram()

    val monotoneVar = TACSymbol.Var("counter", Tag.Bit256)
    val monotoneVar2 = TACSymbol.Var("counter2", Tag.Bit256)
    val condVar = TACSymbol.Var("condition", Tag.Bool)
    patching.addVarDecls(setOf(monotoneVar, monotoneVar2, condVar))

    /*
     * CFG:
     *        0. loopInitializerBlock (monotoneVar := 10)
     *                |
     *                V
     *      1. loopHeadBlock (condVar := monotoneVar > 1; if condVar jumpto loopTailBlock else jumpto loopExitBlock)
     *       ^   |      \
     *      /    |       V
     *     /     |      3. loopExitBlock (return)
     *    |      V
     *    |  4. loopBodyBlock (monotoneVar2 := monotoneVar - 1; jumpto loopTailBlock)
     *    |     |
     *    |     V
     *   2. loopTailBlock (monotoneVar := monotoneVar2; jumpto loopHeadBlock)
     */
    val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(
                    TACCmd.Simple.ReturnSymCmd(TACSymbol.True),
            )
    )
    val loopTailBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 2),
            listOf(
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, monotoneVar2),
                    // JUMP to HeadBlock is added later
            )
    )
    val loopBodyBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 4),
            listOf(
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar2, TACExpr.BinOp.Sub(monotoneVar.asSym(), monotoneVar2.asSym())),
                    TACCmd.Simple.JumpCmd(loopTailBlock),
            )
    )
    val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            listOf(
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, TACExpr.BinRel.Gt(monotoneVar.asSym(), TACSymbol.lift(1).asSym())),
                    TACCmd.Simple.JumpiCmd(dst = loopBodyBlock, cond = condVar, elseDst = loopExitBlock),
            )
    )
    patching.addBlock(
            StartBlock.copy(),
            listOf(
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(monotoneVar, TACSymbol.lift(LOOP_COUNT)),
                    TACCmd.Simple.JumpCmd(loopHeadBlock),
            )
    )

    coreTacProgram = patching.toCode(coreTacProgram)
    patching = coreTacProgram.toPatchingProgram()

    // Need to add the backedge only after refreshing patching because patching can't add a JUMP command to a block that isn't in the "original" graph
    patching.insertAfter(CmdPointer(loopTailBlock, 0), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))

    coreTacProgram = patching.toCode(coreTacProgram)
    unrollAndValidateLoopSnippetConsistency(coreTacProgram)

    val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopBodyBlock, loopTailBlock))
    //we should not guess in such cases, it's too complicated and we go for soundness
    Assertions.assertEquals(null, guessUnrollConst(coreTacProgram, loop))
}

    /**
     * Builds a loop whose head ends in [jump], which picks between loopExitBlock and loopTailBlock:
     *
     *        0. ([init])
     *                |
     *                V
     *        1. loopHeadBlock ([head]; [jump])
     *          | ^      \
     *          | |       V
     *          | |      3. loopExitBlock (return)
     *          V |
     *   2. loopTailBlock ([tail]; jumpto loopHeadBlock)
     */
    private fun guessForHeadTestedLoop(
        init: List<TACCmd.Simple>,
        head: List<TACCmd.Simple>,
        jump: (exit: NBId, tail: NBId) -> TACCmd.Simple.JumpiCmd,
        tail: List<TACCmd.Simple>
    ): Int? {
        require(tail.isNotEmpty()) { "the back edge is inserted after the last command of the tail" }
        var coreTacProgram = CoreTACProgram.empty("headTestedLoop")
        var patching = coreTacProgram.toPatchingProgram()
        patching.addVarDecls((init + head + tail).flatMapToSet { it.getFreeVarsOfRhs() + listOfNotNull(it.getLhs()) })

        val loopExitBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 3),
            listOf(TACCmd.Simple.ReturnSymCmd(TACSymbol.True))
        )
        val loopTailBlock = patching.addBlock(StartBlock.copy(origStartPc = 2), tail)
        val loopHeadBlock = patching.addBlock(
            StartBlock.copy(origStartPc = 1),
            head + jump(loopExitBlock, loopTailBlock)
        )
        patching.addBlock(StartBlock.copy(), init + TACCmd.Simple.JumpCmd(loopHeadBlock))

        coreTacProgram = patching.toCode(coreTacProgram)
        patching = coreTacProgram.toPatchingProgram()
        patching.insertAfter(CmdPointer(loopTailBlock, tail.size - 1), listOf(TACCmd.Simple.JumpCmd(loopHeadBlock)))
        coreTacProgram = patching.toCode(coreTacProgram)
        unrollAndValidateLoopSnippetConsistency(coreTacProgram)

        val loop = Loop(head = loopHeadBlock, tail = loopTailBlock, body = setOf(loopHeadBlock, loopTailBlock))
        return guessUnrollConst(coreTacProgram, loop)
    }

    /**
     * Builds a loop that tests the stepped value rather than the loop variable, the shape of a fixed-size array
     * loop compiled by LLVM. With [wrapAt], the stepped value is reduced mod [wrapAt] before the test, as 64-bit
     * arithmetic is under `-solanaTACSoundSignedMath`:
     *
     *        0. (counter := [init])
     *                |
     *                V
     *        1. loopHeadBlock (next := counter [step] ; condVar := next == [bound];
     *                          if condVar jumpto loopExitBlock else jumpto loopTailBlock)
     *          | ^      \
     *          | |       V
     *          | |      3. loopExitBlock (return)
     *          V |
     *   2. loopTailBlock (counter := next; jumpto loopHeadBlock)
     */
    private fun guessForSteppedValueEqLoop(
        init: Int,
        step: (TACExpr.Sym) -> TACExpr,
        bound: BigInteger,
        wrapAt: BigInteger? = null
    ): Int? {
        val counter = TACSymbol.Var("counter", Tag.Bit256)
        val stepped = TACSymbol.Var("stepped", Tag.Bit256)
        val next = TACSymbol.Var("next", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        return guessForHeadTestedLoop(
            init = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(counter, TACSymbol.lift(init))),
            head = listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(stepped, step(counter.asSym())),
                TACCmd.Simple.AssigningCmd.AssignExpCmd(
                    next, wrapAt?.let { TACExpr.BinOp.Mod(stepped.asSym(), it.asTACExpr()) } ?: stepped.asSym()
                ),
                TACCmd.Simple.AssigningCmd.AssignExpCmd(
                    condVar, TACExpr.BinRel.Eq(next.asSym(), bound.asTACExpr())
                ),
            ),
            jump = { exit, tail -> TACCmd.Simple.JumpiCmd(dst = exit, cond = condVar, elseDst = tail) },
            tail = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(counter, next))
        )
    }

    /** `[to] := ([from] + [step]) mod [modulus]`, applied [times] in sequence through fresh intermediates */
    private fun wrappedAdds(
        from: TACSymbol.Var,
        to: TACSymbol.Var,
        step: Int,
        modulus: Int,
        times: Int
    ): List<TACCmd.Simple> = (1..times).flatMap { n ->
        val src = if (n == 1) {
            from
        } else {
            TACSymbol.Var("reduced${n - 1}", Tag.Bit256)
        }
        val sum = TACSymbol.Var("sum$n", Tag.Bit256)
        val dst = if (n == times) {
            to
        } else {
            TACSymbol.Var("reduced$n", Tag.Bit256)
        }
        listOf(
            TACCmd.Simple.AssigningCmd.AssignExpCmd(sum, TACExpr.Vec.Add(src.asSym(), TACSymbol.lift(step).asSym())),
            TACCmd.Simple.AssigningCmd.AssignExpCmd(
                dst, TACExpr.BinOp.Mod(sum.asSym(), TACSymbol.lift(modulus).asSym())
            ),
        )
    }

    @Test
    fun steppedValueEqLoopIncreasing() {
        // The head tests 0x20, 0x40, ..., 0x200 and exits on the 16th test, taking the back edge 15 times.
        Assertions.assertEquals(
            16,
            guessForSteppedValueEqLoop(0, { TACExpr.Vec.Add(it, TACSymbol.lift(0x20).asSym()) }, 0x200.toBigInteger())
        )
    }

    @Test
    fun steppedValueEqLoopDecreasing() {
        Assertions.assertEquals(
            16,
            guessForSteppedValueEqLoop(0x200, { TACExpr.BinOp.Sub(it, TACSymbol.lift(0x20).asSym()) }, BigInteger.ZERO)
        )
    }

    @Test
    fun steppedValueEqLoopSkippingBound() {
        Assertions.assertEquals(
            null,
            guessForSteppedValueEqLoop(0, { TACExpr.Vec.Add(it, TACSymbol.lift(0x20).asSym()) }, 0x1f0.toBigInteger())
        )
    }

    @Test
    fun steppedValueEqLoopWrappingAt64Bits() {
        Assertions.assertEquals(
            16,
            guessForSteppedValueEqLoop(
                0, { TACExpr.Vec.Add(it, TACSymbol.lift(0x20).asSym()) }, 0x200.toBigInteger(), wrapAt = twoTo64
            )
        )
    }

    @Test
    fun steppedValueEqLoopWithBoundPastTheWrap() {
        // the value wraps back to 0 at 0x100, so it never reaches 0x200
        Assertions.assertEquals(
            null,
            guessForSteppedValueEqLoop(
                0, { TACExpr.Vec.Add(it, TACSymbol.lift(0x20).asSym()) }, 0x200.toBigInteger(),
                wrapAt = 0x100.toBigInteger()
            )
        )
    }

    @Test
    fun loopInvariantEqTest() {
        // y never changes, so the loop exits on its first test or never
        val z = TACSymbol.Var("z", Tag.Bit256)
        val y = TACSymbol.Var("y", Tag.Bit256)
        val unrelated = TACSymbol.Var("unrelated", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        Assertions.assertEquals(
            null,
            guessForHeadTestedLoop(
                init = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(z, TACSymbol.lift(0))),
                head = listOf(
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(
                        y, TACExpr.Vec.Add(z.asSym(), TACSymbol.lift(8).asSym())
                    ),
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(
                        condVar, TACExpr.BinRel.Eq(y.asSym(), TACSymbol.lift(8000).asSym())
                    ),
                ),
                jump = { exit, tail -> TACCmd.Simple.JumpiCmd(dst = exit, cond = condVar, elseDst = tail) },
                tail = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(unrelated, TACSymbol.lift(1)))
            )
        )
    }

    @Test
    fun steppedValueEqLoopWithTwoWrappedAdds() {
        // next takes 2, 4, 6, so the head exits on its third test
        val counter = TACSymbol.Var("counter", Tag.Bit256)
        val next = TACSymbol.Var("next", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        Assertions.assertEquals(
            null,
            guessForHeadTestedLoop(
                init = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(counter, TACSymbol.lift(0))),
                head = wrappedAdds(counter, next, step = 6, modulus = 10, times = 2) +
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(
                        condVar, TACExpr.BinRel.Eq(next.asSym(), TACSymbol.lift(6).asSym())
                    ),
                jump = { exit, tail -> TACCmd.Simple.JumpiCmd(dst = exit, cond = condVar, elseDst = tail) },
                tail = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(counter, next))
            )
        )
    }

    @Test
    fun steppedValueLtLoopWithThreeWrappedAdds() {
        // next takes 5, 10, ..., 65, so the body runs 12 times
        val counter = TACSymbol.Var("counter", Tag.Bit256)
        val next = TACSymbol.Var("next", Tag.Bit256)
        val condVar = TACSymbol.Var("condition", Tag.Bool)
        Assertions.assertEquals(
            null,
            guessForHeadTestedLoop(
                init = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(counter, TACSymbol.lift(0))),
                head = wrappedAdds(counter, next, step = 35, modulus = 100, times = 3) +
                    TACCmd.Simple.AssigningCmd.AssignExpCmd(
                        condVar, TACExpr.BinRel.Lt(next.asSym(), TACSymbol.lift(65).asSym())
                    ),
                jump = { exit, tail -> TACCmd.Simple.JumpiCmd(dst = tail, cond = condVar, elseDst = exit) },
                tail = listOf(TACCmd.Simple.AssigningCmd.AssignExpCmd(counter, next))
            )
        )
    }

    private val twoTo64 = BigInteger.TWO.pow(64)
}
