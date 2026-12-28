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
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package verifier

import config.Config
import config.DestructiveOptimizationsModeEnum
import datastructures.stdcollections.listOf
import diagnostics.annotateCallStackAsync
import org.jetbrains.annotations.TestOnly
import report.ReporterContainer
import report.TreeViewReporter
import rules.CompiledRule
import rules.CompiledRule.Companion.mapCheckResult
import rules.IsFromCache
import rules.ResultAndTime
import rules.RuleCheckResult
import rules.TwoStageRound
import rules.VerifyTime
import rules.twoStageDestructiveOptimizationsCheck
import sbf.tac.TACMultiAssert
import scene.IScene
import spec.rules.SingleRule
import utils.CertoraException
import utils.uncheckedAs
import vc.data.CoreTACProgram
import vc.data.withDestructiveOptimizations
import java.io.Closeable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import datastructures.stdcollections.*
import instrumentation.transformers.AnnotationRemovers
import log.Logger
import log.LoggerTypes
import parallel.coroutines.parallelMapOrdered
import report.ConsoleReporter
import rules.prepareForTwoStageInterpreted
import scene.SceneFactory
import spec.cvlast.SpecType
import spec.rules.EcosystemAgnosticRule
import spec.rules.IRule
import utils.coRunCatching
import utils.`impossible!`

private val logger = Logger(LoggerTypes.VERIFICATION_FLOW)

/**
 * The successful result of [VerificationFlow.buildRules] - couples a pair of
 * a rule and the compiled code of the rule
 */
interface EncodedRule<R : SingleRule> {
    val rule: R
    val code: CoreTACProgram

    /**
     * What a vacuity check starts from. Unlike [code], it must not have lost anything for reaching no assert, since the
     * check puts an assert where [code] has none.
     */
    val codeForVacuity: CoreTACProgram get() = code
}
/**
 * An exception that was thrown in [VerificationFlow.buildRules] when encoding the [rule]
 * into TAC.
 */
/** A rule to check once a base rule is solved, which is encoded only then */
interface FollowUpRule<R : SingleRule> {
    /** The rule, whose type is [SpecType.Single.GeneratedFromBasicRule], generated from the base rule */
    val rule: R

    suspend fun encode(): Result<EncodedRule<R>>
}

class RuleEncodingException(
    val rule: IRule,
    val exception: CertoraException
) : Exception("In $rule: ${exception.message}")

/**
 * Defines the complete verification pipeline for the Certora Prover.
 *
 * This abstract class orchestrates the end-to-end verification process: transforming input into
 * verification rules, optimizing TAC programs, executing verification via the solver, and
 * managing result reporting. It supports multiple verification modes including single-stage
 * and two-stage destructive optimizations, and handles dynamic rule generation (e.g., sanity
 * checks) based on verification results.
 *
 * The verification flow processes rules through a queue-based system, building a tree of rules
 * and subrules while tracking progress and results via reporters.
 *
 * Type parameter:
 * - R: The specific rule type extending SingleRule - typically a EcosystemAgnosticRule
 */
abstract class VerificationFlow<R : SingleRule> : Closeable {
    /**
     * The name that appears in the rule report below the job status (Executed, Problem, Running...)
     * Note that this string is also used in the rule pages as the "main contract" that
     * the job is associated to. Changing this name also impacts the rules page.
     */
    abstract val webReportMainContractName: String?
    private val reporterContainer: ReporterContainer = ReporterContainer(listOf(ConsoleReporter))
    private val scene: IScene = SceneFactory.EMPTY_SCENE
    private val treeViewReporter: TreeViewReporter = TreeViewReporter(webReportMainContractName ?: this::class.simpleName.orEmpty(), "")

    // Interface methods below

    /**
     * Transforms input into encoded rules (rule + TAC program pairs) ready for verification.
     * TAC transformations applicable to both two-stage rounds should already be applied.
     *
     * [solve] starts verifying each rule as soon as the returned flow emits it.
     *
     * The emitted results can also be non-top-level rules. For these derived rules it's important for reporting
     * that the returned rule type is [spec.cvlast.SpecType.Single.GeneratedFromBasicRule]
     */
    abstract fun buildRules(): Flow<Result<EncodedRule<R>>>

    /**
     * A callback to generate additional rules based on rules that have been completed, such as
     * [rules.sanity.TACSanityChecks]. For a rule to check once a base rule and all the rules split from it are
     * solved, see [buildFollowUpRule].
     *
     * Note 1: Rules shall be generated but not executed by this method.
     * Note 2: All rules returned will be scheduled for execution, this can cause indefinite loops, for instance,
     * if this method returns the rule [completedEncodedRule] itself - or if there are cycles in the scheduling
     * graph induced by the rules generated.
     */
    abstract fun buildContinuationRules(
        completedEncodedRule: EncodedRule<R>,
        completedResult: RuleCheckResult.Leaf
    ): List<Result<EncodedRule<R>>>

    /**
     * A rule to check once [baseRule] is solved, given the [results] of the rules split from it (see
     * [splitAsserts]), or null if there is none. The typical use case is a vacuity check, which is worth encoding
     * and checking only if the base rule verifies.
     */
    open fun buildFollowUpRule(
        baseRule: EncodedRule<R>,
        results: List<RuleCheckResult.Leaf>
    ): FollowUpRule<R>? = null

    /**
     * Applies round-specific optimizations and transformations to the TAC program.
     * Consider performance implications when choosing optimizations: Transformations
     * that can be done in encodeToTAC should be implemented there and not in optimize.
     *
     * In two stage mode optimize is called twice. The first time with [stage] equals
     * to [TwoStageRound.FIRST_ROUND] the second time with [TwoStageRound.FIRST_ROUND].
     *
     * For none two stage modes, [stage] is [TwoStageRound.ROUNDLESS].
     */
    abstract fun finalizeForRound(rule: R, code: CoreTACProgram, stage: TwoStageRound): CoreTACProgram

    // Default implementations below

    /**
     * Main verification entry point: encodes input to TAC, solves each rule as soon as it is encoded,
     * and generates subrules as needed. Builds and updates the rule tree for reporting.
     */
    suspend fun solve(): List<RuleCheckResult.Leaf> {
        var encodedCount = 0
        val results = coroutineScope {
            val ruleResults = mutableListOf<Deferred<List<RuleCheckResult.Leaf>>>()
            buildRules().collect { encodeResult ->
                ruleResults += encodeResult.fold(
                    onSuccess = { encodedRule ->
                        ++encodedCount
                        val splitOnMultiAssert = splitAsserts(encodedRule)
                        treeViewReporter.buildRuleTree(splitOnMultiAssert.map { it.rule })
                        /**
                         * Note that solveAndReportRule calls itself internally for each generated
                         * [buildContinuationRules]. Subsequent continuation rules are processed sequentially.
                         */
                        async {
                            val solved = splitOnMultiAssert
                                .parallelMapOrdered { _, splitRule -> solveAndReportRule(splitRule) }
                            val followUpResults = buildFollowUpRule(encodedRule, solved.map { it.result })
                                ?.let { solveFollowUpRule(it) }
                                .orEmpty()
                            solved.flatMap { it.allResults } + followUpResults
                        }
                    },
                    onFailure = { CompletableDeferred(listOfNotNull(reportEncodingFailure(it))) }
                )
            }
            logger.info { "EncodeToTAC produced $encodedCount successfully encoded rules" }
            ruleResults.awaitAll().flatten()
        }

        reporterContainer.toFile(scene)

        return results
    }

    /**
     * Reports a failure of [buildRules], returning the result of the rule that failed to encode, if that rule is
     * known.
     */
    private fun reportEncodingFailure(failure: Throwable): RuleCheckResult.Leaf? {
        if (failure !is RuleEncodingException) {
            logger.warn { "Received an exception that cannot be associated to a specific rule.\n $failure" }
            return null
        }
        val rule = failure.rule
        val result = RuleCheckResult.Error(rule, failure.exception)
        treeViewReporter.buildRuleTree(listOf(rule))
        reportRuleEndResult(rule, result)
        return result
    }

    /**
     * Solves a single encoded rule using the configured destructive optimizations mode
     * (single-stage, two-stage, or two-stage checked) and constructs the call trace
     * as part of the call to toCheckResult
     */
    @OptIn(Config.DestructiveOptimizationsOption::class)
    suspend fun solve(encodedRule: EncodedRule<R>): Result<RuleCheckResult.Leaf> {
        return when (Config.DestructiveOptimizationsMode.get()) {
            DestructiveOptimizationsModeEnum.TWOSTAGE,
            DestructiveOptimizationsModeEnum.TWOSTAGE_CHECKED -> solveTwoStage(encodedRule)

            DestructiveOptimizationsModeEnum.TWOSTAGE_INTERPRETED -> {
                val annotatedTac = encodedRule.code.prepareForTwoStageInterpreted()
                return solve(
                    rule = encodedRule.rule,
                    code = prepareForDestructiveMode(annotatedTac),
                    twoStageRound = TwoStageRound.FIRST_ROUND
                ).toCheckResult(
                    scene,
                    encodedRule.rule,
                    unoptimizedTac = annotatedTac // explicitly passing unoptimizedTAC here.
                )
            }
            DestructiveOptimizationsModeEnum.DISABLE -> solveSingleStage(encodedRule.rule, encodedRule.code)
            // TWOSTAGE_KEEP_NAMES runs TwoStage, as RuleChecker does on EVM, so a violation or a
            // witness the solver finds gets its call trace from the rule's own program
            DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES -> solveTwoStage(encodedRule)
            // differs from ENABLE only in which annotations survive
            DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES,
            DestructiveOptimizationsModeEnum.ENABLE -> solveSingleStage(
                rule = encodedRule.rule,
                code = prepareForDestructiveMode(encodedRule.code)
            ).uncheckedAs()

        }.toCheckResult(
            scene,
            encodedRule.rule
        )
    }

    private fun reportRuleEndResult(rule: IRule, result: RuleCheckResult.Leaf) {
        treeViewReporter.signalEnd(rule, result)
        reporterContainer.addResults(result)
        logger.info { "Solving of rule ${rule.ruleIdentifier} completed (result: ${result.javaClass.simpleName})" }
    }

    /** The [result] of a rule, and the results of the [buildContinuationRules] it led to */
    private data class SolvedRule(
        val result: RuleCheckResult.Leaf,
        val continuationResults: List<RuleCheckResult.Leaf>,
    ) {
        val allResults get() = continuationResults + result
    }

    private suspend fun solveAndReportRule(encodedRule: EncodedRule<R>): SolvedRule {
        return annotateCallStackAsync("rule.${encodedRule.rule.ruleIdentifier.displayName}") {
            logger.info { "Starting to solve rule ${encodedRule.rule.ruleIdentifier}" }
            treeViewReporter.signalStart(encodedRule.rule)
            val result = solve(encodedRule)

            val continuationResults = result.fold(
                onSuccess = { ruleCheckResult -> solveContinuation(encodedRule, ruleCheckResult) },
                onFailure = { emptyList() },
            )

            val reportedResult = result.fold(
                onSuccess = { it },
                onFailure = { RuleCheckResult.Error(encodedRule.rule, it) },
            )
            reportRuleEndResult(encodedRule.rule, reportedResult)

            SolvedRule(reportedResult, continuationResults)
        }
    }

    /**
     * Each rule may spawn new subrules, such as [rules.sanity.TACSanityChecks]
     * Note however, that we wait for the parent rule to be fully completed.
     * The sanity rule for instance, should only be spawned when the base rule
     * result is known to be SAT. Each such "continuation rule" is solved (sequentially!).
     */
    private suspend fun solveContinuation(encodedRule: EncodedRule<R>, ruleCheckResult: RuleCheckResult.Leaf): List<RuleCheckResult.Leaf> {
        return buildContinuationRules(encodedRule, ruleCheckResult).flatMap { subrule ->
            solveGeneratedRule(subrule, generatingRule = encodedRule.rule)
        }
    }

    /**
     * Encodes and solves [followUp], registering it in the rule tree before encoding it, so that the rule it was
     * generated from shows as running until it is solved.
     */
    private suspend fun solveFollowUpRule(followUp: FollowUpRule<R>): List<RuleCheckResult.Leaf> {
        val rule = followUp.rule
        val ruleType = rule.ruleType as? SpecType.Single.GeneratedFromBasicRule
            ?: error("got follow-up rule $rule that should have been generated")
        treeViewReporter.registerSubruleOf(rule, ruleType.getOriginatingRule())
        return followUp.encode().fold(
            onSuccess = { solveAndReportRule(it).allResults },
            onFailure = { failure ->
                val errorResult = RuleCheckResult.Error(rule, (failure as? RuleEncodingException)?.exception ?: failure)
                reportRuleEndResult(rule, errorResult)
                listOf(errorResult)
            },
        )
    }

    /**
     * Solves [subrule], a rule generated from [generatingRule] or from a rule that [generatingRule] was split from,
     * registering it in the rule tree as a child of the rule it was generated from.
     */
    private suspend fun solveGeneratedRule(
        subrule: Result<EncodedRule<R>>,
        generatingRule: R,
    ): List<RuleCheckResult.Leaf> {
        return subrule.fold(
            onSuccess = { successRule ->
                val ruleType = successRule.rule.ruleType as? SpecType.Single.GeneratedFromBasicRule
                    ?: error("got subrule $successRule that should have been generated")
                val parentRule = ruleType.getOriginatingRule()

                treeViewReporter.registerSubruleOf(successRule.rule, parentRule)
                solveAndReportRule(successRule).allResults
            },
            onFailure = {
                if (it is RuleEncodingException) {
                    val rule = it.rule
                    val parentRule = (rule.ruleType as? SpecType.Single.GeneratedFromBasicRule)
                        ?.getOriginatingRule()
                        ?: generatingRule
                    treeViewReporter.registerSubruleOf(rule, parentRule)
                    val errorResult = RuleCheckResult.Error(rule, it.exception)
                    reportRuleEndResult(rule, errorResult)
                    listOf(errorResult)
                } else {
                    logger.warn { "Received an exception while creating more rules for completed base rule ${generatingRule.ruleIdentifier}" }
                    emptyList()
                }
            },
        )
    }

    /**
     * First enables destructive optimizations and then applies the snippet remover
     * such that all Snippets binding variables are removed which makes the SMT formulas
     * smaller.
     */
    private fun prepareForDestructiveMode(code: CoreTACProgram): CoreTACProgram {
        return AnnotationRemovers.rewrite(code.withDestructiveOptimizations(
            true
        ))
    }

    /**
     * Solves an encoded rule in a single stage
     */
    private suspend fun solveSingleStage(rule: R, code: CoreTACProgram): CompiledRule.CompileRuleCheckResult {
        return solve(rule, code, TwoStageRound.ROUNDLESS)
    }

    /**
     * Solves an encoded rule using two-stage verification with destructive optimizations
     * checked between rounds for soundness.
     */
    private suspend fun solveTwoStage(encodedRule: EncodedRule<R>): CompiledRule.CompileRuleCheckResult {
        val rule = encodedRule.rule
        val code = encodedRule.code
        return twoStageDestructiveOptimizationsCheck(
            rule,
            rule.ruleIdentifier.displayName,
            code
        ) { updatedCode, round ->
            /**
             *  In the first round the [updatedCode] is the same as [code] but assignments received
             *  meta from [annotateWithTwoStageMeta()] marking the definition of the variables
             *  also the code is also labeled as destructive optimization.
             *
             *  In the second round, [updatedCode] is the same as [code] but without the destructive
             *  optimization label.
             * */
            // In ROUNDLESS mode, the reporting is equivalent to the logging in tarting solving in solve() above
            logger.debug { "Solving round ${round} of rule ${rule.ruleIdentifier}" }
            when(round){
                TwoStageRound.ROUNDLESS -> `impossible!`
                TwoStageRound.FIRST_ROUND -> solve(rule, AnnotationRemovers.rewrite(updatedCode), round)
                TwoStageRound.SECOND_ROUND -> solve(rule, updatedCode, round)
            }
        }
    }

    /**
     * Core solving logic: optimizes the TAC program for the given round, invokes the TAC verifier,
     * and returns the verification result with timing information.
     */
    private suspend fun solve(
        rule: R,
        code: CoreTACProgram,
        twoStageRound: TwoStageRound
    ): CompiledRule.CompileRuleCheckResult {
        return coRunCatching {
            val startTime = System.currentTimeMillis()
            val optCoreTac = TACMultiAssert.decideAssertsOfTheSplit(finalizeForRound(rule, code, twoStageRound), rule)
            val joinedResult = Verifier.JoinedResult(
                TACVerifier.verify(scene, optCoreTac, treeViewReporter.liveStatsReporter, rule)
            )
            val endTime = System.currentTimeMillis()
            ResultAndTime(joinedResult, VerifyTime.WithInterval(startTime, endTime))
        }.mapCheckResult(
            ruleName = rule.ruleIdentifier.displayName,
            isOptimizedRuleFromCache = IsFromCache.INAPPLICABLE,
            isSolverResultFromCache = IsFromCache.INAPPLICABLE,
        )
    }

    override fun close() {
        treeViewReporter.close()
    }

    @TestOnly
    fun getTreeViewReporterForTest(): TreeViewReporter {
        return treeViewReporter
    }

    companion object {
        /**
         * given a single rule and depending on conditions,
         * may split it into multiple asserts, which are children of the original rule
         *
         * Note: This method uses unchecked cast as TACMultiAssert only works with EcosystemAgnosticRule as it
         * requires copy methods on R. I.e. if R is different from EcosystemAgnosticRule split on assert won't work.
         * => As EcosystemAgnosticRule is a fixed data class, we cannot add WasmRule, MoveRule, SolanaRule _and_
         * supporting the multi assert flow.
         */
        @TestOnly
        fun <R : SingleRule> splitAsserts(rule: EncodedRule<R>): List<EncodedRule<R>> {
            if (rule.rule !is EcosystemAgnosticRule) {
                logger.warn { "Proceeding without splitting on multi assert - rule is not of type ${EcosystemAgnosticRule::class.java} " }
                return listOf(rule)
            }
            return (if (!TACMultiAssert.canSplit(rule.uncheckedAs())) {
                listOf(rule)
            } else if (Config.MultiAssertCheck.get()) {
                TACMultiAssert.transformMulti(rule.uncheckedAs())
            } else {
                listOf(TACMultiAssert.transformSingle(rule.uncheckedAs()))
            }).uncheckedAs()
        }
    }
}
