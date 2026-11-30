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
import sbf.callgraph.CVTCore
import sbf.callgraph.SolanaFunction
import sbf.cfg.*
import sbf.disassembler.SbfRegister
import sbf.disassembler.Label
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*
import org.junit.jupiter.params.*
import org.junit.jupiter.params.provider.*

class TACMemsetTest {

    private fun checkVerify(cfg: SbfCFG, expectedResult: Boolean) {
        val tacProg = toTAC(cfg)
        println( dumpTAC(tacProg))
        Assertions.assertEquals(expectedResult, verify(tacProg))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test01(sound: Boolean) {
        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            // zero memset on stack
            val cfg = SbfTestDSL.makeCFG("test1") {
                bb(0) {
                    r1 = r10
                    BinOp.SUB(r1, 200)
                    r2 = 0
                    r3 = 32
                    "sol_memset_"()
                    r3 = r1[0]
                    assert(CondOp.EQ(r3, 0))
                    r3 = r1[8]
                    assert(CondOp.EQ(r3, 0))
                    r3 = r1[16]
                    assert(CondOp.EQ(r3, 0))
                    r3 = r1[24]
                    assert(CondOp.EQ(r3, 0))
                    exit()
                }
            }
            cfg.normalize()
            cfg.verify(true)
            println( "$cfg")
            checkVerify(cfg, true)
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test02(sound: Boolean) {
        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            // zero memset on heap
            val cfg = SbfTestDSL.makeCFG("test2") {
                bb(0) {
                    r1 = 32
                    "__rust_alloc"()
                    r1 = r0
                    r2 = 0
                    r3 = 32
                    "sol_memset_"()
                    r3 = r1[0]
                    assert(CondOp.EQ(r3, 0))
                    r3 = r1[8]
                    assert(CondOp.EQ(r3, 0))
                    r3 = r1[16]
                    assert(CondOp.EQ(r3, 0))
                    r3 = r1[24]
                    assert(CondOp.EQ(r3, 0))
                    exit()
                }
            }
            cfg.normalize()
            cfg.verify(true)
            println("$cfg")
            ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 8).use {
                    checkVerify(cfg, expectedResult = true)
                }
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 64).use {
                    checkVerify(cfg, expectedResult = true)
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test03(sound: Boolean) {
        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            // non-zero memset on heap
            val cfg = SbfTestDSL.makeCFG("test3") {
                bb(0) {
                    r1 = 32
                    "__rust_alloc"()
                    r1 = r0
                    r2 = 5
                    r3 = 32
                    "sol_memset_"()
                    r3 = r1[0]
                    assert(CondOp.EQ(r3, 5))
                    r3 = r1[8]
                    assert(CondOp.EQ(r3, 5))
                    r3 = r1[16]
                    assert(CondOp.EQ(r3, 5))
                    r3 = r1[24]
                    assert(CondOp.EQ(r3, 5))
                    exit()
                }
            }
            cfg.normalize()
            cfg.verify(true)
            println("$cfg")
            ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 8).use {
                    checkVerify(cfg, expectedResult = false)
                }
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 64).use {
                    checkVerify(cfg, expectedResult = false)
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test04(sound: Boolean) {
        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            // non-zero memset on heap
            val cfg = SbfTestDSL.makeCFG("test4") {
                bb(0) {
                    r1 = 20
                    "__rust_alloc"()
                    r4 = r0
                    r1 = r0
                    BinOp.ADD(r1, 4)
                    r2 = 2
                    r3 = 16
                    "sol_memset_"()
                    r3 = r4[0]
                    assert(CondOp.EQ(r3, 2))
                    r3 = r4[8]
                    assert(CondOp.EQ(r3, 2))
                    exit()
                }
            }
            cfg.normalize()
            cfg.verify(true)
            println("$cfg")
            ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 8).use {
                    checkVerify(cfg, expectedResult = false)
                }
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 32).use {
                    checkVerify(cfg, expectedResult = false)
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test05(sound: Boolean) {
        ConfigScope(SolanaConfig.TACSoundSignedMath, sound).use {
            // non-zero memset on heap
            /*
            r1 = 8 //  allocate four u16   (4 * 2)
            "__rust_alloc"()
            r4 = r0
            r2 = 255 // each byte is set to 255 (all ones)
            r3 = 8
            "sol_memset_"()
            r3 = (*u16) r4  // we read two bytes
            assert(CondOp.EQ(r3, 255))  // the right value should be 65535 (all ones of u16)
            exit()
            }*/


            val r0 = Value.Reg(SbfRegister.R0)
            val r1 = Value.Reg(SbfRegister.R1)
            val r2 = Value.Reg(SbfRegister.R2)
            val r3 = Value.Reg(SbfRegister.R3)
            val r4 = Value.Reg(SbfRegister.R4)
            val cfg = MutableSbfCFG("test5")

            val l0 = Label.Address(1)
            val b0 = cfg.getOrInsertBlock(l0)
            cfg.setEntry(b0)

            b0.add(SbfInstruction.Bin(BinOp.MOV, r1, Value.Imm(8UL), true))
            b0.add(SbfInstruction.Call(name = "__rust_alloc"))
            b0.add(SbfInstruction.Bin(BinOp.MOV, r4, r0, true))
            b0.add(SbfInstruction.Bin(BinOp.MOV, r1, r0, true))

            b0.add(SbfInstruction.Bin(BinOp.MOV, r2, Value.Imm(255UL), true))
            b0.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(8UL), true))
            b0.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMSET))
            b0.add(SbfInstruction.Mem(Deref(2, r4, 0), r3, true))
            b0.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(255UL))))
            b0.add(SbfInstruction.Exit())

            cfg.normalize()
            cfg.verify(true)
            println("$cfg")
            ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 1).use {
                    checkVerify(cfg, expectedResult = false)
                }
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 16).use {
                    checkVerify(cfg, expectedResult = false)
                }
            }
        }
    }

    /** Zero memset on heap at the statically unknown offset `r6`, with length `16 - r6` **/
    private fun memsetAtUnknownOffsetCFG(checkedOffset: Short) = SbfTestDSL.makeCFG("memsetAtUnknownOffset") {
        bb(0) {
            r1 = 64
            "__rust_alloc"()
            r8 = r0
            "CVT_nondet_u64"()
            r6 = r0
            assume(CondOp.LE(r6, 8UL))
            r7 = 16
            BinOp.SUB(r7, r6)
            r1 = r8
            BinOp.ADD(r1, r6)
            r2 = 0
            r3 = r7
            "sol_memset_"()
            r3 = r8[checkedOffset]
            assert(CondOp.EQ(r3, 0))
            exit()
        }
    }

    @ParameterizedTest
    @EnumSource(MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun memsetAtUnknownOffset(memSplitter: MemorySplitter) {
        ConfigScope(SolanaConfig.MemorySplitter, memSplitter).extend(SolanaConfig.AddMemLayoutAssumptions, false).use {
            // bytes [8, 16) are always zeroed because the memset covers [r6, 16) with r6 <= 8
            checkVerify(memsetAtUnknownOffsetCFG(checkedOffset = 8), expectedResult = true)
            checkVerify(memsetAtUnknownOffsetCFG(checkedOffset = 16), expectedResult = false)
        }
    }

    /**
     * A word stored at `r8`, then a zero memset of `[r8 + r6, r8 + 16)` with `1 <= r6 <= 7`, which zeroes the word's
     * top bytes
     **/
    private fun memsetStraddlingAStoredWordCFG() = SbfTestDSL.makeCFG("memsetStraddlingAStoredWord") {
        bb(0) {
            r1 = 64
            "__rust_alloc"()
            r8 = r0
            r5 = -1L
            r8[0] = r5
            "CVT_nondet_u64"()
            r6 = r0
            assume(CondOp.GE(r6, 1UL))
            assume(CondOp.LE(r6, 7UL))
            r7 = 16
            BinOp.SUB(r7, r6)
            r1 = r8
            BinOp.ADD(r1, r6)
            r2 = 0
            r3 = r7
            "sol_memset_"()
            r3 = r8[0]
            assert(CondOp.EQ(r3, r5))
            exit()
        }
    }

    @ParameterizedTest
    @EnumSource(MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun memsetStraddlingAStoredWord(memSplitter: MemorySplitter) {
        ConfigScope(SolanaConfig.MemorySplitter, memSplitter)
            .extend(SolanaConfig.AddMemLayoutAssumptions, false)
            .extend(SolanaConfig.DefactoSemantics, false).use {
            checkVerify(memsetStraddlingAStoredWordCFG(), expectedResult = false)
        }
    }

    /** A word stored at `r8`, then a zero memset of `[r8 + 3, r8 + 16)`, which zeroes the word's top bytes **/
    private fun memsetAtKnownOffsetStraddlingAStoredWordCFG() =
        SbfTestDSL.makeCFG("memsetAtKnownOffsetStraddlingAStoredWord") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r8 = r0
                r5 = -1L
                r8[0] = r5
                r1 = r8
                BinOp.ADD(r1, 3)
                r2 = 0
                r3 = 13
                "sol_memset_"()
                r3 = r8[0]
                assert(CondOp.EQ(r3, r5))
                exit()
            }
        }

    @ParameterizedTest
    @EnumSource(MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun memsetAtKnownOffsetStraddlingAStoredWord(memSplitter: MemorySplitter) {
        ConfigScope(SolanaConfig.MemorySplitter, memSplitter)
            .extend(SolanaConfig.AddMemLayoutAssumptions, false)
            .extend(SolanaConfig.DefactoSemantics, false).use {
            checkVerify(memsetAtKnownOffsetStraddlingAStoredWordCFG(), expectedResult = false)
        }
    }

    /**
     * A byte stored at `r8 + 8`, then a zero memset of `[r8 + 9, r8 + 12)`, as when packing an `COption` tag.
     * The memset leaves the byte as it is.
     **/
    private fun memsetNextToAStoredByteCFG() = SbfTestDSL.makeCFG("memsetNextToAStoredByte") {
        bb(0) {
            r1 = 64
            "__rust_alloc"()
            r8 = r0
            "CVT_nondet_u64"()
            r5 = r0
            assume(CondOp.LE(r5, 255UL))
            r8[8, 1] = r5
            r1 = r8
            BinOp.ADD(r1, 9)
            r2 = 0
            r3 = 3
            "sol_memset_"()
            r3 = r8[8, 1]
            assert(CondOp.EQ(r3, r5))
            exit()
        }
    }

    @Test
    fun memsetNextToAStoredByte() {
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.PTA)
            .extend(SolanaConfig.AddMemLayoutAssumptions, false).use {
            checkVerify(memsetNextToAStoredByteCFG(), expectedResult = true)
        }
    }

    /** A word stored at `r8 + 8`, then a zero memset of `[r8, r8 + 12)`, which zeroes only the word's low bytes **/
    private fun memsetEndingInsideAStoredWordCFG() = SbfTestDSL.makeCFG("memsetEndingInsideAStoredWord") {
        bb(0) {
            r1 = 64
            "__rust_alloc"()
            r8 = r0
            r5 = -1L
            r8[8] = r5
            r1 = r8
            r2 = 0
            r3 = 12
            "sol_memset_"()
            r3 = r8[8]
            assert(CondOp.EQ(r3, 0))
            exit()
        }
    }

    @Test
    fun memsetEndingInsideAStoredWord() {
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.PTA)
            .extend(SolanaConfig.AddMemLayoutAssumptions, false).use {
            checkVerify(memsetEndingInsideAStoredWordCFG(), expectedResult = false)
        }
    }

    /**
     * Zero memset on heap over `[r6, 24)` with `r6 <= 8` statically unknown, followed by a load whose offset is one of
     * two values, so the pointer analysis summarizes the allocated node
     **/
    private fun memsetThenLoadAtJoinedOffsetCFG(firstOffset: ULong, secondOffset: ULong) =
        SbfTestDSL.makeCFG("memsetThenLoadAtJoinedOffset") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r8 = r0
                "CVT_nondet_u64"()
                r6 = r0
                assume(CondOp.LE(r6, 8UL))
                r7 = 24
                BinOp.SUB(r7, r6)
                r1 = r8
                BinOp.ADD(r1, r6)
                r2 = 0
                r3 = r7
                "sol_memset_"()
                "CVT_nondet_u64"()
                br(CondOp.EQ(r0, 0), 1, 2)
            }
            bb(1) {
                r9 = r8
                BinOp.ADD(r9, firstOffset)
                goto(3)
            }
            bb(2) {
                r9 = r8
                BinOp.ADD(r9, secondOffset)
                goto(3)
            }
            bb(3) {
                r3 = r9[0]
                assert(CondOp.EQ(r3, 0))
                exit()
            }
        }

    @ParameterizedTest
    @EnumSource(MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun memsetThenLoadAtJoinedOffset(memSplitter: MemorySplitter) {
        ConfigScope(SolanaConfig.MemorySplitter, memSplitter).extend(SolanaConfig.AddMemLayoutAssumptions, false).use {
            checkVerify(memsetThenLoadAtJoinedOffsetCFG(firstOffset = 8UL, secondOffset = 16UL), expectedResult = true)
            checkVerify(memsetThenLoadAtJoinedOffsetCFG(firstOffset = 8UL, secondOffset = 24UL), expectedResult = false)
        }
    }

    private enum class AccountMemsetLength {
        ConstantZero,
        ConstantOne,
        SymbolicZero,
        SymbolicNonZero,
    }

    /**
     * `sol_memset_` of one account, then `CVT_is_account_written` on that account.
     * A symbolic length is constrained only after the call, so the analysis cannot fold it to a constant.
     */
    private fun accountMemsetWriteCFG(length: AccountMemsetLength) = SbfTestDSL.makeCFG("accountMemsetWrite") {
        bb(0) {
            r1 = 1024
            CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
            r8 = r0
            when (length) {
                AccountMemsetLength.ConstantZero -> {
                    r3 = 0
                }
                AccountMemsetLength.ConstantOne -> {
                    r3 = 1
                }
                AccountMemsetLength.SymbolicZero,
                AccountMemsetLength.SymbolicNonZero -> {
                    "CVT_nondet_u64"()
                    r3 = r0
                }
            }
            r1 = r8
            r2 = 0
            "sol_memset_"()
            if (length == AccountMemsetLength.SymbolicZero) {
                assume(CondOp.EQ(r3, 0UL))
            }
            if (length == AccountMemsetLength.SymbolicNonZero) {
                assume(CondOp.NE(r3, 0UL))
            }
            r1 = r8
            CVTCore.IS_ACCOUNT_WRITTEN.function.name()
            when (length) {
                AccountMemsetLength.ConstantZero,
                AccountMemsetLength.SymbolicZero -> assert(CondOp.EQ(r0, 0UL))
                AccountMemsetLength.ConstantOne,
                AccountMemsetLength.SymbolicNonZero -> assert(CondOp.EQ(r0, 1UL))
            }
            exit()
        }
    }

    @ParameterizedTest
    @EnumSource(MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun memsetAccountWrite(memSplitter: MemorySplitter) {
        ConfigScope(SolanaConfig.MemorySplitter, memSplitter)
            .extend(SolanaConfig.AddMemLayoutAssumptions, false)
            .extend(SolanaConfig.TACAccountWrites, true)
            .use {
                checkVerify(accountMemsetWriteCFG(AccountMemsetLength.ConstantZero), expectedResult = true)
                checkVerify(accountMemsetWriteCFG(AccountMemsetLength.ConstantOne), expectedResult = true)
                checkVerify(accountMemsetWriteCFG(AccountMemsetLength.SymbolicZero), expectedResult = true)
                checkVerify(accountMemsetWriteCFG(AccountMemsetLength.SymbolicNonZero), expectedResult = true)
                // Length 1 is past the unfold limit, so the constant map-definition path must also record the write.
                ConfigScope(SolanaConfig.TACMaxUnfoldedMemset, 0).use {
                    checkVerify(accountMemsetWriteCFG(AccountMemsetLength.ConstantOne), expectedResult = true)
                }
            }
    }
}
