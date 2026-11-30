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

import datastructures.*
import datastructures.stdcollections.*
import java.util.HashMap
import java.util.TreeSet
import log.*
import org.jetbrains.annotations.TestOnly
import utils.*
import utils.Color.Companion.blue
import utils.Color.Companion.green
import utils.Color.Companion.yellow

private val logger = Logger(LoggerTypes.INTERVALS_SIMPLIFIER)

/**
 * A fancy name for something pretty simple.
 *
 * The vertices (of type [V]) have values (of type [T]) attached to them. Each [Edge] holds a "transformation" on
 * the edge's vertices (can be more than 2 vertices, hence hyper-graph), that can change the values of these vertices.
 *
 * [State.fixedPoint] runs these edge transformations until reaching a fixed point.
 *
 * [defaultValue] gives the value of a vertex if it was never assigned before.
 * [normalize] is run before setting a new value, it takes the old and the new values of a vertex (after a
 * transformation), and returns the actual value to save.
 *
 * An edge that returns a vertex's current value as the same object is taken to leave it as it is, which needs
 * `normalize(v, x, x) == x`.
 */
class HyperGraphFixedPointCalculator<V, T : Any>(
    private val defaultValue: (V) -> T,
    /**
     * Activated before saving a value related to a vertex. It takes the vertex, the old value, and the new calculated
     * value. It returns the actual value to save.
     * There are a few use cases for this, but one is to avoid saving values that are too complex, and so [normalize]
     * would simplify them before actually saving them.
     */
    private val normalize: (V, T, T) -> T,
    private val maxFactor: Int = 4
) {
    private inner class Edge(
        /** The ids of the edge's vertices, see [vertexIds] */
        val ids: IntArray,
        val func: (List<T>) -> List<T>,
        val name: String,
        /** For ordering the edges in the work queue; edges that are added to the graph earlier come first */
        private val ordinal: Int
    ) : Comparable<Edge> {
        val vertices get() = ids.map { vertexList[it] }
        override fun toString() = name
        override fun compareTo(other: Edge) = ordinal.compareTo(other.ordinal)
    }

    /**
     * Each vertex gets an id, its position in [vertexList], so that states and edges work with arrays. Only looked up,
     * never iterated: a `java.util.HashMap` keeps each entry's hash next to its key, so a lookup doesn't load the other
     * vertices in its bucket to compare them.
     */
    private val vertexIds = HashMap<V, Int>()
    private val vertexList = mutableListOf<V>()

    /** vertex id -> its [defaultValue], computed once */
    private val defaults = mutableListOf<T>()

    /** vertex id -> the edges containing this vertex */
    private val vertexToEdges = mutableListOf<MutableList<Edge>>()
    private val allEdges = mutableListOf<Edge>()

    private fun idOf(v: V) =
        vertexIds.getOrPut(v) {
            vertexList += v
            defaults += defaultValue(v)
            vertexToEdges += mutableListOf<Edge>()
            vertexList.lastIndex
        }

    fun addEdge(vertices: List<V>, func: (List<T>) -> List<T>, name: String) {
        val e = Edge(vertices.map(::idOf).toIntArray(), func, name, ordinal = allEdges.size)
        allEdges += e
        for (id in e.ids) {
            val edges = vertexToEdges[id]
            if (edges.lastOrNull() !== e) {
                edges += e
            }
        }
    }

    fun addEdge(v1: V, v2: V, func: (T, T) -> List<T>, name: String) {
        addEdge(listOf(v1, v2), { l -> func(l[0], l[1]) }, name)
    }

    /** [values] is indexed by vertex id, and holds a value for every vertex that was ever given one */
    inner class State private constructor(private val values: ArrayList<T?>) {
        constructor() : this(ArrayList())

        private fun valueOf(id: Int) = values.getOrNull(id)

        private fun setValue(id: Int, t: T) {
            while (values.size <= id) {
                values += null
            }
            values[id] = t
        }

        fun get(v: V) = vertexIds[v]?.let { valueOf(it) ?: defaults[it] } ?: defaultValue(v)
        fun getOrNull(v: V) = vertexIds[v]?.let(::valueOf)
        fun set(v: V, t: T) {
            val id = idOf(v)
            setValue(id, normalize(v, valueOf(id) ?: defaults[id], t))
        }

        /** Sets [v] to [t] as is, for a [t] that [normalize] would leave as it is */
        fun setNormalized(v: V, t: T) = setValue(idOf(v), t)

        val vertices: Set<V>
            get() = values.indices.filter { values[it] != null }.mapToSet { vertexList[it] }

        fun duplicate() = State(ArrayList(values))

        /**
         * [startWith] is the set of vertices we consider "changed" when we start, i.e., any edge that contains them
         * should be run. If this is null, then all edges should be run.
         */
        fun fixedPoint(startWith: Collection<V>? = null) {
            if (allEdges.isEmpty()) {
                return
            }

            // We use a TreeSet as a queue to get the edges in the order they were added to the graph.
            val queue: TreeSet<Edge> = startWith
                ?.flatMapTo(TreeSet()) { v -> vertexIds[v]?.let { vertexToEdges[it] }.orEmpty() }
                ?: TreeSet(allEdges)

            var count = 0
            val maxCount = allEdges.size * maxFactor
            var next = queue.firstOrNull()
            while (next != null) {
                val e = next
                if (++count > maxCount) {
                    logger.warn {
                        "Factor of $maxFactor exceeded. Stopping fixed point computation"
                    }
                    break
                }
                val olds = e.ids.map { id -> valueOf(id) ?: defaults[id] }
                val news = e.func(olds)
                logger.trace {
                    "${e.green}\n" +
                        zip(e.vertices, olds, news).joinToString("\n") { (v, o, n) ->
                            "   ${v.yellow} : ${
                                "$o -> $n".letIf(o != n) {
                                    it.blue
                                }
                            }"
                        }
                }
                e.ids.forEachIndexed { j, id ->
                    // In case the vertex is used twice by this edge, `values` holds its most up-to-date value
                    val old = valueOf(id) ?: defaults[id]
                    // the edge gives the vertex its current value, and normalizing a value against itself keeps it.
                    if (news[j] === old) {
                        return@forEachIndexed
                    }
                    val v = vertexList[id]
                    val normalizedNew = normalize(v, old, news[j])
                    if (normalizedNew != old) {
                        setValue(id, normalizedNew)
                        queue += vertexToEdges[id]
                    }
                }
                queue -= e

                // We traverse the edges in queue in the order in which they were added to the graph, continuing on to
                // "later" edges even if "earlier" edges are added to the queue.  When we've exhausted the "later"
                // edges, we start over with the "early" ones. Experimentally, this seems to be a good heuristic for
                // convergence speed.
                next = queue.higher(e) ?: queue.firstOrNull()
            }
            logger.debug {
                "edgeCalculations = $count, edges = ${allEdges.size}, factor = ${count / allEdges.size}"
            }
        }

        @TestOnly
        fun edgesString() =
            allEdges.joinToString("\n") { e ->
                "$e : ${e.vertices}"
            }
    }

}
