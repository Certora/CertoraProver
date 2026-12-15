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

package verifier

import analysis.maybeExpr
import analysis.maybeNarrow
import datastructures.stdcollections.*
import log.*
import utils.lazy
import utils.mapNotNull
import vc.data.ConcurrentPatchingProgram
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.tacexprutil.TACExprUtils.contains
import verifier.PolarityCalculator.Companion.POLARITY
import verifier.PolarityCalculator.Polarity
import verifier.PolarityCalculator.Polarity.NEG
import verifier.PolarityCalculator.Polarity.POS

/**
 * Adds a [POLARITY] meta to the variables of quantified expressions. This is eventually used to replace `exists`
 * quantifiers (or equivalently, `forall` quantifiers in negative polarity) with skolem constants, see [isSkolemized].
 *
 * A skolem constant has the name of the variable it replaces: [smt.QuantiferRewriter] drops the quantifier and leaves
 * its body as is. So the model gives the witness the solver picked under the quantified variable itself, and the call
 * trace finds it there, also for a ghost-access snippet whose index is that variable. This needs each quantified
 * variable to have a name no other variable of the program has, so the annotated program must have gone through
 * [instrumentation.transformers.UniqueifyBoundVars] after any pass that could copy a formula (see
 * [TACVerifier.handlePresolver]).
 *
 * The polarity follows from how the program uses a formula, so it is computed where it is read, on the program about
 * to become a VC (see [TACVerifier.handlePresolver]), and no pass or dump before that has to keep it right.
 */
class QuantifierAnnotator(val prog: CoreTACProgram) {
    private val concurrentPatcher = ConcurrentPatchingProgram(prog)
    private val polarityCalculator by lazy { PolarityCalculator(prog) }

    companion object {
        /**
         * Whether a quantifier with [polarity] is replaced by its body, its variables becoming constants: an
         * `exists` that must hold, or a `forall` that must not.
         */
        private fun isSkolemized(isForall: Boolean, polarity: Polarity?) =
            isForall && polarity == NEG || !isForall && polarity == POS

        /** Whether this formula's variables became constants, given the [POLARITY] the annotator put on them. */
        fun TACExpr.QuantifiedFormula.isSkolemized() =
            isSkolemized(isForall, quantifiedVars.first().meta[POLARITY])

        /**
         * The meta is actually attached to the quantified variables. A meta already there is replaced: a program
         * loaded from a file may carry one, and may have been edited since it was written.
         */
        fun addPolarityMeta(expr: TACExpr, topPolarity: Polarity): TACExpr {
            return PolarityCalculator.transform(expr, topPolarity) { e, polarity ->
                if (e is TACExpr.QuantifiedFormula) {
                    e.copy(quantifiedVars = e.quantifiedVars.map { it.withMeta(POLARITY, polarity) })
                } else {
                    e
                }
            }
        }
    }

    fun annotate(): CoreTACProgram {
        fun TACExpr.hasQuantifier() = contains { it is TACExpr.QuantifiedFormula }
        // a formula folded into its assume is used there, positively
        prog.parallelLtacStream()
            .mapNotNull { it.maybeNarrow<TACCmd.Simple.AssumeExpCmd>() }
            .filter { it.cmd.cond.hasQuantifier() }
            .forEach { concurrentPatcher.replace(it.ptr, it.cmd.copy(cond = addPolarityMeta(it.cmd.cond, POS))) }
        prog.parallelLtacStream()
            .mapNotNull { it.maybeExpr<TACExpr>() }
            .filter { lcmd -> lcmd.exp.hasQuantifier() }
            .forEach { lcmd ->
                val p = polarityCalculator.polarityOfLhs(lcmd)
                if (p == null) {
                    Logger.Companion.alwaysWarn("Quantified cmd at ${lcmd.ptr} is not used and therefore dropped.")
                    concurrentPatcher.replace(lcmd.ptr, emptyList())
                } else {
                    concurrentPatcher.replace(
                        lcmd.ptr,
                        lcmd.cmd.copy(
                            rhs = addPolarityMeta(lcmd.exp, p)
                        )
                    )
                }
            }
        return concurrentPatcher.toCode()
    }
}
