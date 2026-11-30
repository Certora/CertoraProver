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

package vc.data

import analysis.pta.InitAnnotation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tac.MetaMap
import vc.data.TACProgramBuilder.BuiltTACProgram
import java.math.BigInteger

class SimpleSummariesTest : TACBuilderAuxiliaries() {

    /** The root's conditional jump becomes a summary of block 1 that skips to block 2. */
    private fun BuiltTACProgram.summaryAtRoot(): CoreTACProgram {
        val root = block(0)
        val cmds = code.code[root]!!
        check(cmds.last() is TACCmd.Simple.JumpiCmd)
        val summary = TACCmd.Simple.SummaryCmd(
            InitAnnotation.FourByteWriteSummary(summarized = block(1), skip = block(2), BigInteger.ZERO, a),
            MetaMap()
        )
        return code.copy(code = code.code + (root to cmds.dropLast(1) + summary))
    }

    /** The original code reaches the skip target too, so it stays. */
    @Test
    fun skipTargetReachedByTheOriginalCodeStays() {
        val prog = TACProgramBuilder {
            jumpCond(x)
            jump(1) {
                b assign 1
                jump(2)
            }
            jump(2)
            jumpDest(2) {
                assert(y)
            }
        }
        val res = prog.summaryAtRoot().simpleSummaries()
        assertEquals(setOf(prog.block(1)), res.blockgraph[prog.block(0)])
        assertEquals(setOf(prog.block(0), prog.block(1), prog.block(2)), res.blockgraph.keys)
    }

    /**
     * The skip target is reached only through the summary (as when branch pruning made the original code's way there
     * infeasible): without the summary it is unreachable, and it goes with what only it reaches.
     */
    @Test
    fun skipTargetReachedOnlyByTheSummaryGoes() {
        val prog = TACProgramBuilder {
            jumpCond(x)
            jump(1) {
                b assign 1
                assert(y)
            }
            jump(2) {
                assume(z)
                jump(3) {
                    assert(z)
                }
            }
        }
        val res = prog.summaryAtRoot().simpleSummaries()
        assertEquals(setOf(prog.block(1)), res.blockgraph[prog.block(0)])
        assertEquals(setOf(prog.block(0), prog.block(1)), res.blockgraph.keys)
    }
}
