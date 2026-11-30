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

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

class TestCaseTest {
    private fun TestCase.path(root: Path) = testName.relativeTo(root).toString()

    @Test
    fun walkGivesTheExplorersParents() {
        val root = Fixtures.path("tree")
        val all = TestCase.walk(root).associateBy { it.path(root) }
        assertEquals(setOf("harness1", "harness2", "harness1_ext/harness0", "harness1_ext/harness2"), all.keys)
        assertNull(all["harness1"]!!.parent)
        assertEquals("harness1", all["harness1_ext/harness0"]!!.parent!!.path(root))
        assertEquals(0, all["harness2"]!!.searchDepth)
        assertEquals(1, all["harness1_ext/harness2"]!!.searchDepth)
        assertEquals(setOf("harness1_ext/harness0", "harness1_ext/harness2", "harness2"),
            all.values.filter(TestCase::isLeaf).map { it.path(root) }.toSet())
    }

    /**
     * A mutant of `T` sits in `T_mut` and has the parent of `T`; its extensions extend the mutant.
     */
    @Test
    fun walkGivesAMutantTheParentOfItsOriginal(@TempDir dir: Path) {
        val src = Fixtures.path("tree")
        Files.walk(src).use { paths ->
            for(p in paths.filter { it.isRegularFile() }) {
                val dest = dir.resolve(src.relativize(p).toString())
                dest.parent.createDirectories()
                p.copyTo(dest)
            }
        }
        val original = TestCase(dir.resolve("harness1_ext/harness0"), null)
        val mutant = TestCase(original.mutantsPath.resolve("harness_mutant0"), null)
        val mutantExtension = TestCase(mutant.extensionsDir.resolve("harness0"), null)
        for(t in listOf(mutant, mutantExtension)) {
            t.solSourcePath.parent.createDirectories()
            original.solSourcePath.copyTo(t.solSourcePath)
            original.resumeDataPath.copyTo(t.resumeDataPath)
        }
        val all = TestCase.walk(dir).associateBy { it.path(dir) }
        val m = all["harness1_ext/harness0_mut/harness_mutant0"]!!
        assertEquals("harness1", m.parent!!.path(dir))
        assertEquals(1, m.searchDepth)
        assertEquals(m, all["harness1_ext/harness0_mut/harness_mutant0_ext/harness0"]!!.parent)
        assertFalse(m.isCompleted())
    }
}
