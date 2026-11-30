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
import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tac.MetaKey
import vc.data.TACBuilderAuxiliaries
import vc.data.TACCmd
import vc.data.TACProgramBuilder

class MetaKeyPairDetectorTest : TACBuilderAuxiliaries() {
    private val startKey = MetaKey<String>("test.start")
    private val endKey = MetaKey<String>("test.end")

    private fun TACProgramBuilder.BlockBuilder.start(label: String, name: String) {
        label(label)
        addCmd(TACCmd.Simple.AnnotationCmd(startKey, name))
    }

    private fun TACProgramBuilder.BlockBuilder.end(label: String, name: String) {
        label(label)
        addCmd(TACCmd.Simple.AnnotationCmd(endKey, name))
    }

    private fun pairs(prog: TACProgramBuilder.BuiltTACProgram) =
        MetaKeyPairDetector(prog.code, { it.maybeAnnotation(startKey) }, { it.maybeAnnotation(endKey) }).pairs

    @Test
    fun nestedPairsMatchByValue() {
        val prog = TACProgramBuilder {
            start("f", "f")
            start("g", "g")
            end("gEnd", "g")
            end("fEnd", "f")
            nop
        }
        assertEquals(
            mapOf(
                prog.ptr("f") to setOf(prog.ptr("fEnd")),
                prog.ptr("g") to setOf(prog.ptr("gEnd")),
            ),
            pairs(prog)
        )
    }

    /** One arm closes `f` early, the other leaves it open until the join, so the early path passes two ends of `f`. */
    @Test
    fun endAfterEndOnOnePathFails() {
        val prog = TACProgramBuilder {
            start("f", "f")
            jumpCond(x)
            jump {
                end("early", "f")
                jump(1)
            }
            jump {
                nop
                jump(1)
            }
            jumpDest(1) {
                end("late", "f")
                nop
            }
        }
        assertThrows<IllegalStateException> { pairs(prog) }
    }

    /** Both arms close `f`, and the join keeps the ends of both. */
    @Test
    fun endsOnBothArmsAreKept() {
        val prog = TACProgramBuilder {
            start("f", "f")
            jumpCond(x)
            jump {
                end("left", "f")
                jump(1)
            }
            jump {
                end("right", "f")
                jump(1)
            }
            jumpDest(1) {
                nop
            }
        }
        assertEquals(
            mapOf(prog.ptr("f") to setOf(prog.ptr("left"), prog.ptr("right"))),
            pairs(prog)
        )
    }

    /** Two calls in a row with the same value: the second end must not also close the first start. */
    @Test
    fun closedStartIsNotReopened() {
        val prog = TACProgramBuilder {
            start("f1", "f")
            end("f1End", "f")
            start("f2", "f")
            end("f2End", "f")
            nop
        }
        assertEquals(
            mapOf(
                prog.ptr("f1") to setOf(prog.ptr("f1End")),
                prog.ptr("f2") to setOf(prog.ptr("f2End")),
            ),
            pairs(prog)
        )
    }

    /** An end closes every open start with its value. */
    @Test
    fun nestedEqualValuesAreAllClosed() {
        val prog = TACProgramBuilder {
            start("outer", "f")
            start("inner", "f")
            end("fEnd", "f")
            nop
        }
        assertEquals(
            mapOf(
                prog.ptr("outer") to setOf(prog.ptr("fEnd")),
                prog.ptr("inner") to setOf(prog.ptr("fEnd")),
            ),
            pairs(prog)
        )
    }

    /** `f` starts on one arm only, and its end comes after the join. */
    @Test
    fun startOnOneArmEndAfterJoin() {
        val prog = TACProgramBuilder {
            jumpCond(x)
            jump {
                start("f", "f")
                jump(1)
            }
            jump {
                nop
                jump(1)
            }
            jumpDest(1) {
                end("fEnd", "f")
                nop
            }
        }
        assertEquals(mapOf(prog.ptr("f") to setOf(prog.ptr("fEnd"))), pairs(prog))
    }

    @Test
    fun unmatchedStartIsDropped() {
        val prog = TACProgramBuilder {
            start("f", "f")
            start("g", "g")
            end("gEnd", "g")
            nop
        }
        assertEquals(mapOf(prog.ptr("g") to setOf(prog.ptr("gEnd"))), pairs(prog))
    }
}
