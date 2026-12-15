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

import analysis.opt.BranchAwareSimplifier
import analysis.opt.DefinitionalEqualitySubstitution
import analysis.opt.LastAssertsAsAssumes
import analysis.opt.bytemaps.optimizeBytemaps
import analysis.opt.intervals.IntervalsDump
import analysis.opt.intervals.IntervalsRewriter
import config.Config
import config.ConfigType
import config.ReportTypes
import datastructures.NonEmptyList
import datastructures.stdcollections.*
import evm.twoToThe
import instrumentation.transformers.*
import instrumentation.transformers.FilteringFunctions.Companion.default
import verifier.equivalence.tracing.BufferTraceInstrumentation
import log.*
import optimizer.SinkOptimizer
import report.LiveStatsReporter
import report.dumps.UnsolvedSplitInfo
import smtlibutils.cmdprocessor.SmtFormulaCheckerResult
import smtlibutils.data.SatResult
import solver.CounterexampleModel
import solver.SMTCounterexampleModel
import solver.SolverResult
import spec.cvlast.CVLType
import tac.DumpTime
import testing.TacPipelineDebuggers.oneStateInvariant
import utils.*
import vc.FullProgramReachabilityResult
import vc.data.*
import vc.data.SimplePatchingProgram.Companion.patchForEach
import vc.data.parser.serializeTAC
import vc.data.tacexprutil.asConstOrNull
import vc.data.transformations.*
import vc.gen.TACSimpleSimple
import verifier.mus.UnsatCoreInputData
import verifier.splits.SplitAddress
import java.io.FileInputStream
import java.io.Serializable
import java.math.BigInteger
import kotlin.time.measureTimedValue

private val loggerTimes = Logger(LoggerTypes.TIMES)
private val logger = Logger(LoggerTypes.COMMON)


/**
 * This base class is required in order to have a common base class to all verifier results returned by CompiledRule.
 */
abstract class AbstractTACChecker {

    /**
     * Holds information about an [AbstractTACCheckerResult], which may be unique from example
     * to example (in a case of multi-examples).
     */

    @KSerializable
    data class ExampleInfo (
        val errorMessage: String? = null,
        val model: CounterexampleModel = CounterexampleModel.Empty,
        val reason: String? = null,
        // this is here since in the future, we are planning to have
        // both bad and good examples (SAT and UNSAT)
        val solverResult: SolverResult
    ): AmbiSerializable {
        companion object {
            operator fun invoke(
                model: SMTCounterexampleModel = SMTCounterexampleModel.Empty,
                smtFormulaCheckerResult: SmtFormulaCheckerResult,
            ): ExampleInfo {
                return ExampleInfo(
                    errorMessage = (smtFormulaCheckerResult.satResult as? SatResult.UNKNOWN)?.let { res ->
                        res.infoString.takeIf { res.reason.shouldBeReportedAsError }
                    },
                    model = model,
                    reason = (smtFormulaCheckerResult.satResult as? SatResult.UNKNOWN)?.reason.toString(),
                    solverResult = SolverResult.fromCheckerResult(smtFormulaCheckerResult),
                )
            }
        }
    }

    abstract class AbstractTACCheckerResult: Serializable {

        abstract val name: String
        abstract val tac: CoreTACProgram
        abstract val elapsedTimeSeconds: Long
        abstract val examplesInfo: NonEmptyList<ExampleInfo>
        abstract val reachabilityIndicator: FullProgramReachabilityResult?
        /** Contains  unsat core information for each split if we have computed it. */
        abstract val unsatCoreSplitsData: Map<SplitAddress, UnsatCoreInputData>?
        /** Contains all the blocks that lie any split that we have not solved yet (typically due to a timeout). */
        abstract val unsolvedSplitsInfo: UnsolvedSplitInfo?

        /**
         * A sample out of the examples-info, which is the one.
         */
        val firstExampleInfo: ExampleInfo
            get() = examplesInfo.head

        /**
         * Aggregation of the solver-results attached to the [ExampleInfo]s.
         */
        val finalResult: SolverResult
            get() = SolverResult.join(examplesInfo.map { it.solverResult })
    }

    abstract suspend fun runVerifierOnFile(fileName: String)

    abstract suspend fun runVerifier(tacObject: CoreTACProgram, liveStatsReporter: LiveStatsReporter): AbstractTACCheckerResult

    protected fun loadTACFromFile(inputFileName: String): CoreTACProgram {
        loggerTimes.info { "TAC Parsing start" }
        val tacParsingStart = System.currentTimeMillis()
        val parsedTACCode =
            CoreTACProgram.fromStream(FileInputStream(inputFileName), ArtifactFileUtils.getBasenameOnly(inputFileName))
        val tacParsingEnd = System.currentTimeMillis()
        loggerTimes.info { "TAC Parsing end ${(tacParsingEnd - tacParsingStart) / 1000}s" }
        return parsedTACCode
    }


    /**
     * Contains generic general-purpose transformation blocks for all TACs coming from rule-generators and targeted
     * for VC generation
     */
    companion object {

        /**
         * Runs toSimpleSimple conversion on [tacObject] and returning a DSA-d result.
         * The full list of transformations is within.
         * If [destructiveOptimizations] is enabled (=true), then the optimizations will not protect meta-keys required for
         * the construction of a CallTrace.
         */
        private fun toSimpleSimpleDSA(tacObject: CoreTACProgram): CoreTACProgram {
            val simpleSimpleObj = CoreTACProgram.Linear(tacObject)
                .map(CoreToCoreTransformer(ReportTypes.SIMPLE_SUMMARIES2) { it.simpleSummaries() })
                .map(CoreToCoreTransformer(ReportTypes.SIMPLE_SIMPLE) { TACSimpleSimple.toSimpleSimple(it) })
                .map(CoreToCoreTransformer(ReportTypes.INIT_MAPS, InsertMapDefinitions::transform))
                .map(CoreToCoreTransformer(ReportTypes.INIT_VARS, DefaultValueInitializer::initVarsAtRoot))
                .map(CoreToCoreTransformer(ReportTypes.FOLD_SPLIT_STORES) { HeuristicalFolding.foldSplitStores(it) })
                .map(CoreToCoreTransformer(ReportTypes.REMOVE_UNUSED) {
                    removeUnusedAssignments(it, expensive = true)
                })
                .map(CoreToCoreTransformer(ReportTypes.SINK_OPTIMIZER) { SinkOptimizer.optimizeGraph(it) })
                .ref

            val protectedVars =
                runIf(!simpleSimpleObj.destructiveOptimizations) {
                    // Only variables that are defined once can be preserved! otherwise it's unsound.
                    val singleDefVars = run {
                        val counters = SimpleCounterMap<TACSymbol.Var>()
                        simpleSimpleObj.analysisCache.graph.commands.forEach { (_, cmd) ->
                                cmd.getLhs()?.let { counters.plusOne(it)}
                            }
                        counters.keys.filterToSet { counters[it] == 1 }
                    }

                    simpleSimpleObj.symbolTable.vars.filterToSet { v ->
                        // CVL now ensures most variables will only appear on lhs once, and in any case previous incarnation won't be read
                        v in singleDefVars && (TACMeta.CVL_VAR in v.meta || TACMeta.IS_CALLDATA in v.meta ||
                            BufferTraceInstrumentation.BUFFER_INSTRUMENTATION in v.meta)
                    }
                    // (Yoav) I'm not that happy with this thing. It seems pretty fragile. Why not always maintain variable
                    // names when we can? i.e., when they have just one assignment and it dominates all their usages?
                    // or at least check for this domination here...
                }.orEmpty()

            val protectCallIndex =
                // I don't think this has any effect on running time... we can probably do this always.
                runIf(!simpleSimpleObj.destructiveOptimizations) {
                    simpleSimpleObj.symbolTable.vars.filterToSet {
                        TACMeta.IS_CALLDATA in it.meta
                    }
                }.orEmpty()

            return CoreTACProgram.Linear(simpleSimpleObj)
                .map(CoreToCoreTransformer(ReportTypes.DSA) {
                    TACDSA.simplify(
                        prog = it,
                        protectedVars = protectedVars,
                        annotate = false,
                        protectCallIndex = protectCallIndex,
                        isErasable = default(it)::isErasable,
                        renaming = { v ->
                            v.namePrefix.takeIf { nm ->
                                TACMeta.STORAGE_KEY in v.meta ||
                                    TACMeta.CVL_VAR in v.meta ||
                                    TACKeyword.entries.any {
                                        it.isName { it == nm }
                                    } ||
                                    TACMeta.EVM_MEMORY in v.meta ||
                                    TACMeta.EVM_MEMORY_SCALARIZED in v.meta ||
                                    TACMeta.IS_CALLDATA in v.meta
                            }?.plus("!!") ?: TACDSA.TACDSARenaming.default.variablePrefix(v)
                        },
                    )
                })
                .map(CoreToCoreTransformer(ReportTypes.UNIQUEIFY_BOUND_VARIABLES) { UniqueifyBoundVars().transform(it) })
                .ref
        }

        /**
         * Brings [tacObject] to simple-simple DSA form, maps included.
         *
         * With [dump] (see [Config.dumpsPostDSA]) the result also goes through [postDsaOptimizations] and is written
         * as [ReportTypes.POSTDSA_RULE]. That dump is the reload point for external tooling
         * (`-tacEntryPoint postdsa.rule`, see [foldDSA]): it is before the folder and [DSAToSSA], so a dump edited
         * outside the Prover still goes through both on its way back in.
         */
        fun toSimpleSimpleDSAAndDump(tacObject: CoreTACProgram, dump: Boolean): CoreTACProgram {
            val dsa = toSimpleSimpleDSA(tacObject)
            // [foldDSA] checks from here on
            checkSameNumberOfAssertions(tacObject, dsa)
            if (!dump) {
                return dsa
            }
            return dumpProgram(dsa).also { dumpWithIntervals(it, ReportTypes.POSTDSA_RULE) }
        }

        /**
         * Dumps [code] as [reportType], with its intervals as metas (see [IntervalsDump]). The metas go only into the
         * file: [code] itself, what the pipeline goes on with, is left as it is.
         */
        private fun dumpWithIntervals(code: CoreTACProgram, reportType: ReportTypes) {
            ArtifactManagerFactory().dumpMandatoryCodeArtifacts(
                IntervalsDump.withIntervalMetas(code),
                reportType,
                StaticArtifactLocation.Outputs,
                DumpTime.AGNOSTIC
            )
        }

        /** Writes [dumped], a [dumpProgram], to [path] with its intervals as metas. */
        fun writeDump(dumped: CoreTACProgram, path: String) {
            serializeTAC(IntervalsDump.withIntervalMetas(dumped), path)
        }

        /**
         * The program of [dsaTAC], just out of DSA, that a [ReportTypes.POSTDSA_RULE] dump holds: optimized
         * ([postDsaOptimizations]), and in the DSA form the tooling that reads the dump relies on.
         */
        internal fun dumpProgram(dsaTAC: CoreTACProgram): CoreTACProgram =
            postDsaOptimizations(dsaTAC).also(DSAChecker::checkDSA)

        /**
         * With -dumpPreSSA, dumps [dsaTAC], about to go through [dsaToSsa], as [ReportTypes.PRESSA_RULE]: the program
         * the solver gets but for SSA. For a reloaded dump, this is what the reload made of the file.
         */
        fun dumpPreSsa(dsaTAC: CoreTACProgram): CoreTACProgram =
            dsaTAC.also {
                if (Config.DumpPreSSA.get()) {
                    dumpWithIntervals(it, ReportTypes.PRESSA_RULE)
                }
            }

        /**
         * [loaded], a [ReportTypes.POSTDSA_RULE] dump as read from its file, as the reload's pipeline takes it:
         * checked ([requireWellTypedGhosts]), stamped ([stampDumpOrigin]), and without the file's interval metas,
         * which describe the file and not what the reload makes of it.
         */
        fun reloadedDump(loaded: CoreTACProgram): CoreTACProgram =
            stampDumpOrigin(requireWellTypedGhosts(IntervalsDump.withoutIntervalMetas(loaded)))

        /**
         * Stamps every assignment of [code], a dump just reloaded, with its own pointer as [TACMeta.DUMP_ORIGIN].
         * After the reload's passes a surviving assignment still says which line of the file it came from, also
         * under a new name, and one with no origin is one the reload made.
         */
        fun stampDumpOrigin(code: CoreTACProgram): CoreTACProgram =
            code.parallelLtacStream()
                // assignments only: the optimizations drop assumes and state them again in other forms, so a stamp
                // on one would track nothing
                .filter { (_, cmd) -> cmd is TACCmd.Simple.AssigningCmd }
                .map { (ptr, cmd) -> ptr to cmd.plusMeta(TACMeta.DUMP_ORIGIN, ptr) }
                .patchForEach(code) { (ptr, stamped) -> replaceCommand(ptr, listOf(stamped)) }

        /**
         * Refuses [code], a dump just reloaded, if it assigns a nullary ghost a constant outside the ghost's CVL type.
         * CVL never writes that, but tooling that edits a dump may, and such a program has two meanings: the solver
         * bounds the ghost by its type (TypeBoundsGenerator), which makes the assignment's path infeasible, while
         * destructive optimizations erase an unread assignment and keep the path.
         */
        fun requireWellTypedGhosts(code: CoreTACProgram): CoreTACProgram {
            /** The range TypeBoundsGenerator holds a value of CVL type [t] to, or null where it bounds none as one. */
            fun rangeOf(t: CVLType.PureCVLType) = when (t) {
                is CVLType.PureCVLType.Primitive.UIntK -> BigInteger.ZERO..(twoToThe(t.bitWidth) - BigInteger.ONE)
                is CVLType.PureCVLType.Primitive.IntK ->
                    -twoToThe(t.bitWidth - 1)..(twoToThe(t.bitWidth - 1) - BigInteger.ONE)
                is CVLType.PureCVLType.Primitive.AccountIdentifier ->
                    BigInteger.ZERO..(twoToThe(t.bitWidth) - BigInteger.ONE)
                else -> null
            }
            val ghosts = code.symbolTable.uninterpretedFunctions()
                .mapNotNull { uf -> uf.asVarOrNull()?.let { v -> rangeOf(uf.cvlResultType)?.let { v to (uf to it) } } }
                .toMap()
            if (ghosts.isEmpty()) {
                return code
            }
            for ((ptr, cmd) in code.analysisCache.graph.commands) {
                val assign = cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd ?: continue
                val (uf, range) = ghosts[assign.lhs] ?: continue
                val value = assign.rhs.asConstOrNull ?: continue
                if (value !in range) {
                    throw IllegalStateException(
                        "ill-typed reloaded TAC: $ptr assigns the ${uf.cvlResultType} ghost ${assign.lhs} the value " +
                            "$value, outside [${range.start}, ${range.endInclusive}]; CVL never writes that, fix the " +
                            "tool that wrote the file"
                    )
                }
            }
            return code
        }

        /**
         * The passes run on a program about to be written as the [ReportTypes.POSTDSA_RULE] dump, so that the program
         * a person or a tool reads is already optimized. A normal solving run does not see them.
         *
         * The order matters: the substitution turns CVL's `havoc v` + `assume v == e` into an assignment, which the
         * def analyses of the next passes need; the simplifier then unifies equal values; the rewriter propagates
         * intervals through the result; the bytemap passes come next, and a sweep of the defs left unread last.
         *
         * Then [settle]: the bytemap passes turn reads into the values written, whose ranges the rewriter before them
         * did not have. Without it the reload of the dump ([reloadOptimizations]) would be the first to use them,
         * and the solver would get simpler expressions than the ones the dump shows, e.g.,
         * `safe_math_narrow(a * b)` for the dump's `wrap_twos_complement(unwrap_twos_complement(a) * b)`.
         *
         * `handleLeinoVars = false` because [DSAToSSA], which creates the reach variables, has not run yet.
         */
        private fun postDsaOptimizations(dsaTAC: CoreTACProgram): CoreTACProgram =
            settle(firstPostDsaOptimizations(dsaTAC))

        /**
         * [reloadOptimizations] for a dump, run on [optimized] until it is the program a reload of it would simplify
         * to, or [SETTLE_ROUNDS] times.
         */
        internal fun settle(optimized: CoreTACProgram): CoreTACProgram {
            /** [code] as text, without the metas: two programs with the same text are the same to a reader */
            fun text(code: CoreTACProgram) =
                code.analysisCache.graph.blocks.joinToString("\n") { b ->
                    "${b.id}: ${b.commands.joinToString("; ") { it.cmd.toStringNoMeta() }}"
                }

            var result = optimized
            repeat(SETTLE_ROUNDS) {
                val next = reloadOptimizations(result, forDump = true)
                if (text(next) == text(result)) {
                    return next
                }
                result = next
            }
            return result
        }

        /** How many times [settle] runs the reload's simplifications at most. */
        private const val SETTLE_ROUNDS = 3

        /** [postDsaOptimizations] before [settle]. */
        internal fun firstPostDsaOptimizations(dsaTAC: CoreTACProgram): CoreTACProgram =
            CoreTACProgram.Linear(dsaTAC)
                .map(CoreToCoreTransformer(ReportTypes.DEFINITIONAL_EQUALITY_SUBSTITUTION) {
                    DefinitionalEqualitySubstitution.go(it)
                })
                // with KNOWN_EQUAL: the dumped program is the one a person reads, and the metas are its hints
                .map(CoreToCoreTransformer(ReportTypes.BRANCH_AWARE_SIMPLIFIER) {
                    BranchAwareSimplifier.rewrite(it, knownEqualMetas = true)
                })
                .map(CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
                    IntervalsRewriter.rewrite(it, handleLeinoVars = false)
                })
                .map(CoreToCoreTransformer(ReportTypes.BYTEMAP_OPTIMIZER3) {
                    optimizeBytemaps(it, default(it))
                })
                // the defs the passes above left unread; without it, the first round of [settle] is mostly this sweep
                .mapIfAllowed(CoreToCoreTransformer(ReportTypes.UNUSED_ASSIGNMENTS) {
                    optimizeAssignments(it, default(it))
                })
                .ref

        /** The branch-aware simplification of a DSA'd program, still in DSA form. */
        private fun branchAwareSimplification(dsaTAC: CoreTACProgram): CoreTACProgram {
            return CoreTACProgram.Linear(dsaTAC)
                // placed after [TACDSA] and before [DSAToSSA], where map variables are still in the same
                // checked diamond-DSA form as scalars, so the pass can treat all variables uniformly — and
                // where its own precondition, that the program is in DSA, has just been established.
                // mapIfAllowed: folding redirects assert conditions away from the variables their snippets
                // record, which the unsat-core snippet scoping cannot tolerate — skip it in that mode
                .mapIfAllowed(
                    CoreToCoreTransformer(ReportTypes.BRANCH_AWARE_SIMPLIFIER) {
                        BranchAwareSimplifier.rewrite(it)
                    }
                )
                // NOTE: restructuring the control flow here — which [BranchAwareSimplifier] does when it cuts a
                // branch it decided — linearizes it, and [BlockMerger] in [lastOptimizations] then contracts the
                // chains that creates, before [DSAToSSA] gives any block a reach variable.
                .ref
        }

        /**
         * Brings the maps of [dsaTAC], which is in DSA form, to the clean diamonds [DSAToSSA] expects
         * ([DSANormalizer]), and merges them there. [DSAToSSA] leaves maps in join-only form, so the result is in DSA
         * form except for maps; no pass should run on it before the solver.
         */
        fun dsaToSsa(dsaTAC: CoreTACProgram): CoreTACProgram =
            CoreTACProgram.Linear(dsaTAC)
                .map(CoreToCoreTransformer(ReportTypes.DSA_TO_SSA) {
                    DSAChecker.requireDsa(it, "DSANormalizer")
                    DSAToSSA.rewrite(DSANormalizer.rewrite(it))
                })
                .ref

        /**
         * What a reloaded [ReportTypes.POSTDSA_RULE] program gets in place of [branchAwareSimplification]: a dump
         * edited outside the Prover has had nothing applied to what the edit introduced.
         *
         * Under destructive optimizations the annotations go first, because they are false uses for every def
         * analysis below; so a reloaded program does not keep its naming annotations. Then as in
         * [postDsaOptimizations], with a sweep of dead assignments after the substitution.
         *
         * [forDump] runs only the simplifications, on a program about to be dumped ([settle]): the rest is not for a
         * dump, which keeps its naming annotations, and whose last asserts are the last ones only until a tool edits it.
         */
        internal fun reloadOptimizations(dsaTAC: CoreTACProgram, forDump: Boolean = false): CoreTACProgram =
            CoreTACProgram.Linear(dsaTAC)
                .letIf(!forDump && dsaTAC.destructiveOptimizations) {
                    it.map(CoreToCoreTransformer(ReportTypes.HEURISTICAL_FOLDING_REMOVE_ANNOTATIONS) { ctp ->
                        HeuristicalFolding.removeAnnotations(ctp)
                    })
                }
                .map(CoreToCoreTransformer(ReportTypes.DEFINITIONAL_EQUALITY_SUBSTITUTION) {
                    DefinitionalEqualitySubstitution.go(it)
                })
                .mapIfAllowed(CoreToCoreTransformer(ReportTypes.UNUSED_ASSIGNMENTS) {
                    optimizeAssignments(it, default(it))
                })
                // with KNOWN_EQUAL where the result is written for a reader: the dump, or what the reload made of the
                // file (-dumpPreSSA)
                .mapIfAllowed(CoreToCoreTransformer(ReportTypes.BRANCH_AWARE_SIMPLIFIER) {
                    BranchAwareSimplifier.rewrite(it, knownEqualMetas = forDump || Config.DumpPreSSA.get())
                })
                // the last asserts of the program as it is here: a tool's edit of a dump changes which they are
                .letIf(!forDump) {
                    it.map(CoreToCoreTransformer(ReportTypes.LAST_ASSERTS_AS_ASSUMES, LastAssertsAsAssumes::rewrite))
                }
                .map(CoreToCoreTransformer(ReportTypes.INTERVALS_OPTIMIZE) {
                    IntervalsRewriter.rewrite(it, repeat = 1, handleLeinoVars = false)
                })
                .map(CoreToCoreTransformer(ReportTypes.BYTEMAP_OPTIMIZER3) {
                    optimizeBytemaps(it, default(it), cheap = true)
                })
                .ref

        /**
         * The part of [lastOptimizations] a reloaded program gets: the sweep with [BlockMerger], and the folder. Its
         * annotations are already gone ([reloadOptimizations]), and [DivisionUnderapproximation] is left out.
         */
        private fun reloadLastOptimizations(dsaTAC: CoreTACProgram): CoreTACProgram =
            CoreTACProgram.Linear(dsaTAC)
                .mapIfAllowed(CoreToCoreTransformer(ReportTypes.UNUSED_ASSIGNMENTS) {
                    optimizeAssignments(it, default(it)).let(BlockMerger::mergeBlocks)
                })
                .map(CoreToCoreTransformer(ReportTypes.HEURISTICAL_FOLDING_REWRITE) {
                    HeuristicalFolding.rewrite(it)
                })
                .ref

        /**
         * Performs last-phase optimizations.
         * Expects a TAC in DSA form, maps included, in [dsaTAC], and keeps it so - they run just before [DSAToSSA].
         * Should specify whether to run or not to run the heuristical folder in [enableHeuristicalFolding]
         */
        private fun lastOptimizations(dsaTAC: CoreTACProgram, enableHeuristicalFolding: Boolean): CoreTACProgram {
            val linear = CoreTACProgram.Linear(dsaTAC)
                .mapIfAllowed(CoreToCoreTransformer(ReportTypes.UNUSED_ASSIGNMENTS) {
                    optimizeAssignments(it, default(it)).let(BlockMerger::mergeBlocks)
                })
            if (enableHeuristicalFolding) {
                // get rid of annotation commands, those generate false uses
                if (linear.ref.destructiveOptimizations) {
                    linear.map(CoreToCoreTransformer(ReportTypes.HEURISTICAL_FOLDING_REMOVE_ANNOTATIONS) {
                        HeuristicalFolding.removeAnnotations(it)
                    })
                }

                // proceed with heuristical folder
                linear.map(CoreToCoreTransformer(ReportTypes.HEURISTICAL_FOLDING_REWRITE) {
                    HeuristicalFolding.rewrite(it)
                })
            }
            if (Config.DivideByConstants.getOrNull() != null || Config.DivideNoRemainder.get()) {
                linear.map(
                    CoreToCoreTransformer(ReportTypes.DIVISION_UNDERAPPROXIMATION, DivisionUnderapproximation::doWork)
                )
            }
            return linear.ref
        }

        /**
         * Runs the following on the DSA'd [dsaTAC], keeping it in DSA form, maps included:
         * 1. branch-aware simplification (result in [ReportTypes.PRELASTOPT_RULE])
         * 2. the last-phase optimizations
         * 3. safe-math assumptions and quantifier normalization
         * What runs on the result must keep it in DSA form, up to [dsaToSsa].
         *
         * A program [reloaded] from a [ReportTypes.POSTDSA_RULE] dump gets [reloadOptimizations] in place of 1 and
         * [reloadLastOptimizations] in place of 2, and the time of each phase is logged.
         */
        fun foldDSA(
            dsaTAC: CoreTACProgram,
            enableHeuristicalFolding: Boolean = true,
            reloaded: Boolean = false
        ): CoreTACProgram {
            // a reload is the external tooling's compile, so its phases are timed in the log
            fun <T> timed(what: String, f: () -> T): T =
                if (!reloaded) {
                    f()
                } else {
                    measureTimedValue(f).also {
                        Logger.always("reload timing: $what ${it.duration}", respectQuiet = false)
                    }.value
                }

            val simplified = timed("prefix (annotations, defEq, sweep, branch-aware, intervals, bytemaps)") {
                if (reloaded) {
                    reloadOptimizations(dsaTAC)
                } else {
                    branchAwareSimplification(dsaTAC)
                }
            }

            ArtifactManagerFactory().dumpMandatoryCodeArtifacts(
                simplified,
                ReportTypes.PRELASTOPT_RULE,
                StaticArtifactLocation.Outputs,
                DumpTime.AGNOSTIC
            )
            oneStateInvariant(simplified, ReportTypes.PRELASTOPT_RULE)

            val lastOptimized = timed("last phase (sweep, folder)") {
                if (reloaded) {
                    reloadLastOptimizations(simplified)
                } else {
                    lastOptimizations(simplified, enableHeuristicalFolding)
                }
            }
            val preSolverProgram = timed("safemath + quantifier normalizer") {
                lastOptimized
                    .let(AssumeSafeMathGuarantees::transform)
                    .let { QuantifierNormalizer(it).go() }
            }

            // make sure there are no new/removed asserts in the code, as this will break multi_assert_check
            checkSameNumberOfAssertions(dsaTAC, preSolverProgram)
            return preSolverProgram
        }

        /**
         * Performs a very shallow check that we haven't added new asserts.
         * @param p1 the 'before' program
         * @param p2 the 'after' program
         *
         * Note:
         * If someone were so malicious to both remove and add asserts in equal amounts,
         * then this will not detect that.
         * This just makes sure multi_assert_check doesn't break.
         * Ideally we'd check for equal number of asserts, but the sink-optimizer can elide asserts so less are counted
         */
        private fun checkSameNumberOfAssertions(p1: CoreTACProgram, p2: CoreTACProgram) {
            fun countAsserts(p: CoreTACProgram): Int =
                p.analysisCache.graph.commands.count { it.cmd is TACCmd.Simple.AssertCmd }

            // will check only in CI
            val msg = { "Got more assertions " +
                "after processing the rule, this can break --multi_assert_check: ${countAsserts(p1)} vs ${countAsserts(p2)}" }
            if (Config.MultiAssertCheck.get()) {
                check(countAsserts(p1) >= countAsserts(p2), msg)
            } else if (ConfigType.CheckNoAddedAssertions.get()) {
                assert(countAsserts(p1) >= countAsserts(p2), msg)
            }
        }

        fun log(respectQuiet: Boolean = false, msg: () -> String) {
            if (Config.SpecFile.getOrNull() != null) {
                // in cvl mode, we don't want verifier to always print.
                logger.info(msg)
            } else {
                Logger.always(msg(), respectQuiet)
            }
            Logger.regression(msg) // for testing multi-assert, e.g. deepSanity
        }
    }
}
