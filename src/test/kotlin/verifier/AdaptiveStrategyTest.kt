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
import vc.data.state.TACValue
import vc.data.state.asSimpleTACState
import vc.data.tacexprutil.evaluators.TACExprInterpreter

class AdaptiveStrategyTest : TACBuilderAuxiliaries() {

    private val mockScene = mockk<IScene>()
    init { every { mockScene.getContracts() } returns listOf() }

    /**
     * Without LIA solvers the adaptive strategy races the NIA directly, so a violated rule gets a counterexample. The
     * LIA encoding treats `j * k` as uninterpreted, so a LIA stage could only answer UNKNOWN here.
     */
    @Test
    fun noLiaGivesNiaCounterexample() {
        val prog = TACProgramBuilder {
            i assign IntMul(jS, kS)
            x assign LNot(Eq(iS, number(6)))
            assert(x)
        }.code

        ConfigScope(Config.Smt.BackendStrategy, BackendStrategyEnum.ADAPTIVE)
            .extend(Config.Smt.UseLIA, UseLIAEnum.NONE)
            .use {
                val res = runBlocking { TACVerifier.verify(mockScene, prog, DummyLiveStatsReporter) }
                assertEquals(SolverResult.SAT, res.firstExampleInfo.solverResult)
                val model = res.firstExampleInfo.model.asSimpleTACState
                assertEquals(TACValue.valueOf(6), TACExprInterpreter.eval(model, txf { IntMul(jS, kS) }))
            }
    }
}
