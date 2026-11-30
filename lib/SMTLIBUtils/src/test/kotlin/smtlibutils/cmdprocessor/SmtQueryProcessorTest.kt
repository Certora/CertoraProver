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

package smtlibutils.cmdprocessor

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import smtlibutils.data.*
import smtlibutils.parser.SMTParser
import kotlin.time.Duration.Companion.seconds

class SmtQueryProcessorTest {

    /**
     * z3 answers `(get-value (f))` for a `define-fun`'d `f` with `(_ as-array f)`; [SmtQueryProcessor.getValue] still
     * returns `f`'s array value, also for names that need `|..|` quotes, and for several such `f`s at once.
     */
    @Test
    fun getValueOfDefinedFunctionsFromZ3() {
        // sent to z3 as is: the symbol table comes from parsing it, but the parser drops the quotes of `|g#1|`
        val query = """
            (declare-fun x () Int)
            (define-fun g ((y Int)) Int (ite (= y 2) 3 x))
            (define-fun |g#1| ((y Int)) Int (ite (= y 2) 4 x))
            (assert (= x 1))
            """.trimIndent()
        val script = SmtScript()
        SMTParser.parseText(query, script)
        val values = runBlocking {
            SmtQueryProcessor.fromSolverInstanceInfo(
                SolverInstanceInfo.plainZ3(10.seconds, CmdProcessor.Options.Default.copy(
                    logic = Logic.fromString("QF_UFLIA"),
                    produceModels = true,
                )),
                script
            ).use { qp ->
                query.lines().forEach { qp.process(Cmd.Custom(it)) }
                assertEquals(SatResult.SAT, qp.checkSat())
                qp.getValue(listOf("g", "g#1", "x").map { script.id(it) }, script.symbolTable)
            }
        }
        assertEquals(
            mapOf(
                "g" to "(store ((as const (Array Int Int)) 1) 2 3)",
                "|g#1|" to "(store ((as const (Array Int Int)) 1) 2 4)",
                "x" to "1",
            ),
            values.entries.associate { (k, v) -> k.toString() to v.toString() }
        )
    }
}
