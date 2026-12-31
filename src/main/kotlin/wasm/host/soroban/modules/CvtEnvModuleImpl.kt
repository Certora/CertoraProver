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

import vc.data.*
import tac.generation.*
import wasm.host.soroban.*
import wasm.host.soroban.types.*


/**
    Implements CVT helper functions for rules targeting Soroban.  These are extra functions that aren't part of the
    Soroban API, but are useful for writing rules.
 */
internal object CvtEnvModuleImpl : ModuleImpl() {

    private enum class Function(val ret: SorobanType, vararg val args: Pair<String, SorobanType>) {
        IS_AUTH(SorobanType.Bool, "address" to SorobanType.AddressObject),
        DIGEST_CMP(SorobanType.u64, "left" to SorobanType.AnyVal, "right" to SorobanType.AnyVal),
        REQUESTED(SorobanType.Bool, "address" to SorobanType.AddressObject),
        RESET_REQUESTS(SorobanType.Void),
        AUTH_COUNT(SorobanType.u64),
        AUTH_PRINCIPAL(SorobanType.AddressObject, "index" to SorobanType.u64),
        AUTH_SCOPE(SorobanType.AnyVal, "index" to SorobanType.u64),
        EVENT_COUNT(SorobanType.u64),
        EVENT_TOPICS(SorobanType.VecObject, "index" to SorobanType.u64),
        EVENT_DATA(SorobanType.AnyVal, "index" to SorobanType.u64),
        CALL_COUNT(SorobanType.u64),
        TOKEN_FUND(SorobanType.Void, "asset" to SorobanType.AddressObject, "owner" to SorobanType.AddressObject, "amount" to SorobanType.I128Val),
        TOKEN_STEP(SorobanType.Void),
        TOKEN_FAILED(SorobanType.Bool),
        TOKEN_BALANCE(SorobanType.I128Val, "asset" to SorobanType.AddressObject, "owner" to SorobanType.AddressObject),
        CALL_TARGET(SorobanType.AddressObject, "index" to SorobanType.u64),
        CALL_FUNCTION(SorobanType.Symbol, "index" to SorobanType.u64),
        CALL_ARGS(SorobanType.VecObject, "index" to SorobanType.u64),
        UPGRADE_COUNT(SorobanType.u64),
        UPGRADE_HASH(SorobanType.BytesObject, "index" to SorobanType.u64),
        EXPECT_ERROR(SorobanType.Void, "error" to SorobanType.Error)
    }

    val module = SorobanModule(
        export = "env",
        name = "env",
        functions = Function.entries.map { func ->
            SorobanFunction(
                export = "CERTORA_SOROBAN_" + func.name.lowercase(),
                name = func.name,
                args = func.args.map { (name, type) -> SorobanArg(name, type) },
                ret = func.ret
            )
        }
    )

    override fun getFuncImpl(funcName: String, args: List<TACSymbol>, retVar: TACSymbol.Var?) =
        when (Function.valueOf(funcName)) {
            Function.IS_AUTH -> AddressType.isAuth(retVar!!, args[0])
            Function.DIGEST_CMP -> assign(retVar!!) {
                ite(Val.digest(args[0].asSym()) eq Val.digest(args[1].asSym()), 0.asTACExpr, 1.asTACExpr)
            }
            Function.REQUESTED -> AddressType.requested(retVar!!, args[0])
            Function.RESET_REQUESTS -> AddressType.resetRequests()
            Function.AUTH_COUNT -> HostTrace.auth.count(retVar!!)
            Function.AUTH_PRINCIPAL -> HostTrace.auth.get(retVar!!, args[0], 0)
            Function.AUTH_SCOPE -> HostTrace.auth.get(retVar!!, args[0], 1)
            Function.EVENT_COUNT -> HostTrace.events.count(retVar!!)
            Function.EVENT_TOPICS -> HostTrace.events.get(retVar!!, args[0], 0)
            Function.EVENT_DATA -> HostTrace.events.get(retVar!!, args[0], 1)
            Function.CALL_COUNT -> HostTrace.calls.count(retVar!!)
            Function.TOKEN_FUND -> TokenJournal.fund(args[0], args[1], args[2])
            Function.TOKEN_STEP -> TokenJournal.step()
            Function.TOKEN_FAILED -> TokenJournal.failed(retVar!!)
            Function.TOKEN_BALANCE -> TokenJournal.balance(retVar!!, args[0], args[1])
            Function.CALL_TARGET -> HostTrace.calls.get(retVar!!, args[0], 0)
            Function.CALL_FUNCTION -> HostTrace.calls.get(retVar!!, args[0], 1)
            Function.CALL_ARGS -> HostTrace.calls.get(retVar!!, args[0], 2)
            Function.UPGRADE_COUNT -> HostTrace.upgrades.count(retVar!!)
            Function.UPGRADE_HASH -> HostTrace.upgrades.get(retVar!!, args[0], 0)
            Function.EXPECT_ERROR -> assign(HostTrace.expectedError) { args[0].asSym() }
        }
}
