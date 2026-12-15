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

import analysis.maybeAnnotation
import analysis.ip.INTERNAL_FUNC_START
import analysis.ip.InternalArgSort
import analysis.ip.InternalFuncArg
import analysis.ip.InternalFuncStartAnnotation
import analysis.pta.InitAnnotation
import spec.cvlast.QualifiedFunction
import spec.cvlast.QualifiedMethodSignature
import spec.cvlast.SolidityContract
import config.Config
import config.ConfigScope
import config.DestructiveOptimizationsModeEnum
import vc.data.SnippetCmd
import vc.data.TACMeta
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import vc.data.CoreTACProgram
import vc.data.TACBuilderAuxiliaries
import vc.data.TACCmd
import vc.data.TACProgramBuilder
import vc.data.withDestructiveOptimizations

@OptIn(Config.DestructiveOptimizationsOption::class)
class AnnotationRemoversTest : TACBuilderAuxiliaries() {

    /**
     * A program with the annotation the points-to analysis leaves behind for every memory write inside an
     * initialization window whose bounds it had to check ([InitAnnotation.ExpectBoundedWrite]). The annotation carries
     * the location variable, so it keeps that variable alive for cone-of-influence optimizations.
     */
    private fun progWithBoundedWriteCheck() = TACProgramBuilder {
        b assign 1
        addCmd(
            TACCmd.Simple.AnnotationCmd(
                InitAnnotation.ExpectBoundedWrite.META_KEY,
                InitAnnotation.ExpectBoundedWrite(b)
            )
        )
        bMap1[b] assign 3
    }.code

    private fun countBoundedWriteChecks(ctp: CoreTACProgram) =
        ctp.ltacStream().filter { it.maybeAnnotation(InitAnnotation.ExpectBoundedWrite.META_KEY) != null }.count()

    @Test
    fun boundedWriteCheckIsErasedInDestructiveMode() {
        val prog = progWithBoundedWriteCheck().withDestructiveOptimizations(true)
        assertEquals(1L, countBoundedWriteChecks(prog))
        assertEquals(0L, countBoundedWriteChecks(AnnotationRemovers.rewrite(prog)))
    }

    @Test
    fun boundedWriteCheckIsKeptOutsideDestructiveMode() {
        val prog = progWithBoundedWriteCheck().withDestructiveOptimizations(false)
        assertEquals(1L, countBoundedWriteChecks(AnnotationRemovers.rewrite(prog)))
    }

    /**
     * An internal-function boundary annotation. It names an argument slot of a named function, and it
     * carries the argument VARIABLE, which is what makes it both useful for mapping a dump back to
     * source and a cone-of-influence sink.
     */
    private val dummyMethod = QualifiedMethodSignature.QualifiedMethodSig(
        res = listOf(),
        params = listOf(),
        qualifiedMethodName = QualifiedFunction(SolidityContract("Test"), "test")
    )

    private fun progWithInternalFuncStart() = TACProgramBuilder {
        b assign 1
        addCmd(
            TACCmd.Simple.AnnotationCmd(
                INTERNAL_FUNC_START,
                InternalFuncStartAnnotation(
                    id = 1,
                    startPc = 0,
                    args = listOf(InternalFuncArg(b, 0, InternalArgSort.SCALAR)),
                    methodSignature = dummyMethod,
                    callSiteSrc = null,
                    calleeSrc = null
                )
            )
        )
    }.code

    private fun countInternalFuncStarts(ctp: CoreTACProgram) =
        ctp.ltacStream().filter { it.maybeAnnotation(INTERNAL_FUNC_START) != null }.count()

    @Test
    fun internalFuncStartIsErasedUnderPlainEnable() {
        ConfigScope(Config.DestructiveOptimizationsMode, DestructiveOptimizationsModeEnum.ENABLE).use {
            val prog = progWithInternalFuncStart().withDestructiveOptimizations(true)
            assertEquals(1L, countInternalFuncStarts(prog))
            assertEquals(0L, countInternalFuncStarts(AnnotationRemovers.rewrite(prog)))
        }
    }

    /**
     * ENABLE_KEEP_NAMES exists so a DUMP can still be mapped back to Solidity. It runs the same
     * optimizations as ENABLE -- only the naming annotations survive, and only for the dump; the
     * program is re-run under ENABLE before it is solved.
     */
    @Test
    fun internalFuncStartIsKeptUnderEnableKeepNames() {
        ConfigScope(
            Config.DestructiveOptimizationsMode,
            DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES
        ).use {
            val prog = progWithInternalFuncStart().withDestructiveOptimizations(true)
            assertEquals(1L, countInternalFuncStarts(AnnotationRemovers.rewrite(prog)))
        }
    }

    /**
     * The source-finder snippet names a Solidity LOCAL. It is selected by VALUE, not by key:
     * TACMeta.SNIPPET as a whole is mostly call-trace scaffolding and stays erased.
     */
    private fun progWithLocalAssignmentSnippet() = TACProgramBuilder {
        b assign 1
        addCmd(
            TACCmd.Simple.AnnotationCmd(
                TACMeta.SNIPPET,
                SnippetCmd.EVMSnippetCmd.SourceFinderSnippet.LocalAssignmentSnippet(
                    lhs = "totalShares", finderType = 0, range = null, value = b
                )
            )
        )
    }.code

    private fun countLocalAssignmentSnippets(ctp: CoreTACProgram) =
        ctp.ltacStream().filter {
            val c = it.cmd
            c is TACCmd.Simple.AnnotationCmd &&
                c.annot.v is SnippetCmd.EVMSnippetCmd.SourceFinderSnippet
        }.count()

    @Test
    fun localAssignmentSnippetIsErasedUnderPlainEnable() {
        ConfigScope(Config.DestructiveOptimizationsMode, DestructiveOptimizationsModeEnum.ENABLE).use {
            val prog = progWithLocalAssignmentSnippet().withDestructiveOptimizations(true)
            assertEquals(1L, countLocalAssignmentSnippets(prog))
            assertEquals(0L, countLocalAssignmentSnippets(AnnotationRemovers.rewrite(prog)))
        }
    }

    @Test
    fun localAssignmentSnippetIsKeptUnderEnableKeepNames() {
        ConfigScope(
            Config.DestructiveOptimizationsMode,
            DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES
        ).use {
            val prog = progWithLocalAssignmentSnippet().withDestructiveOptimizations(true)
            assertEquals(1L, countLocalAssignmentSnippets(AnnotationRemovers.rewrite(prog)))
        }
    }

    /** What a keep-names first round solves: the kept naming annotations go, everything else stays. */
    @Test
    fun withoutNamingAnnotationsDropsOnlyThem() {
        ConfigScope(
            Config.DestructiveOptimizationsMode,
            DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES
        ).use {
            val named = AnnotationRemovers.rewrite(progWithInternalFuncStart().withDestructiveOptimizations(true))
            assertEquals(1L, countInternalFuncStarts(named))
            val solved = AnnotationRemovers.withoutNamingAnnotations(named)
            assertEquals(0L, countInternalFuncStarts(solved))
            assertEquals(named.ltacStream().count() - 1, solved.ltacStream().count())

            val local = progWithLocalAssignmentSnippet().withDestructiveOptimizations(true)
            assertEquals(0L, countLocalAssignmentSnippets(AnnotationRemovers.withoutNamingAnnotations(local)))
        }
    }

    /** Keeping the naming annotations must not resurrect anything else. */
    @Test
    fun enableKeepNamesStillErasesEverythingElse() {
        ConfigScope(
            Config.DestructiveOptimizationsMode,
            DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES
        ).use {
            val prog = progWithBoundedWriteCheck().withDestructiveOptimizations(true)
            assertEquals(0L, countBoundedWriteChecks(AnnotationRemovers.rewrite(prog)))
        }
    }
}
