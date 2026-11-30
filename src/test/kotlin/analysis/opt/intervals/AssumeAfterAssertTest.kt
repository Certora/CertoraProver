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

package analysis.opt.intervals

import analysis.opt.LastAssertsAsAssumes
import analysis.opt.intervals.IntervalsCalculator.Companion.intervalOfTag
import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import vc.data.*

/**
 * An assume that comes after an assert says nothing about the assert or about what is before it: a run that fails the
 * assert never gets to the assume. So the intervals of a def before the assert are not narrowed by it:
 * ```
 *   havoc a
 *   b := a + 1
 *   x := a <= 4
 *   assert x          // a run with a = 10 fails here
 *   y := b <= 5
 *   assume y          // would give b the values [0,5] if it counted before the assert
 * ```
 * [LastAssertsAsAssumes] relies on this: the assume it puts before a last assert must not hide the failures of the
 * asserts before it.
 */
class AssumeAfterAssertTest : TACBuilderAuxiliaries() {

    /** The intervals [IntervalsCalculator] gives the definitions of [code], by their lhs. */
    private fun defIntervals(code: CoreTACProgram): Map<TACSymbol.Var, Intervals> {
        val calc = IntervalsCalculator(code)
        return code.analysisCache.graph.commands
            .mapNotNull { (ptr, cmd) -> cmd.getLhs()?.let { it to calc.getLhs(ptr) } }
            .toMap()
    }

    private fun assertFull(defs: Map<TACSymbol.Var, Intervals>, vararg vars: TACSymbol.Var) =
        vars.forEach { assertEquals(intervalOfTag(it.tag), defs[it]) { "$it in $defs" } }

    private fun straightLine(secondAssert: Boolean = false) =
        TACProgramBuilder {
            havoc(a)
            b assign Add(aS, 1.asTACExpr)
            x assign Le(aS, 4.asTACExpr)
            assert(x)
            y assign Le(bS, 5.asTACExpr)
            assume(y)
            if (secondAssert) {
                havoc(c)
                z assign Le(cS, 7.asTACExpr)
                assert(z)
            }
        }.code.withDestructiveOptimizations(true)

    /** Nothing follows the assert but the assume, and nothing bounds `a` or `b`. */
    @Test
    fun assumeAfterAssert() {
        assertFull(defIntervals(straightLine()), a, b, x)
    }

    /** With the assert turned to an assume, the intervals are those of the runs that fail it: `a > 4`, `b` follows. */
    @Test
    fun lastAssertAsAssume() {
        val defs = defIntervals(LastAssertsAsAssumes.rewrite(straightLine()))
        assertEquals("<[5, 2^256-1]>", defs[a].toString()) { "$defs" }
        assertEquals("<0, [6, 2^256-1]>", defs[b].toString()) { "$defs" }
        assertEquals("<0>", defs[x].toString()) { "$defs" }
    }

    /**
     * With an assert after the assume, the assume is live code, and still bounds nothing before the first assert; nor
     * does the negation of the second, last, assert.
     */
    @Test
    fun secondAssertAfterTheAssume() {
        for (code in straightLine(secondAssert = true).let { listOf(it, LastAssertsAsAssumes.rewrite(it)) }) {
            val defs = defIntervals(code)
            assertFull(defs, a, b, x)
            assertEquals("<1>", defs[y].toString()) { "$defs" }
        }
    }

    /**
     * An assert in a branch, and a last assert after the join that only a run around the branch can fail:
     * ```
     *   x := c > 5
     *   if x { y := a <= 4; assert y }
     *   assert x
     * ```
     * A run through the branch fails `y` and passes the last assert. The ranges of the runs that fail the last assert
     * must not exclude it: no def is narrowed, and `x` is known to be false only at the last assert's assume.
     */
    @Test
    fun assertInABranchBeforeTheLastAssert() {
        val code = LastAssertsAsAssumes.rewrite(
            TACProgramBuilder {
                havoc(a)
                havoc(c)
                x assign Gt(cS, 5.asTACExpr)
                jumpCond(x)
                jump(1) {
                    y assign Le(aS, 4.asTACExpr)
                    assert(y)
                    jump(3) {
                        assert(x)
                    }
                }
                jump(2) {
                    jump(3)
                }
            }.code.withDestructiveOptimizations(true)
        )
        assertFull(defIntervals(code), a, c, x, y)
        val calc = IntervalsCalculator(code)
        val atTheAssume = code.analysisCache.graph.commands
            .filter { (_, cmd) -> cmd is TACCmd.Simple.AssumeNotCmd }
            .map { (ptr, _) -> calc.getS(ptr, x).toString() }
            .toList()
        assertEquals(listOf("<0>"), atTheAssume)
    }
}
