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
import wasm.host.soroban.SorobanImport.IntType
import wasm.wat.*

/**
 * `<i128 as TryFromVal<E, Val>>::try_from_val`, which the SDK summarizer replaces. rustc compiles it
 * to `(out: i32, i64)` in two layouts: the i128 at out+8 (up to 1.84, i128 8-byte aligned) or at
 * out+16 (from 1.85, 16-byte aligned). The summary writes where the function's own stores say.
 */
class I128FromValTest : SorobanTestFixture() {
    private val out = 0x100

    context(WatBodyBuilder)
    private fun storeAt(ptr: WatExpr<i32>, offset: Int, value: WatExpr<i64>) {
        +ptr
        +value
        +"i64.store offset=$offset"
    }

    /** A store at [offset] of `out + [added]`, as rustc emits when it computes part of the address itself. */
    private data class At(val added: Int, val offset: Int)

    private fun offsets(vararg offsets: Int) = offsets.map { At(0, it) }

    /**
     * Decodes the i128 with high half 3 and low half 5 through a function that makes [stores], and
     * checks the out parameter with [check].
     */
    private fun decode(stores: List<At>, check: WatBodyBuilder.() -> WatExpr<i32>): Boolean {
        val wat = watModule {
            memory()
            val tryFromVal = func(
                WatLocal(i32, "out"), WatLocal(i64, "val"),
                name = PLACEHOLDER,
            ).implement { (out, _) ->
                // The layout only: each store writes its own offset from out, which no check expects of the summary.
                stores.forEach { (added, offset) ->
                    storeAt(if (added == 0) { out } else { out + i32(added) }, offset, i64((added + offset).toLong()))
                }
            }
            func(exportName = "entry").implement {
                tryFromVal(i32(out), IntType.obj_from_i128_pieces(i64(3), u64(5UL)))
                certoraAssert(check())
            }
        }
        // The DSL names an internal function `$f<name>`; the summarizer matches the mangled name.
        return verifyWasm(wat.replace("\$f$PLACEHOLDER", "\$$TRY_FROM_VAL"), "entry")
    }

    @Test
    fun `value at 8 when i128 is 8-byte aligned`() {
        assertTrue(decode(offsets(0, 8, 16)) {
            (i64.load(i32(out)) eq i64(0)) and
                (i64.load(i32(out + 8)) eq i64(5)) and
                (i64.load(i32(out + 16)) eq i64(3))
        })
    }

    @Test
    fun `value at 16 when i128 is 16-byte aligned`() {
        assertTrue(decode(offsets(0, 8, 16, 24)) {
            (i64.load(i32(out)) eq i64(0)) and
                (i64.load(i32(out + 16)) eq i64(5)) and
                (i64.load(i32(out + 24)) eq i64(3))
        })
    }

    @Test
    fun `value at 8 when the high half is stored at out + 16 plus 0`() {
        // rustc 1.79 and 1.81
        assertTrue(decode(offsets(0, 8) + At(16, 0)) {
            (i64.load(i32(out + 8)) eq i64(5)) and (i64.load(i32(out + 16)) eq i64(3))
        })
    }

    @Test
    fun `value at 16 when the high half is stored at out + 24 plus 0`() {
        assertTrue(decode(offsets(0, 8, 16) + At(24, 0)) {
            (i64.load(i32(out + 16)) eq i64(5)) and (i64.load(i32(out + 24)) eq i64(3))
        })
    }

    @Test
    fun `an unknown layout runs the function itself`() {
        assertTrue(decode(offsets(0, 8, 32)) { i64.load(i32(out + 32)) eq i64(32) })
    }

    private companion object {
        const val PLACEHOLDER = "TRY_FROM_VAL"
        const val TRY_FROM_VAL =
            "_ZN104_\$LT\$i128\$u20\$as\$u20\$soroban_env_common..convert..TryFromVal\$LT\$E\$C\$" +
                "soroban_env_common..val..Val\$GT\$\$GT\$12try_from_val17h5240501a1cec8f6dE"
    }
}
