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

package sbf.domains

import datastructures.stdcollections.*
import sbf.SolanaConfig
import sbf.cfg.SBF_STACK_FRAME_SIZE
import sbf.cfg.SbfInstruction
import sbf.cfg.SbfMeta
import sbf.cfg.Value
import sbf.disassembler.SbfRegister

/** What a call without a summary does to memory, as given to [SummaryVisitor.noSummaryFound] */
sealed interface UnresolvedCallMemory {
    /** The call writes no memory */
    object Unchanged : UnresolvedCallMemory

    /** The call is assumed to write nothing the program reads. The Prover warns about each such function. */
    sealed interface AssumedUnchanged : UnresolvedCallMemory

    /**
     * The call (`core::ptr::drop_in_place`) writes the object [arg] points to, which the program does not read
     * afterwards, and is assumed to write no other memory
     */
    data class DropsObject(val arg: SbfRegister) : AssumedUnchanged

    /**
     * The call (`core::fmt::write`, or the `fmt` method of a formatting trait) formats text into the writer or
     * `Formatter` that [output] points to. It is assumed that the program does not read that text: havocing the writer
     * loses, for example, the length of a buffer on the stack.
     */
    data class FormatsText(val output: SbfRegister) : AssumedUnchanged

    /** The call may write memory, but not the pointers stored there. See [unresolvedCallStackWrites] for the stack. */
    sealed interface Writes : UnresolvedCallMemory {
        /** The registers that may point to memory the call writes */
        val args: List<SbfRegister>
    }

    /** The call may write any data reachable from the pointers in [args] */
    data class WritesThroughArgs(override val args: List<SbfRegister>) : Writes

    /**
     * The call writes the [size] bytes that [ptr] points to, and nothing reachable from them. If [size] is not known,
     * it writes up to the end of the object.
     */
    data class WritesBytes(val ptr: SbfRegister, val size: ByteCount) : Writes {
        override val args: List<SbfRegister> get() = listOf(ptr)
    }

    /** The number of bytes [WritesBytes] writes */
    sealed interface ByteCount {
        data class InRegister(val reg: SbfRegister) : ByteCount
        data class Constant(val bytes: Long) : ByteCount
    }
}

/**
 * The arguments of [call], a call without a summary, if the Prover has no built-in model of its memory effect.
 * Syscalls, CVT and compiler-rt functions have one, and so do allocation functions.
 * The arguments are `r1` up to the known arity of [call] (`#[never_inline(n)]`), or `r1`-`r5`.
 */
fun unresolvedCallArgs(call: SbfInstruction.Call): List<SbfRegister>? =
    if (call.isExternalFn() || call.isAbort() || call.isAllocFn() || call.isDeallocFn() || call.isReallocFn()) {
        null
    } else {
        val arity = call.metaData.getVal(SbfMeta.KNOWN_ARITY) ?: SbfRegister.maxArgument.value.toInt()
        (SbfRegister.R1.value..SbfRegister.maxArgument.value)
            .take(arity)
            .map { SbfRegister.getByValue(it.toByte()) }
    }

/** The memory effect of [call], a call without a summary: see [SolanaConfig.HavocUnresolvedCalls] */
fun unresolvedCallMemory(call: SbfInstruction.Call): UnresolvedCallMemory {
    val args = unresolvedCallArgs(call)
    return when {
        args == null || !SolanaConfig.HavocUnresolvedCalls.get() -> UnresolvedCallMemory.Unchanged
        call.name == MEMHAVOC ->
            UnresolvedCallMemory.WritesBytes(SbfRegister.R1, UnresolvedCallMemory.ByteCount.InRegister(SbfRegister.R2))
        call.name == MEMCHR_ALIGNED ->
            UnresolvedCallMemory.WritesBytes(SbfRegister.R1, UnresolvedCallMemory.ByteCount.Constant(OPTION_USIZE_SIZE))
        DROP_IN_PLACE.matchesAt(call.name, 0) -> UnresolvedCallMemory.DropsObject(SbfRegister.R1)
        call.name == FMT_WRITE -> UnresolvedCallMemory.FormatsText(SbfRegister.R1)
        isFmtTraitMethod(call.name) -> UnresolvedCallMemory.FormatsText(SbfRegister.R2)
        else -> UnresolvedCallMemory.WritesThroughArgs(args)
    }
}

/** cvlr's `memhavoc_c(data: *mut u8, size: usize)` */
private const val MEMHAVOC = "memhavoc_c"

/**
 * `core::slice::memchr::memchr_aligned(x: u8, text: &[u8]) -> Option<usize>`: it only reads `text`, and returns its
 * result through the pointer in `r1`
 */
private const val MEMCHR_ALIGNED = "core::slice::memchr::memchr_aligned"

private const val OPTION_USIZE_SIZE = 16L

/** `core::fmt::write(output: &mut dyn Write, args: Arguments)`: `r1` is the data pointer of `output` */
private const val FMT_WRITE = "core::fmt::write"

/** The formatting traits of `core::fmt`, whose method is `fmt(&self, f: &mut Formatter)` */
private val FMT_TRAITS =
    setOf("Display", "Debug", "LowerHex", "UpperHex", "Octal", "Binary", "LowerExp", "UpperExp", "Pointer")

/**
 * Whether [name] is `<T as core::fmt::Display>::fmt` or `<impl core::fmt::Display for T>::fmt`, for any of
 * [FMT_TRAITS]
 */
private fun isFmtTraitMethod(name: String): Boolean {
    if (name.substringAfterLast(">", "") != "::fmt") {
        return false
    }
    val asTrait = name.substringAfterLast(" as core::fmt::", "").substringBefore(">")
    val implTrait = name.substringAfterLast("<impl core::fmt::", "").substringBefore(" for ")
    return asTrait in FMT_TRAITS || implTrait in FMT_TRAITS
}

/** `core::ptr::drop_in_place<T>(ptr: *mut T)`, one function per type `T` */
private val DROP_IN_PLACE = Regex.fromLiteral("core::ptr::drop_in_place<")

/** Whether [inst] is a call without a summary that may write memory */
fun MemorySummaries.writesThroughArgs(inst: SbfInstruction): Boolean =
    inst is SbfInstruction.Call && getSummary(inst.name) == null &&
        unresolvedCallMemory(inst) is UnresolvedCallMemory.Writes

/** The stack bytes `[start, end)`, at absolute stack offsets */
data class StackRange(val start: Long, val end: Long) {
    init { require(start < end) { "empty stack range [$start, $end)" } }
    val size: Long get() = end - start
}

/**
 * The stack that an unresolved call may write.
 *
 * The size of a stack object is not known, so the call may write from the offset an argument points to up to the end
 * of the frame that holds it: an object does not span frames. Under dynamic frames the frame bounds are not known,
 * so the range extends to the top of the stack. A call that writes a known number of bytes writes only those, and
 * follows no pointer.
 *
 * @param ranges the bytes the call may write
 * @param pointerSlots the 8-byte slots in [ranges], by offset, that hold a pointer. The call leaves them unchanged.
 *   A call that may write through its arguments follows the stack pointers among them: it may also write what they
 *   point to.
 * @param unknownOffsets the number of stack pointers, among the arguments and [pointerSlots], whose offset is not
 *   statically known. The call writes nothing through them.
 */
data class UnresolvedCallStackWrites(
    val ranges: List<StackRange>,
    val pointerSlots: Set<Long>,
    val unknownOffsets: Int,
) {
    fun contains(offset: Long) = ranges.any { offset >= it.start && offset < it.end }

    fun isPointerSlot(offset: Long, width: Long) = width == POINTER_SIZE && offset in pointerSlots
}

private const val POINTER_SIZE = 8L

private fun frameEnd(offset: Long, useDynamicFrames: Boolean): Long? =
    if (useDynamicFrames) {
        0L.takeIf { offset < it }
    } else {
        Math.floorDiv(offset, SBF_STACK_FRAME_SIZE) * SBF_STACK_FRAME_SIZE + SBF_STACK_FRAME_SIZE
    }

/** The stack that a call with effect [memory] may write, given [scalars] right before the call */
fun <TNum : INumValue<TNum>, TOffset : IOffset<TOffset>> unresolvedCallStackWrites(
    memory: UnresolvedCallMemory.Writes,
    scalars: ScalarValueProvider<TNum, TOffset>,
    useDynamicFrames: Boolean,
): UnresolvedCallStackWrites {
    val size = (memory as? UnresolvedCallMemory.WritesBytes)?.let { writesBytes ->
        when (val count = writesBytes.size) {
            is UnresolvedCallMemory.ByteCount.Constant -> count.bytes
            is UnresolvedCallMemory.ByteCount.InRegister ->
                (scalars.getAsScalarValue(Value.Reg(count.reg)).type() as? SbfType.NumType)?.value?.toLongOrNull()
        }
    }
    val followsPointers = memory is UnresolvedCallMemory.WritesThroughArgs
    var unknownOffsets = 0
    val worklist = ArrayDeque<Long>()
    fun addTarget(type: SbfType<TNum, TOffset>) {
        if (type is SbfType.PointerType.Stack) {
            val offsets = type.offset.toLongList()
            if (offsets.isEmpty()) {
                unknownOffsets++
            } else {
                worklist.addAll(offsets)
            }
        }
    }

    memory.args.forEach { addTarget(scalars.getAsScalarValue(Value.Reg(it)).type()) }

    val visited = mutableSetOf<Long>()
    val ranges = mutableListOf<StackRange>()
    val pointerSlots = mutableSetOf<Long>()
    while (worklist.isNotEmpty()) {
        val start = worklist.removeFirst()
        if (!visited.add(start)) {
            continue
        }
        val end = size?.takeIf { it >= 0 }?.let { runCatching { Math.addExact(start, it) }.getOrNull() }
            ?: frameEnd(start, useDynamicFrames)
        if (end == null) {
            unknownOffsets++
            continue
        }
        if (end <= start) {
            continue
        }
        ranges += StackRange(start, end)
        var slot = Math.floorDiv(start + POINTER_SIZE - 1, POINTER_SIZE) * POINTER_SIZE
        while (slot + POINTER_SIZE <= end) {
            val type = scalars.getStackContent(slot, POINTER_SIZE.toByte()).type()
            if (type is SbfType.PointerType && pointerSlots.add(slot) && followsPointers) {
                addTarget(type)
            }
            slot += POINTER_SIZE
        }
    }
    return UnresolvedCallStackWrites(mergeRanges(ranges), pointerSlots, unknownOffsets)
}

private fun mergeRanges(ranges: List<StackRange>): List<StackRange> =
    ranges.sortedBy { it.start }.fold(mutableListOf()) { merged, r ->
        val last = merged.lastOrNull()
        if (last != null && r.start <= last.end) {
            merged[merged.lastIndex] = StackRange(last.start, maxOf(last.end, r.end))
        } else {
            merged += r
        }
        merged
    }
