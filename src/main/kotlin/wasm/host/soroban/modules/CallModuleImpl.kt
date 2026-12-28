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
import datastructures.stdcollections.*
import analysis.CommandWithRequiredDecls.Companion.mergeMany
import tac.generation.*
import wasm.host.soroban.*

internal object CallModuleImpl : ModuleImpl() {
    override fun getFuncImpl(funcName: String, args: List<TACSymbol>, retVar: TACSymbol.Var?) =
        when (funcName) {
            "call", "try_call" -> mergeMany(
                HostTrace.calls.append(args + if (funcName == "call") { TACSymbol.Zero } else { TACSymbol.One }),
                assignHavoc(retVar!!)
            )
            else -> null
        }
}
