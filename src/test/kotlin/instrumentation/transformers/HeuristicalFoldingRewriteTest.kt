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

package instrumentation.transformers

import config.Config
import config.ConfigScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import vc.data.*
import vc.data.TACProgramBuilder.Companion.testProgString

/** Tests [HeuristicalFolding.rewrite], on programs brought to DSA form as the pipeline gives them to it. */
class HeuristicalFoldingRewriteTest : TACBuilderAuxiliaries() {

    private fun fold(prog: TACProgramBuilder.BuiltTACProgram): CoreTACProgram =
        HeuristicalFolding.rewrite(
            DefaultValueInitializer.initVarsAtRoot(prog.code).withDestructiveOptimizations(true)
        ).also { DSAChecker.requireDsa(it, "the test") }

    private fun CoreTACProgram.cmds() = analysisCache.graph.commands.map { it.cmd }.toList()

    private fun CoreTACProgram.rhsOf(v: TACSymbol.Var) =
        cmds().filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>().single { it.lhs == v }.rhs

    private fun CoreTACProgram.assigns(v: TACSymbol.Var) =
        cmds().any { it is TACCmd.Simple.AssigningCmd && it.lhs == v }

    /** A chain of single-use expressions lands, whole, in the assignment the last one is used in. */
    @Test
    fun chainFoldsIntoWhereItLands() {
        val result = fold(TACProgramBuilder {
            x assign Lt(aS, bS)
            y assign LNot(xS)
            z assign LOr(yS, wS)
            assert(z)
        })
        assertEquals(txf { LOr(LNot(Lt(aS, bS)), wS) }, result.rhsOf(z))
        assertTrue(!result.assigns(x) && !result.assigns(y), testProgString(result))
    }

    /** A value read twice by one command is used twice, and stays rather than being duplicated there. */
    @Test
    fun readTwiceInOneCommandIsNotFolded() {
        val result = fold(TACProgramBuilder {
            x assign Lt(aS, bS)
            y assign Ite(xS, xS, zS)
            assert(y)
        })
        assertEquals(txf { Ite(xS, xS, zS) }, result.rhsOf(y))
        assertTrue(result.assigns(x), testProgString(result))
    }

    /** A value also read by a command it can't be folded into, here an assert, stays where it is. */
    @Test
    fun readByAnAssertIsNotFolded() {
        val result = fold(TACProgramBuilder {
            x assign Lt(aS, bS)
            y assign LNot(xS)
            assume(y)
            assert(x)
        })
        assertEquals(txf { Lt(aS, bS) }, result.rhsOf(x))
    }

    /** A condition used once by an assume is folded into it. */
    @Test
    fun conditionFoldsIntoItsAssume() {
        val result = fold(TACProgramBuilder {
            x assign Lt(aS, bS)
            assume(x)
            assert(y)
        })
        assertEquals(
            listOf(txf { Lt(aS, bS) }),
            result.cmds().filterIsInstance<TACCmd.Simple.AssumeExpCmd>().map { it.cond }
        )
        assertTrue(!result.assigns(x), testProgString(result))
    }

    /** A chain whose last value is read by an assume folds whole into it. */
    @Test
    fun chainFoldsIntoItsAssume() {
        val result = fold(TACProgramBuilder {
            x assign Lt(aS, bS)
            y assign LNot(xS)
            assume(y)
            assert(z)
        })
        assertEquals(
            listOf(txf { LNot(Lt(aS, bS)) }),
            result.cmds().filterIsInstance<TACCmd.Simple.AssumeExpCmd>().map { it.cond }
        )
        assertTrue(!result.assigns(x) && !result.assigns(y), testProgString(result))
    }

    /** A conjunction is not axiomatized, so a comparison is folded into it. */
    @Test
    fun intoAConjunction() {
        val result = fold(TACProgramBuilder {
            x assign Lt(aS, bS)
            y assign LAnd(xS, zS)
            assert(y)
        })
        assertEquals(txf { LAnd(Lt(aS, bS), zS) }, result.rhsOf(y))
        assertTrue(!result.assigns(x), testProgString(result))
    }

    /** Nothing is folded into an operand of an axiomatized operation, here an addition. */
    @Test
    fun notUnderAnAxiomatizedOperation() {
        val result = fold(TACProgramBuilder {
            c assign Ite(xS, aS, bS)
            d assign Add(cS, One)
            y assign Eq(dS, Zero)
            assert(y)
        })
        assertEquals(txf { Add(cS, One) }, result.rhsOf(d))
        assertEquals(txf { Ite(xS, aS, bS) }, result.rhsOf(c))
    }

    /** A copy read once is folded like any other value; one read twice is left to [AssignmentInliner]. */
    @Test
    fun copiesFoldOnlyWhenReadOnce() {
        val result = fold(TACProgramBuilder {
            c assign bS
            x assign Lt(cS, aS)
            assume(x)
            e assign aS
            y assign Lt(eS, dS)
            z assign Lt(eS, bS)
            assert(y)
            assert(z)
        })
        assertEquals(
            listOf(txf { Lt(bS, aS) }),
            result.cmds().filterIsInstance<TACCmd.Simple.AssumeExpCmd>().map { it.cond }
        )
        assertTrue(!result.assigns(c) && result.assigns(e), testProgString(result))
    }

    /** Past the depth bound a value stays, and keeps its definition. */
    @Test
    fun depthBoundKeepsTheDefinition() {
        ConfigScope(Config.MaxHeuristicFoldingDepth, 2).use {
            val result = fold(TACProgramBuilder {
                x assign Lt(aS, bS)
                y assign LNot(xS)
                z assign LOr(yS, wS)
                assert(z)
            })
            // `x` is folded into `y`; `y`, which would then nest two folded values in `z`, stays
            assertEquals(txf { LOr(yS, wS) }, result.rhsOf(z))
            assertEquals(txf { LNot(Lt(aS, bS)) }, result.rhsOf(y))
            assertTrue(!result.assigns(x), testProgString(result))
        }
    }
}
