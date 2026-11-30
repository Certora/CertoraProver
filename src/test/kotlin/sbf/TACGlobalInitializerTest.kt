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
import sbf.analysis.runGlobalInferenceAnalysis
import sbf.callgraph.MutableSbfCallGraph
import sbf.cfg.*
import sbf.disassembler.*
import sbf.domains.MemorySummaries
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test

class TACGlobalInitializerTest {
    /** Mock for the tests **/
    private object MockedElfFileView: IElfFileView {
        override fun isLittleEndian() = true
        override fun sbpfVersion() = SbpfVersion.SBF
        override fun useDynamicFrames() = false
        override fun isGlobalVariable(address: ElfAddress) = (address == 671456L)
        override fun isReadOnlyGlobalVariable(address: ElfAddress) = false
        override fun getAsConstantString(
            address: ElfAddress,
            size: Long
        ): String {
            return when (address) {
                671456L -> "B\"×\u0086ªñ÷{l¦ÿ\u0087®\u009D}õ¦G\u0092é\u0081HA\u008C3á ½?×ú2"
                else -> ""
            }
        }

        override fun getAsConstantNum(
            address: ElfAddress,
            size: Long
        ): Long? = null
    }

    private fun verify(cfg: SbfCFG, expectedResult: Boolean) {
        val globals = GlobalVariables(MockedElfFileView)
        val memSummaries = MemorySummaries()
        val prog = MutableSbfCallGraph(listOf(cfg), setOf(cfg.getName()), globals)
        ConfigScope(SolanaConfig.AggressiveGlobalDetection, true).use {
            ConfigScope(SolanaConfig.AddMemLayoutAssumptions, false).use {
                val newCallgraph = runGlobalInferenceAnalysis(prog, memSummaries)
                val newGlobals = newCallgraph.getGlobals()
                val newCfg = newCallgraph.getCallGraphRootSingleOrFail()
                println(newCfg)
                val tacProg = toTAC(newCfg, globals = newGlobals)
                println(dumpTAC(tacProg))
                Assertions.assertEquals(expectedResult, verify(tacProg))
            }
        }
    }

    private val cfg1 = SbfTestDSL.makeCFG("test1") {
        bb(0) {
            r1 = 32
            "__rust_alloc"()
            r2 = r0
            r1 = 671456
            r3 = r1[0]
            r4 = r2[0]
            assume(CondOp.EQ(r3, r4))
            r3 = r1[8]
            r4 = r2[8]
            assume(CondOp.EQ(r3, r4))
            r3 = r1[16]
            r4 = r2[16]
            assume(CondOp.EQ(r3, r4))
            r3 = r1[24]
            r4 = r2[24]
            assume(CondOp.EQ(r3, r4))

            r4 = r2[0]
            assert(CondOp.EQ(r4, 8932874100621648450))
            r4 = r2[8]
            assert(CondOp.EQ(r4, -757275789396826516))
            r4 = r2[16]
            assert(CondOp.EQ(r4, -8340305312106788954))
            r4 = r2[24]
            assert(CondOp.EQ(r4, 3673485114838409523))
            exit()
        }
    }

    private val cfg2 = SbfTestDSL.makeCFG("test2") {
        bb(0) {
            r1 = 671456
            r2 = r1[0]
            assert(CondOp.EQ(r2, 8932874100621648450))
            r2 = r1[8]
            assert(CondOp.EQ(r2, -757275789396826516))
            r2 = r1[16]
            assert(CondOp.EQ(r2, -8340305312106788954))
            r2 = r1[24]
            assert(CondOp.EQ(r2, 3673485114838409523))
            exit()
        }
    }

    private val cfg2Reversed = SbfTestDSL.makeCFG("test2Reversed") {
        bb(0) {
            r1 = 671456
            r2 = r1[24]
            assert(CondOp.EQ(r2, 3673485114838409523))
            r2 = r1[16]
            assert(CondOp.EQ(r2, -8340305312106788954))
            r2 = r1[8]
            assert(CondOp.EQ(r2, -757275789396826516))
            r2 = r1[0]
            assert(CondOp.EQ(r2, 8932874100621648450))
            exit()
        }
    }

    @Test
    fun test1() {
        verify(cfg1, true)
    }

    @Test
    fun test2() {
        verify(cfg2, true)
    }

    @Test
    fun `initialization does not depend on the order of the reads`() {
        verify(cfg2Reversed, true)
    }

    @Test
    // Test global initialization when the global is accessed via sol_memcmp_ instead of individual loads.
    // r1 points to the global, r2 to heap; after assuming memcmp returns 0 (equal),
    // the heap values must match the global's ELF-initialized content.
    fun test3() {
        val cfg = SbfTestDSL.makeCFG("test3") {
            bb(0) {
                r1 = 32
                "__rust_alloc"()
                r2 = r0
                r1 = 671456
                r3 = 32
                "sol_memcmp_"()
                assume(CondOp.EQ(r0, 0))
                r4 = r2[0]
                assert(CondOp.EQ(r4, 8932874100621648450))
                r4 = r2[8]
                assert(CondOp.EQ(r4, -757275789396826516))
                r4 = r2[16]
                assert(CondOp.EQ(r4, -8340305312106788954))
                r4 = r2[24]
                assert(CondOp.EQ(r4, 3673485114838409523))
                exit()
            }
        }
        verify(cfg, true)
    }

    @Test
    // The global is read one byte at a time and also compared with sol_memcmp_, which reads it in 8-byte words.
    // Its first byte is 0x42, but initializing it for both would store an 8-byte word at the address of that byte.
    fun `global read at different widths by loads and memcmp is not initialized`() {
        val cfg = SbfTestDSL.makeCFG("test4") {
            bb(0) {
                r1 = 32
                "__rust_alloc"()
                r2 = r0
                r1 = 671456
                r3 = 32
                "sol_memcmp_"()
                assume(CondOp.EQ(r0, 0))
                r1 = 671456
                r4 = r1[1, 1]
                assume(CondOp.EQ(r4, 0x22))
                r4 = r1[0, 1]
                assert(CondOp.NE(r4, 0x42))
                exit()
            }
        }
        verify(cfg, false)
    }

    @Test
    // The only load is one byte, and sol_memcmp_ reads the same global in 8-byte words.
    // The first byte is 0x42. An 8-byte word stored at that address would make the load return the whole word,
    // so the assert would be proven.
    fun `a one byte load vetoes an 8 byte memcmp initializer`() {
        val cfg = SbfTestDSL.makeCFG("test5") {
            bb(0) {
                r1 = 32
                "__rust_alloc"()
                r2 = r0
                r1 = 671456
                r3 = 32
                "sol_memcmp_"()
                assume(CondOp.EQ(r0, 0))
                r1 = 671456
                r4 = r1[0, 1]
                assert(CondOp.NE(r4, 0x42))
                exit()
            }
        }
        verify(cfg, false)
    }

    @Test
    // Initializing for the 4-byte read would store the low half of the first word, 2262245954, at offset 0,
    // which the 8-byte load would then return.
    fun `writable global read at mixed widths is not initialized`() {
        val cfg = SbfTestDSL.makeCFG("test6") {
            bb(0) {
                r1 = 671456
                r2 = r1[0]
                r3 = r1[8, 4]
                assume(CondOp.NE(r3, 0))
                assert(CondOp.EQ(r2, 2262245954))
                exit()
            }
        }
        verify(cfg, false)
    }

    @Test
    // The reads end at 8 and 72. The word at offset 0 is stored only when that whole span is initialized.
    fun `writable global longer than 64 bytes is not initialized`() {
        val cfg = SbfTestDSL.makeCFG("test7") {
            bb(0) {
                r1 = 671456
                r2 = r1[0]
                assert(CondOp.EQ(r2, 8932874100621648450))
                r2 = r1[64]
                assume(CondOp.NE(r2, 0))
                exit()
            }
        }
        verify(cfg, false)
    }

    @Test
    // The reads end at 16 and 32, but they are both 8 bytes wide, so the global is initialized in 8-byte words.
    fun `writable global read at aligned offsets that are not consecutive words is initialized`() {
        val cfg = SbfTestDSL.makeCFG("test8") {
            bb(0) {
                r1 = 671456
                r2 = r1[8]
                assert(CondOp.EQ(r2, -757275789396826516))
                r2 = r1[24]
                assert(CondOp.EQ(r2, 3673485114838409523))
                exit()
            }
        }
        verify(cfg, true)
    }

}


