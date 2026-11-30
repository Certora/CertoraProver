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

package rules.sanity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import vc.data.TACBuilderAuxiliaries
import vc.data.TACMeta
import vc.data.TACProgramBuilder
import vc.data.TACProgramBuilder.BuiltTACProgram
import vc.data.TACProgramBuilder.Companion.testProgString
import vc.data.plusMeta

class VacuityGoalTest : TACBuilderAuxiliaries() {

    private fun TACProgramBuilder.BlockBuilder.goal() {
        assert(u, "sanity check for rule r succeeded")
        transformLastCmd { it.plusMeta(TACMeta.VACUITY_GOAL) }
    }

    private fun runAndCompare(prog: BuiltTACProgram, expected: BuiltTACProgram) {
        val result = VacuityGoal.otherAssertsToAssumes(prog.code)
        assertEquals(testProgString(expected.code), testProgString(result))
    }

    @Test
    fun cvlGeneratedAssertsBecomeAssumes() {
        runAndCompare(
            TACProgramBuilder {
                x assign Lt(Zero, aS)
                assert(x, "Division by zero")
                jumpCond(z)
                jump(1) {
                    assert(y, "unsupported token type")
                    jump(2) {
                        goal()
                    }
                }
                jump(2)
            },
            TACProgramBuilder {
                x assign Lt(Zero, aS)
                assume(x, "replacing assert: Division by zero")
                jumpCond(z)
                jump(1) {
                    assume(y, "replacing assert: unsupported token type")
                    jump(2) {
                        goal()
                    }
                }
                jump(2)
            },
        )
    }

    @Test
    fun noGoalNoChange() {
        val prog = TACProgramBuilder {
            assert(x, "Division by zero")
            assert(u, "sanity check for rule r succeeded")
        }
        runAndCompare(prog, prog)
    }

    @Test
    fun satisfyNoChange() {
        val prog = TACProgramBuilder {
            assert(x, "Division by zero")
            assert(y, "there should be a reverting path")
            transformLastCmd { it.plusMeta(TACMeta.SATISFY_ID, 1) }
            goal()
        }
        runAndCompare(prog, prog)
    }
}
