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

package dwarf

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SymbolTest {
    private fun symbol(line: UInt, column: UInt) = Symbol(
        column = column,
        discriminator = 0U,
        fileName = "src/lib.rs",
        functionName = "f",
        line = line,
        startAddress = "",
        startFileName = "",
        startLine = 0U,
    )

    @Test
    fun zeroColumnKeepsLine() {
        val range = symbol(line = 12U, column = 0U).toRange()
        assertNotNull(range)
        assertEquals("src/lib.rs", range!!.file)
        assertEquals(12, range.lineNumber)
    }

    @Test
    fun zeroLineHasNoLocation() {
        assertNull(symbol(line = 0U, column = 4U).toRange())
    }
}
