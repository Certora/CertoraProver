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

package smt.axiomgenerators.fullinstantiation

import evm.MAX_EVM_UINT256
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import smt.axiomgenerators.fullinstantiation.expnormalizer.ExpNormalizerIA
import smt.solverscript.LExpressionFactory
import smt.solverscript.SmtTheory
import smtlibutils.data.SatResult
import tac.Tag
import vc.data.LExpression
import java.math.BigInteger

/**
 * Checks the bitwise-xor axioms with z3, in both the LIA and the NIA encoding.
 * Each formula states the word range of its variables, as the type-bound axioms do in a real run.
 */
internal class BitwiseAxiomGeneratorTest {

    private fun setup(logic: String): MockLExpToSmtLib.TestSetup {
        val theory = SmtTheory.fromString(logic)
        return MockLExpToSmtLib.TestSetup(
            theory,
            { lxf: LExpressionFactory -> listOf(BitwiseAxiomGenerator(lxf, theory, null)) },
            { lxf: LExpressionFactory -> ExpNormalizerIA(lxf, theory) { false } },
        )
    }

    private fun check(logic: String, formula: LExpressionFactory.() -> List<LExpression>): SatResult =
        MockLExpToSmtLib.setupAndCheck(setup(logic), { lxf -> lxf.formula() }).satResult

    private fun LExpressionFactory.word(name: String) = const(name, Tag.Bit256, null)

    private fun LExpressionFactory.inRange(x: LExpression) = x.within(ZERO, twoTo(256))

    private fun LExpressionFactory.isEven(x: LExpression) = (x intMod litInt(2)) eq ZERO

    private fun LExpressionFactory.isOdd(x: LExpression) = (x intMod litInt(2)) eq litInt(1)

    private val one get() = BigInteger.ONE

    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorOneAddsOneToAnEvenWord(logic: String) {
        val res = check(logic) {
            val x = word("x")
            listOf(inRange(x), isEven(x), (x bitwiseXor litInt(one)) neq (x + 1))
        }
        assertEquals(SatResult.UNSAT, res)
    }

    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun oneXorAddsOneToAnEvenWord(logic: String) {
        val res = check(logic) {
            val x = word("x")
            listOf(inRange(x), isEven(x), (litInt(one) bitwiseXor x) neq (x + 1))
        }
        assertEquals(SatResult.UNSAT, res)
    }

    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorOneSubtractsOneFromAnOddWord(logic: String) {
        val res = check(logic) {
            val x = word("x")
            listOf(inRange(x), isOdd(x), (x bitwiseXor litInt(one)) neq (x - 1))
        }
        assertEquals(SatResult.UNSAT, res)
    }

    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun oneXorSubtractsOneFromAnOddWord(logic: String) {
        val res = check(logic) {
            val x = word("x")
            listOf(inRange(x), isOdd(x), (litInt(one) bitwiseXor x) neq (x - 1))
        }
        assertEquals(SatResult.UNSAT, res)
    }

    /** The two ends of the word range: 0 becomes 1, and the maximum word (odd) becomes the maximum minus one. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorOneAtTheEndsOfTheWordRange(logic: String) {
        val atZero = check(logic) {
            val x = word("x")
            listOf(x eq ZERO, (x bitwiseXor litInt(one)) neq litInt(1))
        }
        val atMax = check(logic) {
            val x = word("x")
            listOf(x eq MAX_UINT, (litInt(one) bitwiseXor x) neq litInt(MAX_EVM_UINT256 - one))
        }
        assertEquals(SatResult.UNSAT, atZero)
        assertEquals(SatResult.UNSAT, atMax)
    }

    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorOneIsAnInvolution(logic: String) {
        val res = check(logic) {
            val x = word("x")
            val y = word("y")
            listOf(inRange(x), inRange(y), y eq (x bitwiseXor litInt(one)), (y bitwiseXor litInt(one)) neq x)
        }
        assertEquals(SatResult.UNSAT, res)
    }

    /** An outcome byte `x < 256` stays a byte after its low bit is flipped. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorOneKeepsAByteInTheByteRange(logic: String) {
        val res = check(logic) {
            val x = word("x")
            listOf(x.within(ZERO, litInt(256)), ((x bitwiseXor litInt(one)) intGe litInt(256)))
        }
        assertEquals(SatResult.UNSAT, res)
    }

    /** Any power of two flips its own bit: here bit 8. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorWithAPowerOfTwoFlipsThatBit(logic: String) {
        val setBit = check(logic) {
            val x = word("x")
            listOf(x eq litInt(0x1ff), (x bitwiseXor litInt(256)) neq litInt(0xff))
        }
        val clearBit = check(logic) {
            val x = word("x")
            listOf(x eq litInt(0x2ff), (litInt(256) bitwiseXor x) neq litInt(0x3ff))
        }
        assertEquals(SatResult.UNSAT, setBit)
        assertEquals(SatResult.UNSAT, clearBit)
    }

    /** The top bit, where `2 * 2^255` is past the word range. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorWithTheTopBitFlipsIt(logic: String) {
        val top = BigInteger.TWO.pow(255)
        val setBit = check(logic) {
            val x = word("x")
            listOf(x eq litInt(top + BigInteger.valueOf(5)), (x bitwiseXor litInt(top)) neq litInt(5))
        }
        val clearBit = check(logic) {
            val x = word("x")
            listOf(x eq litInt(5), (litInt(top) bitwiseXor x) neq litInt(top + BigInteger.valueOf(5)))
        }
        assertEquals(SatResult.UNSAT, setBit)
        assertEquals(SatResult.UNSAT, clearBit)
    }

    /** Concrete values for the three interval shapes: low bits, high bits and a middle interval. Both operand orders. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorWithAnIntervalMaskIsPrecise(logic: String) {
        val x = BigInteger("123456789abcdef", 16)
        val masks = listOf(
            BigInteger("ff", 16),
            MAX_EVM_UINT256 - BigInteger("ff", 16),
            BigInteger("ff00", 16),
        )
        for (mask in masks) {
            val xMask = check(logic) {
                val v = word("x")
                listOf(v eq litInt(x), (v bitwiseXor litInt(mask)) neq litInt(x.xor(mask)))
            }
            val maskX = check(logic) {
                val v = word("x")
                listOf(v eq litInt(x), (litInt(mask) bitwiseXor v) neq litInt(x.xor(mask)))
            }
            assertEquals(SatResult.UNSAT, xMask, "x ^ 0x${mask.toString(16)}")
            assertEquals(SatResult.UNSAT, maskX, "0x${mask.toString(16)} ^ x")
        }
    }

    /** `x ^ 0xff` keeps the bytes above the low byte, for any word. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorWithLowOnesKeepsTheHighBits(logic: String) {
        val res = check(logic) {
            val x = word("x")
            val y = x bitwiseXor litInt(0xff)
            listOf(inRange(x), (y - (y intMod litInt(256))) neq (x - (x intMod litInt(256))))
        }
        assertEquals(SatResult.UNSAT, res)
    }

    /** `x ^ ~0xff` keeps the low byte, for any word. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorWithHighOnesKeepsTheLowBits(logic: String) {
        val res = check(logic) {
            val x = word("x")
            val y = x bitwiseXor litInt(MAX_EVM_UINT256 - BigInteger.valueOf(0xff))
            listOf(inRange(x), (y intMod litInt(256)) neq (x intMod litInt(256)))
        }
        assertEquals(SatResult.UNSAT, res)
    }

    /** `x ^ 0xff00` twice is `x`, for any word. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorWithAMiddleIntervalIsAnInvolution(logic: String) {
        val res = check(logic) {
            val x = word("x")
            val y = word("y")
            val mask = litInt(0xff00)
            listOf(inRange(x), inRange(y), y eq (x bitwiseXor mask), (y bitwiseXor mask) neq x)
        }
        assertEquals(SatResult.UNSAT, res)
    }

    /** The axiom does not over-constrain: the true values stay reachable for both parities. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorOneTrueValuesAreSatisfiable(logic: String) {
        val even = check(logic) {
            val x = word("x")
            listOf(inRange(x), isEven(x), (x bitwiseXor litInt(one)) eq (x + 1))
        }
        val odd = check(logic) {
            val x = word("x")
            listOf(inRange(x), isOdd(x), (litInt(one) bitwiseXor x) eq (x - 1))
        }
        assertEquals(SatResult.SAT, even)
        assertEquals(SatResult.SAT, odd)
    }

    /**
     * A value outside the word range gets no flip axiom. Without the range guard, `-1 ^ 1` would be forced to `-2`,
     * which contradicts the general xor bound `a ^ b >= 0` and would make the whole formula unsatisfiable.
     */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorOneOutsideTheWordRangeAddsNoContradiction(logic: String) {
        val res = check(logic) {
            val x = word("x")
            val y = word("y")
            listOf(x eq litInt(-1), y eq (x bitwiseXor litInt(one)))
        }
        assertEquals(SatResult.SAT, res)
    }

    /** A constant whose 1-bits form two intervals gets no precise axiom, so `2 ^ 5` is still not pinned to 7. */
    @ParameterizedTest
    @ValueSource(strings = ["QF_UFLIA", "QF_UFNIA"])
    fun xorWithTwoIntervalsStaysImprecise(logic: String) {
        val res = check(logic) {
            val x = word("x")
            listOf(x eq litInt(2), (x bitwiseXor litInt(5)) neq litInt(7))
        }
        assertEquals(SatResult.SAT, res)
    }
}
