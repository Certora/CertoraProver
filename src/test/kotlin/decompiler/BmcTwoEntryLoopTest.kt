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
import analysis.getNaturalLoops
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tac.StartBlock
import tac.Tag
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACSymbol

class BmcTwoEntryLoopTest {
    private val cond = TACSymbol.Var("condition", Tag.Bool)

    /**
     * `entry -> a | b ; a -> b | exit ; b -> a | exit`. Neither `a` nor `b` dominates the other, so the cycle has no
     * back edge, the loop analysis does not report it, and nothing unrolls it.
     */
    @Test
    fun aCycleLeftByUnrollingIsReported() {
        var prog = CoreTACProgram.empty("twoEntryLoop")
        var patching = prog.toPatchingProgram()
        patching.addVarDecls(setOf(cond))

        val exit = patching.addBlock(StartBlock.copy(origStartPc = 20), listOf(TACCmd.Simple.NopCmd))
        // these jumps to exit keep exit reachable until the jumps between a and b replace them below
        val a = patching.addBlock(StartBlock.copy(origStartPc = 21), listOf(TACCmd.Simple.JumpCmd(exit)))
        val b = patching.addBlock(StartBlock.copy(origStartPc = 22), listOf(TACCmd.Simple.JumpCmd(exit)))
        patching.addBlock(StartBlock.copy(), listOf(TACCmd.Simple.JumpiCmd(dst = a, cond = cond, elseDst = b)))

        prog = patching.toCode(prog)
        // a jump can only target a block the patching already knows about, hence the refresh
        patching = prog.toPatchingProgram()
        patching.replaceCommand(CmdPointer(a, 0), listOf(TACCmd.Simple.JumpiCmd(dst = b, cond = cond, elseDst = exit)))
        patching.replaceCommand(CmdPointer(b, 0), listOf(TACCmd.Simple.JumpiCmd(dst = a, cond = cond, elseDst = exit)))
        prog = patching.toCode(prog)

        Assertions.assertTrue(getNaturalLoops(prog.analysisCache.graph).isEmpty())

        val e = assertThrows<BMCRunner.LoopNotUnrolledException> { BMCRunner(1, prog).bmcUnroll() }
        Assertions.assertEquals(setOf(a, b), e.blocks)
    }

    @Test
    fun aOneBlockSelfLoopIsReported() {
        var prog = CoreTACProgram.empty("oneBlockSelfLoop")
        var patching = prog.toPatchingProgram()
        val only = patching.addBlock(StartBlock.copy(), listOf(TACCmd.Simple.NopCmd))
        prog = patching.toCode(prog)
        patching = prog.toPatchingProgram()
        patching.replaceCommand(CmdPointer(only, 0), listOf(TACCmd.Simple.JumpCmd(only)))
        prog = patching.toCode(prog)

        val e = assertThrows<BMCRunner.LoopNotUnrolledException> { BMCRunner(1, prog).bmcUnroll() }
        Assertions.assertEquals(setOf(only), e.blocks)
    }

    @Test
    fun aOneBlockProgramIsReturnedAsItIs() {
        val prog = CoreTACProgram.empty("oneBlock").toPatchingProgram().let { patching ->
            patching.addBlock(StartBlock.copy(), listOf(TACCmd.Simple.NopCmd))
            patching.toCode(CoreTACProgram.empty("oneBlock"))
        }
        Assertions.assertSame(prog, BMCRunner(1, prog).bmcUnroll())
    }
}
