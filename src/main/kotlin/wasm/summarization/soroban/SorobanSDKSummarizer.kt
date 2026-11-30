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

package wasm.summarization.soroban

import allocator.Allocator
import datastructures.stdcollections.*
import analysis.CommandWithRequiredDecls
import analysis.CommandWithRequiredDecls.Companion.mergeMany
import analysis.CommandWithRequiredDecls.Companion.withDecls
import tac.MetaMap
import tac.generation.*
import tac.Tag
import utils.*
import vc.data.*
import vc.data.TACExprFactUntyped
import wasm.WasmPipelinePhase
import wasm.WasmPostUnrollSummary
import wasm.host.soroban.Val
import wasm.host.soroban.types.IntType
import vc.data.TACExprFactUntyped as txf
import wasm.host.soroban.types.SymbolType
import wasm.impCfg.*
import wasm.ir.BinaryComparisonOp
import wasm.ir.BinaryNumericOp
import wasm.ir.StoreMemoryOp
import wasm.ir.WasmName
import wasm.ir.WasmPrimitiveType
import wasm.ir.WasmProgram.*
import wasm.summarization.WasmCallSummarizer

/**
 * A summarizer for Soroban SDK functions
 */
class SorobanSDKSummarizer(
    private val typeContext: Map<WasmName, WasmFuncDesc>,
    private val bodies: Map<WasmName, WasmImpCfgProgram>,
): WasmCallSummarizer {

    /**
     * Soroban SDK functions we can summarize
     *
     * @param demangledName the demangled name of the function
     * @param params the expected parameter types of the builtin
     * @param ret the expected return type
     */
    enum class SorobanSDKBuiltin(val demangledName: String, val params: List<WasmPrimitiveType>, val ret: WasmPrimitiveType?) {
        SYMBOL_NEW("\$soroban_sdk::symbol::Symbol::new",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I32, WasmPrimitiveType.I32),
            WasmPrimitiveType.I64
        ),

        TRY_FROM_VAL_TO_U64(
            "\$<u64 as soroban_env_common::convert::TryFromVal<E,soroban_env_common::val::Val>>::try_from_val",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I64),
            null
        ),

        TRY_FROM_VAL_TO_I128(
            "\$<i128 as soroban_env_common::convert::TryFromVal<E,soroban_env_common::val::Val>>::try_from_val",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I64),
            null
        ),

        TRY_FROM_I128_TO_VAL(
            "\$<soroban_env_common::val::Val as soroban_env_common::convert::TryFromVal<E,i128>>::try_from_val",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I64, WasmPrimitiveType.I64),
            null
        ),
        TRY_FROM_U64_TO_VAL(
            "\$<soroban_env_common::val::Val as soroban_env_common::convert::TryFromVal<E,u64>>::try_from_val",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I64, WasmPrimitiveType.I64),
            null
        ),

        SDK_SYMBOL_TRY_FROM_BYTES_RUSTC_1_91_0(
            demangledName = "\$<soroban_env_common::symbol::Symbol as soroban_env_common::convert::TryFromVal<E,&str>>::try_from_val",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I32, WasmPrimitiveType.I32),
            null,
        ),

        // The SDK Symbol type is actually a struct comprising an Env and a soroban_env_common::Symbol.
        // However, for the wasm target, the Env impl is a 0-size Guest struct, so this method
        // ends up looking exactly the same as the soroban_env_common::Symbol implementation
        SDK_SYMBOL_TRY_FROM_VAL_STRREF(
            "\$<soroban_sdk::symbol::Symbol as soroban_env_common::convert::TryFromVal<soroban_sdk::env::Env,&str>>::try_from_val",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I32),
            WasmPrimitiveType.I64),

        SYMBOL_TRY_FROM_VAL_STRREF(
            "\$<soroban_env_common::symbol::Symbol as soroban_env_common::convert::TryFromVal<E,&str>>::try_from_val",
            listOf(WasmPrimitiveType.I32, WasmPrimitiveType.I32),
            WasmPrimitiveType.I64
            )
        ;
    }

    override fun canSummarize(f: WasmName): Boolean = asSDKFunc(f) != null

    private fun asSDKFunc(f: WasmName): SorobanSDKBuiltin? {
        return when (val tyDesc = typeContext[f]) {
            is WasmFuncDesc.LocalFn -> {
                val demangledName = WasmInliner.demangle(f.toString())
                SorobanSDKBuiltin.values().singleOrNull() {
                    demangledName == it.demangledName &&
                        tyDesc.fnType.params == it.params &&
                        tyDesc.fnType.result == it.ret
                }?.takeIf {
                    when (it) {
                        SorobanSDKBuiltin.TRY_FROM_VAL_TO_I128 -> i128ValueOffset(f) != null
                        SorobanSDKBuiltin.SDK_SYMBOL_TRY_FROM_BYTES_RUSTC_1_91_0 -> strByValue(f) != null
                        else -> true
                    }
                }
            }
            else -> null
        }
    }

    /**
     * Where [f], an `<i128 as TryFromVal<E, Val>>::try_from_val`, puts the decoded value in its
     * `Result<i128, ConversionError>` out parameter. rustc aligns i128 to 8 bytes up to 1.84, so the
     * value is at 8, and to 16 bytes from 1.85, so it is at 16. Both compile to the same signature,
     * so this reads the layout off the addresses [f] stores to, as offsets from `out`: `{0, 8, 16}` or
     * `{0, 8, 16, 24}`. An offset counts any constant [f] adds to `out` as well as the store's own
     * offset: rustc 1.79 and 1.81 store the high half at offset 0 of `out + 16`.
     * Null for any other shape, for a store whose address is not `out` plus a constant, and if [f]
     * assigns `out`; then [f] is not summarized.
     */
    private fun i128ValueOffset(f: WasmName): Int? {
        val body = body(f)?.takeIf { !it.assigns(0) } ?: return null
        val stores = body.cmds.filterIsInstance<StraightLine.Store>()
        if (stores.any { it.op != StoreMemoryOp.I64STORE }) {
            return null
        }
        // A store's address already includes its own offset.
        return when (stores.monadicMap { body.offsetFrom(0, it.at) }?.toSet()) {
            setOf(0, 8, 16) -> 8
            setOf(0, 8, 16, 24) -> 16
            else -> null
        }
    }

    /**
     * Whether [f], a `<Symbol as TryFromVal<E, &str>>::try_from_val` compiled to `(out, second, third)`,
     * takes the `&str` by value (see [SymbolType.NewSymbolFromStrRefSummary]). False if [f] loads
     * through `third`, which then points at the `{ptr, len}` pair. True if it compares `third` with a
     * constant instead, as `SymbolSmall::try_from_bytes` compares the length with 9 before it reads a
     * byte. Null for a body that does neither, and if [f] assigns `third`; then [f] is not summarized.
     */
    private fun strByValue(f: WasmName): Boolean? {
        val body = body(f)?.takeIf { !it.assigns(2) } ?: return null
        fun isThird(arg: Arg) = body.offsetFrom(2, arg) == 0
        return when {
            body.cmds.any { it is StraightLine.Load && body.offsetFrom(2, it.from) != null } -> false
            body.cmds.any { cmd ->
                val cmp = ((cmd as? StraightLine.SetTmp)?.expr as? WasmIcfgBinaryExpr)?.takeIf { it.op is BinaryComparisonOp }
                cmp != null && (
                    cmp.regArg1 is ArgConst32 && isThird(cmp.regArg2) || cmp.regArg2 is ArgConst32 && isThird(cmp.regArg1)
                )
            } -> true
            else -> null
        }
    }

    private fun body(f: WasmName) = bodies[f]?.getNodes()?.values?.flatMap { it.straights }?.let(::Body)

    /** A function's straight-line [cmds], read for what its parameters flow into. */
    private class Body(val cmds: List<StraightLine>) {
        private val defs = cmds.mapNotNull {
            when (it) {
                is StraightLine.SetTmp -> it.lhs to it
                is StraightLine.GetLocal -> it.lhs to it
                else -> null
            }
        }.groupBy({ it.first }, { it.second })

        fun assigns(param: Int) = cmds.any { it is StraightLine.SetLocal && it.local.n.value == param }

        /** [arg] minus parameter [param], if that is a constant. */
        fun offsetFrom(param: Int, arg: Arg, seen: Set<Tmp> = setOf()): Int? {
            val tmp = (arg as? ArgRegister)?.register?.takeIf { it !in seen } ?: return null
            fun Arg.const() = (this as? ArgConst32)?.value?.v?.toIntOrNull()
            return when (val def = defs[tmp]?.singleOrNull()) {
                is StraightLine.GetLocal -> 0.takeIf { def.local.n.value == param }
                is StraightLine.SetTmp -> when (val e = def.expr) {
                    is WasmIcfgExpArgument -> offsetFrom(param, e.regArg, seen + tmp)
                    is WasmIcfgBinaryExpr -> e.takeIf { it.op == BinaryNumericOp.I32ADD }?.let { add ->
                        add.regArg2.const()?.let { c -> offsetFrom(param, add.regArg1, seen + tmp)?.plus(c) }
                            ?: add.regArg1.const()?.let { c -> offsetFrom(param, add.regArg2, seen + tmp)?.plus(c) }
                    }
                    else -> null
                }
                else -> null
            }
        }
    }

    context(WasmImpCfgContext) override fun summarizeCall(call: StraightLine.Call): CommandWithRequiredDecls<TACCmd.Simple> {
        return when (val f = asSDKFunc(call.id)) {
            SorobanSDKBuiltin.SDK_SYMBOL_TRY_FROM_VAL_STRREF,
            SorobanSDKBuiltin.SYMBOL_TRY_FROM_VAL_STRREF -> {
                check(call.maybeRet != null) { "expected Symbol::new to have an lhs" }
                summarizeSymbolNew(call.maybeRet, call.args[0], call.args[1])
            }

            SorobanSDKBuiltin.SYMBOL_NEW -> {
                check(call.maybeRet != null) { "expected Symbol::new to have an lhs" }
                summarizeSymbolNew(call.maybeRet, call.args[1], call.args[2])
            }

            SorobanSDKBuiltin.SDK_SYMBOL_TRY_FROM_BYTES_RUSTC_1_91_0 -> {
                val byValue = checkNotNull(strByValue(call.id)) { "unexpected layout for ${f.demangledName}" }
                summarizeSymbolNew(call.args[0], call.args[1], call.args[2], byValue)
            }

            SorobanSDKBuiltin.TRY_FROM_VAL_TO_I128 -> {
                check (call.args.size == 2) { "expected ${f.demangledName} to have two arguments "}
                val valueOffset = checkNotNull(i128ValueOffset(call.id)) { "unexpected layout for ${f.demangledName}" }
                summarizeTryFromValToIntType(f.demangledName, IntType.I128, call.args[0], call.args[1], valueOffset)
            }
            SorobanSDKBuiltin.TRY_FROM_VAL_TO_U64 -> {
                check (call.args.size == 2) { "expected ${f.demangledName} to have two arguments "}
                summarizeTryFromValToIntType(f.demangledName, IntType.U64, call.args[0], call.args[1], valueOffset = 8)
            }

            SorobanSDKBuiltin.TRY_FROM_I128_TO_VAL -> {
                check (call.args.size == 3) { "expected ${f.demangledName} to have three arguments "}
                summarizeTryFromIntType(f.demangledName, IntType.I128, call.args[0], call.args.drop(1))
            }
            SorobanSDKBuiltin.TRY_FROM_U64_TO_VAL -> {
                check (call.args.size == 2) { "expected ${f.demangledName} to have two arguments "}
                summarizeTryFromIntType(f.demangledName, IntType.U64, call.args[0], call.args.drop(1))
            }

            else ->
                throw UnknownSorobanSDKFunction(call.id)
        }
    }

    /**
     * Stitch all the pieces together into a Bv256, and then encode into a val. This is what
     * the original SDK function does, except here we turn the branching control flow into a select
     * via [type.encodeToVal]
     *
     * Assigns
     *   outPtrArg[0] = 0 (always succeeds)
     *   outPtrArg[8] = the new Val
     */
    private fun summarizeTryFromIntType(name: String, type: IntType, outPtrArg: Arg, lowEndianPieces: List<Arg>): CommandWithRequiredDecls<TACCmd.Simple> {
        val ptr = outPtrArg.toTacSymbol()
        val lowEndianTac = lowEndianPieces.map { it.toTacSymbol() }
        val bigEndianPieces = lowEndianTac.reversed()
        val handle = TACKeyword.TMP(Tag.Bit256, "obj")
        val id = Allocator.getFreshId(Allocator.Id.CALL_ID)
        val enter = listOf(TACCmd.Simple.AnnotationCmd(
            WASM_SDK_FUNC_SUMMARY_START,
            StraightLine.InlinedFuncStartAnnotation.TAC(
                name,
                listOf(ptr) + lowEndianPieces.map { it.toTacSymbol() },
                id,
                null)
        )).withDecls()
        val exit = listOf(TACCmd.Simple.AnnotationCmd(
            WASM_SDK_FUNC_SUMMARY_END,
            StraightLine.InlinedFuncEndAnnotation.TAC(name, id)
        )).withDecls()
        return mergeMany(
            enter,
            // Construct the bv256...
            type.tacbv256FromPieces(bigEndianPieces).letVar(Tag.Bit256) { bv256 ->
                // And then either allocate an object (if it's not a small value)
                // or encode the bv directly in the Val (if it's a small value)
                type.encodeToVal(handle, bv256.s)
            },
            memStore(ptr.asSym(), 0.asTACExpr),
            memStore(TACExprFactUntyped { ptr.asSym().add(8.asTACExpr) }, handle.asSym()),
            exit
        )
    }

    /**
     * The "pure" part of Val to Int conversion, i.e.
     * memory is not touched by this command.
     * @param type the type of Int we're creating
     * @param handle the input Val
     * @param successOut the output containing whether the conversion succeeded
     * @param intPieces the big endian 64-bit pieces of the decoded integer
     */
    @KSerializable
    data class ValToIntIntrinsic(
        val name: String,
        val type: IntType,
        val handle: TACSymbol,
        val successOut: TACSymbol.Var,
        val intPieces: List<TACSymbol.Var>,
    ): WasmPostUnrollSummary(phase = WasmPipelinePhase.PostOptimization) {
        init {
            check(type.numPieces == intPieces.size) {
                "expected ${type.numPieces} pieces, got ${intPieces.size}"
            }
        }
        override val mustWriteVars: Collection<TACSymbol.Var>
            get() = setOf(successOut) + intPieces

        override val inputs: List<TACSymbol>
            get() = listOf()

        override fun transformSymbols(f: Transformer): AssignmentSummary {
            return ValToIntIntrinsic(
                name,
                type,
                f(handle),
                f(successOut),
                intPieces.map { f(it )}
            )
        }

        override fun gen(
            simplifiedInputs: List<TACExpr>,
            analysisCache: TACCommandGraphAnalysisCache
        ): CommandWithRequiredDecls<TACCmd.Simple> {
            val decoded = TACKeyword.TMP(Tag.Bit256, "decoded")

            val allocCheck = Val.hasTag(handle.asSym(), type.tag) implies Val.isAllocated(handle.asSym())

            return mergeMany(
                Trap.assert("Expected a valid object $handle") { allocCheck },

                assign(successOut) {
                    Val.hasTag(handle.asSym(), type.smallTag) or Val.hasTag(handle.asSym(), type.tag)
                },
                // Just retrieve the value from our map (if we never observed the conversion _into_ val then
                // running all the sdk code is pointless anyway)
                type.decodeVal(decoded, handle.asSym()),
                assume { decoded.asSym() le type.allBitsSet },
                mergeMany(
                    intPieces.withIndex().map { (piece, v) ->
                       assign(v) {
                           val decodeThis = type.objPiece(decoded.asSym(), piece)
                           ite(i = successOut.asSym(), t = decodeThis, e = TACExpr.Unconstrained(Tag.Bit256))
                       }
                    },
                ),
            )
        }
    }

    /**
     * Summarize the SDK function by eliminating control flow branching (by using [type.decodeVal])
     *
     * Assigns
     *   outPtrArg[0] = Success
     *   outPtrArg[valueOffset] = least significant 64 bits
     *   outPtrArg[valueOffset + 8] = the next 64 bits, and so on
     */
    private fun summarizeTryFromValToIntType(name: String, type: IntType, outPtrArg: Arg, handleArg: Arg, valueOffset: Int): CommandWithRequiredDecls<TACCmd.Simple> {
        val ptr = outPtrArg.toTacSymbol()
        val handle = handleArg.toTacSymbol()
        val succeed = TACKeyword.TMP(Tag.Bool, "succeed")
        val pieces = (0 ..< type.numPieces).map { piece ->
            TACKeyword.TMP(Tag.Bit256, "piece!${piece}")
        }
        val id = Allocator.getFreshId(Allocator.Id.CALL_ID)
        val enter = listOf(TACCmd.Simple.AnnotationCmd(
            WASM_SDK_FUNC_SUMMARY_START,
            StraightLine.InlinedFuncStartAnnotation.TAC(name, listOf(ptr, handle),  id, null)
        )).withDecls()
        val exit = listOf(TACCmd.Simple.AnnotationCmd(
            WASM_SDK_FUNC_SUMMARY_END,
            StraightLine.InlinedFuncEndAnnotation.TAC(name, id)
        )).withDecls()
        return mergeMany(
            enter,
            ValToIntIntrinsic(name, type, handle, succeed, pieces).toCmd(),
            // store the results to memory
            TACExprFactUntyped {
                ite(i = succeed.asSym(),
                    t = 0.asTACExpr,
                    e = 1.asTACExpr)
            }.letVar { success ->
                memStore(ptr.asSym(), success)
            },
            mergeMany(
                pieces.withIndex().map { (i, piece) ->
                    // little endian in memory while objPiece is big endian:
                    // piece 0 is the most significant so it goes at the greatest offset
                    val offset = (valueOffset + (type.numPieces - 1 - i)*8).asTACExpr
                    memStore(
                        txf { ptr.asSym().add(offset) },
                        piece.asSym()
                    )
                }
            ),
            exit
        )
    }

    private fun summarizeSymbolNew(lhs: Tmp, strPtr: Arg, len: Arg) =
        SymbolType.newFromStr(
            TACSymbol.Var(lhs.toString(), Tag.Bit256),
            strPtr.toTacSymbol(),
            len.toTacSymbol()
        )

    /** See [SymbolType.NewSymbolFromStrRefSummary] for what [second] and [third] are. */
    private fun summarizeSymbolNew(out: Arg, second: Arg, third: Arg, byValue: Boolean): CommandWithRequiredDecls<TACCmd.Simple> {
        val newHandle = TACKeyword.TMP(Tag.Bit256, "!newSymbol!handle")
        val outPtr = out.toTacSymbol()
        return mergeMany(
            SymbolType.NewSymbolFromStrRefSummary(newHandle, second.toTacSymbol(), third.toTacSymbol(), byValue).toCmd(),

            memStore(outPtr.asSym(), 0.asTACExpr, MetaMap(WASM_MEMORY_OP_WIDTH to 8)),

            TXF { outPtr add 8 }.letVar { resultPtr ->
                memStore(resultPtr, newHandle.asSym(), MetaMap(WASM_MEMORY_OP_WIDTH to 8))
            }
        ).merge(newHandle)
    }
}

class UnknownSorobanSDKFunction(val f: WasmName): Exception()
