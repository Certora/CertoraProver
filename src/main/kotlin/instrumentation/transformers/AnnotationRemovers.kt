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

import analysis.alloc.ReturnBufferAnalysis.ConstantReturnBufferAllocComplete
import analysis.icfg.Inliner
import analysis.icfg.SummaryStack
import analysis.ip.*
import analysis.pta.ITERATION_VARIABLE_BOUND
import analysis.pta.InitAnnotation
import analysis.pta.abi.ABIAnnotator
import analysis.pta.abi.ABIDecodeComplete
import analysis.pta.abi.ABIEncodeComplete
import config.Config
import datastructures.stdcollections.*
import instrumentation.transformers.AnnotationRemovers.eraseInDestructiveModeAnnotations
import sbf.tac.*
import spec.CVLCompiler.Companion.TraceMeta
import tac.MetaKey
import vc.data.*
import verifier.equivalence.AbstractRuleGeneration
import verifier.equivalence.LoopEquivalence
import verifier.equivalence.tracing.BufferTraceInstrumentation
import verifier.equivalence.tracing.ReadSiteInstrumentationRecord
import wasm.impCfg.WASM_HOST_FUNC_SUMMARY_END
import wasm.impCfg.WASM_HOST_FUNC_SUMMARY_START
import wasm.impCfg.WASM_INLINED_FUNC_END
import wasm.impCfg.WASM_INLINED_FUNC_START
import wasm.impCfg.WASM_SDK_FUNC_SUMMARY_END
import wasm.impCfg.WASM_SDK_FUNC_SUMMARY_START

/**
 * Removes [TACCmd.Simple.AnnotationCmd] and other commands which are unnecessary at the point in the pipeline
 * where it is called (the start of the optimization pass).
 *
 * Note we really only care for [TACCmd.Simple.AnnotationCmd] with [MetaKey]s that implement [WithSupport], because
 * they become sinks to cone-of-influence type optimizations.
 */
object AnnotationRemovers {

    /** destructive or not, these go */
    private fun removeCommand(cmd: TACCmd.Simple) =
        when (cmd) {
            is TACCmd.Simple.JumpdestCmd,
            is TACCmd.Simple.LogCmd,
            is TACCmd.Simple.ReturnCmd,
            is TACCmd.Simple.ReturnSymCmd,
            is TACCmd.Simple.RevertCmd -> true

            else -> false
        }

    private val alwaysEraseAnnotations = setOf(
        SafeCastingAnnotator.CastingKey,
        UncheckedOverflowAnnotator.UncheckedOverflowKey
    )

    private val neverEraseAnnotations = setOf(
        DYNSET_DESTRUCTIVEOPTIMIZATIONS,
    )

    /** For destructiveOptimizations mode. Note that this is not taken as is, see [eraseInDestructiveModeAnnotations] */
    private val eraseableAnnotations = setOf(
        TACMeta.SNIPPET,
        TraceMeta.VariableDeclaration.META_KEY,
        TraceMeta.ValueTraversal.META_KEY,
        INTERNAL_FUNC_START,
        TraceMeta.ExternalArg.META_KEY,
        INTERNAL_FUNC_EXIT,
        InternalFunctionHint.META_KEY,
        SummaryStack.START_EXTERNAL_SUMMARY,
        SummaryStack.START_INTERNAL_SUMMARY,
        Inliner.CallStack.STACK_PUSH,
        Inliner.CallStack.STACK_POP,
        LoopEquivalence.KeepAliveInt.META_KEY,
        ReadSiteInstrumentationRecord.META_KEY,
        BufferTraceInstrumentation.TraceIndexMarker.META_KEY,
        BufferTraceInstrumentation.CallEvent.META_KEY,
        ConstantReturnBufferAllocComplete.META_KEY,
        ITERATION_VARIABLE_BOUND,
        InitAnnotation.ExpectBoundedWrite.META_KEY,
        SBF_INLINED_FUNCTION_START,
        SBF_INLINED_FUNCTION_END,
        SummaryStack.END_EXTERNAL_SUMMARY,
        SummaryStack.END_INTERNAL_SUMMARY,
        ABIDecodeComplete.META_KEY,
        ABIEncodeComplete.META_KEY,
        ABIAnnotator.REGION_START,
        ABIAnnotator.REGION_END,
        AbstractRuleGeneration.EnvironmentRecord.META_KEY,
        DEBUG_INLINED_FUNC_START_FROM_ANNOT,
        DEBUG_INLINED_FUNC_END_FROM_ANNOT,
        DEBUG_INLINED_FUNC_START,
        DEBUG_INLINED_FUNC_END,
        DEBUG_UNREACHABLE_CODE,
        DEBUG_EXTERNAL_CALL,
        DEBUG_PTA_SPLIT_OR_MERGE,
        UNSUPPORTED,
        WASM_INLINED_FUNC_START,
        WASM_INLINED_FUNC_END,
        WASM_SDK_FUNC_SUMMARY_START,
        WASM_SDK_FUNC_SUMMARY_END,
        WASM_HOST_FUNC_SUMMARY_START,
        WASM_HOST_FUNC_SUMMARY_END,
    )

    /**
     * The annotation keys the keep-names modes keep (see [namesSource], which also takes some snippets by
     * value): the internal-function annotations, which name the argument and return slots of a named function.
     * The other naming channels (source ranges, CVL display names, storage paths) are variable metas, which nothing
     * here erases.
     */
    private val keepForNamingAnnotations = setOf(
        INTERNAL_FUNC_START,
        INTERNAL_FUNC_EXIT,
        // Solana's counterpart of the two above: the inlined Rust function a range of TAC came from.
        SBF_INLINED_FUNCTION_START,
        SBF_INLINED_FUNCTION_END,
    )

    /**
     * Whether [annot] names something of the source: one of those a program that
     * [CoreTACProgram.keepsNamingAnnotations] keeps.
     */
    fun namesSource(annot: TACCmd.Simple.AnnotationCmd.Annotation<*>): Boolean {
        if (annot.k in keepForNamingAnnotations) {
            return true
        }
        // most snippets are call-trace scaffolding, so the naming ones are picked by value: on EVM, source finders
        // and storage paths; on Solana, the DWARF-derived ones (Rust locals, frames, debug steps) and cvlr's
        return annot.k == TACMeta.SNIPPET &&
            (annot.v is SnippetCmd.EVMSnippetCmd.SourceFinderSnippet ||
                annot.v is SnippetCmd.EVMSnippetCmd.StorageSnippet ||
                annot.v is SnippetCmd.SolanaSnippetCmd ||
                annot.v is SnippetCmd.ExplicitDebugStep ||
                annot.v is SnippetCmd.CvlrSnippetCmd)
    }

    /**
     * [ctp] without the annotations that [namesSource], which the keep-names modes keep for the dump. They are false
     * uses for every def analysis after them, so a program that is to be solved rather than dumped should not carry
     * them.
     */
    fun withoutNamingAnnotations(ctp: CoreTACProgram): CoreTACProgram =
        ctp.patching { patcher ->
            ctp.ltacStream()
                .filter { (_, cmd) -> cmd is TACCmd.Simple.AnnotationCmd && namesSource(cmd.annot) }
                .forEach { patcher.delete(it.ptr) }
        }

    private fun eraseInDestructiveModeAnnotations(annot: TACCmd.Simple.AnnotationCmd.Annotation<*>): Boolean {
        val (k, v) = annot
        return if (Config.EquivalenceCheck.get()) {
            when (k) {
                Inliner.CallStack.STACK_PUSH, Inliner.CallStack.STACK_POP ->
                    false

                TACMeta.SNIPPET ->
                    !(v is SnippetCmd.CVLSnippetCmd.CVLFunctionStart || v is SnippetCmd.CVLSnippetCmd.CVLFunctionEnd)

                else ->
                    k in eraseableAnnotations
            }
        } else {
            annot.k in eraseableAnnotations
        }
    }


    fun rewrite(ctp: CoreTACProgram): CoreTACProgram {
        return ctp.patching { patcher ->
            val unknownMetas = mutableSetOf<MetaKey<*>>()
            ctp.ltacStream()
                .filter { (_, cmd) ->
                    if (removeCommand(cmd)) {
                        return@filter true
                    }
                    if (cmd !is TACCmd.Simple.AnnotationCmd) {
                        return@filter false
                    }
                    val key = cmd.annot.k
                    when {
                        key in alwaysEraseAnnotations -> true
                        !ctp.destructiveOptimizations -> false
                        key in neverEraseAnnotations -> false
                        // before the unknown-meta check below, which these would trip: they mention variables (that
                        // is how they name them)
                        ctp.keepsNamingAnnotations && namesSource(cmd.annot) -> false
                        eraseInDestructiveModeAnnotations(cmd.annot) -> true
                        else -> {
                            if (cmd.mentionedVariables.isNotEmpty()) {
                                unknownMetas += key
                            }
                            false
                        }
                    }
                }
                .forEach {
                    patcher.delete(it.ptr)
                }

            if (unknownMetas.isNotEmpty()) {
                error(
                    "Got annotations we don't know what to do with in destructive mode!! Please review" +
                        "and decide where to place them in ${this.javaClass.simpleName} : $unknownMetas"
                )
            }
        }
    }
}

