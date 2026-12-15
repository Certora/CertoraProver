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

package analysis.opt

import config.Config
import config.ConfigScope
import config.DestructiveOptimizationsModeEnum
import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import vc.data.*

@OptIn(Config.DestructiveOptimizationsOption::class)
class LastAssertClaimTest : TACBuilderAuxiliaries() {

    private fun claims(code: CoreTACProgram) =
        code.analysisCache.graph.commands
            .mapNotNull { (it.cmd as? TACCmd.Simple.AnnotationCmd)?.annot }
            .filter { it.k == LastAssertsAsAssumes.CLAIM }
            .map { it.v }
            .toList()

    private val prog = TACProgramBuilder {
        x assign Lt(aS, 100.asTACExpr)
        assert(x)
    }.code.withDestructiveOptimizations(true)

    /** A destructive program that keeps the naming annotations says what its rewritten last assert claimed. */
    @Test
    fun keepNamesProgramGetsTheClaim() {
        ConfigScope(Config.DestructiveOptimizationsMode, DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES).use {
            assertEquals(
                listOf<Any>(LastAssertsAsAssumes.Condition(x, listOf())),
                claims(LastAssertsAsAssumes.rewrite(prog))
            )
        }
    }

    @Test
    fun plainDestructiveProgramGetsNone() {
        ConfigScope(Config.DestructiveOptimizationsMode, DestructiveOptimizationsModeEnum.ENABLE).use {
            assertEquals(listOf<Any>(), claims(LastAssertsAsAssumes.rewrite(prog)))
        }
    }
}
