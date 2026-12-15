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

package analysis.opt.modmath

import evm.MAX_EVM_UINT256
import instrumentation.transformers.removeUnusedAssignments
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tac.Tag
import vc.data.*
import vc.data.tacexprutil.TACExprUtils.contains
import java.math.BigInteger

class ModMathSimplifierTest : TACBuilderAuxiliaries() {
    private val simplifier = ModMathSimplifier(wordWidths = setOf(64), cleanup = { it })

    private fun CoreTACProgram.rhsOf(lhs: TACSymbol.Var) =
        analysisCache.graph.commands
            .map { it.cmd }
            .filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .single { it.lhs == lhs }
            .rhs

    private fun signExtended(size: Int, value: BigInteger): TACExpr {
        val prog = TACProgramBuilder {
            a assign TACExpr.BinOp.SignExtend(size.asTACExpr, value.asTACExpr)
        }.code
        return simplifier.postUnroll(CoreTACProgram.Linear(prog)).ref.rhsOf(a)
    }

    @Test
    fun `sign extension of a small constant folds`() {
        assertEquals(5.asTACExpr, signExtended(size = 7, value = 5.toBigInteger()))
    }

    @Test
    fun `sign extension of a large constant folds`() {
        val minusFive = MAX_EVM_UINT256 - 4.toBigInteger()
        assertEquals(minusFive.asTACExpr, signExtended(size = 7, value = BigInteger.TWO.pow(64) - 5.toBigInteger()))
    }

    @Test
    fun `sign extension with an out-of-range size is left alone`() {
        assertTrue(signExtended(size = 32, value = 5.toBigInteger()) is TACExpr.BinOp.SignExtend)
    }

    @Test
    fun `xor sign check against a copied zero splits the xor`() {
        val zero = TACSymbol.Var("zero", Tag.Bit256)
        val xor = TACSymbol.Var("xor", Tag.Bit256)
        val sx = TACSymbol.Var("sx", Tag.Bit256)
        val sz = TACSymbol.Var("sz", Tag.Bit256)
        val cmp = TACSymbol.Var("cmp", Tag.Bool)
        val prog = TACProgramBuilder {
            zero assign 0.asTACExpr
            xor assign TACExpr.BinOp.BWXOr(aS, bS)
            sx assign TACExpr.BinOp.SignExtend(7.asTACExpr, xor.asSym())
            sz assign TACExpr.BinOp.SignExtend(7.asTACExpr, zero.asSym())
            cmp assign TACExpr.BinRel.Slt(sx.asSym(), sz.asSym())
            assert(cmp)
        }.code
        val simplified = ModMathSimplifier(
            wordWidths = setOf(64),
            cleanup = { removeUnusedAssignments(it, expensive = false) },
        ).postUnroll(CoreTACProgram.Linear(prog)).ref
        val hasXor = simplified.analysisCache.graph.commands.any { (_, cmd) ->
            (cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs?.contains { it is TACExpr.BinOp.BWXOr } == true
        }
        assertFalse(hasXor)
    }
}
