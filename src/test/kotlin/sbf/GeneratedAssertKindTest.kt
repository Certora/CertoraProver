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

package sbf

import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sbf.cfg.*
import sbf.testing.SbfTestDSL
import vc.data.GeneratedAssertKind
import vc.data.TACCmd
import vc.data.TACMeta

class GeneratedAssertKindTest {
    private fun assertMetas(cfg: SbfCFG) = toTAC(cfg).parallelLtacStream()
        .map { it.cmd }
        .filter { it is TACCmd.Simple.AssertCmd }
        .map { it.meta }
        .toList()

    @Test
    fun theKindOfAProverAssertIsLoweredToTAC() {
        val cfg = SbfTestDSL.makeCFG("proverAssert") {
            bb(0) {
                "CVT_nondet_u64"()
                r1 = r0
                assert(CondOp.LE(r1, 1000UL), GeneratedAssertKind.UNRESOLVED_CPI)
                exit()
            }
        }
        val meta = assertMetas(cfg).single()
        assertEquals(GeneratedAssertKind.UNRESOLVED_CPI, meta[TACMeta.GENERATED_ASSERT_KIND])
        assertEquals(false, TACMeta.CVL_USER_DEFINED_ASSERT in meta)
    }

    @Test
    fun aUserAssertHasNoKind() {
        val cfg = SbfTestDSL.makeCFG("userAssert") {
            bb(0) {
                "CVT_nondet_u64"()
                r1 = r0
                assert(CondOp.LE(r1, 1000UL))
                exit()
            }
        }
        val meta = assertMetas(cfg).single()
        assertEquals(null, meta[TACMeta.GENERATED_ASSERT_KIND])
        assertEquals(true, TACMeta.CVL_USER_DEFINED_ASSERT in meta)
    }
}
