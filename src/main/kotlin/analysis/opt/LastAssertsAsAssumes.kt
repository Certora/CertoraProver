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

package analysis.opt

import algorithms.getReachable
import algorithms.strictlyDominates
import algorithms.topologicalOrder
import analysis.CmdPointer
import analysis.LTACCmd
import analysis.maybeNarrow
import com.certora.collect.*
import config.Config
import datastructures.add
import datastructures.buildMultiMap
import datastructures.stdcollections.*
import smt.CoverageInfoEnum
import tac.MetaKey
import tac.NBId
import utils.*
import vc.data.*
import verifier.PatchingProgramWrapper

/**
 * `assert c`  ~~>  `assume !c; assert false`     (when no other assert is reachable from this one)
 *
 * A run that passes a last assert fails nothing later, so only the runs that fail it matter. Not done for a partial
 * program ([coiOptimizations] off), which may get more asserts, nor with coverage info, where the assert has to stay
 * in the unsat core as a command of the spec.
 *
 * In a program that keeps the call trace, a [CONDITION] annotation before the assume says what the assert's
 * condition was.
 *
 * In a program that keeps the naming annotations (one that is dumped), a [CLAIM] annotation says it:
 * the assume itself does not last, since the intervals rewriter erases assumes and writes its own.
 */
object LastAssertsAsAssumes {

    /** The condition of a last assert, and the [operands] of the CVL expression it was compiled from. */
    @KSerializable
    @Treapable
    data class Condition(val cond: TACSymbol.Var, val operands: List<TACSymbol.Var>) :
        AmbiSerializable, TransformableVarEntityWithSupport<Condition> {
        override val support: Set<TACSymbol.Var> get() = operands.toSet() + cond
        override fun transformSymbols(f: (TACSymbol.Var) -> TACSymbol.Var) = Condition(f(cond), operands.map(f))
    }

    val CONDITION = MetaKey<Condition>("last.assert.condition")

    /**
     * Before a rewritten last assert, in a program that [keepsNamingAnnotations]: the variable the assert claimed
     * (no operands). The annotation is a use of the variable, so its definition stays in the program, and a reader of
     * a dump finds there what the `assert false` after it claims.
     */
    val CLAIM = MetaKey<Condition>("last.assert.claim")

    private fun TACCmd.Simple.isNonTrivialAssert() =
        this is TACCmd.Simple.AssertCmd && o != TACSymbol.True

    /** The asserts of [code] that can't reach any other assert; `assert true` does not count as an assert. */
    fun lastAsserts(code: CoreTACProgram): List<LTACCmd> {
        val g = code.analysisCache.graph
        // sinks first; a bad block has an assert or reaches one
        val badBlocks = mutableSetOf<NBId>()
        return topologicalOrder(g.blockSucc).mapNotNull { b ->
            if (g.succ(b).any { it in badBlocks }) {
                badBlocks += b
                return@mapNotNull null
            }
            g.lcmdSequence(b, reverse = true)
                .firstOrNull { it.cmd.isNonTrivialAssert() }
                ?.also { badBlocks += b }
        }
    }

    fun rewrite(code: CoreTACProgram): CoreTACProgram {
        if (!code.coiOptimizations || Config.CoverageInfoMode.get() != CoverageInfoEnum.NONE) {
            return code
        }
        val toNegate = lastAsserts(code).mapNotNull { assert ->
            assert.maybeNarrow<TACCmd.Simple.AssertCmd>()?.takeIf { it.cmd.o is TACSymbol.Var }
        }
        if (toNegate.isEmpty()) {
            return code
        }
        val g = code.analysisCache.graph

        // the operands of the CVL expression behind the condition of each assert that gets a [CONDITION] annotation
        val candidates: Map<CmdPointer, Set<TACSymbol.Var>> = if (code.destructiveOptimizations) {
            emptyMap()
        } else {
            val expOperands = buildMultiMap {
                for ((_, cmd) in g.commands) {
                    val lhs = cmd.getLhs() ?: continue
                    cmd.meta[TACMeta.CVL_EXP]?.getOperands()?.forEach { op -> (op.out as? TACSymbol.Var)?.let { add(lhs, it) } }
                }
            }
            toNegate
                .filter { TACMeta.IGNORE_IN_CALLTRACE !in it.cmd.meta }
                .associate { (ptr, assert) ->
                    val cond = assert.o as TACSymbol.Var
                    ptr to getReachable(cond, expOperands) - cond
                }
        }

        // the definitions of those operands only
        val defSites = candidates.values.flatten().toSet().let { wanted ->
            runIf(wanted.isNotEmpty()) {
                buildMultiMap {
                    for ((ptr, cmd) in g.commands) {
                        cmd.getModifiedVar()?.takeIf { it in wanted }?.let { add(it, ptr) }
                    }
                }
            }.orEmpty()
        }

        /**
         * Whether every path from the root to [ptr] defines this variable, possibly by different definitions (one in
         * each arm of a branch). The metas may name variables that the program no longer defines (a pass dropped a
         * definition that only metas used), or defines only on some paths to [ptr] (a short-circuited operand); reading
         * them in the annotation would be a use before a definition.
         */
        fun TACSymbol.Var.isDefinedAt(ptr: CmdPointer): Boolean {
            val defs = defSites[this].orEmpty()
            // the usual case, and the only one within [ptr]'s block: one definition on every path
            if (defs.any { g.domination.strictlyDominates(it, ptr) }) {
                return true
            }
            // otherwise walk back from [ptr]'s block: a path that enters a defining block from above passes the
            // definition before leaving it, so it stops there, and a path that gets to the root has none
            val defBlocks = defs.mapToSet { it.block }
            val seen = mutableSetOf<NBId>()
            val work = ArrayDeque<NBId>()
            work += g.pred(ptr.block)
            if (work.isEmpty()) {
                return false
            }
            while (work.isNotEmpty()) {
                val b = work.removeLast()
                if (b in defBlocks || !seen.add(b)) {
                    continue
                }
                val preds = g.pred(b)
                if (preds.isEmpty()) {
                    return false
                }
                work += preds
            }
            return true
        }

        // the wrapper keeps the assert snippets in step with the asserts
        val patcher = PatchingProgramWrapper(code)
        for ((ptr, assert) in toNegate) {
            val cond = assert.o as TACSymbol.Var
            patcher.replace(
                ptr,
                listOfNotNull(
                    candidates[ptr]?.let { operands ->
                        TACCmd.Simple.AnnotationCmd(CONDITION, Condition(cond, operands.filter { it.isDefinedAt(ptr) }))
                    },
                    runIf(code.keepsNamingAnnotations) {
                        TACCmd.Simple.AnnotationCmd(CLAIM, Condition(cond, listOf()))
                    },
                    TACCmd.Simple.AssumeNotCmd(cond),
                    assert.copy(o = TACSymbol.False)
                )
            )
        }
        return patcher.toCode()
    }
}
