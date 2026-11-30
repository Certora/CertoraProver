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

package analysis.integeroverflows

import analysis.integeroverflows.OverflowTestAux.TestConfig
import analysis.integeroverflows.OverflowTestAux.binaryOverflowCollapsed
import analysis.integeroverflows.OverflowTestAux.checkSub
import analysis.integeroverflows.OverflowTestAux.simpleBinarySpecAndContract
import annotations.TestTags
import infra.CertoraBuild.Companion.EVMCompiler
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@Tag(TestTags.EXPENSIVE)
class SubtractionOverflowTest {

    private fun TestConfig.testSubtraction() =
        test(
            simpleBinarySpecAndContract("-"),
            { checkSub(it, subtractionMeta) },
            toString()
        )


    @Test
    fun subtractionTest() =
        // build-once-verify-many (collapse): one solc/vyper build per (compiler, optimize, viaIR) with
        // every (signed, width, withRevert) as a rule -- ~Nx fewer builds than rebuilding per config.
        // Subtraction overflow is LINEAR, so the default solver proves every rule: no split=false/NIA-only
        // (that is only for nonlinear multiply) and no SolverTimeout cap (nothing intractable to bound).
        binaryOverflowCollapsed("-", listOf(8, 240, 256)) { cfg, progAndMsg ->
            checkSub(progAndMsg, cfg.subtractionMeta)
        }


    @Test
    fun justOneTest() {
        TestConfig(
            compiler = EVMCompiler.Solidity("solc8.2"),
            width = 8,
            signed = true,
            optimize = false,
            viaIR = false,
            withRevert = false,
        ).testSubtraction()
    }
}
