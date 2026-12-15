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

package sbf

import analysis.maybeAnnotation
import cli.SanityValues
import config.Config
import config.isTwoStageMode
import config.DebugAdapterProtocolMode
import vc.data.CoreTACProgram
import datastructures.stdcollections.*
import dwarf.DebugInfoReader
import sbf.callgraph.*
import sbf.disassembler.*
import sbf.inliner.*
import sbf.analysis.*
import sbf.output.annotateWithTypes
import sbf.slicer.*
import sbf.support.*
import sbf.tac.*
import log.*
import report.CVTAlertReporter
import report.CVTAlertSeverity
import report.CVTAlertType
import sbf.analysis.cpis.InvokeInstructionListener
import sbf.dwarf.DebugRegisterProvenance
import sbf.analysis.cpis.getInvokes
import sbf.analysis.cpis.cpisSubstitutionMap
import sbf.cfg.*
import sbf.domains.*
import utils.Range
import spec.cvlast.RuleIdentifier
import spec.rules.EcosystemAgnosticRule
import spec.cvlast.SpecType
import utils.*
import verifier.RuleEncodingException
import java.io.File
import kotlin.Result.Companion.failure
import kotlin.Result.Companion.success
import kotlin.text.removeSuffix

/**
 * For logging solana
 */
val sbfLogger = Logger(LoggerTypes.SBF)

// Any rule name with these suffixes will be considered a vacuity rule
const val devVacuitySuffix = "\$sanity"
const val vacuitySuffix = "rule_not_vacuous_cvlr"

/**
 * Returns the name of the ELF function associated with this rule.
 * For vacuity rules, the function name is that of the parent rule.
 * For regular rules, it is the rule's own display name, stripping [devVacuitySuffix] if present.
 */
private fun RuleIdentifier.toElfFunctionName(): String =
    parentIdentifier?.displayName ?: displayName.removeSuffix(devVacuitySuffix)

/** SBF type factory used by `WholeProgramMemoryAnalysis` **/
private val sbfTypesFac = ConstantSetSbfTypeFactory(SolanaConfig.ScalarMaxVals.get().toULong())
/** `PTANode` flags used by `WholeProgramMemoryAnalysis` **/
private val ptaFlagsFac = { SolanaPTANodeFlags() }



/** The rules named by [Config.SolanaEntrypoint] */
@Suppress("ForbiddenMethodCall")
fun solanaUserRules(): List<EcosystemAgnosticRule> =
    Config.SolanaEntrypoint.get().map { ruleName ->
        EcosystemAgnosticRule(
            ruleIdentifier = RuleIdentifier.freshIdentifier(ruleName),
            ruleType = SpecType.Single.FromUser.SpecFile,
            isSatisfyRule = ruleName.endsWith(devVacuitySuffix)
        )
    }

/**
 * The vacuity check of each non-satisfy rule in [userRules], if vacuity checks are enabled.
 *
 * Each check is derived from its base rule, a relationship kept by the rule type
 * [SpecType.Single.GeneratedFromBasicRule.SanityRule.VacuityCheck]. Building the rule tree relies on it
 * (see [report.TreeViewReporter]).
 */
fun solanaVacuityChecks(userRules: List<EcosystemAgnosticRule>): List<EcosystemAgnosticRule> =
    if (Config.DoSanityChecksForRules.get() != SanityValues.NONE && SolanaConfig.EnableCvlrVacuity.get()) {
        userRules.filter { !it.isSatisfyRule }.map { baseRule ->
            baseRule.copy(
                ruleIdentifier = baseRule.ruleIdentifier.freshDerivedIdentifier(vacuitySuffix),
                ruleType = SpecType.Single.GeneratedFromBasicRule.SanityRule.VacuityCheck(baseRule)
            )
        }
    } else {
        listOf()
    }

/** The outcome of [SolanaProgram.encode] on one rule */
internal sealed interface SolanaRuleEncoding {
    data class Encoded(val encodedRule: SolanaEncodedRule) : SolanaRuleEncoding

    /** [alert] is the failure to report among the encoding alerts, if it is one they cover */
    data class Failed(val error: RuleEncodingException, val alert: EncodingFailure?) : SolanaRuleEncoding

    fun toResult(): SolanaEncodeResult = when (this) {
        is Encoded -> success(encodedRule)
        is Failed -> failure(error)
    }
}

/**
 * The Solana SBF front-end: a disassembled ELF program, ready to encode its rules into TAC with [encode].
 *
 * [encode] may run concurrently for different rules: everything shared between them here is only read.
 */
internal class SolanaProgram private constructor(
    private val cfgs: SbfCallGraph,
    private val inliningConfig: InlinerConfig,
    private val memSummaries: MemorySummaries,
    private val missingFunctions: Set<String>,
) {
    fun encode(target: EcosystemAgnosticRule): SolanaRuleEncoding {
        val ruleIdentifier = target.ruleIdentifier
        val elfFunction = ruleIdentifier.toElfFunctionName()
        if (elfFunction in missingFunctions) {
            val error = SolanaError("Cannot find $elfFunction. " +
                "Please make sure that there is function $elfFunction and it has the attribute \"#[rule]\"")
            return SolanaRuleEncoding.Failed(RuleEncodingException(target, error), alert = null)
        }
        return try {
            SolanaRuleEncoding.Encoded(solanaRuleToTAC(target, cfgs, inliningConfig, memSummaries))
        } catch (e: SolanaError) {
            val alert = try {
                encodingFailureOrNull(ruleIdentifier.toString(), e)
            } catch (alertError: Exception) {
                // Formatting the alert reads DWARF. A failure there must not drop the rule failure.
                sbfLogger.warn {
                    "Could not build a Solana encoding alert for ${ruleIdentifier}: $alertError"
                }
                null
            }
            SolanaRuleEncoding.Failed(RuleEncodingException(target, e), alert)
        } catch (e: SolanaInternalError) {
            val ruleError = CertoraException.fromException(e)
            CVTAlertReporter.reportAlert(
                type = CVTAlertType.GENERAL,
                severity = CVTAlertSeverity.ERROR,
                jumpToDefinition = null,
                message = "An internal Prover error occurred while encoding rule $ruleIdentifier. " +
                    "That rule was not checked. Encoding continues for the other rules.",
                hint = e.internalMsg,
            )
            SolanaRuleEncoding.Failed(RuleEncodingException(target, ruleError), alert = null)
        }
    }

    companion object {
        /** Disassembles [elfFile], expecting a function for each of [rules]. */
        fun load(elfFile: String, rules: List<EcosystemAgnosticRule>): SolanaProgram {
            // Initialize the [InlinedFramesInfo] object for subsequent inlined frames queries.
            DebugInfoReader.init(elfFile)

            // 1. Process the ELF file that contains the SBF bytecode
            sbfLogger.info { "Disassembling ELF program $elfFile" }
            val disassembler = ElfDisassembler(elfFile)
            val (bytecode, missingFunctions) = disassembler.read(rules.mapToSet { it.ruleIdentifier.toElfFunctionName() })

            // 2. Read environment files
            val (memSummaries, inliningConfig) = readEnvironmentFiles()
            // Added default summaries for known external functions.
            // These default summaries are only used if no summary is already found in any of the environment files.
            addDefaultSummaries(memSummaries)

            // 3. Convert to sequence of labeled (pair of program counter and instruction) SBF instructions
            val sbfProgram = bytecodeToSbfProgram(bytecode)
            // 4. Convert to a set of CFGs (one per function)
            val cfgs = timeIt("generation of CFG for each function") {
                sbfProgramToSbfCfgs(sbfProgram, inliningConfig, memSummaries)
            }

            if (SolanaConfig.PrintAnalyzedToDot.get()) {
                cfgs.callGraphStructureToDot(ArtifactManagerFactory().outputDir)
            }

            reportFramesOverlappingStackArguments(
                rules.filter { it.ruleIdentifier.toElfFunctionName() !in missingFunctions },
                cfgs,
                inliningConfig,
            )

            val calledFunctions = cfgs.getCFGs().flatMapToSet { cfg ->
                cfg.getBlocks().values.flatMap { block ->
                    block.getInstructions().mapNotNull { (it as? SbfInstruction.Call)?.name }
                }
            }
            return SolanaProgram(cfgs, inliningConfig, memSummaries.resolving(calledFunctions), missingFunctions)
        }
    }
}

/**
 * Warns once for each function that overwrites its own locals with stack arguments, naming the [rules] that reach it.
 */
private fun reportFramesOverlappingStackArguments(
    rules: List<EcosystemAgnosticRule>,
    cfgs: SbfCallGraph,
    inliningConfig: InlinerConfig,
) {
    val overlapsByEntry = try {
        framesOverlappingStackArguments(
            rules.map { it.ruleIdentifier.toElfFunctionName() },
            cfgs,
            inliningConfig,
        )
    } catch (checkError: Exception) {
        // The check runs once for all rules and only warns, so a failure must not stop encoding any rule.
        sbfLogger.warn { "Could not check the frames for overlaps with stack arguments: $checkError" }
        return
    }
    val rulesByOverlap = rules
        .flatMap { rule ->
            overlapsByEntry[rule.ruleIdentifier.toElfFunctionName()].orEmpty()
                .map { overlap -> overlap to rule.ruleIdentifier.toString() }
        }
        .groupBy { (overlap, _) -> overlap.function }
    for (members in rulesByOverlap.values) {
        val overlap = members.first().first
        val alert = try {
            frameOverlapAlert(overlap, members.map { (_, rule) -> rule })
        } catch (alertError: Exception) {
            // Formatting the alert reads DWARF. A failure there must not stop encoding.
            sbfLogger.warn { "Could not build a Solana alert for the frame of ${overlap.function}: $alertError" }
            continue
        }
        sbfLogger.warn { alert.hint }
        CVTAlertReporter.reportAlert(
            type = CVTAlertType.SOLANA_ENCODING,
            severity = CVTAlertSeverity.WARNING,
            jumpToDefinition = alert.jumpToDefinition,
            message = alert.message,
            hint = alert.hint,
        )
    }
}

/** Reports [failures], grouped by site, in the order given */
internal fun reportEncodingFailureAlerts(failures: List<EncodingFailure>) {
    for (alert in encodingFailureAlerts(failures)) {
        CVTAlertReporter.reportAlert(
            type = CVTAlertType.SOLANA_ENCODING,
            severity = CVTAlertSeverity.ERROR,
            jumpToDefinition = alert.jumpToDefinition,
            message = alert.message,
            hint = alert.hint,
        )
    }
}

/** errors here are handled by throwing */
@OptIn(Config.DestructiveOptimizationsOption::class)
private fun solanaRuleToTAC(
    rule: EcosystemAgnosticRule,
    prog: SbfCallGraph,
    inliningConfig: InlinerConfig,
    memSummaries: MemorySummaries
): SolanaEncodedRule {

    val target = rule.ruleIdentifier.toString()
    // 1. Inline all internal calls starting from `target` as root
    val inlinedProg = timeIt(target, "inlining") {
        inline(rule.ruleIdentifier.toElfFunctionName(), target, prog, memSummaries, inliningConfig)
    }


    val isVacuityRule = rule.ruleType is SpecType.Single.GeneratedFromBasicRule.SanityRule.VacuityCheck

    val hasSatisfies = inlinedProg.getCallGraphRootSingleOrFail().getBlocks().values.any { b ->
        b.getInstructions().any { it.isSatisfy() }
    }

    val hasAssertions: Boolean by lazy  {
        inlinedProg.getCallGraphRootSingleOrFail().getBlocks().values.any { b ->
            b.getInstructions().any { it.isAssert() }
        }
    }

    if (isVacuityRule && hasSatisfies) {
        throw SolanaInternalError("$target is a vacuity rule, but its rule has a call to \"CVT_satisfy\"")
    }

    if (!isVacuityRule && !hasSatisfies && !hasAssertions) {
        throw NoAssertionError(target)
    }

    val isSatisfiedRule = hasSatisfies || isVacuityRule

    // 2. Slicing + PTA optimizations
    val optProg = try {
        sliceAndPTAOptLoop(target,
                           removeSanityCalls(inlinedProg, isVacuityRule),
                           memSummaries)
    } catch (e: NoAssertionAfterSlicerError) {
        sbfLogger.warn { "$e" }
        vacuousProgram(target, inlinedProg.getGlobals(), "No assertions found after slicer")
    }

    // 3. Remove CPI calls and run analysis to infer global variables
    val optProgWithoutCPIs = lowerCPICalls(
        target,
        optProg,
        inliningConfig,
        memSummaries,
        sbfTypesFac,
        ptaFlagsFac
      ).let {
        timeIt(target, "Inference of global variables") {
            val p = runGlobalInferenceAnalysis(it, memSummaries)
            runPostGlobalInferenceTransformations(p, memSummaries)
        }
    }

    // Optionally, we annotate CFG with types. This is useful if the CFG will be printed.
    val printStdOut = SolanaConfig.PrintAnalyzedToStdOut.get()
    val printDot = SolanaConfig.PrintAnalyzedToDot.get()

    fun maybeAnnotateAndPrint(prog: SbfCallGraph): SbfCallGraph =
        if (printStdOut || printDot) {
            annotateWithTypes(prog, memSummaries).also {
                if (printStdOut) {
                    sbfLogger.info { "[$target] Analyzed program \n$it\n" }
                }
                if (printDot) {
                    it.toDot(ArtifactManagerFactory().outputDir, onlyEntryPoint = true)
                }
            }
        } else {
            prog
        }

    val analyzedProg = maybeAnnotateAndPrint(optProgWithoutCPIs)

    if (hasSatisfies) {
        if (!analyzedProg.getCallGraphRootSingleOrFail().getBlocks().values.any { block ->
            block.getInstructions().any { it.isSatisfy() }}) {
            throw NoSatisfyAfterSlicerError(target)
        }
    }

    // 3.5 Consume "attached location" instructions in the program, and inline them as meta
    val progWithLocations = timeIt(target, "inlining attached locations") {
        inlineAttachedLocations(analyzedProg, memSummaries)
    }.letIf(Config.CallTraceDebugAdapterProtocol.get() == DebugAdapterProtocolMode.VARIABLES) { located ->
        // the passes may have left the debugger reading registers that no longer hold its variables
        located.transformSingleEntry { cfg ->
            cfg.clone(cfg.getName()).also { pruned ->
                val dropped = DebugRegisterProvenance.prune(pruned)
                sbfLogger.info { "[$target] dropped $dropped debugger variables whose register lost their value" }
            }
        }
    }


    // 4. Perform memory analysis to map each memory operation to a memory partitioning.
    val (analysisResults, progForTAC) = getMemoryAnalysisWithDebugAsserts(
        target,
        progWithLocations,
        memSummaries,
        sbfTypesFac,
        ptaFlagsFac,
        MemoryDomainOpts(useEqualityDomain = false),
        processor = null,
        maxNumPTAErrors = SolanaConfig.MaxSilencedPTAErrors.get()
    ).let { (memAnalysis, prog) ->
        // The use of `!==` (referential inequality) is on purpose: we reannotate the callgraph with types
        // only if `getMemoryAnalysisWithDebugAsserts` changed it.
        val annotated = if (prog !== progWithLocations) {
            maybeAnnotateAndPrint(prog)
        } else {
            prog
        }
        memAnalysis?.getResults() to annotated
    }

    if (SolanaConfig.PrintSbfToJson.get()) {
        ArtifactManagerFactory.enabledOrNull()?.let { artifacts ->
            val cfg = progForTAC.getCallGraphRootSingleOrFail()
            val outFilename = "${artifacts.outputDir}${File.separator}${cfg.getName()}.sbf.json"
            printToFile(outFilename, cfg.toJson())
        }
    }

    // 5. Convert to TAC
    val coreTAC = timeIt(target, "translation of CoreTACProgram") {
        sbfCFGsToTAC(progForTAC, memSummaries, analysisResults)
    }

    val mayBeUnrollLoops = if(Config.DestructiveOptimizationsMode.get().isTwoStageMode()){
        /**
         * When [config.isTwoStageMode] is set, DSA and loop unrolling is performed here so that
         * in the second round ([rules.TwoStageRound.SECOND_ROUND]) loops are already unrolled.
         *
         * Having no loops in the second round of two stage mode is beneficial, as more variables
         * can be fixed.
         */
        runDSAandUnrollLoops(coreTAC)
    } else {
        /**
         * DAS + loop unrolling is delayed in the pipeline and is part of [sbf.tac.levelZeroOptimizations]
         */
        coreTAC
    }

    return attachRangeToRule(rule, mayBeUnrollLoops, isSatisfiedRule)
}

/**
 * Run memory analysis and, optionally, process each instruction with [processor]
 */
private fun <TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> getMemoryAnalysis(
    target: String,
    program: SbfCallGraph,
    memSummaries: MemorySummaries,
    sbfTypesFac: ISbfTypeFactory<TNum, TOffset>,
    ptaFlagsFac: () -> TFlags,
    opts: MemoryDomainOpts,
    processor: InstructionListener<MemoryDomain<TNum, TOffset, TFlags>>?
): WholeProgramMemoryAnalysis<TNum, TOffset, TFlags>? = if (SolanaConfig.memorySplitter() == MemorySplitter.PTA) {

    val analysis = timeIt(target, "whole-program memory analysis") {
        val analysis = WholeProgramMemoryAnalysis(program, memSummaries, sbfTypesFac, ptaFlagsFac, opts, processor)
        try {
            analysis.inferAll()
        } catch (e: PointerAnalysisError) {
            when (e) { // These are the PTA errors for which we can run some analysis to help debugging them
                is UnknownStackPointerError,
                is UnknownPointerDerefError,
                is UnknownPointerStoreError,
                is UnknownGlobalDerefError,
                is UnknownStackContentError,
                is UnknownMemcpyLenError,
                is DerefOfAbsoluteAddressError,
                is StackCannotBeScalarizedAfterMemcpyError,
                is PointerStackEscapingError -> explainPTAError(e, program, memSummaries)
                else -> {}
            }
            // we throw again the exception for the user to see
            throw e
        }
        analysis
    }

    val blocksToDump = SolanaConfig.DumpPTAGraphsToDot.getOrNull()
    if (!blocksToDump.isNullOrEmpty()) {
        analysis.dumpPTAGraphsSelectively(ArtifactManagerFactory().outputDir, target) { b ->
            blocksToDump.contains(b.getLabel().toString())
        }
    }
    analysis
} else {
    null
}

/**
 * Same as [getMemoryAnalysis], but if the analysis fails (aka PTA errors) the function inserts failing assertions at
 * instruction that causes the PTA error via [insertDebugAsserts].
 *
 * Returns the analysis paired with the (possibly transformed) callgraph on which the analysis succeeded.
 */
private fun <TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> getMemoryAnalysisWithDebugAsserts(
    target: String,
    program: SbfCallGraph,
    memSummaries: MemorySummaries,
    sbfTypesFac: ISbfTypeFactory<TNum, TOffset>,
    ptaFlagsFac: () -> TFlags,
    opts: MemoryDomainOpts,
    processor: InstructionListener<MemoryDomain<TNum, TOffset, TFlags>>?,
    maxNumPTAErrors: Int
): Pair<WholeProgramMemoryAnalysis<TNum, TOffset, TFlags>?, SbfCallGraph> {
    if (SolanaConfig.memorySplitter() != MemorySplitter.PTA) {
        return null to program
    }
    require(maxNumPTAErrors >= 0) { "maxNumPTAErrors must be non-negative, got $maxNumPTAErrors" }

    // `maxNumPTAErrors` counts the errors we are willing to silence. The analysis itself runs at most one extra time.
    val totalRuns = 1 + maxNumPTAErrors
    var currentProgram = program
    for (run in 1..totalRuns) {
        val analysis = WholeProgramMemoryAnalysis(currentProgram, memSummaries, sbfTypesFac, ptaFlagsFac, opts, processor)
        val maybeError = timeIt(target, "whole-program memory analysis") {
            try {
                analysis.inferAll()
                null
            } catch (e: PointerAnalysisError) {
                e
            }
        }

        if (maybeError == null) {
            val blocksToDump = SolanaConfig.DumpPTAGraphsToDot.getOrNull()
            if (!blocksToDump.isNullOrEmpty()) {
                analysis.dumpPTAGraphsSelectively(ArtifactManagerFactory().outputDir, target) { b ->
                    blocksToDump.contains(b.getLabel().toString())
                }
            }
            return analysis to currentProgram
        }

        when (maybeError) {
            // These errors are associated with a stack field.
            // We need to extend insertDebugAsserts to support a stack field
            is UnknownStackContentError,
            is PointerStackEscapingError -> {
                explainPTAError(maybeError, currentProgram, memSummaries)
                throw maybeError
            }
            // All of these errors are associated with a register
            is UnknownStackPointerError,
            is UnknownPointerDerefError,
            is UnknownGlobalDerefError,
            is UnknownMemcpyLenError,
            is DerefOfAbsoluteAddressError,
            is StackCannotBeScalarizedAfterMemcpyError,
            is UnknownPointerStoreError -> {
                explainPTAError(maybeError, currentProgram, memSummaries)
                if (run == totalRuns) {
                    throw maybeError
                }
                val locInst = maybeError.devInfo.locInst
                val ptrExp = maybeError.devInfo.ptrExp
                if (locInst == null || ptrExp !is PtrExprErrReg) {
                    throw maybeError
                }
                currentProgram = insertDebugAsserts(currentProgram, locInst, ptrExp.reg)
            }
            else -> throw maybeError
        }
    }
    error("getMemoryAnalysisWithDebugAsserts: unreachable")
}

/**
 * Try to replace CPI calls (i.e., `invoke` or `invoke_signed calls`) with direct calls
 */
private fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, Flags: IPTANodeFlags<Flags>> lowerCPICalls(
    target: CfgName,
    p1: SbfCallGraph,
    inliningConfig: InlinerConfig,
    memSummaries: MemorySummaries,
    sbfTypesFac: ISbfTypeFactory<TNum, TOffset>,
    ptaFlagsFac: () -> Flags
): SbfCallGraph {
    if (!SolanaConfig.EnableCpiAnalysis.get()) {
        return p1
    }

    return timeIt(target, "lowering of CPI calls") {
        // Run an analysis to infer global variables by use
        val p2 = runGlobalInferenceAnalysis(p1, memSummaries)
        // Remove/replace some special intrinsics
        val p3 = runPostGlobalInferenceTransformations(p2, memSummaries)

        val invokes = getInvokes(p3)
        val processor = InvokeInstructionListener<TNum, TOffset, Flags>(
            cpisSubstitutionMap,
            invokes,
            p3.getGlobals()
        )

        val memDomOpts = MemoryDomainOpts(useEqualityDomain = true)
        val memAnalysis = getMemoryAnalysis(
            target,
            p3,
            memSummaries,
            sbfTypesFac,
            ptaFlagsFac,
            memDomOpts,
            processor = processor
        )

        if (memAnalysis == null) {
            sbfLogger.info {
                    "\tUnexpected problem during memory analysis. Skipped lowering of CPI calls\n" +
                    "[$target] Finished lowering of CPI calls."
            }
            return p1
        }

        val cpiCalls = processor.getCpis()
        substituteCpiCalls(memAnalysis, target, cpiCalls, inliningConfig)
    }
}

/**
 * If [isVacuityRule] is true then replace `CVT_sanity` to `CVT_satisfy`, else the call to `CVT_sanity` is removed.
 **/
fun removeSanityCalls(prog: SbfCallGraph, isVacuityRule: Boolean): SbfCallGraph {
    return prog.transformSingleEntry { cfg ->
        cfg.clone(cfg.getName()).let {
            removeSanityCalls(it, isVacuityRule)
            it
        }
    }
}

/**
 * Attaches the correct range to a Solana rule and updates its originating rule if applicable.
 *
 * This function determines the correct range for the given rule and applies necessary modifications.
 * If the rule is derived from a basic rule, it updates the parent rule's range accordingly.
 */
private fun attachRangeToRule(
    rule: EcosystemAgnosticRule,
    unoptimizedCodeTac: CoreTACProgram,
    isSatisfyRule: Boolean
): SolanaEncodedRule {
    return if (rule.ruleType is SpecType.Single.GeneratedFromBasicRule) {
        // If the rule has been generated from a basic rule, then we have to update the parent rule range.
        // It would be more elegant to generate the original rule with the correct range, but [getRuleRange] relies on
        // annotation commands that can be generated only after the static analysis.
        // In fact, those annotations need the value and pointer analysis to be executed to be able to infer at compile
        // time constants that represent the file name and the line number.
        val parentRule = rule.ruleType.getOriginatingRule() as EcosystemAgnosticRule
        // Since this rule has been generated, we need to first get the name of the parent rule, and resolve the range
        // based on that.
        val ruleRange = DebugInfoReader.findFunctionRangeInSourcesDir(parentRule.ruleIdentifier.displayName)
            ?: getRuleRange(unoptimizedCodeTac) // If debug information is not available, reads the range from CVT_rule_location
        val newBaseRule = parentRule.copy(range = ruleRange)
        val ruleType = (rule.ruleType as SpecType.Single.GeneratedFromBasicRule).copyWithOriginalRule(newBaseRule)
        SolanaEncodedRule(
            rule = rule.copy(ruleType = ruleType, isSatisfyRule = isSatisfyRule, range = ruleRange),
            code = unoptimizedCodeTac,
        )
    } else {
        val ruleRange: Range =
            DebugInfoReader.findFunctionRangeInSourcesDir(rule.ruleIdentifier.displayName)
                ?: getRuleRange(unoptimizedCodeTac) // If debug information is not available, reads the range from CVT_rule_location
        SolanaEncodedRule(
            rule = rule.copy(isSatisfyRule = isSatisfyRule, range = ruleRange),
            code = unoptimizedCodeTac,
        )
    }
}

/**
 * Returns the [Range] associated with [tacProgram].
 * Iterates over the commands, and if *any* command is a [RuleLocationAnnotation], returns the
 * location associated with such command.
 * If there are no [RuleLocationAnnotation] or the location does not exist in the uploaded files, returns
 * [Range.Empty].
 * If there are multiple [RuleLocationAnnotation], selects non-deterministically one to read the
 * location from. If in the rules `CVT_rule_location` is called exactly once as the first instruction, this never
 * happens.
 */
private fun getRuleRange(tacProgram: CoreTACProgram): Range {
    val rangeFromAnnotation = tacProgram.parallelLtacStream()
        .mapNotNull { it.maybeAnnotation(RULE_LOCATION) }
        .findAny()
        .orElse(null)
        ?.toRange()
    return if (rangeFromAnnotation != null) {
        val fileInSourcesDir = File(Config.prependSourcesDir(rangeFromAnnotation.file))
        if (fileInSourcesDir.exists()) {
            rangeFromAnnotation
        } else {
            sbfLogger.warn { "file '$fileInSourcesDir' does not exist: jump to source information for rule will not be available" }
            Range.Empty()
        }
    } else {
        Range.Empty()
    }
}

/**
 * Add default summaries for some known external functions.
 * These default summaries are only used if no summary is already found in any of the environment files.
 */
private fun addDefaultSummaries(memSummaries: MemorySummaries) {
    CVTFunction.addSummaries(memSummaries)
    SolanaFunction.addSummaries(memSummaries)
    CompilerRtFunction.addSummaries(memSummaries)
    AbortFunctions.addSummaries(memSummaries)
}

/**
 * Read PTA summaries and inlining files
 */
private fun readEnvironmentFiles(): Pair<MemorySummaries, InlinerConfig> {
    val summariesFilename = SolanaConfig.SummariesFilePath.get()
    val inliningFilename = SolanaConfig.InlineFilePath.get()
    val memSummaries = MemorySummaries.readSpecFile(summariesFilename)
    val inliningConfig = SummaryAwareInlinerConfig(InlinerConfigFromFile.readSpecFile(inliningFilename), memSummaries)
    return Pair(memSummaries, inliningConfig)
}

/**
 * Return the vacuous program:
 *
 * ```
 * assume(false)
 * assert(false)
 * ```
 */
private fun vacuousProgram(root: String, globals: GlobalVariables, comment: String): SbfCallGraph {
    val cfg = MutableSbfCFG(root)
    val b = cfg.getOrInsertBlock(cfg.freshLabel())
    cfg.setEntry(b)
    cfg.setExit(b)
    val rx = Value.Reg(SbfRegister.R3)
    val ry = Value.Reg(SbfRegister.R4)
    b.add(SbfInstruction.Bin(BinOp.MOV, rx, Value.Imm(0UL), is64 = true))
    b.add(SbfInstruction.Bin(BinOp.MOV, ry, Value.Imm(1UL), is64 = true))
    val falseC = Condition(CondOp.GT, rx, ry)
    b.add(SbfInstruction.Assume(falseC))
    b.add(SbfInstruction.Assert(falseC, MetaData(SbfMeta.COMMENT to comment)))
    b.add(SbfInstruction.Exit())
    return MutableSbfCallGraph(mutableListOf(cfg), setOf(cfg.getName()), globals)
}

/**
 * The main output of this function is a CFG in dot format where instructions that may flow data to the error location
 * are highlighted with different colors.
 * **Caveat**: the data-dependency analysis used to color instructions do not reason about non-stack memory.
 */
private fun explainPTAError(e: PointerAnalysisError, prog: SbfCallGraph, memSummaries: MemorySummaries) {
    if (!SolanaConfig.PrintDevMsg.get()) {
        return
    }
    val errLocInst = e.devInfo.locInst
    val errReg = e.devInfo.ptrExp
    if (errLocInst == null || errReg == null) {
        return
    }
    val cfg = prog.getCallGraphRootSingleOrFail()
    val dda = DataDependencyAnalysis(errLocInst, errReg, cfg, prog.getGlobals(), memSummaries)
    val colorMap = dda.deps.associateWith { "Cyan" }.merge(dda.sources.associateWith { "Red" }) { _, c1, c2 ->
        if (c1 != null && c2 == null) {
            c1
        } else if (c1 == null && c2 != null) {
            c2
        } else {
            "Orange"
        }
    }
    val outFilename = "${ArtifactManagerFactory().outputDir}${File.separator}${cfg.getName()}.pta_error.dot"
    printToFile(outFilename, cfg.toDot(colorMap = colorMap))
}

