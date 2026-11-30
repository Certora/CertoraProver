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

package sbf

import annotations.PollutesGlobalState
import dwarf.DWARFOperation
import dwarf.Discriminant
import dwarf.Offset
import dwarf.RustType
import dwarf.RustTypeId
import dwarf.Variant
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import report.calltrace.formatter.toInstantiatedDisplayPaths
import sbf.dwarf.EvaluationResult
import sbf.dwarf.toExpression
import java.math.BigInteger

/** DWARF values the call trace must survive: each of these used to throw and cost the rule its call trace. */
class SolanaDwarfValueTest {
    @Test
    fun locationThatPushesNothingHasNoValue() {
        // a lone DW_OP_stack_value: no operand on the evaluation stack (was: Index -1 out of bounds)
        val expr = listOf<DWARFOperation>(DWARFOperation.StackValue).toExpression { _, _ -> error("no register read") }
        assertNull(expr)
    }

    @OptIn(PollutesGlobalState::class) // the type registry is reset to its initial (empty) state at the end
    @Test
    fun enumVariantWithoutFieldsIsShownByItsName() {
        // `Option::None`: the matched variant's type has no fields, so no offsets (was: NoSuchElementException)
        val none = RustTypeId(1UL, 0UL)
        val tag = RustTypeId(2UL, 0UL)
        RustType.initializeRegistry(
            mapOf(none to RustType.Struct("None", setOf(), 0UL), tag to RustType.U8)
        )
        try {
            assertNotNull(noneOption(none, tag))
        } finally {
            RustType.initializeRegistry(mapOf())
        }
    }

    private fun noneOption(none: RustTypeId, tag: RustTypeId): Any? {
        val option = RustType.VariantPart(
            Discriminant(tag, Offset(0UL)),
            setOf(Variant("None", 0UL, none)),
            8UL
        )
        val path = option.toInstantiatedDisplayPaths(
            "opt",
            mapOf(Offset(0UL) to EvaluationResult.Concrete(BigInteger.ZERO)),
            deref = false,
            offset = Offset(0UL)
        )
        return path
    }
}
