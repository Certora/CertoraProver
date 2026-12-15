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

package verifier

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import spec.cvlast.CVLType
import tac.Tag
import vc.data.*

/** Tests [AbstractTACChecker.requireWellTypedGhosts]. */
class RequireWellTypedGhostsTest : TACBuilderAuxiliaries() {
    private val ghost = intVar("ghost")
    private val ghostUf = FunctionInScope.UF(
        name = "ghost",
        paramSorts = listOf(),
        returnSort = Tag.Int,
        attribute = UFAttribute.Ghost,
        cvlResultType = CVLType.PureCVLType.Primitive.UIntK(128),
        cvlParamTypes = listOf(),
        declarationName = "ghost",
    )

    /** A program assigning the `uint128` ghost `ghost` the constant [value], as a dump edited by tooling may. */
    private fun assigning(value: Int) =
        TACProgramBuilder {
            ghost assign TACSymbol.Const(value.toBigInteger(), Tag.Int)
            havoc(i)
            x assign Lt(iS, 5.asTACExpr)
            assert(x)
        }.code.let { it.copy(symbolTable = it.symbolTable.mergeUfs(setOf(ghostUf))) }

    /** Seen in practice: a pinned program fixed a `uint128` ghost to -1. */
    @Test
    fun refusesAGhostAssignedAConstantOutsideItsType() {
        val e = assertThrows<IllegalStateException> { AbstractTACChecker.requireWellTypedGhosts(assigning(-1)) }
        assertTrue(e.message.orEmpty().contains("ghost"))
    }

    @Test
    fun acceptsAGhostAssignedAConstantInsideItsType() {
        assertDoesNotThrow { AbstractTACChecker.requireWellTypedGhosts(assigning(5)) }
    }
}
