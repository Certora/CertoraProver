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

package sbf.cfg

import sbf.analysis.LivenessAnalysis
import sbf.disassembler.SbfRegister
import datastructures.stdcollections.*
import utils.*

/** Remove useless definitions **/
fun removeUselessDefinitions(cfg: MutableSbfCFG) {
    val liveness = LivenessAnalysis(cfg)
    removeUselessDefinitions(cfg, liveness)
}

fun removeUselessDefinitions(cfg: MutableSbfCFG, liveness: LivenessAnalysis) {
    for ((label, bb) in cfg.getMutableBlocks()) {
        val livenessAfterInst = liveness.getLiveRegistersAtInst(label, before = false)
        val newInsts = mutableListOf<SbfInstruction>()
        var change = false
        // registers whose definition was removed, until they are defined again
        val removed = mutableSetOf<Value.Reg>()
        for (locInst in bb.getLocatedInstructions()) {
            val inst = locInst.inst
            if ((inst is SbfInstruction.Mem && inst.isLoad) ||
                (inst is SbfInstruction.Bin && inst.dst != Value.Reg(SbfRegister.R10))) {
                val liveRegisters = livenessAfterInst[locInst]
                if (liveRegisters != null) {
                    if (inst.writeRegister.intersect(liveRegisters).isEmpty()) {
                        change = true
                        removed += inst.writeRegister
                        continue
                    }
                }
            }
            if (inst is SbfInstruction.Debug && inst.readRegisters.any { it in removed }) {
                // Liveness ignores the debugger's reads, so the definition the debugger reads may be gone. The register
                // then holds an older value, and the debugger would show that value as the variable's value.
                newInsts += inst.withoutReadsOf(removed)
                change = true
            } else {
                newInsts += inst
            }
            removed -= inst.writeRegister
        }
        if (change) {
            bb.replaceInstructions(newInsts)
        }
    }
}

/** This without its variable information that reads [registers]. */
private fun SbfInstruction.Debug.withoutReadsOf(registers: Set<Value.Reg>): SbfInstruction.Debug {
    val labels = metaData.getVal(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS).orEmpty()
        .filter { label -> label.usedRegisters().none { it in registers } }
    return SbfInstruction.Debug(
        labels.flatMapToSet { it.usedRegisters() },
        metaData + (SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS to labels)
    )
}
