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

package sbf.cfg

import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import datastructures.stdcollections.*

/** The frame pointer: in a static-frame program, the end of the current function's frame. */
val STACK_REG = Value.Reg(SbfRegister.R10)

private val CALL_CLOBBERED = setOf(
    SbfRegister.R0, SbfRegister.R1, SbfRegister.R2, SbfRegister.R3, SbfRegister.R4, SbfRegister.R5
)

/** A stack access, or the computation of a stack address, at [offset] from `r10`. */
data class FrameAccess(val locInst: LocatedSbfInstruction, val offset: Long)

/**
 * The stack accesses of a function at a known offset from `r10`, and whether it calls a function with more than
 * five arguments, which passes the caller's `r10` itself in `r5`.
 *
 * Stack addresses are tracked through register copies, `rX += imm` and `rX -= imm`. An address is known at the
 * start of a block when every path into it agrees on it.
 */
private class FrameUse(val accesses: List<FrameAccess>, val passesStackArguments: Boolean)

/** The registers that hold a stack address, with its offset from `r10`. */
private typealias StackOffsets = Map<SbfRegister, Long>

private val AT_ENTRY: StackOffsets = mapOf(SbfRegister.R10 to 0L)

private fun meet(a: StackOffsets, b: StackOffsets): StackOffsets = a.filter { (r, offset) -> b[r] == offset }

private fun SbfCFG.frameUse(): FrameUse {
    val entry = getEntry()
    val outOf = mutableMapOf<Label, StackOffsets>()
    fun inOf(b: SbfBasicBlock): StackOffsets =
        (b.getPreds().mapNotNull { outOf[it.getLabel()] } + listOfNotNull(AT_ENTRY.takeIf { b == entry }))
            .reduceOrNull(::meet) ?: AT_ENTRY

    // Each block's state only loses entries as more paths reach it, so this terminates.
    val worklist = ArrayDeque(listOf(entry))
    while (worklist.isNotEmpty()) {
        val b = worklist.removeFirst()
        val out = b.scanFrame(inOf(b)).out
        if (outOf.put(b.getLabel(), out) != out) {
            worklist.addAll(b.getSuccs())
        }
    }

    val blocks = getBlocks().values.map { it.scanFrame(inOf(it)) }
    return FrameUse(blocks.flatMap { it.accesses }, blocks.any { it.passesStackArguments })
}

private class BlockFrameScan(
    val out: StackOffsets,
    val accesses: List<FrameAccess>,
    val passesStackArguments: Boolean,
)

private fun SbfBasicBlock.scanFrame(atStart: StackOffsets): BlockFrameScan {
    val stackOffsetOf = atStart.toMutableMap()
    val accesses = mutableListOf<FrameAccess>()
    var passesStackArguments = false
    for (locInst in getLocatedInstructions()) {
        val inst = locInst.inst
        (inst as? SbfInstruction.Mem)?.access?.let { access ->
            stackOffsetOf[access.base.r]?.let { accesses.add(FrameAccess(locInst, it + access.offset)) }
        }
        val address = (inst as? SbfInstruction.Bin)?.let { bin ->
            stackAddressComputed(bin, stackOffsetOf)?.let { bin.dst.r to it }
        }
        if (inst is SbfInstruction.Call || inst is SbfInstruction.CallReg) {
            passesStackArguments = passesStackArguments || stackOffsetOf[SbfRegister.R5] == 0L
            CALL_CLOBBERED.forEach { stackOffsetOf.remove(it) }
        }
        // `r10` stays the end of this function's frame: `CVT_restore_scratch_registers` writes back the same value.
        inst.writeRegister.filter { it != STACK_REG }.forEach { stackOffsetOf.remove(it.r) }
        address?.let { (reg, offset) ->
            stackOffsetOf[reg] = offset
            accesses.add(FrameAccess(locInst, offset))
        }
    }
    return BlockFrameScan(stackOffsetOf, accesses, passesStackArguments)
}

private fun stackAddressComputed(bin: SbfInstruction.Bin, stackOffsetOf: Map<SbfRegister, Long>): Long? {
    val imm = (bin.v as? Value.Imm)?.v?.toLong()
    return when {
        bin.op == BinOp.MOV -> (bin.v as? Value.Reg)?.let { stackOffsetOf[it.r] }
        imm == null -> null
        bin.op == BinOp.ADD -> stackOffsetOf[bin.dst.r]?.plus(imm)
        bin.op == BinOp.SUB -> stackOffsetOf[bin.dst.r]?.minus(imm)
        else -> null
    }
}

/** Whether a call in this function has more than five arguments. See [FrameUse]. */
fun SbfCFG.passesStackArguments(): Boolean = frameUse().passesStackArguments

/**
 * A static-frame function that uses stack below its compiled frame ([SBF_COMPILED_STACK_FRAME_SIZE]).
 * [lowestAccess] is its lowest access there. See [FrameUse].
 */
sealed class OversizedFrame {
    abstract val function: String
    abstract val lowestAccess: FrameAccess
    val frameBytes: Long get() = -lowestAccess.offset

    /** The function also passes arguments on the stack, which overwrite some of its own locals. */
    data class PassesStackArguments(override val function: String, override val lowestAccess: FrameAccess) :
        OversizedFrame()

    /** The function passes no arguments on the stack. */
    data class NoStackArguments(override val function: String, override val lowestAccess: FrameAccess) :
        OversizedFrame()
}

fun SbfCFG.oversizedFrame(): OversizedFrame? {
    val use = frameUse()
    val lowest = use.accesses.filter { it.offset < -SBF_COMPILED_STACK_FRAME_SIZE }.minByOrNull { it.offset }
        ?: return null
    return if (use.passesStackArguments) {
        OversizedFrame.PassesStackArguments(getName(), lowest)
    } else {
        OversizedFrame.NoStackArguments(getName(), lowest)
    }
}
