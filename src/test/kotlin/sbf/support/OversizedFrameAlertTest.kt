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
import sbf.DefaultElfFileView
import sbf.callgraph.MutableSbfCallGraph
import sbf.cfg.*
import sbf.disassembler.GlobalVariables
import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import sbf.inliner.InlinerConfigFromFile
import sbf.testing.SbfTestDSL

class OversizedFrameAlertTest {
    private val load =
        SbfInstruction.Mem(Deref(8, Value.Reg(SbfRegister.R10), -4200), Value.Reg(SbfRegister.R1), isLoad = true)
    private val lowestAccess = FrameAccess(LocatedSbfInstruction(Label.Address(0), 0, load), -4200)
    private val overlap = OversizedFrame.PassesStackArguments("handler", lowestAccess)

    private val privateStack =
        "With -solanaStackSize above 4096, the stack this function uses below r10 - 4096 is private to it in the " +
            "Prover. On-chain, an access below r10 - 4096 either faults or lands in the caller's frame. " +
            "So results that depend on that stack may not hold on-chain."

    private val help =
        "Prover help, not a confirmed fix:\n" +
            "Reduce the stack usage of this function to at most 4096 bytes, " +
            "for example by moving large locals to the heap with Box or by splitting the function."

    @Test
    fun `a frame that overlaps its stack arguments is a warning that names every rule reaching it`() {
        val alert = oversizedFrameAlert(overlap, listOf("rule_a", "rule_b"))

        val message = "[6002] Function \"handler\" uses at least 4200 bytes of stack, more than the 4096-byte frame " +
            "it was compiled for, and it passes arguments on the stack"
        Assertions.assertEquals("$message (rule_a, rule_b)", alert.message)
        Assertions.assertTrue(alert.hint.contains("The Prover still tries to check the listed rules")) { alert.hint }
        Assertions.assertTrue(alert.hint.contains(privateStack)) { alert.hint }
        Assertions.assertTrue(alert.hint.contains("$message\nrules: rule_a, rule_b\n$load\n")) { alert.hint }
        Assertions.assertTrue(alert.hint.endsWith(help)) { alert.hint }
    }

    @Test
    fun `a frame without stack arguments gets its own warning`() {
        val alert = oversizedFrameAlert(OversizedFrame.NoStackArguments("handler", lowestAccess), listOf("rule_a"))

        val message = "[6003] Function \"handler\" uses at least 4200 bytes of stack, more than the 4096-byte frame " +
            "it was compiled for"
        Assertions.assertEquals("$message (rule_a)", alert.message)
        val explanation = "The Prover still tries to check the listed rules. $privateStack"
        Assertions.assertTrue(alert.hint.startsWith(explanation)) { alert.hint }
        Assertions.assertTrue(alert.hint.contains("$message\nrules: rule_a\n$load\n")) { alert.hint }
        Assertions.assertTrue(alert.hint.endsWith(help)) { alert.hint }
    }

    @Test
    fun `a long rule list is capped`() {
        val rules = (1..13).map { "rule_$it" }

        val alert = oversizedFrameAlert(overlap, rules)

        val shown = rules.take(12).joinToString(", ")
        Assertions.assertTrue(alert.message.endsWith("($shown, and 1 more rules)")) { alert.message }
        Assertions.assertTrue(alert.hint.contains("rules: $shown, and 1 more rules\n")) { alert.hint }
    }

    /**
     * `rule_a` and `rule_b` both call `foo`, whose frame overlaps its stack arguments. `rule_b` also reads below its
     * compiled frame itself without passing stack arguments.
     */
    private fun prog(): MutableSbfCallGraph {
        val ruleA = SbfTestDSL.makeCFG("rule_a") {
            bb(0) {
                "foo"()
                exit()
            }
        }
        val ruleB = SbfTestDSL.makeCFG("rule_b") {
            bb(0) {
                r1 = r10[-4400]
                "foo"()
                exit()
            }
        }
        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                r1 = r10[-4200]
                r5 = r10
                "sol_memset_"()
                exit()
            }
        }
        listOf(ruleA, ruleB, foo).forEach { it.normalize() }
        return MutableSbfCallGraph(
            mutableListOf(ruleA, ruleB, foo),
            setOf("rule_a", "rule_b"),
            GlobalVariables(DefaultElfFileView),
        )
    }

    private val rules = listOf(
        RuleEntry("rule_a", "rule_a"),
        RuleEntry("rule_b_sanity", "rule_b"),
        RuleEntry("rule_b", "rule_b"),
        RuleEntry("rule_missing", "missing"),
    )

    private fun alerts(stackFrameSize: Long) =
        oversizedFrameAlerts(rules, prog(), InlinerConfigFromFile(listOf(), listOf()), stackFrameSize)

    @Test
    fun `rules that reach one oversized frame share one alert, and a missing function reaches none`() {
        val (fooAlert, ruleBAlert) = alerts(stackFrameSize = 8192).map { it.message }.also {
            Assertions.assertEquals(2, it.size) { "$it" }
        }

        Assertions.assertTrue(fooAlert.startsWith("[6002] Function \"foo\" uses at least 4200 bytes")) { fooAlert }
        Assertions.assertTrue(fooAlert.endsWith("(rule_a, rule_b_sanity, rule_b)")) { fooAlert }
        Assertions.assertTrue(ruleBAlert.startsWith("[6003] Function \"rule_b\" uses at least 4400 bytes")) {
            ruleBAlert
        }
        Assertions.assertTrue(ruleBAlert.endsWith("(rule_b_sanity, rule_b)")) { ruleBAlert }
    }

    @Test
    fun `a frame without stack arguments is not reported at the compiled stack size`() {
        val messages = alerts(stackFrameSize = 4096).map { it.message }

        Assertions.assertEquals(1, messages.size) { "$messages" }
        Assertions.assertTrue(messages.single().startsWith("[6002] Function \"foo\"")) { messages.single() }
    }
}
