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

package sbf

import config.*
import datastructures.stdcollections.*
import sbf.cfg.*
import sbf.disassembler.GlobalVariables
import sbf.disassembler.Label
import sbf.tac.levelZeroOptimizations
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*

class MakeLoopsReducibleTest {
    /**
     * A loop entered at two blocks, as LLVM leaves a rotated search loop: block 0 enters it at 1 if r1 is 0 and at 2
     * otherwise, and 1 and 2 jump to each other. The loop makes three passes, counted in r3. Block 1 adds 1 to r4 and
     * block 2 adds 2, so r4 ends at 1 + 2 + 1 = 4 entering at 1 and at 2 + 1 + 2 = 5 entering at 2. Block 3 asserts
     * each of [checks] on r4.
     */
    private fun twoEntryLoop(vararg checks: Pair<CondOp, Long>) = SbfTestDSL.makeCFG("entrypoint") {
        bb(0) {
            r3 = 0
            r4 = 0
            br(CondOp.EQ(r1, 0), 1, 2)
        }
        bb(1) {
            BinOp.ADD(r3, 1)
            BinOp.ADD(r4, 1)
            br(CondOp.GE(r3, 3), 3, 2)
        }
        bb(2) {
            BinOp.ADD(r3, 1)
            BinOp.ADD(r4, 2)
            br(CondOp.GE(r3, 3), 3, 1)
        }
        bb(3) {
            checks.forEach { (op, k) -> assert(op(r4, k)) }
            exit()
        }
    }

    /**
     * A loop at 1, run twice and counted in r4, whose body holds a two-entry loop: 2 enters it at 3 if r1 is 0 and at 4
     * otherwise. The inner loop makes three passes, counted in r5. Block 3 adds 1 to r3 and block 4 adds 2, so each
     * outer iteration adds 1 + 2 + 1 = 4 to r3 entering at 3 and 2 + 1 + 2 = 5 entering at 4, and r3 ends at 8 or 10.
     * Block 6 asserts each of [checks] on r3.
     */
    private fun nestedTwoEntryLoop(vararg checks: Pair<CondOp, Long>) = SbfTestDSL.makeCFG("entrypoint") {
        bb(0) {
            r3 = 0
            r4 = 0
            goto(1)
        }
        bb(1) {
            BinOp.ADD(r4, 1)
            r5 = 0
            goto(2)
        }
        bb(2) {
            br(CondOp.EQ(r1, 0), 3, 4)
        }
        bb(3) {
            BinOp.ADD(r5, 1)
            BinOp.ADD(r3, 1)
            br(CondOp.GE(r5, 3), 5, 4)
        }
        bb(4) {
            BinOp.ADD(r5, 1)
            BinOp.ADD(r3, 2)
            br(CondOp.GE(r5, 3), 5, 3)
        }
        bb(5) {
            br(CondOp.GE(r4, 2), 6, 1)
        }
        bb(6) {
            checks.forEach { (op, k) -> assert(op(r3, k)) }
            exit()
        }
    }

    /**
     * A loop entered at three blocks, each of which can jump to each of the others: 0 and 7 enter it at 1 if r1 is 0,
     * at 2 if r1 is 1, and at 3 otherwise. Each of 1, 2 and 3 goes on to the next of them if r2 is 0 and to the
     * previous one otherwise, through 4, 5 and 6. Whichever entry stays the header, the other two form a two-entry
     * loop, so the blocks copied for them need a second split. The loop makes four passes, counted in r3. Blocks 1, 2
     * and 3 add 1, 2 and 4 to r4, so r4 ends at 7 plus the weight of the entry: 8, 9 or 11. Block 8 asserts each of
     * [checks] on r4.
     */
    private fun threeEntryLoop(vararg checks: Pair<CondOp, Long>) = SbfTestDSL.makeCFG("entrypoint") {
        bb(0) {
            r3 = 0
            r4 = 0
            br(CondOp.EQ(r1, 0), 1, 7)
        }
        bb(7) {
            br(CondOp.EQ(r1, 1), 2, 3)
        }
        bb(1) {
            BinOp.ADD(r3, 1)
            BinOp.ADD(r4, 1)
            br(CondOp.GE(r3, 4), 8, 4)
        }
        bb(4) {
            br(CondOp.EQ(r2, 0), 2, 3)
        }
        bb(2) {
            BinOp.ADD(r3, 1)
            BinOp.ADD(r4, 2)
            br(CondOp.GE(r3, 4), 8, 5)
        }
        bb(5) {
            br(CondOp.EQ(r2, 0), 3, 1)
        }
        bb(3) {
            BinOp.ADD(r3, 1)
            BinOp.ADD(r4, 4)
            br(CondOp.GE(r3, 4), 8, 6)
        }
        bb(6) {
            br(CondOp.EQ(r2, 0), 1, 2)
        }
        bb(8) {
            checks.forEach { (op, k) -> assert(op(r4, k)) }
            exit()
        }
    }

    /**
     * [twoEntryLoop] with its exits going through a block of their own, 3 from block 1 and 5 from block 2. Each of them
     * prints r1 to the calltrace, which [unhoistCalltraceFunctions] moves into the predecessors of a block. Block 4
     * asserts each of [checks] on r4.
     */
    private fun twoEntryLoopWithCalltraceExits(vararg checks: Pair<CondOp, Long>) = SbfTestDSL.makeCFG("entrypoint") {
        bb(0) {
            r3 = 0
            r4 = 0
            br(CondOp.EQ(r1, 0), 1, 2)
        }
        bb(1) {
            BinOp.ADD(r3, 1)
            BinOp.ADD(r4, 1)
            br(CondOp.GE(r3, 3), 3, 2)
        }
        bb(2) {
            BinOp.ADD(r3, 1)
            BinOp.ADD(r4, 2)
            br(CondOp.GE(r3, 3), 5, 1)
        }
        bb(3) {
            "CVT_calltrace_print_u64_1"()
            goto(4)
        }
        bb(5) {
            "CVT_calltrace_print_u64_1"()
            goto(4)
        }
        bb(4) {
            checks.forEach { (op, k) -> assert(op(r4, k)) }
            exit()
        }
    }

    /**
     * Whether the T1/T2 reductions bring the graph of [cfg] down to a single node: drop self-loops, and merge a node
     * that has a single predecessor into it. They do exactly when the graph is reducible.
     */
    private fun isReducible(cfg: SbfCFG): Boolean {
        val succs = cfg.getBlocks().mapValuesTo(mutableMapOf()) { (_, b) ->
            b.getSuccs().mapTo(mutableSetOf()) { it.getLabel() }
        }
        val entry = cfg.getEntry().getLabel()
        while (true) {
            succs.forEach { (label, s) -> s.remove(label) }
            val preds = succs.keys.associateWith { label -> succs.filterValues { label in it }.keys }
            val merged = succs.keys.firstOrNull { it != entry && preds[it]?.size == 1 } ?: break
            val into = preds.getValue(merged).single()
            succs.getValue(into).apply { remove(merged); addAll(succs.getValue(merged)) }
            succs.remove(merged)
        }
        return succs.keys == setOf(entry)
    }

    private fun prepared(cfg: MutableSbfCFG): MutableSbfCFG {
        cfg.normalize()
        cfg.verify(true)
        makeLoopsReducible(cfg)
        cfg.verify(true)
        return cfg
    }

    private fun unrollAndVerify(cfg: MutableSbfCFG): Boolean =
        ConfigScope(Config.LoopUnrollConstant, 4).use {
            verify(levelZeroOptimizations(toTAC(prepared(cfg)), isSatisfyRule = false))
        }

    @Test
    fun `a two-entry loop is made single-entry`() {
        val cfg = twoEntryLoop()
        cfg.normalize()
        Assertions.assertFalse(isReducible(cfg))
        Assertions.assertTrue(isReducible(prepared(cfg)))
    }

    @Test
    fun `a two-entry loop in a loop body is made single-entry`() {
        val cfg = nestedTwoEntryLoop()
        cfg.normalize()
        Assertions.assertFalse(isReducible(cfg))
        Assertions.assertTrue(isReducible(prepared(cfg)))
    }

    @Test
    fun `a three-entry loop whose copies hold a two-entry loop is made single-entry`() {
        val cfg = threeEntryLoop()
        cfg.normalize()
        Assertions.assertFalse(isReducible(cfg))
        Assertions.assertTrue(isReducible(prepared(cfg)))
    }

    @Test
    fun `a three-entry loop unrolls and verifies`() {
        Assertions.assertTrue(unrollAndVerify(threeEntryLoop(CondOp.GE to 8, CondOp.LE to 11, CondOp.NE to 10)))
    }

    @Test
    fun `a three-entry loop unrolls and keeps the path through each entry`() {
        listOf(8L, 9L, 11L).forEach { k ->
            Assertions.assertFalse(unrollAndVerify(threeEntryLoop(CondOp.NE to k)), "r4 can be $k")
        }
    }

    @Test
    fun `makeLoopsReducible rejects an entry block with predecessors`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint", normalize = false) {
            bb(0) {
                BinOp.ADD(r3, 1)
                br(CondOp.GE(r3, 3), 1, 0)
            }
            bb(1) {
                exit()
            }
        }
        assertThrows<IllegalStateException> { makeLoopsReducible(cfg) }
    }

    @Test
    fun `a reducible CFG is left as it is`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                r3 = 0
                goto(1)
            }
            bb(1) {
                BinOp.ADD(r3, 1)
                br(CondOp.GE(r3, 3), 2, 1)
            }
            bb(2) {
                exit()
            }
        }
        cfg.normalize()
        val before = cfg.toString()
        makeLoopsReducible(cfg)
        Assertions.assertEquals(before, cfg.toString())
    }

    @Test
    fun `a two-entry loop unrolls and verifies`() {
        Assertions.assertTrue(unrollAndVerify(twoEntryLoop(CondOp.GE to 4, CondOp.LE to 5)))
    }

    @Test
    fun `a two-entry loop unrolls and keeps the path through its first entry`() {
        Assertions.assertFalse(unrollAndVerify(twoEntryLoop(CondOp.NE to 4)))
    }

    @Test
    fun `a two-entry loop unrolls and keeps the path through its second entry`() {
        Assertions.assertFalse(unrollAndVerify(twoEntryLoop(CondOp.NE to 5)))
    }

    @Test
    fun `a two-entry loop in a loop body unrolls and verifies`() {
        Assertions.assertTrue(unrollAndVerify(nestedTwoEntryLoop(CondOp.GE to 8, CondOp.LE to 10, CondOp.NE to 9)))
    }

    @Test
    fun `a two-entry loop in a loop body unrolls and keeps the path through its first entry`() {
        Assertions.assertFalse(unrollAndVerify(nestedTwoEntryLoop(CondOp.NE to 8)))
    }

    @Test
    fun `a two-entry loop in a loop body unrolls and keeps the path through its second entry`() {
        Assertions.assertFalse(unrollAndVerify(nestedTwoEntryLoop(CondOp.NE to 10)))
    }

    @Test
    fun `labels of copies are new to the CFG`() {
        val cfg = twoEntryLoop()
        cfg.normalize()
        val before = cfg.getBlocks().keys.toSet()
        val after = prepared(cfg).getBlocks().keys
        Assertions.assertTrue(after.containsAll(before))
        Assertions.assertTrue((after - before).none { it is Label.Address })
    }

    /** Runs the passes of `postProcessCFG` on [cfg] that bear on its loops and branches, then `simplify` again */
    private fun lowerAndSimplify(cfg: MutableSbfCFG): MutableSbfCFG {
        cfg.normalize()
        cfg.lowerBranchesIntoAssume()
        cfg.verify(true)
        makeLoopsReducible(cfg)
        cfg.verify(true)
        cfg.simplify(GlobalVariables(DefaultElfFileView))
        cfg.verify(true)
        return cfg
    }

    @Test
    fun `a block that a conditional jump goes to keeps a single predecessor`() {
        listOf(twoEntryLoopWithCalltraceExits(), nestedTwoEntryLoop()).forEach { cfg ->
            cfg.normalize()
            cfg.lowerBranchesIntoAssume()
            makeLoopsReducible(cfg)
            cfg.verify(true)
            Assertions.assertTrue(isReducible(cfg))
            val conditionalTargetsWithSeveralPreds = cfg.getBlocks().values.filter { b ->
                b.getPreds().size > 1 && b.getPreds().any { it.getTerminator() is SbfInstruction.Jump.ConditionalJump }
            }
            Assertions.assertEquals(listOf<SbfBasicBlock>(), conditionalTargetsWithSeveralPreds)
        }
    }

    @Test
    fun `a two-entry loop whose exits are unhoisted keeps the path through each entry`() {
        ConfigScope(Config.LoopUnrollConstant, 4).use {
            Assertions.assertTrue(
                verify(levelZeroOptimizations(
                    toTAC(lowerAndSimplify(twoEntryLoopWithCalltraceExits(CondOp.GE to 4, CondOp.LE to 5))),
                    isSatisfyRule = false
                ))
            )
            listOf(4L, 5L).forEach { k ->
                Assertions.assertFalse(
                    verify(levelZeroOptimizations(
                        toTAC(lowerAndSimplify(twoEntryLoopWithCalltraceExits(CondOp.NE to k))),
                        isSatisfyRule = false
                    )),
                    "r4 can be $k"
                )
            }
        }
    }
}
