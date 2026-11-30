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

package wasm.host.soroban

import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import wasm.*
import wasm.host.soroban.SorobanImport.Context
import wasm.host.soroban.SorobanImport.Ledger
import wasm.host.soroban.SorobanImport.Vec
import wasm.host.soroban.Val.Tag.*
import wasm.wat.*

/**
 * The digest of an object handle the program did not allocate, here an argument of the entry point. Such a handle
 * has no content summary, but its digest still never equals that of a value of another type.
 */
class ObjectDigestTest : SorobanTestFixture() {
    private val vecPos = 1000
    private val persistent = i64(1)

    /** The Vec `[U32Val(1)]`, as a `#[contracttype]` key is one. */
    context(WatBodyBuilder)
    private fun vecKey(): WatExpr<i64> {
        +i32(vecPos)
        +U32Val(1)
        +"i64.store"
        return Vec.new_from_linear_memory(U32Val(vecPos), U32Val(1))
    }

    /** Verifies [body] against two arbitrary Vals, each assumed to carry the AddressObject tag. */
    private fun withTwoAddresses(body: WatBodyBuilder.(WatExpr<i64>, WatExpr<i64>) -> Unit) = verifyWasm(
        watModule {
            memory()
            func(WatLocal(i64, "a"), WatLocal(i64, "b"), exportName = "entry").implement { (a, b) ->
                certoraAssume(a.hasTag(AddressObject))
                certoraAssume(b.hasTag(AddressObject))
                body(a, b)
            }
        },
        "entry",
        assumeNoTraps = true
    )

    @Test
    fun `a write under an arbitrary Address leaves a Vec key's entry`() {
        assertTrue(withTwoAddresses { address, _ ->
            val key = vecKey()
            Ledger.put_contract_data(key, U32Val(5), persistent)
            Ledger.put_contract_data(address, U32Val(7), persistent)
            certoraAssert(Ledger.get_contract_data(key, persistent) eq U32Val(5))
        })
    }

    @Test
    fun `an arbitrary Address never equals a Vec`() {
        assertTrue(withTwoAddresses { address, _ ->
            certoraAssert(Context.obj_cmp(address, vecKey()) ne i64(0))
        })
    }

    @Test
    fun `two arbitrary Addresses may still be one address`() {
        assertFalse(withTwoAddresses { a, b ->
            certoraAssume(a ne b)
            certoraAssert(Context.obj_cmp(a, b) ne i64(0))
        })
    }
}
