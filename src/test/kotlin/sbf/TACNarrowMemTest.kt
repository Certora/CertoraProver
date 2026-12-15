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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import sbf.callgraph.CVTCore
import sbf.cfg.*
import sbf.disassembler.ElfAddress
import sbf.disassembler.GlobalVariables
import sbf.disassembler.IElfFileView
import sbf.disassembler.SbfGlobalVariable
import sbf.disassembler.SbpfVersion
import sbf.tac.levelZeroOptimizations
import sbf.tac.modz16
import sbf.tac.modz32
import sbf.tac.modz8
import sbf.tac.optimize
import sbf.testing.SbfTestDSL
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.tacexprutil.TACExprUtils.contains

/**
 * Tests that narrow (1-, 2-, and 4-byte) memory stores and constant-folded loads honor their access width
 * on both non-stack (`ByteMap`) and stack memory, and that runtime narrow non-stack loads (and
 * non-stack-source `sol_memcpy_zext`) truncate consistently under `-solanaOptimisticMemset` without
 * introducing narrow `Mod` operations on unwritten input memory under default settings.
 */
class TACNarrowMemTest {

    private val narrowModuli = setOf(modz8.modulus, modz16.modulus, modz32.modulus)

    private fun CoreTACProgram.hasNarrowMod(): Boolean =
        code.values.flatten().any { cmd ->
            (cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs?.contains { e ->
                e is TACExpr.BinOp.Mod && (e.o2 as? TACExpr.Sym.Const)?.s?.value in narrowModuli
            } == true
        }

    private fun verifyUnderConfig(
        cfg: MutableSbfCFG,
        soundSignedMath: Boolean,
        optimisticMemset: Boolean,
        memSplitter: MemorySplitter = MemorySplitter.PTA,
        expectedResult: Boolean = true,
        afterToTAC: (CoreTACProgram) -> Unit = {}
    ) {
        cfg.lowerBranchesIntoAssume()
        cfg.normalize()
        cfg.verify(true)
        ConfigScope(SolanaConfig.TACSoundSignedMath, soundSignedMath)
            .extend(SolanaConfig.OptimisticMemset, optimisticMemset)
            .extend(SolanaConfig.MemorySplitter, memSplitter)
            .use {
                val tacProg = toTAC(cfg)
                println(dumpTAC(tacProg))
                afterToTAC(tacProg)
                Assertions.assertEquals(expectedResult, verify(tacProg))
            }
    }

    /**
     * `stw` of immediate `-1` (sign-extended in SBF to `0xFFFF_FFFF_FFFF_FFFF`) to non-stack memory,
     * followed by `ldxw`, must return `0xFFFF_FFFF`. Likewise for `stb` (`0xFF`) and `sth` (`0xFFFF`).
     */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `non-stack narrow store of immediate -1 reads back truncated`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("nonStackNarrowImm") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r6[0, 4] = -1
                r2 = r6[0, 4]
                assert(CondOp.EQ(r2, 0xFFFF_FFFFUL))
                r6[8, 2] = -1
                r3 = r6[8, 2]
                assert(CondOp.EQ(r3, 0xFFFFUL))
                r6[16, 1] = -1
                r4 = r6[16, 1]
                assert(CondOp.EQ(r4, 0xFFUL))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset)
    }

    /**
     * `stb`/`sth`/`stw` with a statically constant register holding bits above the store width (including
     * bit 63 / negative `Long` values such as `-1`) must fold to the unsigned low bytes without modifying
     * the source register.
     */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `non-stack narrow stores of constant registers truncate`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("nonStackNarrowConstReg") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r7 = 0x1234_5678_9ABC_DEF5UL
                r6[0, 1] = r7
                r2 = r6[0, 1]
                assert(CondOp.EQ(r2, 0xF5UL))
                r6[8, 2] = r7
                r3 = r6[8, 2]
                assert(CondOp.EQ(r3, 0xDEF5UL))
                r6[16, 4] = r7
                r4 = r6[16, 4]
                assert(CondOp.EQ(r4, 0x9ABC_DEF5UL))
                assert(CondOp.EQ(r7, 0x1234_5678_9ABC_DEF5UL))
                // Negative Long / bit 63 set constant in register
                r8 = -1L
                r6[24, 4] = r8
                r5 = r6[24, 4]
                assert(CondOp.EQ(r5, 0xFFFF_FFFFUL))
                r6[32, 1] = r8
                r9 = r6[32, 1]
                assert(CondOp.EQ(r9, 0xFFUL))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset)
    }

    /**
     * `ldxb`/`ldxh`/`ldxw` of an unwritten non-stack cell is bounded to `< 2^(8 * width)` under
     * `-solanaOptimisticMemset true` (and not over-constrained), while remaining untruncated (keeping a
     * cell's narrow and wide reads correlated and avoiding surviving `Mod`s on unconstrained input) when
     * `-solanaOptimisticMemset false`.
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `non-stack narrow loads of unwritten cells follow optimisticMemset`(
        soundSignedMath: Boolean
    ) {
        fun makeBoundedCfg() = SbfTestDSL.makeCFG("nonStackUnwrittenBounded") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r2 = r6[0, 1]
                assert(CondOp.LE(r2, 255UL))
                r3 = r6[8, 2]
                assert(CondOp.LE(r3, 0xFFFFUL))
                r4 = r6[16, 4]
                assert(CondOp.LE(r4, 0xFFFF_FFFFUL))
                exit()
            }
        }
        verifyUnderConfig(makeBoundedCfg(), soundSignedMath, optimisticMemset = true, expectedResult = true)
        verifyUnderConfig(makeBoundedCfg(), soundSignedMath, optimisticMemset = false, expectedResult = false) { tacProg ->
            Assertions.assertFalse(tacProg.hasNarrowMod(), "Default unwritten narrow loads must not emit narrow Mod")
        }

        val tooTightCfg = SbfTestDSL.makeCFG("nonStackUnwrittenNotOverConstrained") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r2 = r6[0, 1]
                assert(CondOp.LE(r2, 254UL))
                exit()
            }
        }
        verifyUnderConfig(tooTightCfg, soundSignedMath, optimisticMemset = true, expectedResult = false)
    }

    /** 8-byte non-stack round-trips (including `-1` and full 64-bit values) are unchanged and emit no narrow mods. */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `non-stack 8-byte round-trips are unchanged and not masked`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val narrowModuli = setOf(modz8.modulus, modz16.modulus, modz32.modulus)
        val cfg = SbfTestDSL.makeCFG("nonStackWideRoundTrip") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r6[0] = -1
                r2 = r6[0]
                assert(CondOp.EQ(r2, -1))
                r7 = 0x1234_5678_9ABC_DEF0UL
                r6[8] = r7
                r3 = r6[8]
                assert(CondOp.EQ(r3, r7))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset) { tacProg ->
            val hasNarrowMod = tacProg.code.values.flatten().any { cmd ->
                (cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs?.contains { e ->
                    e is TACExpr.BinOp.Mod && (e.o2 as? TACExpr.Sym.Const)?.s?.value in narrowModuli
                } == true
            }
            Assertions.assertFalse(hasNarrowMod, "8-byte accesses must not emit narrow width truncation")
        }
    }

    /**
     * Narrow store and load through a `ByteMapTarget.Ite` dispatch (pointer that may target either
     * heap or account space under `MemorySplitter.Scalar`).
     */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `non-stack ite-dispatched narrow stores and loads honor width`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("nonStackIteNarrow") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r7 = r0
                r1 = 1024
                CVTCore.NONDET_SOLANA_ACCOUNT_SPACE.function.name()
                r8 = r0
                br(CondOp.EQ(r9, 0), 1, 2)
            }
            bb(1) {
                r6 = r7
                goto(3)
            }
            bb(2) {
                r6 = r8
                goto(3)
            }
            bb(3) {
                r6[0, 4] = -1
                r2 = r6[0, 4]
                assert(CondOp.EQ(r2, 0xFFFF_FFFFUL))
                r5 = 0x12345UL
                r6[8, 1] = r5
                r3 = r6[8, 1]
                assert(CondOp.EQ(r3, 0x45UL))
                if (optimisticMemset) {
                    r4 = r6[16, 1]
                    assert(CondOp.LE(r4, 255UL))
                }
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset, memSplitter = MemorySplitter.Scalar)
    }

    /** Stack `stw`/`sth`/`stb` of immediate `-1` followed by same-width load must return the truncated value. */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `stack narrow store of immediate -1 reads back truncated`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("stackNarrowImm") {
            bb(0) {
                r10[-64, 4] = -1
                r2 = r10[-64, 4]
                assert(CondOp.EQ(r2, 0xFFFF_FFFFUL))
                r10[-56, 2] = -1
                r3 = r10[-56, 2]
                assert(CondOp.EQ(r3, 0xFFFFUL))
                r10[-48, 1] = -1
                r4 = r10[-48, 1]
                assert(CondOp.EQ(r4, 0xFFUL))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset)
    }

    /**
     * Stack `stb`/`sth`/`stw` with statically constant registers (including bit 63 / negative `Long`
     * values) fold to their unsigned low bytes without mutating the source register.
     */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `stack narrow stores of constant registers truncate`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("stackNarrowConstReg") {
            bb(0) {
                r7 = 0x1234_5678_9ABC_DEF5UL
                r10[-64, 1] = r7
                r2 = r10[-64, 1]
                assert(CondOp.EQ(r2, 0xF5UL))
                r10[-56, 2] = r7
                r3 = r10[-56, 2]
                assert(CondOp.EQ(r3, 0xDEF5UL))
                r10[-48, 4] = r7
                r4 = r10[-48, 4]
                assert(CondOp.EQ(r4, 0x9ABC_DEF5UL))
                assert(CondOp.EQ(r7, 0x1234_5678_9ABC_DEF5UL))
                r8 = -1L
                r10[-40, 4] = r8
                r5 = r10[-40, 4]
                assert(CondOp.EQ(r5, 0xFFFF_FFFFUL))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset)
    }

    /**
     * Plain stack `ldxb` of an unwritten stack slot does not emit narrow `Mod` (keeping a cell's narrow
     * and wide reads correlated and compatible with `-solanaOptimisticMemcmp`), while a load tagged
     * with `SbfMeta.NARROWED_LOAD` (from `ResizeMaskedLoads`) is still truncated to its width.
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `stack ldxb of unwritten slot skips mod unless narrowed`(
        soundSignedMath: Boolean
    ) {
        val plainCfg = SbfTestDSL.makeCFG("stackUnwrittenPlain") {
            bb(0) {
                r2 = r10[-64, 1]
                assert(CondOp.LE(r2, 255UL))
                exit()
            }
        }
        verifyUnderConfig(plainCfg, soundSignedMath, optimisticMemset = false, expectedResult = false) { tacProg ->
            Assertions.assertFalse(tacProg.hasNarrowMod(), "Plain unwritten stack ldxb must not emit narrow Mod")
        }

        val narrowedCfg = SbfTestDSL.makeCFG("stackUnwrittenNarrowed") {
            bb(0) {
                r2 = r10[-64, 1]
                assert(CondOp.LE(r2, 255UL))
                exit()
            }
        }
        val b0 = narrowedCfg.getMutableBlock(narrowedCfg.getEntry().getLabel())!!
        val loadIdx = b0.getInstructions().indexOfFirst { it is SbfInstruction.Mem && it.isLoad }
        val loadInst = b0.getInstruction(loadIdx) as SbfInstruction.Mem
        b0.replaceInstruction(loadIdx, loadInst.copy(metaData = loadInst.metaData + SbfMeta.NARROWED_LOAD()))
        verifyUnderConfig(narrowedCfg, soundSignedMath, optimisticMemset = false, expectedResult = true)
    }

    /** Full optimization pipeline (`-solanaTACMathInt true -solanaTACOptimize 2`) with both builders. */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `narrow non-stack accesses verify through mathint and TAC O2 pipeline`(soundSignedMath: Boolean) {
        fun makeCfg(includeUnwrittenBound: Boolean, unwrittenUpperBound: ULong = 255UL) = SbfTestDSL.makeCFG("narrowOptimizedPipeline") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r6[0, 4] = -1
                r2 = r6[0, 4]
                assert(CondOp.EQ(r2, 0xFFFF_FFFFUL))
                r7 = 0x1234_5678_9ABC_DEF5UL
                r6[8, 1] = r7
                r3 = r6[8, 1]
                assert(CondOp.EQ(r3, 0xF5UL))
                if (includeUnwrittenBound) {
                    r4 = r6[16, 1]
                    assert(CondOp.LE(r4, unwrittenUpperBound))
                }
                r6[24] = r7
                r5 = r6[24]
                assert(CondOp.EQ(r5, r7))
                exit()
            }
        }
        ConfigScope(SolanaConfig.TACSoundSignedMath, soundSignedMath)
            .extend(SolanaConfig.UseTACMathInt, true)
            .extend(SolanaConfig.TACOptLevel, 2)
            .use {
                val defaultPassCfg = makeCfg(includeUnwrittenBound = false).also { it.normalize(); it.verify(true) }
                val optDefault = optimize(levelZeroOptimizations(toTAC(defaultPassCfg), isSatisfyRule = false))
                println(dumpTAC(optDefault))
                Assertions.assertEquals(true, verify(optDefault))
            }

        ConfigScope(SolanaConfig.TACSoundSignedMath, soundSignedMath)
            .extend(SolanaConfig.OptimisticMemset, true)
            .extend(SolanaConfig.UseTACMathInt, true)
            .extend(SolanaConfig.TACOptLevel, 2)
            .use {
                val passCfg = makeCfg(includeUnwrittenBound = true, unwrittenUpperBound = 255UL).also {
                    it.normalize()
                    it.verify(true)
                }
                val optPass = optimize(levelZeroOptimizations(toTAC(passCfg), isSatisfyRule = false))
                Assertions.assertEquals(true, verify(optPass))

                val failCfg = makeCfg(includeUnwrittenBound = true, unwrittenUpperBound = 254UL).also {
                    it.normalize()
                    it.verify(true)
                }
                val optFail = optimize(levelZeroOptimizations(toTAC(failCfg), isSatisfyRule = false))
                Assertions.assertEquals(false, verify(optFail))
            }
    }

    /**
     * Scalar-analysis constant load shortcut (`lhsVal != null`) for narrow read-only globals must
     * return the zero-extended value matching the load width, even if the underlying constant carries
     * high bits (e.g. sign-extended `-1L` for a 4-byte or 1-byte load).
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `narrow constant read-only global load agrees with load width`(soundSignedMath: Boolean) {
        val globalAddr = 0x10000L
        val elf = object : IElfFileView {
            override fun isLittleEndian() = true
            override fun sbpfVersion() = SbpfVersion.SBF
            override fun useDynamicFrames() = false
            override fun isGlobalVariable(address: ElfAddress) = address in globalAddr until globalAddr + 8
            override fun isReadOnlyGlobalVariable(address: ElfAddress) = isGlobalVariable(address)
            override fun getAsConstantString(address: ElfAddress, size: Long) = "\u00FF".repeat(size.toInt())
            // Deliberately return sign-extended -1L to exercise the width-truncation guard in the constant shortcut.
            override fun getAsConstantNum(address: ElfAddress, size: Long): Long? =
                if (isReadOnlyGlobalVariable(address)) { -1L } else { null }
        }
        val globals = GlobalVariables(elf, listOf(SbfGlobalVariable("ro_ones", globalAddr, 8L)))
        val cfg = SbfTestDSL.makeCFG("narrowConstGlobal") {
            bb(0) {
                r1 = globalAddr
                r2 = r1[0, 4]
                assert(CondOp.EQ(r2, 0xFFFF_FFFFUL))
                r3 = r1[4, 1]
                assert(CondOp.EQ(r3, 0xFFUL))
                exit()
            }
        }
        cfg.normalize()
        cfg.verify(true)
        ConfigScope(SolanaConfig.TACSoundSignedMath, soundSignedMath).use {
            val tacProg = toTAC(cfg, globals = globals)
            println(dumpTAC(tacProg))
            Assertions.assertEquals(true, verify(tacProg))
        }
    }

    /**
     * Non-zero non-stack `memset(p, 0xAB, 32)` followed by 1-, 2-, and 4-byte loads:
     * - under `-solanaOptimisticMemset true`, loads return `0xAB`, `0xABAB`, `0xABAB_ABAB`;
     * - under `-solanaOptimisticMemset false`, loads remain nondet (cannot prove `== 0xAB`).
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `non-stack non-zero memset narrow loads follow optimisticMemset`(
        soundSignedMath: Boolean
    ) {
        fun makeMemsetCfg() = SbfTestDSL.makeCFG("nonStackMemsetNarrow") {
            bb(0) {
                r1 = 32
                "__rust_alloc"()
                r6 = r0
                r1 = r6
                r2 = 0xAB
                r3 = 32
                "sol_memset_"()
                r2 = r6[0, 1]
                r3 = r6[8, 2]
                r4 = r6[16, 4]
                assert(CondOp.EQ(r2, 0xABUL))
                assert(CondOp.EQ(r3, 0xABABUL))
                assert(CondOp.EQ(r4, 0xABAB_ABABUL))
                exit()
            }
        }
        // Optimistic memset: exact repeated-byte values on narrow loads.
        verifyUnderConfig(makeMemsetCfg(), soundSignedMath, optimisticMemset = true, expectedResult = true)
        // Default memset: nondet (cannot prove exact byte).
        verifyUnderConfig(makeMemsetCfg(), soundSignedMath, optimisticMemset = false, expectedResult = false)
    }

    /**
     * Store-side truncation keeps raw cell readers (`sol_memcmp_` and `sol_memcpy_`) consistent:
     * `stw -1` and `stw 0xFFFF_FFFF` write identical cell values, so `memcmp` sees equality and
     * copying to the stack via `memcpy` preserves `0xFFFF_FFFF`.
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `narrow store truncation is preserved across memcmp and memcpy`(soundSignedMath: Boolean) {
        val memcmpCfg = SbfTestDSL.makeCFG("narrowStoreMemcmp") {
            bb(0) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = 16
                "__rust_alloc"()
                r7 = r0
                r6[0, 4] = -1
                r8 = 0xFFFF_FFFFUL
                r7[0, 4] = r8
                r1 = r6
                r2 = r7
                r3 = 4
                "sol_memcmp_"()
                assert(CondOp.EQ(r0, 0UL))
                exit()
            }
        }
        ConfigScope(SolanaConfig.WordSize, 4).use {
            verifyUnderConfig(memcmpCfg, soundSignedMath, optimisticMemset = false, expectedResult = true)
        }

        val memcpyCfg = SbfTestDSL.makeCFG("narrowStoreMemcpy") {
            bb(0) {
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r6[0, 4] = -1
                r1 = r10
                BinOp.SUB(r1, 64)
                r2 = r6
                r3 = 4
                "sol_memcpy_"()
                r4 = r10[-64, 4]
                assert(CondOp.EQ(r4, 0xFFFF_FFFFUL))
                exit()
            }
        }
        verifyUnderConfig(memcpyCfg, soundSignedMath, optimisticMemset = false, expectedResult = true)
    }

    /**
     * A narrow stack load reconstructed from a wider slot via `reconstructFromStackBytes` already masks
     * every piece to the load width, so `stackLoad` must not wrap the result in a redundant narrow `Mod`.
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `reconstructed narrow stack load skips redundant mod`(soundSignedMath: Boolean) {
        val narrowModuli = setOf(modz8.modulus, modz16.modulus, modz32.modulus)
        val cfg = SbfTestDSL.makeCFG("reconstructedNarrowStackNoMod") {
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
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset = false) { tacProg ->
            val hasNarrowMod = tacProg.code.values.flatten().any { cmd ->
                (cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs?.contains { e ->
                    e is TACExpr.BinOp.Mod && (e.o2 as? TACExpr.Sym.Const)?.s?.value in narrowModuli
                } == true
            }
            Assertions.assertFalse(hasNarrowMod, "Reconstructed narrow stack load should not emit redundant narrow Mod")
        }
    }

    /**
     * Regression test for Solana Projects CI (`klend`, `stake-deposit-interceptor`, `fluid`, `manifest`,
     * `solana-program-token`): an unwritten non-stack cell read by both a narrow load (`ldxb`/`ldxw`) and
     * `sol_memcpy_zext` (followed by an 8-byte load) must agree under both `-solanaOptimisticMemset false`
     * and `-solanaOptimisticMemset true`.
     */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `narrow non-stack load and sol_memcpy_zext agree on unwritten memory`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("narrowLoadAndMemcpyZextAgree") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                // Read 1-byte cell via ldxb and assume <= 100
                r2 = r6[0, 1]
                assume(CondOp.LE(r2, 100UL))
                // Copy same 1-byte cell via sol_memcpy_zext into stack and read as u64
                r1 = r10
                BinOp.SUB(r1, 64)
                r2 = r6
                r3 = 1
                "sol_memcpy_zext"()
                r4 = r10[-64]
                assert(CondOp.LE(r4, 100UL))
                // Same for 4-byte cell
                r5 = r6[8, 4]
                r1 = r10
                BinOp.SUB(r1, 72)
                r2 = r6
                BinOp.ADD(r2, 8)
                r3 = 4
                "sol_memcpy_zext"()
                r7 = r10[-72]
                assert(CondOp.EQ(r5, r7))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset)
    }

    /**
     * Under `-solanaOptimisticMemset true`, `sol_memcpy_zext` reading from a non-stack non-zero memset
     * must truncate the repeated word to the copy width (`0xAB`, `0xABAB`, `0xABAB_ABAB`).
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `sol_memcpy_zext from non-stack memset truncates under optimisticMemset`(soundSignedMath: Boolean) {
        val cfg = SbfTestDSL.makeCFG("memcpyZextFromMemset") {
            bb(0) {
                r1 = 32
                "__rust_alloc"()
                r6 = r0
                r1 = r6
                r2 = 0xAB
                r3 = 32
                "sol_memset_"()
                r1 = r10
                BinOp.SUB(r1, 64)
                r2 = r6
                r3 = 1
                "sol_memcpy_zext"()
                r4 = r10[-64]
                assert(CondOp.EQ(r4, 0xABUL))
                r1 = r10
                BinOp.SUB(r1, 72)
                r2 = r6
                BinOp.ADD(r2, 8)
                r3 = 2
                "sol_memcpy_zext"()
                r5 = r10[-72]
                assert(CondOp.EQ(r5, 0xABABUL))
                r1 = r10
                BinOp.SUB(r1, 80)
                r2 = r6
                BinOp.ADD(r2, 16)
                r3 = 4
                "sol_memcpy_zext"()
                r7 = r10[-80]
                assert(CondOp.EQ(r7, 0xABAB_ABABUL))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset = true, expectedResult = true)
    }

    /**
     * Under `-solanaOptimisticMemset true`, `sol_memcpy_trunc` (promoted from `r = *(u64*)src;
     * *(u8/16/32*)dst = r`) truncates the cell at offset 0 to its width across all four transfer
     * directions (including `srcV == dstV` under `MemorySplitter.ScalarSingle`), matching unpromoted
     * narrow stores; under default flags it emits no narrow `Mod`.
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `sol_memcpy_trunc truncates narrow copy under optimisticMemset`(
        soundSignedMath: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("memcpyTruncNarrow") {
            bb(0) {
                r7 = 0x1234_5678_9ABC_DEF5UL
                r10[-128] = r7
                // Stack -> stack sol_memcpy_trunc(len = 1)
                r1 = r10
                BinOp.SUB(r1, 64)
                r2 = r10
                BinOp.SUB(r2, 128)
                r3 = 1
                "sol_memcpy_trunc"()
                r4 = r10[-64, 1]
                assert(CondOp.EQ(r4, 0xF5UL))
                // Non-stack -> non-stack sol_memcpy_trunc(len = 4)
                r1 = 16
                "__rust_alloc"()
                r6 = r0
                r1 = 16
                "__rust_alloc"()
                r8 = r0
                r6[0] = r7
                r1 = r8
                r2 = r6
                r3 = 4
                "sol_memcpy_trunc"()
                r5 = r8[0, 4]
                assert(CondOp.EQ(r5, 0x9ABC_DEF5UL))
                // Non-stack -> stack sol_memcpy_trunc(len = 2)
                r1 = r10
                BinOp.SUB(r1, 80)
                r2 = r6
                r3 = 2
                "sol_memcpy_trunc"()
                r9 = r10[-80, 2]
                assert(CondOp.EQ(r9, 0xDEF5UL))
                // Stack -> non-stack sol_memcpy_trunc(len = 1)
                r1 = r8
                BinOp.ADD(r1, 8)
                r2 = r10
                BinOp.SUB(r2, 128)
                r3 = 1
                "sol_memcpy_trunc"()
                r2 = r8[8, 1]
                assert(CondOp.EQ(r2, 0xF5UL))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset = true)
        // ScalarSingle puts both allocations in the same ByteMap (`srcV == dstV`), exercising load-before-havoc/copy.
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset = true, memSplitter = MemorySplitter.ScalarSingle)

        val defaultNoModCfg = SbfTestDSL.makeCFG("memcpyTruncDefaultNoMod") {
            bb(0) {
                "CVT_nondet_u64"()
                r10[-128] = r0
                r1 = r10
                BinOp.SUB(r1, 64)
                r2 = r10
                BinOp.SUB(r2, 128)
                r3 = 4
                "sol_memcpy_trunc"()
                r4 = r10[-64]
                assert(CondOp.EQ(r4, r0))
                exit()
            }
        }
        verifyUnderConfig(defaultNoModCfg, soundSignedMath, optimisticMemset = false) { tacProg ->
            Assertions.assertFalse(tacProg.hasNarrowMod(), "Default sol_memcpy_trunc must not emit narrow Mod")
        }
    }

    /**
     * Regression test for `solana-program-token-audit` (`equiv_*_checked`):
     * reading an unwritten narrow non-stack byte directly (`ldxb`, zero-copy) must agree with copying
     * that byte through a stack struct (`ldxb` -> `stxb` -> `ldxb`, unpacked) under both default and
     * `-solanaOptimisticMemset true` configurations.
     */
    @ParameterizedTest
    @CsvSource("false, false", "false, true", "true, false", "true, true")
    fun `zero-copy narrow load agrees with unpacked narrow store round-trip`(
        soundSignedMath: Boolean,
        optimisticMemset: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("zeroCopyVsUnpackedNarrow") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                r2 = r6[0, 1]
                r10[-64, 1] = r2
                r3 = r10[-64, 1]
                assert(CondOp.EQ(r2, r3))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset)
    }

    /**
     * Non-constant register narrow stores truncate to their width under `-solanaOptimisticMemset true`,
     * and emit no narrow `Mod` under default flags (staying symmetric with untruncated narrow loads).
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `non-constant register narrow store follows optimisticMemset`(
        soundSignedMath: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("nonConstRegNarrowStore") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                "CVT_nondet_u64"()
                r7 = r0
                r6[0, 1] = r7
                r2 = r6[0, 1]
                r3 = r7
                BinOp.AND(r3, 0xFF)
                assert(CondOp.EQ(r2, r3))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset = true, expectedResult = true)

        val defaultNoModCfg = SbfTestDSL.makeCFG("nonConstRegNarrowStoreDefault") {
            bb(0) {
                r1 = 64
                "__rust_alloc"()
                r6 = r0
                "CVT_nondet_u64"()
                r7 = r0
                r6[0, 1] = r7
                r2 = r6[0, 1]
                assert(CondOp.EQ(r2, r7))
                exit()
            }
        }
        verifyUnderConfig(defaultNoModCfg, soundSignedMath, optimisticMemset = false, expectedResult = true) { tacProg ->
            Assertions.assertFalse(
                tacProg.hasNarrowMod(),
                "Default non-constant register narrow store must not emit narrow Mod"
            )
        }
    }

    /**
     * Deliberate default-model check for `spl-token-2022` (`solana-program-library-private`,
     * `rule_process_thaw_account`): a plain 4-byte stack load (`ldxw`) of a cell copied from a non-stack
     * `ByteMap` via `sol_memcpy_` emits no narrow `Mod` under default flags (keeping narrow/wide cell
     * reads correlated for `-solanaOptimisticMemcmp`, rather than truncating away upper bytes of the word cell).
     */
    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `default narrow stack load of memcpy cell emits no narrow mod`(
        soundSignedMath: Boolean
    ) {
        val cfg = SbfTestDSL.makeCFG("narrowStackLoadOfMemcpyNoMod") {
            bb(0) {
                r1 = 32
                "__rust_alloc"()
                r6 = r0
                // Copy 32 bytes from r6 into a 4-byte-aligned (non-8-byte-aligned) stack slice (r10 - 124)
                r1 = r10
                BinOp.SUB(r1, 124)
                r2 = r6
                r3 = 32
                "sol_memcpy_"()
                // Plain 4-byte stack load (not tagged NARROWED_LOAD)
                r8 = r10[-124, 4]
                r4 = r10[-124, 4]
                assert(CondOp.EQ(r8, r4))
                exit()
            }
        }
        verifyUnderConfig(cfg, soundSignedMath, optimisticMemset = false) { tacProg ->
            Assertions.assertFalse(
                tacProg.hasNarrowMod(),
                "Plain narrow stack load after memcpy must not emit narrow Mod under default flags"
            )
        }
    }
}
