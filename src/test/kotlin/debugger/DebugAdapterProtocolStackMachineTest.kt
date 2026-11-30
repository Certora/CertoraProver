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

package debugger

import analysis.CmdPointer
import analysis.LTACCmd
import datastructures.stdcollections.*
import io.mockk.mockk
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import report.calltrace.formatter.CallTraceValueFormatter
import report.calltrace.printer.DebugAdapterProtocolStackMachine
import report.calltrace.printer.StackEntry
import solver.CounterexampleModel
import spec.cvlast.RuleIdentifier
import spec.cvlast.SpecType
import spec.rules.EcosystemAgnosticRule
import tac.StartBlock
import vc.data.SnippetCmd

class DebugAdapterProtocolStackMachineTest {

    /** A pop with no matching push leaves the rule's own frame in place, and the trace goes on. */
    @Test
    fun `an unbalanced pop keeps the rule frame`() {
        val rule = EcosystemAgnosticRule(RuleIdentifier.freshIdentifier("rule"), SpecType.Single.InCodeAssertions)
        val machine = DebugAdapterProtocolStackMachine(
            rule, mockk(), CounterexampleModel.Empty, CallTraceValueFormatter(CounterexampleModel.Empty)
        )
        val push = SnippetCmd.SolanaSnippetCmd.ExplicitDebugPushAction(StackEntry.CVLFunction("f", null), persist = true)
        val pop = SnippetCmd.SolanaSnippetCmd.ExplicitDebugPopAction(persist = true)
        listOf(push, pop, pop, pop, push).forEachIndexed { i, snippet ->
            machine.visit(LTACCmd(CmdPointer(StartBlock, i), snippet.toAnnotation()))
        }

        val trace = machine.getCallTrace()
        Assertions.assertEquals(listOf(2, 1, 2), trace.map { it.frames.size })
        Assertions.assertTrue(trace.all { s -> s.frames.any { it.stackEntry is StackEntry.Rule } })
    }
}
