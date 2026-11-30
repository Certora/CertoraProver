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

package analysis.icfg

import analysis.*
import analysis.icfg.Inliner.CallStack.STACK_POP
import analysis.icfg.Inliner.CallStack.STACK_PUSH
import com.certora.collect.*
import datastructures.MultiMap
import datastructures.TreapMultiMap
import datastructures.add
import datastructures.mutableMultiMapOf
import datastructures.stdcollections.*
import datastructures.treapMultiMapUnion
import log.*
import utils.*
import vc.data.CoreTACProgram
import vc.data.SnippetCmd

private val logger = Logger(LoggerTypes.SUMMARIZATION)

/**
 * Pairs start commands with their end commands, e.g., a `STACK_PUSH` with the `STACK_POP`s of the same call.
 * A start and an end match if [startVal] and [endVal] give them the same non-null value, and an end closes every
 * start with its value that is still open. [code] must be a DAG, and no path may pass two ends of the same start.
 */
class MetaKeyPairDetector<@Treapable V : Any>(
    private val code: CoreTACProgram,
    private val startVal: (LTACCmd) -> V?,
    private val endVal: (LTACCmd) -> V?,
) {
    /** The starts still open at a point, by their value, and the starts closed on some path into it. */
    private data class Fact<@Treapable V : Any>(val open: TreapMultiMap<V, CmdPointer>, val closed: TreapSet<CmdPointer>)

    /** For each start that some end closes, all of its ends. */
    val pairs: MultiMap<CmdPointer, CmdPointer> by lazy {
        val g = code.analysisCache.graph
        // Every block of a DAG reaches a sink, so collecting closures globally loses none.
        val closures = mutableMultiMapOf<CmdPointer, CmdPointer>()
        val unmatched = mutableSetOf<CmdPointer>()

        forwardVolatileDagDataFlow<Fact<V>>(code) { b, preds ->
            var open = preds.map { it.open }.reduceOrNull { m1, m2 -> m1 treapMultiMapUnion m2 } ?: treapMapOf()
            var closed = preds.map { it.closed }.reduceOrNull { s1, s2 -> s1 + s2 } ?: treapSetOf()
            for (lcmd in g.lcmdSequence(b)) {
                startVal(lcmd)?.let {
                    open = open.add(it, lcmd.ptr)
                }
                endVal(lcmd)?.let { v ->
                    open[v]?.forEach { start ->
                        // Callers act on every end, so on that path they would handle this exit twice.
                        check(start !in closed) {
                            "${lcmd.ptr} ends $start, which an earlier end already closed on some path into it"
                        }
                        closures.add(start, lcmd.ptr)
                        closed += start
                    }
                    open -= v
                }
            }
            if (g.succ(b).isEmpty()) {
                open.values.forEach { unmatched += it }
            }
            Fact(open, closed)
        }
        if (unmatched.isNotEmpty()) {
            logger.warn {
                "There are remaining unmatched starts at the sink blocks: $unmatched. " +
                    "There are commands missing that have the matching annotation."
            }
        }
        closures
    }

    companion object {
        /** Calls, by `STACK_PUSH` and `STACK_POP`. */
        fun stackPushPop(code: CoreTACProgram) =
            MetaKeyPairDetector(
                code,
                { it.maybeAnnotation(STACK_PUSH)?.calleeId },
                { it.maybeAnnotation(STACK_POP)?.calleeId },
            )

        /** External summaries, by the call's `summaryId` in `START_EXTERNAL_SUMMARY` and `END_EXTERNAL_SUMMARY`. */
        fun externalSummary(code: CoreTACProgram) =
            MetaKeyPairDetector(
                code,
                { it.maybeAnnotation(SummaryStack.START_EXTERNAL_SUMMARY)?.callNode?.summaryId },
                { it.maybeAnnotation(SummaryStack.END_EXTERNAL_SUMMARY)?.summaryId },
            )

        /** CVL function calls, by `CVLFunctionStart` and `CVLFunctionEnd` snippets. */
        fun cvlFunctions(code: CoreTACProgram) =
            MetaKeyPairDetector(
                code,
                { (it.asSnippetCmd() as? SnippetCmd.CVLSnippetCmd.CVLFunctionStart)?.callIndex },
                { (it.asSnippetCmd() as? SnippetCmd.CVLSnippetCmd.CVLFunctionEnd)?.callIndex },
            )
    }
}
