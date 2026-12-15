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

import analysis.ip.INTERNAL_FUNC_EXIT
import analysis.ip.InternalFuncExitAnnotation
import analysis.ip.InternalFuncRet
import analysis.maybeAnnotation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import spec.cvlast.QualifiedFunction
import spec.cvlast.QualifiedMethodSignature
import spec.cvlast.SolidityContract
import vc.data.CoreTACProgram
import vc.data.TACBuilderAuxiliaries
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACProgramBuilder
import vc.data.TACSymbol
import vc.data.withDestructiveOptimizations
import vc.data.withInternalSummariesApplied

/**
 * An internal summary writes the value of each return position to the variable the exit annotation names for it, so
 * DSA must not inline copies into these variables.
 */
class InternalReturnPreservingTest : TACBuilderAuxiliaries() {

    private val signature = QualifiedMethodSignature.QualifiedMethodSig(
        res = listOf(),
        params = listOf(),
        qualifiedMethodName = QualifiedFunction(SolidityContract("Test"), "f")
    )

    private fun exitAnnotation(rets: List<TACSymbol.Var>) = TACCmd.Simple.AnnotationCmd(
        INTERNAL_FUNC_EXIT,
        InternalFuncExitAnnotation(
            id = 1,
            methodSignature = signature,
            rets = rets.mapIndexed { ind, v -> InternalFuncRet(s = v, offset = ind) }
        )
    )

    private fun retsOf(prog: CoreTACProgram) =
        prog.analysisCache.graph.commands
            .firstNotNullOf { it.maybeAnnotation(INTERNAL_FUNC_EXIT) }
            .rets.map { it.s }

    /** the variable-to-variable assignments left, i.e., the copies DSA did not inline */
    private fun copies(prog: CoreTACProgram) =
        prog.analysisCache.graph.commands.count { (_, cmd) ->
            cmd is TACCmd.Simple.AssigningCmd.AssignExpCmd && cmd.rhs is TACExpr.Sym.Var
        }

    /** the lhs of the single havoc, after DSA renaming */
    private fun havocked(prog: CoreTACProgram) =
        prog.analysisCache.graph.commands
            .mapNotNull { (_, cmd) -> (cmd as? TACCmd.Simple.AssigningCmd.AssignHavocCmd)?.lhs }
            .single()

    /**
     * The builder's variables are CVL variables, which [FilteringFunctions.CallTracePreserving] already keeps from
     * being inlined, so put the return variables on top of [FilteringFunctions.NoFilter].
     */
    private fun dsa(prog: CoreTACProgram) =
        TACDSA.simplify(
            prog,
            isTypechecked = false,
            isErasable = FilteringFunctions.InternalReturnPreserving(prog, FilteringFunctions.NoFilter)::isErasable
        )

    @Test
    fun twoPositionsHoldingTheSameValueKeepTheirOwnVariables() {
        val prog = TACProgramBuilder {
            havoc(a)
            b assign aS
            c assign aS
            addCmd(exitAnnotation(listOf(b, c)))
            assumeExp(Eq(bS, cS))
        }
        val result = dsa(prog.code)
        val rets = retsOf(result)
        assertEquals(2, rets.toSet().size, "expected a variable per return position, got $rets")
        assertEquals(2, copies(result))
    }

    /** otherwise the summary would write its value over the argument */
    @Test
    fun singleReturnOfTheArgumentKeepsItsOwnVariable() {
        val prog = TACProgramBuilder {
            havoc(a)
            b assign aS
            addCmd(exitAnnotation(listOf(b)))
            assumeExp(Eq(bS, aS))
        }
        val result = dsa(prog.code)
        assertFalse(havocked(result) in retsOf(result), "the return variable was inlined into the argument")
        assertEquals(1, copies(result))
    }

    @Test
    fun otherCopiesAreStillInlined() {
        val prog = TACProgramBuilder {
            havoc(a)
            b assign aS
            d assign aS
            addCmd(exitAnnotation(listOf(b)))
            assumeExp(Eq(bS, dS))
        }
        val result = dsa(prog.code)
        assertEquals(1, copies(result), "only the copy into the return variable should be left")
    }

    @Test
    fun defaultFilterKeepsReturnVariables() {
        val prog = TACProgramBuilder {
            havoc(a)
            b assign aS
            addCmd(exitAnnotation(listOf(b)))
            assumeExp(Eq(bS, aS))
        }
        val filter = FilteringFunctions.default(prog.code)
        assertFalse(filter.isInlineable(b))
        val copy = prog.code.analysisCache.graph.commands
            .mapNotNull { (_, cmd) -> cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd }
            .single()
        assertFalse(filter.isErasable(copy))
        assertTrue(FilteringFunctions.InternalReturnPreserving(prog.code, FilteringFunctions.NoFilter).isInlineable(a))
    }

    /** after internal summaries are applied nothing writes to the return variables, so they are inlined again */
    @Test
    fun defaultFilterReleasesReturnVariablesAfterSummarization() {
        val prog = TACProgramBuilder {
            havoc(a)
            b assign aS
            addCmd(exitAnnotation(listOf(b)))
            assumeExp(Eq(bS, aS))
        }
        // destructive, so that the base filter is `NoFilter`: the builder's variables are CVL variables
        val summarized = prog.code.withDestructiveOptimizations(true).withInternalSummariesApplied(true)
        assertTrue(FilteringFunctions.default(summarized).isInlineable(b))
        val result = TACDSA.simplify(
            summarized,
            isTypechecked = false,
            isErasable = FilteringFunctions.default(summarized)::isErasable
        )
        assertEquals(0, copies(result), "the copy into the return variable should have been inlined")
    }
}
