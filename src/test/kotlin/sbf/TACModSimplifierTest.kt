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
import sbf.cfg.*
import sbf.tac.levelZeroOptimizations
import sbf.testing.SbfTestDSL
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.tacexprutil.TACExprUtils.contains
import org.junit.jupiter.api.*
import org.junit.jupiter.params.*
import org.junit.jupiter.params.provider.*

/** The mod-math simplifier, as [SolanaConfig.TACSoundSignedMath] runs it in the level-0 optimizations. */
class TACModSimplifierTest {
    private fun simplified(cfg: SbfCFG): CoreTACProgram =
        ConfigScope(SolanaConfig.TACSoundSignedMath, true).use {
            levelZeroOptimizations(toTAC(cfg), isSatisfyRule = false)
        }.also { println(dumpTAC(it)) }

    private fun CoreTACProgram.hasExpr(pred: (TACExpr) -> Boolean) =
        code.values.flatten().any { cmd ->
            (cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs?.contains(pred) == true
        }

    private fun CoreTACProgram.hasSignedComparison() = hasExpr {
        it is TACExpr.BinRel.Slt || it is TACExpr.BinRel.Sle || it is TACExpr.BinRel.Sgt || it is TACExpr.BinRel.Sge
    }

    /**
        `CVT_nativeint_u64_lt` of the 256-bit sign extensions of `r6` and `r7`, with `r6` negative and `r7` non-negative
        as `i64`s.  The extension of `r6` is the larger one, since it has all of its high bits set.
     */
    @ParameterizedTest
    @CsvSource("false, true", "true, false")
    fun `unsigned order of sign-extended values`(negativeFirst: Boolean, expected: Boolean) {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                r6 = r1
                r7 = r2
                assume(CondOp.SLT(r6, 0))
                assume(CondOp.SGE(r7, 0))
                r1 = r6
                r2 = 64
                "CVT_nativeint_u64_sext"()
                r8 = r0
                r1 = r7
                r2 = 64
                "CVT_nativeint_u64_sext"()
                r9 = r0
                if (negativeFirst) {
                    r1 = r8
                    r2 = r9
                } else {
                    r1 = r9
                    r2 = r8
                }
                "CVT_nativeint_u64_lt"()
                assert(CondOp.EQ(r0, 1))
                exit()
            }
        }
        Assertions.assertEquals(expected, verify(simplified(cfg)))
    }

    @Test
    fun `signed comparisons become unsigned`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                assume(CondOp.SLT(r1, r2))
                assume(CondOp.SLT(r2, r3))
                assert(CondOp.SLT(r1, r3))
                exit()
            }
        }
        val prog = simplified(cfg)
        Assertions.assertFalse(prog.hasSignedComparison())
        Assertions.assertTrue(verify(prog))
    }

    @ParameterizedTest
    @CsvSource("true, true", "false, false")
    fun `signed order of mixed-sign values`(negativeFirst: Boolean, expected: Boolean) {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                assume(CondOp.GE(r1, 1UL shl 63))
                assume(CondOp.LE(r1, ULong.MAX_VALUE))
                assume(CondOp.LT(r2, 1UL shl 63))
                if (negativeFirst) {
                    assert(CondOp.SLT(r1, r2))
                } else {
                    assert(CondOp.SLT(r2, r1))
                }
                exit()
            }
        }
        val prog = simplified(cfg)
        Assertions.assertFalse(prog.hasSignedComparison())
        Assertions.assertEquals(expected, verify(prog))
    }

    @Test
    fun `signed comparisons with a negative constant become unsigned`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                assume(CondOp.SLT(r1, -5))
                assert(CondOp.SLE(r1, -6))
                assert(CondOp.SLT(r1, 0))
                exit()
            }
        }
        val prog = simplified(cfg)
        Assertions.assertFalse(prog.hasSignedComparison())
        Assertions.assertTrue(verify(prog))
    }

    /**
        The sign of an `xor` against a zero held in a register, as in the overflow check of a signed add.  The bitwise
        `xor` is modeled only loosely, so this needs the rewrite to a comparison of the operands' signs.
     */
    @Test
    fun `sign of an xor is the xor of the signs`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                r3 = r1
                BinOp.XOR(r3, r2)
                r4 = 0
                assume(CondOp.SLT(r3, r4))
                assume(CondOp.SGE(r1, r4))
                assert(CondOp.SLT(r2, r4))
                exit()
            }
        }
        val prog = simplified(cfg)
        Assertions.assertFalse(prog.hasExpr { it is TACExpr.BinOp.BWXOr })
        Assertions.assertTrue(verify(prog))
    }
}
