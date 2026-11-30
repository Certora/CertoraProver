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

package sbf.cfg

import sbf.disassembler.*
import datastructures.stdcollections.*
import dwarf.DebugInfoReader
import sbf.callgraph.*
import utils.*

/**
 * This file defines the instruction set for SBF v1 programs
 * All classes should be immutable.
 **/
sealed class Value {

    data class Imm(val v: ULong): Value() {
        override fun toString(): String {
            return v.toLong().toString()
        }
    }

    data class Reg(val r: SbfRegister): Value(), Comparable<Reg> {
        override fun toString(): String {
            return when (r) {
               SbfRegister.R0 -> "r0"
               SbfRegister.R1 -> "r1"
               SbfRegister.R2 -> "r2"
               SbfRegister.R3 -> "r3"
               SbfRegister.R4 -> "r4"
               SbfRegister.R5 -> "r5"
               SbfRegister.R6 -> "r6"
               SbfRegister.R7 -> "r7"
               SbfRegister.R8 -> "r8"
               SbfRegister.R9 -> "r9"
               SbfRegister.R10 -> "r10"
           }
        }

        override fun compareTo(other: Reg) = r.compareTo(other.r)
    }
}

/** Registers that _may_ be written **/
interface WriteRegister {
    val writeRegister: Set<Value.Reg>
}

/** Registers that _may_ be read **/
interface ReadRegister {
    val readRegisters: Set<Value.Reg>
}

enum class BinOp(val isCommutative: Boolean = false) {
    MOV(false),
    ADD(true),
    SUB(false),
    MUL(true),
    // unsigned division (sbf doesn't have an instruction for signed division)
    DIV(false),
    // unsigned remainder (sbf doesn't have an instruction for signed remainder)
    MOD(false),
    OR(true),
    AND(true),
    XOR(true),
    LSH(false),
    RSH(false),
    ARSH(false);

    override fun toString(): String {
        return when (this) {
            ADD -> "+"
            SUB -> "-"
            MUL -> "*"
            // unsigned division
            DIV -> "/"
            // Bitwise or
            OR -> "or"
            // Bitwise and
            AND -> "and"
            // Bitwise xor
            XOR -> "xor"
            // Left shift
            // don't use << because dot doesn't like it
            LSH -> "lsh"
            // Logical right shift
            // don't use >> because dot doesn't like it
            RSH -> "lrsh"
            // Arithmetic right shif
            ARSH -> "arsh"
            // Note that mod and rem are different operators and this one is rem even
            // if the name says MOD.
            // sbfv1 doesn't have an instruction for signed remainder so this is unsigned remainder
            MOD -> "%"
            // don't print MOV
            MOV -> ""
        }
    }
}

enum class UnOp {
    // SBF is *always* little-endian so only conversion to big-endian are possible.
    // conversion to big-endian
    BE16, // dst = htobe16(dst) swaps the lower 2 bytes and zeroes the upper 6.
    BE32, // dst = htobe32(dst) reverses the order of the lower 4 bytes and zeros the upper 4.
    BE64, // dst = htobe64(dst) reverses the order of all 8 bytes.
    // conversion to little-endian
    LE16, // dst = htole16(dst)
    LE32, // dst = htole32(dst)
    LE64, // dst = htole64(dst)

    NEG;   // dst = neg(dst);

    override fun toString(): String {
        return when(this) {
            BE16 -> "be16"
            BE32 -> "be32"
            BE64 -> "be64"
            LE16 -> "le16"
            LE32 -> "le32"
            LE64 -> "le64"
            NEG  -> "neg"
        }
    }
}

enum class CondOp(val isUnsigned: Boolean) {
    EQ(false) {
        override fun negate() = NE
        override fun swap() = EQ },
    NE(false) {
        override fun negate() = EQ
        override fun swap() = NE },
    LT(true) {
        override fun negate() = GE
        override fun swap() = GT},
    LE(true) {
        override fun negate() = GT
        override fun swap() = GE},
    GT(true) {
        override fun negate() = LE
        override fun swap() = LT},
    GE(true) {
        override fun negate() = LT
        override fun swap() = LE},
    SLT(false) {
        override fun negate() = SGE
        override fun swap() = SGT},
    SLE(false) {
        override fun negate() = SGT
        override fun swap() = SGE},
    SGT(false) {
        override fun negate() = SLE
        override fun swap() = SLT},
    SGE(false) {
        override fun negate() = SLT
        override fun swap() = SLE
    };

    abstract fun negate(): CondOp
    abstract fun swap(): CondOp

    override fun toString(): String {
        return when (this) {
            EQ -> "=="
            NE -> "!="
            LT -> "ult"
            LE -> "ule"
            GT -> "ugt"
            GE -> "uge"
            // Don't use <, <=, >, >= because dot don't like them
            SLT -> "slt"
            SLE -> "sle"
            SGT -> "sgt"
            SGE -> "sge"
        }
    }
}

data class TypedValue(val v: Value, val type: SbfRegisterType? = null) {
    override fun toString(): String =
        "$v" + if (type != null) {":$type"} else {""}
}

data class TypedReg(val reg: Value.Reg, val type: SbfRegisterType? = null) {
    override fun toString(): String =
        "$reg" + if (type != null) {":$type"} else {""}
}



data class Condition(val op: CondOp,
                     val typedLeft: TypedReg,
                     val typedRight: TypedValue): ReadRegister {

    val left: Value.Reg get() = typedLeft.reg
    val right: Value get() = typedRight.v

    constructor(op: CondOp, left: Value.Reg, right: Value): this(op, TypedReg(left), TypedValue(right))

    override val readRegisters: Set<Value.Reg>
        get() = (right as? Value.Reg)?.let { setOf(it, left) } ?: setOf(left)

    override fun toString(): String = "$typedLeft $op $typedRight"

    fun negate() = copy(op = op.negate())
}

fun Condition.getRegIfUnaryCondition() = left.takeIf { right is Value.Imm }

data class Deref(val width: Short,
                 val typedBase: TypedReg,
                 val offset: Short) {

    val base: Value.Reg get() = typedBase.reg

    constructor(width: Short, base: Value.Reg, offset: Short): this(width, TypedReg(base), offset)

    override fun toString(): String {

        fun toString(type: SbfRegisterType?) = if (type != null) {":$type"} else {""}

        val ty = typedBase.type
        if (ty != null && ty is SbfRegisterType.PointerType.Stack) {
            val baseOffset = ty.offset.toLongOrNull()
            if (baseOffset != null) {
                val newBaseRegType = ty.copy(offset =ty.offset.add(offset.toLong()))
                return "*(u${width * 8} *) ($base + $offset)${toString(newBaseRegType)}"
            }
        }
        return "*(u${width * 8} *) ($typedBase + $offset)"
    }
}

sealed class SbfInstruction: ReadRegister, WriteRegister  {
    abstract val metaData: MetaData
    // To allow call the copy method of the subclasses
    abstract fun copyInst(metadata: MetaData = metaData): SbfInstruction

    open fun isAbort() = false
    fun isAssertOrSatisfy() = isAssert() || isSatisfy()
    open fun isAssert() = false
    open fun isSatisfy() = false
    open fun isSanity() = false
    open fun isTerminator() = false
    open fun isAllocFn() = false
    open fun isDeallocFn() = false
    open fun isExternalFn() = false
    open fun isStackPush(useDynamicFrames: Boolean) = false
    open fun isStackPop(useDynamicFrames: Boolean) = false
    open fun isSaveScratchRegisters() = false
    open fun isRestoreScratchRegisters() = false

    // these can and probably should be replaced with polymorphism
    open fun isCore(value: CVTCore): Boolean = false
    open fun isCalltrace(value: CVTCalltrace): Boolean = false
    open fun isNondet(): Boolean = false
    open fun isPrint(): Boolean = false

    open fun metadataToString() = toString(metaData)

    data class Bin(val op: BinOp,
                   val dst: Value.Reg,
                   val typedRhs: TypedValue,
                   val is64: Boolean,
                   val preDstType: SbfRegisterType? = null,
                   val postDstType: SbfRegisterType? = null,
                   override val metaData: MetaData = MetaData()
    ) : SbfInstruction() {

        val v: Value get() = typedRhs.v

        constructor(op: BinOp,
                    dst: Value.Reg,
                    v: Value,
                    is64: Boolean,
                    metaData: MetaData = MetaData())
            : this(op, dst, TypedValue(v), is64, null, null, metaData)

        init {
            // to be lifted in the future
            check(is64) {"only 64-bit binary instructions are supported"}
        }

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
        override val writeRegister: Set<Value.Reg>
            get() = setOf(dst)
        override val readRegisters: Set<Value.Reg>
            get() = if (op == BinOp.MOV) {
                (v as? Value.Reg)?.let { setOf(it) } ?: setOf()
            } else {
                (v as? Value.Reg)?.let { setOf(dst, it) } ?: setOf(dst)
            }

        /**
         * With static frames:
         * - Push:  `add64 r10, STACK_FRAME_SIZE` (increase stack pointer)
         * With dynamic frames:
         * - push:  `add64 r10, -x`               (decrease stack pointer)
         */
        override fun isStackPush(useDynamicFrames: Boolean): Boolean {
            val isLhsStackPtr = dst == Value.Reg(SbfRegister.R10)
            val rhsAsImmVal =  (typedRhs.v as? Value.Imm)?.v?.toLong()
            return if (!useDynamicFrames) {
                // increase stack pointer
                (op == BinOp.ADD) && isLhsStackPtr && (rhsAsImmVal == SBF_STACK_FRAME_SIZE)

            } else {
                // decrease stack pointer
                (op == BinOp.ADD) && isLhsStackPtr && (rhsAsImmVal != null && rhsAsImmVal < 0)
            }
        }

        /**
         * With static frames:
         * - Pop:  `sub64 r10, STACK_FRAME_SIZE` (decrease stack pointer)
         * With dynamic frames and solana-platforms < v1.50:
         * - Pop:  `add64 r10, x`                (increase stack pointer)
         *
         * With solana-platforms >= v1.50 there is not more `add64 r10, x`, and instead it's done by SVM.
         */
        override fun isStackPop(useDynamicFrames: Boolean): Boolean {
            val isLhsStackPtr = dst == Value.Reg(SbfRegister.R10)
            val rhsAsImmVal =  (typedRhs.v as? Value.Imm)?.v?.toLong()
            return if (!useDynamicFrames) {
                // decrease stack pointer
                (op == BinOp.SUB) && isLhsStackPtr && (rhsAsImmVal == SBF_STACK_FRAME_SIZE)

            } else {
                // increase stack pointer
                (op == BinOp.ADD) && isLhsStackPtr && (rhsAsImmVal != null && rhsAsImmVal > 0)
            }
        }

        override fun toString(): String {
            val sb = StringBuffer()
            sb.append("${TypedValue(dst, postDstType)}")
            sb.append(if (!is64) {
                " =32 "
            } else {
                " = "
            })
            sb.append(if (op == BinOp.MOV) {
                "$typedRhs"
            } else {
                "${TypedValue(dst, preDstType)} $op  $typedRhs"
            })
            sb.append(metadataToString())
            return sb.toString()
        }
    }

    data class Select(val dst: Value.Reg,
                      val cond: Condition,
                      val trueVal: Value,
                      val falseVal: Value,
                      override val metaData: MetaData = MetaData()
    ) : SbfInstruction() {

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
        override val writeRegister: Set<Value.Reg>
            get() = setOf(dst)
        override val readRegisters: Set<Value.Reg>
            get() = cond.readRegisters + kotlin.collections.setOfNotNull(trueVal as? Value.Reg, falseVal as? Value.Reg)
        override fun toString() = "$dst = select($cond, $trueVal, $falseVal) ${metadataToString()}"
    }

    data class Havoc(val typedDst: TypedReg,
                     override val metaData: MetaData = MetaData()
    ): SbfInstruction() {

        val dst: Value.Reg get() = typedDst.reg

        constructor(dst: Value.Reg): this(TypedReg(dst))

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)

        override val writeRegister: Set<Value.Reg>
            get() = setOf(dst)
        override val readRegisters: Set<Value.Reg>
            get() = setOf()

        override fun toString() = "$typedDst = havoc() ${metadataToString()}"
    }

    data class Un(val op: UnOp,
                  val dst: Value.Reg,
                  val preDstType: SbfRegisterType? = null,
                  val postDstType: SbfRegisterType? = null,
                  override val metaData: MetaData = MetaData())
        : SbfInstruction() {

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
        override val writeRegister: Set<Value.Reg>
            get() = setOf(dst)
        override val readRegisters: Set<Value.Reg>
            get() = setOf(dst)

        override fun toString(): String {
            val sb = StringBuilder()
            sb.append("${TypedReg(dst, postDstType)}")
            sb.append(" = ")
            sb.append("$op(${TypedReg(dst,preDstType)})")
            sb.append(metadataToString())
            return sb.toString()
        }
    }

    data class Assume(val cond: Condition,
                      override val metaData: MetaData = MetaData())
        : SbfInstruction() {
        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)

        override val writeRegister: Set<Value.Reg>
            get() = setOf()
        override val readRegisters: Set<Value.Reg>
            get() = cond.readRegisters

        /** return true if the instruction was inserted by the front-end from an original jump instruction **/
        fun isLoweredAssume(): Boolean = metaData.getVal(SbfMeta.LOWERED_ASSUME) != null

        override fun toString() = "assume($cond) ${metadataToString()}"
    }

    data class Assert(val cond: Condition,
                      override val metaData: MetaData = MetaData())
        : SbfInstruction() {

        override val writeRegister: Set<Value.Reg>
            get() = setOf()
        override val readRegisters: Set<Value.Reg>
            get() = cond.readRegisters

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
        override fun isAssert() = true
        override fun toString() = "assert($cond) ${metadataToString()}"
    }

    sealed class Jump(override val metaData: MetaData = MetaData()) : SbfInstruction() {
        abstract val target : Label
        override fun isTerminator() = true

        override val writeRegister: Set<Value.Reg>
            get() = setOf()

        data class ConditionalJump(val cond: Condition,
                                   override val target: Label,
                                   val falseTarget: Label? = null,
                                   override val metaData: MetaData = MetaData())
        : Jump(), ReadRegister {
            override val readRegisters: Set<Value.Reg>
                get() = cond.readRegisters

            override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
            override fun toString(): String {
                val sb = StringBuilder()
                sb.append("if ($cond) then goto $target")
                if (falseTarget != null) {
                    sb.append(" else goto $falseTarget")
                }
                sb.append(metadataToString())
                return sb.toString()
            }
        }

        data class UnconditionalJump(override val target: Label,
                                     override val metaData: MetaData = MetaData())
            : Jump() {
            override val readRegisters: Set<Value.Reg>
                get() = setOf()
            override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
            override fun toString() = "goto $target ${metadataToString()}"
        }
    }

    /**
     *  This class represents both memory loads and stores.
     *  - If isLoad is true
     *    value = *access
     *  - else
     *    *access = value
     */
    data class Mem(val access: Deref,
                   val typedValue: TypedValue,
                   val isLoad: Boolean,
                   override val metaData: MetaData = MetaData())
        : SbfInstruction() {

        constructor(access: Deref,
                    value: Value,
                    isLoad: Boolean,
                    metaData: MetaData = MetaData())
            : this(access, TypedValue(value), isLoad, metaData)

        val value: Value get() = typedValue.v

        init {
            check(!isLoad || value is Value.Reg) {"the lhs of a load must be a register"}
        }

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)

        override val writeRegister: Set<Value.Reg>
            get() = if (isLoad) {
                setOf(value as Value.Reg)
            } else {
                setOf()
            }

        override val readRegisters: Set<Value.Reg>
            get() = if (isLoad) {
                setOf(access.base)
            } else {
                (value as? Value.Reg)?.let { setOf(it, access.base) } ?: setOf(access.base)
            }

        override fun toString(): String {
            val sb = StringBuilder()
            if (isLoad) {
                sb.append("$typedValue = $access")
            } else {
                sb.append("$access = $typedValue")
            }
            sb.append(metadataToString())
            return sb.toString()
        }
    }

    /**
     * For a call we know that the input parameters are always registers r1-r5 and
     * the return value (if any) is stored in r0.
     *
     * @name is the function name. The name should be unique.
     * @entryPoint is the start address of the function code (null if function is an external symbol).
     **/
    data class Call(val name: String,
                    val entryPoint: ElfAddress? = null,
                    override val metaData: MetaData = MetaData())
        : SbfInstruction() {

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
        override fun isAbort() =
                SolanaFunction.from(name) == SolanaFunction.ABORT || name in AbortFunctions
        override fun isTerminator() = isAbort()
        override fun isAssert() = isCore(CVTCore.ASSERT)
        override fun isSatisfy() = isCore(CVTCore.SATISFY)
        override fun isSanity() = isCore(CVTCore.SANITY)
        /** A Rust allocator shim's name without the `__rustc::` path that rustc 1.89 and later puts on it. */
        private val rustShimName: String get() = name.removePrefix("__rustc::")
        override fun isAllocFn() =
            rustShimName == "__rust_alloc" || rustShimName == "__rust_alloc_zeroed" || name == "malloc" || name == "calloc"
        override fun isDeallocFn() = rustShimName == "__rust_dealloc" || name == "free"
        /** `__rust_realloc(ptr, old_size, align, new_size) -> *mut u8`, expanded by [expandReallocCalls]. */
        fun isReallocFn() = rustShimName == "__rust_realloc"
        override fun isExternalFn(): Boolean {
            return (SolanaFunction.from(name) != null ||
                    CVTFunction.from(name) != null ||
                    CompilerRtFunction.from(name) != null)
        }
        override fun isSaveScratchRegisters() =
            CVTFunction.from(name) == CVTFunction.Core(CVTCore.SAVE_SCRATCH_REGISTERS)
        override fun isRestoreScratchRegisters() =
            CVTFunction.from(name) == CVTFunction.Core(CVTCore.RESTORE_SCRATCH_REGISTERS)

        override fun isCore(value: CVTCore): Boolean {
            val function = CVTFunction.from(name) as? CVTFunction.Core ?: return false
            return function.value == value
        }
        override fun isCalltrace(value: CVTCalltrace): Boolean {
            val function = CVTFunction.from(name) as? CVTFunction.Calltrace ?: return false
            return function.value == value
        }
        override fun isNondet() = CVTFunction.from(name) is CVTFunction.Nondet
        override fun isPrint(): Boolean {
            val function = CVTFunction.from(name) as? CVTFunction.Calltrace
            return when (function?.value) {
                CVTCalltrace.PRINT_U64_1,
                CVTCalltrace.PRINT_U64_2,
                CVTCalltrace.PRINT_U64_3,
                CVTCalltrace.PRINT_U128,
                CVTCalltrace.PRINT_I64_1,
                CVTCalltrace.PRINT_I64_2,
                CVTCalltrace.PRINT_I64_3,
                CVTCalltrace.PRINT_I128,
                CVTCalltrace.PRINT_U64_AS_FIXED,
                CVTCalltrace.PRINT_U64_AS_DECIMAL,
                CVTCalltrace.PRINT_TAG,
                CVTCalltrace.PRINT_STRING,
                CVTCalltrace.STICKY_TAG -> true
                CVTCalltrace.PRINT_LOCATION,
                CVTCalltrace.PRINT_PUBKEY,
                CVTCalltrace.ATTACH_LOCATION,
                CVTCalltrace.SCOPE_START,
                CVTCalltrace.SCOPE_END,
                CVTCalltrace.RULE_LOCATION -> false
                null -> false
            }
        }

        private fun isPromotedMemcpy(f: SolanaFunction) =
            f == SolanaFunction.SOL_MEMCPY && metaData.getVal(SbfMeta.MEMCPY_PROMOTION) != null

        private fun isPromotedMemset(f: SolanaFunction) =
            f == SolanaFunction.SOL_MEMSET && metaData.getVal(SbfMeta.MEMSET_PROMOTION) != null

        // special case for promoted memcpy
        private fun writeRegister(f: SolanaFunction?) =
            if (f != null && (isPromotedMemset(f) || isPromotedMemcpy(f))) {
                setOf()
            } else {
                f?.syscall?.writeRegister
            }
        private fun writeRegister(f: CVTFunction?) = f?.function?.writeRegister
        private fun writeRegister(f: CompilerRtFunction?) = f?.function?.writeRegister

        override val writeRegister: Set<Value.Reg>
            get() {
                return writeRegister(CVTFunction.from(name))
                    ?: (writeRegister(SolanaFunction.from(name))
                        ?: (writeRegister(CompilerRtFunction.from(name))
                            ?: setOf(Value.Reg(SbfRegister.R0))))
            }

        private fun readRegisters(f: SolanaFunction?) =  f?.syscall?.readRegisters
        private fun readRegisters(f: CVTFunction?) = f?.function?.readRegisters
        private fun readRegisters(f: CompilerRtFunction?) = f?.function?.readRegisters

        override val readRegisters: Set<Value.Reg>
            get() {
                return readRegisters(CVTFunction.from(name))
                    ?: (readRegisters(SolanaFunction.from(name))
                        ?: (readRegisters(CompilerRtFunction.from(name))
                            ?: SbfRegister.funArgRegisters.mapToSet { Value.Reg(it) }))
            }


        override fun toString() = "call $name ${metadataToString()}"
    }

    data class CallReg(val callee: Value.Reg,
                       override val metaData: MetaData = MetaData())
        : SbfInstruction() {

        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)

        override val writeRegister: Set<Value.Reg>
            get() = setOf(Value.Reg(SbfRegister.R0))
        override val readRegisters: Set<Value.Reg>
            get() = SbfRegister.funArgRegisters.mapToSet { Value.Reg(it) } + setOf(callee)

        override fun toString(): String {
           return "callx $callee ${metadataToString()}"
        }
    }

    data class Exit(override val metaData: MetaData = MetaData()): SbfInstruction() {
        override val writeRegister: Set<Value.Reg>
            get() = setOf()
        override val readRegisters: Set<Value.Reg>
            get() = setOf()
        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
        override fun isTerminator() = true
        override fun toString(): String {
            return "exit ${metadataToString()}"
        }
    }

    data class Debug(val readRegister: Set<Value.Reg>, override val metaData: MetaData = MetaData()): SbfInstruction() {
        override val writeRegister: Set<Value.Reg>
            get() = setOf()
        override val readRegisters: Set<Value.Reg>
            get() = readRegister
        override fun copyInst(metadata: MetaData) = copy(metaData = metadata)
        override fun toString(): String {
            return metadataToString()
        }
    }
}

/**
 * Useful for when we want a pointer back to the containing block for an instruction
 * Only valid for the block from which it originated
 * @param label the label of the block containing [inst]
 * @param pos is the index of [inst] in block [label]
 **/
data class LocatedSbfInstruction(val label: Label, val pos: Int, val inst: SbfInstruction) {
    override fun toString() = "$label-$pos: $inst"

    /**
     * For the given [LocatedSbfInstruction] retrieves the [Range.Range] in
     * source code that is associated with it. This method returns the first location
     * on the stack that is also in [config.ConfigKt.SOURCES_SUBDIR], which are the files
     * that are present in the rule report.
     *
     * I.e., if the [LocatedSbfInstruction] is in a system file, this method returns a range
     * to the next source code location in user code that lead to the instruction in the system file.
     */
    fun getSourceLocationInSourcesDir(): Range.Range? {
        val address = this.inst.metaData.getVal(SbfMeta.SBF_ADDRESS)
        if (address != null) {
            val frames = DebugInfoReader.getInlinedFramesInSourcesDir(listOf(address))
            return frames[address]?.firstOrNull()
        }
        return null
    }
}
