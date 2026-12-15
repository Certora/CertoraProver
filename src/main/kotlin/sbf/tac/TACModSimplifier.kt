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

package sbf.tac

import analysis.*
import analysis.CommandWithRequiredDecls.Companion.withDecls
import analysis.opt.PatternRewriter
import analysis.opt.PatternRewriter.Key.*
import analysis.opt.modmath.ModMathSimplifier
import analysis.opt.modmath.ModMathSimplifier.Companion.maybeFlipSign
import analysis.opt.modmath.isNeg
import analysis.opt.modmath.isNonNeg
import analysis.opt.modmath.sameSign
import analysis.opt.modmath.sextEVM
import com.certora.collect.*
import config.*
import datastructures.stdcollections.*
import evm.twoToThe
import instrumentation.transformers.*
import sbf.*
import sbf.cfg.SBF_IMPLAUSIBLE_MEM_ADDRESS
import tac.*
import utils.*
import vc.data.*
import vc.data.SimplePatchingProgram.Companion.patchForEach
import vc.data.tacexprutil.*
import verifier.*

/**
    Used to annotate expressions whose results are guaraneed to fit in 64 bits.  The reason string is for debugging
    purposes only.

    Note: this really is treated as meaning the expression cannot overflow, except in the case of addition or
    subtraction of a constant that is a 2's complement representation of a negative number, which we accomodate by
    flipping the operation to subtraction or addition of the negation of that constant.
 */
val CANNOT_OVERFLOW_64_REASON = tac.MetaKey<String>("sbf.tac.cannot.overflow")

/**
    ((x.sextBits(n) >>a (n-1)).mod(2^n) << n) + x ~~> x.sextBits(n).mod(2^(n*2))

    (For n <= 64)

    Unlike the other sign-extension patterns here, this one is an identity only where `x` has no bits set at or above
    bit `n`: the left side keeps those bits, while the right side discards them along with everything else the sign
    extension drops.  The pipeline that feeds us upholds that.  [TACModSimplifier] runs only under
    [SolanaConfig.TACSoundSignedMath], where [EagerMaskSbfTACBuilder] masks every arithmetic result back to 64 bits,
    and the two places that step outside the invariant restore it before anyone else can observe the value: the
    untruncated `SAFE_MATH` addition is truncated as soon as its overflow check has been made, and a `mod` dropped by
    `removeNoOverflow` leaves behind an assert (or, when optimistic, an assume) that the value was in range already.

    Shared with [TACMul128SignedOverflow]: the 64->128 sign extensions that feed an inline 128-bit multiply have to be
    in this normalized form before its partial products can be matched.  What lets the rewrites there be unconditional
    in the high words is the form this pattern produces, so they inherit the invariant above.
 */
internal fun PatternRewriter.sextWidenHandler() = PatternHandler(
    name = "sext-widen",
    pattern = {
        ((lSym(A).sextEVM(c(C1)) shra c(C2)).rem(c(C3)) shl c(C4)) + lSym(B)
    },
    handle = {
        ModZm.fromEvmSignExtend(C1.n)?.run {
            runIf(
                bitwidth <= 64 &&
                src(A) == src(B) &&
                C2.n == (bitwidth - 1).toBigInteger() &&
                C3.n == modulus &&
                C4.n == bitwidth.toBigInteger()
            ) {
                sym(A).sextEVM(C1.n.asTACExpr).mod(twoToThe(bitwidth * 2).asTACExpr)
            }
        }
    },
    TACExpr.Vec.Add.Binary::class.java,
    regressionMessage = true
)

/**
    The Solana use of [ModMathSimplifier], for TAC that implements 64-bit math using Bit256 operations.  On top of the
    shared rewrites, it uses the [CANNOT_OVERFLOW_64_REASON] annotations from the SBF front-end to drop the mods of
    pointer math, and recognizes inline signed 128-bit multiplies.
 */
object TACModSimplifier {
    private val optimistic = SolanaConfig.TACOptimisticOverflowOptimization.get()

    /** Whether [removeNoOverflow] may add asserts to a program. */
    val mayAddAsserts get() = SolanaConfig.TACSoundSignedMath.get() && !optimistic

    private val simplifier = ModMathSimplifier(
        wordWidths = setOf(64),
        cleanup = { removeUnusedAssignments(it, expensive = false) },
        extraNormalizePatterns = { listOf(
            /*
                (x + c).cannotOverflow64().mod(2^64) ~~> (x - (-c)).cannotOverflow64().mod(2^64)
                where c is a 2's complement representation of a negative number, of width 64

                Note that "cannot overflow" here really applies to the *normalized* expression; it's not saying that
                (x + c) cannot overflow, but rather that (x - (-c)) cannot overflow.  We have to allow this because
                the compiler actually emits pointer math like `p + -8`, which literally overflows, but semantically
                does not.
            */
            PatternHandler(
                name = "add-flip-sign-no-ovf-64",
                pattern = {
                    (lSym(A) + c(C1)).annotated(CANNOT_OVERFLOW_64_REASON).rem(c(modz64.modulus))
                },
                handle = {
                    with(modz64) {
                         maybeFlipSign(C1.n)?.let { flipped ->
                            (sym(A) sub flipped.asTACExpr)
                                .annotated(CANNOT_OVERFLOW_64_REASON, "Flipped sign")
                                .mod(modulus.asTACExpr)
                        }
                    }
                },
                TACExpr.BinOp.Mod::class.java,
                regressionMessage = true
            ),
        ) },
        extraSimplifyPatterns = {
            val bvMode = Config.Smt.UseBV.get()
            listOf(
                /*
                    Kept Solana-only here to preserve existing Solana behavior until #8902 removes these two rules
                    (they match unsigned Gt/Ge rather than signed Sgt/Sge), so Wasm does not run them.

                    Signed > ~~> unsigned > :
                    x.sextBits(n) s> y.sextBits(n) ~~> (x.isNonNeg(n) && y.isNeg(n)) || (sameSign(n, x, y) && x > y)
                 */
                PatternHandler(
                    name = "gt-signed-to-unsigned",
                    pattern = {
                        lSym(A).sextEVM(c(C1)) symmGt lSym(B).sextEVM(c(C2))
                    },
                    handle = {
                        // This transformation won't help in BV mode!
                        runIf(!bvMode && C1.n == C2.n) {
                            ModZm.fromEvmSignExtend(C1.n)?.run {
                                (sym(A).isNonNeg() and sym(B).isNeg()) or
                                    (sameSign(sym(A), sym(B)) and (sym(A) gt sym(B)))
                            }
                        }
                    },
                    TACExpr.BinRel.Gt::class.java, TACExpr.BinRel.Lt::class.java,
                    regressionMessage = true
                ),

                /*
                    Signed >= ~~> unsigned >= :
                    x.sextBits(n) s>= y.sextBits(n) ~~> (x.isNonNeg(n) && y.isNeg(n)) || (sameSign(n, x, y) && x >= y)
                 */
                PatternHandler(
                    name = "ge-signed-to-unsigned",
                    pattern = {
                        lSym(A).sextEVM(c(C1)) symmGe lSym(B).sextEVM(c(C2))
                    },
                    handle = {
                        // This transformation won't help in BV mode!
                        runIf(!bvMode && C1.n == C2.n) {
                            ModZm.fromEvmSignExtend(C1.n)?.run {
                                (sym(A).isNonNeg() and sym(B).isNeg()) or
                                    (sameSign(sym(A), sym(B)) and (sym(A) ge sym(B)))
                            }
                        }
                    },
                    TACExpr.BinRel.Ge::class.java, TACExpr.BinRel.Le::class.java,
                    regressionMessage = true
                ),

                sextWidenHandler(),
            )
        },
    )

    /**
        Transforms to be applied prior to loop unrolling.  See [ModMathSimplifier.preUnroll].
     */
    fun CoreTACProgram.Linear.simplifyModMathPreUnroll() = runIf(SolanaConfig.TACSoundSignedMath.get()) {
        simplifier.preUnroll(this) {
            mapIfAllowed(CoreToCoreTransformer(ReportTypes.MOD_MATH_FIND_MORE_POINTERS, ::findMorePointers))
            .map(CoreToCoreTransformer(ReportTypes.MOD_MATH_REMOVE_NO_OVERFLOW, ::removeNoOverflow))
            .map(CoreToCoreTransformer(ReportTypes.MOD_MATH_MUL128_OVERFLOW, TACMul128SignedOverflow::recognize))
        }
    } ?: this

    /**
        Transforms to be applied after loop unrolling.  See [ModMathSimplifier.postUnroll].
     */
    fun CoreTACProgram.Linear.simplifyModMathPostUnroll() = runIf(SolanaConfig.TACSoundSignedMath.get()) {
        simplifier.postUnroll(this)
    } ?: this

    private fun TACExpr.cannotOverflow64(): Pair<String, TACExpr>? =
        (this as? TACExpr.AnnotationExp<*>)
            ?.takeIf { it.annot.k == CANNOT_OVERFLOW_64_REASON }
            ?.let { it.annot.v as String to it.o }

    private fun CoreTACProgram.cleanup() = removeUnusedAssignments(this, expensive = false)

    /**
        When generating TAC, we used information from the pointer analysis to annotate pointer math with
        [CANNOT_OVERFLOW_64_REASON], so that we can assert/assume those operations won't overflow.  Here we do an extra
        search for pointer math we might have missed, using a dataflow analysis to back-propagate pointer-ness inferred
        from uses as memory access locations.
     */
    private fun findMorePointers(code: CoreTACProgram): CoreTACProgram {
        val graph = code.analysisCache.graph
        val mbc = MustBeConstantAnalysis(graph)
        val def = code.analysisCache.def

        // Back-propagate the "pointer-ness" of all variables through the program.  If a variable is used as the
        // location of a memory access, it is a "pointer".  If a pointer is computed by adding a constant to another
        // variable, then the other variable is also a pointer.  Any other computation of a pointer is treated as
        // opaque.
        val ptrAnalysis = object : TACCommandDataflowAnalysis<TreapSet<TACSymbol.Var>>(
            graph = graph,
            lattice = JoinLattice.ofJoin { a, b -> a union b },
            bottom = treapSetOf<TACSymbol.Var>(),
            dir = Direction.BACKWARD
        ) {
            override fun transformCmd(inState: TreapSet<TACSymbol.Var>, cmd: LTACCmd): TreapSet<TACSymbol.Var> {
                var outState = inState
                cmd.cmd.getLhs()?.let { outState -= it }
                outState += treapSetOfNotNull(
                    when (cmd.cmd) {
                        is TACCmd.Simple.DirectMemoryAccessCmd -> (cmd.cmd.loc as? TACSymbol.Var)
                        is TACCmd.Simple.AssigningCmd.AssignExpCmd -> runIf(cmd.cmd.lhs in inState) {
                            propagateTo(cmd.ptr, cmd.cmd.rhs) as? TACSymbol.Var
                        }
                        else -> null
                    }
                )
                return outState
            }

            // Given that [e] computes a location, find a variable in [e] which should also be considered a location.
            private fun propagateTo(where: CmdPointer, e: TACExpr): TACSymbol? = when (e) {
                is TACExpr.Sym -> mbc.mustBeConstantAt(where, e.s)?.let { TACSymbol.Const(it) } ?: e.s
                is TACExpr.AnnotationExp<*> -> propagateTo(where, e.o)
                is TACExpr.Vec.Add -> e.ls.map {
                    propagateTo(where, it) ?: return null
                }.singleOrNull {
                    it is TACSymbol.Var
                }
                is TACExpr.BinOp.Mod -> runIf(
                    e.o2 is TACExpr.Sym && mbc.mustBeConstantAt(where, e.o2.s) == modz64.modulus
                ) {
                    propagateTo(where, e.o1)
                }
                else -> null
            }

            init {
                runAnalysis()
            }
        }

        // Find assignments of the form: `a := b.mod(2^64)`, where `a` is a pointer according to the above analysis, and
        // annotate `b` to indicate that it cannot have overflowed.
        return code.parallelLtacStream().mapNotNull { (ptr, cmd) ->
            // Look for `a := b.mod(2^64)`
            if (cmd !is TACCmd.Simple.AssigningCmd.AssignExpCmd) { return@mapNotNull null }
            if (cmd.rhs !is TACExpr.BinOp.Mod) { return@mapNotNull null }
            if (cmd.rhs.o2 !is TACExpr.Sym) { return@mapNotNull null }
            if (mbc.mustBeConstantAt(ptr, cmd.rhs.o2.s) != modz64.modulus) { return@mapNotNull null }

            // Check if `a` is a pointer
            val a = cmd.lhs
            if (a !in ptrAnalysis.cmdIn[ptr].orEmpty()) { return@mapNotNull null }

            // Check if `b` is already annotated
            val b = cmd.rhs.o1 as? TACExpr.Sym.Var ?: return@mapNotNull null
            val locDef = def.defSitesOf(b.s, ptr).singleOrNull() ?: return@mapNotNull null
            val locDefCmd = graph.toCommand(locDef) as? TACCmd.Simple.AssigningCmd.AssignExpCmd ?: return@mapNotNull null
            if (locDefCmd.rhs is TACExpr.AnnotationExp<*>) { return@mapNotNull null }

            // Rewrite `b.mod(2^64) ~~> b.cannotOverflow64().mod(2^64)
            ptr to TXF {
                b.annotated(CANNOT_OVERFLOW_64_REASON, "inferred pointer").mod(modz64.modulus.asTACExpr)
            }.let { ExprUnfolder.unfoldTo(it, a, cmd.meta) }
        }.patchForEach(code) { (ptr, cmds) -> replaceCommand(ptr, cmds) }
    }

    /**
        For any expression annotated with [CANNOT_OVERFLOW_64_REASON], we add an assert/assume that the expression's
        result is indeed within bounds.  We also add asserts/assumes that any memory access locations are in the range
        of plausible memory addresses. Finally, we remove the mod operations on any expression annotated with
        [CANNOT_OVERFLOW_64_REASON], since they are redundant.
     */
    private fun removeNoOverflow(code: CoreTACProgram): CoreTACProgram {
        @Suppress("NAME_SHADOWING")
        var code = code

        // Add asserts/assumes for any annotated expressions
        code = code.parallelLtacStream().mapNotNull { (ptr, cmd) ->
            if (cmd !is TACCmd.Simple.AssigningCmd.AssignExpCmd) { return@mapNotNull null }
            val (reason, exp) = cmd.rhs.cannotOverflow64() ?: return@mapNotNull null

            val cond = TXF { exp le modz64.maxUnsigned }
            val condVar = TACKeyword.TMP(Tag.Bool)
            val msg = "Cannot overflow: $reason"
            val meta = MetaMap(TACMeta.REMOVABLE_IF_TRIVIAL)

            ptr to listOf(
                TACCmd.Simple.AssigningCmd.AssignExpCmd(condVar, cond),
                if (optimistic) {
                    TACCmd.Simple.AssumeCmd(condVar, msg, meta)
                } else {
                    TACCmd.Simple.AssertCmd(
                        condVar,
                        msg,
                        meta + (TACMeta.GENERATED_ASSERT_KIND to GeneratedAssertKind.CANNOT_OVERFLOW)
                    )
                }
            ).withDecls(condVar)
        }.patchForEach(code) { (ptr, cmds) -> addBefore(ptr, cmds) }

        // For each memory access, assume the address is within the range of plausible addresses.
        code = code.parallelLtacStream().mapNotNull { (ptr, cmd) ->
            if (cmd !is TACCmd.Simple.DirectMemoryAccessCmd) { return@mapNotNull null }
            val loc = cmd.loc as? TACSymbol.Var ?: return@mapNotNull null

            ptr to ExprUnfolder.unfoldPlusOneCmd(
                "boundedLoc",
                TXF { safeMathNarrowAssuming(loc.asSym(), Tag.Bit256, SBF_IMPLAUSIBLE_MEM_ADDRESS.toBigInteger()) },
                cmd.meta,
                { cmd.withLoc(it.s) }
            )
        }.patchForEach(code) { (ptr, cmds) -> replaceCommand(ptr, cmds) }

        // Remove the mod operations on any annotated expressions
        code = PatternRewriter.rewrite(
            code,
            repeat = 1,
            patternList = { listOf(
                /*
                    x.cannotOverflow64().mod(2^64) ~~> x
                */
                PatternHandler(
                    name = "no-ovf",
                    pattern = {
                        lSym(A).annotated(CANNOT_OVERFLOW_64_REASON).rem(c(modz64.modulus))
                    },
                    handle = {
                        sym(A)
                    },
                    TACExpr.BinOp.Mod::class.java
                ),
            )}
        )

        return code.cleanup()
    }
}
