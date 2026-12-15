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

package analysis.opt.intervals

import analysis.CmdPointer
import analysis.opt.intervals.IntervalsCalculator.Companion.intervalOfTag
import datastructures.stdcollections.*
import utils.*
import vc.data.CoreTACProgram
import vc.data.SimplePatchingProgram.Companion.patchForEach
import vc.data.TACCmd
import vc.data.TACMeta
import vc.data.plusMeta
import vc.data.TACSymbol
import analysis.opt.intervals.Intervals as S

/**
 * The [IntervalsCalculator]'s intervals, written into a dumped DSA program as metas.
 * Only these dumps carry the metas: the POSTDSA_RULE dump (a dump run, or a dump written for external tooling)
 * and the PRESSA_RULE dump (`-dumpPreSSA`). A normal run writes neither, and never computes them.
 *  - [TACMeta.INTERVALS] on a def: the values of its lhs, when narrower than its tag's.
 *  - [TACMeta.INTERVALS_AT_USES] on a command: `v=<ranges>;...` for each variable it reads whose values there are
 *    narrower than the union of its defs', e.g., inside a branch on it.
 *
 * Ranges are `[lo,hi]` with decimal bounds or `-inf`/`inf`, separated by spaces.
 *
 * The ranges are those of the program as dumped, where [analysis.opt.LastAssertsAsAssumes] has put `assume !c`
 * before each assert no other assert can follow: past such an assume they are the ranges of the runs that fail the
 * assert, not of every run. A reader may take them as assumes the program carries: with them it has a violation
 * exactly when it has one without them. They say nothing about whether a point is reachable.
 *
 * A dumped program carries the metas only when written: [withIntervalMetas] makes the copy that is written, and a
 * reloaded dump drops them on the way in ([withoutIntervalMetas]) since they describe the file, not what the reload
 * makes of it.
 */
object IntervalsDump {
    private val keys = listOf(TACMeta.INTERVALS, TACMeta.INTERVALS_AT_USES)

    private fun ExtBig.text() =
        when (this) {
            is ExtBig.Num -> n.toString()
            ExtBig.Inf -> "inf"
            ExtBig.MInf -> "-inf"
        }

    private fun S.text() = joinToString(" ") { "[${it.low.text()},${it.high.text()}]" }

    private fun TACCmd.Simple.withoutIntervals() = withMeta(meta - keys)

    /** [code], DSA form, with the interval metas of [code] itself (any it carried are replaced) */
    fun withIntervalMetas(code: CoreTACProgram): CoreTACProgram {
        val ic = IntervalsCalculator(code, preserve = { false })
        val dsaDef = code.analysisCache.dsaDef
        /** the values of [v] at its defs, if it has some */
        fun atDefs(v: TACSymbol.Var, ptr: CmdPointer) =
            dsaDef.defSitesOf(v, ptr)
                .takeIf { it.isNotEmpty() }
                ?.map(ic::getLhs)
                ?.let(S::unionOf)
                ?: intervalOfTag(v.tag)

        return code.parallelLtacStream()
            .map { (ptr, cmd) ->
                var c = cmd.withoutIntervals()
                val lhs = (cmd as? TACCmd.Simple.AssigningCmd)?.lhs?.takeIf { IntervalsCalculator.goodTag(it.tag) }
                // a spot the analysis never narrowed has no value, and one it visited may still hold its tag's
                lhs?.let { v -> ic.getLhsOrNull(ptr)?.takeIf { it != intervalOfTag(v.tag) } }
                    ?.let { c = c.plusMeta(TACMeta.INTERVALS, it.text()) }
                cmd.getFreeVarsOfRhs()
                    .filter { IntervalsCalculator.goodTag(it.tag) }
                    .mapNotNull { v ->
                        val here = ic.getS(ptr, v)
                        val defs = atDefs(v, ptr)
                        runIf(here != defs && here containedIn defs) { "${v.smtRep}=${here.text()}" }
                    }
                    .takeIf { it.isNotEmpty() }
                    ?.let { c = c.plusMeta(TACMeta.INTERVALS_AT_USES, it.sorted().joinToString(";")) }
                Triple(ptr, cmd, c)
            }
            .filter { (_, cmd, c) -> c != cmd }
            .patchForEach(code) { (ptr, _, c) -> replaceCommand(ptr, listOf(c)) }
    }

    /** [code] without any interval metas */
    fun withoutIntervalMetas(code: CoreTACProgram): CoreTACProgram =
        code.parallelLtacStream()
            .filter { (_, cmd) -> keys.any { it in cmd.meta } }
            .map { (ptr, cmd) -> ptr to cmd.withoutIntervals() }
            .patchForEach(code) { (ptr, c) -> replaceCommand(ptr, listOf(c)) }
}
