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

package sbf.support

import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import sbf.cfg.*
import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import sbf.inliner.FrameOverlappingStackArguments

class FrameOverlapAlertTest {
    private val load =
        SbfInstruction.Mem(Deref(8, Value.Reg(SbfRegister.R10), -4200), Value.Reg(SbfRegister.R1), isLoad = true)
    private val overlap = FrameOverlappingStackArguments(
        "handler",
        FrameAccess(LocatedSbfInstruction(Label.Address(0), 0, load), -4200),
    )

    @Test
    fun `a frame that overlaps its stack arguments is a warning that names every rule reaching it`() {
        val alert = frameOverlapAlert(overlap, listOf("rule_a", "rule_b"))

        val message = "[6002] Function \"handler\" uses at least 4200 bytes of stack, more than the 4096-byte frame " +
            "it was compiled for, and it passes arguments on the stack"
        Assertions.assertEquals("$message (rule_a, rule_b)", alert.message)
        Assertions.assertTrue(alert.hint.contains("The Prover still tries to check the listed rules")) { alert.hint }
        Assertions.assertTrue(alert.hint.contains(
            "With -solanaStackSize above 4096, the stack this function uses below r10 - 4096 is private to it " +
                "in the Prover, while on-chain it is the caller's frame or unmapped"
        )) { alert.hint }
        Assertions.assertTrue(alert.hint.contains("$message\nrules: rule_a, rule_b\n$load\n")) { alert.hint }
        Assertions.assertTrue(alert.hint.endsWith(
            "Prover help, not a confirmed fix:\n" +
                "Reduce the stack usage of this function to at most 4096 bytes, " +
                "for example by moving large locals to the heap with Box or by splitting the function."
        )) { alert.hint }
    }

    @Test
    fun `a long rule list is capped`() {
        val rules = (1..13).map { "rule_$it" }

        val alert = frameOverlapAlert(overlap, rules)

        val shown = rules.take(12).joinToString(", ")
        Assertions.assertTrue(alert.message.endsWith("($shown, and 1 more rules)")) { alert.message }
        Assertions.assertTrue(alert.hint.contains("rules: $shown, and 1 more rules\n")) { alert.hint }
    }
}
