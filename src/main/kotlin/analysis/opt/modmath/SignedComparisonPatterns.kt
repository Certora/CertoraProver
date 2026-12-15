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

package analysis.opt.modmath

import analysis.LTACSymbol
import analysis.dataflow.StrictDefAnalysis
import analysis.opt.PatternRewriter
import analysis.opt.PatternRewriter.Key.*
import analysis.patterns.PatternHelpers
import config.Config
import datastructures.stdcollections.*
import java.math.BigInteger
import utils.*
import vc.data.*

/**
    Rewrites signed comparisons of n-bit values sign-extended to 256 bits into unsigned comparisons of the n-bit values:

        x.sextBits(n) s< y.sextBits(n)  ~~>  (x'.isNeg(n) && y'.isNonNeg(n)) || (sameSign(n, x', y') && x' < y')
        x.sextBits(n) s<= y.sextBits(n) ~~>  (x'.isNeg(n) && y'.isNonNeg(n)) || (sameSign(n, x', y') && x' <= y')

        where x' = x.mod(2^n), y' = y.mod(2^n)

    Either side may instead be a constant that is the sign extension of an n-bit value, as other rewrites here leave
    behind in `x.sextBits(n) s< 0`.

    The comparison then needs neither the sign extensions nor 256-bit signed order, which the non-bitvector encodings
    model with case splits.  This won't help in bitvector mode, so the rewrites are off there.  Taking the operands
    `mod 2^n` keeps the rewrite exact whether or not they are already in range; where intervals show they are, those
    mods go away.
 */
internal fun PatternRewriter.signedComparisonHandlers(): List<PatternRewriter.PatternHandler> =
    signedOrderHandlers(
        name = "slt-sext-to-unsigned",
        signedRelation = { a, b -> a symmSLt b },
        unsignedOrder = { x, y -> x lt y },
        TACExpr.BinRel.Slt::class.java, TACExpr.BinRel.Sgt::class.java,
    ) + signedOrderHandlers(
        name = "sle-sext-to-unsigned",
        signedRelation = { a, b -> a symmSLe b },
        unsignedOrder = { x, y -> x le y },
        TACExpr.BinRel.Sle::class.java, TACExpr.BinRel.Sge::class.java,
    )

private val word256 = ConcreteModZm(256)

/** The n-bit value whose sign extension to 256 bits is [signExtended], if there is one. */
private fun ModZm.narrowSignExtended(signExtended: BigInteger): BigInteger? =
    word256 { signExtended.takeIf { it.inBounds }?.from2s() }
        ?.takeIf { it.inSignedBounds }
        ?.to2s()

/**
    The signed form of [unsignedOrder], a `<` or `<=` comparison of `x` and `y`, for values in `[0, 2^n)`: a negative
    `x` is below a non-negative `y`, and values of the same sign order the same either way.
 */
context(PatternHandlerContext, ModZm)
private fun signedOrder(x: ToTACExpr, y: ToTACExpr, unsignedOrder: TACExpr) =
    (x.isNeg() and y.isNonNeg()) or (sameSign(x, y) and unsignedOrder)

context(PatternHandlerContext, ModZm)
private fun ToTACExpr.narrowed() = mod(modulus.asTACExpr)

/**
    Whether [key] traces back to a constant.  The sign extension of a constant (or a copy of one) is left for
    `const-sext` to fold, so that the comparison is then seen against a plain constant: the constant handlers here,
    and the patterns that split the sign of a bitwise `and` or `xor` (which the solvers model only loosely), are
    tried on the next pass.
 */
context(PatternHandlerContext)
private fun isConst(key: PatternRewriter.Key<LTACSymbol>) = src(key) is StrictDefAnalysis.Source.Const

private fun PatternRewriter.signedOrderHandlers(
    name: String,
    signedRelation: PatternHelpers.(PI, PI) -> PI,
    unsignedOrder: PatternHandlerContext.(ToTACExpr, ToTACExpr) -> TACExpr,
    vararg relationClasses: Class<out TACExpr>,
): List<PatternRewriter.PatternHandler> {
    val bvMode = Config.Smt.UseBV.get()

    return listOf(
        PatternHandler(
            name = name,
            pattern = {
                signedRelation(lSym(A).sextEVM(c(C1)), lSym(B).sextEVM(c(C2)))
            },
            handle = {
                runIf(!bvMode && C1.n == C2.n && !isConst(A) && !isConst(B)) {
                    ModZm.fromEvmSignExtend(C1.n)?.run {
                        val x = sym(A).narrowed()
                        val y = sym(B).narrowed()
                        signedOrder(x, y, unsignedOrder(x, y))
                    }
                }
            },
            *relationClasses,
            regressionMessage = true
        ),
        PatternHandler(
            name = "$name-const-right",
            pattern = {
                signedRelation(lSym(A).sextEVM(c(C1)), c(C2))
            },
            handle = {
                runIf(!bvMode) {
                    ModZm.fromEvmSignExtend(C1.n)?.run {
                        narrowSignExtended(C2.n)?.let { c ->
                            val x = sym(A).narrowed()
                            val y = c.asTACExpr
                            signedOrder(x, y, unsignedOrder(x, y))
                        }
                    }
                }
            },
            *relationClasses,
            regressionMessage = true
        ),
        PatternHandler(
            name = "$name-const-left",
            pattern = {
                signedRelation(c(C2), lSym(A).sextEVM(c(C1)))
            },
            handle = {
                runIf(!bvMode) {
                    ModZm.fromEvmSignExtend(C1.n)?.run {
                        narrowSignExtended(C2.n)?.let { c ->
                            val x = c.asTACExpr
                            val y = sym(A).narrowed()
                            signedOrder(x, y, unsignedOrder(x, y))
                        }
                    }
                }
            },
            *relationClasses,
            regressionMessage = true
        ),
    )
}
