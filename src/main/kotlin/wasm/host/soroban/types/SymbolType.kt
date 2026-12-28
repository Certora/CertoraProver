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

package wasm.host.soroban.types

import analysis.CommandWithRequiredDecls
import analysis.CommandWithRequiredDecls.Companion.mergeMany
import com.certora.collect.*
import datastructures.stdcollections.*
import tac.generation.*
import tac.Tag
import utils.*
import vc.data.*
import wasm.WasmPipelinePhase
import wasm.WasmPostUnrollSummary
import wasm.analysis.memory.StaticMemoryAnalysis
import wasm.host.soroban.*

/** Soroban symbol objects are buffers holding at most 32 characters in [a-zA-Z0-9_] */
@KSerializable
@Treapable
object SymbolType : BufferType() {
    override fun hashCode() = hashObject(this)

    override val tag = Val.Tag.SymbolObject
    override val sizes = TACKeyword.SOROBAN_SYMBOL_SIZES.toVar()
    override val mappings = TACKeyword.SOROBAN_SYMBOL_MAPPINGS.toVar()
    // TODO CERT-6560: implement length limits and/or content restrictions?

    private const val SYMBOL_SMALL_MAX_LEN = 9
    private const val SYMBOL_MAX_LEN = 32
    private const val CODE_BITS = 6

    // ASCII lexicographic order as one unsigned big-endian word. NUL is
    // outside the symbol alphabet, so zero padding puts a prefix first.
    fun orderKey(sym: TACSymbol): TACExpr = TACExprFactUntyped {
        val value = sym.asSym()
        val size = select(sizes.asSym(), value)
        val objectKey = (0 until SYMBOL_MAX_LEN).fold(0.asTACExpr as TACExpr) { acc, i ->
            val byte = ite(i.asTACExpr lt size, getValue(sym, i.asTACExpr), 0.asTACExpr)
            (acc mul 256.asTACExpr) add byte
        }
        // SymbolSmall packs up to nine 6-bit characters, right aligned.
        // Left-align the decoded bytes after stripping leading zero codes.
        val packed = value shiftRLog Val.TAG_BITS.asTACExpr
        val shift = (1..SYMBOL_SMALL_MAX_LEN).fold(0.asTACExpr as TACExpr) { acc, len ->
            ite(packed ge (1L shl (CODE_BITS * (len - 1))).asTACExpr, (256 - len * 8).asTACExpr, acc)
        }
        val smallKey = (0 until SYMBOL_SMALL_MAX_LEN).fold(0.asTACExpr as TACExpr) { acc, i ->
            val code = (value shiftRLog (Val.TAG_BITS + CODE_BITS * i).asTACExpr) mod 64.asTACExpr
            val ascii = ite(code eq 1.asTACExpr, 95.asTACExpr,
                ite(code lt 12.asTACExpr, code add 46.asTACExpr,
                    ite(code lt 38.asTACExpr, code add 53.asTACExpr, code add 59.asTACExpr)))
            acc add (ite(code eq 0.asTACExpr, 0.asTACExpr, ascii) shiftL (8 * i).asTACExpr)
        }
        ite(Val.hasTag(value, Val.Tag.SymbolSmall), smallKey shiftL shift, objectKey)
    }

    // strPtr points to a structure { &str, u32 }
    //
    // e.g. this is how memory might look starting from adddress 0xBAADF00D
    // thisissomestringdata0\x0D\xF0\xAD\xBA\x1e\x00\x00\x00
    // ^0xBAADF00D          ^strPtr
    private fun StaticMemoryAnalysis.derefString(strPtr: TACExpr): List<UByte>? {
        val stringRef = strPtr.evalAsConst() ?: return null
        val stringDataStart = readLittleEndian32BitWord(stringRef) ?: return null
        val stringLength = readLittleEndian32BitWord(stringRef+4)?.toIntOrNull() ?: return null
        return readBytes(stringDataStart, stringLength)
    }

    private fun newNondetSymbol(newHandle: TACSymbol.Var) = mergeMany(
        assignHavoc(newHandle),
        Val.assumeValid(newHandle, Val.Tag.SymbolSmall, Val.Tag.SymbolObject)
    )

    fun newFromStrPtr(
        newHandle: TACSymbol.Var,
        strPtr: TACExpr,
        staticData: StaticMemoryAnalysis
    ) = staticData.derefString(strPtr)?.let { bytes ->
        newSmallSymbolFromBytes(newHandle, bytes) ?: newFromBytes(newHandle, bytes)
    } ?: newNondetSymbol(newHandle)

    fun newFromStr(
        newHandle: TACSymbol.Var,
        strPtr: TACSymbol,
        len: TACSymbol,
    ) = NewSymbolFromStrSummary(newHandle, strPtr, len).toCmd()

    private fun newSmallSymbolFromBytes(newHandle: TACSymbol.Var, bytes: List<UByte>): CommandWithRequiredDecls<TACCmd.Simple>? =
        bytesAsSymbolSmall(bytes)?.let {
            assign(newHandle) { it.asSym() }
        }

    override fun newFromBytes(newHandle: TACSymbol.Var, bytes: List<UByte>): CommandWithRequiredDecls<TACCmd.Simple> {
        check(bytes.size <= SYMBOL_MAX_LEN) {
            "Assumption violated: symbols should be 32 bytes or less"
        }
        // Note this ONLY returns a SymbolObject (not a SmallSymbol)
        return super.newFromBytes(newHandle, bytes)
    }

    // https://github.com/stellar/rs-soroban-env/blob/164757123268943d9c16059c0124ef113a74f2aa/soroban-env-common/src/symbol.rs#L229
    private fun tryEncodeSmallByte(b: UByte): UByte? {
        val bInt = b.toInt()
        return when (bInt) {
            '_'.code -> {
                1U
            }
            in '0'.code .. '9'.code -> {
                (2 + bInt - '0'.code).toUByte()
            }
            in 'A'.code .. 'Z'.code -> {
                (12 + bInt - 'A'.code).toUByte()
            }
            in 'a'.code .. 'z'.code -> {
                (38 + bInt - 'a'.code).toUByte()
            }
            else -> {
                null
            }
        }
    }

    // Essentially this:
    // https://github.com/stellar/rs-soroban-env/blob/164757123268943d9c16059c0124ef113a74f2aa/soroban-env-common/src/symbol.rs#L240
    internal fun bytesAsSymbolSmall(bytes: List<UByte>): TACSymbol? {
        if (bytes.size > SYMBOL_SMALL_MAX_LEN) {
            return null
        }

        var accum = 0L
        for (b in bytes) {
            val v = tryEncodeSmallByte(b) ?: return null
            accum = (accum shl CODE_BITS) or v.toLong()
        }

        return Val(Val.Tag.SymbolSmall, accum).s
    }

    fun symbolIndexInLinearMemory(
        retIndex: TACSymbol.Var,
        sym: TACSymbol,
        slicesPos: TACSymbol,
        len: TACSymbol
    ): CommandWithRequiredDecls<TACCmd.Simple> =
        SymbolIndexInMemory(retIndex, sym, slicesPos, len).toCmd()

    @KSerializable
    data class SymbolIndexInMemory(
        val retIndex: TACSymbol.Var,
        val sym: TACSymbol,
        val slicesPos: TACSymbol,
        val len: TACSymbol
    ): WasmPostUnrollSummary(phase = WasmPipelinePhase.PostOptimization) {
        override val inputs
            get() = listOf(sym, slicesPos, len)

        override val mustWriteVars: List<TACSymbol.Var>
            get() = listOf(retIndex)

        override fun transformSymbols(f: Transformer): AssignmentSummary =
            SymbolIndexInMemory(
                retIndex = f(retIndex),
                sym = f(sym),
                slicesPos = f(slicesPos),
                len = f(len)
            )

        override val annotationDesc: String
            get() = "$retIndex := symbol_index_in_linear_memory($sym, $slicesPos, $len)"

        override val mayWriteVars: List<TACSymbol.Var>
            get() = mustWriteVars

        override fun gen(
            simplifiedInputs: List<TACExpr>,
            analysisCache: TACCommandGraphAnalysisCache
        ): CommandWithRequiredDecls<TACCmd.Simple> = simplifiedInputs.let { (sym, slices, len) ->
            val staticData = analysisCache[StaticMemoryAnalysis]
            val havoc by lazy {
                assign(retIndex) { Unconstrained(Tag.Bit256) }
            }
            val symbolBytes = TACKeyword.TMP(Tag.ByteMap)
            val lenConst = len.evalAsConst() ?: return havoc
            val slicesConst = slices.evalAsConst() ?: return havoc
            val isSymbolSmall = TACKeyword.TMP(Tag.Bool)
            val comparisons = (0 ..< lenConst.safeAsInt()).monadicMap {
                staticData.derefString((slicesConst + (8*it)).asTACExpr)
            }?.map { string ->
                TACExprFactUntyped {
                    val symSmallComparison = bytesAsSymbolSmall(string)?.let { symSmall ->
                        sym eq symSmall
                    } ?: false.asTACExpr

                    val strcmp = string.withIndex().map { (i, b) ->
                        b.toInt().asTACExpr eq select(symbolBytes.asSym(), i.asTACExpr)
                    }.foldFirst { e1, e2 -> e1 and e2 }

                    ite(i = isSymbolSmall.asSym(), t = symSmallComparison, e = strcmp)
                }
            } ?: return havoc

           return mergeMany(
               // Is symbol small?
               assign(isSymbolSmall) {Val.hasTag(sym, Val.Tag.SymbolSmall) },

               // Read the symbol
               defineMap(symbolBytes) {(index) -> select(mappings.asSym(), sym, index) },

               Trap.assert("symbol_index_in_linear_memory symbol not found") {
                   comparisons.foldFirstOrNull { here, there -> here or there } ?: false.asTACExpr
               },

               assign(retIndex) {
                   comparisons.foldRightIndexed(Unconstrained(Tag.Bit256)) { idx, cmp, acc: TACExpr ->
                        ite(i = cmp, t = idx.asTACExpr, e = acc)
                   }
               }
           )
        }
    }

    /**
     * A symbol made by `<soroban_env_common::symbol::Symbol as TryFromVal<E, &str>>::try_from_val`
     * compiled to `(out: i32, [second]: i32, [third]: i32)`. rustc gives that signature to two
     * layouts, and which one a build gets depends on how its crate was optimized:
     * - `(out, env, s: &&str)`: [third] points at the `&str`'s `{ptr, len}` pair;
     * - `(out, ptr, len)` ([byValue]): the `&str` is passed by value, [second] its pointer, [third] its length.
     * The summarizer tells them apart by the function's body.
     *
     * On the guest the conversion never returns `Err`. A string that is not a symbol, one longer than
     * [SYMBOL_MAX_LEN] bytes or with a character outside `[a-zA-Z0-9_]`, makes the host trap. So the
     * summary traps on such a string, and may trap on a string it cannot read.
     */
    @KSerializable
    data class NewSymbolFromStrRefSummary(
        val newHandle: TACSymbol.Var,
        val second: TACSymbol,
        val third: TACSymbol,
        val byValue: Boolean,
    ): WasmPostUnrollSummary(phase = WasmPipelinePhase.PreOptimization) {
        override val inputs get() = listOf(
            second,
            third,
        )

        override val mustWriteVars get() = listOf(
            newHandle,
            mappings,
            sizes,
            TACKeyword.SOROBAN_OBJECT_DIGEST.toVar(),
        )

        override fun transformSymbols(f: Transformer): AssignmentSummary =
            NewSymbolFromStrRefSummary(
                newHandle = f(newHandle),
                second = f(second),
                third = f(third),
                byValue = byValue,
            )

        override val annotationDesc: String
            get() = "$newHandle := new Symbol handle from &str summary [$second, $third, byValue=$byValue]"

        override val mayWriteVars: List<TACSymbol.Var>
            get() = mustWriteVars

        override fun gen(
            simplifiedInputs: List<TACExpr>,
            analysisCache: TACCommandGraphAnalysisCache
        ): CommandWithRequiredDecls<TACCmd.Simple> = simplifiedInputs.let { (second, third) ->
            val staticData = analysisCache[StaticMemoryAnalysis]
            val bytes = if (byValue) {
                third.evalAsConst()?.takeIf { it <= SYMBOL_MAX_LEN.toBigInteger() }?.let { len ->
                    second.evalAsConst()?.let { ptr -> staticData.readBytes(ptr, len.toInt()) }
                }
            } else {
                staticData.derefString(third)
            }
            if (bytes != null && bytes.size <= SYMBOL_MAX_LEN && bytes.all { tryEncodeSmallByte(it) != null }) {
                return newSmallSymbolFromBytes(newHandle, bytes) ?: newFromBytes(newHandle, bytes)
            }
            val mayBeSymbol = TACKeyword.TMP(Tag.Bool, "mayBeSymbol")
            return mergeMany(
                assignHavoc(mayBeSymbol),
                Trap.assert("Not a symbol: longer than $SYMBOL_MAX_LEN bytes, or a character outside [a-zA-Z0-9_]") {
                    when {
                        bytes != null -> TACSymbol.False.asSym()
                        byValue -> mayBeSymbol.asSym() and (third le SYMBOL_MAX_LEN.asTACExpr)
                        else -> mayBeSymbol.asSym()
                    }
                },
                newNondetSymbol(newHandle)
            ).merge(mayBeSymbol)
        }
    }

    @KSerializable
    data class NewSymbolFromStrSummary(
        val newHandle: TACSymbol.Var,
        val strPtr: TACSymbol,
        val len: TACSymbol,
    ): WasmPostUnrollSummary(phase = WasmPipelinePhase.PreOptimization) {
        override val inputs get() = listOf(
            strPtr,
            len,
        )

        override val mustWriteVars get() = listOf(
            newHandle,
            mappings,
            sizes,
            TACKeyword.SOROBAN_OBJECT_DIGEST.toVar(),
        )

        override fun transformSymbols(f: Transformer): AssignmentSummary =
            NewSymbolFromStrSummary(
                newHandle = f(newHandle),
                strPtr = f(strPtr),
                len = f(len),
            )

        override val annotationDesc: String
            get() = "$newHandle := new Symbol handle from string summary [$strPtr, $len]"

        override val mayWriteVars: List<TACSymbol.Var>
            get() = mustWriteVars

        override fun gen(
            simplifiedInputs: List<TACExpr>,
            analysisCache: TACCommandGraphAnalysisCache
        ): CommandWithRequiredDecls<TACCmd.Simple> = simplifiedInputs.let { (ptr, len) ->
            val staticData = analysisCache[StaticMemoryAnalysis]

            val nondet by lazy { newNondetSymbol(newHandle) }
            val literalPointer = ptr.evalAsConst() ?: return nondet
            val literalLen = len.evalAsConst()?.safeAsInt() ?: return nondet
            val bytes = staticData.readBytes(literalPointer, literalLen) ?: return nondet

            return newSmallSymbolFromBytes(newHandle, bytes) ?: newFromBytes(newHandle, bytes)
        }
    }
}
