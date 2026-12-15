/*
 *     The Certora Prover
 *     Copyright (C) 2026  Certora Ltd.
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
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import sbf.analysis.AnalysisRegisterTypes
import sbf.analysis.NPAnalysis
import sbf.analysis.ScalarAnalysis
import sbf.cfg.*
import sbf.disassembler.GlobalVariables
import sbf.disassembler.SbfRegister
import sbf.disassembler.Label
import sbf.domains.ConstantSbfTypeFactory
import sbf.domains.MemorySummaries
import sbf.domains.SbfType
import sbf.support.CannotParseSummaryFile
import sbf.testing.SbfTestDSL

/**
 * A call that is neither inlined nor summarized (`unknown_fn`) under `-solanaHavocUnresolvedCalls`: it may write the
 * data reachable from its arguments, but not the pointers stored there.
 */
class TACUnresolvedCallTest {

    private fun verifyWith(
        cfg: MutableSbfCFG,
        havocUnresolvedCalls: Boolean,
        summaries: List<String> = listOf(),
    ): Boolean {
        cfg.normalize()
        cfg.verify(true)
        return ConfigScope(SolanaConfig.HavocUnresolvedCalls, havocUnresolvedCalls).use {
            val tacProg = toTAC(cfg, summaries)
            println(dumpTAC(tacProg))
            verify(tacProg)
        }
    }

    /**
     * `[3, 1]` at -16 on the stack, and 3 at -24. The array is passed by pointer to [fn], with [setR2] setting `r2`,
     * and the value at [readOffset] is read back after the call.
     */
    private fun stackArray(
        readOffset: Short,
        fn: String = "unknown_fn",
        setR2: SbfTestDSL.BlockBuilderScope.() -> Unit = { r2 = 2 },
    ) = SbfTestDSL.makeCFG("stackArray") {
        bb(0) {
            r1 = 3
            r10[-16] = r1
            r1 = 1
            r10[-8] = r1
            r1 = 3
            r10[-24] = r1
            setR2()
            r1 = r10
            BinOp.SUB(r1, 16)
            fn()
            r3 = r10[readOffset]
            assert(CondOp.EQ(r3, if (readOffset == (-8).toShort()) { 1UL } else { 3UL }))
            exit()
        }
    }

    @Test
    fun `without the option the call writes nothing to the stack`() {
        Assertions.assertTrue(verifyWith(stackArray(-16), havocUnresolvedCalls = false))
    }

    @ParameterizedTest
    @ValueSource(shorts = [-16, -8])
    fun `the call may write the stack from its argument to the end of the frame`(readOffset: Short) {
        Assertions.assertFalse(verifyWith(stackArray(readOffset), havocUnresolvedCalls = true))
    }

    @Test
    fun `the call does not write the stack below its argument`() {
        Assertions.assertTrue(verifyWith(stackArray(-24), havocUnresolvedCalls = true))
    }

    @Test
    fun `a reads_only summary writes nothing`() {
        val summaries = listOf("#[reads_only]", "^unknown_fn$")
        Assertions.assertTrue(verifyWith(stackArray(-16), havocUnresolvedCalls = true, summaries))
    }

    @Test
    fun `a reads_only summary cannot give memory a pointer type`() {
        Assertions.assertThrows(CannotParseSummaryFile::class.java) {
            MemorySummaries.readSpecFile(listOf("#[reads_only]", "#[type((*i64)(r1+0):ptr_heap)]", "^unknown_fn$"), "test")
        }
    }

    /** A heap object holding 3, passed by pointer, read back as 3 after the call */
    private fun heapData() = SbfTestDSL.makeCFG("heapData") {
        bb(0) {
            r1 = 16
            "__rust_alloc"()
            r6 = r0
            r1 = 3
            r6[0] = r1
            r1 = r6
            "unknown_fn"()
            r3 = r6[0]
            assert(CondOp.EQ(r3, 3UL))
            exit()
        }
    }

    @Test
    fun `without the option the call writes nothing to the heap`() {
        Assertions.assertTrue(verifyWith(heapData(), havocUnresolvedCalls = false))
    }

    @Test
    fun `the call may write the heap object its argument points to`() {
        Assertions.assertFalse(verifyWith(heapData(), havocUnresolvedCalls = true))
    }

    /**
     * A heap object `a` whose field 8 points to a heap object `b` holding 3. `a` is passed by pointer to [fn], with
     * `r2` = 16, and after the call [check] reads `a` and `b`.
     */
    private fun heapPointer(
        fn: String = "unknown_fn",
        check: SbfTestDSL.BlockBuilderScope.() -> Unit,
    ) = SbfTestDSL.makeCFG("heapPointer") {
        bb(0) {
            r1 = 16
            "__rust_alloc"()
            r7 = r0
            r1 = 3
            r7[0] = r1
            r1 = 16
            "__rust_alloc"()
            r6 = r0
            r6[8] = r7
            r1 = 5
            r6[0] = r1
            r1 = r6
            r2 = 16
            fn()
            check()
            exit()
        }
    }

    @Test
    fun `the call leaves a pointer in the memory it may write unchanged`() {
        val cfg = heapPointer {
            r3 = r6[8]
            assert(CondOp.EQ(r3, r7))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `the call may write the data next to a pointer`() {
        val cfg = heapPointer {
            r3 = r6[0]
            assert(CondOp.EQ(r3, 5UL))
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `the call may write what a pointer in the memory it may write points to`() {
        val cfg = heapPointer {
            r3 = r6[8]
            r4 = r3[0]
            assert(CondOp.EQ(r4, 3UL))
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    /** A pointer to a heap word holding 3, at -16 on the stack, passed by pointer to [fn] */
    private fun stackPointer(
        fn: String = "unknown_fn",
        setR2: SbfTestDSL.BlockBuilderScope.() -> Unit = {},
        check: SbfTestDSL.BlockBuilderScope.() -> Unit,
    ) = SbfTestDSL.makeCFG("stackPointer") {
        bb(0) {
            r1 = 16
            "__rust_alloc"()
            r6 = r0
            r1 = 3
            r6[0] = r1
            r10[-16] = r6
            setR2()
            r1 = r10
            BinOp.SUB(r1, 16)
            fn()
            check()
            exit()
        }
    }

    @Test
    fun `the call leaves a pointer on the stack unchanged`() {
        val cfg = stackPointer {
            r3 = r10[-16]
            assert(CondOp.EQ(r3, r6))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `the call may write what a pointer on the stack points to`() {
        val cfg = stackPointer {
            r3 = r10[-16]
            r4 = r3[0]
            assert(CondOp.EQ(r4, 3UL))
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `a syscall keeps its own model`() {
        val cfg = SbfTestDSL.makeCFG("syscall") {
            bb(0) {
                r1 = 3
                r10[-16] = r1
                r1 = r10
                BinOp.SUB(r1, 16)
                r2 = 8
                "sol_log_"()
                r3 = r10[-16]
                assert(CondOp.EQ(r3, 3UL))
                exit()
            }
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `the scalar analysis forgets the data the call may write`() {
        val cfg = SbfTestDSL.makeCFG("scalars") {
            bb(0) {
                r1 = 3
                r10[-16] = r1
                r10[-24] = r1
                r10[-8] = r10
                r1 = r10
                BinOp.SUB(r1, 16)
                "unknown_fn"()
                r3 = r10[-16]
                r4 = r10[-24]
                r5 = r10[-8]
                exit()
            }
        }
        cfg.normalize()
        ConfigScope(SolanaConfig.HavocUnresolvedCalls, true).use {
            val scalarAnalysis = ScalarAnalysis(
                cfg, GlobalVariables(DefaultElfFileView), MemorySummaries(), ConstantSbfTypeFactory()
            )
            val types = AnalysisRegisterTypes(scalarAnalysis)
            val loads = checkNotNull(cfg.getBlock(Label.Address(0))).getLocatedInstructions()
                .filter { (it.inst as? SbfInstruction.Mem)?.isLoad == true }
            fun loaded(i: Int) = types.typeAtInstruction(loads[i], (loads[i].inst as SbfInstruction.Mem).value as Value.Reg, isWritten = true)
            Assertions.assertFalse((loaded(0) as? SbfType.NumType)?.value?.toLongOrNull() == 3L)
            Assertions.assertEquals(3L, (loaded(1) as? SbfType.NumType)?.value?.toLongOrNull())
            Assertions.assertTrue(loaded(2) is SbfType.PointerType.Stack)
        }
    }

    @Test
    fun `the backward analysis handles a call that moved after the forward analysis ran`() {
        val cfg = SbfTestDSL.makeCFG("movedCall") {
            bb(0) {
                r1 = 3
                r10[-16] = r1
                r1 = r10
                BinOp.SUB(r1, 16)
                "unknown_fn"()
                r3 = r10[-16]
                assert(CondOp.EQ(r3, 3UL))
                exit()
            }
        }
        ConfigScope(SolanaConfig.HavocUnresolvedCalls, true).use {
            val np = NPAnalysis(cfg, GlobalVariables(DefaultElfFileView), MemorySummaries())
            val block = checkNotNull(cfg.getMutableBlock(Label.Address(0)))
            block.removeAt(0)
            Assertions.assertDoesNotThrow { np.populatePreconditionsAtInstruction(Label.Address(0)) }
        }
    }

    @Test
    fun `a reads_only summary without an r0 type makes the scalar analysis forget r0`() {
        val cfg = SbfTestDSL.makeCFG("summaryR0") {
            bb(0) {
                r0 = 5
                "unknown_fn"()
                r3 = r0
                exit()
            }
        }
        cfg.normalize()
        val summaries = MemorySummaries.readSpecFile(listOf("#[reads_only]", "^unknown_fn$"), "test")
        val scalarAnalysis = ScalarAnalysis(
            cfg, GlobalVariables(DefaultElfFileView), summaries, ConstantSbfTypeFactory()
        )
        val types = AnalysisRegisterTypes(scalarAnalysis)
        val afterCall = checkNotNull(cfg.getBlock(Label.Address(0))).getLocatedInstructions()
            .first { (it.inst as? SbfInstruction.Bin)?.dst == Value.Reg(SbfRegister.R3) }
        val r0 = types.typeAtInstruction(afterCall, SbfRegister.R0)
        Assertions.assertFalse((r0 as? SbfType.NumType)?.value?.toLongOrNull() == 5L)
    }

    @ParameterizedTest
    @ValueSource(shorts = [-24, -8])
    fun `memhavoc_c does not write the stack outside its range`(readOffset: Short) {
        val cfg = stackArray(readOffset, fn = MEMHAVOC) { r2 = 8 }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `memhavoc_c writes the stack in its range`() {
        val cfg = stackArray(-16, fn = MEMHAVOC) { r2 = 8 }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `memhavoc_c of unknown size may write the stack to the end of the frame`() {
        val cfg = stackArray(-8, fn = MEMHAVOC) {
            "CVT_nondet_u64"()
            r2 = r0
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `memhavoc_c of a size that does not fit in a signed word may write the stack to the end of the frame`() {
        val cfg = stackArray(-8, fn = MEMHAVOC) { r2 = -1 }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `memhavoc_c writes a pointer on the stack that its range covers in part`() {
        val cfg = stackPointer(fn = MEMHAVOC, setR2 = { r2 = 4 }) {
            r3 = r10[-16]
            assert(CondOp.EQ(r3, r6))
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `memhavoc_c leaves a pointer on the stack that its range covers whole unchanged`() {
        val cfg = stackPointer(fn = MEMHAVOC, setR2 = { r2 = 8 }) {
            r3 = r10[-16]
            assert(CondOp.EQ(r3, r6))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `without the option memhavoc_c writes nothing`() {
        val cfg = stackArray(-16, fn = MEMHAVOC) { r2 = 8 }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = false))
    }

    @Test
    fun `memhavoc_c writes the heap object its argument points to`() {
        val cfg = heapPointer(fn = MEMHAVOC) {
            r3 = r6[0]
            assert(CondOp.EQ(r3, 5UL))
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `memhavoc_c leaves a pointer in the heap object unchanged`() {
        val cfg = heapPointer(fn = MEMHAVOC) {
            r3 = r6[8]
            assert(CondOp.EQ(r3, r7))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `memhavoc_c does not write what a pointer in the heap object points to`() {
        val cfg = heapPointer(fn = MEMHAVOC) {
            r3 = r6[8]
            r4 = r3[0]
            assert(CondOp.EQ(r4, 3UL))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `drop_in_place does not write the stack next to the object it drops`() {
        Assertions.assertTrue(verifyWith(stackArray(-8, fn = DROP_IN_PLACE), havocUnresolvedCalls = true))
    }

    @Test
    fun `drop_in_place does not write what a pointer in the object it drops points to`() {
        val cfg = heapPointer(fn = DROP_IN_PLACE) {
            r3 = r6[8]
            r4 = r3[0]
            assert(CondOp.EQ(r4, 3UL))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    /** A heap object holding 5 passed in `r1`, and a stack slot holding 3 passed in `r3`, read after [fn] */
    private fun writerAndArgs(fn: String, check: SbfTestDSL.BlockBuilderScope.() -> Unit) =
        SbfTestDSL.makeCFG("writerAndArgs") {
            bb(0) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = 5
                r6[0] = r1
                r1 = 3
                r10[-16] = r1
                r1 = r6
                r3 = r10
                BinOp.SUB(r3, 16)
                fn()
                check()
                exit()
            }
        }

    @Test
    fun `core fmt write does not write the arguments it reads`() {
        val cfg = writerAndArgs(FMT_WRITE) {
            r3 = r10[-16]
            assert(CondOp.EQ(r3, 3UL))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `core fmt write does not write its output`() {
        val cfg = writerAndArgs(FMT_WRITE) {
            r3 = r6[0]
            assert(CondOp.EQ(r3, 5UL))
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "<foo::Error as core::fmt::Display>::fmt",
            "core::fmt::num::imp::<impl core::fmt::Display for u64>::fmt",
        ]
    )
    fun `a formatting trait method does not write its formatter`(fn: String) {
        val cfg = SbfTestDSL.makeCFG("formatter") {
            bb(0) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = 5
                r6[0] = r1
                r1 = 3
                r10[-16] = r1
                r1 = r10
                BinOp.SUB(r1, 16)
                r2 = r6
                fn()
                r3 = r6[0]
                assert(CondOp.EQ(r3, 5UL))
                exit()
            }
        }
        Assertions.assertTrue(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    @Test
    fun `another call may write all of its pointer arguments`() {
        val cfg = writerAndArgs("unknown_fn") {
            r3 = r10[-16]
            assert(CondOp.EQ(r3, 3UL))
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    /** 3 at -8 on the stack, and [fn] given `r1 = r10 - 32`, the slot of a `String` result */
    private fun stringResult(fn: String) = SbfTestDSL.makeCFG("stringResult") {
        bb(0) {
            r1 = 3
            r10[-8] = r1
            r1 = r10
            BinOp.SUB(r1, 32)
            fn()
            r3 = r10[-8]
            assert(CondOp.EQ(r3, 3UL))
            exit()
        }
    }

    @Test
    fun `anchor ErrorCode name writes only its String result`() {
        Assertions.assertTrue(verifyWith(stringResult(ANCHOR_ERROR_NAME), havocUnresolvedCalls = true))
    }

    @Test
    fun `another call returning through r1 may write the rest of the frame`() {
        Assertions.assertFalse(verifyWith(stringResult("unknown_fn"), havocUnresolvedCalls = true))
    }

    /** 3 at -40, -32 and -16 on the stack, then `memchr_aligned` returning into -40, then a read at [readOffset] */
    private fun memchrResult(readOffset: Short) = SbfTestDSL.makeCFG("memchrResult") {
        bb(0) {
            r1 = 3
            r10[-40] = r1
            r10[-32] = r1
            r10[-16] = r1
            r1 = r10
            BinOp.SUB(r1, 40)
            r2 = 0
            r3 = r10
            BinOp.SUB(r3, 16)
            r4 = 8
            MEMCHR_ALIGNED()
            r3 = r10[readOffset]
            assert(CondOp.EQ(r3, 3UL))
            exit()
        }
    }

    @ParameterizedTest
    @ValueSource(shorts = [-40, -32])
    fun `memchr_aligned writes its result`(readOffset: Short) {
        Assertions.assertFalse(verifyWith(memchrResult(readOffset), havocUnresolvedCalls = true))
    }

    @Test
    fun `memchr_aligned writes nothing past its result`() {
        Assertions.assertTrue(verifyWith(memchrResult(-16), havocUnresolvedCalls = true))
    }

    @Test
    fun `the call may write a stack word that starts below its argument`() {
        val cfg = SbfTestDSL.makeCFG("straddle") {
            bb(0) {
                r1 = 5
                r10[-16] = r1
                r1 = r10
                BinOp.SUB(r1, 12)
                "unknown_fn"()
                r3 = r10[-16]
                assert(CondOp.EQ(r3, 5UL))
                exit()
            }
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    /** 3 at -32 on the stack, and a pointer to -16 or -32, chosen by `r1` on entry, passed to the call */
    @Test
    fun `the call may write each stack object its argument may point to`() {
        val cfg = SbfTestDSL.makeCFG("offsetSet") {
            bb(0) {
                r2 = 3
                r10[-32] = r2
                r10[-16] = r2
                r2 = r10
                br(CondOp.EQ(r1, 0), 1, 2)
            }
            bb(1) {
                BinOp.SUB(r2, 16)
                goto(3)
            }
            bb(2) {
                BinOp.SUB(r2, 32)
                goto(3)
            }
            bb(3) {
                r1 = r2
                "unknown_fn"()
                r3 = r10[-32]
                assert(CondOp.EQ(r3, 3UL))
                exit()
            }
        }
        Assertions.assertFalse(verifyWith(cfg, havocUnresolvedCalls = true))
    }

    /** A heap word read before it is written, copied to -16 on the stack if [onStack], and passed to the call by pointer */
    private fun loadedWord(onStack: Boolean) = SbfTestDSL.makeCFG("loadedWord") {
        bb(0) {
            r1 = 16
            "__rust_alloc"()
            r6 = r0
            r3 = r6[0]
            if (onStack) {
                r10[-16] = r3
                r1 = r10
                BinOp.SUB(r1, 16)
            } else {
                r1 = r6
            }
            "unknown_fn"()
            if (onStack) {
                r4 = r10[-16]
            } else {
                r4 = r6[0]
            }
            assert(CondOp.EQ(r4, r3))
            exit()
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `the call may write a word that was read before it was written`(onStack: Boolean) {
        Assertions.assertFalse(verifyWith(loadedWord(onStack), havocUnresolvedCalls = true))
    }

    private companion object {
        const val MEMCHR_ALIGNED = "core::slice::memchr::memchr_aligned"
        const val FMT_WRITE = "core::fmt::write"
        const val ANCHOR_ERROR_NAME = "anchor_lang::error::ErrorCode::name"
        const val MEMHAVOC = "memhavoc_c"
        const val DROP_IN_PLACE = "core::ptr::drop_in_place<foo::Bar>"
    }
}
