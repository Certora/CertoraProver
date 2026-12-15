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

import algorithms.TarjanSCCFinding
import datastructures.stdcollections.*
import sbf.disassembler.Label
import sbf.sbfLogger
import utils.*

/** How many times its original block count a CFG may grow to before [makeLoopsReducible] stops */
private const val MAX_GROWTH = 4

/**
 * Copies blocks of [cfg] until each of its loops has a single entry block.
 *
 * LLVM can rotate a loop so that the code before it jumps into the middle of the loop as well as to its top. No block of
 * such a loop dominates the others, so it has no back edge, the loop analysis finds no loop in it, and the TAC unroller
 * leaves it in place. The first pass after unrolling that needs an acyclic program then fails.
 *
 * One entry of a loop stays its header. The blocks each other entry reaches without passing through the header are
 * copied, and the edges from outside the loop into them now go to the copies. A copy leaves the loop only through the
 * header, so the original blocks are no longer entered from outside the loop. Loops nested in a loop body are handled
 * the same way.
 *
 * The program is unchanged: each path through the copies is a path through the originals. So when the CFG grows past
 * [MAX_GROWTH] times its size, the pass stops and leaves the loops it has not split yet. This runs on every function,
 * reached by a rule or not, and `bmcUnroll` reports such a loop if a rule does reach it.
 *
 * The entry block of [cfg] must have no predecessors, as [SbfCFG.normalize] ensures. A loop through the entry block
 * would have no entry that this pass can see.
 */
fun makeLoopsReducible(cfg: MutableSbfCFG) {
    check(cfg.getEntry().getPreds().isEmpty()) {
        "${cfg.getName()}: makeLoopsReducible needs an entry block without predecessors"
    }
    val maxBlocks = cfg.getBlocks().size * MAX_GROWTH
    while (true) {
        val loop = findMultiEntryLoop(cfg, cfg.getBlocks().keys) ?: return
        splitLoop(cfg, loop)
        if (cfg.getBlocks().size > maxBlocks) {
            sbfLogger.warn {
                "${cfg.getName()}: stopped making its loops single-entry after it grew past $maxBlocks blocks"
            }
            return
        }
    }
}

/** A loop that is entered at more than one of its [blocks], the [entries] */
private class MultiEntryLoop(val blocks: Set<Label>, val entries: List<Label>)

/** The first loop of [cfg] within [scope] that has more than one entry, looking into each single-entry loop's body */
private fun findMultiEntryLoop(cfg: SbfCFG, scope: Set<Label>): MultiEntryLoop? {
    val graph = scope.associateWith { label ->
        checkNotNull(cfg.getBlock(label)).getSuccs().mapNotNullTo(mutableSetOf()) { succ ->
            succ.getLabel().takeIf { it in scope }
        }
    }
    for (scc in TarjanSCCFinding.tarjanSCCFinding(graph)) {
        val isLoop = scc.size > 1 || scc.single() in checkNotNull(graph[scc.single()])
        if (!isLoop) {
            continue
        }
        val entries = scc.filter { label ->
            checkNotNull(cfg.getBlock(label)).getPreds().any { it.getLabel() !in scc }
        }
        if (entries.size > 1) {
            return MultiEntryLoop(scc, entries)
        }
        // The entry block has no predecessors, so a loop with no entry is unreachable, and so is its body
        entries.singleOrNull()?.let { header ->
            findMultiEntryLoop(cfg, scc - header)?.let { return it }
        }
    }
    return null
}

/** The blocks of [loop] that [entry] reaches without passing through [header] */
private fun regionOf(cfg: SbfCFG, loop: MultiEntryLoop, header: Label, entry: Label): Set<Label> {
    val region = mutableSetOf<Label>()
    val worklist = arrayDequeOf(entry)
    while (worklist.isNotEmpty()) {
        val label = worklist.removeLast()
        if (label == header || label !in loop.blocks || !region.add(label)) {
            continue
        }
        checkNotNull(cfg.getBlock(label)).getSuccs().forEach { worklist.add(it.getLabel()) }
    }
    return region
}

/** Leaves [loop] entered only at its header, the entry that leaves the fewest blocks to copy */
private fun splitLoop(cfg: MutableSbfCFG, loop: MultiEntryLoop) {
    fun regionToCopy(header: Label) =
        loop.entries.filter { it != header }.flatMapTo(mutableSetOf()) { regionOf(cfg, loop, header, it) }

    val region = loop.entries.map(::regionToCopy).minBy { it.size }
    val copyOf = region.associateWith { cfg.refreshLabel(it) }
    fun copyOrSelf(label: Label) = copyOf[label] ?: label
    fun block(label: Label) = checkNotNull(cfg.getMutableBlock(label))
    val predsOutsideLoop = region
        .flatMap { block(it).getMutablePreds() }
        .filter { it.getLabel() !in loop.blocks }
        .distinctBy { it.getLabel() }

    for ((original, copyLabel) in copyOf) {
        val originalBlock = block(original)
        val copy = cfg.getOrInsertBlock(copyLabel)
        originalBlock.getInstructions().forEach { copy.add(it.copyInst()) }
        copy.replaceJumpTargets(originalBlock.getSuccs().associate { it.getLabel() to copyOrSelf(it.getLabel()) })
    }
    for ((original, copyLabel) in copyOf) {
        val copy = block(copyLabel)
        block(original).getSuccs().forEach { copy.addSucc(block(copyOrSelf(it.getLabel()))) }
    }
    for (pred in predsOutsideLoop) {
        val succs = pred.getMutableSuccs().toList()
        pred.replaceJumpTargets(succs.associate { it.getLabel() to copyOrSelf(it.getLabel()) })
        succs.filter { it.getLabel() in copyOf }.forEach { succ ->
            pred.removeSucc(succ)
            pred.addSucc(block(copyOrSelf(succ.getLabel())))
        }
    }

    /**
     * Gives each conditional jump into [b] a block of its own when [b] has several predecessors, as
     * [MutableSbfCFG.lowerBranchesIntoAssume] does. Passes that move instructions of a block with several
     * predecessors into those predecessors, such as [unhoistStoresAndLoads] and [unhoistCalltraceFunctions], rely
     * on each of them going to the block on every path.
     */
    fun splitConditionalEdgesInto(b: MutableSbfBasicBlock) {
        if (b.getPreds().size > 1) {
            b.getMutablePreds()
                .filter { it.getTerminator() is SbfInstruction.Jump.ConditionalJump }
                .forEach { cfg.splitConditionalEdge(it, b) }
        }
    }

    // Each predecessor of an original goes to either the original or its copy, so neither gains a predecessor.
    // Only the blocks the copies jump to without copying them can gain a predecessor, and only the loop exits a
    // conditional one.
    val copyLabels = copyOf.values.toSet()
    copyLabels.flatMap { block(it).getMutableSuccs() }
        .filter { it.getLabel() !in copyLabels }
        .distinctBy { it.getLabel() }
        .forEach(::splitConditionalEdgesInto)
}
