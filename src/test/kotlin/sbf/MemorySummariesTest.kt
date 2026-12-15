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

import sbf.cfg.*
import sbf.disassembler.SbfRegister
import sbf.disassembler.GlobalVariables
import sbf.domains.*
import sbf.support.CannotParseSummaryFile
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.*

private val sbfTypesFac = ConstantSbfTypeFactory()
private val nodeAllocator = PTANodeAllocator { BasicPTANodeFlags() }
private val globals = GlobalVariables(DefaultElfFileView)

class MemorySummariesTest {

    // Return node pointed by *([baseR] + [offset])
    private fun <TNum: INumValue<TNum>, TOffset: IOffset<TOffset>, Flags: IPTANodeFlags<Flags>> getNode(
        g: PTAGraph<TNum, TOffset, Flags>,
        baseR: Value.Reg,
        offset: Short,
        width: Short,
        scalars: ScalarValueProvider<TNum, TOffset>
    ): PTANode<Flags> {
        val lhs = Value.Reg(SbfRegister.R7)
        check(baseR != lhs)
        val inst = SbfInstruction.Mem(Deref(width, baseR, offset), lhs, true)
        val locInst = LocatedSbfInstruction(freshTestLabel(), 0, inst)
        g.doLoad(locInst, baseR, SbfType.top(), scalars)
        val sc = g.getRegCell(lhs)
        check(sc != null)
        return sc.getNode()
    }

    private fun createScalarDomain(memSummaries: MemorySummaries = MemorySummaries()) =
        ScalarDomain(
            sbfTypesFac,
            GlobalState(globals, memSummaries)
        )

    private fun createMemoryDomain(memSummaries: MemorySummaries = MemorySummaries()) =
        MemoryDomain(
            nodeAllocator,
            sbfTypesFac,
            MemoryDomainOpts(false),
            GlobalState(globals, memSummaries),
            initPreconditions = true
        )

    @Test
    fun test01() {
        println("====== TEST 1 =======")
        /**
         * The *(r1+0) and *(r2+0) points to the same cell before the summary is applied.
         * The summary tells that *(r1+0) is a number after the call.
         * Therefore, after applying the summary, *(r2+0) must still point to the same cell but *(r1+0) should point to
         * a new cell with a fresh node marked as integer.
         */
        val r10 = Value.Reg(SbfRegister.R10)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)

        val configFileContents = arrayListOf("#[type((*i64)(r1+0):num)]", "^foo$")
        val memSummaries = MemorySummaries.readSpecFile(configFileContents,"unknown")

        // Create abstract state
        val absVal = createMemoryDomain(memSummaries)
        val stackC = absVal.getRegCell(r10)
        check(stackC != null) { "memory domain cannot find the stack node" }
        stackC.getNode().setWrite()
        val g = absVal.getPTAGraph()
        val n1 = g.mkNode()
        n1.setWrite()
        val n2 = g.mkNode()
        n2.setWrite()
        val n3 = g.mkNode()
        n3.setWrite()
        stackC.getNode().mkLink(4040, 8, n1.createCell(0))
        stackC.getNode().mkLink(4048, 8, n2.createCell(0))
        n1.mkLink(0, 8, n3.createCell(0))
        n2.mkLink(0, 8, n3.createCell(0))


        g.setRegCell(r1, n1.createSymCell(0))
        g.setRegCell(r2, n2.createSymCell(0))
        val scalars = createScalarDomain()


        val call = SbfInstruction.Call(name = "foo")

        println("Before $call: $g")
        // before the call *(r1+0) == *(r2+0)
        val oldN = getNode(g, r1, 0, 8, scalars)
        Assertions.assertEquals(true,  oldN == getNode(g, r2, 0, 8, scalars))
        g.doCall(LocatedSbfInstruction(freshTestLabel(), 0, call), absVal.getScalars())
        println("After $call with ${memSummaries.getSummary("foo")}: $g")

        // after the call *(r1+0) != *(r2+0)
        Assertions.assertEquals(
            true,
            getNode(g, r1, 0, 8, scalars) != getNode(g, r2, 0, 8, scalars)
        )
        // *(r2+0) did not change
        Assertions.assertEquals(
            true,
            getNode(g, r2, 0, 8, scalars) == oldN
        )
        // *(r1+0) changed
        Assertions.assertEquals(
            true,
            getNode(g, r1, 0, 8, scalars).mustBeInteger()
        )
        // This assertion is provable after commit "fix(sbf): do not remove predecessors when applying summary (pta domain)"
        Assertions.assertEquals(
            true,
            stackC.getNode().getSucc(PTAField(PTAOffset(4040), 8)) != null
        )
    }

    @Test
    fun test02() {
        val configFileContents = arrayListOf(
            "#[type((*i64)(r1+16):ptr_external)]",
            "#[type((*i64)(r1+32):num)]",
            "#[type((*i64)(r1+24):ptr_global)]",
            "#[type((*i8)(r1+40):num)]",
            "#[type((*i8)(r1+41):num)]",
            "#[type((*i8)(r1+42):num)]",
            "#[type((*i64)(r1+0):ptr_input(64))]",
            "#[type((*i64)(r1+8):ptr_heap(32))]",
            "^foo$")
        val memSummaries = MemorySummaries.readSpecFile(configFileContents,"unknown")
        println("Parsed successfully summaries $memSummaries")
    }

    @Test
    fun test03() {
        val configFileContents = arrayListOf(
            "#[type((*i64)(r1+32):num(32)]",
            "^foo$")
        var failed = false
        try {
            MemorySummaries.readSpecFile(configFileContents, "unknown")
        } catch (e: CannotParseSummaryFile) {
            failed = true
        }
        Assertions.assertEquals(true, failed)
    }

    @Test
    fun `onlyReadsArgs rejects non-NUM memory arguments but allows non-NUM r0 return value`() {
        val valid = MemorySummary(
            listOf(
                MemSummaryArgument(r = SbfRegister.R0, type = MemSummaryArgumentType.ANY),
                MemSummaryArgument(r = SbfRegister.R1, offset = 0, width = 8, type = MemSummaryArgumentType.NUM),
            ),
            onlyReadsArgs = true,
        )
        Assertions.assertTrue(valid.onlyReadsArgs)

        Assertions.assertThrows(IllegalArgumentException::class.java) {
            MemorySummary(
                listOf(
                    MemSummaryArgument(r = SbfRegister.R1, offset = 0, width = 8, type = MemSummaryArgumentType.PTR_HEAP),
                ),
                onlyReadsArgs = true,
            )
        }
    }
}
