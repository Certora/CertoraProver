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

import datastructures.stdcollections.*
import dwarf.*
import sbf.cfg.*
import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import sbf.dwarf.CallStackLevel
import sbf.dwarf.DWARFCfgEdgeLabel
import sbf.dwarf.SourceVariableDebugInformation
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*
import utils.Range
import utils.SourcePosition

class RemoveUselessDefinitionsTest{

    @Test
    fun test01() {
        println("====== TEST 1  =======")
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                BinOp.ADD(r10, 4096)
                r1 = r10[-56]
                r2 = 5
                exit()
            }
        }
        println("Before transformation\n$cfg")
        removeUselessDefinitions(cfg)
        println("After transformation\n$cfg")
    }

    @Test
    fun test02() {
        println("====== TEST 2  =======")
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                BinOp.ADD(r10, 4096)
                r1 = r10[-56]
                r2 = r1
                exit()
            }
        }
        println("Before transformation\n$cfg")
        removeUselessDefinitions(cfg)
        println("After transformation\n$cfg")
    }

    /**
     * A load only the debugger reads is removed (the debugger's reads are not uses), and so is the debugger's
     * reading of it: without the load the register holds an older value.
     */
    @Test
    fun `removing a definition drops the debugger's reads of it`() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                BinOp.ADD(r10, 4096)
                r1 = r10[-56]
                exit()
            }
        }
        val rule = Subprogram("rule", "rule", listOf(), SourceRange("src/lib.rs", 1UL), listOf(), listOf())
        val amountInR1 = DWARFCfgEdgeLabel.VariableBecomingLive(
            CallStackLevel.create(setOf(rule), null),
            SourceVariableDebugInformation("amount", RustType.U64, AddressRange(0UL, 8UL), listOf(DWARFOperation.Register(1U)))
        )
        val step = DWARFCfgEdgeLabel.DebugStep(Range.Range("src/lib.rs", SourcePosition(3U, 0U), SourcePosition(3U, 3U)))
        val b = cfg.getMutableBlock(Label.Address(0))!!
        b.add(2, SbfInstruction.Debug(
            setOf(Value.Reg(SbfRegister.R1)),
            MetaData(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS to listOf(amountInR1, step))
        ))

        removeUselessDefinitions(cfg)
        println("After transformation\n$cfg")

        Assertions.assertEquals(0, b.getInstructions().count { it is SbfInstruction.Mem })
        val debug = b.getInstructions().filterIsInstance<SbfInstruction.Debug>().single()
        Assertions.assertEquals(listOf(step), debug.metaData.getVal(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS))
        Assertions.assertEquals(setOf<Value.Reg>(), debug.readRegisters)
    }
}
