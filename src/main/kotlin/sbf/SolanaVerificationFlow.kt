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

package sbf

import cli.SanityValues
import config.Config
import datastructures.stdcollections.*
import diagnostics.annotateCallStack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import log.*
import parallel.coroutines.parallelMapOrdered
import rules.RuleCheckResult
import rules.TwoStageRound
import rules.sanity.TACSanityChecks
import sbf.dwarf.DWARFNamingMetas
import sbf.tac.TACMultiAssert
import sbf.tac.solanaOptimize
import spec.cvlast.RuleIdentifier
import spec.cvlast.SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule
import spec.cvlast.SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AssertSpecFile
import spec.cvlast.SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AssertsOnly
import spec.cvlast.SpecType.Single.GeneratedFromBasicRule.SanityRule.VacuityCheck
import spec.rules.EcosystemAgnosticRule
import utils.letIf
import vc.data.CoreTACProgram
import vc.data.keepsNamingAnnotations
import verifier.EncodedRule
import verifier.FollowUpRule
import verifier.VerificationFlow

data class SolanaEncodedRule(override val rule: EcosystemAgnosticRule, override val code: CoreTACProgram) : EncodedRule<EcosystemAgnosticRule>
typealias SolanaEncodeResult = Result<SolanaEncodedRule>

class SolanaVerificationFlow(
    elfFile: String
) : VerificationFlow<EcosystemAgnosticRule>() {
    private val userRules = solanaUserRules()
    private val program = SolanaProgram.load(elfFile, userRules)

    /** The vacuity check of each base rule, keyed by the base rule */
    private val vacuityChecks: Map<RuleIdentifier, EcosystemAgnosticRule> =
        solanaVacuityChecks(userRules).associateBy { vacuityCheck ->
            (vacuityCheck.ruleType as VacuityCheck).getOriginatingRule().ruleIdentifier
        }

    /** Limits the encodings of user rules and of vacuity checks running at the same time, together */
    private val encodingPermits = Semaphore(Config.MaxConcurrentRules.get())

    override val webReportMainContractName: String = "SolanaMainProgram"

    private suspend fun encode(rule: EcosystemAgnosticRule): SolanaRuleEncoding =
        encodingPermits.withPermit {
            annotateCallStack("rule.${rule.ruleIdentifier}") {
                program.encode(rule)
            }
        }

    /** Encodes the user's rules in parallel, emitting each as soon as it is encoded. */
    override fun buildRules(): Flow<SolanaEncodeResult> = channelFlow {
        sbfLogger.info { "Started Solana front-end" }
        val start = System.currentTimeMillis()

        val alerts = userRules.parallelMapOrdered(Config.MaxConcurrentRules.get()) { _, rule ->
            val encoding = encode(rule)
            send(encoding.toResult())
            (encoding as? SolanaRuleEncoding.Failed)?.alert
        }
        reportEncodingFailureAlerts(alerts.filterNotNull())

        val end = System.currentTimeMillis()
        sbfLogger.info { "End Solana front-end in ${(end - start) / 1000}s" }
    }

    /**
     * Called upon termination of the rule [completedEncodedRule] (in results [completedResult]).
     * See details also KDoc in [VerificationFlow.buildContinuationRules]
     *
     * This will trigger the advanced sanity checks.
     */
    override fun buildContinuationRules(
        completedEncodedRule: EncodedRule<EcosystemAgnosticRule>,
        completedResult: RuleCheckResult.Leaf
    ): List<Result<EncodedRule<EcosystemAgnosticRule>>> {
        val rule = completedEncodedRule.rule
        return if (rule.isGenerated) {
            emptyList()
        } else {
            TACSanityChecks(SanityValues.ADVANCED).generateRules(rule, completedEncodedRule.code, completedResult)
        }
    }

    /**
     * The vacuity check of [baseRule], if it has one and some user assert of it verified. A rule with satisfies has
     * none: its satisfies already show that it is not vacuous.
     */
    override fun buildFollowUpRule(
        baseRule: EncodedRule<EcosystemAgnosticRule>,
        results: List<RuleCheckResult.Leaf>
    ): FollowUpRule<EcosystemAgnosticRule>? {
        val vacuityCheck = vacuityChecks[baseRule.rule.ruleIdentifier] ?: return null
        if (baseRule.rule.isSatisfyRule || results.none { it.verifiesUserAssert() }) {
            return null
        }
        return object : FollowUpRule<EcosystemAgnosticRule> {
            /** In the same function as [baseRule], so in the same range */
            override val rule = vacuityCheck.copy(range = baseRule.rule.range)

            override suspend fun encode(): Result<EncodedRule<EcosystemAgnosticRule>> {
                val encoding = encode(rule)
                (encoding as? SolanaRuleEncoding.Failed)?.alert?.let { reportEncodingFailureAlerts(listOf(it)) }
                return encoding.toResult()
            }
        }
    }

    /**
     * Whether this is a verified user assert: in its own subrule `#assert_N`, in the single subrule of all of them, or
     * in a rule that was not split. `ProverInternalChecks` is not: it assumes all the user's asserts, so its verifying
     * says nothing about whether any of them holds.
     */
    private fun RuleCheckResult.Leaf.verifiesUserAssert(): Boolean =
        this is RuleCheckResult.Single
            && result == expectedResult()
            && when (rule.ruleType) {
                is AssertSpecFile, is AssertsOnly -> true
                is MultiAssertSubRule -> false
                else -> true
            }

    override fun finalizeForRound(
        rule: EcosystemAgnosticRule,
        code: CoreTACProgram,
        stage: TwoStageRound
    ): CoreTACProgram {
        // a keep-names dump names Rust locals with metas; its DWARF snippets would only slow and bloat it
        val named = code.letIf(code.keepsNamingAnnotations, DWARFNamingMetas::rewrite)
        val optimized = when(stage){
            TwoStageRound.ROUNDLESS -> solanaOptimize(named, rule)
            TwoStageRound.FIRST_ROUND -> solanaOptimize(named, rule)
            TwoStageRound.SECOND_ROUND -> code
        }
        return TACMultiAssert.assumeProverAsserts(optimized, rule)
    }
}
