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

import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import wasm.host.NullHost
import java.math.BigInteger

/**
 * Checks the summaries that [wasm.summarization.WasmBuiltinCallSummarizer] gives compiler-rt builtins against what
 * the builtins compute.
 *
 * Each module defines the builtin itself, with an `unreachable` body.  The summary replaces every call to it, so a
 * call that reaches the body means the summary was not applied, and the trap fails the rule.
 */
class CompilerBuiltinSummaryTest : WasmTestFixture() {
    override val host = NullHost

    private val muloti4 = "\$__muloti4"

    /**
     * A module with `__muloti4` and an exported `entry` function taking [params] and running [body].
     * `__muloti4(res, aLow, aHigh, bLow, bHigh, overflow)` writes the low 128 bits of the signed product `a * b`
     * to `res` (low word first), and to `overflow` whether that product does not fit in an i128.
     */
    private fun muloti4Module(params: String, body: String) = """
        (module
            ${certoraAssert.import}
            ${certoraAssume.import}
            (memory 1)
            (func $muloti4 (param i32 i64 i64 i64 i64 i32)
                unreachable
            )
            (func (export "entry") $params
                $body
            )
        )
    """

    /** A rule asserting that `__muloti4(a, b)` produces the words [low] and [high], and the flag [overflow] */
    private fun muloti4Asserting(a: BigInteger, b: BigInteger, low: Long, high: Long, overflow: Boolean): String {
        val (aLow, aHigh) = words(a)
        val (bLow, bHigh) = words(b)
        val flag = if (overflow) { 1 } else { 0 }
        return muloti4Module(
            "",
            """
            (call $muloti4
                (i32.const $RES) (i64.const $aLow) (i64.const $aHigh) (i64.const $bLow) (i64.const $bHigh)
                (i32.const $OVERFLOW))
            (call $certoraAssert (i64.eq (i64.load (i32.const $RES)) (i64.const $low)))
            (call $certoraAssert (i64.eq (i64.load (i32.const ${RES + 8})) (i64.const $high)))
            (call $certoraAssert (i32.eq (i32.load (i32.const $OVERFLOW)) (i32.const $flag)))
            """
        )
    }

    @ParameterizedTest(name = "{0} * {1}")
    @MethodSource("muloti4Cases")
    fun `muloti4 matches the signed product`(a: BigInteger, b: BigInteger) {
        val product = a * b
        val (low, high) = words(product)
        val overflow = product < I128_MIN || product > I128_MAX
        assertTrue(verifyWasm(muloti4Asserting(a, b, low, high, overflow), "entry"))
    }

    /** The value the summary used to give: the high word of a negative product was rounded toward zero */
    @Test
    fun `muloti4 does not round the high word toward zero`() {
        val (low, high) = words(big(-15) + TWO_64)
        assertFalse(verifyWasm(muloti4Asserting(big(-5), big(3), low, high, overflow = false), "entry"))
    }

    /** For every negative i64 `a`, the i128 product `a * 3` is negative, does not overflow, and has low word `a * 3` */
    @Test
    fun `muloti4 of a negative and a positive constant is negative`() {
        val a = "\$a"
        val wat = muloti4Module(
            "(param $a i64)",
            """
            (call $certoraAssume (i64.lt_s (local.get $a) (i64.const 0)))
            (call $muloti4
                (i32.const $RES) (local.get $a) (i64.shr_s (local.get $a) (i64.const 63)) (i64.const 3) (i64.const 0)
                (i32.const $OVERFLOW))
            (call $certoraAssert (i64.eq (i64.load (i32.const $RES)) (i64.mul (local.get $a) (i64.const 3))))
            (call $certoraAssert (i64.lt_s (i64.load (i32.const ${RES + 8})) (i64.const 0)))
            (call $certoraAssert (i32.eqz (i32.load (i32.const $OVERFLOW))))
            """
        )
        assertTrue(verifyWasm(wat, "entry"))
    }

    /** For all i64s `a < 0` and `b > 0`, the i128 product `a * b` is negative and does not overflow */
    @Test
    fun `muloti4 of a negative and a positive is negative`() {
        val a = "\$a"
        val b = "\$b"
        val wat = muloti4Module(
            "(param $a i64) (param $b i64)",
            """
            (call $certoraAssume (i64.lt_s (local.get $a) (i64.const 0)))
            (call $certoraAssume (i64.gt_s (local.get $b) (i64.const 0)))
            (call $muloti4
                (i32.const $RES) (local.get $a) (i64.shr_s (local.get $a) (i64.const 63)) (local.get $b) (i64.const 0)
                (i32.const $OVERFLOW))
            (call $certoraAssert (i64.lt_s (i64.load (i32.const ${RES + 8})) (i64.const 0)))
            (call $certoraAssert (i32.eqz (i32.load (i32.const $OVERFLOW))))
            """
        )
        assertTrue(verifyWasm(wat, "entry"))
    }

    companion object {
        private val TWO_64 = BigInteger.ONE.shiftLeft(64)
        private val TWO_128 = BigInteger.ONE.shiftLeft(128)
        private val I128_MAX = BigInteger.ONE.shiftLeft(127) - BigInteger.ONE
        private val I128_MIN = BigInteger.ONE.shiftLeft(127).negate()

        /** Where the rules point `__muloti4`'s result and overflow flag */
        private const val RES = 1024
        private const val OVERFLOW = 1040

        /** The low and high 64-bit words of [v] wrapped to 128 bits, each as a two's complement i64 */
        private fun words(v: BigInteger): Pair<Long, Long> =
            v.mod(TWO_128).let { it.toLong() to it.shiftRight(64).toLong() }

        private fun big(v: Long) = BigInteger.valueOf(v)

        @JvmStatic
        fun muloti4Cases(): List<Arguments> = listOf(
            // Negative products with a nonzero low word: the high word used to be one too large
            big(-5) to big(3),
            big(5) to big(-3),
            big(-1) to big(1),
            (TWO_64.shiftLeft(36).negate() - big(12345)) to big(1_000_003),
            // Negative products with a zero low word, which the summary always got right
            TWO_64.negate() to big(3),
            I128_MIN.divide(big(2)) to big(2),
            // Non-negative products
            big(-5) to big(-3),
            big(0) to big(-7),
            // Products that overflow, which still store the low 128 bits
            I128_MIN to big(-1),
            (I128_MIN.divide(big(2)) - big(1)) to big(2),
            (I128_MAX.divide(big(2)) + big(1)) to big(2),
        ).map { (a, b) -> Arguments.of(a, b) }
    }
}
