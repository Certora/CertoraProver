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

import config.Config
import config.ConfigScope
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import report.DummyLiveStatsReporter
import scene.IScene
import smt.BackendStrategyEnum
import smt.UseLIAEnum
import solver.SolverResult
import vc.data.TACBuilderAuxiliaries
import vc.data.TACProgramBuilder
import kotlin.jvm.optionals.getOrNull

/**
 * Every solver process a rule starts must be gone once the rule's result is in; a leftover stays idle until the
 * prover exits, and a run with many rules piles them up.
 */
class SolverProcessCleanupTest : TACBuilderAuxiliaries() {

    private val mockScene = mockk<IScene>()
    init { every { mockScene.getContracts() } returns listOf() }

    private fun liveSolverChildren() =
        ProcessHandle.current().children().filter { child ->
            child.isAlive &&
                child.info().command().getOrNull()?.substringAfterLast('/')?.let { exe ->
                    listOf("z3", "cvc4", "cvc5", "yices", "bitwuzla").any { exe.startsWith(it) }
                } == true
        }.toList()

    /**
     * The solver children started since [before] that are still alive. Closing a checker kills its process
     * asynchronously, so this gives the processes a moment to go.
     */
    private fun newLiveSolverChildren(before: Set<Long>): List<ProcessHandle> {
        fun live() = liveSolverChildren().filter { it.pid() !in before }
        val deadline = System.currentTimeMillis() + 5_000
        var live = live()
        while (live.isNotEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
            live = live()
        }
        return live
    }

    /**
     * Only verified-LIA racers: the LIA encoding treats `j * k` as uninterpreted, so its model goes to the
     * CEX verifier, which may try several constraint choosers, each in its own solver process.
     */
    @Test
    fun verifiedLiaLeavesNoSolverRunning() {
        val prog = TACProgramBuilder {
            i assign IntMul(jS, kS)
            x assign LNot(Eq(iS, number(6)))
            assert(x)
        }.code

        ConfigScope(Config.Smt.BackendStrategy, BackendStrategyEnum.SINGLE_RACE)
            .extend(Config.Smt.UseLIA, UseLIAEnum.WITH_VERIFIER)
            .extend(Config.Smt.UseNIA, false)
            .use {
                // e.g. pooled solvers of an earlier test, which close a few seconds after their last use
                val before = liveSolverChildren().map { it.pid() }.toSet()
                val res = runBlocking { TACVerifier.verify(mockScene, prog, DummyLiveStatsReporter) }
                assertEquals(SolverResult.SAT, res.firstExampleInfo.solverResult)
                val live = newLiveSolverChildren(before)
                assertEquals(
                    listOf<String>(),
                    live.map { it.info().commandLine().getOrNull() ?: it.pid().toString() },
                    "solver processes left running after the rule finished"
                )
            }
    }
}
