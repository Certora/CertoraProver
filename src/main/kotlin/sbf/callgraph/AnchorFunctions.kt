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

package sbf.callgraph

import sbf.SolanaConfig
import sbf.disassembler.SbfRegister
import sbf.domains.MemSummaryArgument
import sbf.domains.MemSummaryArgumentType
import sbf.domains.MemorySummaries
import sbf.domains.MemorySummary
import datastructures.stdcollections.*

object AnchorFunctions {
    /**
     * Anchor functions that return a `String` through the pointer in `r1`. Without a summary,
     * `-solanaHavocUnresolvedCalls` havocs the caller's frame from `r1` to its end, which can make a rule time out.
     */
    private val stringResults = setOf(
        "anchor_lang::error::ErrorCode::name",
    )

    /**
     * `String` is `{ cap, ptr, len }` in rustc 1.79 and 1.89 (platform tools v1.43 and later), but `{ ptr, cap, len }`
     * in rustc 1.75 (platform tools v1.41), where this summary types the wrong word as the pointer. An SBF program
     * does not record its compiler version outside its debug info, so the layout cannot be chosen per program.
     */
    private val stringAtR1 = listOf(
        MemSummaryArgument(r = SbfRegister.R0, type = MemSummaryArgumentType.ANY),
        MemSummaryArgument(r = SbfRegister.R1, offset = 0, width = 8, type = MemSummaryArgumentType.NUM),
        MemSummaryArgument(r = SbfRegister.R1, offset = 8, width = 8, type = MemSummaryArgumentType.PTR_HEAP),
        MemSummaryArgument(r = SbfRegister.R1, offset = 16, width = 8, type = MemSummaryArgumentType.NUM),
    )

    /** Only under [SolanaConfig.HavocUnresolvedCalls]: without it these calls write nothing, as they always have */
    fun addSummaries(memSummaries: MemorySummaries) {
        if (!SolanaConfig.HavocUnresolvedCalls.get()) {
            return
        }
        stringResults.forEach {
            memSummaries.addSummary(it, MemorySummary(args = stringAtR1))
        }
    }
}
