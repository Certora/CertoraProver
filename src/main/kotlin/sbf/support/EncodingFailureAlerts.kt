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

package sbf.support

import datastructures.stdcollections.*
import report.TreeViewLocation
import sbf.cfg.LocatedSbfInstruction
import sbf.cfg.SbfMeta

/**
 * One Solana encoding failure that escaped the per-rule catch.
 *
 * A site is [kind], [code], [sourceBlock], and [devMessage]. A smashed stack, an exhausted heap,
 * or an unsupported call also includes [userMessage]. A no-assertion message embeds one rule name, so it is not
 * part of the key and the alert uses a fixed line. [devAddress] is printed on the dev line and
 * is not part of the key; the hint uses the first failure's address.
 */
internal data class EncodingFailure(
    val ruleName: String,
    val code: Int,
    val userMessage: String,
    val help: String,
    val sourceBlock: String,
    val devMessage: String,
    val devAddress: ULong?,
    val jumpToDefinition: TreeViewLocation?,
    val kind: EncodingFailureKind,
)

internal enum class EncodingFailureKind {
    POINTER_ANALYSIS,
    NO_ASSERTION,
    SMASHED_STACK,
    FRAME_OVERLAPS_STACK_ARGUMENTS,
    HEAP_EXHAUSTED,
    UNSUPPORTED_CALL,
}

internal data class EncodingAlert(
    val message: String,
    val hint: String,
    val jumpToDefinition: TreeViewLocation?,
)

private const val MAX_SITE_ALERTS = 8
private const val MAX_NAMES_ON_SITE = 12
private const val ABSOLUTE_ADDRESS_CODE = 3308

private const val NO_ASSERTION_USER_MESSAGE =
    "Nothing to verify. The listed rules have no assertions"

private const val POINTER_ANALYSIS_PREAMBLE =
    "Solana pointer analysis failed while encoding rules. " +
        "This is not an internal prover crash. " +
        "Resubmitting this draft fails the same way until the listed rules or the program change."

private const val NO_ASSERTION_PREAMBLE =
    "The listed rules have no assertion the prover can see. " +
        "This is not an internal prover crash. " +
        "Resubmitting this draft fails the same way until each listed rule has an assertion."

private const val SMASHED_STACK_PREAMBLE =
    "The Solana front end could not encode the listed rules because the stack frame was too small. " +
        "This is not an internal prover crash. " +
        "Resubmitting this draft fails the same way until the stack size or the program changes."

private const val FRAME_OVERLAPS_STACK_ARGUMENTS_PREAMBLE =
    "The Solana front end could not encode the listed rules because a function needs a larger stack frame " +
        "than it was compiled for and passes arguments on the stack. " +
        "This is not an internal prover crash. " +
        "Resubmitting this draft fails the same way until the program changes; a larger stack size does not help."

private const val HEAP_EXHAUSTED_PREAMBLE =
    "The Solana front end could not encode the listed rules because their heap allocations exceeded the heap bound. " +
        "This is not an internal prover crash. " +
        "Resubmitting this draft fails the same way until the heap bound or the program changes."

private const val UNSUPPORTED_CALL_PREAMBLE =
    "The Solana front end could not encode the listed rules because of an unsupported call. " +
        "This is not an internal prover crash. " +
        "Resubmitting this draft fails the same way until those calls or the program change."

private const val OVERFLOW_PREAMBLE =
    "The Solana front end could not encode the listed rules. " +
        "This is not an internal prover crash. " +
        "Resubmitting this draft fails the same way until those rules or the program change."

private const val ABSOLUTE_ADDRESS_SENTENCE =
    "The help section in Results.txt is not a confirmed fix; for this code it recommends " +
        "-solanaAggressiveGlobalDetection, which has been measured not to remove this error."

private const val HELP_LABEL = "Prover help, not a confirmed fix:"

private data class SiteKey(
    val kind: EncodingFailureKind,
    val code: Int,
    val sourceBlock: String,
    val devMessage: String,
    /** Null when [kind] does not include the user message in the key. */
    val userMessage: String?,
)

/**
 * Groups [failures] into at most [MAX_SITE_ALERTS] site alerts, in first-seen order.
 * When groups remain, appends one overflow alert that names every omitted rule.
 */
internal fun encodingFailureAlerts(failures: List<EncodingFailure>): List<EncodingAlert> {
    val groups = groupBySite(failures)
    val alerts = mutableListOf<EncodingAlert>()
    val limit = minOf(groups.size, MAX_SITE_ALERTS)
    for (index in 0 until limit) {
        alerts.add(siteAlert(groups[index]))
    }
    if (groups.size > MAX_SITE_ALERTS) {
        alerts.add(overflowAlert(groups.drop(MAX_SITE_ALERTS)))
    }
    return alerts
}

/** Null when [error] is not one of the encoding failures this alert covers. */
internal fun encodingFailureOrNull(ruleName: String, error: SolanaError): EncodingFailure? {
    return when (error) {
        is PointerAnalysisError -> retained(
            ruleName,
            EncodingFailureKind.POINTER_ANALYSIS,
            error.userInfo,
            error.devInfo.locInst,
            error.devInfo.msg,
            error.errorLocation,
        )
        is NoAssertionError -> retained(
            ruleName,
            EncodingFailureKind.NO_ASSERTION,
            error.userInfo,
            error.locInst,
            error.devMsg,
            error.locInst?.getSourceLocationInSourcesDir(),
        )
        is SmashedStack -> retained(
            ruleName,
            EncodingFailureKind.SMASHED_STACK,
            error.userInfo,
            error.locInst,
            error.devMsg,
            error.locInst?.getSourceLocationInSourcesDir(),
        )
        is FrameOverlapsStackArguments -> retained(
            ruleName,
            EncodingFailureKind.FRAME_OVERLAPS_STACK_ARGUMENTS,
            error.userInfo,
            error.locInst,
            error.devMsg,
            error.locInst.getSourceLocationInSourcesDir(),
        )
        is HeapExhausted -> retained(
            ruleName,
            EncodingFailureKind.HEAP_EXHAUSTED,
            error.userInfo,
            locInst = null,
            devMsg = "",
            jumpToDefinition = null,
        )
        is UnsupportedCall -> retained(
            ruleName,
            EncodingFailureKind.UNSUPPORTED_CALL,
            error.userInfo,
            error.locInst,
            error.devMsg,
            error.locInst.getSourceLocationInSourcesDir(),
        )
        else -> null
    }
}

private fun retained(
    ruleName: String,
    kind: EncodingFailureKind,
    userInfo: UserErrorInfo,
    locInst: LocatedSbfInstruction?,
    devMsg: String,
    jumpToDefinition: TreeViewLocation?,
): EncodingFailure {
    return EncodingFailure(
        ruleName = ruleName,
        code = userInfo.code,
        userMessage = userInfo.msg,
        help = userInfo.help,
        sourceBlock = inlinedSourceBlock(locInst),
        devMessage = devMsg,
        devAddress = locInst?.inst?.metaData?.getVal(SbfMeta.SBF_ADDRESS),
        jumpToDefinition = jumpToDefinition,
        kind = kind,
    )
}

private fun groupBySite(failures: List<EncodingFailure>): List<List<EncodingFailure>> {
    val groups = mutableMapOf<SiteKey, MutableList<EncodingFailure>>()
    for (failure in failures) {
        val members = groups.getOrPut(failure.siteKey()) { mutableListOf() }
        members.add(failure)
    }
    return groups.values.map { it.toList() }
}

private fun EncodingFailure.siteKey(): SiteKey {
    val messageInKey = when (kind) {
        EncodingFailureKind.SMASHED_STACK,
        EncodingFailureKind.FRAME_OVERLAPS_STACK_ARGUMENTS,
        EncodingFailureKind.HEAP_EXHAUSTED,
        EncodingFailureKind.UNSUPPORTED_CALL -> userMessage
        EncodingFailureKind.POINTER_ANALYSIS, EncodingFailureKind.NO_ASSERTION -> null
    }
    return SiteKey(kind, code, sourceBlock, devMessage, messageInKey)
}

private fun siteAlert(members: List<EncodingFailure>): EncodingAlert {
    val first = members.first()
    val names = cappedRuleNames(members.map { it.ruleName })
    val userMessage = first.displayedUserMessage()
    return EncodingAlert(
        message = "[${first.code}] $userMessage ($names)",
        hint = siteHint(first, names),
        jumpToDefinition = first.jumpToDefinition,
    )
}

private fun EncodingFailure.displayedUserMessage(): String {
    return if (kind == EncodingFailureKind.NO_ASSERTION) {
        NO_ASSERTION_USER_MESSAGE
    } else {
        userMessage
    }
}

private fun siteHint(failure: EncodingFailure, names: String): String {
    return buildString {
        append(failure.kind.preamble())
        if (failure.code == ABSOLUTE_ADDRESS_CODE) {
            append('\n')
            append(ABSOLUTE_ADDRESS_SENTENCE)
        }
        append("\n\n")
        append(siteBlock(failure, names))
        if (failure.code != ABSOLUTE_ADDRESS_CODE && failure.help.isNotEmpty()) {
            append("\n\n")
            append(HELP_LABEL)
            append('\n')
            append(failure.help)
        }
    }
}

private fun siteBlock(failure: EncodingFailure, names: String): String {
    return buildString {
        append("[${failure.code}] ${failure.displayedUserMessage()}\n")
        append("rules: $names")
        if (failure.sourceBlock.isNotEmpty()) {
            append('\n')
            append(failure.sourceBlock.trimEnd('\n'))
        }
        val dev = devLine(failure.devMessage, failure.devAddress)
        if (dev != null) {
            append('\n')
            append(dev)
        }
    }
}

/** Absent when [devMessage] is empty. The address prefix is omitted when the instruction has no SBF address. */
private fun devLine(devMessage: String, devAddress: ULong?): String? {
    if (devMessage.isEmpty()) {
        return null
    }
    return if (devAddress != null) {
        "at 0x${devAddress.toString(16)}: $devMessage"
    } else {
        devMessage
    }
}

private fun EncodingFailureKind.preamble(): String {
    return when (this) {
        EncodingFailureKind.POINTER_ANALYSIS -> POINTER_ANALYSIS_PREAMBLE
        EncodingFailureKind.NO_ASSERTION -> NO_ASSERTION_PREAMBLE
        EncodingFailureKind.SMASHED_STACK -> SMASHED_STACK_PREAMBLE
        EncodingFailureKind.FRAME_OVERLAPS_STACK_ARGUMENTS -> FRAME_OVERLAPS_STACK_ARGUMENTS_PREAMBLE
        EncodingFailureKind.HEAP_EXHAUSTED -> HEAP_EXHAUSTED_PREAMBLE
        EncodingFailureKind.UNSUPPORTED_CALL -> UNSUPPORTED_CALL_PREAMBLE
    }
}

private fun cappedRuleNames(names: List<String>): String {
    if (names.size <= MAX_NAMES_ON_SITE) {
        return names.joinToString(", ")
    }
    val shown = names.take(MAX_NAMES_ON_SITE).joinToString(", ")
    val more = names.size - MAX_NAMES_ON_SITE
    return "$shown, and $more more rules"
}

private fun overflowAlert(groups: List<List<EncodingFailure>>): EncodingAlert {
    val codes = groups.map { it.first().code }.distinct()
    val ruleNames = groups.flatMap { group -> group.map { it.ruleName } }.distinct()
    return EncodingAlert(
        message = overflowMessage(groups.size, codes),
        hint = overflowHint(groups.size, codes, ruleNames),
        jumpToDefinition = null,
    )
}

private fun overflowMessage(siteCount: Int, codes: List<Int>): String {
    val sites = if (siteCount == 1) { "site" } else { "sites" }
    return "$siteCount more encoding $sites omitted (codes ${codes.joinToString(", ")})"
}

private fun overflowHint(siteCount: Int, codes: List<Int>, ruleNames: List<String>): String {
    val omitted = if (siteCount == 1) {
        "1 more site was omitted."
    } else {
        "$siteCount more sites were omitted."
    }
    return listOf(
        OVERFLOW_PREAMBLE,
        omitted,
        "codes: ${codes.joinToString(", ")}",
        "rules: ${ruleNames.joinToString(", ")}",
        "Full source blocks for these sites are in Results.txt.",
    ).joinToString("\n")
}
