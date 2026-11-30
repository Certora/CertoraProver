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
import datastructures.MutableReversibleMap
import datastructures.stdcollections.*
import tac.NBId
import utils.*
import vc.data.*
import vc.data.TACCmd.Simple.AssigningCmd.AssignExpCmd
import vc.data.tacexprutil.asSym
import vc.data.tacexprutil.isConst
import vc.data.tacexprutil.isSym
import vc.data.tacexprutil.subs

/**
 * Removes loop assignments `x : = x`
 * Inlines simple assignments `b := a; c := b + 1` => `b := a; c := a + 1`.
 *
 * If [filteringFunctions] of a variable is false, it is never replaced, and if [strict] is true, then it
 * also never replaces other variables.
 *
 * For reasons that are not yet clear, we need [strict] to also imply that we consider only intra-block replacements.
 * Without it, `WeeklyTests/MakerDAO/DAITeleport/TeleportOracleAuth/TeleportOracleAuth.conf` rule `requestMint_revert`
 * fails instead of being verified.
 */
class AssignmentInliner(
    private val code: CoreTACProgram,
    private val filteringFunctions: FilteringFunctions,
    private val strict: Boolean,
) {
    private val g = code.analysisCache.graph
    private val fullDef by lazy { code.analysisCache.strictDef }
    private val patcher = code.toPatchingProgram()

    private fun go(): CoreTACProgram {
        process()
        return patcher.toCodeNoTypeCheck(code)
    }

    private val canBeReplacedWith = MutableReversibleMap<CmdPointer, TACSymbol>()

    /**
     * The variables some command writes other than as its [TACCmd.getModifiedVar] (a summary's or a call's writes).
     * The def analysis does not see these writes, so across blocks a read after one would get the copy's value: a
     * copy into such a variable is never propagated. A [ConditionalBlockSummary] is left out: its summarized blocks
     * stay in the program, and their own assignments are the definitions the def analysis sees.
     */
    private val implicitlyWritten = g.commands.flatMapTo(mutableSetOf()) { (_, cmd) ->
        if ((cmd as? TACCmd.Simple.SummaryCmd)?.summ is ConditionalBlockSummary) {
            emptySet()
        } else {
            cmd.writtenVars() - setOfNotNull(cmd.getModifiedVar())
        }
    }

    private fun process() {
        code.topoSortFw.forEach(::processBlock)
    }

    private fun processBlock(b: NBId) {
        val blockDef = mutableMapOf<TACSymbol.Var, CmdPointer>()

        val quantifiedVars = buildSet {
            g.lcmdSequence(b).forEach { (_, cmd) ->
                cmd.exprs().flatMap { it.subs }.filterIsInstance<TACExpr.QuantifiedFormula>().forEach {
                    addAll(it.quantifiedVars)
                }
            }
        }
        g.lcmdSequence(b).forEach { (ptr, cmd) ->
            val inPlaceVars = cmd.inPlaceVars()

            fun def(ptr: CmdPointer, v: TACSymbol.Var): Set<CmdPointer?>? =
                blockDef[v]
                    ?.let { setOf(it) }
                    ?: runIf(!strict) {
                        fullDef.defSitesOf(v, ptr)
                    }

            val mapper = object : DefaultTACCmdMapper() {
                /** neither the variables [cmd] updates in place nor the quantified variables are replaced */
                override fun mapSymbol(t: TACSymbol) =
                    when {
                        t !is TACSymbol.Var || t in inPlaceVars || t in quantifiedVars -> t
                        else ->
                            def(ptr, t)
                                ?.map { canBeReplacedWith[it] }
                                ?.sameValueOrNull()
                                ?.let {
                                    if (it is TACSymbol.Var) {
                                        // We keep the meta of the inlined variable, throwing away that of the
                                        // original rhs var.
                                        it.withMeta(::mapMeta)
                                    } else {
                                        it
                                    }
                                }
                                ?: t
                    }

                /** a constant can't stand where only a variable may */
                override fun mapVar(t: TACSymbol.Var) =
                    mapSymbol(t) as? TACSymbol.Var ?: t

                override fun mapLhs(t: TACSymbol.Var) = t
            }

            val newCmd = when (cmd) {
                // `TACSimpleSimple` turns these into a `Select` / `Store` annotated with the `ACCESS_PATHS` meta of
                // their `loc` variable, and quantifier grounding matches reads to quantifier bodies by these
                // annotations. A replacement keeps its own meta, so replacing `loc` drops the annotation and
                // grounding misses instantiations: `Grounding/StaticArrayBoundedIndex` (`array0ForallRead`) turns
                // from verified to violated.
                is TACCmd.Simple.AssigningCmd.WordLoad,
                is TACCmd.Simple.WordStore -> null

                else -> mapper.map(cmd)
            }

            for (v in cmd.writtenVars()) {
                blockDef[v] = ptr
                // a written variable can't be used as a replacement from here on.
                canBeReplacedWith.removeValue(v)
            }

            if (newCmd is AssignExpCmd && newCmd.rhs.isSym) {
                val rhs = newCmd.rhs.asSym
                val lhs = (cmd as AssignExpCmd).lhs

                // remove `a := a`
                if (rhs == lhs && filteringFunctions.isErasable(cmd)) {
                    patcher.delete(ptr)
                    // on to the next command: a plain `return` would leave the rest of the block unprocessed, and
                    // with it the redefinitions there that invalidate replacements
                    return@forEach
                }

                // update the replacement map
                if (lhs !in implicitlyWritten &&
                    filteringFunctions.isInlineable(lhs) &&
                    (!strict || rhs.isConst || filteringFunctions.isInlineable(rhs as TACSymbol.Var))
                ) {
                    canBeReplacedWith[ptr] = rhs
                }
            }

            if (newCmd != null && newCmd != cmd) {
                patcher.update(ptr, newCmd)
            }
        }
    }


    companion object {
        /**
         * The variables [this] writes: its modified variable, a call's output buffer, and a summary's writes. A summary
         * of an unknown kind is taken to write all its variables.
         */
        private fun TACCmd.Simple.writtenVars(): Set<TACSymbol.Var> =
            setOfNotNull(getModifiedVar()) + when (this) {
                is TACCmd.Simple.CallCore -> setOf(outBase)
                is TACCmd.Simple.SummaryCmd ->
                    when (val s = summ) {
                        is AssigningSummary -> s.mayWriteVars + s.mustWriteVars
                        is CallSummary -> setOf(s.outBase, s.callConvention.rawOut.base)
                        is ICallCoreSummary -> setOfNotNull(s.outBase as? TACSymbol.Var)
                        // they only read: an opcode summary follows the opcode's own (already written) commands, a
                        // return summary wraps a return or revert
                        is OpcodeSummary, is ReturnSummary -> emptySet()
                        else -> s.variables
                    }

                else -> emptySet()
            }

        /**
         * The variables [this] both reads and writes: a store's `base` (also its implicit lhs), a long copy's
         * destination, a call's output buffer, and the variables a summary writes.
         */
        private fun TACCmd.Simple.inPlaceVars(): Set<TACSymbol.Var> =
            when (this) {
                is TACCmd.Simple.AssigningCmd.ByteStore,
                is TACCmd.Simple.AssigningCmd.ByteStoreSingle,
                is TACCmd.Simple.WordStore,
                is TACCmd.Simple.ByteLongCopy,
                is TACCmd.Simple.CallCore,
                is TACCmd.Simple.SummaryCmd -> writtenVars()

                else -> emptySet()
            }

        fun inlineAssignments(
            code: CoreTACProgram,
            filteringFunctions: FilteringFunctions,
            strict: Boolean,
        ) =
            AssignmentInliner(code, filteringFunctions, strict).go()
    }
}



