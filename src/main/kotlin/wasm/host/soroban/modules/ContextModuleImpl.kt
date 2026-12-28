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

package wasm.host.soroban.modules

import analysis.CommandWithRequiredDecls.Companion.mergeMany
import datastructures.stdcollections.*
import tac.*
import tac.generation.*
import vc.data.*
import wasm.host.soroban.*
import wasm.host.soroban.types.*
import java.math.BigInteger

internal object ContextModuleImpl : ModuleImpl() {
    fun init() = mergeMany(
        HostTrace.auth.init(),
        HostTrace.events.init(),
        HostTrace.calls.init(),
        TokenJournal.init(),
        HostTrace.upgrades.init(),
        assign(HostTrace.expectedError) { Val.VOID },
        assignHavoc(TACKeyword.SOROBAN_LEDGER_VERSION.toVar()),
        assignHavoc(TACKeyword.SOROBAN_LEDGER_SEQUENCE.toVar()),
        assignHavoc(TACKeyword.SOROBAN_LEDGER_TIMESTAMP.toVar()),
        assignHavoc(TACKeyword.SOROBAN_MAX_LIVE_UNTIL_LEDGER.toVar()),
        BytesType.new(TACKeyword.SOROBAN_LEDGER_NETWORK_ID.toVar()) { 32.asTACExpr }
    )

    override fun getFuncImpl(funcName: String, args: List<TACSymbol>, retVar: TACSymbol.Var?) =
        when(funcName) {
            "log_from_linear_memory" -> noVisibleEffect()
            "contract_event" -> HostTrace.events.append(args[0], args[1])

            "fail_with_error" -> mergeMany(
                Trap.assert("unexpected contract error", mode = TrapMode.ASSERT) {
                    val expected = HostTrace.expectedError.asSym()
                    (expected eq Val.VOID) or (expected eq args[0].asSym())
                },
                assign(HostTrace.expectedError) { Val.VOID },
                // Host summaries can be followed by more instructions in
                // the same block. Materialize an actual control-flow split.
                Trap.assert("fail_with_error") { false.asTACExpr }
            )

            "get_current_contract_address" -> Contract.getCurrentAddress(retVar!!)

            "get_ledger_version" -> getLedgerVersion(retVar!!)
            "get_ledger_sequence" -> getLedgerSequence(retVar!!)
            "get_ledger_timestamp" -> getLedgerTimestamp(retVar!!)
            "get_ledger_network_id" -> getLedgerNetworkId(retVar!!)
            "get_max_live_until_ledger" -> getMaxLiveUntilLedger(retVar!!)

            "obj_cmp" -> compareObjects(retVar!!, args[0], args[1])

            else -> null
        }

    fun getLedgerVersion(dest: TACSymbol.Var) =
        assign(dest) { TACKeyword.SOROBAN_LEDGER_VERSION.toVar().asSym() }

    fun getLedgerSequence(dest: TACSymbol.Var) =
        assign(dest) { TACKeyword.SOROBAN_LEDGER_SEQUENCE.toVar().asSym() }

    fun getLedgerTimestamp(dest: TACSymbol.Var) =
        assign(dest) { TACKeyword.SOROBAN_LEDGER_TIMESTAMP.toVar().asSym() }

    fun getLedgerNetworkId(dest: TACSymbol.Var) =
        assign(dest) { TACKeyword.SOROBAN_LEDGER_NETWORK_ID.toVar().asSym() }

    fun getMaxLiveUntilLedger(dest: TACSymbol.Var) =
        assign(dest) { TACKeyword.SOROBAN_MAX_LIVE_UNTIL_LEDGER.toVar().asSym() }

    // Compare the represented number, including mixed immediate/object pairs.
    // Rotate signed two's-complement values by half the range for unsigned lt.
    private fun TACExprFact.integerComparison(type: IntType, a: TACExpr, b: TACExpr, fallback: TACExpr): TACExpr {
        val modulus = BigInteger.ONE.shiftLeft(type.numBits).asTACExpr
        val bias = if (type.signed) { BigInteger.ONE.shiftLeft(type.numBits - 1).asTACExpr } else { 0.asTACExpr }
        fun matches(v: TACExpr) = Val.hasTag(v, type.smallTag) or Val.hasTag(v, type.tag)
        fun key(v: TACExpr): TACExpr {
            val raw = ite(Val.hasTag(v, type.smallTag), Val.decodeSmallInt(v, type.smallTag),
                select(type.values.asSym(), v))
            return (raw add bias) mod modulus
        }
        val x = key(a)
        val y = key(b)
        return ite(matches(a) and matches(b),
            ite(x eq y, 0.asTACExpr, ite(x lt y, I64_MINUS_ONE, 1.asTACExpr)), fallback)
    }

    private fun compareObjects(retVar: TACSymbol.Var, obj1: TACSymbol, obj2: TACSymbol) =
        Val.withDigest(obj1.asSym()) { obj1Digest ->
            Val.withDigest(obj2.asSym()) { obj2Digest ->
                mergeMany(
                    assignHavoc(retVar),
                    assume {
                        (retVar.asSym() eq 1.asTACExpr) or (retVar.asSym() eq I64_MINUS_ONE)
                    },
                    assign(retVar) {
                        fun symbol(v: TACSymbol) = Val.hasTag(v.asSym(), Val.Tag.SymbolSmall) or
                            Val.hasTag(v.asSym(), Val.Tag.SymbolObject)
                        val x = SymbolType.orderKey(obj1)
                        val y = SymbolType.orderKey(obj2)
                        val fallback = ite(symbol(obj1) and symbol(obj2),
                            ite(x eq y, 0.asTACExpr, ite(x lt y, I64_MINUS_ONE, 1.asTACExpr)),
                            ite(obj1Digest eq obj2Digest, 0.asTACExpr, retVar.asSym()))
                        listOf(IntType.I64, IntType.U64, IntType.I128, IntType.U128).fold(fallback) { acc, type ->
                            integerComparison(type, obj1.asSym(), obj2.asSym(), acc)
                        }
                    }
                )
            }
        }

    /** wasm `i64` -1. `i64.eq` does not mask, so Bit256 `0 - 1` is not this value. */
    private val I64_MINUS_ONE = (BigInteger.ONE.shiftLeft(64) - BigInteger.ONE).asTACExpr
}
