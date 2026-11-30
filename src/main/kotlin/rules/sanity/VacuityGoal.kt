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

package rules.sanity

import analysis.maybeNarrow
import config.Config
import datastructures.stdcollections.*
import rules.RuleSplitter
import utils.*
import vc.data.*

/**
 * The vacuity check of a rule ([GenerateRulesForVacuityCheck]) asks whether one of its goals is reachable: the
 * `assert false` asserts that the CVL compiler marks with [TACMeta.VACUITY_GOAL]. There may be more than one, e.g. on
 * different branches. Besides the goals, its TAC keeps the asserts that the CVL compiler and the summaries generate
 * (division by zero, cast safety, `assert false` in a summary, ...). These make the query a disjunction over all
 * asserts, and send witness searches after violations that cannot happen.
 *
 * They cannot happen because the check is only solved when the base rule is proven
 * ([rules.sanity.sorts.Vacuity.concludeResultFromPredsOrNull] concludes it without solving otherwise). The base rule
 * runs the same code with the same asserts, so each of them holds on every path, and turning them into assumes removes
 * no path that reaches a goal: the answer cannot change.
 */
object VacuityGoal {

    /**
     * Turns every assert of [code] but the goals into an assume, once summaries and hooks are inlined, as they add
     * asserts too. [code] is returned as is if it has no goal.
     *
     * The base rule is split on asserts under these flags, and whenever it has a `satisfy` (kept in the vacuity
     * check as an `assert` with [TACMeta.SATISFY_ID]). Its result is then a [rules.RuleCheckResult.Multi], and the
     * check is also solved if only some of its subrules are proven, so [code] is returned as is.
     */
    fun otherAssertsToAssumes(code: CoreTACProgram): CoreTACProgram {
        if (Config.MultiAssertCheck.get() || Config.HashingBoundDetectionMode.get()) {
            return code
        }
        val asserts = code.ltacStream().mapNotNull { it.maybeNarrow<TACCmd.Simple.AssertCmd>() }.toList()
        if (asserts.none { TACMeta.VACUITY_GOAL in it.cmd.meta } || asserts.any { TACMeta.SATISFY_ID in it.cmd.meta }) {
            return code
        }
        val others = asserts.filter { TACMeta.VACUITY_GOAL !in it.cmd.meta }
        val patcher = code.toPatchingProgram()
        for ((ptr, cmd) in others) {
            patcher.replaceCommand(ptr, listOf(TACCmd.Simple.AssumeCmd(cmd.o, "replacing assert: ${cmd.msg}")))
        }
        RuleSplitter.fixupAssertSnippetAnnotations(code, patcher, others.map { it.cmd.o })
        return patcher.toCode(code)
    }
}
