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

package rules

import decompiler.BMCRunner.Companion.unwindingCondMsg
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import rules.RuleCheckResult.AssertOrigin
import tac.MetaMap
import vc.data.GeneratedAssertKind
import vc.data.TACCmd
import vc.data.TACMeta
import vc.data.TACSymbol

class AssertOriginTest {
    private fun assertWith(meta: MetaMap, msg: String = "msg") = TACCmd.Simple.AssertCmd(TACSymbol.False, msg, meta)

    @Test
    fun userAssert() {
        val origin = AssertOrigin(assertWith(MetaMap(TACMeta.CVL_USER_DEFINED_ASSERT)))
        assertEquals(AssertOrigin.User, origin)
        assertEquals("user", origin?.repString)
    }

    @Test
    fun originFollowsMetaNotMessage() {
        val origin = AssertOrigin(assertWith(MetaMap(TACMeta.CVL_USER_DEFINED_ASSERT), unwindingCondMsg()))
        assertEquals(AssertOrigin.User, origin)
    }

    @Test
    fun generatedAssertWithoutKindHasNoOrigin() {
        assertNull(AssertOrigin(assertWith(MetaMap())))
    }

    @Test
    fun generatedAssertKinds() {
        val expected = mapOf(
            GeneratedAssertKind.LOOP_UNWINDING to "loopUnwinding",
            GeneratedAssertKind.CANNOT_OVERFLOW to "cannotOverflow",
            GeneratedAssertKind.UNRESOLVED_CPI to "unresolvedCpi",
            GeneratedAssertKind.PANIC to "panic",
            GeneratedAssertKind.HASHING_BOUND to "hashingBound",
            GeneratedAssertKind.RECURSION_LIMIT to "recursionLimit",
            GeneratedAssertKind.STACK_SIZE_LIMIT to "stackSizeLimit",
            GeneratedAssertKind.UNRESOLVED_JUMP to "unresolvedJump",
            GeneratedAssertKind.CONTRACT_CREATION_BOUND to "contractCreationBound",
            GeneratedAssertKind.MEMCPY_OVERLAP to "memcpyOverlap",
            GeneratedAssertKind.UNSUPPORTED_HOST_FUNCTION to "unsupportedHostFunction",
        )
        assertEquals(GeneratedAssertKind.entries.toSet(), expected.keys)
        GeneratedAssertKind.entries.forEach { kind ->
            val origin = AssertOrigin(assertWith(MetaMap(TACMeta.GENERATED_ASSERT_KIND to kind)))
            assertEquals(AssertOrigin.Generated(kind), origin)
            assertEquals(expected[kind], origin?.repString)
        }
    }
}
