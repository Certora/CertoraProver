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

package sbf.tac

import datastructures.stdcollections.*
import report.CVTAlertReporter
import report.CVTAlertSeverity
import report.CVTAlertType
import sbf.SolanaConfig
import sbf.cfg.LocatedSbfInstruction
import sbf.cfg.SbfInstruction
import sbf.disassembler.SbfRegister
import sbf.domains.*
import sbf.sbfLogger
import utils.CheckedUrl
import vc.data.TACCmd
import vc.data.TACSymbol
import java.util.concurrent.ConcurrentHashMap

/** How the TAC encoding models a call without a summary, for [UnresolvedCallReport] */
sealed class UnresolvedCallModel {
    /** [SolanaConfig.HavocUnresolvedCalls] is off: the call writes nothing through [pointerArgs] */
    data class WritesNothing(val pointerArgs: List<SbfRegister>) : UnresolvedCallModel()

    /** The memory splitter does not know the memory reachable from the arguments: the call writes nothing */
    object NotModeled : UnresolvedCallModel()

    /** The call is assumed to write nothing the program reads: see [memory] */
    data class AssumedUnchanged(val memory: UnresolvedCallMemory.AssumedUnchanged) : UnresolvedCallModel()

    data class Writes(val assumptions: TACMemSplitter.UnresolvedCallAssumptions) : UnresolvedCallModel()
}

/**
 * The calls without a summary whose encoding can make a result unsound, by function.
 * A call site whose encoding assumes nothing is not recorded.
 */
class UnresolvedCallReport {
    private val calls: MutableMap<String, MutableList<UnresolvedCallModel>> = mutableMapOf()

    fun record(fname: String, model: UnresolvedCallModel) {
        val assumesNothing = model is UnresolvedCallModel.Writes && model.assumptions.let {
            it.unchangedPointers == 0 && it.unknownTargets == 0 && it.stackPointersInMemory == 0 &&
                it.untrackedPointerArgs == 0
        }
        if (!assumesNothing) {
            calls.getOrPut(fname) { mutableListOf() } += model
        }
    }

    private fun describe(models: List<UnresolvedCallModel>): String {
        val writesNothing = models.filterIsInstance<UnresolvedCallModel.WritesNothing>()
        val writes = models.filterIsInstance<UnresolvedCallModel.Writes>().map { it.assumptions }
        return listOfNotNull(
            writesNothing.takeIf { it.isNotEmpty() }?.let { m ->
                "writes nothing through its pointer arguments " +
                    "${m.flatMap { it.pointerArgs }.toSortedSet().joinToString { "r${it.value}" }} " +
                    "(-solanaHavocUnresolvedCalls is off)"
            },
            "writes nothing (the memory splitter cannot tell what it may write)"
                .takeIf { models.any { it is UnresolvedCallModel.NotModeled } },
            *models.filterIsInstance<UnresolvedCallModel.AssumedUnchanged>().map { it.memory }.toSet()
                .map { memory ->
                    when (memory) {
                        is UnresolvedCallMemory.DropsObject ->
                            "writes nothing: it drops the object that r${memory.arg.value} points to, which is not " +
                                "read afterwards, and is assumed to write no other memory"
                        is UnresolvedCallMemory.FormatsText ->
                            "writes nothing: it formats text into the writer that r${memory.output.value} points " +
                                "to, and the rule is assumed not to read that text"
                    }
                }.toTypedArray(),
            writes.sumOf { it.unchangedPointers }.takeIf { it > 0 }
                ?.let { "leaves the $it pointers in the memory it may write unchanged" },
            writes.sumOf { it.unknownTargets }.takeIf { it > 0 }
                ?.let { "writes nothing through $it pointers whose target is not known" },
            writes.sumOf { it.stackPointersInMemory }.takeIf { it > 0 }
                ?.let { "writes nothing through $it pointers to other stack objects" },
            writes.sumOf { it.untrackedPointerArgs }.takeIf { it > 0 }
                ?.let { "writes nothing through $it pointer arguments that the pointer analysis does not track" },
        ).joinToString("; ")
    }

    /**
     * Log the functions recorded here for [rule], each with what its encoding assumes at its call sites in [rule], and
     * raise an alert that names those not named in the alert of an earlier rule
     */
    fun report(rule: String) {
        if (calls.isEmpty()) {
            return
        }
        val msg = "The following functions are neither inlined nor summarized, and their encoding assumes " +
            "what they do to memory. A result that depends on these assumptions may be unsound"
        val newFunctions = calls.keys.sorted().filter { alerted.add(it) }
        if (newFunctions.isNotEmpty()) {
            CVTAlertReporter.reportAlert(
                type = CVTAlertType.SUMMARIZATION,
                severity = CVTAlertSeverity.WARNING,
                message = "$msg: ${newFunctions.joinToString(prefix = "[", postfix = "]")}",
                jumpToDefinition = null,
                url = CheckedUrl.SOLANA_INLINING
            )
        }
        sbfLogger.warn {
            val sb = StringBuilder("Rule $rule: $msg.\n\n")
            calls.keys.sorted().forEach { fname -> sb.append("\t$fname ${describe(calls.getValue(fname))}\n") }
            sb.append(
                "\nFor each one, add `#[inline] ^name$` to an inlining file, give it a summary in a summaries " +
                    "file, or, if it writes no memory, mark it `#[reads_only]` in a summaries file.\n"
            )
            sb.toString()
        }
    }

    companion object {
        /** The functions an alert has named: the rules of a run mostly call the same functions */
        private val alerted: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}

/** The memory writes of [locInst], a call without a summary, and the record of its model in [unresolvedCalls] */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun <TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags : IPTANodeFlags<TFlags>> translateUnresolvedCall(
    locInst: LocatedSbfInstruction
): List<TACCmd.Simple> {
    val call = locInst.inst
    check(call is SbfInstruction.Call) { "translateUnresolvedCall expects a call instead of $call" }
    val args = unresolvedCallArgs(call) ?: return listOf()
    return when (val memory = unresolvedCallMemory(call)) {
        UnresolvedCallMemory.Unchanged -> {
            val pointerArgs = args.filter { types.typeAtInstruction(locInst, it) is SbfType.PointerType }
            if (pointerArgs.isNotEmpty()) {
                unresolvedCalls.record(call.name, UnresolvedCallModel.WritesNothing(pointerArgs))
            }
            listOf()
        }
        is UnresolvedCallMemory.AssumedUnchanged -> {
            unresolvedCalls.record(call.name, UnresolvedCallModel.AssumedUnchanged(memory))
            listOf()
        }
        is UnresolvedCallMemory.Writes ->
            when (val info = mem.getTACMemoryFromUnresolvedCall(locInst)) {
                null -> listOf()
                TACMemSplitter.UnresolvedCallInfo.NotModeled -> {
                    unresolvedCalls.record(call.name, UnresolvedCallModel.NotModeled)
                    listOf()
                }
                is TACMemSplitter.UnresolvedCallInfo.Writes -> {
                    unresolvedCalls.record(call.name, UnresolvedCallModel.Writes(info.assumptions))
                    havocWrites(info)
                }
            }
    }
}

/**
 * Havoc what [info] may write. Each restored pointer is read before and written back after, in order, so that the
 * pointer it is read through still has its old value.
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
private fun <TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags : IPTANodeFlags<TFlags>> havocWrites(
    info: TACMemSplitter.UnresolvedCallInfo.Writes
): List<TACCmd.Simple> {
    val cmds = mutableListOf<TACCmd.Simple>()
    val addresses = mutableMapOf<TACMemSplitter.RestoredPointer, TACSymbol.Var>()
    val values = mutableMapOf<TACMemSplitter.RestoredPointer, TACSymbol.Var>()
    for (pointer in info.restoredPointers) {
        val base = when (val source = pointer.source) {
            is TACMemSplitter.PointerSource.Reg -> sbfTacB.mkVar(source.reg)
            is TACMemSplitter.PointerSource.Stack -> source.v.tacVar
            is TACMemSplitter.PointerSource.Restored -> values.getValue(source.pointer)
        }
        val address = computeTACMapIndex(base, PTAOffset(pointer.delta), cmds)
        val value = vFac.mkFreshIntVar()
        cmds += sbfTacB.load(value, address, POINTER_WIDTH, pointer.map.tacVar)
        addresses[pointer] = address
        values[pointer] = value
    }
    cmds += havocScalars(info.stackVars)
    cmds += info.maps.map { havoc(it.tacVar) }
    for (pointer in info.restoredPointers) {
        cmds += store(pointer.map.tacVar, addresses.getValue(pointer), values.getValue(pointer))
    }
    return cmds
}

private const val POINTER_WIDTH: Short = 8
