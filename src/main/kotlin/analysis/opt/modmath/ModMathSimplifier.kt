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

import analysis.opt.PatternRewriter
import analysis.opt.PatternRewriter.Key.*
import analysis.patterns.PatternHelpers
import config.*
import datastructures.stdcollections.*
import java.math.BigInteger
import utils.*
import vc.data.*
import verifier.*
import wasm.analysis.intervals.IntervalBasedExprSimplifier

internal typealias PI = analysis.PatternMatcher.Pattern<analysis.patterns.Info>
internal typealias PatternHandlerContext = PatternRewriter.PatternHandler.Context
internal typealias PatternList = PatternRewriter.() -> List<PatternRewriter.PatternHandler>

/** Matches a SignExtend expression, with the EVM-style size argument [n] */
context(PatternHelpers)
internal fun PI.sextEVM(n: PI) = n.signExtend(this)

/** Produces a SignExtend expression with the EVM-style size argument [n] */
context(PatternHandlerContext)
internal fun ToTACExpr.sextEVM(n: ToTACExpr) = SignExtend(n.toTACExpr(), this.toTACExpr())

/** Produces a SignExtend expression with the bit width [n] (which must be a multiple of 8 and less than 256) */
context(PatternHandlerContext)
internal fun ToTACExpr.sextBits(n: Int): TACExpr {
    require(n in 0..<256 && n % 8 == 0)
    return SignExtend(((n / 8) - 1).asTACExpr, this.toTACExpr())
}

context(PatternHandlerContext, ModZm)
internal fun ToTACExpr.isNeg() = this gt maxSigned.asTACExpr
context(PatternHandlerContext, ModZm)
internal fun ToTACExpr.isNonNeg() = this le maxSigned.asTACExpr
context(PatternHandlerContext, ModZm)
internal fun sameSign(o1: ToTACExpr, o2: ToTACExpr) = o1.isNonNeg() eq o2.isNonNeg()

/**
    Attempts to minimize the use of the Mod operator in TAC expressions that implement fixed-width math using Bit256
    operations.

    The input must keep every value of a [wordWidths] integer type in `[0, 2^w)`, with each wrapping operation followed
    by a `mod 2^w`.

    [extraNormalizePatterns] are applied along with the shared normalization patterns.  [extraSimplifyPatterns] are
    tried after the shared simplification patterns, but before the final sign-mask pattern, which must stay last.

    [cleanup] runs after normalization and after simplification, to drop what the rewrites left unused.  A front-end
    whose program still holds commands that read variables they do not declare (such as summaries that have yet to be
    materialized) must not erase assignments here.
 */
class ModMathSimplifier(
    private val wordWidths: Set<Int>,
    private val cleanup: (CoreTACProgram) -> CoreTACProgram,
    private val extraNormalizePatterns: PatternList = { emptyList() },
    private val extraSimplifyPatterns: PatternList = { emptyList() },
) {
    init {
        require(wordWidths.all { it in 1..<256 }) { "Unsupported word widths: $wordWidths" }
    }

    /**
        Transforms to be applied prior to loop unrolling.  We do this before unrolling because the unroller may have
        a better chance of guessing loop constants if we can eliminate the mod operations first.

        [frontEndStages] runs between normalization and simplification.
     */
    fun preUnroll(
        code: CoreTACProgram.Linear,
        frontEndStages: CoreTACProgram.Linear.() -> CoreTACProgram.Linear = { this },
    ): CoreTACProgram.Linear =
        code.map(CoreToCoreTransformer(ReportTypes.MOD_MATH_NORMALIZE, ::normalize))
            .frontEndStages()
            .map(CoreToCoreTransformer(ReportTypes.MOD_MATH_SIMPLIFY, ::simplify))
            .mapIfAllowed(
                CoreToCoreTransformer(ReportTypes.MOD_MATH_INTERVALS_SIMPLIFY, IntervalBasedExprSimplifier::analyze)
            )

    /**
        Transforms to be applied after loop unrolling.  We do this after unrolling because we may have more visibility
        into the expressions, allowing for further simplifications.
     */
    fun postUnroll(code: CoreTACProgram.Linear): CoreTACProgram.Linear =
        code.mapIfAllowed(CoreToCoreTransformer(ReportTypes.MOD_MATH_SIMPLIFY, ::simplify))

    /**
        Unfolds expressions that we will need to analyze, and normalizes expressions over constant negative values
        to use constant positive values instead (so they are less likely to overflow).

        This transform must be applied before the others.
     */
    private fun normalize(code: CoreTACProgram): CoreTACProgram =
        PatternRewriter.rewrite(
            code,
            repeat = 1,
            patternList = { listOf(
                /*
                    (x + c).mod(2^n) ~~> (x - abs(c)).mod(2^n)
                    where c is a 2's complement representation of a negative number, of width n
                */
                PatternHandler(
                    name = "add-flip-sign",
                    pattern = {
                        (lSym(A) + c(C1)).rem(c(C2))
                    },
                    handle = {
                        ModZm.fromMod(C2.n)?.run {
                            maybeFlipSign(C1.n)?.let { flipped ->
                                (sym(A) sub flipped.asTACExpr).mod(modulus.asTACExpr)
                            }
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    (x - c).mod(2^n) ~~> (x + (-c)).mod(2^n)
                    where c is a 2's complement representation of a negative number, of width n
                */
                PatternHandler(
                    name = "sub-flip-sign",
                    pattern = {
                        (lSym(A) - c(C1)).rem(c(C2))
                    },
                    handle = {
                        ModZm.fromMod(C2.n)?.run {
                            maybeFlipSign(C1.n)?.let { flipped ->
                                (sym(A) add flipped.asTACExpr).mod(modulus.asTACExpr)
                            }
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),
            ) + extraNormalizePatterns() + listOf(
                /*
                    (-1 * x).mod(2^n) ~~> (x.mod(2^n) == 0) ? 0 : (2^n - x.mod(2^n))
                */
                PatternHandler(
                    name = "neg-mod",
                    pattern = {
                        (c(C1) * lSym(A)).rem(c(C2))
                    },
                    handle = {
                        ModZm.fromMod(C2.n)?.run {
                            maybeFlipSign(C1.n)?.takeIf { it == BigInteger.ONE }?.let {
                                ite(
                                    sym(A).mod(modulus.asTACExpr) eq Zero,
                                    Zero,
                                    modulus.asTACExpr sub sym(A).mod(modulus.asTACExpr)
                                )
                            }
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),
            ) }
        ).let(cleanup)

    /**
        Simplifies expressions involving mod, using algebraic identities.  We apply these identities repeatedly (up to a
        configurable number of steps) to simplify complex expressions.

        This transform assumes the input code has already been normalized.
     */
    private fun simplify(code: CoreTACProgram): CoreTACProgram {
        @Suppress("NAME_SHADOWING")
        var code = code
        code = PatternRewriter.rewrite(
            code,
            repeat = Config.ModMathSimplificationSteps.get(),
            patternList = { listOf(
                /*
                    (x + y).mod() < x ~~> (x.mod(m) + y.mod(m)) >= m
                */
                PatternHandler(
                    name = "add-ovf-1",
                    pattern = {
                        (lSym(A) + lSym(B)).rem(c(C1)) symmLt lSym(C)
                    },
                    handle = {
                        runIf(src(A) == src(C)) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            (x.mod(m) intAdd y.mod(m)) ge m
                        }
                    },
                    TACExpr.BinRel.Gt::class.java, TACExpr.BinRel.Lt::class.java,
                    regressionMessage = true
                ),

                /*
                    (x + y).mod(m) >= x ~~> (x.mod(m) + y.mod(m)) < m
                */
                PatternHandler(
                    name = "add-ovf-2",
                    pattern = {
                        (lSym(A) + lSym(B)).rem(c(C1)) symmGe lSym(C)
                    },
                    handle = {
                        runIf(src(A) == src(C)) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            (x.mod(m) intAdd y.mod(m)) lt m
                        }
                    },
                    TACExpr.BinRel.Ge::class.java, TACExpr.BinRel.Le::class.java,
                    regressionMessage = true
                ),

                /*
                    (x - y).mod(m) > x ~~> x.mod(m) < y.mod(m)
                */
                PatternHandler(
                    name = "sub-ovf-1",
                    pattern = {
                        (lSym(A) - lSym(B)).rem(c(C1)) symmGt lSym(C)
                    },
                    handle = {
                        runIf(src(A) == src(C)) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            x.mod(m) lt y.mod(m)
                        }
                    },
                    TACExpr.BinRel.Gt::class.java, TACExpr.BinRel.Lt::class.java,
                    regressionMessage = true
                ),

                /*
                    (x - y).mod(m) <= x ~~> x.mod(m) >= y.mod(m)
                */
                PatternHandler(
                    name = "sub-ovf-2",
                    pattern = {
                        (lSym(A) - lSym(B)).rem(c(C1)) symmLe lSym(C)
                    },
                    handle = {
                        runIf(src(A) == src(C)) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            x.mod(m) ge y.mod(m)
                        }
                    },
                    TACExpr.BinRel.Ge::class.java, TACExpr.BinRel.Le::class.java,
                    regressionMessage = true
                ),

                /*
                    c.sextEVM(n) ~~> (compute the sign-extension of c)
                        (This allows matching other patterns on the next pass)
                 */
                PatternHandler(
                    name = "const-sext",
                    pattern = {
                        c(C1).sextEVM(c(C2))
                    },
                    handle = {
                        runIf(C2.n in 0.toBigInteger()..31.toBigInteger()) {
                            ModZm.evmSignExtend(C2.n, C1.n).asTACExpr
                        }
                    },
                    TACExpr.BinOp.SignExtend::class.java,
                    regressionMessage = true
                ),

                /*
                    (x & y).sextEVM(n) < 0 ~~> (x.sextEVM(n) < 0) && (y.sextEVM(n) < 0)
                 */
                PatternHandler(
                    name = "and-sext-lt",
                    pattern = {
                        (lSym(A) bwAnd lSym(B)).sextEVM(c(C1)) symmSLt c(0)
                    },
                    handle = {
                        val x = sym(A)
                        val y = sym(B)
                        val n = C1.n.asTACExpr
                        (x.sextEVM(n) sLt Zero) and (y.sextEVM(n) sLt Zero)
                    },
                    TACExpr.BinRel.Slt::class.java, TACExpr.BinRel.Sgt::class.java,
                    regressionMessage = true
                ),

                /*
                    (x & y).sextEVM(n) >= 0 ~~> !(x.sextEVM(n) < 0) || !(y.sextEVM(n) < 0)
                 */
                PatternHandler(
                    name = "and-sext-ge",
                    pattern = {
                        (lSym(A) bwAnd lSym(B)).sextEVM(c(C1)) symmSGe c(0)
                    },
                    handle = {
                        val x = sym(A)
                        val y = sym(B)
                        val n = C1.n.asTACExpr
                        not(x.sextEVM(n) sLt Zero) or not(y.sextEVM(n) sLt Zero)
                    },
                    TACExpr.BinRel.Sge::class.java, TACExpr.BinRel.Sle::class.java,
                    regressionMessage = true
                ),

                /*
                    (x xor y).sextEVM(n) < 0 ~~> (x.sextEVM(n) < 0) != (y.sextEVM(n) < 0)
                 */
                PatternHandler(
                    name = "xor-sext-lt",
                    pattern = {
                        (lSym(A) xor lSym(B)).sextEVM(c(C1)) symmSLt c(0)
                    },
                    handle = {
                        val x = sym(A)
                        val y = sym(B)
                        val n = C1.n.asTACExpr
                        (x.sextEVM(n) sLt Zero) neq (y.sextEVM(n) sLt Zero)
                    },
                    TACExpr.BinRel.Slt::class.java, TACExpr.BinRel.Sgt::class.java,
                    regressionMessage = true
                ),

                /*
                    (x xor y).sextEVM(n) >= 0 ~~> (x.sextEVM(n) < 0) == (y.sextEVM(n) < 0)
                 */
                PatternHandler(
                    name = "xor-sext-ge",
                    pattern = {
                        (lSym(A) xor lSym(B)).sextEVM(c(C1)) symmSGe c(0)
                    },
                    handle = {
                        val x = sym(A)
                        val y = sym(B)
                        val n = C1.n.asTACExpr
                        (x.sextEVM(n) sLt Zero) eq (y.sextEVM(n) sLt Zero)
                    },
                    TACExpr.BinRel.Sge::class.java, TACExpr.BinRel.Sle::class.java,
                    regressionMessage = true
                ),

                /*
                    x.sextBits(n) <=(unsigned) maxSigned ~~> !(x.sextBits(n) <(signed) 0)
                 */
                PatternHandler(
                    name = "sext-unsigned-le-max",
                    pattern = {
                        lSym(A).sextEVM(c(C1)) symmLe c(C2)
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.run {
                            runIf(C2.n == maxSigned) {
                                not(sym(A).sextEVM(C1.n.asTACExpr) sLt Zero)
                            }
                        }
                    },
                    TACExpr.BinRel.Le::class.java, TACExpr.BinRel.Gt::class.java,
                    regressionMessage = true
                ),

                /*
                    (x.sextBits(n) shra (n-1)).mod(2^n) xor minSigned2s(n)
                        ~~> ite(x.sextBits(n) < 0, maxSigned(n), minSigned2s(n))
                 */
                PatternHandler(
                    name = "sext-shr-xor-1",
                    pattern = {
                        ((lSym(A).sextEVM(c(C1)) shra c(C2)).rem(c(C3)) xor c(C4))
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.run {
                            runIf(
                                C2.n == (bitwidth - 1).toBigInteger() &&
                                C3.n == modulus &&
                                C4.n == minSigned2s
                            ) {
                                ite(
                                    sym(A).sextEVM(C1.n.asTACExpr) sLt Zero,
                                    maxSigned.asTACExpr,
                                    minSigned2s.asTACExpr
                                )
                            }
                        }
                    },
                    TACExpr.BinOp.BWXOr::class.java,
                    regressionMessage = true
                ),

                /*
                    (x.sextBits(n) shra (n-1)).mod(2^n) xor maxSigned(n)
                        ~~> ite(x <= maxSigned(n), maxSigned(n), minSigned2s(n))
                 */
                PatternHandler(
                    name = "sext-shr-xor-2",
                    pattern = {
                        ((lSym(A).sextEVM(c(C1)) shra c(C2)).rem(c(C3)) xor c(C4))
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.run {
                            runIf(
                                C2.n == (bitwidth - 1).toBigInteger() &&
                                C3.n == modulus &&
                                C4.n == maxSigned
                            ) {
                                ite(
                                    sym(A).sextEVM(C1.n.asTACExpr) le maxSigned.asTACExpr,
                                    maxSigned.asTACExpr,
                                    minSigned2s.asTACExpr
                                )
                            }
                        }
                    },
                    TACExpr.BinOp.BWXOr::class.java,
                    regressionMessage = true
                ),

                /*
                    (x.sextBits(n) shra (n-1)).mod(2^n) xor maxUnsigned(n)
                        ~~> ite(x.sextBits(n) < 0, 0, maxUnsigned(n))

                    The complement of the sign mask, which `saturating_mul` uses to build the low words of the
                    saturated result.
                 */
                PatternHandler(
                    name = "sext-shr-xor-3",
                    pattern = {
                        ((lSym(A).sextEVM(c(C1)) shra c(C2)).rem(c(C3)) xor c(C4))
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.run {
                            runIf(
                                C2.n == (bitwidth - 1).toBigInteger() &&
                                C3.n == modulus &&
                                C4.n == maxUnsigned
                            ) {
                                ite(
                                    sym(A).sextEVM(C1.n.asTACExpr) sLt Zero,
                                    Zero,
                                    maxUnsigned.asTACExpr
                                )
                            }
                        }
                    },
                    TACExpr.BinOp.BWXOr::class.java,
                    regressionMessage = true
                ),

                /*
                    Bit-twiddling magic implementation of `unsigned_abs`:

                    ((x xor (x.sextBits(n) shra (n-1)).mod(2^n)) - (x.sextBits(n) shra (n-1)).mod(2^n)).mod(2^n)
                      ~~> ite(x.mod(2^n) <= maxSigned(n), x, 2^n - x).mod(2^n)
                 */
                PatternHandler(
                    name = "bit-twiddling-unsigned-abs",
                    pattern = {
                        (
                            (lSym(A) xor (lSym(B).sextEVM(c(C1)) shra c(C2)).rem(c(C3))) -
                                (lSym(C).sextEVM(c(C4)) shra c(C5)).rem(c(C6))
                        ).rem(c(C7))
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.run {
                            runIf(
                                listOf(src(A), src(B), src(C)).allSame() &&
                                C1.n == C4.n &&
                                C2.n == (bitwidth - 1).toBigInteger() &&
                                C3.n == modulus &&
                                C5.n == (bitwidth - 1).toBigInteger() &&
                                C6.n == modulus &&
                                C7.n == modulus
                            ) {
                                ite(
                                    sym(A).mod(modulus.asTACExpr) le maxSigned.asTACExpr,
                                    sym(A),
                                    (modulus.asTACExpr sub sym(A))
                                ).mod(modulus.asTACExpr)
                            }
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    ((x << s).mod(2^n).sextBits(n) >> s).mod(2^n) ~~> x.sextBits(n-s).mod(2^n)

                        where s < n and s is a multiple of 8
                */
                PatternHandler(
                    name = "shl-mod-signext",
                    pattern = {
                        ((lSym(A) shl c(C1)).rem(c(C2)).sextEVM(c(C3)) shra c(C4)).rem(c(C5))
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C3.n)?.run {
                            runIf(
                                C1.n == C4.n &&
                                C2.n == modulus &&
                                C5.n == modulus &&
                                C1.n < bitwidth.toBigInteger() &&
                                C1.n.mod(8.toBigInteger()) == BigInteger.ZERO
                            ) {
                                sym(A).sextBits(bitwidth - C1.n.toInt()).mod(modulus.asTACExpr)
                            }
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    x.sextBits(n).mod(2^m) <= maxSigned(m) ~~> x.mod(2^n) <= maxSigned(n)
                       where m >= n
                */
                PatternHandler(
                    name = "signext-mod-sign",
                    pattern = {
                        lSym(A).sextEVM(c(C1)).rem(c(C2)) symmLe c(C3)
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.let { modzN ->
                            ModZm.fromMod(C2.n)?.let { modzM ->
                                runIf(
                                    modzM.bitwidth >= modzN.bitwidth &&
                                    C3.n == modzM.maxSigned
                                ) {
                                    sym(A).mod(modzN.modulus.asTACExpr) le modzN.maxSigned.asTACExpr
                                }
                            }
                        }
                    },
                    TACExpr.BinRel.Ge::class.java, TACExpr.BinRel.Le::class.java,
                    regressionMessage = true
                ),

                /*
                    x.sextBits(n).mod(2^m) > 0 ~~> x.mod(2^n) > 0
                        where m >= n
                */
                PatternHandler(
                    name = "signext-mod-nonzero",
                    pattern = {
                        lSym(A).sextEVM(c(C1)).rem(c(C2)) symmGt c(0)
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.let { modzN ->
                            ModZm.fromMod(C2.n)?.let { modzM ->
                                runIf(
                                    modzM.bitwidth >= modzN.bitwidth
                                ) {
                                    sym(A).mod(modzN.modulus.asTACExpr) gt Zero
                                }
                            }
                        }
                    },
                    TACExpr.BinRel.Gt::class.java, TACExpr.BinRel.Lt::class.java,
                    regressionMessage = true
                ),

                /*
                    x.mod(2^n) & maxUnsigned(n) ~~> x & maxUnsigned(n)
                */
                PatternHandler(
                    name = "mod-and",
                    pattern = {
                        lSym(A).rem(c(C1)) bwAnd c(C2)
                    },
                    handle = {
                        ModZm.fromMod(C1.n)?.run {
                            runIf(C2.n == maxUnsigned) {
                                sym(A) bwAnd maxUnsigned.asTACExpr
                            }
                        }
                    },
                    TACExpr.BinOp.BWAnd::class.java,
                    regressionMessage = true
                ),

                /*
                    x.mod(m).mod(m) ~~> x.mod(m)
                */
                PatternHandler(
                    name = "mod-mod",
                    pattern = {
                        lSym(A).rem(c(C1)).rem(c(C2))
                    },
                    handle = {
                        runIf(C1.n == C2.n) {
                            val x = sym(A)
                            val m = C1.n.asTACExpr
                            x.mod(m)
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    (x.mod(m) + y).mod(m) ~~> (x + y).mod(m)
                    (x + y.mod(m)).mod(m) ~~> (x + y).mod(m)
                */
                PatternHandler(
                    name = "mod-add-simplify",
                    pattern = {
                        (lSym(A).rem(c(C1)) + lSym(B)).rem(c(C2))
                    },
                    handle = {
                        runIf(C1.n == C2.n) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            (x add y).mod(m)
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    (x.mod(m) - y).mod(m) ~~> (x - y).mod(m)
                */
                PatternHandler(
                    name = "mod-sub-simplify",
                    pattern = {
                        ((lSym(A).rem(c(C1)) - lSym(B)).rem(c(C2)))
                    },
                    handle = {
                        runIf(C1.n == C2.n) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            (x sub y).mod(m)
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    (x - y.mod(m)).mod(m) ~~> (x - y).mod(m)
                */
                PatternHandler(
                    name = "mod-sub-simplify",
                    pattern = {
                        ((lSym(A) - lSym(B).rem(c(C1))).rem(c(C2)))
                    },
                    handle = {
                        runIf(C1.n == C2.n) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            (x sub y).mod(m)
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    (x.mod(m) * y).mod(m) ~~> (x * y).mod(m)
                    (x * y.mod(m)).mod(m) ~~> (x * y).mod(m)
                */
                PatternHandler(
                    name = "mod-mul-simplify",
                    pattern = {
                        (lSym(A).rem(c(C1)) * lSym(B)).rem(c(C2))
                    },
                    handle = {
                        runIf(C1.n == C2.n) {
                            val x = sym(A)
                            val y = sym(B)
                            val m = C1.n.asTACExpr
                            (x mul y).mod(m)
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),

                /*
                    (x.mod(m) - c).mod(m) == 0 ~~> x.mod(m) == c.mod(m)
                */
                PatternHandler(
                    name = "mod-sub-eq-simplify",
                    pattern = {
                        (lSym(A).rem(c(C1)) - c(C2)).rem(c(C3)) eq c(0)
                    },
                    handle = {
                        runIf(C1.n == C3.n) {
                            val x = sym(A)
                            val m = C1.n.asTACExpr
                            val c = C2.n.asTACExpr
                            x.mod(m) eq c.mod(m)
                        }
                    },
                    TACExpr.BinRel.Eq::class.java,
                    regressionMessage = true
                ),
            ) +
            // Must stay after `and-sext-*` / `xor-sext-*`: the `-const-*` handlers also match
            // `(x & y).sext(n) s< 0` and `(x ^ y).sext(n) s< 0`, which would prevent splitting the bitwise op.
            signedComparisonHandlers() + extraSimplifyPatterns() + listOf(
                /*
                    (x.sextBits(n) >>a (n-1)).mod(2^n) ~~> ite(x.sextBits(n) < 0, maxUnsigned(n), 0)

                    The sign mask is built from an arithmetic shift of a sign extension, which the uninterpreted
                    bitwise encoding only models loosely.  As an ite over a comparison it is exact, and the
                    comparison is something the patterns above can go on to simplify.

                    This has to stay last: several patterns above match this same shape as a subterm, and a command
                    only reaches this one if none of them rewrote it.
                 */
                PatternHandler(
                    name = "sign-mask",
                    pattern = {
                        (lSym(A).sextEVM(c(C1)) shra c(C2)).rem(c(C3))
                    },
                    handle = {
                        ModZm.fromEvmSignExtend(C1.n)?.run {
                            runIf(
                                C2.n == (bitwidth - 1).toBigInteger() &&
                                C3.n == modulus
                            ) {
                                ite(
                                    sym(A).sextEVM(C1.n.asTACExpr) sLt Zero,
                                    maxUnsigned.asTACExpr,
                                    Zero
                                )
                            }
                        }
                    },
                    TACExpr.BinOp.Mod::class.java,
                    regressionMessage = true
                ),
            ) }
        )

        // Apply each pattern at most once per `simplify` pass (`repeat = 1`), since the fallback branch keeps the
        // shift and would otherwise expand recursively within a pass.  Because `simplify` runs both pre- and
        // post-unroll, an uneliminated shift (e.g., a 64-bit `x >> 31` when `wordWidths` includes 32) can still be
        // expanded once per pass.
        code = PatternRewriter.rewrite(
            code,
            repeat = 1,
            patternList = {
                wordWidths.map { width ->
                    val word = ConcreteModZm(width)
                    val signBit = width - 1
                    /*
                        x >> (w-1) ~~> (x >= 2^w) ? (x >> (w-1)) : (x >= 2^(w-1)) ? 1 : 0

                        (This looks worse, but the interval rewriter will be able to eliminate the outer `ite` in most
                        cases)
                    */
                    PatternHandler(
                        name = "shr$signBit-to-ite",
                        pattern = {
                            lSym(A) shr c(signBit)
                        },
                        handle = {
                            ite(
                                sym(A) ge word.modulus.asTACExpr,
                                sym(A) shiftRLog signBit.asTACExpr,
                                ite(
                                    sym(A) ge (word.modulus / 2).asTACExpr,
                                    One,
                                    Zero
                                )
                            )
                        },
                        TACExpr.BinOp.ShiftRightLogical::class.java,
                        regressionMessage = true
                    )
                }
            }
        )
        return cleanup(code)
    }

    companion object {
        /**
            If [encoded] is the [ModZm] 2's complement representation of a negative number, returns that number's
            magnitude.  Adding or subtracting the magnitude instead of the encoding keeps the result from overflowing,
            which is hard for solvers.
         */
        fun ModZm.maybeFlipSign(encoded: BigInteger): BigInteger? =
            encoded.takeIf { it.inBounds }?.from2s()?.takeIf { it < BigInteger.ZERO }?.let { -it }
    }
}
