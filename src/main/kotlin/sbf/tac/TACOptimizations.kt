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

import analysis.controlflow.InfeasiblePaths
import analysis.loop.LoopHoistingOptimization
import analysis.opt.*
import analysis.opt.bytemaps.optimizeBytemaps
import analysis.opt.inliner.GlobalInliner
import analysis.opt.intervals.IntervalsRewriter
import analysis.opt.overflow.OverflowPatternRewriter
import analysis.split.BoolOptimizer
import config.Config
import config.ReportTypes
import instrumentation.transformers.FilteringFunctions
import instrumentation.transformers.SimpleConstantVariableRemover
import instrumentation.transformers.TACDSA
import instrumentation.transformers.optimizeAssignments
import log.*
import optimizer.Pruner
import rules.assumeAssertsOfSatisfyRule
import sbf.SolanaConfig
import sbf.dwarf.DWARFEdgeLabelAnnotator
import sbf.support.timeIt
import sbf.tac.TACModSimplifier.simplifyModMathPreUnroll
import sbf.tac.TACModSimplifier.simplifyModMathPostUnroll
import spec.rules.EcosystemAgnosticRule
import tac.DumpTime
import utils.*
import vc.data.CoreTACProgram
import vc.data.TACBuiltInFunction
import vc.data.TACExpr
import vc.data.tacexprutil.ExprUnfolder.Companion.unfoldAll
import vc.data.tacexprutil.TACExprUtils.contains
import verifier.BlockMerger
import verifier.CoreToCoreTransformer
import verifier.SimpleMemoryOptimizer
import datastructures.stdcollections.*

/**
 * Rewrites a bitwise or of operands with disjoint known bits into an addition, which the integer encodings model
 * exactly. SBF splits wide shifts into such ors: the low word of a u128 `x >> k` is `(lo >> k) | (hi << (64 - k))`.
 * Must run before any [IntervalsRewriter], including the one the verifier runs at every optimization level, which
 * turns a shift left into a multiplication whose known low zero bits [TernarySimplifier] can no longer see.
 */
private val ternarySimplifier = CoreToCoreTransformer(ReportTypes.TERNARY_OPTIMIZE) {
    TernarySimplifier.simplify(it, afterSummarization = true, forbiddenVars = emptySet())
}

fun solanaOptimize(coreTAC: CoreTACProgram, rule: EcosystemAgnosticRule): CoreTACProgram {
    val optCoreTAC = timeIt("[${rule.ruleIdentifier}]", "TAC optimizations") {
        val levelZeroOptCoreTac = levelZeroOptimizations(coreTAC, rule.isSatisfyRule)
        if (SolanaConfig.UseLegacyTACOpt.get()) {
            legacyOptimize(levelZeroOptCoreTac)
        } else {
            optimize(levelZeroOptCoreTac)
        }
    }

    DWARFEdgeLabelAnnotator.printDebugAnnotatorStats(optCoreTAC, "After TAC optimizations")
    return optCoreTAC
}

fun optimize(coreTAC: CoreTACProgram): CoreTACProgram {
    val optLevel = SolanaConfig.TACOptLevel.get()
    val optTACProgram = CoreTACProgram.Linear(coreTAC)
    // constant propagation + cleanup + merging blocks
    .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.PROPAGATOR_SIMPLIFIER) {
        ConstantPropagatorAndSimplifier(it).rewrite().let {
            optimizeAssignments(it, FilteringFunctions.default(it))
        }.let(BlockMerger::mergeBlocks)
    })
        // early, so that every pass from here on can use what failing a last assert says
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.LAST_ASSERTS_AS_ASSUMES, LastAssertsAsAssumes::rewrite))
        // we don't fold diamonds with assumes in them, because it creates assumes with disjunctions, and
        // `IntervalsCalculator` can't work well with those.
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.OPTIMIZE_DIAMONDS) { DiamondSimplifier.simplifyDiamonds(it, iterative = true, allowAssumes = false) })
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.OPTIMIZE_BOOL_VARIABLES) { c -> BoolOptimizer(c).go() })
        // constant propagation + cleanup + merging blocks
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.PROPAGATOR_SIMPLIFIER) {
            ConstantPropagatorAndSimplifier(it).rewrite().let {
                optimizeAssignments(it, FilteringFunctions.default(it))
            }.let(BlockMerger::mergeBlocks)
        })
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.NEGATION_NORMALIZER) { NegationNormalizer(it).rewrite() })
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.PATTERN_REWRITER) { PatternRewriter.rewrite(it, PatternRewriter::earlyPatternsList) })
        // We remove unused map writes. It might also help the map scalarizer if a dead write does not have a constant index
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.REMOVE_UNUSED_WRITES, SimpleMemoryOptimizer::removeUnusedWrites))
        .mapIf(optLevel >= 3, CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
            IntervalsRewriter.rewrite(it, handleLeinoVars = false, removeRemovableAsserts = true).let {
                optimizeAssignments(it, FilteringFunctions.default(it))
            }.let(BlockMerger::mergeBlocks)
        })
        .mapIf(optLevel >= 2, CoreToCoreTransformer(ReportTypes.BYTEMAP_OPTIMIZER1) {
            // ensure that all commands involving byte maps are unfolded.
            // Moreover, it applies some byte map simplifications before and after doing bytemap scalarization.
            optimizeBytemaps(it, FilteringFunctions.default(it), cheap = false)
                .let(BlockMerger::mergeBlocks)
        })
        // Simplify byte map reads/writes + cleanup + merging blocks
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.GLOBAL_INLINER1) {
            GlobalInliner.inlineAll(it).let {
                optimizeAssignments(it, FilteringFunctions.default(it))
            }.let(BlockMerger::mergeBlocks)
        })
        // constant propagation + cleanup + merging blocks
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.PROPAGATOR_SIMPLIFIER) {
            ConstantPropagatorAndSimplifier(it).rewrite().let {
                optimizeAssignments(it, FilteringFunctions.default(it))
            }.let(BlockMerger::mergeBlocks)
        })
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.OPTIMIZE_OVERFLOW) {
            OverflowPatternRewriter(it).go()
        })
        // again: the asserts folded to `true` since the first time leave new last asserts behind
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.LAST_ASSERTS_AS_ASSUMES, LastAssertsAsAssumes::rewrite))
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
            IntervalsRewriter.rewrite(it, handleLeinoVars = false, removeRemovableAsserts = true)
        })
        // Simplify diamonds after interval rewriter. This time we fold assumes
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.OPTIMIZE_DIAMONDS) { DiamondSimplifier.simplifyDiamonds(it, iterative = true) })
        // after pruning infeasible paths, there are more constants to propagate.
        // Past `OverflowPatternRewriter`, so whatever no assert can be reached from may go
        .mapIf(optLevel >= 1, CoreToCoreTransformer(ReportTypes.PROPAGATOR_SIMPLIFIER) {
            ConstantPropagatorAndSimplifier(it, cutAfterLastAsserts = true).rewrite().let {
                optimizeAssignments(it, FilteringFunctions.default(it))
            }.let(BlockMerger::mergeBlocks)
        })
        .mapIf(optLevel >= 4, CoreToCoreTransformer(ReportTypes.OPTIMIZE_INFEASIBLE_PATHS) {
            InfeasiblePaths.doInfeasibleBranchAnalysisAndPruning(it)
        })
        // interval rewriter could benefit from assume introduced by previous optimization
        .mapIf(optLevel >= 4, CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
            IntervalsRewriter.rewrite(it, handleLeinoVars = false, removeRemovableAsserts = true)
        })
        // after pruning infeasible paths, there are more constants to propagate.
        // Past `OverflowPatternRewriter`, so whatever no assert can be reached from may go
        .mapIf(optLevel >= 4, CoreToCoreTransformer(ReportTypes.PROPAGATOR_SIMPLIFIER) {
            ConstantPropagatorAndSimplifier(it, cutAfterLastAsserts = true).rewrite().let {
                optimizeAssignments(it, FilteringFunctions.default(it))
            }.let(BlockMerger::mergeBlocks)
        })

    return optTACProgram.ref
}

/**
 * First runs DSA and then unrolls loops.
 */
fun runDSAandUnrollLoops(coreTAC: CoreTACProgram): CoreTACProgram {
    return CoreTACProgram.Linear(coreTAC)
        // SbfCFGToTAC generates complex TAC expressions for convenience; begin by unfolding these so the pattern-
        // matching passes can make sense of them.
        .map(CoreToCoreTransformer(ReportTypes.EXPR_UNFOLDING) { unfoldAll(it) { true } })
        .map(CoreToCoreTransformer(ReportTypes.DSA, TACDSA::simplify))
        .map(CoreToCoreTransformer(ReportTypes.COLLAPSE_EMPTY_DSA, TACDSA::collapseEmptyAssignmentBlocks))
        .mapIfAllowed(CoreToCoreTransformer(ReportTypes.REMOVE_SIMPLE_CONSTANT_VARIABLES, SimpleConstantVariableRemover::transform))
        .map(CoreToCoreTransformer(ReportTypes.U128_PROMOTER, TACU128MathPromoter::insertU128Operations))
        .simplifyModMathPreUnroll()
        .map(CoreToCoreTransformer(ReportTypes.HOIST_LOOPS, LoopHoistingOptimization::hoistLoopComputations))
        .map(CoreToCoreTransformer(ReportTypes.UNROLL, CoreTACProgram::convertToLoopFreeCode))
        .simplifyModMathPostUnroll()
        .ref
}

fun legacyOptimize(coreTAC: CoreTACProgram): CoreTACProgram {
    val optLevel = SolanaConfig.TACOptLevel.get()
    val preprocessed = CoreTACProgram.Linear(coreTAC)

    val maybeOptimized1 = runIf(optLevel >= 1) {
        preprocessed
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE, ConstantPropagator::propagateConstants))
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE, ConstantComputationInliner::rewriteConstantCalculations))
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_BOOL_VARIABLES) { c -> BoolOptimizer(c).go() })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.PROPAGATOR_SIMPLIFIER) { ConstantPropagatorAndSimplifier(it).rewrite() })
            // early, so that every pass from here on can use what failing a last assert says
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.LAST_ASSERTS_AS_ASSUMES, LastAssertsAsAssumes::rewrite))
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.NEGATION_NORMALIZER) { NegationNormalizer(it).rewrite() })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.PATTERN_REWRITER) { PatternRewriter.rewrite(it, PatternRewriter::earlyPatternsList) })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.GLOBAL_INLINER1) { GlobalInliner.inlineAll(it) })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.UNUSED_ASSIGNMENTS) {
                optimizeAssignments(it, FilteringFunctions.default(it))
                    .let(BlockMerger::mergeBlocks)
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_OVERFLOW) {
                // OverflowPatternsRewriter needs the simplifier among many other prerequisites.
                // In particular, the simplifier avoids unexpected TAC which can cause throwing an exception.
                ConstantPropagatorAndSimplifier(it).rewrite().let {
                    OverflowPatternRewriter(it).go()
                }
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.COLLAPSE_EMPTY_DSA, TACDSA::collapseEmptyAssignmentBlocks))
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_PROPAGATE_CONSTANTS1) {
                ConstantPropagator.propagateConstants(it, emptySet()).let {
                    BlockMerger.mergeBlocks(it)
                }
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.REMOVE_UNUSED_WRITES, SimpleMemoryOptimizer::removeUnusedWrites))
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE) { c ->
                optimizeAssignments(
                    c,
                    FilteringFunctions.default(c)
                ).let(BlockMerger::mergeBlocks)
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.PATH_OPTIMIZE1) { Pruner(it).prune() })
            // again: the asserts folded to `true` since the first time leave new last asserts behind
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.LAST_ASSERTS_AS_ASSUMES, LastAssertsAsAssumes::rewrite))
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
                IntervalsRewriter.rewrite(
                    it,
                    handleLeinoVars = false,
                    removeRemovableAsserts = true
                )
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.PATH_OPTIMIZE1) { Pruner(it).prune() })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_DIAMONDS) {
                // allowAssumes = false is important here, to avoid disjunctions in assumes that confuse the interval
                // analysis, bytemap scalarizer, etc.
                DiamondSimplifier.simplifyDiamonds(it, iterative = true, allowAssumes = false)
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_PROPAGATE_CONSTANTS2) {
                // after pruning infeasible paths, there are more constants to propagate
                ConstantPropagator.propagateConstants(it, emptySet())
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.PATH_OPTIMIZE2) { Pruner(it).prune() })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_MERGE_BLOCKS, BlockMerger::mergeBlocks))
    }

    val maybeOptimized2 = runIf(optLevel >= 2) {
        check(maybeOptimized1 != null) { "Unexpected problem in Solana TAC optimizer -O2" }
        maybeOptimized1
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.GLOBAL_INLINER2) { GlobalInliner.inlineAll(it) })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_PROPAGATE_CONSTANTS1) {
                ConstantPropagator.propagateConstants(it, emptySet()).let {
                    BlockMerger.mergeBlocks(it)
                }
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
                IntervalsRewriter.rewrite(
                    it,
                    handleLeinoVars = false,
                    removeRemovableAsserts = true
                )
            })
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.BYTEMAP_OPTIMIZER1) {
                // ensure that all commands involving byte maps are unfolded.
                // Moreover, it applies some byte map simplifications before and after doing bytemap scalarization.
                optimizeBytemaps(it, FilteringFunctions.default(it), cheap = false)
                    .let(BlockMerger::mergeBlocks)
            })
            .letIf(Config.extraSolanaPatterns.get()) { c ->
                c.map(CoreToCoreTransformer(ReportTypes.PATTERN_REWRITER) { code ->
                    unfoldAll(code) { e ->
                        e.rhs.contains {
                            it is TACExpr.Vec.IntMul ||
                                it is TACExpr.BinOp.ShiftRightLogical ||
                                ((it as? TACExpr.Apply)?.f as? TACExpr.TACFunctionSym.BuiltIn)
                                    ?.bif is TACBuiltInFunction.SafeMathNarrow
                        }
                    }.let { c ->
                        PatternRewriter.rewrite(c, PatternRewriter::solanaPatternsList)
                    }
                }).mapIfAllowed(CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
                    IntervalsRewriter.rewrite(it, handleLeinoVars = false, removeRemovableAsserts = true)
                }).map(CoreToCoreTransformer(ReportTypes.PATTERN_REWRITER) {
                    PatternRewriter.rewrite(
                        prog = it,
                        patternList = { solanaPatternsList() + postIntervalsRewriterPatternList() })
                })
            }
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_DIAMONDS) {
                // allowAssumes = true; now that we are done with the various intervals-based optimizations, we can
                // tolerate disjunctions in assumes, and just want the simplest CFG.
                DiamondSimplifier.simplifyDiamonds(it, iterative = true, allowAssumes = true)
            })
    }

    val maybeOptimized3 = runIf(optLevel >= 3) {
        check(maybeOptimized2 != null) { "Unexpected problem in Solana TAC optimizer -O3" }
        maybeOptimized2
            .mapIfAllowed(CoreToCoreTransformer(ReportTypes.OPTIMIZE_INFEASIBLE_PATHS) {
                InfeasiblePaths.doInfeasibleBranchAnalysisAndPruning(
                    it
                )
            })
    }

    return maybeOptimized3?.ref ?: (maybeOptimized2?.ref ?: (maybeOptimized1?.ref ?: preprocessed.ref))
}

fun levelZeroOptimizations(coreTAC: CoreTACProgram, isSatisfyRule: Boolean): CoreTACProgram =
    CoreTACProgram.Linear(coreTAC)
        .let { CoreTACProgram.Linear(runDSAandUnrollLoops(it.ref)) }
        .also {
            ArtifactManagerFactory().dumpCodeArtifacts(
                it.ref,
                ReportTypes.SBF_TO_TAC,
                StaticArtifactLocation.Outputs,
                DumpTime.AGNOSTIC
            )
        }
        .mapIf(isSatisfyRule, CoreToCoreTransformer(ReportTypes.REWRITE_ASSERTS, ::assumeAssertsOfSatisfyRule))
        .map(CoreToCoreTransformer(ReportTypes.PATTERN_REWRITER) {
            PatternRewriter.rewrite(it, PatternRewriter::solanaPatternsList)
        })
        .map(ternarySimplifier)
        .ref
