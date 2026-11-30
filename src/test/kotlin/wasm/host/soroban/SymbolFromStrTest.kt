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
import wasm.wat.*

/**
 * `<soroban_env_common::symbol::Symbol as TryFromVal<E, &str>>::try_from_val`, which the SDK
 * summarizer replaces. rustc compiles it to `(out: i32, i32, i32)` in two layouts, `(out, env,
 * &&str)` and `(out, ptr, len)`, depending on how the crate was optimized, and the summarizer tells
 * them apart by the function's body. Either way, two symbols made from one literal are the same
 * symbol, and a string that is not a symbol traps, as it does in the host.
 */
class SymbolFromStrTest : SorobanTestFixture() {
    private val text = "CertoraBalanceProbe"
    private val textLoc = 1048576
    private val pairLoc = textLoc + 64
    // Addresses whose bytes are all below 0x80: the DSL writes a data segment's bytes as signed.
    private val longText = "CertoraBalanceProbeLongerThan32Bytes"
    private val longLoc = textLoc + 0x100
    private val longPairLoc = longLoc + 64
    private val badText = "Certora-Probe"
    private val badLoc = textLoc + 0x200

    private fun le32(v: Int) = ByteArray(4) { i -> (v shr (8 * i)).toByte() }

    /**
     * Verifies [entry], given the summarized function and an arbitrary `i32`. The function's body
     * is one of the [byValue] layout, or of neither layout if null; when summarized, it never runs.
     */
    private fun verifyCalls(
        byValue: Boolean?,
        assumeNoTraps: Boolean = false,
        entry: WatBodyBuilder.(tryFromStr: WatFunc<WatResult.None>, n: WatExpr<i32>) -> Unit,
    ): Boolean {
        val wat = watModule {
            memory()
            dataSegment("text", textLoc, text)
            dataSegment("pair", pairLoc, le32(textLoc) + le32(text.length))
            dataSegment("long", longLoc, longText)
            dataSegment("longPair", longPairLoc, le32(longLoc) + le32(longText.length))
            dataSegment("bad", badLoc, badText)
            global("data_start", i32, i32(textLoc))
            global("data_end", i32, i32(badLoc + badText.length))
            val tryFromStr = func(
                WatLocal(i32, "out"), WatLocal(i32, "second"), WatLocal(i32, "third"),
                name = PLACEHOLDER,
            ).implement { (out, _, third) ->
                when (byValue) {
                    // Reads the `{ptr, len}` pair.
                    false -> i64.store(out, i64.load(third))
                    // Compares the length with 9, as `SymbolSmall::try_from_bytes` does.
                    true -> i32.store(out, third gt i32(9))
                    null -> i64.store(out, i64(1))
                }
            }
            func(WatLocal(i32, "n"), exportName = "entry").implement { (n) ->
                entry(tryFromStr, n)
            }
        }
        // The DSL names an internal function `$f<name>`; the summarizer matches the mangled name.
        return verifyWasm(wat.replace("\$f$PLACEHOLDER", "\$$TRY_FROM_STR"), "entry", assumeNoTraps = assumeNoTraps)
    }

    /** Calls the summarized function twice with [second] and [third], and compares the symbols. */
    private fun sameSymbolTwice(byValue: Boolean, second: Int, third: Int) = verifyCalls(byValue) { tryFromStr, _ ->
        tryFromStr(i32(0x100), i32(second), i32(third))
        tryFromStr(i32(0x200), i32(second), i32(third))
        certoraAssert(i64.load(i32(0x100)) eq i64(0))
        certoraAssert(Context.obj_cmp(i64.load(i32(0x108)), i64.load(i32(0x208))) eq i64(0))
    }

    /** Calls the summarized function once with [second] and [third]; it succeeds unless it traps. */
    private fun succeeds(byValue: Boolean, second: Int, third: Int) = verifyCalls(byValue) { tryFromStr, _ ->
        tryFromStr(i32(0x100), i32(second), i32(third))
        certoraAssert(i64.load(i32(0x100)) eq i64(0))
    }

    @Test
    fun `str passed by reference`() {
        assertTrue(sameSymbolTwice(byValue = false, second = 0, third = pairLoc))
    }

    @Test
    fun `str passed by value`() {
        assertTrue(sameSymbolTwice(byValue = true, second = textLoc, third = text.length))
    }

    @Test
    fun `a length above 32 traps`() {
        assertFalse(succeeds(byValue = true, second = longLoc, third = longText.length))
    }

    @Test
    fun `a static string longer than 32 traps, by reference`() {
        assertFalse(succeeds(byValue = false, second = 0, third = longPairLoc))
    }

    @Test
    fun `a character outside a symbol's traps`() {
        assertFalse(succeeds(byValue = true, second = badLoc, third = badText.length))
    }

    @Test
    fun `a length that is not a constant may trap`() {
        val call: WatBodyBuilder.(WatFunc<WatResult.None>, WatExpr<i32>) -> Unit = { tryFromStr, n ->
            tryFromStr(i32(0x100), i32(textLoc), n)
            certoraAssert(i64.load(i32(0x100)) eq i64(0))
        }
        assertFalse(verifyCalls(byValue = true, entry = call))
        assertTrue(verifyCalls(byValue = true, assumeNoTraps = true, entry = call))
    }

    @Test
    fun `a body of neither layout is not summarized`() {
        assertTrue(verifyCalls(byValue = null) { tryFromStr, _ ->
            tryFromStr(i32(0x100), i32(textLoc), i32(text.length))
            certoraAssert(i64.load(i32(0x100)) eq i64(1))
        })
    }

    private companion object {
        const val PLACEHOLDER = "TRY_FROM_STR"
        const val TRY_FROM_STR =
            "_ZN113_\$LT\$soroban_env_common..symbol..Symbol\$u20\$as\$u20\$soroban_env_common..convert.." +
                "TryFromVal\$LT\$E\$C\$\$RF\$str\$GT\$\$GT\$12try_from_val17h7693347e164c7f87E"
    }
}
