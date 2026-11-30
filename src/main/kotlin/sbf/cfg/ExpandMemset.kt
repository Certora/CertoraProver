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

import sbf.SolanaConfig
import sbf.analysis.*
import sbf.callgraph.SolanaFunction
import sbf.disassembler.*
import sbf.domains.*
import datastructures.stdcollections.*
import utils.*

/**
 * `sol_memset_(r1, v, len)` with a known non-zero byte `v` and a known `len` becomes stores of `v` repeated:
 * - on the stack, the memset is replaced by
 *   ```
 *     *(u64 *)(r1 + 8·i) := v·0x0101010101010101    for each whole word i
 *     *(u8 *)(r1 + j)    := v                       for each remaining byte j
 *     havoc(r0)
 *   ```
 *   These are the bytes the memset writes, and the pointer analysis reconstructs or over-approximates a read of
 *   another width, as for any store.
 * - elsewhere, only under [SolanaConfig.optimisticMemset] (off by default), the memset is kept and is preceded by a
 *   store of `v` repeated at each whole word of [SolanaConfig.WordSize]. The memset's TAC encoding writes these
 *   words itself; the stores only give the pointer analysis a field for each, so a later store that overlaps one
 *   of these words havocs it, even if the word is then only read byte by byte, as `memcpy` does. They precede the
 *   memset so that the cells they havoc, such as an unaligned word that one of them overlaps, are written again.
 *
 * A memset of zero is left alone: its TAC encoding is already exact.
 */
fun expandMemset(cfg: MutableSbfCFG, globals: GlobalVariables, memSummaries: MemorySummaries) {
    val sbfTypesFac = ConstantSetSbfTypeFactory(SolanaConfig.ScalarMaxVals.get().toULong())
    val scalarAnalysis = GenericScalarAnalysis(
        cfg,
        globals,
        memSummaries,
        sbfTypesFac,
        CFGTransformScalarDomFac()
    )
    expandMemset(cfg, AnalysisRegisterTypes(scalarAnalysis))
}

private fun <D, TNum, TOffset> expandMemset(cfg: MutableSbfCFG, types: AnalysisRegisterTypes<D, TNum, TOffset>)
    where TNum: INumValue<TNum>,
          TOffset: IOffset<TOffset>,
          D: AbstractDomain<D>, D: ScalarValueProvider<TNum, TOffset> {

    fun constantOf(locInst: LocatedSbfInstruction, r: SbfRegister) =
        (types.typeAtInstruction(locInst, r) as? SbfType.NumType)?.value?.toLongOrNull()

    fun expansion(locInst: LocatedSbfInstruction): List<SbfInstruction>? {
        val inst = locInst.inst
        if (inst !is SbfInstruction.Call || SolanaFunction.from(inst.name) != SolanaFunction.SOL_MEMSET) {
            return null
        }
        // `Deref.offset` is a `Short`, so a longer memset has stores we cannot write
        val len = constantOf(locInst, SbfRegister.R3)
            ?.takeIf { it in 1..minOf(SolanaConfig.TACMaxUnfoldedMemset.get().toLong(), Short.MAX_VALUE.toLong()) }
            ?: return null
        val byte = constantOf(locInst, SbfRegister.R2)?.and(0xff)?.takeIf { it != 0L }
            ?: return null
        val isStack = types.typeAtInstruction(locInst, SbfRegister.R1) is SbfType.PointerType.Stack
        if (!isStack && !SolanaConfig.optimisticMemset()) {
            return null
        }

        val r1 = Value.Reg(SbfRegister.R1)
        fun store(width: Int, offset: Long) =
            SbfInstruction.Mem(
                Deref(width.toShort(), r1, offset.toShort()),
                Value.Imm((0 until width).fold(0UL) { acc, _ -> (acc shl 8) or byte.toULong() }),
                false,
                inst.metaData
            )
        return if (isStack) {
            val words = len / 8
            (0 until words).map { store(8, 8 * it) } +
                (8 * words until len).map { store(1, it) } +
                listOfNotNull(
                    runIf(Value.Reg(SbfRegister.R0) in inst.writeRegister) {
                        SbfInstruction.Havoc(TypedReg(Value.Reg(SbfRegister.R0)), inst.metaData)
                    }
                )
        } else {
            val wordSize = SolanaConfig.WordSize.get()
            val words = len / wordSize
            runIf(words > 0) {
                (0 until words).map { store(wordSize, wordSize * it) } + inst
            }
        }
    }

    for (block in cfg.getMutableBlocks().values) {
        val remap = block.getLocatedInstructions().mapNotNull { l -> expansion(l)?.let { l to it } }.toMap()
        if (remap.isNotEmpty()) {
            block.replaceInstructions(remap)
        }
    }
}
