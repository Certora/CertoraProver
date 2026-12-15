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

import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import vc.data.*

/** Tests [IntervalsDump]: the interval metas a dump carries, and their removal. */
class IntervalsDumpTest : TACBuilderAuxiliaries() {

    private fun CoreTACProgram.metasOf(key: tac.MetaKey<String>) =
        analysisCache.graph.commands.mapNotNull { lc -> lc.cmd.meta[key]?.let { lc to it } }.toList()

    /** the [TACMeta.INTERVALS] of each def in [prog] after [IntervalsDump.withIntervalMetas] */
    private fun defIntervals(prog: TACProgramBuilder.BuiltTACProgram) =
        IntervalsDump.withIntervalMetas(prog.code).metasOf(TACMeta.INTERVALS)
            .associate { (lc, v) -> lc.cmd.getLhs() to v }

    @Test
    fun boundedByAssume() {
        val prog = TACProgramBuilder {
            havoc(a)
            x assign Lt(aS, 101.asTACExpr)
            assume(x)
            b assign Add(aS, 1.asTACExpr)
            havoc(bMap1)
            assert(False)
        }
        val defs = defIntervals(prog)
        assertEquals("[1,101]", defs[b])
        assertEquals("[1,1]", defs[x])
        // a map is not a tag the calculator tracks, so it has no meta
        assertFalse(bMap1 in defs)
    }

    @Test
    fun iteGivesTwoRanges() {
        val prog = TACProgramBuilder {
            havoc(x)
            a assign Ite(xS, 3.asTACExpr, 7.asTACExpr)
            assert(False)
        }
        assertEquals("[3,3] [7,7]", defIntervals(prog)[a])
    }

    /**
     * `a < 100` is assumed, so `a`'s def gets `[0,99]`; inside the arm where `b < 10`, the read of `b` is narrower than
     * its def. Both arms' asserts can fail: the intervals cover only paths that fail one, and an arm whose assert
     * could not would not count (`a` in `[0,8]`).
     */
    @Test
    fun defsAndUses() {
        val prog = TACProgramBuilder {
            havoc(a)
            x assign Lt(aS, 100.asTACExpr)
            assume(x)
            b assign Add(aS, 1.asTACExpr)
            y assign Lt(bS, 10.asTACExpr)
            jumpCond(y)
            jump(1) {
                c assign Mul(bS, 2.asTACExpr)
                z assign Gt(cS, 5.asTACExpr)
                assert(z)
            }
            jump(2) {
                assert(y)
            }
        }
        val dumped = IntervalsDump.withIntervalMetas(prog.code)

        val defs = dumped.metasOf(TACMeta.INTERVALS).associate { (lc, v) -> lc.cmd.getLhs() to v }
        assertEquals("[0,99]", defs[a])

        val uses = dumped.metasOf(TACMeta.INTERVALS_AT_USES)
        assertTrue(uses.any { (lc, v) -> lc.ptr.block == prog.block(1) && v.startsWith("b=") }) { "$uses" }

        val stripped = IntervalsDump.withoutIntervalMetas(dumped)
        listOf(TACMeta.INTERVALS, TACMeta.INTERVALS_AT_USES).forEach {
            assertEquals(listOf<Any>(), stripped.metasOf(it))
        }
    }
}
