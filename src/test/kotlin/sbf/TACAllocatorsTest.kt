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
import sbf.cfg.*
import sbf.disassembler.GlobalVariables
import sbf.disassembler.SbfRegister
import sbf.disassembler.Label
import sbf.tac.TACTranslationError
import sbf.tac.heapAllocator
import sbf.support.HeapExhausted
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*
import sbf.callgraph.CVTCore
import sbf.callgraph.MutableSbfCallGraph
import sbf.callgraph.SolanaFunction
import sbf.domains.MemorySummaries
import sbf.inliner.InlinerConfigFromFile
import sbf.inliner.inline
import sbf.support.UndecidedSolAllocFreeError

class TACAllocatorsTest {

    @Test
    fun test1() {
        val cfg = SbfTestDSL.makeCFG("test1") {
            bb(0) {
                r1 = 32UL
                "__rust_alloc"()
                r3 = r0
                r1 = 64UL
                "__rust_alloc"()
                r2 = r0
                BinOp.SUB(r2, r3)
                assert(CondOp.EQ(r2, 32))
                exit()
            }

        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test2() {
        val cfg = SbfTestDSL.makeCFG("test2") {
            bb(0) {
                r1 = r10
                BinOp.SUB(r1, 200)
                "foo"()
                r2 = r1[0]
                r3 = r1[8]
                assert(CondOp.EQ(r2, SBF_EXTERNAL_START))
                assert(CondOp.EQ(r3, SBF_EXTERNAL_START + 1024))
                exit()
            }

        }

        println("$cfg")
        val tacProg = toTAC(cfg, listOf("#[type((*i64)(r1+0):ptr_external(1024))]",
                                      "#[type((*i64)(r1+8):ptr_external(1024))]",
                                      "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test3() {
        val cfg = SbfTestDSL.makeCFG("test3") {
            bb(0) {
                r1 = r10[-200]
                "foo"()
                r2 = r1[0]
                r3 = r1[8]
                assert(CondOp.EQ(r2, SBF_EXTERNAL_START))
                assert(CondOp.EQ(r3, SBF_EXTERNAL_START + 1024))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg, listOf("#[type((*i64)(r1+0):ptr_external(1024))]",
                                      "#[type((*i64)(r1+8):ptr_external(1024))]",
                                      "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test4() {
        val cfg = SbfTestDSL.makeCFG("test4") {
            bb(0) {
                r1 = 1024 * 1024
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                r2 = r0
                assert(CondOp.EQ(r2, SBF_INPUT_START + (5 * SOLANA_ACCOUNT_SIZE)))
                exit()
            }

        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test5() {
        val cfg = SbfTestDSL.makeCFG("test5") {
            bb(0) {
                r1 = 100 * 1024 * 1024  // too large allocation (max 10 * 1024 * 1024)
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                r2 = r0
                exit()
            }

        }
        println("$cfg")
        var failed = false
        try {
            toTAC(cfg)
        } catch (e: TACTranslationError) {
            println("$e")
            failed = true
        }
        Assertions.assertEquals(true, failed)
    }

    @Test
    fun test6() {
        val r1 = Value.Reg(SbfRegister.R1)
        val cfg = MutableSbfCFG("test6")
        val l0 = Label.Address(1)
        val b0 = cfg.getOrInsertBlock(l0)
        cfg.setEntry(b0)
        cfg.setExit(b0)
        b0.add(SbfInstruction.Bin(BinOp.MOV, r1, Value.Imm(1024UL * 1024UL), true))
        repeat (MAX_SOLANA_ACCOUNTS + 1) {
            b0.add(SbfInstruction.Call(name = CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name))
        }
        b0.add(SbfInstruction.Exit())
        println("$cfg")
        var failed = false
        try {
            toTAC(cfg)
        } catch (e: TACTranslationError) {
            println("$e")
            failed = true
        }
        Assertions.assertEquals(true, failed)
    }

    @Test
    fun test7() {
        val cfg = SbfTestDSL.makeCFG("test7") {
            bb(0) {
                r1 = 5 * 1024 * 1024
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                r2 = r0
                r1 = r2
                r2 = 48
                r3 = 32
                CVTCore.ALLOC_SLICE.function.name()
                assert(CondOp.EQ(r0, SBF_INPUT_START + SOLANA_ACCOUNT_SIZE + 48))
                exit()
            }

        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun test8() {
        val cfg = SbfTestDSL.makeCFG("test8") {
            bb(0) {
                r1 = 5 * 1024 * 1024
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                r2 = r0
                r1 = r2
                r2 = -8
                r3 = 32
                CVTCore.ALLOC_SLICE.function.name()
                assert(CondOp.EQ(r0, SBF_INPUT_START + SOLANA_ACCOUNT_SIZE + 48))
                exit()
            }

        }

        println("$cfg")
        var failed = false
        try {
            toTAC(cfg)
        } catch (e: TACTranslationError) {
            println("$e")
            failed = true
        }
        Assertions.assertEquals(true, failed)
    }

    @Test
    fun test9() {
        val cfg = SbfTestDSL.makeCFG("test9") {
            bb(0) {
                r1 = 5 * 1024 * 1024
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                r2 = r0
                r1 = r2
                r2 = 48
                r3 = 32
                CVTCore.ALLOC_SLICE.function.name()
                assert(CondOp.EQ(r0, SBF_INPUT_START + SOLANA_ACCOUNT_SIZE + 48))
                exit()
            }

        }

        println("$cfg")
        ConfigScope(SolanaConfig.UseTACMathInt, true).use {
            val tacProg = toTAC(cfg)
            println(dumpTAC(tacProg))
            Assertions.assertEquals(true, verify(tacProg))
        }

    }

    @Test
    fun `heap allocations may fill the bound exactly`() {
        val heap = heapAllocator()
        Assertions.assertEquals(SBF_HEAP_START.toULong(), heap.next(32000UL))
        Assertions.assertEquals(SBF_HEAP_START.toULong() + 32000UL, heap.next(768UL))
    }

    @Test
    fun `one byte past the bound reports the bound and the total reached`() {
        val heap = heapAllocator()
        heap.next(32768UL)
        val error = assertThrows<HeapExhausted> { heap.next(1UL) }
        Assertions.assertTrue(error.userInfo.msg.contains("reached 32769 bytes, exceeding the bound of 32768 bytes"))
        Assertions.assertTrue(error.userInfo.note.contains("so 32769 bytes is a lower bound on what the rule needs"))
        Assertions.assertTrue(error.userInfo.help.endsWith("\"-solanaHeapSize N\", where N is at least 65536."))
    }

    @Test
    fun `a total that is a power of two suggests the next one`() {
        val heap = heapAllocator()
        heap.next(32768UL)
        val error = assertThrows<HeapExhausted> { heap.next(32768UL) }
        Assertions.assertTrue(error.userInfo.help.endsWith("where N is at least 131072."))
    }

    @Test
    fun `a total past the largest power of two the option accepts suggests its largest value`() {
        val error = assertThrows<HeapExhausted> { heapAllocator().next(0x5000_0000UL) }
        Assertions.assertTrue(error.userInfo.help.endsWith("where N is at least 2147483647."))
    }

    @Test
    fun `an allocation too large for any bound does not wrap around`() {
        val heap = heapAllocator()
        heap.next(16UL)
        val error = assertThrows<HeapExhausted> { heap.next(ULong.MAX_VALUE) }
        Assertions.assertTrue(error.userInfo.msg.contains("reached 18446744073709551631 bytes"))
        Assertions.assertTrue(error.userInfo.help.startsWith(
            "The rule needs more heap than the largest bound \"-solanaHeapSize\" accepts (2147483647)."
        ))
    }

    private val solAllocFree = SolanaFunction.SOL_ALLOC_FREE.syscall.name

    @Test
    fun `sol_alloc_free_ with free_addr 0 allocates size bytes`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r1 = 32UL
                r2 = 0
                solAllocFree()
                r3 = r0
                r1 = 64UL
                r2 = 0
                solAllocFree()
                r4 = r0
                r3[0] = 7
                r4[0] = 9
                r5 = r3[0]
                assert(CondOp.EQ(r5, 7))
                BinOp.SUB(r4, r3)
                assert(CondOp.EQ(r4, 32))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `sol_alloc_free_ frees a pointer known only to the pointer analysis`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r1 = 16UL
                r2 = 0
                solAllocFree()
                r6 = r0
                r1 = 8UL
                r2 = 0
                solAllocFree()
                r6[0] = r0
                r0[0] = 5
                r1 = 8UL
                r2 = r6[0]
                solAllocFree()
                r1 = 8UL
                r2 = 0
                solAllocFree()
                r3 = r6[0]
                BinOp.SUB(r0, r3)
                assert(CondOp.EQ(r0, 8))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `sol_alloc_free_ with an unknown number for free_addr fails`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                "CVT_nondet_u64"()
                r2 = r0
                r1 = 8UL
                solAllocFree()
                exit()
            }
        }

        println("$cfg")
        assertThrows<UndecidedSolAllocFreeError> { toTAC(cfg) }
    }

    @Test
    fun `sol_alloc_free_ free returns 0 and does not allocate`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r1 = 32UL
                r2 = 0
                solAllocFree()
                r6 = r0
                r2 = r6
                r1 = 8UL
                solAllocFree()
                assert(CondOp.EQ(r0, 0))
                r2 = r0
                r1 = 16UL
                solAllocFree()
                r3 = r0
                r1 = 16UL
                r2 = 0
                solAllocFree()
                r4 = r0
                r7 = r3
                BinOp.SUB(r7, r6)
                assert(CondOp.EQ(r7, 32))
                BinOp.SUB(r4, r3)
                assert(CondOp.EQ(r4, 16))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `sol_alloc_free_ with an unknown free_addr fails without pointer analysis`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                "CVT_nondet_u64"()
                r2 = r0
                r1 = 8UL
                solAllocFree()
                exit()
            }
        }

        println("$cfg")
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.Scalar).use {
            assertThrows<UndecidedSolAllocFreeError> { toTAC(cfg) }
        }
    }

    @Test
    fun `pointer or null spilled and reloaded still points to its allocation`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r1 = 32UL
                "__rust_alloc"()
                r6 = r0
                r6[0] = 7
                "CVT_nondet_u64"()
                br(CondOp.EQ(r0, 0), 1, 2)
            }
            bb(1) {
                r2 = 0
                goto(3)
            }
            bb(2) {
                r2 = r6
                goto(3)
            }
            bb(3) {
                br(CondOp.EQ(r2, 0), 5, 4)
            }
            bb(4) {
                r10[-16] = r2
                r3 = r10[-16]
                r4 = r3[0]
                assert(CondOp.EQ(r4, 7))
                goto(5)
            }
            bb(5) {
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /**
     * Inlines [entrypoint] against a `__rustc::__rust_realloc` whose body returns 0, so the result is wrong
     * unless the call is expanded instead of inlined.
     */
    private fun inlineWithRealloc(entrypoint: MutableSbfCFG): SbfCFG {
        val realloc = SbfTestDSL.makeCFG("__rustc::__rust_realloc") {
            bb(0) {
                r0 = 0
                exit()
            }
        }
        val prog = MutableSbfCallGraph(
            mutableListOf(entrypoint, realloc), setOf(entrypoint.getName()), GlobalVariables(DefaultElfFileView)
        )
        val inlinedProg = inline(entrypoint.getName(), prog, MemorySummaries(), InlinerConfigFromFile(listOf(), listOf()))
        return inlinedProg.getCallGraphRootSingleOrFail()
    }

    @Test
    fun `__rust_realloc that grows allocates the new size and keeps the old bytes`() {
        val cfg = inlineWithRealloc(SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                r1 = 16UL
                "__rustc::__rust_alloc"()
                r6 = r0
                r6[0] = 7
                r6[8] = 9
                r1 = r6
                r2 = 16UL
                r3 = 8UL
                r4 = 32UL
                "__rustc::__rust_realloc"()
                r7 = r0
                r1 = 8UL
                "__rustc::__rust_alloc"()
                r8 = r0
                r2 = r7[0]
                assert(CondOp.EQ(r2, 7))
                r2 = r7[8]
                assert(CondOp.EQ(r2, 9))
                BinOp.SUB(r8, r7)
                assert(CondOp.EQ(r8, 32))
                exit()
            }
        })

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `__rust_realloc that shrinks allocates and copies only the new size`() {
        val cfg = inlineWithRealloc(SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                r1 = 32UL
                "__rust_alloc"()
                r6 = r0
                r6[0] = 7
                r6[24] = 5
                r1 = r6
                r2 = 32UL
                r3 = 8UL
                r4 = 8UL
                "__rust_realloc"()
                r7 = r0
                r1 = 8UL
                "__rust_alloc"()
                r8 = r0
                r2 = r7[0]
                assert(CondOp.EQ(r2, 7))
                BinOp.SUB(r8, r7)
                assert(CondOp.EQ(r8, 8))
                exit()
            }
        })

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `__rustc __rust_alloc_zeroed is an allocation`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r1 = 32UL
                "__rustc::__rust_alloc_zeroed"()
                r3 = r0
                r1 = 64UL
                "__rustc::__rust_alloc_zeroed"()
                r2 = r0
                BinOp.SUB(r2, r3)
                assert(CondOp.EQ(r2, 32))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    private fun returnedPointerCFG(region: LongRange) = SbfTestDSL.makeCFG("test") {
        bb(0) {
            "foo"()
            r2 = r0
            assert(CondOp.GE(r2, region.first))
            assert(CondOp.LE(r2, region.last))
            exit()
        }
    }

    @Test
    fun `a summary's r0 heap pointer is in the heap`() {
        val cfg = returnedPointerCFG(SBF_HEAP_START until SBF_HEAP_END)
        println("$cfg")
        val tacProg = toTAC(cfg, listOf("#[type(r0:ptr_heap)]", "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `a summary's r0 external pointer is in the external region`() {
        val cfg = returnedPointerCFG(SBF_EXTERNAL_START until SBF_INPUT_END)
        println("$cfg")
        val tacProg = toTAC(cfg, listOf("#[type(r0:ptr_external)]", "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `a summary's r0 input pointer is in the external region`() {
        val cfg = returnedPointerCFG(SBF_EXTERNAL_START until SBF_INPUT_END)
        println("$cfg")
        val tacProg = toTAC(cfg, listOf("#[type(r0:ptr_input)]", "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `a summary's r0 heap pointer is in the heap without the pointer analysis`() {
        val cfg = returnedPointerCFG(SBF_HEAP_START until SBF_HEAP_END)
        println("$cfg")
        ConfigScope(SolanaConfig.MemorySplitter, MemorySplitter.Scalar).use {
            val tacProg = toTAC(cfg, listOf("#[type(r0:ptr_heap)]", "^foo$"))
            println(dumpTAC(tacProg))
            Assertions.assertEquals(true, verify(tacProg))
        }
    }

    @Test
    fun `a summary's r0 pointer can carry tag bits`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                "foo"()
                r2 = r0
                BinOp.AND(r2, 3UL)
                assert(CondOp.EQ(r2, 0))
                exit()
            }
        }
        println("$cfg")
        val tacProg = toTAC(cfg, listOf("#[type(r0:ptr_heap)]", "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    private val returnsMinusOneCFG = SbfTestDSL.makeCFG("test") {
        bb(0) {
            "foo"()
            assert(CondOp.NE(r0, -1))
            exit()
        }
    }

    @Test
    fun `an unsummarized call can return -1`() {
        val tacProg = toTAC(returnsMinusOneCFG)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    @Test
    fun `a call whose summary types r0 as a number can return -1`() {
        val tacProg = toTAC(returnsMinusOneCFG, listOf("#[type(r0:num)]", "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(false, verify(tacProg))
    }

    @Test
    fun `fields of a summary's r0 pointer are read through the returned pointer`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                "foo"()
                r2 = r0[8]
                assert(CondOp.EQ(r2, SBF_EXTERNAL_START))
                exit()
            }
        }
        println("$cfg")
        val tacProg = toTAC(cfg, listOf(
            "#[type(r0:ptr_external)]",
            "#[type((*i64)(r0+8):ptr_external(64))]",
            "^foo$"
        ))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    @Test
    fun `without an r0 type, fields of r0 are read through the pointer r0 held before the call`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r1 = 32UL
                "__rust_alloc"()
                r6 = r0
                "foo"()
                r2 = r6[8]
                assert(CondOp.EQ(r2, SBF_EXTERNAL_START))
                exit()
            }
        }
        println("$cfg")
        val tacProg = toTAC(cfg, listOf("#[type((*i64)(r0+8):ptr_external(64))]", "^foo$"))
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }
}
