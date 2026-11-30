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

package instrumentation.transformers

import analysis.CmdPointer
import analysis.maybeNarrow
import datastructures.add
import datastructures.mutableMultiMapOf
import datastructures.stdcollections.*
import tac.NBId
import tac.Tag
import utils.*
import vc.data.*
import vc.data.tacexprutil.asVarOrNull

/**
 * Brings the multi-def maps of a program in DSA form to the shape [DSAToSSA] merges: definitions in sibling arms whose
 * one successor `J` has exactly those arms as predecessors, with no read of the map inside an arm. [DSAChecker] also
 * allows three other shapes, which the passes on DSA form ([analysis.opt.BranchAwareSimplifier] and the last
 * optimizations) leave:
 *  - a definition in a leaf block, an arm that was cut, which reaches only the reads after it in that block;
 *  - a join `J` with other predecessors too, and then the map is read only inside its arms;
 *  - at a clean join, a read in an arm after the arm's definition.
 *
 * Each is undone by giving the arm its own name for the map: `m_i` for a fresh `m_i`, or `s` when the definition is a
 * plain copy `m = s`. The reads after the definition in its block read that name instead, and the definition
 *
 *     m = rhs  ~~>  m_i = rhs; m = m_i      (in an arm of a clean join)
 *     m = rhs  ~~>  m_i = rhs               (otherwise; a plain copy is erased)
 *
 * An arm of a clean join that does not read the map stays as it is, and so does a single definition going on when
 * the others are all in leaves, as it is read like a single definition. Scalars are left alone, as [DSAToSSA] is.
 */
object DSANormalizer {
    fun rewrite(p: CoreTACProgram): CoreTACProgram {
        val g = p.analysisCache.graph
        val multiMapWrites = g.commands
            .mapNotNull { it.maybeNarrow<TACCmd.Simple.AssigningCmd.AssignExpCmd>() }
            .filter { it.cmd.lhs.tag is Tag.Map }
            .groupBy { it.cmd.lhs }
            .filterValues { it.size > 1 }
        if (multiMapWrites.isEmpty()) {
            return p
        }

        val patcher = p.toPatchingProgram()
        val defRewrites = mutableMapOf<CmdPointer, List<TACCmd.Simple>>()
        val armReads = mutableMultiMapOf<NBId, ArmRead>()

        fun isLeaf(b: NBId) = g.succ(b).isEmpty()
        fun isReadAfter(ptr: CmdPointer, m: TACSymbol.Var) =
            g.lcmdSequence(ptr.block, low = ptr.pos + 1).any { m in it.cmd.getFreeVarsOfRhsExtended() }

        multiMapWrites.forEachEntry { (m, writes) ->
            val onwards = writes.filterNot { isLeaf(it.ptr.block) }
            val cleanJoin = onwards.size > 1 &&
                g.pred(g.succ(onwards.first().ptr.block).single()) == onwards.mapToSet { it.ptr.block }
            for ((ptr, cmd) in writes) {
                val goesOn = !isLeaf(ptr.block)
                if (goesOn && (onwards.size == 1 || cleanJoin && !isReadAfter(ptr, m))) {
                    continue
                }
                val src = cmd.rhs.asVarOrNull
                val armValue = src ?: patcher.freshTemp(m.tag, "!dsaArm", m.callIndex)
                armReads.add(ptr.block, ArmRead(ptr.pos, m, armValue))
                val keepsMap = goesOn && cleanJoin
                when {
                    src == null && keepsMap ->
                        defRewrites[ptr] = listOf(
                            cmd.copy(lhs = armValue),
                            TACCmd.Simple.AssigningCmd.AssignExpCmd(m, armValue.asSym())
                        )
                    src == null -> defRewrites[ptr] = listOf(cmd.copy(lhs = armValue))
                    !keepsMap -> defRewrites[ptr] = listOf()
                }
            }
        }

        // One walk per arm, as a command may read several maps renamed before it, the definitions among them.
        for ((b, reads) in armReads) {
            val readsAt = reads.groupBy { it.pos }
            val subst = mutableMapOf<TACSymbol.Var, TACSymbol.Var>()
            for ((ptr, cmd) in g.lcmdSequence(b)) {
                val renames = cmd.getFreeVarsOfRhsExtended() containsAny subst.keys
                if (ptr in defRewrites || renames) {
                    val new = (defRewrites[ptr] ?: listOf(cmd)).letIf(renames) { cmds ->
                        cmds.map { c -> c.transformSymbols { subst[it] ?: it } }
                    }
                    if (new.isEmpty()) {
                        patcher.delete(ptr)
                    } else {
                        patcher.replaceCommand(ptr, new)
                    }
                }
                // a plain copy's source may itself be a map renamed earlier in this arm
                readsAt[ptr.pos]?.forEach { subst[it.map] = subst[it.value] ?: it.value }
            }
        }
        return patcher.toCode(p)
    }
}

/** From position [pos] of its arm on, a read of [map] reads [value]. */
private data class ArmRead(val pos: Int, val map: TACSymbol.Var, val value: TACSymbol.Var)
