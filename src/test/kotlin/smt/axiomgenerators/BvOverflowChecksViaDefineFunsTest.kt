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

package smt.axiomgenerators

import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import smt.GenerateEnv
import smt.solverscript.LExpressionFactory
import smt.solverscript.functionsymbols.TheoryFunctionSymbol
import tac.Tag
import vc.data.LExpression
import vc.data.TACBuiltInFunction
import vc.data.TACSymbol
import vc.data.TACSymbolTable
import java.math.BigInteger

/**
 * The define-fun bodies produced here are handed to the bitvector solvers as-is, so every operand of every
 * bv operator in them has to carry the bit-width of the check being defined.
 */
class BvOverflowChecksViaDefineFunsTest {

    private fun defFor(bif: TACBuiltInFunction, tag: Tag.Bits): DefType {
        val lxf = LExpressionFactory()
        val generator = BvOverflowChecksViaDefineFuns(lxf)
        val args = listOf("x", "y").map { TACSymbol.Var(it, tag).asSym() }
        generator.visit(
            bif.getLExpressionBuilder(lxf, TACSymbolTable.empty(), null)(args),
            GenerateEnv()
        )
        return generator.yieldDefineFuns().single()
    }

    private fun defBodyFor(bif: TACBuiltInFunction, tag: Tag.Bits) = defFor(bif, tag).def

    /** the tags of [e] and of all of its subexpressions, booleans excluded */
    private fun valueTags(e: LExpression): List<Tag> =
        listOf(e.tag).filter { it != Tag.Bool } +
            ((e as? LExpression.ApplyExpr)?.args?.flatMap(::valueTags) ?: listOf())

    private fun checkAllOperandsShareTag(bif: TACBuiltInFunction, tag: Tag.Bits) {
        val tags = valueTags(defBodyFor(bif, tag)).toSet()
        assertEquals(setOf<Tag>(tag), tags, "define-fun body of $bif mixes tags")
    }

    @Test
    fun signedAddOverflowCheck() {
        listOf(Tag.Bits(64), Tag.Bit256).forEach {
            checkAllOperandsShareTag(TACBuiltInFunction.NoSAddOverAndUnderflowCheck(it), it)
        }
    }

    @Test
    fun signedSubOverflowCheck() {
        listOf(Tag.Bits(64), Tag.Bit256).forEach {
            checkAllOperandsShareTag(TACBuiltInFunction.NoSSubOverAndUnderflowCheck(it), it)
        }
    }

    @Test
    fun unsignedMulOverflowCheck() {
        listOf(Tag.Bits(64), Tag.Bit256).forEach {
            checkAllOperandsShareTag(TACBuiltInFunction.NoMulOverflowCheck(it), it)
        }
    }

    @Test
    fun signedMulOverflowCheck() {
        listOf(Tag.Bits(64), Tag.Bit256).forEach {
            checkAllOperandsShareTag(TACBuiltInFunction.NoSMulOverAndUnderflowCheck(it), it)
        }
    }

    /**
     * Evaluates [e] under [env] with the SMT-LIB semantics of the bv operators the define-funs use; in particular
     * division by zero is defined there (`bvudiv x 0` is all ones, `bvsdiv x 0` is -1 or 1 by the sign of `x`).
     * Bit-vectors are unsigned [BigInteger]s, booleans are 0 / 1.
     */
    private fun evalSmt(e: LExpression, env: Map<String, BigInteger>): BigInteger {
        if (e is LExpression.Identifier) {
            return env[e.id] ?: error("unbound ${e.id}")
        }
        if (e is LExpression.Literal) {
            return e.i
        }
        val app = e as LExpression.ApplyExpr
        val args = app.args.map { evalSmt(it, env) }
        val modulus by lazy { (app.args.first().tag as Tag.Bits).modulus }
        fun signed(v: BigInteger) = if (v >= modulus / BigInteger.TWO) { v - modulus } else { v }
        fun bool(b: Boolean) = if (b) { BigInteger.ONE } else { BigInteger.ZERO }
        val a = args[0]
        val b by lazy { args[1] }
        return when (app.f) {
            is TheoryFunctionSymbol.BV.BvAdd -> (a + b).mod(modulus)
            is TheoryFunctionSymbol.BV.BvMul -> (a * b).mod(modulus)
            is TheoryFunctionSymbol.BV.BvNeg -> (-a).mod(modulus)
            is TheoryFunctionSymbol.BV.BvUDiv ->
                if (b == BigInteger.ZERO) { modulus - BigInteger.ONE } else { a / b }
            is TheoryFunctionSymbol.BV.BvSDiv -> when {
                b == BigInteger.ZERO && signed(a) < BigInteger.ZERO -> BigInteger.ONE
                b == BigInteger.ZERO -> modulus - BigInteger.ONE
                // BigInteger division truncates towards zero, as bvsdiv does
                else -> (signed(a) / signed(b)).mod(modulus)
            }
            is TheoryFunctionSymbol.BV.BvSGe -> bool(signed(a) >= signed(b))
            is TheoryFunctionSymbol.BV.BvSGt -> bool(signed(a) > signed(b))
            is TheoryFunctionSymbol.BV.BvSLe -> bool(signed(a) <= signed(b))
            is TheoryFunctionSymbol.BV.BvSLt -> bool(signed(a) < signed(b))
            is TheoryFunctionSymbol.Binary.Eq -> bool(a == b)
            is TheoryFunctionSymbol.Unary.LNot -> BigInteger.ONE - a
            is TheoryFunctionSymbol.Vec.LAnd -> bool(args.all { it == BigInteger.ONE })
            is TheoryFunctionSymbol.Vec.LOr -> bool(args.any { it == BigInteger.ONE })
            is TheoryFunctionSymbol.Ternary.Ite -> if (a == BigInteger.ONE) { args[1] } else { args[2] }
            else -> error("unexpected function symbol ${app.f} in a define-fun body")
        }
    }

    /**
     * Checks on all pairs of 8-bit values that the define-fun for [bif] agrees with [TACBuiltInFunction.eval], i.e.,
     * with whether the exact result fits.
     */
    private fun checkAgreesWithEval(bif: TACBuiltInFunction, tag: Tag.Bits) {
        val def = defFor(bif, tag)
        val (xId, yId) = def.args.map { it.id }
        val values = (0 until tag.modulus.toInt()).map(Int::toBigInteger)
        val mismatches = values.flatMap { x -> values.map { y -> x to y } }.filter { (x, y) ->
            evalSmt(def.def, mapOf(xId to x, yId to y)) != bif.eval(listOf(x, y))
        }
        assertEquals(listOf<Pair<BigInteger, BigInteger>>(), mismatches.take(5), "define-fun of $bif is wrong on")
    }

    @Test
    fun overflowChecksAgreeWithEval() {
        val tag = Tag.Bits(8)
        listOf(
            TACBuiltInFunction.NoMulOverflowCheck(tag),
            TACBuiltInFunction.NoSMulOverAndUnderflowCheck(tag),
            TACBuiltInFunction.NoSAddOverAndUnderflowCheck(tag),
            TACBuiltInFunction.NoSSubOverAndUnderflowCheck(tag),
        ).forEach { checkAgreesWithEval(it, tag) }
    }
}
