/*
 *     The Certora Prover
 *     Copyright (C) 2026  Certora Ltd.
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

import config.ConfigScope
import instrumentation.transformers.TACDSA
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import sbf.cfg.CondOp
import sbf.tac.TACU128MathPromoter
import sbf.testing.SbfTestDSL
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.tacexprutil.ExprUnfolder
import vc.data.TACSymbol

class TACU128MathPromoterTest {

    private fun prepareForPromoter(prog: CoreTACProgram): CoreTACProgram =
        TACDSA.simplify(ExprUnfolder.unfoldAll(prog) { true })

    private fun countShiftLeft64(prog: CoreTACProgram): Int =
        prog.parallelLtacStream()
            .filter {
                val rhs = (it.cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs
                rhs is TACExpr.BinOp.ShiftLeft && rhs.o2AsTACSymbol().let { s ->
                    s is TACSymbol.Const && s.value.toInt() == 64
                }
            }
            .count()
            .toInt()

    @Test
    fun `program without u128 comparison returns unchanged without running interval analysis`() {
        val cfg = SbfTestDSL.makeCFG("no_u128") {
            bb(0) {
                "CVT_nondet_u64"()
                r1 = r0
                "CVT_nondet_u64"()
                r2 = r0
                select(r3, CondOp.LT(r1, r2), 1, 0)
                exit()
            }
        }
        val dsaProg = prepareForPromoter(toTAC(cfg))
        val promoted = TACU128MathPromoter.insertU128Operations(dsaProg)
        Assertions.assertSame(dsaProg, promoted)
    }

    @Test
    fun `many u128 comparisons across branching blocks promote cleanly in parallel`() {
        val numComparisons = 32
        val cfg = SbfTestDSL.makeCFG("many_u128") {
            for (i in 0 until numComparisons) {
                val base = i * 3L
                bb(base) {
                    "CVT_nondet_u64"()
                    r9 = r0
                    br(CondOp.EQ(r9, 0UL), base + 1, base + 2)
                }
                bb(base + 1) {
                    "CVT_nondet_u64"()
                    r1 = r0
                    "CVT_nondet_u64"()
                    r2 = r0
                    "CVT_nondet_u64"()
                    r3 = r0
                    "CVT_nondet_u64"()
                    r4 = r0
                    select(r5, CondOp.LT(r1, r3), 1, 0)
                    select(r6, CondOp.LT(r2, r4), 1, 0)
                    select(r7, CondOp.EQ(r2, r4), r5, r6)
                    assert(CondOp.LE(r7, 1UL))
                    goto(base + 2)
                }
                bb(base + 2) {
                    if (i + 1 < numComparisons) {
                        goto(base + 3)
                    } else {
                        exit()
                    }
                }
            }
        }
        cfg.normalize()
        cfg.verify(true)
        val baseTac = ConfigScope(SolanaConfig.UseTACSignedMath, false).use {
            prepareForPromoter(toTAC(cfg))
        }
        // Run several times on fresh CoreTACPrograms (uncached IntervalAnalysis) to exercise
        // ForkJoinPool work-stealing across PatternRewriter and IntervalAnalysis.
        repeat(5) {
            val fresh = baseTac.copy(name = "${baseTac.name}_$it")
            val promoted = TACU128MathPromoter.insertU128Operations(fresh)
            Assertions.assertEquals(numComparisons * 2, countShiftLeft64(promoted))
        }
    }
}
