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

import algorithms.TopologicalOrderException
import analysis.LTACCmdView
import analysis.forwardVolatileDagDataFlow
import analysis.maybeAnnotation
import analysis.narrow
import com.certora.collect.*
import config.Config
import datastructures.stdcollections.*
import evm.MIN_EVM_INT256_2S_COMPLEMENT
import log.*
import java.math.BigInteger
import optimizer.FREE_POINTER_SCALARIZED
import tac.Tag
import vc.data.*
import vc.data.TACCmd.Simple.AssigningCmd.AssignExpCmd
import vc.data.TACSymbol.Var.Companion.hasKeyword
import vc.data.tacexprutil.asConstOrNull

private val logger = Logger(LoggerTypes.COMMON)

object FPMonotonicityInstrumenter {
    /**
     * Assumes allocations do not wrap the free-memory pointer around: a write `fp := e` to the scalarized free
     * pointer, where `e` is the current `fp` plus some terms (through copies and `Add`s, e.g.
     * `((fp + 0x20) + 0x20) + 0x20` as `abi.encode` allocates), gets `assume e >= fp`. That is, the pointer grows.
     *
     * No other write gets an assumption: code may legally lower the pointer, e.g., by restoring a saved pointer to free
     * temporary memory, or by using the slot `0x40` as scratch (`mstore(0x40, x) ... mstore(0x40, fmp)`), and
     * assuming such a write is monotone makes every path through it infeasible.
     *
     * A forward pass keeps the set of variables holding the current `fp` plus some terms. A variable leaves the set
     * when it is reassigned, and the set empties when `fp` is written, so a fact is always relative to the pointer the
     * write overwrites. The program must be acyclic, otherwise nothing is assumed.
     */
    fun assumeStrictlyMonotonicFP(c: CoreTACProgram): CoreTACProgram {
        if (!Config.AssumeFPIsStrictlyMonotonic.get()) {
            return c
        }
        // make sure we find the free-pointer-is-scalarized annotation set to true everywhere
        // xxx consider running this pass last on scene-construction? will make much more sense
        val fpScalarizedEverywhere = c.parallelLtacStream().allMatch {
            // match on this boolean annotation, we want no instances that are false
            it.maybeAnnotation(FREE_POINTER_SCALARIZED) ?: true
        }
        if (!fpScalarizedEverywhere) {
            logger.info { "Program ${c.name} has calls where FP wasn't scalarized, skipping." }
            return c
        }

        fun TACSymbol.Var.isFP() = hasKeyword(TACKeyword.MEM64)

        /** Is [e] the current free pointer plus some terms, given the variables in [aboveFP] are. */
        fun isAboveFP(e: TACExpr, aboveFP: TreapSet<TACSymbol.Var>): Boolean =
            when (e) {
                is TACExpr.Sym.Var -> e.s.isFP() || e.s in aboveFP
                is TACExpr.Vec.Add -> e.ls.any { isAboveFP(it, aboveFP) } &&
                    // a negative constant makes it a subtraction
                    e.ls.none { (it.asConstOrNull ?: BigInteger.ZERO) >= MIN_EVM_INT256_2S_COMPLEMENT }

                else -> false
            }

        val graph = c.analysisCache.graph
        val allocations = mutableListOf<LTACCmdView<AssignExpCmd>>()
        try {
            forwardVolatileDagDataFlow<TreapSet<TACSymbol.Var>>(c) { b, predsAboveFP ->
                var aboveFP = predsAboveFP.reduceOrNull { s1, s2 -> s1.retainAll(s2) } ?: treapSetOf()
                graph.lcmdSequence(b).forEach { lcmd ->
                    val cmd = lcmd.cmd
                    // a summary may write any variable it references
                    val modified = (cmd as? TACCmd.Simple.SummaryCmd)?.summ?.variables
                        ?: listOfNotNull(cmd.getModifiedVar())
                    when {
                        modified.any { it.isFP() } -> {
                            if (cmd is AssignExpCmd && isAboveFP(cmd.rhs, aboveFP)) {
                                allocations += lcmd.narrow<AssignExpCmd>()
                            }
                            aboveFP = treapSetOf()
                        }

                        cmd is AssignExpCmd && isAboveFP(cmd.rhs, aboveFP) ->
                            aboveFP += cmd.lhs

                        else ->
                            aboveFP -= modified
                    }
                }
                aboveFP
            }
        } catch (_: TopologicalOrderException) {
            logger.info { "Program ${c.name} has loops, skipping." }
            return c
        }

        return c.patching { patcher ->
            allocations.forEach { write ->
                val monotonicityAssumeSym = TACKeyword.TMP(Tag.Bool, "!newFPMonotone").also { patcher.addVarDecl(it) }
                // computed before the write, so `fp` is the pointer being overwritten
                patcher.replaceCommand(
                    write.ptr,
                    listOf(
                        TACCmd.Simple.LabelCmd("→ Assuming the allocation does not wrap the FP around"),
                        AssignExpCmd(monotonicityAssumeSym, TACExpr.BinRel.Ge(write.cmd.rhs, write.cmd.lhs.asSym())),
                        TACCmd.Simple.AssumeCmd(monotonicityAssumeSym, "monotonicityAssume"),
                        write.cmd,
                        TACCmd.Simple.LabelCmd("←")
                    )
                )
            }
        }
    }
}
