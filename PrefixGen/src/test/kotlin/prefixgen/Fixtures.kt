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
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package prefixgen

import prefixgen.FileUtils.deserialize
import prefixgen.data.TaggedFile.Companion.into
import prefixgen.fuzzer.RunData
import java.nio.file.Path

/**
 * Test resources under `prefixgen/`: test cases of real explorations (names of contracts, functions and variables
 * replaced by neutral ones), each with the decoding expected by an independent implementation, and a small
 * exploration tree of a toy vault with a matching SDC, bindings file and setup function.
 */
object Fixtures {
    fun path(rel: String): Path = Path.of(
        requireNotNull(Fixtures::class.java.classLoader.getResource("prefixgen/$rel")) { "missing test resource $rel" }.toURI()
    )

    fun resumeData(base: Path): SequenceGenerator.ResumeData =
        TestCase(base, null).resumeDataPath.toFile().into<SequenceGenerator.ResumeData>().deserialize()

    fun calldata(base: Path): String =
        TestCase(base, null).runDataPath.toFile().into<RunData>().deserialize().calldata

    fun leaf(name: String): Path = path("leaves/$name.data.json").resolveSibling(name)
}
