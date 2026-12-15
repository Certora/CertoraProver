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

package sbf.domains

import sbf.disassembler.*
import sbf.cfg.*
import sbf.support.*
import datastructures.stdcollections.*
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import sbf.callgraph.SolanaFunction

/** For internal errors **/
class ScalarDomainError(msg: String): SolanaInternalError("ScalarDomain error: $msg")

/**
 * Result of resolving a memory access (base register + offset) to concrete stack offsets.
 **/
sealed class StackAccessResolution {
    /** The type of the base register is top (unknown) **/
    object UnknownBase : StackAccessResolution()
    /** The base register is not a stack pointer **/
    object NonStack : StackAccessResolution()
    /** The stack offset could not be resolved to a concrete value **/
    object UnknownOffset : StackAccessResolution()
    /** One or more concrete stack offsets **/
    data class KnownOffsets(val offsets: List<Long>) : StackAccessResolution() {
        init { check(offsets.isNotEmpty()) }
    }
}

/**
 * Resolves a memory access at [baseReg] + [offset] to concrete stack offsets,
 * using [scalars] to look up the type of [baseReg].
 **/
fun <TNum, TOffset, D> resolveStackAccess(
    baseReg: Value.Reg,
    offset: Long,
    scalars: D
): StackAccessResolution
where TNum: INumValue<TNum>,
      TOffset: IOffset<TOffset>,
      D: ScalarValueProvider<TNum, TOffset> {

    val baseTy = scalars.getAsScalarValue(baseReg).type()
    if (baseTy.isTop()) {
        return StackAccessResolution.UnknownBase
    }

    val stackPtrTy = (baseTy as? SbfType.PointerType.Stack)
        ?: return StackAccessResolution.NonStack

    val stackTOffsets = stackPtrTy.offset.add(offset)
    check(!stackTOffsets.isBottom())

    return when {
        stackTOffsets.isTop() -> StackAccessResolution.UnknownOffset
        else -> {
            val offsets = stackTOffsets.toLongList()
            check(offsets.isNotEmpty())
            StackAccessResolution.KnownOffsets(offsets)
        }
    }
}

// We define our own zip for PersistentList to avoid creating a new PersistentList from scratch
// Hopefully, the number of elements that are transformed is small so that there are few changes
// to the PersistentList
fun <A> PersistentList<A>.zipToPersistent(
    other: PersistentList<A>,
    transform: (A, A) -> A
): PersistentList<A> {
    check(this.size == other.size)
    val size = this.size
    var result = this
    for (i in 0 until size) {
        result = result.set(i, transform(this[i], other[i]))
    }
    return result
}

// We define our own map for PersistentList to avoid creating a new PersistentList from scratch.
// Hopefully, the number of elements that are transformed is small so that there are few changes
// to the PersistentList
fun <A> PersistentList<A>.mapToPersistent(
    transform: (A) -> A
): PersistentList<A> {
    val size = this.size
    var result = this
    for (i in 0 until size) {
        result = result.set(i, transform(this[i]))
    }
    return result
}

/**
 * Base class that contains lattice operations and some helpers to build scalar domains.
 *
 * This generic scalar domain consists of:
 *
 * - regular registers `r0,r1,...,r10` where each register is mapped to [ScalarValue]
 * - scratch stack where each register is mapped to [ScalarValue].
 *   This is a stack whose size is multiple of 4 which is the number of scratch registers.
 * - stack where each location is mapped to [ScalarValue]
 */
class ScalarBaseDomain<ScalarValue>(
    private var isBot: Boolean, /* to represent error or unreachable state */
    private val sFac: IScalarValueFactory<ScalarValue>,
    /** stack **/
    private var stack: StackEnvironment<ScalarValue>,
    /** registers r0-r10 **/
    private val registers: ArrayList<ScalarValue>,
    /**
     * The "scratch stack" tracks the saving and restoring of registers (r6–r10)
     * across calls and returns: on a call, r6–r10 are pushed; on a return,
     * the top five elements are popped and restored into r6–r10.
     *
     * Join, inclusion and widening expect scratch stacks with same depth. This is guaranteed structurally
     * by the WTO-based fixpoint: SBF enforces well-nested call/return pairs, so any loop either contains
     * no calls/returns or only matched ones, meaning the scratch stack depth is invariant at any loop head and
     * hence at any join point.
     *
     * The only subtlety is that "top" must preserve the scratch stack as-is, so that join, inclusion, and widening
     * can operate on two states with same stack depths. This is different from the usual case where "top" is a
     * single element. Here, there are many "top" elements, one per scratch stack configuration.
     *
     * We do not use `PersistentStack` because some operations require to modify an arbitrary element in the stack.
     */
    private var scratchRegisters: PersistentList<ScalarValue>

) where ScalarValue: StackEnvironmentValue<ScalarValue> {

    init {
        check(registers.all {!it.isBottom()}) {"ScalarBaseDomain does not expect bottom register"}
        check(scratchRegisters.all {!it.isBottom()}) {"ScalarBaseDomain does not expect bottom scratch register"}
    }

    constructor(sFac: IScalarValueFactory<ScalarValue>):
        this(isBot = false, sFac,
            StackEnvironment.makeTop(),
            ArrayList(NUM_OF_SBF_REGISTERS),
            persistentListOf()) {
        repeat(NUM_OF_SBF_REGISTERS) {
            registers.add(sFac.mkTop())
        }
    }

    companion object {
        fun <ScalarValue: StackEnvironmentValue<ScalarValue>> makeBottom(
            sFac: IScalarValueFactory<ScalarValue>
        ): ScalarBaseDomain<ScalarValue> {
            return ScalarBaseDomain(isBot = true, sFac,
                StackEnvironment.makeBottom(),
                arrayListOf(),
                persistentListOf()
            )
        }

        fun <ScalarValue: StackEnvironmentValue<ScalarValue>> makeTop(
            sFac: IScalarValueFactory<ScalarValue>
        ): ScalarBaseDomain<ScalarValue> {
            return ScalarBaseDomain(sFac)
        }

        /**
         *  Return if a stack [offset] is dead.
         *
         *  [topOfStack] is the value of `r10`.
         **/
        fun isDeadOffset(offset: Long, topOfStack: Long, useDynFrames: Boolean) =
            if (useDynFrames) {
                offset < topOfStack
            } else {
                offset > topOfStack
            }
    }

    fun deepCopy(): ScalarBaseDomain<ScalarValue> {
        val outRegisters = ArrayList<ScalarValue>(NUM_OF_SBF_REGISTERS)
        registers.forEach { outRegisters.add(it) }
        return ScalarBaseDomain(isBot, sFac, stack, outRegisters, scratchRegisters)
    }

    /** Lattice operations **/

    fun isBottom() = isBot

    fun isTop() = !isBottom() && stack.isTop() && registers.all {it.isTop()}

    fun setToBottom() {
        isBot = true
        stack = StackEnvironment.makeBottom()
        registers.clear()
        scratchRegisters = persistentListOf()
    }

    private fun setToTop(): ScalarBaseDomain<ScalarValue> {
        val res = makeTop(sFac)
        // Even if the abstract state is top, we need to copy the scratch stack.
        res.scratchRegisters = scratchRegisters
        return res
    }

    private fun joinOrWiden(
        other: ScalarBaseDomain<ScalarValue>,
        mergeRegister: (left: ScalarValue, right: ScalarValue) -> ScalarValue,
        mergeStack: (left: StackEnvironment<ScalarValue>, right: StackEnvironment<ScalarValue>) -> StackEnvironment<ScalarValue>
    ): ScalarBaseDomain<ScalarValue> {
        return if (isBottom()) {
            other.deepCopy()
        } else if (other.isBottom()) {
            deepCopy()
        } else if (isTop() || other.isTop()) {
            setToTop()
        } else {
            if (scratchRegisters.size != other.scratchRegisters.size) {
                throw ScalarDomainError("joinOrWiden: scratch register count mismatch")
            }

            val outRegisters = ArrayList<ScalarValue>(NUM_OF_SBF_REGISTERS)
            registers.forEachIndexed { i, it ->
                outRegisters.add(mergeRegister(it, other.registers[i]))
            }

            val outScratchRegs = scratchRegisters.zipToPersistent(other.scratchRegisters) {
                x, y -> mergeRegister(x,y)
            }

            ScalarBaseDomain(isBot = false, sFac,
                mergeStack(stack, other.stack),
                outRegisters,
                outScratchRegs
            )
        }
    }

    fun join(other: ScalarBaseDomain<ScalarValue>) =
        joinOrWiden(other, {x, y-> x.join(y)}, {x, y-> x.join(y)})

    fun widen(other: ScalarBaseDomain<ScalarValue>) =
        joinOrWiden(other, {x, y-> x.widen(y)}, {x, y-> x.widen(y)})

    fun lessOrEqual(other: ScalarBaseDomain<ScalarValue>): Boolean {
        if (other.isTop() || isBottom()) {
            return true
        } else if (other.isBottom() || isTop()) {
            return false
        } else {
            if (scratchRegisters.size != other.scratchRegisters.size) {
                throw ScalarDomainError("lessOrEqual: scratch register count mismatch")
            }

            registers.forEachIndexed { i, it ->
                if (!it.lessOrEqual(other.registers[i])) {
                    return false
                }
            }
            if (!stack.lessOrEqual(other.stack)) {
                return false
            }
            scratchRegisters.forEachIndexed{ i, it ->
                if (!it.lessOrEqual(other.scratchRegisters[i])) {
                    return false
                }
            }
        }
        return true
    }

    fun toString(includeScratchRegs: Boolean): String {
        return when {
            isBottom() -> "bottom"
            isTop() -> "top"
            else -> {
                val nonTopRegs = registers.mapIndexedNotNull { i, scalarValue ->
                    if (!scalarValue.isTop()) {
                        Value.Reg(SbfRegister.getByValue(i.toByte())) to scalarValue
                    } else {
                        null
                    }
                }

                val regsString = nonTopRegs.joinToString(",") { (reg, scalarVal) ->
                    "$reg->$scalarVal"
                }

                if (includeScratchRegs) {
                    "(Regs={$regsString},Stack=$stack,ScratchStack=$scratchRegisters)"
                } else {
                    "(Regs={$regsString},Stack=$stack)"
                }
            }
        }
    }

    override fun toString(): String = toString(includeScratchRegs = true)

    /** helpers for transfer functions **/

    private fun getIndex(reg: Value.Reg): Int {
        val idx = reg.r.value.toInt()
        if (idx in 0 until NUM_OF_SBF_REGISTERS) {
            return idx
        }
        throw ScalarDomainError("register $idx out-of-bounds")
    }

    fun getRegister(reg: Value.Reg): ScalarValue {
        check(!isBottom()) {"Unexpected getRegister on bottom"}
        return registers[getIndex(reg)]
    }

    /** Return false if `this` becomes bottom **/
    fun setRegister(reg: Value.Reg, value: ScalarValue): Boolean {
       return setRegister(getIndex(reg), value)
    }

    private fun setRegister(i: Int, value: ScalarValue): Boolean {
        check(!isBottom()) {"Unexpected setRegister on bottom"}
        check(i >=0 && i < registers.size)
        return if (value.isBottom()) {
            setToBottom()
            false
        } else {
            registers[i] = value
            true
        }
    }


    private fun pushScratchReg(v: ScalarValue) {
        scratchRegisters = scratchRegisters.add(v)
    }

    private fun popScratchReg(): ScalarValue {
        if (scratchRegisters.isEmpty()) {
            throw ScalarDomainError("scratch register stack is empty")
        }

        val lastIdx = scratchRegisters.lastIndex
        val last = scratchRegisters[lastIdx]
        scratchRegisters = scratchRegisters.removeAt(lastIdx)
        return last
    }

    fun removeDeadStackFields(topStack: Long, useDynFrames: Boolean) {
        stack = if (useDynFrames) {
            // useDynFrames: dead if offset < topStack
            stack.removeBelow(topStack)
        } else {
            // static frames: dead if offset > topStack
            stack.removeAbove(topStack)
        }
    }

    /**
     * Transfer function for `__CVT_save_scratch_registers`
     *
     * Save all scratch registers r6-r9 and r10.
     **/
    fun saveScratchRegisters() {
        check(!isBottom()) {"Unexpected saveScratchRegisters on bottom"}

        val regsToSave = SbfRegister.registersToSaveOrRestore
        // We push r6-r10 even if the abstract state is top
        for (r in regsToSave) {
            pushScratchReg(registers[r.value.toInt()])
        }
    }

    /**
     *  Transfer function for `__CVT_restore_scratch_registers`.
     *
     *  Restore all scratch registers r6-r9 and r10.
     **/
    fun restoreScratchRegisters() {
        check(!isBottom()) {"Unexpected restoreScratchRegisters on bottom"}

        val regsToRestore = SbfRegister.registersToSaveOrRestore
        if (scratchRegisters.size < regsToRestore.size) {
            throw ScalarDomainError("number of save/restore scratch register calls must match: $scratchRegisters")
        }

        // We pop r10-r6 even if the abstract state is top
        for (r in regsToRestore.reversed()) {
            setRegister(Value.Reg(r), popScratchReg())
        }
    }

    fun stackIterator() = stack.map { it.key to it.value}.iterator()

    fun forget(reg: Value.Reg) {
        if (!isBottom()) {
            setRegister(reg, sFac.mkTop())
        }
    }

    fun forget(regs: Iterable<Value.Reg>): ScalarBaseDomain<ScalarValue> {
        val out = deepCopy()
        return if (out.isBottom()) {
            out
        } else {
            regs.forEach { reg-> out.setRegister(reg, sFac.mkTop()) }
            out
        }
    }

    fun updateRegisters(pred: (oldVal: ScalarValue) -> Boolean, transformer: (oldVal: ScalarValue) -> ScalarValue) {
        if (!isBottom()) {
            for (i in 0 until registers.size) {
                val oldVal = registers[i]
                if (pred(oldVal)) {
                    val newVal = transformer(oldVal)
                    if (!setRegister(i, newVal)) {
                        return
                    }
                }
            }
        }
    }

    fun updateScratchRegisters(pred: (oldVal: ScalarValue) -> Boolean, transformer: (oldVal: ScalarValue) -> ScalarValue) {
        if (!isBottom()) {
            for (i in 0 until scratchRegisters.size) {
                val oldVal = scratchRegisters[i]
                if (pred(oldVal)) {
                    val newVal = transformer(oldVal)
                    check(!newVal.isBottom()) {"unexpected bottom in updateScratchRegisters"}
                    scratchRegisters = scratchRegisters.set(i, newVal)
                }
            }
        }
    }

    fun updateStack(pred: (oldVal: ScalarValue) -> Boolean, transformer: (oldVal: ScalarValue) -> ScalarValue) {
        if (!isBottom()) {
            val updates = mutableMapOf<ByteRange, ScalarValue>()
            for ((slice, oldVal) in stackIterator()) {
                if (pred(oldVal)) {
                    updates[slice] = transformer(oldVal)
                }
            }
            for ((slice, newVal) in updates) {
                updateStack(slice, newVal, isWeak= false)
            }
        }
    }

    fun updateStack(slice: ByteRange, newVal: ScalarValue, isWeak: Boolean) {
        if (isBottom()) {
            return
        }
        if (newVal.isBottom()) {
            setToBottom()
            return
        }

        stack = if (newVal.isTop()) {
            stack.remove(slice)
        } else {
            stack.put(slice, newVal, isWeak)
        }
    }

    fun removeStackSliceIf(offset: Long, len: Long, onlyPartial: Boolean, pred: (ByteRange) -> Boolean = {_->true}) {
        val slice = stack.inRange(offset, len, onlyPartial)
        for ((k,_) in slice) {
            if (pred(k)) {
                stack = stack.remove(k)
            }
        }
    }

    /** Remove every entry that [writes] may change: all in its ranges but the pointer slots */
    fun havocStack(writes: UnresolvedCallStackWrites) {
        for (range in writes.ranges) {
            removeStackSliceIf(range.start, range.size, onlyPartial = false) { k ->
                !writes.isPointerSlot(k.offset, k.width.toLong())
            }
        }
    }

    fun removeStack() {
        stack = StackEnvironment.makeTop()
    }

    /**
     * Copy entries from `[srcOffset, srcOffset+len)` to `[dstOffset, dstOffset+len)`
     *  As a side effect, it adds in [dstFootprint] any overwritten byte at the destination.
    **/
    fun copyStack(srcOffset: Long, dstOffset: Long, len: Long, isWeak: Boolean, dstFootprint: MutableSet<ByteRange>) {
        val delta = dstOffset - srcOffset
        val slice = stack.inRange(srcOffset, len, onlyPartial = false)
        for ((k, v) in slice) {
            val offset = k.offset
            val width = k.width
            val dstSlice = ByteRange(offset + delta, width)
            dstFootprint.add(dstSlice)
            stack = stack.put(dstSlice, v, isWeak)
        }
    }

    fun getStackSingletonOrNull(slice: ByteRange): ScalarValue? = stack.getSingletonOrNull(slice)

    /**
     * Default abstract transformer for external functions
     **/
    fun<D, TNum, TOffset> analyzeExternalCall(
        locInst: LocatedSbfInstruction,
        scalars: D,
        globalState: GlobalState
    ) where TNum: INumValue<TNum>,
            TOffset: IOffset<TOffset>,
            D: ScalarValueProvider<TNum, TOffset>  {
        class ScalarPredicateSummaryVisitor: SummaryVisitor {
            override fun noSummaryFound(locInst: LocatedSbfInstruction, memory: UnresolvedCallMemory) {
                if (memory is UnresolvedCallMemory.Writes) {
                    havocStack(
                        unresolvedCallStackWrites(memory, scalars, globalState.globals.elf.useDynamicFrames())
                    )
                }
                forget(Value.Reg(SbfRegister.R0))
            }
            override fun processReturnArgument(locInst: LocatedSbfInstruction, type: MemSummaryArgumentType) {
                forget(Value.Reg(SbfRegister.R0))
            }
            override fun processArgument(locInst: LocatedSbfInstruction,
                                         reg: SbfRegister,
                                         offset: Long,
                                         width: Byte,
                                         @Suppress("UNUSED_PARAMETER") allocatedSpace: ULong,
                                         type: MemSummaryArgumentType) {
                val regType = scalars.getAsScalarValue(Value.Reg(reg)).type()
                if (regType is SbfType.PointerType.Stack) {
                    val baseOffset = regType.offset.toLongOrNull()
                    check(baseOffset != null) {"processArgument is accessing stack at a non-constant offset ${regType.offset}"}
                    removeStackSliceIf(offset, width.toLong(), onlyPartial = false)
                }
            }
        }
        val vis = ScalarPredicateSummaryVisitor()
        globalState.memSummaries.visitSummary(locInst, vis)
    }

    /**
     * Default abstract transformer for `memcpy`/`memcpy_zext`/`memcpy_trunc`/`memmove`/`memset`
     **/
    fun<D, TNum, TOffset> analyzeMemIntrinsics(
        locInst: LocatedSbfInstruction,
        scalars: D)
    where TNum: INumValue<TNum>,
          TOffset: IOffset<TOffset>,
          D: ScalarValueProvider<TNum, TOffset> {

        val stmt = locInst.inst
        check(stmt is SbfInstruction.Call)

        val solanaFunction = SolanaFunction.from(stmt.name)
        check (solanaFunction == SolanaFunction.SOL_MEMCPY ||
               solanaFunction == SolanaFunction.SOL_MEMCPY_ZEXT ||
               solanaFunction == SolanaFunction.SOL_MEMCPY_TRUNC ||
               solanaFunction == SolanaFunction.SOL_MEMMOVE ||
               solanaFunction == SolanaFunction.SOL_MEMSET)

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1) // destination
        val r3 = Value.Reg(SbfRegister.R3) // len

        if (stmt.writeRegister.contains(r0)) {
            forget(r0)
        }

        val dstType = scalars.getAsScalarValue(r1).type()
        if (dstType is SbfType.PointerType.Stack) {
            val len = when(solanaFunction) {
                SolanaFunction.SOL_MEMCPY_ZEXT -> 8
                else -> {
                    val lenType = scalars.getAsScalarValue(r3).type()
                    (lenType as? SbfType.NumType)?.value?.toLongOrNull()
                        ?: throw UnknownMemcpyLenError(
                            DevErrorInfo(
                                locInst, PtrExprErrReg(r3),
                                "Scalar domain: statically unknown length in r3 ($lenType) at $stmt"
                            )
                        )
                }
            }

            if (dstType.offset.isTop()) {
                throw UnknownStackPointerError(
                    DevErrorInfo(
                        locInst,
                        PtrExprErrReg(r1),
                        "Scalar domain: statically unknown stack offset in r1 (memcpy destination) at $stmt"
                    )
                )
            }

            val dstOffsets = dstType.offset.toLongList()
            check(dstOffsets.isNotEmpty()) { "Scalar+predicate domain expects non-empty list" }

            dstOffsets.forEach { dstOffset ->
                removeStackSliceIf(dstOffset, len, onlyPartial = false)
            }
        }
    }
}
