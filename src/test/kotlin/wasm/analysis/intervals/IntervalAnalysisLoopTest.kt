/*
 *     The Certora Prover
 *     Copyright (C) 2026  Certora Ltd.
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

package wasm.analysis.intervals

import analysis.CmdPointer
import analysis.getNaturalLoops
import analysis.numeric.simplequalifiedint.SimpleQualifiedInt
import analysis.numeric.simplequalifiedint.SimpleQualifiedIntState
import com.certora.collect.*
import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigInteger
import tac.NBId
import vc.data.TACBuilderAuxiliaries
import vc.data.TACProgramBuilder
import vc.data.TACSymbol
import vc.data.asTACExpr

class IntervalAnalysisLoopTest : TACBuilderAuxiliaries() {

    /**
     * A loop whose constants include a negative math int (as the Solana math-int encoding of `r -= 1` produces).
     * The negative constant must not be guessed as the modulus of a loop invariant.
     */
    @Test
    fun negativeIntConstantInLoop() {
        val prog = TACProgramBuilder {
            i assign intConst(10).asSym()
            jump(1) {
                x assign Lt(iS, intConst(100).asSym())
                jumpCond(x)
                jump(2) {
                    i assign IntAdd(iS, intConst(-1).asSym())
                    jump(1)
                }
                jump(3) {
                    nop
                }
            }
        }
        val intervals = prog.code.analysisCache[IntervalAnalysis]
        assertNotNull(intervals.inState(CmdPointer(prog.block(2), 0)))
    }

    /** A counting loop whose body computes temporaries that are dead at its head. */
    private fun countingLoop() = TACProgramBuilder {
        i assign intConst(0).asSym()
        jump(1) {
            x assign Lt(iS, intConst(100).asSym())
            jumpCond(x)
            jump(2) {
                j assign IntAdd(iS, intConst(5).asSym())
                k assign IntAdd(jS, intConst(7).asSym())
                s assign IntAdd(kS, intConst(3).asSym())
                i assign IntAdd(iS, intConst(1).asSym())
                jump(1)
            }
            jump(3) {
                j assign IntAdd(iS, intConst(1).asSym())
            }
        }
    }

    private fun IntervalAnalysis.rangeAtEntry(block: NBId, v: TACSymbol.Var) =
        inState(CmdPointer(block, 0))!!.interpret(v).x

    @Test
    fun keepsCounterBounds() {
        val prog = countingLoop()
        val intervals = prog.code.analysisCache[IntervalAnalysis]
        assertEquals(BigInteger.valueOf(99), intervals.rangeAtEntry(prog.block(2), i).ub)
        assertEquals(BigInteger.valueOf(100), intervals.rangeAtEntry(prog.block(3), i).lb)
    }

    @Test
    fun carriesOnlyLiveVariablesIntoBlocks() {
        val prog = countingLoop()
        val lva = prog.code.analysisCache.lva

        // x, the loop condition, is dead at the exit block's entry
        val exit = prog.block(3)
        assertFalse(x in lva.liveVariablesBefore(exit))

        val intervals = prog.code.analysisCache[IntervalAnalysis]
        for (block in listOf(1, 2, 3).map { prog.block(it) }) {
            val state = intervals.inState(CmdPointer(block, 0))!!.s
            val live = lva.liveVariablesBefore(block)
            assertTrue(state.keys.all { it in live }) { "dead variables at the entry of $block: ${state.keys - live}" }
        }
    }

    @Test
    fun dropsQualifiersRelatingDeadVariables() {
        val (lo, hi, cond) = listOf("lo".bvVar, "hi".bvVar, "cond".boolVar)
        val prog = TACProgramBuilder {
            cond assign Lt(lo.asSym(), hi.asSym())
            jump(1) {
                assume(cond)
            }
        }
        val intervals = prog.code.analysisCache[IntervalAnalysis]
        val root = prog.code.analysisCache.graph.rootBlocks.single().id
        val entry = CmdPointer(prog.block(1), 0)
        val live = prog.code.analysisCache.lva.liveVariablesBefore(prog.block(1))

        // Before the jump, cond carries a qualifier on lo and hi; at block 1's entry, lo and hi are dead so it is dropped
        val beforeJumpQuals = intervals.outState(CmdPointer(root, 0))!!.interpret(cond).qual
        assertTrue(beforeJumpQuals.any { !it.relatesOnly(live) })
        assertTrue(intervals.inState(entry)!!.interpret(cond).qual.all { it.relatesOnly(live) })
    }

    @Test
    fun keepsConstantAddressEntriesOfLiveBytemaps() {
        val mem = "mem".bmVar
        val p = "p".bvVar
        val prog = TACProgramBuilder {
            mem[200] assign 300
            jump(1) {
                p assign mem[200]
                mem[p] assign 7
            }
        }
        val intervals = prog.code.analysisCache[IntervalAnalysis]
        val pointer = intervals.inState(CmdPointer(prog.block(1), 1))!!.interpret(p).x
        assertTrue(pointer.isConstant && pointer.c == BigInteger.valueOf(300)) { "p is $pointer" }
    }

    @Test
    fun extraLiveRetainsPathNarrowedDeadVariable() {
        val tag = "tag".bvVar
        val payload = "payload".bvVar
        val cond = "cond".boolVar
        val prog = TACProgramBuilder {
            cond assign Eq(tag.asSym(), 0.asTACExpr)
            jumpCond(cond)
            jump(1) {
                j assign Add(payload.asSym(), 1.asTACExpr)
            }
            jump(2) {
                nop
            }
        }
        val graph = prog.code.analysisCache.graph
        val thenBlock = prog.block(1)
        val elseBlock = prog.block(2)
        val lva = prog.code.analysisCache.lva
        assertFalse(tag in lva.liveVariablesBefore(thenBlock))
        assertFalse(tag in lva.liveVariablesBefore(elseBlock))

        val defaultIntervals = prog.code.analysisCache[IntervalAnalysis]
        assertFalse(tag in defaultIntervals.inState(CmdPointer(thenBlock, 0))!!.s)
        assertFalse(tag in defaultIntervals.inState(CmdPointer(elseBlock, 0))!!.s)

        val withTag = IntervalAnalysis.withExtraLive(graph, setOf(tag))
        val thenRange = withTag.rangeAtEntry(thenBlock, tag)
        assertTrue(thenRange.isConstant && thenRange.c == BigInteger.ZERO) { "then tag is $thenRange" }
        val elseRange = withTag.rangeAtEntry(elseBlock, tag)
        assertEquals(BigInteger.ONE, elseRange.lb) { "else tag is $elseRange" }
    }

    @Test
    fun loopInvariantsBoundOnlyByLiveVariablesAndConstants() {
        val prog = countingLoop()
        val graph = prog.code.analysisCache.graph
        val loop = getNaturalLoops(graph).single()
        val liveAtHead = prog.code.analysisCache.lva.liveVariablesBefore(loop.head)
        assertFalse(j in liveAtHead)

        val intervals = prog.code.analysisCache[IntervalAnalysis]
        // Entering the loop, i is 0; also give dead body variable j a concrete value > i so a filter
        // regression would guess a ModularUpperBound(j, ...) even without relying on Nondet's lb == 0.
        val baseEntering = intervals.outState(CmdPointer(graph.rootBlocks.single().id, 0))!!
        val entering = SimpleQualifiedIntState(
            baseEntering.s + (j to SimpleQualifiedInt.Constant(BigInteger.valueOf(50)))
        )

        val guessed = intervals.invariantHeuristic.guessLoopInvariants(graph, loop, entering)
        val newlyGuessedForI = guessed.interpret(i).qual - entering.interpret(i).qual
        assertTrue(newlyGuessedForI.isNotEmpty())
        val relatingDead = newlyGuessedForI.filterNot { it.relatesOnly(liveAtHead) }
        assertTrue(relatingDead.isEmpty()) { "guessed bounds by variables dead at the head: $relatingDead" }
    }
}
