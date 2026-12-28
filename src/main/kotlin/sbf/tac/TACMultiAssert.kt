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

import analysis.CmdPointer
import analysis.LTACCmdView
import analysis.getNaturalLoops
import analysis.maybeNarrow
import config.Config
import utils.*
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACMeta
import datastructures.stdcollections.*
import event.RuleEvent
import spec.cvlast.RuleIdentifier
import utils.Range
import spec.cvlast.SpecType
import spec.rules.EcosystemAgnosticRule
import spec.rules.IRule
import vc.data.find
import rules.RuleSplitter.fixupAssertSnippetAnnotations
import verifier.EncodedRule
import sbf.SolanaConfig
import cli.AssertFilterEntry

object TACMultiAssert {
    private const val PROVER_ASSERTS_NODE_TITLE = "ProverInternalChecks"


    /**
     * for all asserts with [TACMeta.ASSERT_ID]: a map from the id to the matching assert.
     * assumes the ids within the same rule are unique (thus one assert per id)
     **/
    private fun assertIdToAssertPtr(code: CoreTACProgram): Map<Int, LTACCmdView<TACCmd.Simple.AssertCmd>> {
        return code
            .parallelLtacStream()
            .mapNotNull {
                val assertPtr = it.maybeNarrow<TACCmd.Simple.AssertCmd>()
                val id = assertPtr?.cmd?.meta?.find(TACMeta.ASSERT_ID)

                if (id != null) {
                    Pair(id, assertPtr)
                } else {
                    null
                }
            }
            .toMap()
    }

    private data class EncodedSubRule(
        override val rule: EcosystemAgnosticRule,
        override val code: CoreTACProgram,
        private val splitFrom: EncodedRule<EcosystemAgnosticRule>,
    ) : EncodedRule<EcosystemAgnosticRule> {
        override val codeForVacuity: CoreTACProgram get() = splitFrom.codeForVacuity
    }

    /**
     * Keeps the asserts of [code] that [isChecked], and turns each other assert that [isDecided] into an assume if no
     * checked assert reaches it, or drops it otherwise.  The asserts that are left out of [isDecided] stay as they are.
     */
    private fun keepCheckedAsserts(
        code: CoreTACProgram,
        assumeMsg: String,
        isDecided: (TACCmd.Simple.AssertCmd) -> Boolean = { true },
        isChecked: (TACCmd.Simple.AssertCmd) -> Boolean,
    ): CoreTACProgram {
        val (checked, others) = code
            .parallelLtacStream()
            .mapNotNull { it.maybeNarrow<TACCmd.Simple.AssertCmd>() }
            .toList()
            .partition { isChecked(it.cmd) }
        val decided = others.filter { isDecided(it.cmd) }
        if (decided.isEmpty()) {
            return code
        }

        val reachability = code.analysisCache.reachability
        /** Whether there is a path from right after [this] to [ptr]. */
        fun CmdPointer.reaches(ptr: CmdPointer) =
            (block == ptr.block && pos < ptr.pos) ||
                code.blockgraph[block].orEmpty().any { ptr.block in reachability[it].orEmpty() }

        return code.patching { p ->
            for ((ptr, cmd) in decided) {
                if (checked.none { it.ptr.reaches(ptr) }) {
                    p.update(ptr, TACCmd.Simple.AssumeCmd(cmd.o, "$assumeMsg: ${cmd.msg}", cmd.meta))
                } else {
                    p.update(ptr, TACCmd.Simple.NopCmd)
                }
            }
            fixupAssertSnippetAnnotations(code, p, decided.map { it.cmd.o })
        }
    }

    /** Whether [this] is one of the asserts that the split hands out a subrule for, see [assertIdToAssertPtr]. */
    private val TACCmd.Simple.AssertCmd.isOfTheSplit get() = TACMeta.ASSERT_ID in meta

    private fun RuleIdentifier.multiAssertIdentifier(assertId: Int): RuleIdentifier {
        val suffix = "#assert_${assertId - RESERVED_NUM_OF_ASSERTS}"
        return this.freshDerivedIdentifier(suffix)
    }

    fun canSplit(baseRule: EncodedRule<EcosystemAgnosticRule>) =
        !baseRule.rule.isSatisfyRule && !baseRule.rule.isGenerated

    fun transformSingle(compiledRule: EncodedRule<EcosystemAgnosticRule>): EncodedRule<EcosystemAgnosticRule> {
        val singleAssert = compiledRule.rule.copy(
            ruleIdentifier = compiledRule.rule.ruleIdentifier.freshDerivedIdentifier(RuleEvent.ASSERTS_NODE_TITLE),
            ruleType = SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AssertsOnly(compiledRule.rule),
        )
        return EncodedSubRule(singleAssert, compiledRule.code, compiledRule)
    }

    /**
     * Whether the transformations that run on a subrule, i.e. after this split, may add asserts of their own to
     * [code]: the unwinding conditions that the loop unroller asserts, and the checks of [TACModSimplifier].
     */
    private fun mayAddProverAsserts(code: CoreTACProgram) =
        TACModSimplifier.mayAddAsserts ||
            (!Config.IsAssumeUnwindCondForLoops.get() && getNaturalLoops(code.analysisCache.graph).isNotEmpty())

    /**
     * Whether [code] already holds an assert that this split does not cover, which is one that the Prover added
     * after the front-end handed out the ids: the unwinding conditions of the loop unroller, when the two-stage mode
     * unrolls before the split rather than per subrule.  Those are assumed in every subrule as well, so they need
     * the subrule of [proverAssertsRule] just as much as the ones that are still to come.
     */
    private fun hasProverAssertsOutsideTheSplit(
        code: CoreTACProgram,
        idToPtr: Map<Int, LTACCmdView<TACCmd.Simple.AssertCmd>>,
    ) = code
        .parallelLtacStream()
        .mapNotNull { it.maybeNarrow<TACCmd.Simple.AssertCmd>() }
        .anyMatch { it.cmd.meta[TACMeta.ASSERT_ID] !in idToPtr }

    /**
     * A subrule that checks the asserts that the Prover adds itself, i.e. the ones that are not part of the split.
     * Those asserts are mostly added by the transformations that run per-subrule, i.e. after this split, so this
     * subrule is generated whenever they may appear rather than because any of them can be found here.  In every
     * other subrule they are assumed or dropped, see [assumeProverAsserts].
     *
     * The asserts of the split are assumed here only where none of the Prover's asserts reaches them (see
     * [keepCheckedAsserts]).  When the Prover may still add asserts, where those go is not known yet, so the asserts
     * of the split stay asserts until [decideAssertsOfTheSplit] decides on them.
     */
    private fun proverAssertsRule(
        compiledRule: EncodedRule<EcosystemAgnosticRule>,
    ): EncodedRule<EcosystemAgnosticRule> {
        val identifier = compiledRule.rule.ruleIdentifier.freshDerivedIdentifier(PROVER_ASSERTS_NODE_TITLE)
        val rule = compiledRule.rule.copy(
            ruleIdentifier = identifier,
            ruleType = SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AutoGenerated(compiledRule.rule),
        )
        val code = if (mayAddProverAsserts(compiledRule.code)) {
            compiledRule.code
        } else {
            assumeAssertsOfTheSplit(compiledRule.code)
        }.copy(name = identifier.toString())
        return EncodedSubRule(rule, code, compiledRule)
    }

    private fun assumeAssertsOfTheSplit(code: CoreTACProgram) =
        keepCheckedAsserts(code, "replaced assert") { !it.isOfTheSplit }

    /**
     * Demotes the asserts that the Prover added itself to assumptions, which is what they are as far as [rule] is
     * concerned: a subrule that was generated to check one specific assert of the original rule is not the place
     * where they are checked (that is the subrule of [proverAssertsRule]).  Only the ones that the checked assert
     * does not reach are assumed, the others are dropped, see [keepCheckedAsserts].
     *
     * The assert that [rule] was generated for is left alone even when the Prover is the one that inserted it, as it
     * is for an unresolved CPI call: it is part of the split, and this subrule is where it is checked.
     */
    fun assumeProverAsserts(code: CoreTACProgram, rule: EcosystemAgnosticRule): CoreTACProgram {
        val ruleType = rule.ruleType as? SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.SpecFile
            ?: return code
        return keepCheckedAsserts(code, "assumed prover assert") { it.meta[TACMeta.ASSERT_ID] == ruleType.assertId }
    }

    /**
     * In the subrule of [proverAssertsRule], decides on the asserts of the split that were left in it, once the
     * transformations of the subrule have added the Prover's asserts.  Every ecosystem runs this on the final program
     * of a subrule, as the subrule of [proverAssertsRule] must not be reported with any of them still asserted.
     */
    fun decideAssertsOfTheSplit(code: CoreTACProgram, rule: IRule): CoreTACProgram =
        if (rule.ruleType is SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AutoGenerated) {
            assumeAssertsOfTheSplit(code)
        } else {
            code
        }

    /**
     * Gets the assert filter from SolanaConfig.AssertFilter.
     * Returns null if no filter is specified, otherwise returns a list of filter entries.
     * Supports both integer indices (1-based) and file locations (file:line format).
     */
    private fun getAssertFilter(): List<AssertFilterEntry>? {
        return SolanaConfig.AssertFilter.getOrNull()?.toList()
    }

    /**
     * Checks if a file location filter matches the given Range.
     * Compares file name (ignoring path) and line number.
     * Column information in the Range is ignored.
     */
    private fun AssertFilterEntry.FileLocation.matches(range: Range): Boolean {
        if (range is Range.Empty) {
            return false
        }
        val rangeData = range as Range.Range
        val rangeFileName = rangeData.specFile.substringAfterLast('/')
        val filterFileName = file.substringAfterLast('/')
        return filterFileName == rangeFileName && line == rangeData.start.lineForIDE
    }

    /**
     * For a given rule [compiledRule] with N assert commands, it returns N new rules where each rule has
     * exactly one assert, plus the [proverAssertsRule] where the Prover's own asserts are checked.
     * If [SolanaConfig.AssertFilter] is set, only asserts matching the filter are included.
     * The filter supports both 1-based indices and file:line locations.
     **/
    fun transformMulti(compiledRule: EncodedRule<EcosystemAgnosticRule>): List<EncodedRule<EcosystemAgnosticRule>> {
        val idToPtr = assertIdToAssertPtr(compiledRule.code)
        if (idToPtr.isEmpty()) {
            return listOf(transformSingle(compiledRule))
        }
        val assertFilter = getAssertFilter()

        // Separate filter entries by type for efficient matching
        val indexFilters = assertFilter?.filterIsInstance<AssertFilterEntry.Index>()?.map { it.value }?.toSet()
        val locationFilters = assertFilter?.filterIsInstance<AssertFilterEntry.FileLocation>()

        val assertSubRules = idToPtr.mapNotNull { (assertId, assertPtr) ->
            val userFacingIndex = assertId - RESERVED_NUM_OF_ASSERTS
            val cvlRange = assertPtr.cmd.meta[TACMeta.CVL_RANGE] ?: Range.Empty()

            // Apply filter if specified
            if (assertFilter != null) {
                val matchesIndex = indexFilters?.contains(userFacingIndex) == true
                val matchesLocation = locationFilters?.any { it.matches(cvlRange) } == true

                if (!matchesIndex && !matchesLocation) {
                    return@mapNotNull null
                }
            }

            val newRuleType = SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AssertSpecFile(
                compiledRule.rule,
                assertId,
                assertPtr.cmd.msg,
                cvlRange,
            )

            val newIdentifier = compiledRule.rule.ruleIdentifier.multiAssertIdentifier(assertId)

            val newRule = compiledRule.rule.copy(
                ruleIdentifier = newIdentifier,
                ruleType = newRuleType,
                range = newRuleType.cvlCmdLoc,
            )

            val newBaseRuleTac = keepCheckedAsserts(
                compiledRule.code,
                "replaced assert",
                isDecided = { it.isOfTheSplit },
            ) { it.meta[TACMeta.ASSERT_ID] == assertId }.copy(name = newIdentifier.toString())
            EncodedSubRule(newRule, newBaseRuleTac, compiledRule)
        }

        // A filter asks for specific asserts of the rule, so the Prover's own asserts are not of interest.
        val proverAsserts = if (assertFilter == null &&
            (mayAddProverAsserts(compiledRule.code) || hasProverAssertsOutsideTheSplit(compiledRule.code, idToPtr))
        ) {
            listOf(proverAssertsRule(compiledRule))
        } else {
            listOf()
        }
        return assertSubRules + proverAsserts
    }
}
