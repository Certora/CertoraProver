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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HyperGraphFixedPointCalculatorTest {

    /** Values only go down, and each edge pulls all its vertices down to their minimum. */
    private fun minGraph() =
        HyperGraphFixedPointCalculator<String, Int>(
            defaultValue = { 100 },
            normalize = { _, old, new -> minOf(old, new) }
        ).apply {
            fun allMin(l: List<Int>) = List(l.size) { l.min() }
            addEdge(listOf("a", "b"), ::allMin, "ab")
            addEdge(listOf("b", "c", "c"), ::allMin, "bcc")
            addEdge(listOf("c", "d"), ::allMin, "cd")
            addEdge(listOf("e", "f"), ::allMin, "ef")
        }

    @Test
    fun testPropagation() {
        val h = minGraph().State()
        assertNull(h.getOrNull("a"))
        assertEquals(100, h.get("a"))
        h.set("c", 7)
        h.fixedPoint()
        assertEquals(listOf(7, 7, 7, 7, 100, 100), listOf("a", "b", "c", "d", "e", "f").map(h::get))
        assertEquals(setOf("a", "b", "c", "d"), h.vertices)
        assertNull(h.getOrNull("e"))
    }

    @Test
    fun testStartWithAndDuplicate() {
        val h = minGraph().State()
        h.set("a", 5)
        h.fixedPoint()
        val dup = h.duplicate()
        dup.set("d", 2)
        dup.set("e", 1)
        // only edges with `d` start out in the queue, so `e` doesn't reach `f`
        dup.fixedPoint(listOf("d"))
        assertEquals(listOf(2, 2, 2, 2, 1, 100), listOf("a", "b", "c", "d", "e", "f").map(dup::get))
        assertEquals(listOf(5, 5, 5, 5, 100, 100), listOf("a", "b", "c", "d", "e", "f").map(h::get))
    }

    @Test
    fun testVertexOutsideEdges() {
        val h = minGraph().State()
        h.set("z", 3)
        h.fixedPoint()
        assertEquals(3, h.get("z"))
        assertEquals(setOf("z"), h.vertices)
    }

    @Test
    fun testUnchangedOutputsAreNotNormalized() {
        var normalizations = 0
        val graph = HyperGraphFixedPointCalculator<String, Int>(
            defaultValue = { 100 },
            normalize = { _, old, new ->
                normalizations++
                minOf(old, new)
            }
        ).apply {
            // lowers `a` to `b`, and gives `b` back as it was
            addEdge(listOf("a", "b"), { l -> listOf(minOf(l[0], l[1]), l[1]) }, "ab")
        }
        val h = graph.State()
        h.set("b", 3)
        normalizations = 0
        h.fixedPoint()
        assertEquals(3, h.get("a"))
        assertEquals(1, normalizations)
    }

    /**
     * A vertex repeated in an edge: a later position that gives back the edge's input still overwrites what an
     * earlier position wrote, as `normalize` gets the vertex's current value. Here `normalize` keeps the new value.
     */
    @Test
    fun testRepeatedVertexLaterPositionWins() {
        val graph = HyperGraphFixedPointCalculator<String, String>(
            defaultValue = { "wide" },
            normalize = { _, _, new -> new }
        ).apply {
            addEdge(listOf("a", "a"), { l -> listOf("narrow", l[1]) }, "aa")
        }
        val h = graph.State()
        h.fixedPoint()
        assertEquals("wide", h.get("a"))
    }
}
