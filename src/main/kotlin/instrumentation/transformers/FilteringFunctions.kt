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

import analysis.ip.INTERNAL_FUNC_EXIT
import analysis.maybeAnnotation
import datastructures.stdcollections.*
import tac.MetaKey
import utils.mapNotNullToSet
import vc.data.*

/**
 * A way to centralize the decision of which variables and assignments we can erase, and which we want
 * to keep during our optimizations.
 */
interface FilteringFunctions {
    fun isInlineable(v: TACSymbol.Var): Boolean
    fun isErasable(cmd: TACCmd.Simple.AssigningCmd): Boolean

    object NoFilter : FilteringFunctions {
        override fun isInlineable(v: TACSymbol.Var) = true
        override fun isErasable(cmd: TACCmd.Simple.AssigningCmd) = true
    }

    open class CallTracePreserving(code: CoreTACProgram) : FilteringFunctions {
        private val protectedMetas =
            listOf(
                TACMeta.CVL_VAR,
                TACMeta.STORAGE_KEY,
                TACMeta.IS_CALLDATA,
                TACMeta.IS_RETURNDATA
            )

        open val protectedCmdMeta: List<MetaKey<*>> = listOf(TACMeta.CVL_EXP)

        private val protectedVars =
            code.symbolTable.uninterpretedFunctions().mapNotNullToSet { it.asVarOrNull() }

        /**
         * The variables the call trace looks up by symbol to find a compiled CVL expression's tree: an assert's
         * condition, the condition of an `if`, an assert snippet's out symbol and a CVL function's return. A read of
         * such a variable replaced by its copy's source mislabels the expression (`bool d = c; assert d;` shows `c`)
         * or drops it (`if (flag)` loses its `flag` line). Assume conditions are left out: assumes are rewritten
         * without their metas later anyway.
         */
        private val callTraceLookups = buildSet {
            for (cmd in code.code.values.flatten()) {
                when (cmd) {
                    is TACCmd.Simple.AssertCmd -> (cmd.o as? TACSymbol.Var)?.let(::add)
                    is TACCmd.Simple.AnnotationCmd ->
                        when (val snippet = cmd.maybeAnnotation(TACMeta.SNIPPET)) {
                            is SnippetCmd.CVLSnippetCmd.IfStart -> add(snippet.condVar)
                            is SnippetCmd.CVLSnippetCmd.CVLRet.PrimitiveRet -> add(snippet.sym)
                            is WithParseTree -> add(snippet.cvlExpOutSym)
                            else -> Unit
                        }
                    else -> Unit
                }
            }
        }

        override fun isInlineable(v: TACSymbol.Var) =
            v !in protectedVars && v !in callTraceLookups && protectedMetas.none { it in v.meta }

        override fun isErasable(cmd: TACCmd.Simple.AssigningCmd) =
            isInlineable(cmd.lhs) && protectedCmdMeta.none { it in cmd.meta }
    }

    /**
     * Adds to [base] the return variables of internal functions, see [internalFunctionReturnVars]. These are neither
     * inlined nor erased.
     */
    class InternalReturnPreserving(code: CoreTACProgram, private val base: FilteringFunctions) : FilteringFunctions {
        private val returnVars = internalFunctionReturnVars(code)

        override fun isInlineable(v: TACSymbol.Var) =
            v !in returnVars && base.isInlineable(v)

        override fun isErasable(cmd: TACCmd.Simple.AssigningCmd) =
            cmd.lhs !in returnVars && base.isErasable(cmd)
    }

    class BMCPreserving(code: CoreTACProgram) : CallTracePreserving(code) {
        override val protectedCmdMeta: List<MetaKey<*>> = super.protectedCmdMeta + TACMeta.LAST_STORAGE_UPDATE + TACMeta.GHOST_SUM_ASSIGNMENT
    }

    companion object {

        /**
         * The variables holding the return values at the exits of internal functions. An internal summary writes
         * the summarized value of each return position to its variable. Inlining a copy `b := a` into such a `b`
         * renames it to `a` in the exit annotation and in the code reading the return value, so the summary then
         * writes over `a`. If `a` is the function's argument, the summary changes the caller's value and ties the
         * result to it. If two return positions hold `a`, they share one variable and the summarizer fails.
         */
        fun internalFunctionReturnVars(code: CoreTACProgram): Set<TACSymbol.Var> =
            buildSet {
                code.analysisCache.graph.commands.forEach { lcmd ->
                    lcmd.maybeAnnotation(INTERNAL_FUNC_EXIT)?.rets?.mapTo(this) { it.s }
                }
            }

        /** Until internal summaries are applied, also keeps [internalFunctionReturnVars]. */
        fun default(code: CoreTACProgram, bmcAware: Boolean = false): FilteringFunctions {
            val base = when {
                code.destructiveOptimizations -> NoFilter
                bmcAware -> BMCPreserving(code)
                else -> CallTracePreserving(code)
            }
            return if (code.internalSummariesApplied) {
                base
            } else {
                InternalReturnPreserving(code, base)
            }
        }
    }
}
