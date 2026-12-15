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
import sbf.callgraph.SbfCallGraph
import sbf.cfg.OversizedFrame
import sbf.cfg.SBF_COMPILED_STACK_FRAME_SIZE
import sbf.cfg.SbfMeta
import sbf.inliner.InlinerConfig
import sbf.inliner.oversizedFrames
import sbf.sbfLogger

private const val ON_CHAIN =
    "On-chain, an access below r10 - $SBF_COMPILED_STACK_FRAME_SIZE either faults or lands in the caller's frame."

/**
 * A warning that [frame]'s function uses stack below its compiled frame. [rules] are the rules whose code reaches
 * that function.
 *
 * The Prover still encodes those rules. With `-solanaStackSize` above [SBF_COMPILED_STACK_FRAME_SIZE], the stack the
 * function uses below its compiled frame is private to the function in the analysis, while on-chain it is not.
 * When the function also passes arguments on the stack, the Prover runs those stores where the compiled code puts
 * them, so the locals they overwrite are overwritten in the analysis too.
 */
internal fun oversizedFrameAlert(frame: OversizedFrame, rules: List<String>): EncodingAlert {
    val uses = "Function \"${frame.function}\" uses at least ${frame.frameBytes} bytes of stack, more than the " +
        "$SBF_COMPILED_STACK_FRAME_SIZE-byte frame it was compiled for"
    val privateStack = "With -solanaStackSize above $SBF_COMPILED_STACK_FRAME_SIZE, the stack this function uses " +
        "below r10 - $SBF_COMPILED_STACK_FRAME_SIZE is private to it in the Prover. $ON_CHAIN " +
        "So results that depend on that stack may not hold on-chain."
    val (message, explanation) = when (frame) {
        is OversizedFrame.PassesStackArguments ->
            "[$FRAME_OVERLAPS_STACK_ARGUMENTS_CODE] $uses, and it passes arguments on the stack" to
                "A call with more than five arguments stores the extra ones at the bottom of the compiled frame, " +
                "from r10 - $SBF_COMPILED_STACK_FRAME_SIZE up. The locals of this function extend below that, " +
                "so the compiled program overwrites some of its own locals with those arguments. " +
                "The Prover still tries to check the listed rules, with those locals overwritten as the " +
                "compiled code does it. $privateStack " +
                "If one of the rules fails to encode or fails unexpectedly, this is a likely cause."
        is OversizedFrame.NoStackArguments ->
            "[$FRAME_EXCEEDS_COMPILED_SIZE_CODE] $uses" to
                "The Prover still tries to check the listed rules. $privateStack"
    }
    val names = cappedRuleNames(rules)
    val locInst = frame.lowestAccess.locInst
    val hint = buildString {
        append(explanation)
        append("\n\n")
        append("$message\n")
        append("rules: $names")
        inlinedSourceBlock(locInst).takeIf { it.isNotEmpty() }?.let { append("\n${it.trimEnd('\n')}") }
        val address = locInst.inst.metaData.getVal(SbfMeta.SBF_ADDRESS)
        append("\n${address?.let { "at 0x${it.toString(16)}: " }.orEmpty()}${locInst.inst}")
        append("\n\n$HELP_LABEL\n")
        append(
            "Reduce the stack usage of this function to at most $SBF_COMPILED_STACK_FRAME_SIZE bytes, " +
                "for example by moving large locals to the heap with Box or by splitting the function."
        )
    }
    return EncodingAlert(
        message = "$message ($names)",
        hint = hint,
        jumpToDefinition = locInst.getSourceLocationInSourcesDir(),
    )
}

/** A rule and the function its code starts from. */
internal data class RuleEntry(val rule: String, val function: String)

/**
 * One alert for each function with an oversized frame that a rule of [rules] reaches, naming those rules in the order
 * of [rules]. A function that passes no stack arguments gets one only when [stackFrameSize] is above
 * [SBF_COMPILED_STACK_FRAME_SIZE]: otherwise the Prover rejects its stack accesses anyway. A rule whose function
 * [cfgs] does not define reaches none.
 */
internal fun oversizedFrameAlerts(
    rules: List<RuleEntry>,
    cfgs: SbfCallGraph,
    inliningConfig: InlinerConfig,
    stackFrameSize: Long,
): List<EncodingAlert> {
    val framesByEntry = oversizedFrames(rules.map { it.function }, cfgs, inliningConfig)
    return rules
        .flatMap { rule -> framesByEntry[rule.function].orEmpty().map { frame -> frame to rule.rule } }
        .filter { (frame, _) ->
            frame is OversizedFrame.PassesStackArguments || stackFrameSize > SBF_COMPILED_STACK_FRAME_SIZE
        }
        .groupBy({ (frame, _) -> frame }, { (_, rule) -> rule })
        .mapNotNull { (frame, frameRules) ->
            try {
                oversizedFrameAlert(frame, frameRules.distinct())
            } catch (alertError: Exception) {
                // Formatting the alert reads DWARF. A failure there must not stop encoding.
                sbfLogger.warn { "Could not build a Solana alert for the frame of ${frame.function}: $alertError" }
                null
            }
        }
}
