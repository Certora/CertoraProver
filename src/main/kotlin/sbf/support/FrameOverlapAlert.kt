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
import sbf.cfg.SBF_COMPILED_STACK_FRAME_SIZE
import sbf.cfg.SbfMeta
import sbf.inliner.FrameOverlappingStackArguments

private const val FRAME_OVERLAPS_STACK_ARGUMENTS_CODE = 6002

/**
 * A warning that [overlap]'s function overwrites some of its own locals with the arguments it passes on the stack.
 * [rules] are the rules whose code reaches that function.
 *
 * The Prover still encodes those rules. It runs the argument stores where the compiled code puts them, so the
 * overwritten locals are overwritten in the analysis too. The stack the function uses below its compiled frame is
 * another matter: with `-solanaStackSize` above [SBF_COMPILED_STACK_FRAME_SIZE] it is private to the function in the
 * analysis, while on-chain it is the caller's frame or unmapped.
 */
internal fun frameOverlapAlert(overlap: FrameOverlappingStackArguments, rules: List<String>): EncodingAlert {
    val message = "[$FRAME_OVERLAPS_STACK_ARGUMENTS_CODE] Function \"${overlap.function}\" uses at least " +
        "${overlap.frameBytes} bytes of stack, more than the $SBF_COMPILED_STACK_FRAME_SIZE-byte frame it was " +
        "compiled for, and it passes arguments on the stack"
    val names = cappedRuleNames(rules)
    val locInst = overlap.lowestAccess.locInst
    val hint = buildString {
        append(
            "A call with more than five arguments stores the extra ones at the bottom of the compiled frame, " +
                "from r10 - $SBF_COMPILED_STACK_FRAME_SIZE up. The locals of this function extend below that, " +
                "so the compiled program overwrites some of its own locals with those arguments. " +
                "This is undefined behavior on-chain. " +
                "The Prover still tries to check the listed rules, with those locals overwritten as the " +
                "compiled code does it. With -solanaStackSize above $SBF_COMPILED_STACK_FRAME_SIZE, the stack " +
                "this function uses below r10 - $SBF_COMPILED_STACK_FRAME_SIZE is private to it in the Prover, " +
                "while on-chain it is the caller's frame or unmapped, so results that depend on it may not hold " +
                "on-chain. " +
                "If one of the rules fails to encode or fails unexpectedly, this is a likely cause."
        )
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
