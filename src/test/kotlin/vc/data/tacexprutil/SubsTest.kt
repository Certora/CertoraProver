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

package vc.data.tacexprutil

import analysis.ip.SafeCastingAnnotator
import analysis.storage.StorageAnalysis
import analysis.storage.StorageAnalysisResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import vc.data.*
import java.math.BigInteger

/** Checks the stack-based [subs], [unquantifiedSubs], [subsFull] and [TACExpr.usesVar] against plain recursion. */
class SubsTest : TACBuilderAuxiliaries() {

    private fun refSubs(e: TACExpr): List<TACExpr> =
        listOf(e) + e.getOperands().flatMap(::refSubs)

    private fun refUnquantifiedSubs(e: TACExpr): List<TACExpr> =
        if (e is TACExpr.QuantifiedFormula) {
            listOf()
        } else {
            listOf(e) + e.getOperands().flatMap(::refUnquantifiedSubs)
        }

    private fun refSubsFull(e: TACExpr): List<TACExpr> =
        listOf(e) + when (e) {
            is TACExpr.Sym.Var ->
                e.s.meta.map.values.filterIsInstance<WithSupport>().flatMap { it.support }.map { it.asSym() }
            is TACExpr.AnnotationExp<*> ->
                refSubsFull(e.o) + e.mentionedVariables.map { it.asSym() }
            else -> e.getOperands().flatMap(::refSubsFull)
        }

    private fun cast(v: TACSymbol.Var) = SafeCastingAnnotator.SafeCastInfo(
        SafeCastingAnnotator.CastType(false, 256),
        SafeCastingAnnotator.CastType(false, 128),
        v,
        null
    )

    /** `e`'s meta mentions `f`, whose own meta mentions `g`: [subsFull] yields `f` but does not look into it. */
    private val gInMeta = g.withMeta(SafeCastingAnnotator.CastingKey, cast(h))
    private val fInMeta = f.withMeta(SafeCastingAnnotator.CastingKey, cast(gInMeta))
    private val eWithMeta = e.withMeta(SafeCastingAnnotator.CastingKey, cast(fInMeta))

    private val m = "m".bmVar

    private val accessPaths = StorageAnalysisResult.AccessPaths(
        setOf(
            StorageAnalysis.AnalysisPath.ArrayAccess(
                StorageAnalysis.AnalysisPath.Root(BigInteger.ONE, StorageAnalysis.Base.STORAGE),
                c,
                d
            )
        )
    )

    private val exprs = with(TACExprFactUntyped) {
        listOf(
            aS,
            number(3),
            Mul(Add(aS, bS, cS), Ite(Lt(cS, dS), aS, Select(m.asSym(), bS))),
            Store(m.asSym(), aS, v = Sub(bS, number(1))),
            LAnd(
                QuantifiedFormula(true, i, Lt(iS, jS)),
                LNot(Eq(Add(eWithMeta.asSym(), aS), QuantifiedFormula(false, j, Eq(jS, kS)))),
            ),
            QuantifiedFormula(true, i, LAnd(Lt(iS, jS), QuantifiedFormula(false, k, Eq(kS, iS)))),
            Mul(Add(cS, AnnotationExp(Add(bS, eWithMeta.asSym()), TACMeta.ACCESS_PATHS, accessPaths)), number(2)),
            Ite(
                Eq(fInMeta.asSym(), AnnotationExp(gInMeta.asSym(), TACMeta.ACCESS_PATHS, accessPaths)),
                aS,
                bS
            ),
        )
    }

    @Test
    fun subsMatchesRecursion() {
        for (exp in exprs) {
            assertEquals(refSubs(exp), exp.subs.toList(), "$exp")
            // a sequence can be walked again
            assertEquals(refSubs(exp), exp.subs.toList(), "$exp")
        }
    }

    @Test
    fun unquantifiedSubsMatchesRecursion() {
        for (exp in exprs) {
            assertEquals(refUnquantifiedSubs(exp), exp.unquantifiedSubs.toList(), "$exp")
        }
    }

    @Test
    fun subsFullMatchesRecursion() {
        for (exp in exprs) {
            assertEquals(refSubsFull(exp), exp.subsFull.toList(), "$exp")
        }
        // the meta vars are really there, and the leaves are not expanded
        val full = exprs[4].subsFull.mapNotNull { it.asVarOrNull }.toList()
        assertTrue(fInMeta in full)
        assertFalse(gInMeta in full)
    }

    @Test
    fun usesVarMatchesSubs() {
        val vars = listOf(a, b, c, d, e, f, g, h, i, j, k, m)
        for (exp in exprs) {
            for (v in vars) {
                assertEquals(refSubs(exp).any { it.asVarOrNull == v }, exp.usesVar(v), "$exp uses $v")
            }
        }
    }
}
