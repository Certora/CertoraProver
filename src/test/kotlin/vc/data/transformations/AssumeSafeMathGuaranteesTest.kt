/*
 *     The Certora Prover
 *     Copyright (C) 2026  Certora Ltd.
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

package vc.data.transformations

import analysis.opt.ConstantPropagatorAndSimplifier
import analysis.opt.DiamondSimplifier
import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tac.Tag
import vc.data.*
import java.math.BigInteger

class AssumeSafeMathGuaranteesTest : TACBuilderAuxiliaries() {

    private fun narrowTo0xff(e: TACExpr) = TXF { safeMathNarrowAssuming(e, Tag.Bit256, BigInteger.valueOf(0xff)) }

    private fun CoreTACProgram.hasBranches() =
        analysisCache.graph.commands.any { it.cmd is TACCmd.Simple.JumpiCmd }

    private fun CoreTACProgram.assumingNarrowCount() =
        analysisCache.graph.commands.sumOf { (_, cmd) ->
            cmd.subExprs().count {
                ((it as? TACExpr.Apply)?.f as? TACExpr.TACFunctionSym.BuiltIn)?.bif is
                    TACBuiltInFunction.SafeMathNarrow.Assuming
            }
        }

    /**
     * Runs this branch-free program with each havoc of a variable in [inputs] taking that value, and says whether
     * every assume holds.
     */
    private fun CoreTACProgram.runSatisfiesAssumes(inputs: Map<TACSymbol.Var, TACExpr>): Boolean {
        check(!hasBranches()) { "expected a branch-free program" }
        val env = inputs.toMutableMap()
        fun eval(e: TACExpr) = ConstantPropagatorAndSimplifier.simplifyExp(e) { env[it] }
        return analysisCache.graph.lcmdSequence(topoSortFw).all { (_, cmd) ->
            when (cmd) {
                is TACCmd.Simple.AssigningCmd.AssignExpCmd -> {
                    env[cmd.lhs] = eval(cmd.rhs)
                    true
                }
                is TACCmd.Simple.Assume -> {
                    val cond = eval(cmd.condExpr)
                    check(cond is TACExpr.Sym.Const) { "assume ${cmd.condExpr} does not evaluate to a constant" }
                    cond.s.value != BigInteger.ZERO
                }
                else -> true
            }
        }
    }

    /** `if (x) { a := <onTrue> } else { a := <onFalse> }; assert(a == 0)`, merged, with its narrowings assumed */
    private fun mergedDiamond(onTrue: TACExpr, onFalse: TACExpr): CoreTACProgram {
        val prog = TACProgramBuilder {
            havoc(i)
            havoc(x)
            jumpCond(x)
            jump(1) {
                a assign onTrue
                jump(3)
            }
            jump(2) {
                a assign onFalse
                jump(3)
            }
            jumpDest(3) {
                u assign Eq(aS, 0.asTACExpr)
                assert(u)
            }
        }
        val merged = DiamondSimplifier.simplifyDiamonds(prog.code, iterative = true)
        assertFalse(merged.hasBranches()) { "the diamond was not merged" }
        return AssumeSafeMathGuarantees.transform(merged).also {
            assertEquals(0, it.assumingNarrowCount())
        }
    }

    private fun run(xValue: Boolean, iValue: Long) = mapOf(x to xValue.asTACExpr, i to intConst(iValue).asSym())

    /** The range of `i` is assumed only on the branch that narrows it. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun branchRangeAssumptionStaysOnItsBranch(narrowOnTrue: Boolean) {
        val narrowed = narrowTo0xff(iS)
        val zero = 0.asTACExpr
        val code = if (narrowOnTrue) { mergedDiamond(narrowed, zero) } else { mergedDiamond(zero, narrowed) }

        assertTrue(code.runSatisfiesAssumes(run(xValue = !narrowOnTrue, iValue = 1000)))
        assertTrue(code.runSatisfiesAssumes(run(xValue = narrowOnTrue, iValue = 5)))
        assertFalse(code.runSatisfiesAssumes(run(xValue = narrowOnTrue, iValue = 1000)))
    }

    @Test
    fun nestedNarrowingInABranchStaysOnItsBranch() {
        val code = mergedDiamond(TXF { safeMathNarrowAssuming(narrowTo0xff(iS), Tag.Bit256) }, 0.asTACExpr)

        assertTrue(code.runSatisfiesAssumes(run(xValue = false, iValue = 1000)))
        assertTrue(code.runSatisfiesAssumes(run(xValue = true, iValue = 5)))
        assertFalse(code.runSatisfiesAssumes(run(xValue = true, iValue = 1000)))
    }

    @Test
    fun narrowingBlocksMergeWithoutAllowAssumes() {
        val prog = TACProgramBuilder {
            havoc(i)
            havoc(x)
            jumpCond(x)
            jump(1) {
                a assign narrowTo0xff(iS)
                jump(3)
            }
            jump(2) {
                a assign 0
                jump(3)
            }
            jumpDest(3) {
                u assign Eq(aS, 0.asTACExpr)
                assert(u)
            }
        }
        val result = DiamondSimplifier.simplifyDiamonds(prog.code, iterative = true, allowAssumes = false)
        assertTrue(result.hasBranches())
    }

    @Test
    fun nestedNarrowingsAreAllAssumed() {
        val prog = TACProgramBuilder {
            havoc(i)
            a assign TXF { safeMathNarrowAssuming(narrowTo0xff(iS), Tag.Bit256) }
            u assign Eq(aS, 0.asTACExpr)
            assert(u)
        }
        val transformed = AssumeSafeMathGuarantees.transform(prog.code)
        assertEquals(0, transformed.assumingNarrowCount())
        assertTrue(transformed.runSatisfiesAssumes(mapOf(i to intConst(5).asSym())))
        assertFalse(transformed.runSatisfiesAssumes(mapOf(i to intConst(1000).asSym())))
    }
}
