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

package wasm

import config.Config
import config.ConfigScope
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import vc.data.*
import wasm.host.NullHost
import wasm.wat.*
import java.util.stream.Collectors

/** Runs the same rules with [Config.WasmModMathSimplification] off and on. */
class ModMathSimplificationTest : WasmTestFixture() {
    override val host = NullHost

    private fun String.check(simplify: Boolean, expectedSuccess: Boolean) =
        ConfigScope(Config.WasmModMathSimplification, simplify)
            .extend(Config.LoopUnrollConstant, 3)
            .use {
                assertEquals(expectedSuccess, verifyWasm(this, "entry"))
            }

    private val addOverflowCheck = watFunc("entry", u32, u32) { a, b ->
        certoraAssert(((a + b) lt a) eq ((a.to(u64) + b.to(u64)) gt u64(0xFFFF_FFFFu)))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `i32 wrapped add below an operand is a carry`(simplify: Boolean) =
        addOverflowCheck.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `i64 wrapped add below an operand is a carry`(simplify: Boolean) =
        watFunc("entry", u64, u64) { a, b ->
            certoraAssert(((a + b) lt a) eq (a gt (u64(ULong.MAX_VALUE) - b)))
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `i32 wrapped add does not stay above an operand`(simplify: Boolean) =
        watFunc("entry", u32, u32) { a, b ->
            certoraAssert((a + b) ge a)
        }.check(simplify, expectedSuccess = false)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `i32 wrapped sub above the minuend is a borrow`(simplify: Boolean) =
        watFunc("entry", u32, u32) { a, b ->
            certoraAssert(((a - b) gt a) eq (b gt a))
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `i64 wrapped sub above the minuend is a borrow`(simplify: Boolean) =
        watFunc("entry", u64, u64) { a, b ->
            certoraAssert(((a - b) le a) eq (b le a))
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `nested wrapping adds`(simplify: Boolean) =
        watFunc("entry", u32, u32) { a, b ->
            certoraAssert((((a + b) + b) - b) eq (a + b))
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `adding a negative constant`(simplify: Boolean) =
        watFunc("entry", i32) { a ->
            certoraAssert(((a + i32(-8)) + i32(8)) eq a)
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `sign extension keeps the sign`(simplify: Boolean) =
        watFunc("entry", i32) { a ->
            certoraAssert((a.to(i64) lt i64(0)) eq (a lt i32(0)))
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `arithmetic shift by 31 is the sign mask`(simplify: Boolean) =
        signMask.check(simplify, expectedSuccess = true)

    private val signMask = watFunc("entry", i32) { a ->
        certoraAssert(((a shr i32(31)) eq i32(-1)) eq (a lt i32(0)))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `logical shift by 63 is the sign bit`(simplify: Boolean) =
        watFunc("entry", u64) { a ->
            certoraAssert((a shr u64(63uL)).to(i32) eq (a.to(i64) lt i64(0)))
        }.check(simplify, expectedSuccess = true)

    /**
        Without the rewrite to an `ite`, the non-bitvector encoding of `xor` and `shr_s` is too loose to prove this.
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `bit-twiddling unsigned abs`(simplify: Boolean) =
        unsignedAbs.check(simplify, expectedSuccess = simplify)

    private val unsignedAbs = watFunc("entry", i32) { a ->
        val mask = local(a shr i32(31))
        certoraAssert(((a xor mask) - mask).to(u32) le u32(0x8000_0000u))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `loop counted with a wrapping add`(simplify: Boolean) =
        watFunc("entry", u32) { n ->
            certoraAssume((n gt u32(0u)) and (n le u32(3u)))
            val i = local(u32(0u))
            val sum = local(u32(0u))
            loop {
                sum.set(sum + i)
                i.set(i + u32(1u))
                branchIf(i lt n)
            }
            certoraAssert(sum eq ((n * (n - u32(1u))) / u32(2u)))
        }.check(simplify, expectedSuccess = true)

    private val minI32AsU32 = u32(0x8000_0000u)
    private val minI64AsU64 = u64(0x8000_0000_0000_0000uL)

    /** Signed order, by flipping the sign bits with a wrapping add and comparing unsigned. */
    private fun signedLessI32(a: WatExpr<i32>, b: WatExpr<i32>) =
        (a.to(u32) + minI32AsU32) lt (b.to(u32) + minI32AsU32)

    private fun signedLessI64(a: WatExpr<i64>, b: WatExpr<i64>) =
        (a.to(u64) + minI64AsU64) lt (b.to(u64) + minI64AsU64)

    private val signedComparisonsI32 = watFunc("entry", i32, i32) { a, b ->
        certoraAssert((a lt b) eq signedLessI32(a, b))
        certoraAssert((a gt b) eq signedLessI32(b, a))
        certoraAssert((a le b) eq not(signedLessI32(b, a)))
        certoraAssert((a ge b) eq not(signedLessI32(a, b)))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `i32 signed comparisons`(simplify: Boolean) =
        signedComparisonsI32.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `i64 signed comparisons`(simplify: Boolean) =
        watFunc("entry", i64, i64) { a, b ->
            certoraAssert((a lt b) eq signedLessI64(a, b))
            certoraAssert((a gt b) eq signedLessI64(b, a))
            certoraAssert((a le b) eq not(signedLessI64(b, a)))
            certoraAssert((a ge b) eq not(signedLessI64(a, b)))
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `signed comparisons with constants`(simplify: Boolean) =
        watFunc("entry", i32, i64) { a, b ->
            certoraAssert((a lt i32(0)) eq (a.to(u32) ge minI32AsU32))
            certoraAssert((a le i32(-1)) eq (a lt i32(0)))
            certoraAssert((a gt i32(5)) eq (a ge i32(6)))
            certoraAssert((i32(Int.MIN_VALUE) le a) eq i32(1))
            certoraAssert((b ge i64(0)) eq (b.to(u64) lt minI64AsU64))
            certoraAssert((b lt i64(Long.MIN_VALUE)) eq i32(0))
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `signed order is transitive`(simplify: Boolean) =
        watFunc("entry", i32, i32, i32) { a, b, c ->
            certoraAssume((a lt b) and (b le c))
            certoraAssert(a lt c)
        }.check(simplify, expectedSuccess = true)

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `signed order is not unsigned order`(simplify: Boolean) =
        watFunc("entry", i32, i32) { a, b ->
            certoraAssert((a lt b) eq (a.to(u32) lt b.to(u32)))
        }.check(simplify, expectedSuccess = false)

    private val isSignedComparison = { e: TACExpr ->
        e is TACExpr.BinRel.Slt || e is TACExpr.BinRel.Sle || e is TACExpr.BinRel.Sgt || e is TACExpr.BinRel.Sge
    }

    private fun countRhs(wat: String, simplify: Boolean, matches: (TACExpr) -> Boolean) =
        ConfigScope(Config.WasmModMathSimplification, simplify).use {
            WasmEntryPoint.wasmToTAC(watToWasm(wat).toFile(), setOf("entry"), host, optimize = false)
                .single().getOrThrow().code
                .parallelLtacStream()
                .filter { (it.cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs?.let(matches) == true }
                .collect(Collectors.counting())
        }

    @Test
    fun `simplification removes mods`() {
        val isMod = { e: TACExpr -> e is TACExpr.BinOp.Mod }
        val before = countRhs(addOverflowCheck, simplify = false, isMod)
        val after = countRhs(addOverflowCheck, simplify = true, isMod)
        assertTrue(after < before) { "Expected fewer than $before mods, found $after" }
    }

    @Test
    fun `simplification removes signed comparisons`() {
        assertTrue(countRhs(signedComparisonsI32, simplify = false, isSignedComparison) > 0)
        assertEquals(0, countRhs(signedComparisonsI32, simplify = true, isSignedComparison))
    }

    /** The sign-mask rewrites leave `x.sextBits(n) s< 0` behind, with a plain constant on one side. */
    @Test
    fun `simplification removes the signed comparisons other rewrites leave behind`() {
        for (wat in listOf(signMask, unsignedAbs)) {
            assertEquals(0, countRhs(wat, simplify = true, isSignedComparison))
        }
    }
}
