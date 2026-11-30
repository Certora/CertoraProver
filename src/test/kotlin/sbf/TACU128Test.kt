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

package sbf

import config.Config
import config.ConfigScope
import cvlr.CvlrFunctions
import sbf.cfg.*
import sbf.tac.levelZeroOptimizations
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*
import org.junit.jupiter.params.*
import org.junit.jupiter.params.provider.*
import java.math.BigInteger

class TACU128Test {
    companion object {
        @JvmStatic
        fun lshrti3Cases(): List<Arguments> =
            listOf(0, 1, 63, 64, 65, 127).flatMap { shift ->
                listOf(true, false).map { sound -> Arguments.of(sound, shift) }
            }
    }

    /** 128-bits unsigned ceil division **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test1(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("test1") {
            bb(0) {
                r1 = r10
                BinOp.SUB(r1, 104)
                r2 = 3
                r3 = 0
                r4 = 2
                r5 = 0
                CvlrFunctions.CVT_u128_ceil_div()
                r2 = r1[0]
                r3 = r1[8]
                assert(CondOp.EQ(r2, 2UL))
                assert(CondOp.EQ(r3, 0UL))
                exit()
            }
        }


        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits unsigned floor division **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test2(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("test2") {
            bb(0) {
                r1 = r10
                BinOp.SUB(r1, 104)
                r2 = 3
                r3 = 0
                r4 = 2
                r5 = 0
                "__udivti3"()
                r2 = r1[0]
                r3 = r1[8]
                assert(CondOp.EQ(r2, 1UL))
                assert(CondOp.EQ(r3, 0UL))
                exit()
            }
        }


        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits less or equal **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test3(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("test3") {
            bb(0) {
                r0 = 42
                r1 = 10
                r2 = 0
                r3 = 20
                r4 = 0
                CvlrFunctions.CVT_u128_leq()
                r1 = r0[8]
                r0 = r0[0] // restore r0
                assert(CondOp.EQ(r1, 1UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }


        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits less or equal **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test4(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("test4") {
            bb(0) {
                r1 = 8
                "__rust_alloc"()
                r1 = r0
                r1[0] = 42
                r0 = r1[0]
                r1 = 10
                r2 = 1
                r3 = 20
                r4 = 0
                CvlrFunctions.CVT_u128_leq()
                r1 = r0[8]
                r0 = r0[0]
                assert(CondOp.EQ(r1, 0UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }


        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits less or equal: high(x)==0, high(y)!=0 → true **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 leq returns true when high(x) is zero and high(y) is non-zero`(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("u128 leq returns true when high(x) is zero and high(y) is non-zero") {
            bb(0) {
                r0 = 42
                r1 = 10
                r2 = 0
                r3 = 5
                r4 = 1
                CvlrFunctions.CVT_u128_leq()
                r1 = r0[8]
                r0 = r0[0]
                assert(CondOp.EQ(r1, 1UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }

        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits less or equal: both highs non-zero, x > y → false **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 leq returns false when both highs are non-zero and x is greater than y`(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("u128 leq returns false when both highs are non-zero and x is greater than y") {
            bb(0) {
                r0 = 42
                r1 = 5
                r2 = 1
                r3 = 20
                r4 = 0
                CvlrFunctions.CVT_u128_leq()
                r1 = r0[8]
                r0 = r0[0]
                assert(CondOp.EQ(r1, 0UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }

        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits less or equal: x == y → true **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 leq returns true when x equals y`(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("u128 leq returns true when x equals y") {
            bb(0) {
                r0 = 42
                r1 = 10
                r2 = 0
                r3 = 10
                r4 = 0
                CvlrFunctions.CVT_u128_leq()
                r1 = r0[8]
                r0 = r0[0]
                assert(CondOp.EQ(r1, 1UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }

        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits less than: 0 < 0 → false **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 lt returns false when x is zero`(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("u128 lt returns false when x is zero") {
            bb(0) {
                r0 = 42
                r1 = 0
                r2 = 0
                r3 = 0
                r4 = 0
                CvlrFunctions.CVT_u128_lt()
                r1 = r0[8]
                r0 = r0[0]
                assert(CondOp.EQ(r1, 0UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }

        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** 128-bits less than: low(x)=0 < low(y)=5, both highs zero → true **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 lt returns true when low is non-zero and high is zero`(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("u128 lt returns true when low is non-zero and high is zero") {
            bb(0) {
                r0 = 42
                r1 = 0
                r2 = 0
                r3 = 5
                r4 = 0
                CvlrFunctions.CVT_u128_lt()
                r1 = r0[8]
                r0 = r0[0]
                assert(CondOp.EQ(r1, 1UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }

        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /**
     * `x - y` and `x + y`, where the halves of `x` and `y` are the given registers, leaving the halves of the
     * result in `r6` and `r7`, and `u64::MAX` in `r8`.
     *
     * `u64::MAX` is built with `CVT_mask_64` rather than written as a constant, since a constant with its
     * top bit set is sign extended to 256 bits in "lazy masking" mode.
     **/
    private fun SbfTestDSL.BlockBuilderScope.wrappingOp(
        xLow: Any, xHigh: Any, yLow: Any, yHigh: Any, isSub: Boolean
    ) {
        r1 = -1
        "CVT_mask_64"()
        r8 = r0
        r1 = xLow
        r2 = xHigh
        r3 = yLow
        r4 = yHigh
        if (isSub) {
            CvlrFunctions.CVT_u128_wrapping_sub()
        } else {
            CvlrFunctions.CVT_u128_wrapping_add()
        }
        r6 = r0[8]
        r7 = r0[16]
    }

    private fun verifyU128(sound: Boolean, cfg: MutableSbfCFG, expected: Boolean = true) {
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            val tacProg = toTAC(cfg)
            println(dumpTAC(tacProg))
            Assertions.assertEquals(expected, verify(tacProg))
        }
    }

    /** 128-bits wrapping subtraction: `0 - 1` wraps around to 2^128-1 **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 wrapping sub underflows to u128 MAX`(sound: Boolean) {
        verifyU128(sound, SbfTestDSL.makeCFG("test") {
            bb(0) {
                wrappingOp(xLow = 0, xHigh = 0, yLow = 1, yHigh = 0, isSub = true)
                assert(CondOp.EQ(r6, r8))
                assert(CondOp.EQ(r7, r8))
                exit()
            }
        })
    }

    /** A wrong expectation is refuted, so the underflow above does not hold vacuously **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 wrapping sub underflow is not vacuous`(sound: Boolean) {
        verifyU128(sound, SbfTestDSL.makeCFG("test") {
            bb(0) {
                wrappingOp(xLow = 0, xHigh = 0, yLow = 1, yHigh = 0, isSub = true)
                assert(CondOp.EQ(r7, 12345UL))
                exit()
            }
        }, expected = false)
    }

    /** 128-bits wrapping addition: `u128::MAX + 1` wraps around to 0 **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 wrapping add overflows to zero`(sound: Boolean) {
        verifyU128(sound, SbfTestDSL.makeCFG("test") {
            bb(0) {
                wrappingOp(xLow = r8, xHigh = r8, yLow = 1, yHigh = 0, isSub = false)
                assert(CondOp.EQ(r6, 0UL))
                assert(CondOp.EQ(r7, 0UL))
                exit()
            }
        })
    }

    /** A wrong expectation is refuted, so the overflow above does not hold vacuously **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 wrapping add overflow is not vacuous`(sound: Boolean) {
        verifyU128(sound, SbfTestDSL.makeCFG("test") {
            bb(0) {
                wrappingOp(xLow = r8, xHigh = r8, yLow = 1, yHigh = 0, isSub = false)
                assert(CondOp.EQ(r7, 12345UL))
                exit()
            }
        }, expected = false)
    }

    /** 128-bits less than: high(x)=0 < high(y)=1 → true **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 lt returns true when low is zero and high is non-zero`(sound: Boolean) {
        val cfg = SbfTestDSL.makeCFG("u128 lt returns true when low is zero and high is non-zero") {
            bb(0) {
                r0 = 42
                r1 = 0
                r2 = 0
                r3 = 0
                r4 = 1
                CvlrFunctions.CVT_u128_lt ()
                r1 = r0[8]
                r0 = r0[0]
                assert(CondOp.EQ(r1, 1UL))
                assert(CondOp.EQ(r0, 42UL))
                exit()
            }
        }

        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            ConfigScope(SolanaConfig.UseTACMathInt, true).use {
                println("$cfg")
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /**
     * A 128-bit nondet called in a loop returns a fresh value in every iteration:
     * ```
     * for i in 0..2 { prev = cur; cur = low(nondet_u128()) }
     * assert(prev == cur)   <-- must fail
     * ```
     **/
    @ParameterizedTest
    @ValueSource(strings = [CvlrFunctions.CVT_nondet_u128, CvlrFunctions.CVT_nondet_i128])
    fun nondetInLoop(nondet: String) {
        val cfg = SbfTestDSL.makeCFG("nondetInLoop") {
            bb(1) {
                r6 = 0
                r7 = 0
                r8 = 0
                goto(2)
            }
            bb(2) {
                br(CondOp.LT(r6, 2), 3, 4)
            }
            bb(3) {
                r1 = r10
                BinOp.SUB(r1, 104)
                nondet()
                BinOp.MOV(r7, r8)
                r8 = r1[0]
                BinOp.ADD(r6, 1)
                goto(2)
            }
            bb(4) {
                assert(CondOp.EQ(r7, r8))
                exit()
            }
        }

        ConfigScope(SolanaConfig.UseTACSignedMath, true).use {
            ConfigScope(Config.LoopUnrollConstant, 2).use {
                println("$cfg")
                val tacProg = levelZeroOptimizations(toTAC(cfg), false)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(false, verify(tacProg))
            }
        }
    }

    /** `2^127 + 1`, whose top bit is what tells a logical right shift from an arithmetic one **/
    private val lshrti3Operand = BigInteger.ONE.shiftLeft(127) + BigInteger.ONE

    /**
     * Load the 64-bit [value] into `r0`.
     *
     * Goes through `CVT_mask_64` since a constant with its top bit set is sign extended to 256 bits in
     * "lazy masking" mode.
     **/
    private fun SbfTestDSL.BlockBuilderScope.loadU64(value: BigInteger) {
        r1 = value.toLong()
        "CVT_mask_64"()
    }

    /**
     * `__lshrti3` with [lshrti3Operand] shifted right by [shift], leaving the low and high 64 bits of the result in
     * `r6` and `r7`.
     **/
    private fun SbfTestDSL.BlockBuilderScope.lshrti3(shift: Int) {
        val mask64 = BigInteger.ONE.shiftLeft(64) - BigInteger.ONE
        loadU64(lshrti3Operand.shiftRight(64))
        r3 = r0
        loadU64(lshrti3Operand.and(mask64))
        r2 = r0
        r1 = r10
        BinOp.SUB(r1, 100)
        r4 = shift
        "__lshrti3"()
        r6 = r1[0]
        r7 = r1[8]
    }

    @ParameterizedTest
    @MethodSource("lshrti3Cases")
    fun `u128 logical shift right`(sound: Boolean, shift: Int) {
        val expected = lshrti3Operand.shiftRight(shift)
        val mask64 = BigInteger.ONE.shiftLeft(64) - BigInteger.ONE
        verifyU128(sound, SbfTestDSL.makeCFG("test") {
            bb(0) {
                lshrti3(shift)
                loadU64(expected.and(mask64))
                assert(CondOp.EQ(r6, r0))
                loadU64(expected.shiftRight(64))
                assert(CondOp.EQ(r7, r0))
                exit()
            }
        })
    }

    /** The high word an arithmetic shift would produce is refuted **/
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `u128 logical shift right does not sign extend`(sound: Boolean) {
        verifyU128(sound, SbfTestDSL.makeCFG("test") {
            bb(0) {
                lshrti3(1)
                loadU64(BigInteger("C000000000000000", 16))
                assert(CondOp.EQ(r7, r0))
                exit()
            }
        }, expected = false)
    }
}
