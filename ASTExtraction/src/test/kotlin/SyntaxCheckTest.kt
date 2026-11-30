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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import spec.CVLSource

class SyntaxCheckTest {
    @Test
    fun `the AST lists every import and use declaration`() {
        val spec = """
            import "a.spec";
            import "b.spec";
            use rule r;
            use invariant inv1;
            use invariant inv2 filtered { f -> true }
            rule s() { assert true; }
        """.trimIndent()

        val result = syntaxCheckResult(CVLSource.Raw(name = "test.spec", rawTxt = spec, isImported = false))

        val ast = checkNotNull(result.ast) { "diagnostics: ${result.diagnostics}" }
        assertEquals(listOf("a.spec", "b.spec"), ast.importedSpecFiles.map { it.specFileName })
        assertEquals(listOf("r"), ast.useDeclarations.importedRules.map { it.id })
        assertEquals(listOf("inv1", "inv2"), ast.useDeclarations.importedInvariants.map { it.id })
        assertEquals(
            listOf(2, 3, 4),
            ast.useDeclarations.importedRulesAndInvariants.map { (it.range as utils.Range.Range).start.line.toInt() },
        )
    }
}
