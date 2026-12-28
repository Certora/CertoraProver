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

package wasm.host.soroban

import cli.SanityValues
import config.Config
import config.ConfigScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import report.DummyLiveStatsReporter
import rules.sanity.TACSanityChecks
import sbf.tac.TACMultiAssert
import scene.source.DegenerateContractSource
import scene.SceneFactory
import solver.SolverResult
import verifier.TACVerifier
import verifier.Verifier
import wasm.WasmEntryPoint
import wasm.certoraAssert
import wasm.certoraAssume

/** Contradictory assumptions make a rule vacuous, also when the optimizations find the contradiction first. */
class VacuityCheckTest : SorobanTestFixture() {

    private fun rule(body: String) = """
        (module
          ${certoraAssume.import}
          ${certoraAssert.import}
          (func ${'$'}main (export "main") (param i32 i32)
            $body))
    """

    private fun assertNonZero(param: Int) = "local.get $param  call $certoraAssert"

    /** Whether the end of [body] is reachable, by the vacuity check of a verified rule. */
    private fun passesVacuityCheck(body: String) = ConfigScope(Config.TrapAsAssert, false)
        .extend(Config.QuietMode, true)
        .use {
            val encoded = WasmEntryPoint
                .wasmToTAC(watToWasm(rule(body)).toFile(), setOf("main"), host, optimize = true)
                .single()
                .getOrThrow()
            val check = TACSanityChecks.VacuityCheck(SanityValues.ADVANCED)
                .transformTac(TACMultiAssert.transformSingle(encoded).codeForVacuity, encoded.rule)
            val scene = SceneFactory.getScene(DegenerateContractSource("dummyScene"))
            val res = runBlocking { TACVerifier.verify(scene, check, DummyLiveStatsReporter) }
            Verifier.JoinedResult(res).finalResult == SolverResult.SAT
        }

    private val moreThanFive = "local.get 0  i32.const 5  i32.gt_u  call $certoraAssume"
    private val lessThanThree = "local.get 0  i32.const 3  i32.lt_u  call $certoraAssume"

    @Test
    fun contradictionIsVacuous() {
        assertFalse(passesVacuityCheck("$moreThanFive $lessThanThree ${assertNonZero(0)}"))
        assertFalse(passesVacuityCheck("${assertNonZero(0)} $moreThanFive $lessThanThree"))
    }

    @Test
    fun trivialAssertIsNotVacuous() {
        assertTrue(passesVacuityCheck("$moreThanFive ${assertNonZero(0)}"))
        assertTrue(passesVacuityCheck("$moreThanFive local.get 1 if ${assertNonZero(0)} $lessThanThree end"))
    }
}
