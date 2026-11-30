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

package tac.generation

import analysis.CommandWithRequiredDecls
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tac.MetaMap
import vc.data.GeneratedAssertKind
import vc.data.TACCmd
import vc.data.TACMeta
import vc.data.asTACExpr

class TrapTest {
    private fun CommandWithRequiredDecls<TACCmd.Simple>.assertKind() =
        cmds.filterIsInstance<TACCmd.Simple.AssertCmd>().single().meta[TACMeta.GENERATED_ASSERT_KIND]

    @Test
    fun aTrapCheckedAsAnAssertIsAPanic() {
        assertEquals(GeneratedAssertKind.PANIC, Trap.trap("trap", TrapMode.ASSERT).assertKind())
        assertEquals(GeneratedAssertKind.PANIC, Trap.assert("trap", TrapMode.ASSERT) { false.asTACExpr }.assertKind())
    }

    @Test
    fun aTrapKeepsAMoreSpecificKind() {
        val meta = MetaMap(TACMeta.GENERATED_ASSERT_KIND to GeneratedAssertKind.LOOP_UNWINDING)
        assertEquals(
            GeneratedAssertKind.LOOP_UNWINDING,
            Trap.assert("trap", TrapMode.ASSERT, meta) { false.asTACExpr }.assertKind()
        )
    }
}
