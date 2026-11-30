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
import config.ConfigScope.Companion.invoke
import sbf.cfg.*
import org.junit.jupiter.api.*
import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import sbf.tac.DEBUG_PTA_SPLIT_OR_MERGE
import sbf.testing.SbfTestDSL
import vc.data.CoreTACProgram
import vc.data.TACCmd

class TACSplitOrMergeCellsTest {

    /**
     * ```
     *   // Two narrow writes merged into a wider read
     *   *(u32 *)(r10 - 64) := 26
     *   *(u32 *)(r10 - 60) := -2147483648
     *   assert(*(u64 *)(r10 - 64) == -9223372036854775782)
     * ```
     */
    @Test
    fun test1() {
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.PTA).use {
            val r1 = Value.Reg(SbfRegister.R1)
            val r2 = Value.Reg(SbfRegister.R2)
            val r3 = Value.Reg(SbfRegister.R3)
            val r10 = Value.Reg(SbfRegister.R10)
            val cfg = MutableSbfCFG("test1")
            val b1 = cfg.getOrInsertBlock(Label.Address(1))
            cfg.setEntry(b1)
            cfg.setExit(b1)
            b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(64UL), true))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(60UL), true))
            b1.add(SbfInstruction.Mem(Deref(4, r1, 0), Value.Imm(26UL), false))
            b1.add(SbfInstruction.Mem(Deref(4, r2, 0), Value.Imm((-2147483648).toULong()), false))
            b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r3, true))
            b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm((-9223372036854775782).toULong()))))
            b1.add(SbfInstruction.Exit())

            println("$cfg")
            val tacProg = toTAC(cfg)
            println(dumpTAC(tacProg))
            Assertions.assertEquals(true, verify(tacProg))
        }
    }

    /**
     * ```
     *   // Two narrow writes merged into a wider read
     *   *(u32 *)(r10 - 64) := 26
     *   *(u32 *)(r10 - 60) := nondet()
     *   assert(*(u64 *)(r10 - 64) == 26)
     * ```
     */
    @Test
    fun test2() {
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.PTA).use {
            val r0 = Value.Reg(SbfRegister.R0)
            val r1 = Value.Reg(SbfRegister.R1)
            val r2 = Value.Reg(SbfRegister.R2)
            val r3 = Value.Reg(SbfRegister.R3)
            val r10 = Value.Reg(SbfRegister.R10)
            val cfg = MutableSbfCFG("test1")
            val b1 = cfg.getOrInsertBlock(Label.Address(1))
            cfg.setEntry(b1)
            cfg.setExit(b1)
            b1.add(SbfInstruction.Bin(BinOp.MOV, r1, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r1, Value.Imm(64UL), true))
            b1.add(SbfInstruction.Bin(BinOp.MOV, r2, r10, true))
            b1.add(SbfInstruction.Bin(BinOp.SUB, r2, Value.Imm(60UL), true))
            b1.add(SbfInstruction.Call("CVT_nondet_u32"))
            b1.add(SbfInstruction.Mem(Deref(4, r1, 0), Value.Imm(26UL), false))
            b1.add(SbfInstruction.Mem(Deref(4, r2, 0), r0, false))
            b1.add(SbfInstruction.Mem(Deref(8, r1, 0), r3, true))
            b1.add(SbfInstruction.Assert(Condition(CondOp.EQ, r3, Value.Imm(26UL))))
            b1.add(SbfInstruction.Exit())

            println("$cfg")
            val tacProg = toTAC(cfg)
            println(dumpTAC(tacProg))
            Assertions.assertEquals(false, verify(tacProg))
        }
    }

    private fun toTACWithPTA(cfg: MutableSbfCFG): CoreTACProgram =
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.PTA).use {
            cfg.lowerBranchesIntoAssume()
            cfg.normalize()
            cfg.verify(true)
            println("$cfg")
            toTAC(cfg).also { println(dumpTAC(it)) }
        }

    private fun verifyCFG(cfg: MutableSbfCFG): Boolean = verify(toTACWithPTA(cfg))

    private fun hasSplitOrMergeWarning(prog: CoreTACProgram): Boolean =
        prog.parallelLtacStream().anyMatch {
            (it.cmd as? TACCmd.Simple.AnnotationCmd)?.annot?.k == DEBUG_PTA_SPLIT_OR_MERGE
        }

    /**
     * The shape of reading back part of a `__multi3` result: a 4-byte load of the
     * low half of an 8-byte cell.
     * ```
     *   r0 := nondet()
     *   *(u64 *)(r10 - 64) := r0
     *   r2 := *(u32 *)(r10 - 64)
     *   assert(r2 == (r0 << 32) >> 32)
     * ```
     */
    @Test
    fun `narrow load of the low bytes of a wider unknown value`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u64"()
                r10[-64] = r0
                r2 = r10[-64, 4]
                r3 = r0
                BinOp.LSH(r3, 32)
                BinOp.RSH(r3, 32)
                assert(CondOp.EQ(r2, r3))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * A narrow load from the middle of a wider cell must read that cell, not an older narrow
     * store at the same offset that the wider store overwrote.
     * ```
     *   *(u32 *)(r10 - 60) := 7
     *   r0 := nondet()
     *   *(u64 *)(r10 - 64) := r0
     *   r2 := *(u32 *)(r10 - 60)
     *   assert(r2 == r0 >> 32)
     * ```
     */
    @Test
    fun `narrow load of the high bytes of a wider unknown value`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                r10[-60, 4] = 7
                "CVT_nondet_u64"()
                r10[-64] = r0
                r2 = r10[-60, 4]
                r3 = r0
                BinOp.RSH(r3, 32)
                assert(CondOp.EQ(r2, r3))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * The shape of reading a `u32` field of a struct that was built with 4-byte stores and
     * copied with `memcpy`: the compiler reads 8 bytes and keeps the low 4.
     * ```
     *   r6 := nondet_u32()
     *   r7 := nondet_u32()
     *   *(u32 *)(r10 - 128) := r6
     *   *(u32 *)(r10 - 124) := r7
     *   memcpy(r10 - 240, r10 - 128, 8)
     *   r2 := *(u64 *)(r10 - 240)
     *   assert((r2 << 32) >> 32 == r6)
     *   assert(r2 >> 32 == r7)
     * ```
     */
    @Test
    fun `wide load of narrow unknown values copied by memcpy`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u32"()
                r6 = r0
                "CVT_nondet_u32"()
                r7 = r0
                r10[-128, 4] = r6
                r10[-124, 4] = r7
                r1 = r10
                BinOp.SUB(r1, 240)
                r2 = r10
                BinOp.SUB(r2, 128)
                r3 = 8
                "sol_memcpy_"()
                r2 = r10[-240]
                r3 = r2
                BinOp.LSH(r3, 32)
                BinOp.RSH(r3, 32)
                assert(CondOp.EQ(r3, r6))
                r4 = r2
                BinOp.RSH(r4, 32)
                assert(CondOp.EQ(r4, r7))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * A load through a pointer that may address either of two stack slots, each holding a value
     * written with a different width.
     * ```
     *   r0 := nondet()
     *   *(u64 *)(r10 - 64) := r0
     *   *(u64 *)(r10 - 96) := r0
     *   r1 := (r4 == 0) ? r10 - 64 : r10 - 92
     *   r2 := *(u32 *)(r1 + 0)
     *   assert(r2 == (r4 == 0 ? (r0 << 32) >> 32 : r0 >> 32))
     * ```
     */
    @Test
    fun `narrow load through a pointer to one of two wider cells`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u64"()
                r10[-64] = r0
                r10[-96] = r0
                r1 = r10
                br(CondOp.EQ(r4, 0), 1, 2)
            }
            bb(1) {
                BinOp.SUB(r1, 64)
                r3 = r0
                BinOp.LSH(r3, 32)
                BinOp.RSH(r3, 32)
                goto(3)
            }
            bb(2) {
                BinOp.SUB(r1, 92)
                r3 = r0
                BinOp.RSH(r3, 32)
                goto(3)
            }
            bb(3) {
                r2 = r1[0, 4]
                assert(CondOp.EQ(r2, r3))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * The narrowest pieces taken from the top of a wider cell: shifts of 48 and 56 bits.
     * ```
     *   r0 := nondet()
     *   *(u64 *)(r10 - 64) := r0
     *   r2 := *(u16 *)(r10 - 58)
     *   assert(r2 == r0 >> 48)
     *   r4 := *(u8 *)(r10 - 57)
     *   assert(r4 == r0 >> 56)
     * ```
     */
    @Test
    fun `one and two byte loads of the top bytes of a wider unknown value`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u64"()
                r10[-64] = r0
                r2 = r10[-58, 2]
                r3 = r0
                BinOp.RSH(r3, 48)
                assert(CondOp.EQ(r2, r3))
                r4 = r10[-57, 1]
                r5 = r0
                BinOp.RSH(r5, 56)
                assert(CondOp.EQ(r4, r5))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * A merged read keeps the known low half exactly even though the high half is unknown.
     * ```
     *   *(u32 *)(r10 - 64) := 26
     *   *(u32 *)(r10 - 60) := nondet()
     *   r3 := *(u64 *)(r10 - 64)
     *   assert((r3 << 32) >> 32 == 26)
     * ```
     */
    @Test
    fun `wide load keeps the known low half of a merge`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u32"()
                r10[-64, 4] = 26
                r10[-60, 4] = r0
                r3 = r10[-64]
                BinOp.LSH(r3, 32)
                BinOp.RSH(r3, 32)
                assert(CondOp.EQ(r3, 26))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * A read that straddles two wider cells, taking only part of each, is not reconstructed, so a
     * wrong claim about it must not be provable.
     * ```
     *   *(u64 *)(r10 - 64) := nondet()
     *   *(u64 *)(r10 - 56) := nondet()
     *   r2 := *(u32 *)(r10 - 58)
     *   assert(r2 == *(u64 *)(r10 - 64) >> 48)
     * ```
     */
    @Test
    fun `narrow load straddling two wider cells is not reconstructed`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u64"()
                r6 = r0
                "CVT_nondet_u64"()
                r10[-64] = r6
                r10[-56] = r0
                r2 = r10[-58, 4]
                BinOp.RSH(r6, 48)
                assert(CondOp.EQ(r2, r6))
                exit()
            }
        }
        Assertions.assertEquals(false, verifyCFG(cfg))
    }

    /**
     * A load through a pointer that may address a cell of the same width or part of a wider cell.
     * ```
     *   *(u32 *)(r10 - 64) := nondet_u32()
     *   *(u64 *)(r10 - 96) := nondet()
     *   r1 := (r4 == 0) ? r10 - 64 : r10 - 92
     *   r2 := *(u32 *)(r1 + 0)
     *   assert(r2 == (r4 == 0 ? *(u32 *)(r10 - 64) : *(u64 *)(r10 - 96) >> 32))
     * ```
     */
    @Test
    fun `narrow load through a pointer to a same width cell or a wider cell`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u32"()
                r6 = r0
                "CVT_nondet_u64"()
                r10[-64, 4] = r6
                r10[-96] = r0
                r1 = r10
                br(CondOp.EQ(r4, 0), 1, 2)
            }
            bb(1) {
                BinOp.SUB(r1, 64)
                r3 = r6
                goto(3)
            }
            bb(2) {
                BinOp.SUB(r1, 92)
                r3 = r0
                BinOp.RSH(r3, 32)
                goto(3)
            }
            bb(3) {
                r2 = r1[0, 4]
                assert(CondOp.EQ(r2, r3))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * A wide load merged from pieces of mixed sizes at byte offsets 0, 4, and 6. The stores take
     * 64-bit registers, so each stack variable holds bits above the bytes that were stored.
     * ```
     *   r6, r7, r8 := nondet_u64()
     *   *(u32 *)(r10 - 64) := r6
     *   *(u16 *)(r10 - 60) := r7
     *   *(u16 *)(r10 - 58) := r8
     *   r2 := *(u64 *)(r10 - 64)
     *   assert(r2 == low32(r6) + (low16(r7) << 32) + (r8 << 48))
     * ```
     */
    @Test
    fun `wide load of narrow pieces of mixed sizes`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u64"()
                r6 = r0
                "CVT_nondet_u64"()
                r7 = r0
                "CVT_nondet_u64"()
                r8 = r0
                r10[-64, 4] = r6
                r10[-60, 2] = r7
                r10[-58, 2] = r8
                r2 = r10[-64]
                BinOp.LSH(r6, 32)
                BinOp.RSH(r6, 32)
                BinOp.LSH(r7, 48)
                BinOp.RSH(r7, 16)
                BinOp.LSH(r8, 48)
                BinOp.ADD(r6, r7)
                BinOp.ADD(r6, r8)
                assert(CondOp.EQ(r2, r6))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * A 4-byte load merged from 1- and 2-byte pieces at byte offsets 0, 1, and 2, from stores that take 64-bit registers.
     * ```
     *   r6, r7, r8 := nondet_u64()
     *   *(u8 *)(r10 - 72) := r6
     *   *(u8 *)(r10 - 71) := r7
     *   *(u16 *)(r10 - 70) := r8
     *   r2 := *(u32 *)(r10 - 72)
     *   assert(r2 == low8(r6) + (low8(r7) << 8) + (low16(r8) << 16))
     * ```
     */
    @Test
    fun `narrow load of one and two byte pieces`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u64"()
                r6 = r0
                "CVT_nondet_u64"()
                r7 = r0
                "CVT_nondet_u64"()
                r8 = r0
                r10[-72, 1] = r6
                r10[-71, 1] = r7
                r10[-70, 2] = r8
                r2 = r10[-72, 4]
                BinOp.LSH(r6, 56)
                BinOp.RSH(r6, 56)
                BinOp.LSH(r7, 56)
                BinOp.RSH(r7, 48)
                BinOp.LSH(r8, 48)
                BinOp.RSH(r8, 32)
                BinOp.ADD(r6, r7)
                BinOp.ADD(r6, r8)
                assert(CondOp.EQ(r2, r6))
                exit()
            }
        }
        Assertions.assertEquals(true, verifyCFG(cfg))
    }

    /**
     * A wide load over fields that overlap each other, because the two branches wrote the stack with different
     * layouts, is not reconstructed exactly: it reads an unconstrained value, so a claim about it is not provable.
     * ```
     *   if (*) { *(u32 *)(r10 - 64) := 0; *(u32 *)(r10 - 60) := 0 }
     *   else   { *(u16 *)(r10 - 64) := 0; *(u32 *)(r10 - 62) := 0; *(u16 *)(r10 - 58) := 0 }
     *   r2 := *(u64 *)(r10 - 64)
     *   assert(r2 == 0)
     * ```
     */
    @Test
    fun `wide load over overlapping fields is unconstrained`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                br(CondOp.EQ(r4, 0), 1, 2)
            }
            bb(1) {
                r10[-64, 4] = 0
                r10[-60, 4] = 0
                goto(3)
            }
            bb(2) {
                r10[-64, 2] = 0
                r10[-62, 4] = 0
                r10[-58, 2] = 0
                goto(3)
            }
            bb(3) {
                r2 = r10[-64]
                assert(CondOp.EQ(r2, 0))
                exit()
            }
        }
        val prog = toTACWithPTA(cfg)
        Assertions.assertTrue(hasSplitOrMergeWarning(prog))
        Assertions.assertEquals(false, verify(prog))
    }

    /**
     * A narrow read of a field that overlaps a field written on another path is not reconstructed. On the second path
     * the byte at `r10 - 62` is the low byte of `r7`, but the variable at `r10 - 64` holds all of `r6`, so reading byte 2
     * of that variable would prove a wrong claim.
     * ```
     *   if (*) { *(u32 *)(r10 - 64) := r6 }
     *   else   { *(u16 *)(r10 - 64) := r6; *(u32 *)(r10 - 62) := r7 }
     *   r2 := *(u8 *)(r10 - 62)
     *   assert(r2 == (r6 >> 16) & 0xff)
     * ```
     */
    @Test
    fun `split read after a join of different layouts is unconstrained`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "CVT_nondet_u64"()
                r6 = r0
                "CVT_nondet_u64"()
                r7 = r0
                br(CondOp.EQ(r4, 0), 1, 2)
            }
            bb(1) {
                r10[-64, 4] = r6
                goto(3)
            }
            bb(2) {
                r10[-64, 2] = r6
                r10[-62, 4] = r7
                goto(3)
            }
            bb(3) {
                r2 = r10[-62, 1]
                r3 = r6
                BinOp.LSH(r3, 40)
                BinOp.RSH(r3, 56)
                assert(CondOp.EQ(r2, r3))
                exit()
            }
        }
        val prog = toTACWithPTA(cfg)
        Assertions.assertTrue(hasSplitOrMergeWarning(prog))
        Assertions.assertEquals(false, verify(prog))
    }
}
