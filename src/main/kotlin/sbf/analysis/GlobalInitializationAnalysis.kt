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

package sbf.analysis

import sbf.cfg.*
import sbf.disassembler.*
import datastructures.stdcollections.*
import sbf.SolanaConfig
import sbf.callgraph.SolanaFunction
import sbf.domains.INumValue
import sbf.domains.IOffset
import sbf.domains.SbfType
import utils.*

/**
 * This class contains the information needed to emit TAC code that initializes the content of the global variable [gv]
 * - [largestOffset] is the number of bytes of [gv], from its start, that are initialized.
 *   It is inferred from the uses of [gv] in the program (see [readOnlyInitializer] and [writableInitializer]).
 * - [stride] is the distance between the offsets of two consecutive stored values, each of which holds [stride] bytes.
 *   TAC byte maps hold one value per address, and a load returns that value whatever its width, so every load of [gv]
 *   has width [stride]. A [stride] of 0 stores nothing.
 * - [accesses] are the instructions where [gv] is accessed. They are needed so that we can ask the memory splitter
 *   which TAC byte map holds [gv]. All of them access the same byte map, but the memory splitter may know nothing
 *   about an access that it considers unreachable.
 * - [values] is the list of signed 64-bit values.
 *   Each value represents the content of `*(gv+(i*[stride]))` where `i` is the index of the value in [values]
 */
data class GlobalVarInitializer(val gv: SbfGlobalVariable,
                                val largestOffset: Short,
                                val stride: Short,
                                val accesses: List<GlobalAccess>,
                                val values: List<Long>)

/**
 * An instruction [locInst] that accesses a global variable through the pointer held in [reg].
 * For a load, [reg] is the base register; for a `memcmp`, it is either R1 or R2 depending on which operand points to
 * the global variable.
 */
data class GlobalAccess(val locInst: LocatedSbfInstruction, val reg: SbfRegister)



/**
 * Read the initial values of a global variable from the ELF binary data.
 *
 * Reads [largestOffset] bytes starting at [address], splits them into words of [stride] bytes each,
 * and converts each word to a signed [Long] (interpreting bytes as unsigned, respecting endianness).
 */
fun readGlobalVarValues(
    address: Long,
    largestOffset: Short,
    stride: Short,
    elf: IElfFileView
): List<Long> {
    val content = elf.getAsConstantString(address, largestOffset.toLong())
    val bytes = content.map { it.code.toUByte() }
    var j = 0
    val word = ArrayList<UByte>()
    val values = ArrayList<Long>()
    for (byte in bytes) {
        word.add(byte)
        j++
        if (j == stride.toInt()) {
            // Converts the unsigned value a BigInteger
            val bigInteger = if (elf.isLittleEndian()) {
                word.reversed()
            } else {
                word
            }.toPositiveBigInteger()
            // Converts the positive BigInteger to a signed decimal
            val decimalVal = bigInteger.toLong()
            values.add(decimalVal)
            // reset word
            j = 0
            word.clear()
        }
    }
    return values
}


/**
 * A load `*(reg + [immOffset])` of [width] bytes from [gv], where `reg` is the register of [access].
 * [relOffsets] are the possible offsets of the load relative to the start of [gv], or null if they are not statically known.
 */
private data class GlobalRead(
    val gv: SbfGlobalVariable,
    val access: GlobalAccess,
    val width: Short,
    val immOffset: Short,
    val relOffsets: List<Long>?
)

/**
 * It extracts information about the initialization of some global variables.
 * This info (`GlobalVarInitializer`) will be used during TAC encoding to emit TAC code.
 *
 * The analysis searches for all global reads and keeps track only of the largest read offset.
 * Then, the TAC lowering of the global initialization will add stores for all words starting from zero offset up to the largest read offset.
 * Some of these stores may be dead, and we rely on TAC optimizations to remove them.
 */
fun <TNum: INumValue<TNum>, TOffset: IOffset<TOffset>> runGlobalInitializationAnalysis(
    cfg: SbfCFG,
    scalarAnalysis: IRegisterTypes<TNum, TOffset>,
    elf: IElfFileView
): List<GlobalVarInitializer>  {

    fun getGlobalPointer(locInst: LocatedSbfInstruction, reg: Value.Reg) =
        scalarAnalysis.typeAtInstruction(locInst, reg.r) as? SbfType.PointerType.Global<TNum, TOffset>

    val globalReads: MutableList<GlobalRead> = mutableListOf()
    val memcmpAccesses: MutableMap<SbfGlobalVariable, MutableList<GlobalAccess>> = mutableMapOf()

    for (b in cfg.getBlocks().values) {
        for (locInst in b.getLocatedInstructions()) {
            val inst = locInst.inst
            when  {
                inst is SbfInstruction.Mem && inst.isLoad -> {
                    val (width, base, offset) = inst.access
                    val ptr = getGlobalPointer(locInst, base.reg) ?: continue
                    val gv = ptr.global ?: continue
                    // The offset of a global pointer is an absolute address
                    val relOffsets = ptr.offset.add(offset.toLong()).toLongList()
                        .takeIf { it.isNotEmpty() }
                        ?.map { it - gv.address }
                    globalReads.add(GlobalRead(gv, GlobalAccess(locInst, base.reg.r), width, offset, relOffsets))
                }
                inst is SbfInstruction.Call && inst.name == SolanaFunction.SOL_MEMCMP.syscall.name -> {
                    // We only lower global variables that might contain pubkeys

                    val len = (scalarAnalysis.typeAtInstruction(locInst, SbfRegister.R3) as? SbfType.NumType)?.value?.toLongOrNull()
                    if (len != 32L) {
                        continue
                    }
                    for (reg in listOf(SbfRegister.R1, SbfRegister.R2)) {
                        val gv = getGlobalPointer(locInst, Value.Reg(reg))?.global ?: continue
                        memcmpAccesses.getOrPut(gv) { mutableListOf() }.add(GlobalAccess(locInst, reg))
                    }
                }
                else -> {}
            }
        }
    }

    val readsByGlobal = globalReads.groupBy { it.gv }
    val loadInitializers = readsByGlobal.values
        .mapNotNull { reads ->
            if (elf.isReadOnlyGlobalVariable(reads.first().gv.address)) {
                readOnlyInitializer(reads, cfg, elf)
            } else {
                writableInitializer(reads, cfg)
            }
        }
        .associateBy { it.gv }
    val memcmpInitializers = memcmpAccesses.mapValues { (gv, accesses) ->
        GlobalVarInitializer(gv, 32, 8, accesses, listOf())
    }
    return (loadInitializers.keys + memcmpInitializers.keys)
        .mapNotNull { gv ->
            // A load that produced no initializer still reads the byte map, so it vetoes a stride other than its width.
            takeIfLoadsMatchStride(
                combineInitializers(listOfNotNull(loadInitializers[gv], memcmpInitializers[gv])),
                readsByGlobal[gv].orEmpty()
            )
        }
        .map { populateValues(it, elf) }
}

/**
 * [initializer] stores one word per address. A load returns that word whatever its width, so this keeps [initializer]
 * only when every load in [reads] has that stride.
 */
private fun takeIfLoadsMatchStride(
    initializer: GlobalVarInitializer?,
    reads: List<GlobalRead>
): GlobalVarInitializer? = initializer?.takeIf { chosen -> reads.all { it.width == chosen.stride } }

/**
 * Return the single initializer that stores values for a global variable from its [initializers], or null if none
 * stores values or they conflict.
 *
 * TAC byte maps hold one value per address, so initializers with different strides would store values of different
 * widths at the same address. Of the initializers with the same stride, the longest one covers the others.
 * The result keeps the accesses of all [initializers], since they all access the same byte map.
 */
private fun combineInitializers(initializers: List<GlobalVarInitializer>): GlobalVarInitializer? {
    val storing = initializers.filter { it.stride > 0 }
    return storing.map { it.stride }.uniqueOrNull()?.let {
        storing.maxBy { it.largestOffset }.copy(accesses = initializers.flatMap { it.accesses })
    }
}

private fun maxInitLength(readOnly: Boolean): Int {
    val configured = if (readOnly) {
        SolanaConfig.TACMaxGlobalInit.get()
    } else {
        SolanaConfig.TACMaxWritableGlobalInit.get()
    }
    return minOf(configured, Short.MAX_VALUE.toInt())
}

/**
 * Return the initializer for the read-only global variable read by [reads], or null if it should not be initialized.
 *
 * The global variable is initialized only if its initial value matters: either some read is used in a condition,
 * or some read is at a statically non-constant offset, which the scalar analysis does not replace with a constant.
 * The `size` of the global variable bounds the initialization when some read is at an unknown offset.
 * Every initialized byte must be read-only, since a pointer to the global variable may also point past its end.
 */
private fun readOnlyInitializer(reads: List<GlobalRead>, cfg: SbfCFG, elf: IElfFileView): GlobalVarInitializer? {
    val gv = reads.first().gv
    // Reads of different widths cannot all be served by values of a single width
    val width = reads.map { it.width }.uniqueOrNull() ?: return null
    val largestOffset = reads.monadicMap { read ->
        read.relOffsets
            ?.takeIf { relOffsets -> relOffsets.all { it >= 0 } }
            ?.let { it.max() + width }
            ?: gv.size.takeIf { read.relOffsets == null && gv.isSized() }
    }?.max() ?: return null

    val isInteresting = reads.any { it.relOffsets?.size != 1 || isUsedInCondition(it.access.locInst, cfg) }
    return if (isInteresting &&
        largestOffset <= maxInitLength(readOnly = true) &&
        elf.isReadOnlyGlobalVariable(gv.address, largestOffset)) {
        GlobalVarInitializer(gv, largestOffset.toShort(), width, reads.map { it.access }, listOf())
    } else {
        null
    }
}

/**
 * Return the initializer for the writable global variable read by [reads], or null if it should not be initialized.
 *
 * Rules may rely on writable globals (e.g., `static mut` mocks) that they do not initialize being nondeterministic,
 * so they are initialized only from reads of a single width at two or more constant non-negative offsets, some read
 * used in a condition, and only up to [SolanaConfig.TACMaxWritableGlobalInit] bytes.
 * [GlobalVarInitializer.largestOffset] is the largest `immOffset + width` and [GlobalVarInitializer.stride] is the
 * width. A read at an offset that is not a multiple of the width reads an address with no stored value.
 */
private fun writableInitializer(reads: List<GlobalRead>, cfg: SbfCFG): GlobalVarInitializer? {
    val width = reads.map { it.width }.uniqueOrNull() ?: return null
    val largestOffset = reads.maxOf { it.immOffset + width }
    val isInitialized = reads.all { it.immOffset >= 0 } &&
        reads.map { it.immOffset }.distinct().size > 1 &&
        reads.any { isUsedInCondition(it.access.locInst, cfg) } &&
        largestOffset <= maxInitLength(readOnly = false)
    return runIf(isInitialized) {
        GlobalVarInitializer(reads.first().gv, largestOffset.toShort(), width, reads.map { it.access }, listOf())
    }
}

/** Return true if [locInst]  is used in a condition **/
private fun isUsedInCondition(locInst: LocatedSbfInstruction, cfg: SbfCFG): Boolean {
    val b = cfg.getBlock(locInst.label)
    check(b != null)
    val inst = locInst.inst
    check(inst is SbfInstruction.Mem && inst.isLoad)
    val useLocInst = getNextUseInterBlock(b, locInst.pos+1, inst.value as Value.Reg)
    return if (useLocInst != null) {
        val useInst = useLocInst.inst
        (useInst is SbfInstruction.Jump.ConditionalJump ||
            useInst is SbfInstruction.Assume ||
            useInst is SbfInstruction.Select ||
            useInst is SbfInstruction.Assert)
    } else {
        false
    }
}

/**
 * Return a new global initializer with a new list of values that represent the initial content of [gvInit]`.gv`.
 *
 *  These are the steps to get those values:
 *  1. Get from the ELF file the sequence of [gvInit].`size` characters starting from [gvInit].`gv`'s address.
 *  2. Split that sequence in words of [gvInit].`stride` bytes
 *  3. For each word, convert the unsigned value of each byte to a hex value and concat all the hex values
 *  4. Convert each hex word to a signed decimal
 **/
private fun populateValues(
    gvInit: GlobalVarInitializer,
    elf: IElfFileView
): GlobalVarInitializer {
    check(gvInit.values.isEmpty()) {"populateValues expects an empty list of values"}
    val values = readGlobalVarValues(gvInit.gv.address, gvInit.largestOffset, gvInit.stride, elf)
    return gvInit.copy(values = values)
}
