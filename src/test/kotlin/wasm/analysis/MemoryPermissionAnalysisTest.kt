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

package wasm.analysis

import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import verifier.EncodedRule
import wasm.WasmEntryPoint.wasmToTAC
import wasm.WasmTestFixture
import wasm.analysis.memory.IMemoryPartitions.*
import wasm.analysis.memory.IMemoryPartitions.Permission.*
import wasm.certoraAssert
import wasm.host.NullHost
import wasm.analysis.memory.MemoryPartitionAnalysis
import wasm.wat.*
import java.math.BigInteger

class MemoryPermissionAnalysisTest: WasmTestFixture() {
    override val host = NullHost

    private val MAX_ADDR: Long = 1L shl 32

    private fun analyzePermissions(entry: String, f: WatModuleBuilder.() -> Unit): MemoryPartitionAnalysis =
        analyzePermissions(entry, watModule {
            memory("default", 65536)
            f()
        })

    /** As [analyzePermissions], given a `memset`, which the builtin summarizer replaces with a `ByteLongCopy`. */
    private fun analyzePermissionsWithMemset(f: WatModuleBuilder.(memset: WatFunc<i32>) -> Unit): MemoryPartitionAnalysis {
        val wat = watModule {
            memory("default", 65536)
            val memset = func(WatLocal(i32, "dst"), WatLocal(i32, "value"), WatLocal(i32, "len"), i32, name = "memset")
                .implement { (dst, _, _) -> returnResult(dst) }
            f(memset)
        }
        // The DSL names an internal function `$f<name>`; the summarizer matches `$memset`.
        return analyzePermissions("entry", wat.replace("\$fmemset", "\$memset"))
    }

    private fun analyzePermissions(entry: String, wat: String): MemoryPartitionAnalysis {
        val wasmFile = watToWasm(wat)
        val tac = wasmToTAC(wasmFile.toFile(), setOf(entry), NullHost, optimize = false)
            .single()
            .let { it.getOrNull() ?: error("wasmToTAC did not produce a rule as expected") }.code

        return tac.analysisCache[MemoryPartitionAnalysis]
    }

    private fun MemoryPartitionAnalysis.assertPerm(lo: Long, hi: Long, expect: Permission) =
        assertPerm(BigInteger.valueOf(lo), BigInteger.valueOf(hi), expect)

    private fun MemoryPartitionAnalysis.assertPerm(lo: BigInteger, hi: BigInteger, expect: Permission) {
        Assertions.assertEquals(expect, permission(lo, hi))
    }

    @Test
    fun oneRegionRO() {
        val perm = analyzePermissions("entry") {
            func(exportName = "entry", r = i32).implement {
                certoraAssert(i32(1))
                returnResult(i32.load(i32(100)))
            }
        }

        perm.assertPerm(0, MAX_ADDR, ReadOnly)
    }

    @Test
    fun oneWrite() {
        val perm = analyzePermissions("entry") {
            func(exportName = "entry").implement {
                i32.store(i32(100), i32(1))
                certoraAssert(i32(1))
            }
        }

        perm.assertPerm(0, MAX_ADDR, ReadWrite)
        perm.assertPerm(0, 99, ReadOnly)
        perm.assertPerm(104, MAX_ADDR, ReadOnly)
    }

    @Test
    fun twoWrites() {
        val perm = analyzePermissions("entry") {
            func(exportName = "entry", r = i32).implement {
                val r = i32.load(i32(20))
                i32.store(i32(104), i32(1))
                i32.store(i32(108), i32(2))
                certoraAssert(i32(1))
                returnResult(r)
            }
        }

        perm.assertPerm(0, MAX_ADDR, ReadWrite)
        perm.assertPerm(100, MAX_ADDR, ReadWrite)
        perm.assertPerm(0, 103, ReadOnly)
        perm.assertPerm(104, 107, ReadWrite)
        perm.assertPerm(108, 111, ReadWrite)
        perm.assertPerm(104, 111, ReadWrite)
        perm.assertPerm(112, MAX_ADDR, ReadOnly)
    }

    @Test
    fun twoWrites64() {
        val perm = analyzePermissions("entry") {
            func(exportName = "entry", r = i32).implement {
                val r = i32.load(i32(20))
                i64.store(i32(104), i64(1))
                i64.store(i32(112), i64(2))
                certoraAssert(i32(1))
                returnResult(r)
            }
        }

        perm.assertPerm(0, MAX_ADDR, ReadWrite)
        perm.assertPerm(100, MAX_ADDR, ReadWrite)
        perm.assertPerm(0, 103, ReadOnly)
        perm.assertPerm(104, 111, ReadWrite)
        perm.assertPerm(107, 119, ReadWrite)
        perm.assertPerm(120, MAX_ADDR, ReadOnly)
    }

    @Test
    fun branch() {
        val perm = analyzePermissions("entry") {
            func(exportName = "entry", r = i32).implement {
                val r = i32.load(i32(0))
                loop {
                    block {
                        i32.store(i32(100), i32(0))
                        branchIf(i32.load(i32(200)))
                        i64.store(i32(200), i64(0))
                    }
                }
                i64.store(i32(300), i64(0))
                block {
                    branchIf(i32.load(i32(300)))
                    i64.store(i32(308), i64(0))
                }
                certoraAssert(i32(1))
                returnResult(r)
            }
        }
        perm.apply {
            assertPerm(0, 99, ReadOnly)
            assertPerm(100, 104, ReadWrite)
            assertPerm(105, 199, ReadOnly)
            assertPerm(200, 207, ReadWrite)
            assertPerm(208, 299, ReadOnly)
            assertPerm(300, 307, ReadWrite)
            assertPerm(308, 315, ReadWrite)
            assertPerm(316, MAX_ADDR, ReadOnly)
        }
    }

    @Test
    fun storeThroughSpilledPointer() {
        // A pointer spilled to a stack slot and loaded back, as the soroban-sdk's `Zip` marshalling
        // loops do: the store through it writes only where the pointer points.
        val perm = analyzePermissions("entry") {
            func(exportName = "entry").implement {
                i32.store(i32(200), i32(300))
                val p = i32.load(i32(200))
                i32.store(p, i32(7))
                certoraAssert(i32(1))
            }
        }
        perm.apply {
            assertPerm(0, 199, ReadOnly)
            assertPerm(200, 203, ReadWrite)
            assertPerm(204, 299, ReadOnly)
            assertPerm(300, 303, ReadWrite)
            assertPerm(304, MAX_ADDR, ReadOnly)
        }
    }

    @Test
    fun storeThroughUnwrittenSlot() {
        // Nothing was stored at 200, so the pointer loaded from it can be anything.
        val perm = analyzePermissions("entry") {
            func(exportName = "entry").implement {
                val p = i32.load(i32(200))
                i32.store(p, i32(7))
                certoraAssert(i32(1))
            }
        }
        perm.assertPerm(1000, MAX_ADDR, ReadWrite)
    }

    @Test
    fun storeThroughOverwrittenSpilledPointer() {
        // A store somewhere in [200, 203] may overwrite the spilled pointer, so the pointer loaded
        // afterwards can be anything.
        val perm = analyzePermissions("entry") {
            func(exportName = "entry").implement {
                i32.store(i32(200), i32(300))
                val q = i32.load(i32(400))
                i32.store((q and i32(3)) + i32(200), i32(0))
                val p = i32.load(i32(200))
                i32.store(p, i32(7))
                certoraAssert(i32(1))
            }
        }
        perm.assertPerm(1000, MAX_ADDR, ReadWrite)
    }

    @Test
    fun storeThroughSpilledPointerJustPastACopy() {
        // A one-byte copy at 203 writes only 203, so the pointer spilled at 204 survives it.
        val perm = analyzePermissionsWithMemset { memset ->
            func(exportName = "entry").implement {
                i32.store(i32(204), i32(300))
                memset(i32(203), i32(0), i32(1))
                val p = i32.load(i32(204))
                i32.store(p, i32(7))
                certoraAssert(i32(1))
            }
        }
        perm.apply {
            assertPerm(0, 202, ReadOnly)
            assertPerm(203, 203, ReadWrite)
            assertPerm(204, 207, ReadWrite)
            assertPerm(208, 299, ReadOnly)
            assertPerm(300, 303, ReadWrite)
            assertPerm(304, MAX_ADDR, ReadOnly)
        }
    }

    @Test
    fun storeThroughSpilledPointerUnderAnEmptyCopy() {
        // A copy of length 0 writes nothing, so the pointer spilled where it points survives it.
        val perm = analyzePermissionsWithMemset { memset ->
            func(exportName = "entry").implement {
                i32.store(i32(200), i32(300))
                memset(i32(200), i32(0), i32(0))
                val p = i32.load(i32(200))
                i32.store(p, i32(7))
                certoraAssert(i32(1))
            }
        }
        perm.apply {
            assertPerm(0, 199, ReadOnly)
            assertPerm(200, 203, ReadWrite)
            assertPerm(204, 299, ReadOnly)
            assertPerm(300, 303, ReadWrite)
            assertPerm(304, MAX_ADDR, ReadOnly)
        }
    }

}
