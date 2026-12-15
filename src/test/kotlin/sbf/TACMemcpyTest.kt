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
import sbf.disassembler.SbfRegister
import sbf.disassembler.Label
import sbf.domains.MemSummaryArgument
import sbf.domains.MemSummaryArgumentType
import sbf.domains.MemorySummary
import sbf.support.UnknownStackContentError
import org.junit.jupiter.api.*
import org.junit.jupiter.params.*
import org.junit.jupiter.params.provider.*
import sbf.SolanaConfig.ForgetOnUntrackedStackLoad
import sbf.testing.SbfTestDSL

class TACMemcpyTest {
    @Test
    fun test01() {
        // r1 and r2 point both to the stack
        /*
        r1 := r10
        r1 := r1 - 100
        r2 := r10
        r2 := r2 - 200

        *(u64 *) (r2 + 0) := 0
        *(u64 *) (r2 + 8) := 0
        *(u64 *) (r2 + 16) := 0
        *(u64 *) (r2 + 24) := 0
        r3 := 32
        call sol_memcpy_(r1,r2,r3)
        */

        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test1")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(100UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(200UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

        b1.add(SbfInstruction.Mem(Deref(8, r2, 0), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 8), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 16), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 24), Value.Imm(0UL), false))

        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 24), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }


    @Test
    fun test02() {
        // r1 and r2 point both to the stack
        /*
           r1 := r10
           r1 := r1 - 100
           r2 := r10
           r2 := r2 - 200

        *(u64 *) (r1 + 0) := 1
        *(u64 *) (r1 + 8) := 1
        *(u64 *) (r1 + 16) := 1
        *(u64 *) (r1 + 24) := 1
        *(u64 *) (r2 + 0) := 0
        *(u64 *) (r2 + 8) := 0
        *(u64 *) (r2 + 16) := 0
        *(u64 *) (r2 + 24) := 0
        r3 := 32
        call sol_memcpy_(r1,r2,r3)

        r3 := *(u64 *) (r1 + 0)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 8)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 16)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 24)
        assert(r3 == 0)
        */
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test2")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(100UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(200UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), Value.Imm(1UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), Value.Imm(1UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), Value.Imm(1UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 24), Value.Imm(1UL), false))

        b1.add(SbfInstruction.Mem(Deref(8, r2, 0), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 8), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 16), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 24), Value.Imm(0UL), false))

        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 24), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        println("$cfg")
        cfg.verify(true)

        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test03() {
        // memcpy from stack to heap
        /*
        r4 := r10
        r4 := r4 - 100
        r2 := r10
        r2 := r2 - 200

        r3 := 32
        r0 := alloc(r3)
        r1 := r0
        *(u64 *) (r4 + 0) := r1

        *(u64 *) (r2 + 0) := 0
        *(u64 *) (r2 + 8) := 0
        *(u64 *) (r2 + 16) := 0
        *(u64 *) (r2 + 24) := 0

        call sol_memcpy_(r1,r2,r3)

        r3 := *(u64 *) (r1 + 0)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 8)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 16)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 24)
        assert(r3 == 0)
        */

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r4 = Value.Reg(SbfRegister.R4)
        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test3")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)
        b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(100UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(200UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r0, true))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 0), r1, false))


        b1.add(SbfInstruction.Mem(Deref(8, r2, 0), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 8), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 16), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 24), Value.Imm(0UL), false))

        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 24), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * Writes four words on the stack and copies their 32 bytes into a fresh heap object, which is in `r1` when [tail]
     * adds the rest of the program. Returns the program's TAC.
     */
    private fun copyFourWordsToHeap(tail: (MutableSbfBasicBlock) -> Unit): vc.data.CoreTACProgram {
        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("copyFourWordsToHeap")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(200UL), true))
        for (i in 0 until 4) {
            b1.add(SbfInstruction.Mem(Deref(8, r2, (8 * i).toShort()), Value.Imm(i.toULong() + 1UL), false))
        }
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, Value.Imm(32UL), true))
        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r0, true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))
        tail(b1)
        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        return tacProg
    }

    @Test
    fun `memcpy from stack to heap keeps the written words`() {
        val r1 = Value.Reg(SbfRegister.R1)
        val r3 = Value.Reg(SbfRegister.R3)
        val tacProg = copyFourWordsToHeap { b ->
            for (i in 0 until 4) {
                b.add(SbfInstruction.Mem(Deref(8, r1, (8 * i).toShort()), r3, true))
                b.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(i.toULong() + 1UL))))
            }
        }
        Assertions.assertEquals(true, verify(tacProg))
    }

    /** The load at offset 3 covers bytes that the stack stores did not assign, so it is proved equal to neither. */
    @ParameterizedTest
    @ValueSource(longs = [0L, 1L])
    fun `a heap load over unwritten copied stack bytes is not proved equal to a stored value`(value: Long) {
        val r1 = Value.Reg(SbfRegister.R1)
        val r3 = Value.Reg(SbfRegister.R3)
        val tacProg = copyFourWordsToHeap { b ->
            b.add(SbfInstruction.Mem(Deref(8, r1, 3), r3, true))
            b.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(value.toULong()))))
        }
        Assertions.assertEquals(false, verify(tacProg))
    }

    /**
     * One branch stores a word at `r10 - 200` and the other at `r10 - 196`. The join keeps both overlapping cells, so
     * byte 4 of the copy lies inside the first cell and starts the second.
     */
    @Test
    fun `memcpy from stack to heap stores a byte that starts an overlapping cell`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r2 = r10
                BinOp.SUB(r2, 200)
                br(CondOp.EQ(r6, 0), 2, 3)
            }
            bb(2) {
                r2[0] = 0x1111
                goto(4)
            }
            bb(3) {
                r2[4] = 0x2222
                goto(4)
            }
            bb(4) {
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r3 = 16
                "sol_memcpy_"()
                br(CondOp.EQ(r6, 0), 5, 6)
            }
            bb(5) {
                r3 = r7[0]
                assert(CondOp.EQ(r3, 0x1111))
                exit()
            }
            bb(6) {
                r3 = r7[4]
                assert(CondOp.EQ(r3, 0x2222))
                exit()
            }
        }

        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * `r2` points to `r10 - 200`, which holds one word, or to `r10 - 100`, which holds two 4-byte values. Byte 4 of
     * the copy lies inside the word but starts the second 4-byte value, so the copy stores it.
     */
    @Test
    fun `memcpy from stack to heap stores a byte that starts a cell for one of two sources`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r2 = r10
                BinOp.SUB(r2, 200)
                r2[0] = 0x1111
                r2 = r10
                BinOp.SUB(r2, 100)
                r2[0, 4] = 0x22
                r2[4, 4] = 0x33
                br(CondOp.EQ(r6, 0), 2, 3)
            }
            bb(2) {
                r2 = r10
                BinOp.SUB(r2, 200)
                goto(4)
            }
            bb(3) {
                r2 = r10
                BinOp.SUB(r2, 100)
                goto(4)
            }
            bb(4) {
                r1 = 8
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r3 = 8
                "sol_memcpy_"()
                br(CondOp.EQ(r6, 0), 5, 6)
            }
            bb(5) {
                r3 = r7[0]
                assert(CondOp.EQ(r3, 0x1111))
                exit()
            }
            bb(6) {
                r3 = r7[0, 4]
                assert(CondOp.EQ(r3, 0x22))
                r3 = r7[4, 4]
                assert(CondOp.EQ(r3, 0x33))
                exit()
            }
        }

        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * Copies a heap object with words at offsets 0 and 8 to the stack, then copies the stack to two fresh heap
     * objects. Runs [tail] with the source object in `r6` and the copies in `r7` and `r8`, and returns its TAC.
     */
    private fun copyHeapThroughStack(tail: SbfTestDSL.BlockBuilderScope.() -> Unit): vc.data.CoreTACProgram {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r6[0] = 0x1111
                r6[8] = 0x2222
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()

                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()

                r1 = 16
                "__rust_alloc"()
                r8 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()

                tail()
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        return tacProg
    }

    /**
     * Reading byte 1 of the source object gives it a cell, and the copy into the stack takes that cell along, so the
     * copies out of the stack store byte 1.
     */
    @Test
    fun `memcpy from heap to stack to heap keeps a byte read from the source`() {
        val tacProg = copyHeapThroughStack {
            r4 = r6[1, 1]
            r5 = r7[1, 1]
            assert(CondOp.EQ(r4, r5))
        }
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * Byte 1 of the stack copy lies inside the cell of the word at offset 0, but the copy into the stack wrote the
     * stack variable of that byte with the source's byte 1, so both copies out of the stack store it.
     */
    @Test
    fun `memcpy from heap to stack to heap keeps a byte inside a cell`() {
        val tacProg = copyHeapThroughStack {
            r4 = r7[1, 1]
            r5 = r8[1, 1]
            assert(CondOp.EQ(r4, r5))
        }
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * The copy into the stack writes the variable of byte 1 with zero, and the word store at the same address then
     * overwrites that byte without assigning its variable. The copy out of the stack must not store the stale zero.
     */
    @ParameterizedTest
    @EnumSource(value = MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun `memcpy from stack to heap does not store a byte that a later word store overwrote`(splitter: MemorySplitter) {
        val cfg = storeAfterCopyIn(8, 0, 0x7fffffff) {
            r4 = r7[1, 1]
            assert(CondOp.EQ(r4, 0))
        }
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    /**
     * Byte 1 of `r10 - 200` is written by the heap-to-stack copy and propagated to `r10 - 300` by the stack-to-stack
     * copy, with no multi-byte store covering either slot, so both copies out of `r10 - 300` store it.
     */
    @Test
    fun `memcpy from heap to stack to stack to heap keeps a byte inside a cell`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r6[0] = 0x1111
                r6[8] = 0x2222
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                r1 = r10
                BinOp.SUB(r1, 300)
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 300)
                r3 = 16
                "sol_memcpy_"()
                r1 = 16
                "__rust_alloc"()
                r8 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 300)
                r3 = 16
                "sol_memcpy_"()
                r4 = r7[1, 1]
                r5 = r8[1, 1]
                assert(CondOp.EQ(r4, r5))
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * A stack-to-stack copy from a slot whose byte 1 went stale after a word store must not make the destination's
     * byte 1 appear current, even when the destination was also directly written by a heap-to-stack copy.
     */
    @Test
    fun `memcpy from stack to heap does not store a stale byte propagated through stack-to-stack memcpy`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 0
                r3 = 16
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 300)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                r2 = r10
                BinOp.SUB(r2, 200)
                r2[0] = 0x7fffffff
                r1 = r10
                BinOp.SUB(r1, 300)
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 300)
                r3 = 16
                "sol_memcpy_"()
                r4 = r7[1, 1]
                assert(CondOp.EQ(r4, 0))
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    /**
     * A stack-to-stack copy from a word-stored slot copies the source's unchanged interior byte variable. Storing it
     * on two copies out of the stack after different word stores would falsely prove those bytes equal.
     */
    @Test
    fun `memcpy from stack to heap does not reuse a frozen byte variable copied from a word-stored slot`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r2 = r10
                BinOp.SUB(r2, 200)
                r2[0] = 0x0000
                r1 = r10
                BinOp.SUB(r1, 300)
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 8
                "sol_memcpy_"()
                r1 = 8
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 300)
                r3 = 8
                "sol_memcpy_"()
                r2 = r10
                BinOp.SUB(r2, 200)
                r2[0] = 0xffff
                r1 = r10
                BinOp.SUB(r1, 300)
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 8
                "sol_memcpy_"()
                r1 = 8
                "__rust_alloc"()
                r8 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 300)
                r3 = 8
                "sol_memcpy_"()
                r4 = r7[1, 1]
                r5 = r8[1, 1]
                assert(CondOp.EQ(r4, r5))
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    /**
     * One branch copies a heap object into `r10 - 200` and the other stores a word there. After the join, byte 1 lies
     * inside the cell of that word, but on the first branch it still holds byte 1 of the heap object, and the copy out
     * of the stack keeps it.
     */
    @Test
    fun `memcpy from stack to heap keeps a copied byte inside a cell that a word store on another branch created`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r6[0] = 0x1111
                r6[8] = 0x2222
                br(CondOp.EQ(r9, 0), 2, 3)
            }
            bb(2) {
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                goto(4)
            }
            bb(3) {
                r2 = r10
                BinOp.SUB(r2, 200)
                r2[0] = 0x3333
                goto(4)
            }
            bb(4) {
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()
                br(CondOp.EQ(r9, 0), 5, 6)
            }
            bb(5) {
                r4 = r6[1, 1]
                r5 = r7[1, 1]
                assert(CondOp.EQ(r4, r5))
                exit()
            }
            bb(6) {
                exit()
            }
        }
        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * `r2` points to `r10 - 200` (where a word store overwrote byte 1 after a copy wrote 0 there) or to `r10 - 100`
     * (where byte 1 comes from a heap-to-stack copy). The copy out of the stack must not store 0 as byte 1 on the
     * `r10 - 200` branch.
     */
    @Test
    fun `memcpy from stack to heap with two sources does not store a byte that is stale in one source`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r8 = r0
                r1 = r0
                r2 = 0
                r3 = 16
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r8
                r3 = 16
                "sol_memcpy_"()
                r2 = r10
                BinOp.SUB(r2, 200)
                r2[0] = 0x7fffffff

                r1 = 16
                "__rust_alloc"()
                r9 = r0
                r9[0] = 0x1111
                r9[8] = 0x2222
                r1 = r10
                BinOp.SUB(r1, 100)
                r2 = r9
                r3 = 16
                "sol_memcpy_"()

                br(CondOp.EQ(r6, 0), 2, 3)
            }
            bb(2) {
                r2 = r10
                BinOp.SUB(r2, 200)
                goto(4)
            }
            bb(3) {
                r2 = r10
                BinOp.SUB(r2, 100)
                goto(4)
            }
            bb(4) {
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r3 = 16
                "sol_memcpy_"()
                br(CondOp.EQ(r6, 0), 5, 6)
            }
            bb(5) {
                r4 = r7[1, 1]
                assert(CondOp.EQ(r4, 0))
                exit()
            }
            bb(6) {
                exit()
            }
        }
        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    /**
     * Both stack slots hold 16 zero bytes copied from the heap. On the `r9 == 0` path `r2` points to `r10 - 200`,
     * otherwise to `r10 - 100`, and an 8-byte store through `r2` writes `0x7fffffff`. Both slots are then copied out,
     * to `r7` and `r8`.
     */
    private fun wordStoreAtTwoPossibleOffsets(check: SbfTestDSL.BlockBuilderScope.() -> Unit): SbfCFG {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 0
                r3 = 16
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                r1 = r10
                BinOp.SUB(r1, 100)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                br(CondOp.EQ(r9, 0), 2, 3)
            }
            bb(2) {
                r2 = r10
                BinOp.SUB(r2, 200)
                goto(4)
            }
            bb(3) {
                r2 = r10
                BinOp.SUB(r2, 100)
                goto(4)
            }
            bb(4) {
                r2[0] = 0x7fffffff
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()
                r1 = 16
                "__rust_alloc"()
                r8 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 100)
                r3 = 16
                "sol_memcpy_"()
                br(CondOp.EQ(r9, 0), 5, 6)
            }
            bb(5) {
                check()
                exit()
            }
            bb(6) {
                exit()
            }
        }
        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)
        return cfg
    }

    @ParameterizedTest
    @EnumSource(value = MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun `memcpy from stack to heap does not store a stale byte after a store with several possible offsets`(splitter: MemorySplitter) {
        val cfg = wordStoreAtTwoPossibleOffsets {
            r4 = r7[1, 1]
            assert(CondOp.EQ(r4, 0))
        }
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    @ParameterizedTest
    @EnumSource(value = MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun `a store with several possible offsets gives each interior byte its own value`(splitter: MemorySplitter) {
        val cfg = wordStoreAtTwoPossibleOffsets {
            r4 = r7[1, 1]
            r5 = r7[2, 1]
            assert(CondOp.EQ(r4, r5))
        }
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    @ParameterizedTest
    @EnumSource(value = MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun `a store with several possible offsets keeps the interior bytes of the slot it does not write`(splitter: MemorySplitter) {
        val cfg = wordStoreAtTwoPossibleOffsets {
            r4 = r8[1, 1]
            assert(CondOp.EQ(r4, 0))
        }
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * 40 zero bytes are copied from the heap to `r10 - 200`, the clock syscall [syscall] gets `r10 - 200` as its
     * argument, and the slot is copied out to `r7`. Asserts that byte 1 of the copy is 0.
     */
    private fun clockSyscallOnCopiedStackSlot(syscall: String): SbfCFG {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 40
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 0
                r3 = 40
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 40
                "sol_memcpy_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                syscall()
                r1 = 40
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 40
                "sol_memcpy_"()
                r4 = r7[1, 1]
                assert(CondOp.EQ(r4, 0))
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        return cfg
    }

    @ParameterizedTest
    @EnumSource(value = MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun `memcpy from stack to heap does not store a stale byte of a stack argument a summarized call wrote`(splitter: MemorySplitter) {
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(clockSyscallOnCopiedStackSlot("sol_get_clock_sysvar")) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    @ParameterizedTest
    @EnumSource(value = MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun `memcpy from stack to heap keeps the bytes of a stack argument that sol_set_clock_sysvar only read`(splitter: MemorySplitter) {
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(clockSyscallOnCopiedStackSlot("sol_set_clock_sysvar")) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * 16 zero bytes are copied from the heap to `r10 - 200`, a [width]-byte store writes [value] at `r10 - 200 + offset`,
     * and the slot is copied out to `r7`.
     */
    private fun storeAfterCopyIn(
        width: Int,
        offset: Short,
        value: Long,
        check: SbfTestDSL.BlockBuilderScope.() -> Unit
    ): SbfCFG {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 0
                r3 = 16
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                r2 = r10
                BinOp.SUB(r2, 200)
                r2[offset, width] = value
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()
                check()
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        return cfg
    }

    @ParameterizedTest
    @CsvSource(
        "PTA,2,1", "PTA,4,1", "PTA,4,3",
        "Scalar,2,1", "Scalar,4,1", "Scalar,4,3",
        "ScalarSingle,2,1", "ScalarSingle,4,1", "ScalarSingle,4,3",
    )
    fun `memcpy from stack to heap does not store a stale byte after a narrow store`(
        splitter: MemorySplitter,
        width: Int,
        interiorByte: Short
    ) {
        val value = (1L shl (width * 8 - 1)) - 1
        val cfg = storeAfterCopyIn(width, 0, value) {
            r4 = r7[interiorByte, 1]
            assert(CondOp.EQ(r4, 0))
        }
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    @ParameterizedTest
    @CsvSource("PTA,2", "PTA,4", "Scalar,2", "Scalar,4", "ScalarSingle,2", "ScalarSingle,4")
    fun `memcpy from stack to heap keeps the byte after a narrow store`(splitter: MemorySplitter, width: Int) {
        val value = (1L shl (width * 8 - 1)) - 1
        val cfg = storeAfterCopyIn(width, 0, value) {
            r4 = r7[width.toShort(), 1]
            assert(CondOp.EQ(r4, 0))
        }
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @ParameterizedTest
    @EnumSource(value = MemorySplitter::class, names = ["PTA", "Scalar", "ScalarSingle"])
    fun `memcpy from stack to heap keeps the neighbours of a one-byte store`(splitter: MemorySplitter) {
        val cfg = storeAfterCopyIn(1, 1, 0x55) {
            r3 = r7[0, 1]
            r4 = r7[1, 1]
            r5 = r7[2, 1]
            assert(CondOp.EQ(r3, 0))
            assert(CondOp.EQ(r4, 0x55))
            assert(CondOp.EQ(r5, 0))
        }
        val tacProg = ConfigScope(SolanaConfig.MemorySplitter, splitter).use { toTAC(cfg) }
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `default-summarized call with onlyReadsArgs keeps byte 0 and interior bytes of its stack argument`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = r0
                r2 = 0
                r3 = 16
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                r2 = r6
                r3 = 16
                "sol_memcpy_"()
                r1 = r10
                BinOp.SUB(r1, 200)
                "read_only_summary_fn"()
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r1 = r0
                r2 = r10
                BinOp.SUB(r2, 200)
                r3 = 16
                "sol_memcpy_"()
                r4 = r7[0, 1]
                assert(CondOp.EQ(r4, 0))
                r5 = r7[1, 1]
                assert(CondOp.EQ(r5, 0))
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        val summaryArgs = listOf(
            MemSummaryArgument(r = SbfRegister.R0, type = MemSummaryArgumentType.NUM),
            MemSummaryArgument(r = SbfRegister.R1, offset = 0, width = 8, type = MemSummaryArgumentType.NUM),
        )
        val readOnlyTac = toTAC(
            cfg,
            extraSummaries = mapOf("read_only_summary_fn" to MemorySummary(summaryArgs, onlyReadsArgs = true)),
        )
        Assertions.assertEquals(true, verify(readOnlyTac))

        val writableTac = toTAC(
            cfg,
            extraSummaries = mapOf("read_only_summary_fn" to MemorySummary(summaryArgs, onlyReadsArgs = false)),
        )
        Assertions.assertEquals(false, verify(writableTac))
    }

    @Test
    fun test04() {
        // memcpy from heap to stack
        /*
        r1 := r10
        r1 := r1 - 100
        r4 := r10
        r4 := r4 - 200

        r3 := 32
        r0 := alloc(r3)
        r2 := r0
        *(u64 *) (r4 + 0) := r2

        *(u64 *) (r2 + 0) := 0
        *(u64 *) (r2 + 8) := 0
        *(u64 *) (r2 + 16) := 0
        *(u64 *) (r2 + 24) := 0

        call sol_memcpy_(r1,r2,r3)

        r3 := *(u64 *) (r1 + 0)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 8)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 16)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 24)
        assert(r3 == 0)

        */

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r4 = Value.Reg(SbfRegister.R4)
        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test4")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(100UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(200UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r0, true))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 0), r2, false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 0), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 8), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 16), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 24), Value.Imm(0UL), false))

        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 24), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test05() {
        // memcpy from heap to heap
        /*
        r5 := r10
        r5 := r5 - 100
        r4 := r10
        r4 := r4 - 200

        r3 := 32
        r0 := alloc(r3)
        r2 := r0

        r0 := alloc(r3)
        r1 := r0

        *(u64 *) (r1 + 0) := 1
        *(u64 *) (r1 + 8) := 1
        *(u64 *) (r1 + 16) := 1
        *(u64 *) (r1 + 24) := 1

        *(u64 *) (r5 + 0) := r1
        *(u64 *) (r4 + 0) := r2

        *(u64 *) (r2 + 0) := 0
        *(u64 *) (r2 + 8) := 0
        *(u64 *) (r2 + 16) := 0
        *(u64 *) (r2 + 24) := 0

        call sol_memcpy_(r1,r2,r3)

        r3 := *(u64 *) (r1 + 0)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 8)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 16)
        assert(r3 == 0)
        r3 := *(u64 *) (r1 + 24)
        assert(r3 == 0)
        */

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r4 = Value.Reg(SbfRegister.R4)
        val r5 = Value.Reg(SbfRegister.R5)
        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test5")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)
        b1.add(SbfInstruction.Bin(BinOp.MOV, r5, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r5, Value.Imm(100UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(200UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r0, true))

        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r0, true))

        b1.add(SbfInstruction.Mem(Deref(8, r4, 0), r2, false))
        b1.add(SbfInstruction.Mem(Deref(8, r5, 0), r1, false))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), Value.Imm(1UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), Value.Imm(1UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), Value.Imm(1UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 24), Value.Imm(1UL), false))

        b1.add(SbfInstruction.Mem(Deref(8, r2, 0), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 8), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 16), Value.Imm(0UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r2, 24), Value.Imm(0UL), false))

        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 24), r3, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(0UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun test06(ptaMemSplitter: Boolean) {
        val memSplitter = if (ptaMemSplitter) { MemorySplitter.PTA } else { MemorySplitter.Scalar }
        val expected = if (ptaMemSplitter) { false } else { true /* unsound */ }
        ConfigScope(SolanaConfig.MemorySplitter, memSplitter).use {
            // memcpy from stack to heap with some overlap on the heap part
            /*
            r4 := r10
            r4 := r4 - 100
            r2 := r10
            r2 := r2 - 200

            r3 := 36
            r0 := alloc(r3)
            r1 := r0
            *(u64 *) (r1 + 0) := 5
            r1 := r1 + 4
            *(u64 *) (r4 + 0) := r1

            *(u64 *) (r2 + 0) := 0
            *(u64 *) (r2 + 8) := 0
            *(u64 *) (r2 + 16) := 0
            *(u64 *) (r2 + 24) := 0

            call sol_memcpy_(r1,r2,r3)
            r5 := *(u64 *) (r1 - 4)
            assert(r5 == 5); // this should NOT be proven because r1-4 is partially written by memcpy
                                // if (r1-4) would point to the stack then the pointer analysis would through an exception
                                // when accessing *(r1-4).
            */

            val r0 = Value.Reg(SbfRegister.R0)
            val r1 = Value.Reg(SbfRegister.R1)
            val r2 = Value.Reg(SbfRegister.R2)
            val r3 = Value.Reg(SbfRegister.R3)
            val r4 = Value.Reg(SbfRegister.R4)
            val r5 = Value.Reg(SbfRegister.R5)
            val r10 = Value.Reg(SbfRegister.R10)
            val cfg = MutableSbfCFG("test6")
            val b1 = cfg.getOrInsertBlock(Label.Address(1))
            cfg.setEntry(b1)
            b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(100UL), true))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(200UL), true))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(36UL), true))

            b1.add(SbfInstruction.Call(name = "__rust_alloc"))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r0, true))
            b1.add(SbfInstruction.Mem(Deref(8, r1, 0), Value.Imm(5UL), false))
            b1.add(SbfInstruction.Bin(BinOp.ADD, r1, Value.Imm(4UL), true))
            b1.add(SbfInstruction.Mem(Deref(8, r4, 0), r1, false))

            b1.add(SbfInstruction.Mem(Deref(8, r2, 0), Value.Imm(0UL), false))
            b1.add(SbfInstruction.Mem(Deref(8, r2, 8), Value.Imm(0UL), false))
            b1.add(SbfInstruction.Mem(Deref(8, r2, 16), Value.Imm(0UL), false))
            b1.add(SbfInstruction.Mem(Deref(8, r2, 24), Value.Imm(0UL), false))

            b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

            b1.add(SbfInstruction.Mem(Deref(8, r1, -4), r5, true))
            b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(5UL))))

            b1.add(SbfInstruction.Exit())
            cfg.normalize()
            cfg.verify(true)
            println("$cfg")
            val tacProg = toTAC(cfg)
            println(dumpTAC(tacProg))
            Assertions.assertEquals(expected, verify(tacProg))
        }
    }

    @Test
    fun test07() {
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.PTA).use {
            // memcpy from heap to stack with overlap on the stack
            /*
            r1 := r10
            r1 := r1 - 100
            r4 := r10
            r4 := r4 - 200

            *(u64 *) (r1 + 0) := 5
            r1:= r1 + 4

            r3 := 32
            r0 := alloc(r3)
            r2 := r0
            *(u64 *) (r4 + 0) := r2

            *(u64 *) (r2 + 0) := 0
            *(u64 *) (r2 + 8) := 0
            *(u64 *) (r2 + 16) := 0
            *(u64 *) (r2 + 24) := 0

            r5 := *(u64 *) (r1 - 4)
            assert(r5 == 5); // it should be proven

            call sol_memcpy_(r1,r2,r3)

            r5 := *(u64 *) (r1 - 4)
            assert(r5 == 5); // it should NOT be proven.
                                // The pointer analysis will complain that we read from some stack offset which becomes inaccessible.
            */

            val r0 = Value.Reg(SbfRegister.R0)
            val r1 = Value.Reg(SbfRegister.R1)
            val r2 = Value.Reg(SbfRegister.R2)
            val r3 = Value.Reg(SbfRegister.R3)
            val r4 = Value.Reg(SbfRegister.R4)
            val r5 = Value.Reg(SbfRegister.R5)

            val r10 = Value.Reg(SbfRegister.R10)
            val cfg = MutableSbfCFG("test7")
            val b1 = cfg.getOrInsertBlock(Label.Address(1))
            cfg.setEntry(b1)
            b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(100UL), true))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(200UL), true))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

            b1.add(SbfInstruction.Mem(Deref(8, r1, 0), Value.Imm(5UL), false))
            b1.add(SbfInstruction.Bin(BinOp.ADD, r1, Value.Imm(4UL), true))


            b1.add(SbfInstruction.Call(name = "__rust_alloc"))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r0, true))
            b1.add(SbfInstruction.Mem(Deref(8, r4, 0), r2, false))
            b1.add(SbfInstruction.Mem(Deref(8, r2, 0), Value.Imm(0UL), false))
            b1.add(SbfInstruction.Mem(Deref(8, r2, 8), Value.Imm(0UL), false))
            b1.add(SbfInstruction.Mem(Deref(8, r2, 16), Value.Imm(0UL), false))
            b1.add(SbfInstruction.Mem(Deref(8, r2, 24), Value.Imm(0UL), false))

            b1.add(SbfInstruction.Mem(Deref(8, r1, -4), r5, true))
            b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(5UL))))

            b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

            b1.add(SbfInstruction.Mem(Deref(8, r1, -4), r5, true))
            b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(5UL))))

            b1.add(SbfInstruction.Exit())
            cfg.normalize()
            cfg.verify(true)
            println("$cfg")
            expectException<UnknownStackContentError> {
                ConfigScope(ForgetOnUntrackedStackLoad, false).use {
                    toTAC(cfg)
                }
            }
        }
    }

    @Test
    fun test08() {
        // memcpy from summarized heap to stack
        /*

        r4 := r10
        r4 := r4 - 200
        r1 := 32
        r0 := alloc
        r2 := r0
        some operation that summarizes the points-to node pointed by r2
        *(u64 *) (r4 + 0) := r2

        *(u64 *) (r0 + 0) := 5
        *(u64 *) (r0 + 8) := 6
        *(u64 *) (r0 + 16) := 7
        *(u64 *) (r0 + 24) := 8

        r1 := r10
        r1 := r1 - 100
        r2 := r0
        call sol_memcpy_(r1,r2,r3)
        r5 := *(u64 *) (r1 + 0)
        assert(r5 == 6); // it should be proven.
            r5 := *(u64 *) (r1 + 8)
        assert(r5 == 6); // it should be proven.
            r5 := *(u64 *) (r1 + 16)
        assert(r5 == 7); // it should be proven.
        */

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r4 = Value.Reg(SbfRegister.R4)
        val r5 = Value.Reg(SbfRegister.R5)
        val r6 = Value.Reg(SbfRegister.R6)

        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test8")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)

        b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(200UL), true))


        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, Value.Imm(32UL), true))
        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r0, true))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 0), r2, false))

        /// This three instructions cause the summarization of the node pointed by r0
        b1.add(SbfInstruction.Havoc(r5))
        // r4 points somewhere inside the object allocated by alloc, but we don't know where
        b1.add(SbfInstruction.Bin(BinOp.ADD, r2, r5, true))
        // This will summarize the points-to node associated to the allocated object by alloc.
        b1.add(SbfInstruction.Mem(Deref(8, r2, 0), r6, true))


        b1.add(SbfInstruction.Mem(Deref(8, r0, 0), Value.Imm(5UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r0, 8), Value.Imm(6UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r0, 16), Value.Imm(7UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r0, 24), Value.Imm(8UL), false))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(100UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r0, true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(5UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(6UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(7UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        ConfigScope(SolanaConfig.OptimisticPTAOverlaps, true).use {
            val tacProg = toTAC(cfg)
            println( dumpTAC(tacProg))
            Assertions.assertEquals(true, verify(tacProg))
        }
    }

    @Test
    fun test09() {
        // memcpy from summarized heap to stack
        /*

        r4 := r10
        r4 := r4 - 200
        r1 := 32
        r0 := alloc
        r2 := r0
        some operation that summarizes the points-to node pointed by r2
        *(u64 *) (r4 + 0) := r2

        *(u64 *) (r0 + 0) := 5
        *(u64 *) (r0 + 8) := 6
        *(u64 *) (r0 + 16) := 7
        *(u64 *) (r0 + 24) := 8

        r1 := r10
        r1 := r1 - 100
        r2 := r0

        call sol_memcpy_(r1,r2,r3)
        r2:= r1
        r1 := r10
        r1 := r1 - 400
        call sol_memcpy_(r1,r2,r3)
        r5 := *(u64 *) (r1 + 0)
        assert(r5 == 5); // it should be proven.
            r5 := *(u64 *) (r1 + 8)
        assert(r5 == 6); // it should be proven.
            r5 := *(u64 *) (r1 + 16)
        assert(r5 == 7); // it should be proven.
        */

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r4 = Value.Reg(SbfRegister.R4)
        val r5 = Value.Reg(SbfRegister.R5)
        val r6 = Value.Reg(SbfRegister.R6)

        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test9")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)

        b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(200UL), true))


        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, Value.Imm(32UL), true))
        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r0, true))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 0), r2, false))

        /// This three instructions cause the summarization of the node pointed by r0
        b1.add(SbfInstruction.Havoc(r5))
        // r4 points somewhere inside the object allocated by alloc, but we don't know where
        b1.add(SbfInstruction.Bin(BinOp.ADD, r2, r5, true))
        // This will summarize the points-to node associated to the allocated object by alloc.
        b1.add(SbfInstruction.Mem(Deref(8, r2, 0), r6, true))


        b1.add(SbfInstruction.Mem(Deref(8, r0, 0), Value.Imm(5UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r0, 8), Value.Imm(6UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r0, 16), Value.Imm(7UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r0, 24), Value.Imm(8UL), false))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(32UL), true))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(100UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r0, true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r1, true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(400UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(5UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(6UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 16), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(7UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        ConfigScope(SolanaConfig.OptimisticPTAOverlaps, true).use {
            val tacProg = toTAC(cfg)
            println( dumpTAC(tacProg))
            Assertions.assertEquals(true, verify(tacProg))
        }
    }

    @Test
    fun test10() {
        /* This test case does mempcy from stack to EXACT heap, heap to stack, and stack to stack.

           a. Create something on the stack
           b. Memcpy (a) onto exact heap
           c. Memcpy (b) into stack
           d. Access ONE field in (c)  and memcpy ( c) onto stack
           e. Access ALL fields of (d) . They should be same as in (a)

           // (1) store on the stack
           r4 := r10
           r4 := r4 - 600
           *(u64 *) (r4 + 0) := 5
           *(u64 *) (r4 + 8) := 7

           // create exact heap
           r5 := r10
           r5 := r5 - 500
           r1 := 32
           r0 := alloc
           r1 := r0
           *(u64 *) (r5 + 0) := r1

           r2 := r10
           r2 := r2 - 600
           r3 := 16
           // (2) memcpy (1) to exact heap
           call sol_memcpy_(r1,r2,r3)

           r1 := r10
           r1 := r1 - 300
           r2 := *(u64 *) (r5 + 0)
           r3 := 16
           // (3) memcpy (2) to stack
           call sol_memcpy_(r1,r2,r3)
           r6 := *(u64 *) (r1 + 0) // access one field

           r2 := r1
           r1 := r10
           r1 := r1 - 200
           r3 := 16
           // (4) memcpy (3) to stack
           call sol_memcpy_(r1,r2,r3)

           r5 := *(u64 *) (r1 + 0)
           assert(r5 == 5); // it should be proven.
           r5 := *(u64 *) (r1 + 8)
           assert(r5 == 7); // it should be proven.

           */

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r4 = Value.Reg(SbfRegister.R4)
        val r5 = Value.Reg(SbfRegister.R5)
        val r6 = Value.Reg(SbfRegister.R6)

        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test10")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)

        b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(600UL), true))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 0), Value.Imm(5UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 8), Value.Imm(7UL), false))


        b1.add(SbfInstruction.Bin(BinOp.MOV, r5, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r5, Value.Imm(500UL), true))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, Value.Imm(32UL), true))
        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r0, true))
        b1.add(SbfInstruction.Mem(Deref(8, r5, 0), r1, false))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(600UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(16UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(300UL), true))
        b1.add(SbfInstruction.Mem(Deref(8, r5, 0), r2, true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(16UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))


        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r6, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r6, Value.Imm(5UL))))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r1, true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(200UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(16UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(5UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(7UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test11() {
        /* This test case does mempcy from stack to SUMMARIZED heap, heap to stack, and stack to stack.

           a. Create something on the stack
           b. Memcpy (a) onto summarized heap
           c. Memcpy (b) into stack
           d. Access ONE field in (c)  and memcpy ( c) onto stack
           e. Access ALL fields of (d) . They should be same as in (a)

           // (1) store on the stack
           r4 := r10
           r4 := r4 - 600
           *(u64 *) (r4 + 0) := 5
           *(u64 *) (r4 + 8) := 7

           // create summarized heap
           r5 := r10
           r5 := r5 - 500
           r1 := 32
           r0 := alloc
           r1 := r0
           // some operation that summarizes the points-to node pointed by r2
           *(u64 *) (r5 + 0) := r1

           r2 := r10
           r2 := r2 - 600
           r3 := 16
           // (2) memcpy (1) to summarized heap
           call sol_memcpy_(r1,r2,r3)

           r1 := r10
           r1 := r1 - 300
           r2 := *(u64 *) (r5 + 0)
           r3 := 16
           // (3) memcpy (2) to stack
           call sol_memcpy_(r1,r2,r3)
           r6 := *(u64 *) (r1 + 0) // access one field

           r2 := r1
           r1 := r10
           r1 := r1 - 200
           r3 := 16
           // (4) memcpy (3) to stack
           call sol_memcpy_(r1,r2,r3)

           r5 := *(u64 *) (r1 + 0)
           assert(r5 == 5); // it should be proven.
           r5 := *(u64 *) (r1 + 8)
           assert(r5 == 7); // it should be proven.

           */

        val r0 = Value.Reg(SbfRegister.R0)
        val r1 = Value.Reg(SbfRegister.R1)
        val r2 = Value.Reg(SbfRegister.R2)
        val r3 = Value.Reg(SbfRegister.R3)
        val r4 = Value.Reg(SbfRegister.R4)
        val r5 = Value.Reg(SbfRegister.R5)
        val r6 = Value.Reg(SbfRegister.R6)
        val r7 = Value.Reg(SbfRegister.R7)

        val r10 = Value.Reg(SbfRegister.R10)
        val cfg = MutableSbfCFG("test11")
        val b1 = cfg.getOrInsertBlock(Label.Address(1))
        cfg.setEntry(b1)

        b1.add(SbfInstruction.Bin(BinOp.MOV, r4, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r4, Value.Imm(600UL), true))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 0), Value.Imm(5UL), false))
        b1.add(SbfInstruction.Mem(Deref(8, r4, 8), Value.Imm(7UL), false))


        b1.add(SbfInstruction.Bin(BinOp.MOV, r5, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r5, Value.Imm(500UL), true))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, Value.Imm(32UL), true))
        b1.add(SbfInstruction.Call(name = "__rust_alloc"))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r0, true))
        b1.add(SbfInstruction.Mem(Deref(8, r5, 0), r1, false))

        /// This three instructions cause the summarization of the node pointed by r0
        b1.add(SbfInstruction.Havoc(r6))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r7, r1, true))
        // r4 points somewhere inside the object allocated by alloc, but we don't know where
        b1.add(SbfInstruction.Bin(BinOp.ADD, r7, r6, true))
        // This will summarize the points-to node associated to the allocated object by alloc.
        b1.add(SbfInstruction.Mem(Deref(8, r7, 0), r6, true))


        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(600UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(16UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(300UL), true))
        b1.add(SbfInstruction.Mem(Deref(8, r5, 0), r2, true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(16UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))


        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r6, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r6, Value.Imm(5UL))))

        b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r1, true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
        b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(200UL), true))
        b1.add(SbfInstruction.Bin(BinOp.MOV, r3, Value.Imm(16UL), true))
        b1.add(SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY))

        b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(5UL))))
        b1.add(SbfInstruction.Mem(Deref(8, r1, 8), r5, true))
        b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r5, Value.Imm(7UL))))

        b1.add(SbfInstruction.Exit())
        cfg.normalize()
        cfg.verify(true)
        println("$cfg")
        ConfigScope(SolanaConfig.OptimisticPTAOverlaps, true).use {
            val tacProg = toTAC(cfg)
            println( dumpTAC(tacProg))
            Assertions.assertEquals(true, verify(tacProg))
        }
    }

    /** `memcpy` where `src` and `dst` can be either of two stack offsets
     *  ```
     *  if (r4 == 0) {
     *    r1 := r10 - 500
     *    r2 := r10 - 100
     *  } else {
     *    r1 := r10 - 600
     *    r2 := r10 - 200
     *  }
     *
     *  *r2 := 42
     *  *(r2+8) := 42
     *  r3 := 16
     *
     *  memcpy(r1, r2, r3)
     *
     *  if (r4 == 0) {
     *    r1 := r10 - 500
     *  } else {
     *    r1 := r10 - 600
     *  }
     *  assert(*r1 == 42)
     *  assert(*(r1+8) == 42)
     *  ```
     * **/
    @Test
    fun test12() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r2 = r10
                r1 = r10
                br(CondOp.EQ(r4, 0), 2, 3)
            }
            bb(2) {
                BinOp.SUB(r2, 100)
                BinOp.SUB(r1, 500)
                goto(4)
            }
            bb(3) {
                BinOp.SUB(r2, 200)
                BinOp.SUB(r1, 600)
                goto (4)
            }
            bb(4) {
                r2[0] = 42
                r2[8] = 42
                r3 = 16
                "sol_memcpy_"()
                goto(5)
            }
            bb(5) {
                br(CondOp.EQ(r4, 0), 6, 7)
            }
            bb(6) {
                r3 = r10
                BinOp.SUB(r3, 500)
                goto(8)
            }
            bb(7) {
                r3 = r10
                BinOp.SUB(r3, 600)
                goto(8)
            }
            bb(8) {
                r4 = r3[0]
                assert(CondOp.EQ(r4, 42))
                r4 = r3[8]
                assert(CondOp.EQ(r4, 42))
                exit()
            }
        }

        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)

        ConfigScope(SolanaConfig.OptimisticPTAOverlaps, true).use {
            ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** `memcpy` from heap to two possible stack offsets
     *  ```
     *  r0 := malloc(16)
     *  r2 := r0
     *  if (r4 == 0) {
     *    r1 := r10 - 500
     *  } else {
     *    r1 := r10 - 600
     *  }
     *
     *  *r2 := 42
     *  *(r2+8) := 42
     *  r3 := 16
     *
     *  memcpy(r1, r2, r3)
     *
     *  if (r4 == 0) {
     *    r1 := r10 - 500
     *  } else {
     *    r1 := r10 - 600
     *  }
     *
     *  assert(*r1 == 42)
     *  assert(*(r1+8) == 42)
     *  ```
     * **/
    @Test
    fun test13() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(1) {
                r1 = 16
                "__rust_alloc" ()
                r2 = r0
                r1 = r10
                br(CondOp.EQ(r4, 0), 2, 3)
            }
            bb(2) {
                BinOp.SUB(r1, 500)
                goto(4)
            }
            bb(3) {
                BinOp.SUB(r1, 600)
                goto (4)
            }
            bb(4) {
                r2[0] = 42
                r2[8] = 42
                r3 = 16
                "sol_memcpy_"()
                goto(5)
            }
            bb(5) {
                br(CondOp.EQ(r4, 0), 6, 7)
            }
            bb(6) {
                r3 = r10
                BinOp.SUB(r3, 500)
                goto(8)
            }
            bb(7) {
                r3 = r10
                BinOp.SUB(r3, 600)
                goto(8)
            }
            bb(8) {
                r4 = r3[0]
                assert(CondOp.EQ(r4, 42))
                r4 = r3[8]
                assert(CondOp.EQ(r4, 42))
                assert(CondOp.EQ(r4, 42))
                exit()
            }
        }

        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)

        ConfigScope(SolanaConfig.OptimisticPTAOverlaps, true).use {
            ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(true, verify(tacProg))
            }
        }
    }

    /** Pretty similar to test13 but with an overlap **/
    @Test
    fun test14() {
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.PTA).use {
            val cfg = SbfTestDSL.makeCFG("test") {
                bb(1) {
                    r1 = 16
                    "__rust_alloc" ()
                    r2 = r0
                    r1 = r10
                    r1[-504] = 42  /// <--- should be havoc during memcpy
                    br(CondOp.EQ(r4, 0), 2, 3)
                }
                bb(2) {
                    BinOp.SUB(r1, 500)
                    goto(4)
                }
                bb(3) {
                    BinOp.SUB(r1, 600)
                    goto (4)
                }
                bb(4) {
                    r2[0] = 42
                    r2[8] = 42
                    r3 = 16
                    "sol_memcpy_"()
                    goto(5)
                }
                bb(5) {
                    br(CondOp.EQ(r4, 0), 6, 7)
                }
                bb(6) {
                    r3 = r10
                    BinOp.SUB(r3, 500)
                    goto(8)
                }
                bb(7) {
                    r3 = r10
                    BinOp.SUB(r3, 600)
                    goto(8)
                }
                bb(8) {
                    r4 = r3[0]
                    assert(CondOp.EQ(r4, 42))
                    r4 = r3[8]
                    assert(CondOp.EQ(r4, 42))
                    r4 = r10[-504] // <--- PTA ERROR
                    assert(CondOp.EQ(r4, 42))
                    exit()
                }
            }

            cfg.lowerBranchesIntoAssume()
            cfg.normalize()
            cfg.verify(true)

            ConfigScope(SolanaConfig.OptimisticPTAOverlaps, true).use {
                ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                    ConfigScope(ForgetOnUntrackedStackLoad, false).use {
                        expectException<UnknownStackContentError> {
                            toTAC(cfg)
                        }
                    }
                }
            }
        }
    }
}
