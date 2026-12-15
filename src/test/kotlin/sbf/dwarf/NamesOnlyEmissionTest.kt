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
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package sbf.dwarf

import config.Config
import config.ConfigScope
import config.DestructiveOptimizationsModeEnum
import datastructures.stdcollections.*
import dwarf.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sbf.disassembler.SbfRegister
import utils.Range
import utils.SourcePosition

@OptIn(Config.DestructiveOptimizationsOption::class)
class NamesOnlyEmissionTest {
    private val rule = Subprogram("rule", "rule", listOf(), SourceRange("src/lib.rs", 1UL), listOf(), listOf())
    private val level = CallStackLevel.create(setOf(rule), null)
    private val range = Range.Range("src/lib.rs", SourcePosition(3U, 0U), SourcePosition(3U, 3U))

    private val live = DWARFCfgEdgeLabel.VariableBecomingLive(
        level,
        SourceVariableDebugInformation(
            "amount", RustType.U64, AddressRange(0UL, 8UL), listOf(DWARFOperation.Register(SbfRegister.R1.value.toUShort()))
        )
    )

    /** A frame's start, a variable in it, a step and the frame's end. */
    private val labels = listOf(
        DWARFCfgEdgeLabel.ScopeStart.SubProgramStart("rule", range, node = rule),
        live,
        DWARFCfgEdgeLabel.DebugStep(range),
        level.toFunctionEnd(),
    )

    private fun emittedIn(mode: DestructiveOptimizationsModeEnum) =
        ConfigScope(Config.DestructiveOptimizationsMode, mode).use { labels.emitted() }

    @Test
    fun aKeepNamesDumpGetsNoStepsOrFrames() {
        assertEquals(listOf<DWARFCfgEdgeLabel>(live), emittedIn(DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES))
    }

    @Test
    fun theDebuggerGetsItsStepsAndFrames() {
        assertEquals(labels, emittedIn(DestructiveOptimizationsModeEnum.DISABLE))
        assertEquals(labels, emittedIn(DestructiveOptimizationsModeEnum.ENABLE))
    }

    /** Its second round's call trace is the debugger's, on the program as annotated. */
    @Test
    fun twoStageKeepNamesGetsItsStepsAndFrames() {
        assertEquals(labels, emittedIn(DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES))
    }
}
