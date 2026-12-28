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

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import wasm.certoraAssert

/** A trap must not hide the failure of an assert that runs before it. */
class PropagateRevertConditionsTest : SorobanTestFixture() {

    private fun verify(body: String) = verifyWasm(
        """
        (module
          ${certoraAssert.import}
          (func ${'$'}main (export "main") (param i32 i32)
            $body))
        """,
        "main",
        assumeNoTraps = true
    )

    private val trapIfZero = "local.get 0  i32.eqz  if  unreachable  end"
    private val assertNonZero = "local.get 0  call $certoraAssert"

    @Test
    fun assertAfterTheTrap() {
        assertTrue(verify("$trapIfZero $assertNonZero"))
    }

    @Test
    fun assertBeforeTheTrap() {
        assertFalse(verify("$assertNonZero $trapIfZero"))
    }

    @Test
    fun assertOnOnePathToTheTrap() {
        assertFalse(verify("local.get 1  if  $assertNonZero  end  $trapIfZero"))
    }

    @Test
    fun assertInTheTrappingBranch() {
        assertFalse(verify("local.get 0  i32.eqz  if  $assertNonZero  unreachable  end"))
    }
}
