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

package annotation

import org.junit.jupiter.params.provider.Arguments
import java.util.stream.Stream

interface MatrixProvider {
    fun provideMatrix(x: SolidityConfigMatrix): Stream<Arguments> {
        val overlap = x.solidityVersion.toSet().intersect(x.baseVersions.toSet())
        require(overlap.isEmpty()) {
            "A version must not be in both solidityVersion and baseVersions (it would run twice): $overlap"
        }
        require(x.baseVersions.isEmpty() || !x.withHeaders || x.headers.isNotEmpty()) {
            "baseVersions compile with the first applicable header, so headers must be non-empty when withHeaders is on"
        }

        // Columns: solc, [optimize], [header].
        fun row(v: SolidityVersion, optimize: Boolean?, header: String?): List<Any> =
            listOf<Any>(v.compilerName()) +
                (optimize?.let { listOf<Any>(it) } ?: emptyList()) +
                (header?.let { listOf<Any>(it) } ?: emptyList())

        val optimizeValues: List<Boolean?> = if (x.withOptimizeFlag) listOf(true, false) else listOf(null)

        // The header values applicable to a version: none if headers are off, a single "" for 0.8.x
        // when dropHeadersForV8 is set (ABIEncoderV2 is the default there), else the full header list.
        fun applicableHeaders(v: SolidityVersion): List<String?> = when {
            !x.withHeaders -> listOf(null)
            x.dropHeadersForV8 && v.majorVersion == 8 -> listOf("")
            else -> x.headers.toList()
        }

        // Full matrix: each optimize value x each applicable header.
        val full = x.solidityVersion.flatMap { v ->
            optimizeValues.flatMap { o -> applicableHeaders(v).map { h -> row(v, o, h) } }
        }

        // A single cheap config per version: optimize on, the first applicable header. For a pre-0.8.x
        // baseVersion that header is ABIEncoderV2 (headers[0]) -- the config that can distinguish it
        // from its family anchor (e.g. 7.0 vs the 6.11 anchor), so the row carries real coverage
        // instead of recompiling the anchor's bytecode; for 0.8.x it is "" (headers dropped there).
        val base = x.baseVersions.map { v ->
            row(v, if (x.withOptimizeFlag) true else null, applicableHeaders(v).first())
        }

        return (full + base).map { Arguments.of(*it.toTypedArray()) }.stream()
    }
}
