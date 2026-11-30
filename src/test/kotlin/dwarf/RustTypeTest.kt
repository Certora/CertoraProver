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

package dwarf

import annotations.PollutesGlobalState
import datastructures.stdcollections.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import utils.*

@OptIn(PollutesGlobalState::class)
class RustTypeTest {
    private val u64Id = RustTypeId(1UL, 0UL)
    private val u128Id = RustTypeId(2UL, 0UL)
    private val tokenId = RustTypeId(3UL, 0UL)
    private val tokensId = RustTypeId(4UL, 0UL)

    /** `struct Token { amount: u64, total: u128 }`, 24 bytes. */
    private val token = RustType.Struct(
        name = "Token",
        fields = setOf(
            StructField("amount", Offset(0UL), u64Id),
            StructField("total", Offset(8UL), u128Id),
        ),
        parsed_byte_size = 24UL,
    )

    /** `[Token; 2]` */
    private val tokens = RustType.Array(tokenId, 2)

    /** `struct State { tokens: [Token; 2], tail: u64 }`, 56 bytes. */
    private val state = RustType.Struct(
        name = "State",
        fields = setOf(
            StructField("tokens", Offset(0UL), tokensId),
            StructField("tail", Offset(48UL), u64Id),
        ),
        parsed_byte_size = 56UL,
    )

    @BeforeEach
    fun setUp() {
        RustType.initializeRegistry(
            mapOf(
                u64Id to RustType.U64,
                u128Id to RustType.U128,
                tokenId to token,
                tokensId to tokens,
            )
        )
    }

    @AfterEach
    fun tearDown() {
        RustType.initializeRegistry(mapOf())
    }

    @Test
    fun arrayOfStructsSize() {
        assertEquals(48UL, tokens.getByteSize())
    }

    @Test
    fun arrayOfStructsOffsets() {
        // The second element starts at 24: `amount` at 24, the two halves of `total` at 32 and 40.
        assertEquals(
            setOf(0UL, 8UL, 16UL, 24UL, 32UL, 40UL),
            tokens.flattenToOffsets().mapToSet { it.offset }
        )
    }

    @Test
    fun structContainingArrayOfStructsOffsets() {
        assertEquals(
            setOf(0UL, 8UL, 16UL, 24UL, 32UL, 40UL, 48UL),
            state.flattenToOffsets().mapToSet { it.offset }
        )
    }
}
