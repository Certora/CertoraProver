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
import org.junit.jupiter.api.assertThrows
import report.TreeViewLocation
import sbf.cfg.*
import sbf.disassembler.Label
import sbf.disassembler.SbfRegister
import sbf.tac.heapAllocator
import utils.Range
import utils.SourcePosition

class EncodingFailureAlertsTest {
    @Test
    fun `no failures emit no alerts`() {
        Assertions.assertEquals(emptyList<EncodingAlert>(), encodingFailureAlerts(emptyList()))
    }

    @Test
    fun `same site collapses and 3308 omits its help`() {
        val derefSource = sourceBlock(
            "source: src/crate.rs:10",
            "  from: src/lib.rs:20",
            "  from: src/program.rs:30",
        )
        val derefDev = "absolute dereference"
        val derefNames = listOf("rule_a", "rule_b", "rule_a-child", "rule_b-child")
        val loadSource = sourceBlock("source: src/program.rs:40")
        val loadDev = "unknown pointer"
        val loadNames = listOf("rule_c", "rule_c-child")
        val jump = location("src/program.rs", 29u)

        val alerts = encodingFailureAlerts(
            derefNames.map {
                failure(
                    ruleName = it,
                    code = 3308,
                    userMessage = "illegal dereference of an absolute address",
                    help = "UNIQUE_3308_HELP",
                    sourceBlock = derefSource,
                    devMessage = derefDev,
                    devAddress = 0x10UL,
                    jumpToDefinition = jump,
                )
            } + loadNames.map {
                failure(
                    ruleName = it,
                    code = 3003,
                    userMessage = "dereference of an unknown pointer",
                    help = "summarize the call",
                    sourceBlock = loadSource,
                    devMessage = loadDev,
                    devAddress = 0x20UL,
                )
            }
        )

        Assertions.assertEquals(2, alerts.size)
        val deref = alerts[0]
        val listedDeref = derefNames.joinToString(", ")
        Assertions.assertEquals(
            "[3308] illegal dereference of an absolute address ($listedDeref)",
            deref.message,
        )
        Assertions.assertEquals(jump, deref.jumpToDefinition)
        Assertions.assertEquals(
            pointerPreamble + "\n" +
                absoluteAddressSentence + "\n\n" +
                "[3308] illegal dereference of an absolute address\n" +
                "rules: $listedDeref\n" +
                derefSource.trimEnd('\n') + "\n" +
                "at 0x10: $derefDev",
            deref.hint,
        )
        Assertions.assertFalse(deref.hint.contains("UNIQUE_3308_HELP"))
        Assertions.assertFalse(deref.hint.contains("Prover help"))

        val load = alerts[1]
        val listedLoad = loadNames.joinToString(", ")
        Assertions.assertEquals(
            "[3003] dereference of an unknown pointer ($listedLoad)",
            load.message,
        )
        Assertions.assertNull(load.jumpToDefinition)
        Assertions.assertEquals(
            pointerPreamble + "\n\n" +
                "[3003] dereference of an unknown pointer\n" +
                "rules: $listedLoad\n" +
                loadSource.trimEnd('\n') + "\n" +
                "at 0x20: $loadDev\n\n" +
                "Prover help, not a confirmed fix:\n" +
                "summarize the call",
            load.hint,
        )
        Assertions.assertFalse(load.hint.contains("-solanaAggressiveGlobalDetection"))
    }

    @Test
    fun `pointer site keeps encoding order and the first address`() {
        val firstJump = location("program/src/a.rs", 1u)
        val secondJump = location("program/src/b.rs", 2u)
        val alerts = encodingFailureAlerts(
            listOf(
                failure(
                    ruleName = "rule_b",
                    userMessage = "first wording",
                    help = "first help",
                    sourceBlock = "source: same.rs:1\n",
                    devMessage = "same dev",
                    devAddress = 0x1111UL,
                    jumpToDefinition = firstJump,
                ),
                failure(
                    ruleName = "rule_a",
                    code = 3001,
                    sourceBlock = "source: other.rs:2\n",
                    devMessage = "other dev",
                ),
                failure(
                    ruleName = "rule_c",
                    userMessage = "second wording",
                    help = "second help",
                    sourceBlock = "source: same.rs:1\n",
                    devMessage = "same dev",
                    devAddress = 0x2222UL,
                    jumpToDefinition = secondJump,
                ),
            )
        )

        Assertions.assertEquals(2, alerts.size)
        Assertions.assertEquals(firstJump, alerts[0].jumpToDefinition)
        Assertions.assertEquals(
            "[3003] first wording (rule_b, rule_c)",
            alerts[0].message,
        )
        Assertions.assertTrue(alerts[0].hint.contains("rules: rule_b, rule_c"))
        Assertions.assertTrue(alerts[0].hint.contains("at 0x1111: same dev"))
        Assertions.assertFalse(alerts[0].hint.contains("0x2222"))
        Assertions.assertTrue(alerts[0].hint.contains("first help"))
        Assertions.assertFalse(alerts[0].hint.contains("second help"))
        Assertions.assertFalse(alerts[0].hint.contains("second wording"))
        Assertions.assertEquals("[3001] user message 3001 (rule_a)", alerts[1].message)
    }

    @Test
    fun `no assertion failures are one site with a fixed message`() {
        val alerts = encodingFailureAlerts(
            listOf(
                failure(
                    ruleName = "rule_a",
                    code = 4000,
                    userMessage = "Nothing to verify. Rule rule_a has no assertions",
                    kind = EncodingFailureKind.NO_ASSERTION,
                ),
                failure(
                    ruleName = "rule_b-rule_not_vacuous_cvlr",
                    code = 4000,
                    userMessage = "Nothing to verify. Rule rule_b-rule_not_vacuous_cvlr has no assertions",
                    kind = EncodingFailureKind.NO_ASSERTION,
                ),
            )
        )

        Assertions.assertEquals(1, alerts.size)
        val names = "rule_a, rule_b-rule_not_vacuous_cvlr"
        Assertions.assertEquals(
            "[4000] Nothing to verify. The listed rules have no assertions ($names)",
            alerts[0].message,
        )
        Assertions.assertEquals(
            "The listed rules have no assertion the prover can see. " +
                "This is not an internal prover crash. " +
                "Resubmitting this draft fails the same way until each listed rule has an assertion.\n\n" +
                "[4000] Nothing to verify. The listed rules have no assertions\n" +
                "rules: $names",
            alerts[0].hint,
        )
        Assertions.assertNull(alerts[0].jumpToDefinition)
        Assertions.assertFalse(alerts[0].hint.contains("Rule rule_a has no assertions"))
    }

    @Test
    fun `smashed stack and unsupported call keep different messages apart and copy help`() {
        val alerts = encodingFailureAlerts(
            listOf(
                failure(
                    ruleName = "rule_small",
                    code = 6000,
                    userMessage = "stack exceeded by 8",
                    help = "raise the stack",
                    devMessage = "r10 = r10 + 1",
                    kind = EncodingFailureKind.SMASHED_STACK,
                ),
                failure(
                    ruleName = "rule_also_small",
                    code = 6000,
                    userMessage = "stack exceeded by 8",
                    help = "raise the stack",
                    devMessage = "r10 = r10 + 1",
                    kind = EncodingFailureKind.SMASHED_STACK,
                ),
                failure(
                    ruleName = "rule_bigger",
                    code = 6000,
                    userMessage = "stack exceeded by 32",
                    help = "raise it further",
                    devMessage = "r10 = r10 + 1",
                    kind = EncodingFailureKind.SMASHED_STACK,
                ),
                failure(
                    ruleName = "rule_call",
                    code = 7000,
                    userMessage = "muloti4 is unsupported",
                    help = "do not call __multi3",
                    kind = EncodingFailureKind.UNSUPPORTED_CALL,
                ),
                failure(
                    ruleName = "rule_other_call",
                    code = 7000,
                    userMessage = "udivti3 is unsupported",
                    help = "do not call __udivti3",
                    kind = EncodingFailureKind.UNSUPPORTED_CALL,
                ),
            )
        )

        Assertions.assertEquals(4, alerts.size)
        Assertions.assertEquals(
            "[6000] stack exceeded by 8 (rule_small, rule_also_small)",
            alerts[0].message,
        )
        Assertions.assertTrue(alerts[0].hint.startsWith(
            "The Solana front end could not encode the listed rules because the stack frame was too small. "
        ))
        Assertions.assertTrue(alerts[0].hint.contains("r10 = r10 + 1"))
        Assertions.assertFalse(alerts[0].hint.contains("at 0x"))
        Assertions.assertTrue(alerts[0].hint.endsWith("Prover help, not a confirmed fix:\nraise the stack"))
        Assertions.assertEquals("[6000] stack exceeded by 32 (rule_bigger)", alerts[1].message)
        Assertions.assertTrue(alerts[1].hint.contains("raise it further"))
        Assertions.assertEquals("[7000] muloti4 is unsupported (rule_call)", alerts[2].message)
        Assertions.assertTrue(alerts[2].hint.startsWith(
            "The Solana front end could not encode the listed rules because of an unsupported call. "
        ))
        Assertions.assertTrue(alerts[2].hint.contains("do not call __multi3"))
        Assertions.assertEquals("[7000] udivti3 is unsupported (rule_other_call)", alerts[3].message)
    }

    @Test
    fun `a site alert lists at most twelve rule names`() {
        val names = (1..13).map { "rule_$it" }
        val alerts = encodingFailureAlerts(names.map { failure(it, sourceBlock = "source: one.rs:1\n") })

        Assertions.assertEquals(1, alerts.size)
        val shown = (1..12).map { "rule_$it" }.joinToString(", ")
        val capped = "$shown, and 1 more rules"
        Assertions.assertEquals("[3003] user message 3003 ($capped)", alerts[0].message)
        Assertions.assertTrue(alerts[0].hint.contains("rules: $capped"))
        Assertions.assertFalse(alerts[0].message.contains("rule_13"))
        Assertions.assertFalse(alerts[0].hint.contains("rule_13"))
    }

    @Test
    fun `eight sites do not overflow`() {
        val alerts = encodingFailureAlerts((1..8).map { site(it) })
        Assertions.assertEquals(8, alerts.size)
        Assertions.assertFalse(alerts.any { it.hint.contains("were omitted") })
    }

    @Test
    fun `overflow names every omitted rule and drops source help and the 3308 sentence`() {
        val emitted = (1..8).map { site(it) }
        val omitted = listOf(
            failure(
                ruleName = "rule_a",
                code = 3003,
                sourceBlock = "source: omit-1.rs:1\n",
                devMessage = "DEV_OMIT",
                help = "HELP_OMIT",
            ),
            failure(
                ruleName = "rule_a-rule_not_vacuous_cvlr",
                code = 3003,
                sourceBlock = "source: omit-2.rs:2\n",
                devMessage = "DEV_OMIT_2",
            ),
            failure(
                ruleName = "rule_b",
                code = 3308,
                userMessage = "illegal dereference of an absolute address",
                help = "HELP_3308",
                sourceBlock = "source: omit-3.rs:3\n",
                devMessage = "DEV_3308",
                devAddress = 0x1UL,
            ),
        )
        val alerts = encodingFailureAlerts(emitted + omitted)

        Assertions.assertEquals(9, alerts.size)
        val overflow = alerts[8]
        Assertions.assertNull(overflow.jumpToDefinition)
        Assertions.assertEquals(
            "3 more encoding sites omitted (codes 3003, 3308)",
            overflow.message,
        )
        Assertions.assertEquals(
            "The Solana front end could not encode the listed rules. " +
                "This is not an internal prover crash. " +
                "Resubmitting this draft fails the same way until those rules or the program change.\n" +
                "3 more sites were omitted.\n" +
                "codes: 3003, 3308\n" +
                "rules: rule_a, rule_a-rule_not_vacuous_cvlr, rule_b\n" +
                "Full source blocks for these sites are in Results.txt.",
            overflow.hint,
        )
        Assertions.assertFalse(overflow.hint.contains("HELP_OMIT"))
        Assertions.assertFalse(overflow.hint.contains("HELP_3308"))
        Assertions.assertFalse(overflow.hint.contains("DEV_OMIT"))
        Assertions.assertFalse(overflow.hint.contains("omit-1"))
        Assertions.assertFalse(overflow.hint.contains("-solanaAggressiveGlobalDetection"))
        Assertions.assertFalse(overflow.message.contains("rule_a"))
        Assertions.assertFalse(alerts[0].hint.contains("rule_a"))
    }

    @Test
    fun `one omitted site is singular and still lists every omitted name`() {
        val omittedNames = (1..13).map { "omitted_$it" }
        val failures = (1..8).map { site(it) } + omittedNames.map {
            failure(ruleName = it, code = 3005, sourceBlock = "source: omitted.rs:1\n")
        }
        val alerts = encodingFailureAlerts(failures)
        val overflow = alerts.last()
        Assertions.assertEquals(
            "1 more encoding site omitted (codes 3005)",
            overflow.message,
        )
        Assertions.assertTrue(overflow.hint.contains("1 more site was omitted."))
        Assertions.assertEquals(
            "rules: ${omittedNames.joinToString(", ")}",
            overflow.hint.lineSequence().first { it.startsWith("rules:") },
        )
        Assertions.assertFalse(overflow.hint.contains("and 1 more rules"))
    }

    @Test
    fun `a dev message without an address is still shown`() {
        val alerts = encodingFailureAlerts(
            listOf(failure(ruleName = "rule_a", devMessage = "instruction text", devAddress = null))
        )
        Assertions.assertTrue(alerts.single().hint.contains("\ninstruction text"))
        Assertions.assertFalse(alerts.single().hint.contains("at 0x"))
    }

    private fun site(index: Int) = failure(
        ruleName = "emitted_$index",
        code = 3001,
        sourceBlock = "source: emitted-$index.rs:1\n",
    )

    @Test
    fun `heap exhaustion is reported as an alert with the option in its help`() {
        val error = assertThrows<HeapExhausted> {
            heapAllocator().next(33280UL)
        }

        val alerts = encodingFailureAlerts(listOfNotNull(encodingFailureOrNull("rule_logs", error)))

        Assertions.assertEquals(1, alerts.size)
        Assertions.assertEquals(
            "[6001] Heap allocations in this rule reached 33280 bytes, " +
                "exceeding the bound of 32768 bytes set by \"-solanaHeapSize\" (rule_logs)",
            alerts[0].message,
        )
        Assertions.assertTrue(alerts[0].hint.startsWith(
            "The Solana front end could not encode the listed rules because their heap allocations exceeded " +
                "the heap bound. "
        ))
        Assertions.assertTrue(alerts[0].hint.endsWith(
            "Prover help, not a confirmed fix:\n" +
                "Please increase the heap bound with option \"-solanaHeapSize N\", where N is at least 65536."
        ))
        Assertions.assertNull(alerts[0].jumpToDefinition)
    }

    @Test
    fun `a frame that overlaps its stack arguments is reported without suggesting a larger stack`() {
        val load = SbfInstruction.Mem(Deref(8, Value.Reg(SbfRegister.R10), -4200), Value.Reg(SbfRegister.R1), isLoad = true)
        val error = FrameOverlapsStackArguments("handler", FrameAccess(LocatedSbfInstruction(Label.Address(0), 0, load), -4200))

        val alerts = encodingFailureAlerts(listOfNotNull(encodingFailureOrNull("rule_handler", error)))

        Assertions.assertEquals(1, alerts.size)
        Assertions.assertEquals(
            "[6002] Function \"handler\" uses at least 4200 bytes of stack, more than the 4096-byte frame " +
                "it was compiled for, and it passes arguments on the stack (rule_handler)",
            alerts[0].message,
        )
        Assertions.assertTrue(alerts[0].hint.startsWith(
            "The Solana front end could not encode the listed rules because a function needs a larger stack frame " +
                "than it was compiled for and passes arguments on the stack. "
        ))
        Assertions.assertTrue(alerts[0].hint.endsWith(
            "Prover help, not a confirmed fix:\n" +
                "Reduce the stack usage of this function to at most 4096 bytes, " +
                "for example by moving large locals to the heap with Box or by splitting the function."
        ))
    }

    private fun failure(
        ruleName: String,
        code: Int = 3003,
        userMessage: String = "user message $code",
        help: String = "",
        sourceBlock: String = "",
        devMessage: String = "",
        devAddress: ULong? = null,
        jumpToDefinition: TreeViewLocation? = null,
        kind: EncodingFailureKind = EncodingFailureKind.POINTER_ANALYSIS,
    ) = EncodingFailure(
        ruleName = ruleName,
        code = code,
        userMessage = userMessage,
        help = help,
        sourceBlock = sourceBlock,
        devMessage = devMessage,
        devAddress = devAddress,
        jumpToDefinition = jumpToDefinition,
        kind = kind,
    )

    private fun sourceBlock(vararg lines: String) = lines.joinToString("\n") + "\n"

    private fun location(file: String, line: UInt): Range.Range {
        val pos = SourcePosition(line, 0u)
        return Range.Range(file, pos, pos)
    }

    private val pointerPreamble =
        "Solana pointer analysis failed while encoding rules. " +
            "This is not an internal prover crash. " +
            "Resubmitting this draft fails the same way until the listed rules or the program change."

    private val absoluteAddressSentence =
        "The help section in Results.txt is not a confirmed fix; for this code it recommends " +
            "-solanaAggressiveGlobalDetection, which has been measured not to remove this error."
}
