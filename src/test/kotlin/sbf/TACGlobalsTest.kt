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
import sbf.callgraph.CVTFunction
import sbf.callgraph.MutableSbfCallGraph
import sbf.cfg.*
import sbf.disassembler.*
import sbf.domains.MemorySummaries
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

private const val TABLE = 369784L
private val TABLE_CONTENT = listOf(2L, 10L)
private const val BYTE_TABLE = 369800L
private val BYTE_TABLE_CONTENT = listOf(3, 2, 1, 1, 1, 2, 3, 1)
/** Placed right after [BYTE_TABLE]. Each of its bytes is in the range of the [BYTE_TABLE] values **/
private const val WRITABLE_GLOBAL = 369808L
private const val WRITABLE_GLOBAL_CONTENT = 0x0202020202020202L

/** Two bytes of 0xAB, eight bytes apart, so a joined load of either address is one constant. */
private const val PAIR = 370000L
private val PAIR_BYTES = List(9) { i -> if (i == 0 || i == 8) 0xAB else 0 }

/** A 2-byte value whose high bit is set, so a sign-extending load would yield -1. */
private const val NARROW = 371000L
private val NARROW_BYTES = listOf(0xFF, 0xFF)

/** Same first byte as [PAIR], at a different global, so a join drops the symbol. */
private const val OTHER = 372000L
private val OTHER_BYTES = listOf(0xAB)

/** The initial content of the ELF data, one byte per address **/
private val ELF_BYTES: Map<Long, Int> =
    TABLE_CONTENT.flatMapIndexed { i, word -> littleEndianBytes(TABLE + 8 * i, word) }.toMap() +
    BYTE_TABLE_CONTENT.mapIndexed { i, byte -> BYTE_TABLE + i to byte } +
    littleEndianBytes(WRITABLE_GLOBAL, WRITABLE_GLOBAL_CONTENT) +
    PAIR_BYTES.mapIndexed { i, byte -> PAIR + i to byte } +
    NARROW_BYTES.mapIndexed { i, byte -> NARROW + i to byte } +
    OTHER_BYTES.mapIndexed { i, byte -> OTHER + i to byte }

private fun littleEndianBytes(address: Long, word: Long) =
    (0 until 8).map { i -> address + i to ((word ushr (8 * i)) and 0xFF).toInt() }

class TACGlobalsTest {
    /** Mock for the tests **/
    private object MockedElfFileView: IElfFileView {
        override fun isLittleEndian() = true
        override fun sbpfVersion() = SbpfVersion.SBF
        override fun useDynamicFrames() = false
        override fun isGlobalVariable(address: ElfAddress) =
            isReadOnlyGlobalVariable(address) || address in WRITABLE_GLOBAL until WRITABLE_GLOBAL + 8
        override fun isReadOnlyGlobalVariable(address: ElfAddress) =
            address in TABLE until WRITABLE_GLOBAL ||
                address in PAIR until PAIR + PAIR_BYTES.size ||
                address in NARROW until NARROW + NARROW_BYTES.size ||
                address in OTHER until OTHER + OTHER_BYTES.size

        override fun getAsConstantString(address: ElfAddress, size: Long) =
            (address until address + size).map { Char(ELF_BYTES.getValue(it)) }.joinToString("")

        override fun getAsConstantNum(address: ElfAddress, size: Long): Long? {
            if (size != 1L && size != 2L && size != 4L && size != 8L) {
                return null
            }
            return (0 until size.toInt()).sumOf { i ->
                ELF_BYTES.getValue(address + i).toLong() shl (8 * i)
            }
        }
    }

    private fun verify(cfg: SbfCFG, expectedResult: Boolean) {
        println("$cfg")
        val globals = GlobalVariables(MockedElfFileView, listOf(
            SbfGlobalVariable("table", TABLE, 16L),
            SbfGlobalVariable("byte_table", BYTE_TABLE, BYTE_TABLE_CONTENT.size.toLong()),
            SbfGlobalVariable("writable", WRITABLE_GLOBAL, 8L),
            SbfGlobalVariable("pair", PAIR, PAIR_BYTES.size.toLong()),
            SbfGlobalVariable("narrow", NARROW, NARROW_BYTES.size.toLong()),
            SbfGlobalVariable("other", OTHER, OTHER_BYTES.size.toLong())
        ))
        val memSummaries = MemorySummaries()
        CVTFunction.addSummaries(memSummaries)
        val prog = MutableSbfCallGraph(listOf(cfg), setOf(cfg.getName()), globals)
        val tacProg = toTACWithGlobalInference(prog, memSummaries)
        Assertions.assertEquals(expectedResult, verify(tacProg))
    }

    private val cfg1 = SbfTestDSL.makeCFG("test1") {
        bb(0) {
            r2 = TABLE
            r3 = r2[8]
            r4 = r2[0]
            r1 = r3
            BinOp.MUL(r1, r4)
            assert(CondOp.EQ(r1, 20))
            exit()
        }
    }

    @Test
    fun `load from a read-only global is replaced with constant`() {
        verify(cfg1, true)
    }

    private val cfg2 = SbfTestDSL.makeCFG("test2") {
        bb(0) {
            r2 = TABLE
            BinOp.ADD(r2, 8)
            r3 = r2[0]
            assert(CondOp.EQ(r3, 10))
            exit()
        }
    }

    @Test
    fun `load from a read-only global uses the pointer's address`() {
        verify(cfg2, true)
    }

    private val cfg3 = SbfTestDSL.makeCFG("test3") {
        bb(0) {
            "CVT_nondet_u64"()
            BinOp.AND(r0, 8)
            r2 = TABLE
            BinOp.ADD(r2, r0)
            r3 = r2[0]
            assert(CondOp.EQ(r3, 2))
            exit()
        }
    }

    @Test
    fun `load from a read-only global at an unknown address is not replaced with constant`() {
        verify(cfg3, false)
    }

    private val cfg3b = SbfTestDSL.makeCFG("test3b") {
        bb(0) {
            "CVT_nondet_u64"()
            BinOp.AND(r0, 8)
            r2 = TABLE
            BinOp.ADD(r2, r0)
            r3 = r2[0]
            r4 = r3
            assert(CondOp.GE(r4, 2))
            assert(CondOp.LE(r4, 10))
            assert(CondOp.NE(r4, 3))
            exit()
        }
    }

    @Test
    fun `load from a read-only global at an unknown address is one of the constants at its addresses`() {
        verify(cfg3b, true)
    }

    /** Read `byte_table[r0]` and copy it, so that the read itself is not used in a condition **/
    private fun readByteTableAtUnknownIndex(name: String, indexBound: Long?) = SbfTestDSL.makeCFG(name) {
        bb(0) {
            "CVT_nondet_u64"()
            if (indexBound != null) {
                assume(CondOp.LT(r0, indexBound))
            }
            r2 = BYTE_TABLE
            BinOp.ADD(r2, r0)
            r3 = r2[0, 1]
            r4 = r3
            assert(CondOp.GE(r4, 1))
            assert(CondOp.LE(r4, 3))
            exit()
        }
    }

    @Test
    fun `read-only global read at an unknown index is initialized`() {
        verify(readByteTableAtUnknownIndex("test4", BYTE_TABLE_CONTENT.size.toLong()), true)
    }

    @Test
    fun `read past the end of an initialized read-only global is not constrained`() {
        verify(readByteTableAtUnknownIndex("test5", null), false)
    }

    @Test
    fun `read-only global is not initialized with the writable global after it`() {
        verify(readByteTableAtUnknownIndex("test5b", 2L * BYTE_TABLE_CONTENT.size), false)
    }

    private val cfg6 = SbfTestDSL.makeCFG("test6") {
        bb(0) {
            r1 = WRITABLE_GLOBAL
            r2 = r1[0]
            assert(CondOp.EQ(r2, WRITABLE_GLOBAL_CONTENT))
            exit()
        }
    }

    @Test
    fun `writable global read at a single offset is not initialized`() {
        verify(cfg6, false)
    }

    private val cfgJoinedByte = SbfTestDSL.makeCFG("joinedByte") {
        bb(0) {
            "CVT_nondet_u64"()
            br(CondOp.EQ(r0, 0), 1, 2)
        }
        bb(1) {
            r2 = PAIR
            goto(3)
        }
        bb(2) {
            r2 = PAIR
            BinOp.ADD(r2, 8)
            goto(3)
        }
        bb(3) {
            r3 = r2[0, 1]
            assert(CondOp.EQ(r3, 0xAB))
            exit()
        }
    }

    @Test
    fun `joined constant offsets of one read-only global fold to the shared byte`() {
        // The load is after the branch, so its address is the set {PAIR, PAIR + 8}. Both bytes are 0xAB.
        // The cap is below that span, so the byte map is not initialized and the proof is the joined constant.
        ConfigScope(SolanaConfig.TACMaxGlobalInit, 8).use {
            verify(cfgJoinedByte, true)
        }
    }

    private val cfgJoinedGlobals = SbfTestDSL.makeCFG("joinedGlobals") {
        bb(0) {
            "CVT_nondet_u64"()
            br(CondOp.EQ(r0, 0), 1, 2)
        }
        bb(1) {
            r2 = PAIR
            // The dereference records that r2 points at PAIR. The loaded byte is unused.
            r4 = r2[0, 1]
            goto(3)
        }
        bb(2) {
            r2 = OTHER
            r4 = r2[0, 1]
            goto(3)
        }
        bb(3) {
            r3 = r2[0, 1]
            assert(CondOp.EQ(r3, 0xAB))
            exit()
        }
    }

    @Test
    fun `joined read-only globals with the same byte fold without a shared symbol`() {
        // The load after the join has no symbol: the two globals differ. PTA rejects that pointer.
        // The cap is 0, so the byte map is not initialized and the scalar splitter's folded constant proves the assert.
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.Scalar)
            .extend(SolanaConfig.TACMaxGlobalInit, 0)
            .use {
                verify(cfgJoinedGlobals, true)
            }
    }

    private val cfgNarrow = SbfTestDSL.makeCFG("narrow") {
        bb(0) {
            r2 = NARROW
            r3 = r2[0, 2]
            assert(CondOp.EQ(r3, 0xFFFF))
            exit()
        }
    }

    @Test
    fun `narrow read-only load is zero extended`() {
        // The cap is below the load, so the byte map is not initialized and the proof is the folded constant.
        ConfigScope(SolanaConfig.TACMaxGlobalInit, 1).use {
            verify(cfgNarrow, true)
        }
    }
}
