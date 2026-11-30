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

import datastructures.stdcollections.*
import sbf.analysis.AnalysisRegisterTypes
import sbf.analysis.IAnalysis
import sbf.domains.*
import sbf.dwarf.DWARFCfgEdgeLabel
import sbf.sbfLogger
import utils.*

/**
 * Move memory loads closer to its use if its use is a value to be stored within the same block.
 *
 * This transformation is useful before `PromoteStoresToMemcpy`.
 *
 * For instance, given this code:
 * ```
 *   r1 := *(u64 *) (r10 + -32)
 *   r2 := *(u64 *) (r10 + -360)
 *   *(u64 *) (r2 + 16) := r1
 * ```
 *
 * we transform it into:
 *
 * ```
 *   r2 := *(u64 *) (r10 + -360)
 *   r1 := *(u64 *) (r10 + -32)
 *   *(u64 *) (r2 + 16) := r1
 * ```
 * The transformation does not invalidate [scalarAnalysis] since [scalarAnalysis] only contains
 * invariants at the basic block boundaries and this transformation is intra-block.
 *
 * @param [cfg] The CFG to be transformed
 * @param [scalarAnalysis] Scalar invariants
 *
 **/
fun <D, TNum: INumValue<TNum>, TOffset: IOffset<TOffset>> reorderLoads(
    cfg: MutableSbfCFG,
    scalarAnalysis: IAnalysis<D>,
    maxNumOfReorderedLoadsPerBlock: Int = 10 // To avoid unexpected non-termination
) where D: AbstractDomain<D>, D: ScalarValueProvider<TNum, TOffset> {

    sbfLogger.debug { "Started reordering of load instructions" }
    var totalReorderedLoads = 0
    for (b in cfg.getMutableBlocks().values) {
        // For each block we reorder loads until no more changes.
        // We do it in this way because `types` might be invalidated after each reordering.
        var change = true
        var i = 0
        while (change && i < maxNumOfReorderedLoadsPerBlock) {
            change = false
            val types = AnalysisRegisterTypes(scalarAnalysis)
            findReordering(b, types)?.let { (loadLocInst, storeLocInst) ->
                // Do the actual transformation: remove the load and add it before the store
                b.replaceInstructions(moveLoad(b.getInstructions(), loadLocInst.pos, storeLocInst.pos))

                change = true
                totalReorderedLoads++
            }
            i++
        }
    }
    sbfLogger.debug {
        "Finished reordering of load instructions. " +
        "Total number of reordered loads=$totalReorderedLoads"
    }
}

/**
 * Given a block [b] returns the **first** pair of load and store instruction such that the load instruction can be moved
 * right before the store instruction.
 */
private fun<D, TNum: INumValue<TNum>, TOffset: IOffset<TOffset>> findReordering(
    b: SbfBasicBlock,
    types: AnalysisRegisterTypes<D,TNum, TOffset>
): Pair<LocatedSbfInstruction, LocatedSbfInstruction>?
where D: AbstractDomain<D>, D: ScalarValueProvider<TNum, TOffset>{

    for (locInst in b.getLocatedInstructions()) {
        val loadInst = locInst.inst

        if (loadInst !is SbfInstruction.Mem || !loadInst.isLoad) {
            continue
        }

        val lhs = loadInst.value
        check(lhs is Value.Reg)

        val loadAccess = normalizeLoadOrStore(locInst, types)
        if (loadAccess.region != MemAccessRegion.STACK) {
            continue
        }
        val nextUse = getNextUseInterBlock(b, locInst.pos + 1, lhs)
        if (nextUse == null ||
            nextUse.label != b.getLabel() ||   // must be same block
            nextUse.pos == locInst.pos + 1) {  // skip consecutive
            continue
        }
        val storeInst = nextUse.inst
        if (storeInst !is SbfInstruction.Mem || storeInst.isLoad || storeInst.value != lhs) {
            continue
        }
        val storeAccess = normalizeLoadOrStore(nextUse, types)
        if (storeAccess.region != MemAccessRegion.STACK) {
            continue
        }

        /**
         * At this point, we have a load from stack whose lhs is stored into the stack within the same block.
         * We also know that `lhs`, which is a register, is not overwritten in between (guaranteed by `getNextUseInterBlock`)
         */
        if (canLoadBeReordered(b, locInst, nextUse, loadInst)) {
            return locInst to nextUse
        }

    }
    return null
}

private fun canLoadBeReordered(
    b: SbfBasicBlock,
    from: LocatedSbfInstruction,
    to: LocatedSbfInstruction,
    loadInst: SbfInstruction.Mem
): Boolean
{
    return b.getLocatedInstructions().subList(from.pos+1, to.pos).none {
        val inst = it.inst
        // forbid if the base register is overwritten
        inst.writeRegister.contains(loadInst.access.base) ||
            // forbid if any store occurs
            (inst is SbfInstruction.Mem && !inst.isLoad)
    }
}

/**
 * [insts] with the load at [load] moved right before the store at [store].
 *
 * The debugger's variables in between that read the loaded register describe the loaded value (DWARF puts the variable
 * there from the load on): they go after the load, in a `Debug` of their own, and the rest of their edge (frame pushes
 * and pops, source steps, other variables) stays where it was. A variable with a frame push or pop after it on the way
 * stays too: moved, it would land in another frame. Left before the load it reads the previous value, which
 * [sbf.dwarf.DebugRegisterProvenance] then drops.
 */
private fun moveLoad(insts: List<SbfInstruction>, load: Int, store: Int): List<SbfInstruction> {
    val loaded = (insts[load] as SbfInstruction.Mem).value
    val between = insts.subList(load + 1, store)
    fun SbfInstruction.labels() =
        (this as? SbfInstruction.Debug)?.metaData?.getVal(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS).orEmpty()
    fun DWARFCfgEdgeLabel.isScope() = this is DWARFCfgEdgeLabel.ScopeStart || this is DWARFCfgEdgeLabel.ScopeEnd

    // the labels with no frame push or pop after them before the store
    val free = mutableSetOf<Pair<Int, Int>>()
    var scopeAfter = false
    for (i in between.indices.reversed()) {
        val labels = between[i].labels()
        for (j in labels.indices.reversed()) {
            if (labels[j].isScope()) {
                scopeAfter = true
            } else if (!scopeAfter) {
                free += i to j
            }
        }
    }

    val stay = mutableListOf<SbfInstruction>()
    val after = mutableListOf<SbfInstruction>()
    fun SbfInstruction.Debug.with(labels: List<DWARFCfgEdgeLabel>) = SbfInstruction.Debug(
        labels.flatMapToSet { it.usedRegisters() },
        metaData + (SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS to labels)
    )
    for ((i, inst) in between.withIndex()) {
        val labels = inst.labels()
        val moving = labels.indices.filter { j -> (i to j) in free && loaded in labels[j].usedRegisters() }
        if (inst !is SbfInstruction.Debug || moving.isEmpty()) {
            stay += inst
            continue
        }
        val left = labels.filterIndexed { j, _ -> j !in moving }
        if (left.isNotEmpty()) {
            stay += inst.with(left)
        }
        after += inst.with(moving.map { labels[it] })
    }
    return insts.subList(0, load) + stay + insts[load] + after + insts.subList(store, insts.size)
}
