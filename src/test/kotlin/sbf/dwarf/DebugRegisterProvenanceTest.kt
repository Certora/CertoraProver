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
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package sbf.dwarf

import datastructures.stdcollections.*
import dwarf.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sbf.cfg.*
import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import sbf.testing.SbfTestDSL

class DebugRegisterProvenanceTest {
    private val rule = Subprogram("rule", "rule", listOf(), SourceRange("src/lib.rs", 1UL), listOf(), listOf())

    /** The debugger's "[name] is in [reg] from here on". */
    private fun live(name: String, reg: SbfRegister): SbfInstruction.Debug {
        val label = DWARFCfgEdgeLabel.VariableBecomingLive(
            CallStackLevel.create(setOf(rule), null),
            SourceVariableDebugInformation(
                name, RustType.U64, AddressRange(0UL, 8UL), listOf(DWARFOperation.Register(reg.value.toUShort()))
            )
        )
        return SbfInstruction.Debug(
            setOf(Value.Reg(reg)),
            MetaData(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS to listOf(label))
        )
    }

    private fun SbfInstruction.Debug.names() =
        metaData.getVal(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS).orEmpty()
            .map { (it as DWARFCfgEdgeLabel.VariableBecomingLive).variableInfo.variableName }

    /**
     * `r1 = load; amount is in r1; r2 = load; total is in r2`, the instructions at addresses as in the binary. A pass
     * then removes the load of `r1`: `amount` would show what `r1` held before, so it is dropped; `total` is kept.
     */
    @Test
    fun aVariableWhoseRegisterLostItsDefinitionIsDropped() {
        val cfg = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                BinOp.ADD(r10, 4096)
                r1 = r10[-56]
                r2 = r10[-48]
                exit()
            }
        }
        val b = cfg.getMutableBlock(Label.Address(0))!!
        b.getInstructions().forEachIndexed { i, inst ->
            b.replaceInstruction(i, inst.copyInst(inst.metaData + (SbfMeta.SBF_ADDRESS to 0x1000UL + 8UL * i.toULong())))
        }
        b.add(3, live("total", SbfRegister.R2))
        b.add(2, live("amount", SbfRegister.R1))
        DebugRegisterProvenance.record(cfg)

        b.removeAt(1)
        assertEquals(1, DebugRegisterProvenance.prune(cfg))

        val debugs = b.getInstructions().filterIsInstance<SbfInstruction.Debug>()
        assertEquals(listOf(listOf(), listOf("total")), debugs.map { it.names() })
        assertEquals(setOf<Value.Reg>(), debugs.first().readRegisters)
    }

    /** `r1 = 7; if (r0 == 0) { [x is in r1, if [xInBothArms]] } else { r1 = 9; x is in r1 }; y is in r1`, unrolled. */
    private fun diamondNamingX(xInBothArms: Boolean): List<String> {
        val cfg = SbfTestDSL.makeCFG("entrypoint", normalize = false) {
            bb(0) {
                r1 = 7
                br(CondOp.EQ(r0, 0), 1, 2)
            }
            bb(1) {
                goto(3)
            }
            bb(2) {
                r1 = 9
                goto(3)
            }
            bb(3) {
                r10[-8] = r1
                exit()
            }
        }
        cfg.getMutableBlocks().values.forEachIndexed { k, b ->
            b.getInstructions().forEachIndexed { i, inst ->
                val address = 0x1000UL + 0x100UL * k.toULong() + 8UL * i.toULong()
                b.replaceInstruction(i, inst.copyInst(inst.metaData + (SbfMeta.SBF_ADDRESS to address)))
            }
        }
        if (xInBothArms) {
            cfg.getMutableBlock(Label.Address(1))!!.add(0, live("x", SbfRegister.R1))
        }
        cfg.getMutableBlock(Label.Address(2))!!.add(1, live("x", SbfRegister.R1))
        cfg.getMutableBlock(Label.Address(3))!!.add(0, live("y", SbfRegister.R1))
        DebugRegisterProvenance.record(cfg)

        removeCFGDiamonds(cfg)
        cfg.removeUnreachableBlocks()
        assertEquals(1, cfg.getBlocks().values.sumOf { b -> b.getInstructions().count { it is SbfInstruction.Select } })
        DebugRegisterProvenance.prune(cfg)
        return cfg.getBlocks().values.flatMap { b -> b.getInstructions().filterIsInstance<SbfInstruction.Debug>() }
            .flatMap { it.names() }
    }

    /**
     * Removing the diamond makes `r1 = select(r0 == 0, 7, 9)` and moves the false arm's `Debug` after it. Where only the
     * false arm names `x`, the true path gives `r1` another value than `x`'s: `x` is dropped. `y`, after the join,
     * recorded both definitions and is kept.
     */
    @Test
    fun aFalseArmVariableAfterItsDiamondsSelectIsDropped() {
        assertEquals(listOf("y"), diamondNamingX(xInBothArms = false))
    }

    /** Where both arms name `x` in `r1` (DWARF has it there at the join), the select is `x` on both paths: kept. */
    @Test
    fun aVariableBothArmsNameIsKeptAfterTheSelect() {
        assertEquals(listOf("x", "y"), diamondNamingX(xInBothArms = true))
    }
}
