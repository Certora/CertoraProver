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

package verifier

import analysis.opt.intervals.IntervalsDump
import datastructures.stdcollections.*
import evm.twoToThe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import vc.data.*
import java.nio.file.Path
import kotlin.io.path.inputStream

/**
 * Tests the program of a POSTDSA_RULE dump ([AbstractTACChecker.dumpProgram]): it is the one its reload
 * ([AbstractTACChecker.reloadOptimizations]) simplifies to, so the solver gets the expressions the dump shows.
 */
class PostDsaDumpTest : TACBuilderAuxiliaries() {

    private fun CoreTACProgram.cmds() = analysisCache.graph.commands.map { it.cmd.toStringNoMeta() }.toList()

    /** the commands of the program that multiply */
    private fun CoreTACProgram.products() = cmds().filter { "Mul" in it }

    /**
     * `d = c * b`, where `c` is read from memory and is small as a signed number, and `b < 2^32`. The value read is
     * `a < 2^32`, which only the bytemap passes find out.
     */
    private fun smallOperandsBehindMemory() =
        TACProgramBuilder {
            havoc(a)
            x assign Lt(aS, twoToThe(32).asTACExpr)
            assume(x)
            havoc(b)
            y assign Lt(bS, twoToThe(32).asTACExpr)
            assume(y)
            havoc(bMap1)
            bMap2 assign TACExpr.Store(bMap1S, 0x20.asTACExpr, aS)
            c assign TACExpr.Select(bMap2S, 0x20.asTACExpr)
            z assign TACExpr.BinRel.Slt(cS, twoToThe(100).asTACExpr)
            assume(z)
            u assign TACExpr.BinRel.Sgt(cS, (twoToThe(256) - twoToThe(100)).asTACExpr)
            assume(u)
            d assign Mul(cS, bS)
            v assign Lt(dS, twoToThe(40).asTACExpr)
            assert(v)
        }.code.withDestructiveOptimizations(true)

    /** The signed form is what the first round of optimizations leaves; the dump has the narrowed one. */
    @Test
    fun signedProductOfSmallOperandsIsDumpedNarrowed() {
        val first = AbstractTACChecker.firstPostDsaOptimizations(smallOperandsBehindMemory())
        assertTrue(first.products().singleOrNull()?.contains("wrap_twos_complement") == true) { first.cmds().joinToString("\n") }

        val dumped = AbstractTACChecker.dumpProgram(smallOperandsBehindMemory())
        val product = dumped.products().singleOrNull().orEmpty()
        assertTrue("safe_math_narrow" in product && "IntMul" in product) { dumped.cmds().joinToString("\n") }
        assertTrue(dumped.cmds().none { "twos_complement" in it }) { dumped.cmds().joinToString("\n") }
    }

    /** The reload of the dump file keeps the dump's expressions, and is the reload of the program dumped. */
    @Test
    fun theReloadKeepsTheDumpedExpressions(@TempDir dir: Path) {
        val file = dir.resolve("d.tac")
        AbstractTACChecker.writeDump(AbstractTACChecker.dumpProgram(smallOperandsBehindMemory()), file.toString())
        val loaded = IntervalsDump.withoutIntervalMetas(CoreTACProgram.fromStream(file.inputStream(), "d"))

        val dumped = AbstractTACChecker.dumpProgram(smallOperandsBehindMemory())
        assertEquals(dumped.cmds(), loaded.cmds())

        val reloaded = AbstractTACChecker.reloadOptimizations(loaded)
        assertEquals(dumped.products(), reloaded.products())
        assertEquals(AbstractTACChecker.reloadOptimizations(dumped).cmds(), reloaded.cmds())
    }

    @Test
    fun `a dump regex picks a vacuity child by its full name, not only by its bare declarationId`() {
        val child = "growthRule-rebalance(address)-rule_not_vacuous"
        val pattern = Regex("""^growthRule-rebalance\(address\)-rule_not_vacuous$""")
        assertTrue(TACVerifier.dumpNameMatches(pattern, "rule_not_vacuous", child))
        assertTrue(TACVerifier.dumpNameMatches(pattern, "rule_not_vacuous", "$child-firstrun"))
        val other = "growthRule-withdraw(address,uint256)-rule_not_vacuous"
        assertFalse(TACVerifier.dumpNameMatches(pattern, "rule_not_vacuous", other))
        // a regex on the declarationId still works
        assertTrue(TACVerifier.dumpNameMatches(Regex("^rule_not_vacuous$"), "rule_not_vacuous", other))
    }
}
