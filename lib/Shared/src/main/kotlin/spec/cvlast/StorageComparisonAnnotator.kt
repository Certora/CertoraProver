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

package spec.cvlast

import spec.cvlast.StorageComparisonChecker.isStorageOperand
import spec.cvlast.transformer.CVLAstTransformer
import spec.cvlast.transformer.CVLCmdTransformer
import spec.cvlast.transformer.CVLExpTransformer
import spec.cvlast.typechecker.CVLError
import utils.*
import utils.CollectingResult.Companion.map

class StorageComparisonAnnotator(ast: CVLAst) : CVLAstTransformer<CVLError>(
    cmdTransformer = object : CVLCmdTransformer<CVLError>(
        expTransformer = object : CVLExpTransformer<CVLError> {
            override fun expr(exp: CVLExp): CollectingResult<CVLExp, CVLError> {
                return super.expr(exp).map { expMapped ->
                    if (expMapped is CVLExp.RelopExp && expMapped.r.isStorageOperand()) {
                        val basis = when(val t = expMapped.r.getCVLType()) {
                            is CVLType.PureCVLType.VMInternal.BlockchainState -> {
                                ComparisonBasis.All(ghostUniverse)
                            }
                            is CVLType.PureCVLType.VMInternal.StorageReference -> {
                                t.basis
                            }
                            else -> `impossible!`
                        }
                        expMapped.updateTag(
                            expMapped.tag.copy(
                                annotation = ComparisonType(
                                    basis = basis,
                                    trySkolem = false
                                )
                            )
                        )
                    } else {
                        expMapped
                    }
                }
            }

            val ghostUniverse by lazy {
                ast.ghosts.filter { !it.persistent }.map {
                    StorageBasis.Ghost(it)
                }
            }
        }
    ) {
        override fun assertCmd(cmd: CVLCmd.Simple.Assert): CollectingResult<CVLCmd, CVLError> {
            return super.assertCmd(cmd).map {
                // when would it not?
                if(it !is CVLCmd.Simple.Assert) {
                    return@map it
                }
                it.copy(exp = markSkolemizable(it.exp, mustFail = true))
            }
        }
    }
)

/**
 * Marks the storage comparisons within [exp] that may be skolemized, where [mustFail] says whether a counterexample
 * makes [exp] false (true for an asserted expression).
 *
 * Skolemizing `s1 == s2` replaces it with `s1[w] == s2[w]` for a fresh nondeterministic key `w`, and `s1 != s2` with
 * `s1[w] != s2[w]`. That is exact where a counterexample makes the equality false, or the inequality true: there it
 * says "some key differs", and `w` is that key. Elsewhere, under a `require`, in a `satisfy`, or where the value is
 * used both ways (`<=>`, a condition), the comparison says "all keys agree", which needs a quantifier.
 * [StorageComparisonChecker] allows only the marked comparisons when grounding is off.
 *
 * So only `!`, `&&`, `||` and `=>` are walked, flipping under `!` and on the left of `=>`; everything else is left
 * unmarked.
 */
private fun markSkolemizable(exp: CVLExp, mustFail: Boolean): CVLExp =
    when (exp) {
        is CVLExp.UnaryExp.LNotExp -> exp.copy(e = markSkolemizable(exp.e, !mustFail))
        is CVLExp.BinaryExp.LandExp ->
            exp.copy(l = markSkolemizable(exp.l, mustFail), r = markSkolemizable(exp.r, mustFail))
        is CVLExp.BinaryExp.LorExp ->
            exp.copy(l = markSkolemizable(exp.l, mustFail), r = markSkolemizable(exp.r, mustFail))
        is CVLExp.BinaryExp.ImpliesExp ->
            exp.copy(l = markSkolemizable(exp.l, !mustFail), r = markSkolemizable(exp.r, mustFail))
        is CVLExp.RelopExp -> {
            val annot = exp.tag.annotation as? ComparisonType
            val isSkolemizable = when (exp.relop) {
                CVLExp.RelopExp.CVLERelop.EQ -> mustFail
                CVLExp.RelopExp.CVLERelop.NE -> !mustFail
                else -> false
            }
            if (annot != null && isSkolemizable) {
                exp.updateTag(exp.tag.copy(annotation = annot.copy(trySkolem = true)))
            } else {
                exp
            }
        }
        else -> exp
    }
