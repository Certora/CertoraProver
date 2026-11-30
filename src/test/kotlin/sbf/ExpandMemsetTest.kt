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

import config.ConfigScope
import sbf.callgraph.SolanaFunction
import sbf.cfg.*
import sbf.disassembler.*
import sbf.domains.*
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*

private val globals = GlobalVariables(DefaultElfFileView)

/**
 * A `memset` of a non-zero byte must keep its value: `[2; 32]` written by `sol_memset_` reads back as four words
 * `0x0202020202020202`, so two such arrays with different bytes are different.
 */
class ExpandMemsetTest {
    private val rep1 = 0x0101010101010101L
    private val rep2 = 0x0202020202020202L

    private fun checkVerify(cfg: MutableSbfCFG, expectedResult: Boolean) {
        val memSummaries = MemorySummaries()
        SolanaFunction.addSummaries(memSummaries)
        expandMemset(cfg, globals, memSummaries)
        cfg.verify(true)
        println("$cfg")
        val tacProg = ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(expectedResult, verify(tacProg))
    }

    private fun checkVerifyOptimistic(cfg: MutableSbfCFG, expectedResult: Boolean) =
        ConfigScope(SolanaConfig.OptimisticMemset, true).use { checkVerify(cfg, expectedResult) }

    @Test
    fun stackNonZeroMemsetKeepsItsValue() {
        val cfg = SbfTestDSL.makeCFG("stack") {
            bb(0) {
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = 2
                r3 = 32
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r3 = r1[0]
                assert(CondOp.EQ(r3, rep2))
                r3 = r1[24]
                assert(CondOp.EQ(r3, rep2))
                exit()
            }
        }
        checkVerify(cfg, expectedResult = true)
    }

    /** By default a heap memset of a non-zero byte stays nondet. */
    @Test
    fun heapMemsetIsNotExpandedByDefault() {
        checkVerify(heapMemsetThen(len = 32) {
            r3 = r6[0]
            assert(CondOp.EQ(r3, rep2))
        }, expectedResult = false)
    }

    @Test
    fun heapNonZeroMemsetKeepsItsValue() {
        val cfg = SbfTestDSL.makeCFG("heap") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 1
                r3 = 32
                "sol_memset_"()
                r1 = r6
                BinOp.ADD(r1, 32)
                r2 = 2
                r3 = 32
                "sol_memset_"()
                r3 = r6[32]
                assert(CondOp.EQ(r3, rep2))
                r3 = r6[0]
                r4 = r6[32]
                assert(CondOp.NE(r3, r4))
                exit()
            }
        }
        checkVerifyOptimistic(cfg, expectedResult = true)
    }

    @Test
    fun tailBytesKeepTheirValue() {
        val cfg = SbfTestDSL.makeCFG("tail") {
            bb(0) {
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = 7
                r3 = 10
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r3 = r1[9, 1]
                assert(CondOp.EQ(r3, 7))
                exit()
            }
        }
        checkVerify(cfg, expectedResult = true)
    }

    /**
     * A non-stack memset whose length is not a multiple of the word size: the cells from which a whole word does not
     * fit stay nondet, so a word load at its last byte is proved neither the bare byte nor anything else.
     */
    @Test
    fun heapTailMayBeTheByte() {
        checkVerifyOptimistic(heapMemsetThen(len = 10) {
            r3 = r6[9]
            assert(CondOp.NE(r3, 2))
        }, expectedResult = false)
    }

    @Test
    fun heapTailMayBeAnotherValue() {
        checkVerifyOptimistic(heapMemsetThen(len = 10) {
            r3 = r6[9]
            assert(CondOp.EQ(r3, 2))
        }, expectedResult = false)
    }

    @Test
    fun heapWordsBeforeTheTailKeepTheirValue() {
        checkVerifyOptimistic(heapMemsetThen(len = 10) {
            r3 = r6[0]
            assert(CondOp.EQ(r3, rep2))
        }, expectedResult = true)
    }

    /** No word fits in a non-stack memset shorter than a word, so every byte of it stays nondet. */
    @Test
    fun heapShortMemsetMayBeTheByte() {
        checkVerifyOptimistic(heapMemsetThen(len = 4) {
            r3 = r6[3]
            assert(CondOp.NE(r3, 2))
        }, expectedResult = false)
    }

    @Test
    fun heapShortMemsetMayBeAnotherValue() {
        checkVerifyOptimistic(heapMemsetThen(len = 4) {
            r3 = r6[3]
            assert(CondOp.EQ(r3, 2))
        }, expectedResult = false)
    }

    /**
     * A byte store into a heap memset's aligned word havocs that word, even though `memcpy` then reads it byte by
     * byte, so the pointer analysis sees no word load of it.
     */
    @Test
    fun aByteStoreIntoAHeapMemsetWordHavocsIt() {
        checkVerifyOptimistic(heapMemsetThen(len = 32) {
            r6[1, 1] = 0
            r1 = r10
            BinOp.SUB(r1, 200)
            r2 = r6
            r3 = 32
            "sol_memcpy_"()
            r1 = r10
            BinOp.SUB(r1, 200)
            r3 = r1[0]
            assert(CondOp.EQ(r3, rep2))
        }, expectedResult = false)
    }

    /** Every offset from which a whole word fits in the region reads the word, not only the aligned ones. */
    @Test
    fun heapUnalignedWordsKeepTheirValue() {
        checkVerifyOptimistic(heapMemsetThen(len = 32) {
            r3 = r6[3]
            assert(CondOp.EQ(r3, rep2))
            r3 = r6[24]
            assert(CondOp.EQ(r3, rep2))
        }, expectedResult = true)
    }

    @Test
    fun heapWordPastTheEndMayBeAnotherValue() {
        checkVerifyOptimistic(heapMemsetThen(len = 32) {
            r3 = r6[25]
            assert(CondOp.EQ(r3, rep2))
        }, expectedResult = false)
    }

    /** A memset longer than [SolanaConfig.TACMaxUnfoldedMemset] is copied from a map, and keeps its words too. */
    @Test
    fun heapLongMemsetKeepsItsValue() {
        val cfg = heapMemsetThen(len = 32) {
            r3 = r6[13]
            assert(CondOp.EQ(r3, rep2))
            r3 = r6[0, 1]
            assert(CondOp.EQ(r3, 2))
        }
        ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 8).use { checkVerifyOptimistic(cfg, expectedResult = true) }
    }

    @Test
    fun heapLongMemsetWordPastTheEndMayBeAnotherValue() {
        val cfg = heapMemsetThen(len = 32) {
            r3 = r6[25]
            assert(CondOp.EQ(r3, rep2))
        }
        ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 8).use { checkVerifyOptimistic(cfg, expectedResult = false) }
    }

    /** `memset(r6, 2, r7)` with `8 <= r7 <= 40`: a word fits at `r6` whatever `r7` is, but not at `r6 + 1`. */
    private fun heapMemsetOfUnknownLengthThen(read: SbfTestDSL.BlockBuilderScope.() -> Unit) =
        SbfTestDSL.makeCFG("heapUnknownLength") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                "CVT_nondet_u64"()
                r7 = r0
                assume(CondOp.GE(r7, 8UL))
                assume(CondOp.LE(r7, 40UL))
                r1 = r6
                r2 = 2
                r3 = r7
                "sol_memset_"()
                read()
                exit()
            }
        }

    @Test
    fun heapMemsetOfUnknownLengthKeepsItsValue() {
        checkVerifyOptimistic(heapMemsetOfUnknownLengthThen {
            r3 = r6[0]
            assert(CondOp.EQ(r3, rep2))
            r3 = r6[0, 1]
            assert(CondOp.EQ(r3, 2))
        }, expectedResult = true)
    }

    @Test
    fun heapMemsetOfUnknownLengthMayEndBeforeAWord() {
        checkVerifyOptimistic(heapMemsetOfUnknownLengthThen {
            r3 = r6[1]
            assert(CondOp.EQ(r3, rep2))
        }, expectedResult = false)
    }

    @Test
    fun heapMemsetOfUnknownLengthIsNondetByDefault() {
        checkVerify(heapMemsetOfUnknownLengthThen {
            r3 = r6[0]
            assert(CondOp.EQ(r3, rep2))
        }, expectedResult = false)
    }

    /** Non-stack words follow [SolanaConfig.WordSize]: at 4, a 4-byte load at `+4` sees `0x02020202`. */
    @Test
    fun heapWordsFollowWordSize() {
        val cfg = heapMemsetThen(len = 32) {
            r3 = r6[4, 4]
            assert(CondOp.EQ(r3, 0x02020202))
        }
        ConfigScope(SolanaConfig.WordSize, 4).use { checkVerifyOptimistic(cfg, expectedResult = true) }
    }

    /**
     * A non-stack load narrower than the pinned word reads the low bytes of that word, which are the bytes the
     * machine reads: a `u8`, `u16`, and `u32` load of `[2; 32]` are `2`, `0x0202`, and `0x02020202`.
     */
    @Test
    fun narrowHeapReadsSeeTheirOwnBytes() {
        checkVerifyOptimistic(heapMemsetThen(len = 32) {
            r3 = r6[0, 1]
            assert(CondOp.EQ(r3, 2))
            r3 = r6[0, 2]
            assert(CondOp.EQ(r3, 0x0202))
            r3 = r6[0, 4]
            assert(CondOp.EQ(r3, 0x02020202))
        }, expectedResult = true)
    }

    /**
     * A second memset that starts off the grid of the first: the word the first pinned at `r6` straddles the
     * second's start, so it must not read back as the first byte repeated.
     */
    @Test
    fun aStraddledWordDoesNotKeepItsValue() {
        val cfg = SbfTestDSL.makeCFG("overlap") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 1
                r3 = 32
                "sol_memset_"()
                r1 = r6
                BinOp.ADD(r1, 1)
                r2 = 2
                r3 = 31
                "sol_memset_"()
                r3 = r6[0]
                assert(CondOp.EQ(r3, rep1))
                exit()
            }
        }
        checkVerifyOptimistic(cfg, expectedResult = false)
    }

    /**
     * A zero memset writes no word, so only the havoc of the cells below it stops the word the first memset pinned
     * at `r6`, which its bytes straddle, from surviving.
     */
    @Test
    fun aStraddledWordDoesNotSurviveAZeroMemset() {
        checkVerifyOptimistic(pinnedWordThenMemsetAt1(byte = 0, len = 31), expectedResult = false)
    }

    /** Likewise a memset shorter than a word, in which no word fits. */
    @Test
    fun aStraddledWordDoesNotSurviveAShortMemset() {
        checkVerifyOptimistic(pinnedWordThenMemsetAt1(byte = 2, len = 4), expectedResult = false)
    }

    private fun pinnedWordThenMemsetAt1(byte: Int, len: Int) =
        SbfTestDSL.makeCFG("straddle") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 1
                r3 = 32
                "sol_memset_"()
                r1 = r6
                BinOp.ADD(r1, 1)
                r2 = byte
                r3 = len
                "sol_memset_"()
                r3 = r6[0]
                assert(CondOp.EQ(r3, rep1))
                exit()
            }
        }

    private fun heapMemsetThen(len: Int, read: SbfTestDSL.BlockBuilderScope.() -> Unit) =
        SbfTestDSL.makeCFG("heap") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 2
                r3 = len
                "sol_memset_"()
                read()
                exit()
            }
        }

    /**
     * A 2-byte read of `[0xff; 8]`, written as one 8-byte word on the stack, is over-approximated: it is neither
     * proved to be `0xffff` nor proved to be anything else.
     */
    @Test
    fun narrowStackReadMayBeTheTrueValue() {
        checkVerify(narrowStackRead { assert(CondOp.NE(r3, 0xffff)) }, expectedResult = false)
    }

    @Test
    fun narrowStackReadMayBeAnotherValue() {
        checkVerify(narrowStackRead { assert(CondOp.EQ(r3, 0xffff)) }, expectedResult = false)
    }

    private fun narrowStackRead(check: SbfTestDSL.BlockBuilderScope.() -> Unit) =
        SbfTestDSL.makeCFG("narrow") {
            bb(0) {
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = 0xff
                r3 = 8
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r3 = r1[0, 2]
                check()
                exit()
            }
        }
}
