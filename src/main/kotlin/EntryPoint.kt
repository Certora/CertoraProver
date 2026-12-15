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

@file:Suppress("MissingPackageDeclaration") // `main` is in default package

import annotations.PollutesGlobalState
import awshelpers.sqs.sqsSendErrorTracker
import bridge.CertoraConf
import bridge.NamedContractIdentifier
import certora.CVTVersion
import cli.Ecosystem
import config.*
import config.Config.BytecodeFiles
import config.Config.CustomBuildScript
import config.Config.SpecFile
import config.Config.getSourcesSubdirInInternal
import config.component.EventConfig
import dependencyinjection.setupDependencyInjection
import diagnostics.JavaFlightRecorder
import dwarf.DebugInfoReader
import event.CacheEvent
import event.CvtEvent
import event.RunMetadata
import evm.ECRECOVER_PRECOMPILED_ADDRESS
import evm.IDENTITY_PRECOMPILED_ADDRESS
import evm.SHA256_PRECOMPILED_ADDRESS
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import log.*
import move.SuiVerificationFlow
import org.apache.commons.cli.UnrecognizedOptionException
import os.dumpSystemConfig
import parallel.coroutines.establishMainCoroutineScope
import report.*
import rules.*
import sbf.SolanaVerificationFlow
import scene.*
import scene.source.*
import smt.BackendStrategyEnum
import smt.CoverageInfoEnum
import smt.PrettifyCEXEnum
import smt.UseLIAEnum
import spec.converters.EVMMoveSemantics
import spec.cvlast.*
import spec.cvlast.typedescriptors.theSemantics
import spec.rules.EcosystemAgnosticRule
import statistics.RunIDFactory
import statistics.SDCollectorFactory
import statistics.startResourceUsageCollector
import utils.*
import utils.ArtifactFileUtils.getRelativeFileName
import vc.data.CoreTACProgram
import verifier.*
import wasm.WasmVerificationFlow
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.Paths
import java.util.*
import java.util.concurrent.ExecutionException
import kotlin.collections.listOf
import kotlin.collections.toList
import kotlin.io.path.Path
import kotlin.io.path.isDirectory
import kotlin.sequences.toSet
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

private val logger = Logger(LoggerTypes.COMMON)

@PollutesGlobalState
fun main(args: Array<String>) {
    /** do this first. Also make sure that [TimeSinceStart.epoch] is initialized */
    val startOfProcess = TimeSinceStart()
    /**
     * Set the "vtable" for the move used expected by [spec.cvlast.typedescriptors.EVMTypeDescriptor]. We do this
     * here because the implementation of [EVMMoveSemantics] use the full TACSymbol/TACCmd type definitions available
     * in *this* module, not the stubs available in Shared (which does *not* have access to the TACSymbol stuff)
     */
    theSemantics = EVMMoveSemantics

    var finalResult = FinalResult.NONE

    // Some helpful debug prints
    val path = System.getProperty("user.dir")
    logger.info { "Working in $path" }
    val envpath = System.getenv("PATH")
    logger.info { "System PATH: $envpath" }
    val libpath = System.getProperty("java.library.path")
    logger.info { "Java lib path: $libpath" }

    CommandLineParser.registerConfigurations()
    Config.MainJarRun.set(true)

    // Initialization of "Ping" printer and a monitor thread for long running graphviz (dot) processes
    val timePing = TimePing(Config.PingFrequency.get().seconds, startTime = startOfProcess)
    var timeChecker: TimePing? = null

    val longProcessKiller = LongProcessKiller()
    longProcessKiller.start()
    val startTime = System.currentTimeMillis()
    try {
        CommandLineParser.setExecNameAndDirectory()
        ConfigType.WithArtifacts.set(
            if (Config.AvoidAnyOutput.get()) { // xxx avoid-any-output is obsolete and should be removed and lead to significant simplifications. will be done separately
                ArtifactManagerFactory.WithArtifactMode.WithoutArtifacts
            } else {
                ArtifactManagerFactory.WithArtifactMode.WithArtifacts
            }
        )
        CommandLineParser.processArgsAndConfig(args)
        // setup configs based on some of the above read options, that are "configurators" of more than one config
        autoConfig()

        // dump args for convenience (we won't dump bad args here, because we first must update the config to have
        // artifacts such as this one)
        dumpArgs(args)

        startResourceUsageCollector()
        JavaFlightRecorder.start()

        // Only after everything is configured can we read the metadata file that is necessary to
        // construct a CVT Event
        val metadataFileName = Config.prependInternalDir(CERTORA_METADATA_FILE_PATH)
        val metadataFile = File(metadataFileName).takeIf(File::isFile)

        // Allow top-level coroutines to start after this point
        establishMainCoroutineScope(exitTimeout = Config.ShutdownTimeout.get().seconds) { mainCoroutineScope ->
            // Start the CVTAlertsReporter
            CVTAlertReporter().init()
            initCVTSystemEventsReporter()

            if (EventConfig.EnableEventReporting.get() && metadataFile != null) {
                reportCacheDirStats(isStart = true)
                val metadata = metadataFile.readText().let(RunMetadata::deserializeFromJson)
                CvtEvent.CvtStartEvent(metadata).emit(CVTSystemEventsReporter)
            }

            // initialize writer for Results.txt
            OutPrinter.init()
            // writes cvt_version.json - helps debug a run to know which version (expressed as a git hash) a run was done against.
            dumpVersionFile()
            // initialize dependency injection
            setupDependencyInjection()
            // a compile of a dump must number its names as the warm compile server does
            if (Config.TacEntryPoint.getOrNull() == ReportTypes.POSTDSA_RULE) {
                drawOneTimeNamesEarly()
            }
            // Write system info to the log
            dumpSystemConfig()
            // start tracking CVT's run time for the stats (statsdata.json).
            RunIDFactory.runId().reportRunStart()
            // start the Ping-er thread
            timePing.start()

            // define and start the global timeout checker thread
            timeChecker = Config.actualGlobalTimeout().takeIf { it > 0 }?.let { to ->
                TimePing(10.seconds, false, to.seconds)
            }?.also {
                val thisThread = Thread.currentThread()
                it.setUncaughtExceptionHandler { _, e ->
                    if (e is TimeCheckException) {
                        Logger.always("Global timeout reached, hard stopping everything", respectQuiet = false)

                        OutPrinter.dumpThreads("timeout.soft.threads.txt")

                        CVTAlertReporter.reportAlert(
                            CVTAlertType.OUT_OF_RESOURCES,
                            CVTAlertSeverity.ERROR,
                            null,
                            "Reached global timeout. Hard stopping. If you have tried to verify multiple rules" +
                                " and the Prover did not finish the computation for some of them, we suggest to run the " +
                                "Prover for the individual unfinished rules separately.",
                            null,
                            CheckedUrl.TIMEOUT_PREVENTION,
                        )
                        finalResult = FinalResult.ERROR

                        Logger.always("Interrupting main thread", respectQuiet = false)
                        thisThread.interrupt()

                        Logger.always("Canceling background tasks", respectQuiet = false)
                        mainCoroutineScope.cancel()

                        // we have exactly one minute to cleanly exit, otherwise we are hard killing
                        Timer(true).schedule(object : TimerTask() {
                            override fun run() {
                                Logger.always("Did not clean up cleanly, hard stopping", respectQuiet = false)
                                OutPrinter.dumpThreads("timeout.hard.threads.txt")
                                exitProcess(1)
                            }
                        }, 60L * 1000)
                    } else {
                        throw e
                    }
                }
            }
            timeChecker?.start()

            // check to see if CVT gets a contract file directly, and stores in a variable
            val fileName = ConfigType.MainFileName.getOrNull()

            // if the environment has a CERTORA dir, will print some messages.
            // TODO: This should be changed to check if we're not in cloud, cloud may have $CERTORA defined too?
            if (Config.isRunningInLocalEnv()) {
                Logger.always(
                    "Reports in ${ArtifactManagerFactory().mainReportsDir.absolutePath}",
                    respectQuiet = true
                )
            }

            // a hook (currently unused) that allows to run any build script from within the JAR
            runBuildScript()

            // grab the main certoraRun artifacts that are used in 99.999% of runs: .certora_build.json, .certora_verify.json
            // and the metadata file (for debuggability)
            val buildFileName = Config.prependInternalDir(CERTORA_BUILD_FILE_PATH)
            val verificationFileName = Config.prependInternalDir(CERTORA_VERIFY_FILE_PATH)

            val cvtStopEventBuilder = CvtEvent.CvtStopEvent.Builder()

            Config.warnIfSetupPhaseFlagsEnabled()
            Config.warnIfDeprecatedHashingSchemeSet()
            Config.validateResourceFiles()

            // Log the SMT solver versions in the environment
            logSmtSolvers()

            /* Different flows and how we choose:
            1. Bytecode mode takes precedence over existence of Certora script files
            2. Certora scripts if exist are used if no bytecode was given
            3. If no cache, then if there's no provided file, take files generated by certora scripts, if available
            4. If there's a file provided:
                4.1. Check TAC
                4.2. Check if providing a spec file
                4.3. Otherwise, treat solidity file / hex file with the asserts that it may contain
            */
            when {
                fileName == null && BytecodeFiles.getOrNull() != null &&
                    SpecFile.getOrNull() != null -> handleBytecodeFlow(BytecodeFiles.get(), SpecFile.get())

                fileName == null && Config.MoveModulePath.getOrNull() != null -> handleSuiFlow()

                fileName == null && isCertoraScriptFlow(buildFileName, verificationFileName) -> {
                    val cfgFileNames = getFilesInSourcesDir()
                    val ruleCheckResults = handleCertoraScriptFlow(
                        buildFileName,
                        verificationFileName,
                        metadataFileName,
                        cfgFileNames
                    )
                    cvtStopEventBuilder.addRuleCheckResultsStatsOf(ruleCheckResults)
                    if (ruleCheckResults.anyDiagnosticErrors()) {
                        finalResult = FinalResult.DIAGNOSTIC_ERROR
                    }
                }

                fileName != null -> when {
                    ArtifactFileUtils.isTAC(fileName) -> handleTACFlow(fileName)
                    ArtifactFileUtils.isSolana(fileName) -> {
                        val ruleCheckResults = handleSolanaFlow(fileName)
                        if (ruleCheckResults.anyDiagnosticErrors()) {
                            finalResult = FinalResult.DIAGNOSTIC_ERROR
                        }
                    }
                    ArtifactFileUtils.isWasm(fileName) -> {
                        val ruleCheckResults = handleSorobanFlow(fileName)
                        if (ruleCheckResults.anyDiagnosticErrors()) {
                            finalResult = FinalResult.DIAGNOSTIC_ERROR
                        }
                    }
                    SpecFile.getOrNull() != null -> handleCVLFlow(fileName, SpecFile.get())
                    else -> throw IllegalArgumentException("Unknown file type for $fileName")
                }

                else -> {
                    if (BytecodeFiles.getOrNull() != null && BytecodeFiles.get().isNotEmpty()) {
                        Logger.alwaysError("In bytecode mode, must specify a spec file with ${SpecFile.name}")
                    } else {
                        Logger.alwaysError("Must provide a file to work on, or to make sure $buildFileName and $verificationFileName exist (relative from working directory ${path})")
                    }
                    finalResult = FinalResult.ERROR
                }
            }

            // a dump run that gets here did not exit on a first dump, so it must have dumped something
            if (Config.dumpsPostDSA && TACVerifier.postDsaDumps.get() == 0) {
                Logger.alwaysError(
                    if (Config.DumpFirstPostDSA.get()) {
                        "dump: no rule reached its dump — nothing was dumped"
                    } else {
                        "dump: no rule matched -${Config.DumpPostDSARulesMatching.name} " +
                            "\"${Config.DumpPostDSARulesMatching.get()}\" — nothing was dumped"
                    }
                )
                finalResult = FinalResult.ERROR
            }

            if (finalResult != FinalResult.ERROR && finalResult != FinalResult.DIAGNOSTIC_ERROR) {
                finalResult = FinalResult.SUCCESS
            }
            reportCacheDirStats(isStart = false)
            val stopTime = System.currentTimeMillis()
            val runDuration = stopTime - startTime
            cvtStopEventBuilder.toEvent(runDuration)
                .emit(CVTSystemEventsReporter)
        }
    } catch (t: UnrecognizedOptionException) {
        Logger.alwaysError("Failed to parse arguments to underlying Prover process: \"${t.option}\"", t)
        finalResult = FinalResult.ERROR
    } catch (_: TimeCheckException) {
        finalResult = FinalResult.ERROR
    } catch (t: CertoraException) {
        t.message?.let { Logger.regression { it } } // allow to check regression on cvt-killing exceptions
        CVTAlertReporter.reportAlert(CVTAlertType.GENERAL, CVTAlertSeverity.ERROR, null, t.msg, null, throwable = t)
        finalResult = FinalResult.ERROR
    } catch (t: ExceptionInInitializerError) {
        t.message?.let { Logger.regression { it } } // allow to check regression on cvt-killing exceptions
        Logger.alwaysError("Encountered exception ${t.message} while running: ${args.joinToString(" ")}", t)
        Logger.alwaysError("Originally from ${t.exception.message} at\n${t.exception.stackTraceToString()}")
        finalResult = FinalResult.ERROR
    } catch (t: ExecutionException) {
        t.message?.let { Logger.regression { it } } // allow to check regression on cvt-killing exceptions
        val cause = t.cause
        // certora exceptions are user-meaningful, thus reported via the alert mechanism.
        if (cause is CertoraException) {
            CVTAlertReporter.reportAlert(CVTAlertType.GENERAL, CVTAlertSeverity.ERROR, null, cause.msg, null)
        }
        Logger.alwaysError("Encountered exception ${t.message} while running: ${args.joinToString(" ")}", t)
        finalResult = FinalResult.ERROR
    } catch (t: Exception) {
        t.message?.let { Logger.regression { it } } // allow to check regression on cvt-killing exceptions
        Logger.alwaysError("Encountered exception ${t.message} while running: ${args.joinToString(" ")}", t)
        val isEarlyCrash = TimeSinceStart().d.inWholeSeconds <= 10
        CVTAlertReporter.reportAlert(CVTAlertType.GENERAL, CVTAlertSeverity.ERROR, null,
            "An internal Prover error occurred, please ${
                if (isEarlyCrash) {
                    "double-check the provided configuration or command-line arguments"
                } else {
                    "contact support"
                }
            }, and see low-level crash details below:",
            t.message ?: "N/A"
        )
        finalResult = FinalResult.ERROR
    } finally {
        // Interrupt all thread pools
        longProcessKiller.interruptThread()
        timePing.interruptThread()
        timeChecker?.interruptThread()
        CVTAlertReporter().close()
        DebugInfoReader.close()
        // always output stats, even if erroneous
        RunIDFactory.runId().reportRunEnd()
        // collect run id for stats
        SDCollectorFactory.collector().collectRunId()
        // to file - as defined in config
        SDCollectorFactory.collector().toFile()

        val treeView = TreeViewReporter.instance
        if (treeView != null) {
            // a dump run reports every rule vacuously instead of solving it, so its sanity verdicts are placeholders:
            // they must not turn a run that wrote its dumps into a failure
            val dumpedOnly = Config.dumpsPostDSA && TACVerifier.postDsaDumps.get() > 0
            if (!treeView.onCloseSanityCheck() && !dumpedOnly) {
                finalResult = FinalResult.FAIL
            }
            treeView.close()
        }

        // if we defined a non-default prefix, we still want a copy in the default, because automatic systems use it
        if (Config.OutputJSONStatsDataFilePrefix.get() != Config.OutputJSONStatsDataFilePrefix.default) {
            SDCollectorFactory.collector().toFile(Config.getDefaultJSONStatsDataOutputFile())
        }
        //log statistics about individual splits of rules
        val splitStatsFile = "${ArtifactManagerFactory().mainReportsDir}${File.separator}splitStatsdata.json"
        SDCollectorFactory.splitStatsCollector().toFile(splitStatsFile)

        if (!DevMode.isDevMode()) {
            sqsSendErrorTracker.logErrorsSummary()
        }
    }
    try {
        // from this point forward, must no longer update stats and alerts, they are written already

        // more prints suitable for local mode only. In cloud it shouldn't show up
        if (Config.isRunningInLocalEnv()) {
            Logger.always(
                "Reports in file://${ArtifactManagerFactory().mainReportsDir.absolutePath}",
                respectQuiet = true
            )
            Logger.always("Final report in ${HTMLReporter.getHTMLReportFileURI() ?: "N/A"}", respectQuiet = true)
        }

        // Open the final HTML report in browser if in local run and the option wasn't disabled.
        if (!HTMLReporter.isDisabledPopup() && Config.isRunningInLocalEnv()) {
            HTMLReporter.open()
        }

        Notifications.showNotification(
            "Certora Prover completed",
            if (HTMLReporter.isDisabledPopup()) {
                "Click to open report in browser"
            } else {
                "If no browser pop-up, refer to console"
            },
            finalResult
        )
    } catch (t: Exception) {
        // If Logger.always throws an exception, we enter into an infinite loop...
        // also want to make sure we finish the tasks
        System.err.println("Error when finalizing: $t")
        t.printStackTrace()
    }

    exitProcess(finalResult.getExitCode())
}

/**
 * dumps the args used by the java process. This allows:
 * 1. a local run will run from the same directory run before: emv-.../inputs/run.sh
 * 2. a remote run will omit the -buildDirectory and run from the inputs/ folder of zip output
 */
private fun dumpArgs(args: Array<String>) {
    logger.info { "Running with arguments: ${args.joinToString(" ")}" }
    val runFile = "rerun.sh"
    ArtifactManagerFactory().registerArtifact(runFile, StaticArtifactLocation.Input) { name ->
        val file = ArtifactFileUtils.getWriterForFile(name, true)
        try {
            file.use {
                it.append("java -jar \$CERTORA/emv.jar ${args.joinToString(" ")}")
            }
        } catch (_: IOException) {
            logger.error { "Failed to dump run.sh file for repro" }
        }
    }
}


fun reportCacheDirStats(isStart: Boolean) {
    Paths.get(Config.CacheDirName.get()).also {
        if (!it.isDirectory()) {
            CacheEvent.NumCacheFiles(0, isStart).emit(CVTSystemEventsReporter)
            CacheEvent.CacheDirSize(0, isStart).emit(CVTSystemEventsReporter)
        } else {
            CacheEvent.NumCacheFiles(ArtifactFileUtils.numFiles(it), isStart).emit(CVTSystemEventsReporter)
            CacheEvent.CacheDirSize(ArtifactFileUtils.dirSize(it), isStart).emit(CVTSystemEventsReporter)
        }
    }
}

private val prettyPrinterJson = Json { prettyPrint = true }

/**
 * Create cvt_version.json
 */
private fun dumpVersionFile() {
    if (Config.AvoidAnyOutput.get()) {
        return
    }

    val cvtVersion = CVTVersion.getCurrentCVTVersion()
    if (cvtVersion == null) {
        logger.warn { "Failed to obtain CVT version, not dumping version information." }
        return
    }

    val cvtVersionFileName = "cvt_version.json"

    // allows to save in multiple locations
    fun dumpInLocation(loc: ArtifactLocation) {
        val dumpedAlready = ArtifactManagerFactory().getRegisteredArtifactPathOrNull(cvtVersionFileName)
        if (dumpedAlready != null) { // artifact already saved
            // copy
            ArtifactManagerFactory().copyArtifact(loc, cvtVersionFileName)
            return
        }

        ArtifactManagerFactory().registerArtifact(cvtVersionFileName, loc) { name ->
            val file = ArtifactFileUtils.getWriterForFile(name, true)
            try {
                file.use {
                    it.append(prettyPrinterJson.encodeToString(CVTVersion.serializer(), cvtVersion))
                }
            } catch (_: IOException) {
                logger.error { "Failed to dump CVT version to file" }
            }
        }
    }

    dumpInLocation(StaticArtifactLocation.Input)
    dumpInLocation(StaticArtifactLocation.Reports)
}

/**
 * Returns true if CVT's input should be taken from the certoraRun generated files
 */
fun isCertoraScriptFlow(buildFileName: String, verificationFileName: String): Boolean =
    File(buildFileName).exists() && File(verificationFileName).exists()

/**
 * Starting point for CVT to process certoraRun generated files
 */
suspend fun handleCertoraScriptFlow(
    buildFileName: String, verificationFileName: String, metadataFileName: String,
    cfgFileNames: Set<String>
): List<RuleCheckResult> {
    val contractSource = CertoraBuilderContractSource(CertoraConf.loadBuildConf(Path(buildFileName)))
    val verificationConf = CertoraConf.loadVerificationConf(Path(verificationFileName))
    val specSource = CertoraBuilderSpecSource(verificationConf)

    CertoraConf.copyInputs(buildFileName, verificationFileName, cfgFileNames, metadataFileName)
    return IntegrativeChecker.run(specSource, contractSource)
}

suspend fun handleBytecodeFlow(bytecodeFiles: Set<String>, specFilename: String) {
    val contractSource = MultiBytecodeSource(bytecodeFiles.toList())
    val specSource = CVLSpecSource(specFilename, NamedContractIdentifier(contractSource.mainContract))
    IntegrativeChecker.run(specSource, contractSource)
}

suspend fun handleTACFlow(fileName: String) {
    if (Config.DumpOrReload.getOrNull() == DumpOrReloadEnum.RELOAD) {
        reloadDumpPoint(fileName)
    }
    // Create a fake rule for the whole program although the program can have more than one assertion.
    // since `satisfy` is not a TAC statement, we handle it as an assert rule
    val rule = EcosystemAgnosticRule(ruleIdentifier = RuleIdentifier.freshIdentifier(fileName), ruleType = SpecType.Single.FromUser.SpecFile)

    when (val reportType = Config.TacEntryPoint.get()) {
        ReportTypes.PRESOLVER_RULE -> TACVerifier.verifyPresolver(SceneFactory.EMPTY_SCENE, fileName, rule)
        ReportTypes.POSTDSA_RULE -> TACVerifier.verifyPostDSA(SceneFactory.EMPTY_SCENE, fileName, rule)
        ReportTypes.GENERIC_FLOW -> {
            backupFiles()
            val parsedTACCode = runInterruptible {
                CoreTACProgram.fromStream(FileInputStream(fileName), ArtifactFileUtils.getBasenameOnly(fileName))
            }
            val encodedRule = object : EncodedRule<EcosystemAgnosticRule>{
                override val rule: EcosystemAgnosticRule
                    get() = rule
                override val code: CoreTACProgram
                    get() = parsedTACCode
            }
            RawTACVerificationFlow(encodedRule).use {
                it.solve()
            }
        }

        ReportTypes.PRESIMPLIFIED_RULE -> TACVerifier.verify(SceneFactory.EMPTY_SCENE, fileName, rule)
        else -> {
            logger.error("Report type \"$reportType\" is not supported as a tac entry point.")
            /* do nothing / just return to CLI */
        }
    }
}

suspend fun handleSorobanFlow(fileName: String): List<RuleCheckResult.Leaf> {
    backupFiles()
    return WasmVerificationFlow(fileName).use {
        it.solve()
    }
}

suspend fun handleSuiFlow() {
    backupFiles()
    // And back up the binary modules and optional package summaries
    CertoraConf.backupFiles(
        File(Config.MoveModulePath.get()).walk().filter { it.isFile }.map { it.toString() }.toSet()
    )
    Config.SuiPackageSummaryPath.getOrNull()?.let {
        CertoraConf.backupFiles(
            File(it).walk().filter { it.isFile }.map { it.toString() }.toSet()
        )
    }

    SuiVerificationFlow().use {
        it.solve()
    }
}

/**
 * Copies the `inputs` directory the contents of the `.certora_sources` directory. This is required for the JTS feature
 * to work.
 */
private fun backupFiles() {
    val filesInSourceDir = getFilesInSourcesDir()
    CertoraConf.backupFiles(filesInSourceDir)
}

suspend fun handleSolanaFlow(fileName: String): List<RuleCheckResult.Leaf> {
    backupFiles()
    return SolanaVerificationFlow( fileName).use {
        it.solve()
    }
}

fun getContractFile(fileName: String): IContractSource =
    if (ArtifactFileUtils.isSol(fileName)) SolidityContractSource(fileName) else BytecodeContractSource(fileName)

fun getSources(contractFilename: String, specFilename: String) =
    Pair(getContractFile(contractFilename), CVLSpecSource(specFilename, mainContractFromFilename(contractFilename)))

suspend fun handleCVLFlow(contractFilename: String, specFilename: String) {
    val (contractSource, specSource) = getSources(contractFilename, specFilename)
    // consider doing a quick check on cvls before, then build scene, then re-fetch cvl? (e.g. bytecode case)
    IntegrativeChecker.run(specSource, contractSource)
}

fun runBuildScript() {
    // DEPRECATED: the -customBuildScript hook is no longer executed. The option is retained so
    // existing configurations that set it do not error; setting it only emits a warning.
    if (CustomBuildScript.get().isNotBlank()) {
        CVTAlertReporter.reportAlert(
            CVTAlertType.GENERAL,
            CVTAlertSeverity.WARNING,
            jumpToDefinition = null,
            "The -customBuildScript option is deprecated and is no longer executed; it will be " +
                "removed in a future version.",
            hint = "Perform any build or preprocessing steps before invoking the tool.",
        )
    }
}

fun getFilesInSourcesDir(): Set<String> {
    return File(getSourcesSubdirInInternal()).walk().filter {
        it.isFile
    }.map {
        getRelativeFileName(it.toString(), SOURCES_SUBDIR)
    }.toSet()
}

/**
 * Sets some configs when -ciMode is true
 */
@PollutesGlobalState
private fun autoconfCiMode() {
    Config.GraphDrawLimit.set(0)
    Config.IsGenerateGraphs.set(false)
    Config.ShouldDeleteSMTFiles.set(true)
    Config.DisablePopup.set(true)
    Config.LowFootprint.set(true)
    Config.PatienceSeconds.set(0)
    Config.IsGenerateDotFiles.set(false)
    Config.QuietMode.set(true)
    Config.ShutdownTimeout.set(0)
    Config.JFR.set(false)
}

/**
 * Class-initializes the objects that draw fresh names from [Allocator] the first time they are used: the precompiled
 * contracts' models (`sha256` builds its hashing code, `ecrecover` its temporaries; 47 names). Used first partway
 * through a program, they would shift every later name of that program, but only in the process's first program --
 * so a warm compile server, which compiles many, numbered them differently from a cold compile. Drawn before any
 * program, by the server and by a process that compiles a [ReportTypes.POSTDSA_RULE] dump, a dump is numbered the same
 * in both. No other run draws them early.
 */
internal fun drawOneTimeNamesEarly() {
    listOf(ECRECOVER_PRECOMPILED_ADDRESS, SHA256_PRECOMPILED_ADDRESS, IDENTITY_PRECOMPILED_ADDRESS)
        .forEach { PrecompiledContractCode.getPrecompiledImplemented(it) }
}

/**
 * Set config when the default is not appropriate.
 */
@PollutesGlobalState
internal fun autoConfig() {
    setActiveFlow()
    if (Config.IsCIMode.get()) {
        autoconfCiMode()
    }

    if (Config.HashingBoundDetectionMode.get()) {
        Config.CoverageInfoMode.set(CoverageInfoEnum.ADVANCED) //this is used to disable optimisations
        Config.Smt.NumOfUnsatCores.set(0) //this effectively disables the unsat core enumeration itself
        Config.PreciseHashingLengthBound.set(0)
        Config.OptimisticUnboundedHashing.set(false)
        Config.prettifyCEX.set(PrettifyCEXEnum.JOINT) //used to minimise values of the hashing bounds
        Config.EnableSplitting.setIfUnset(false) //disable splitting so that we consider all paths while looking for suitable hashing bounds
        Config.Smt.BackendStrategy.set(BackendStrategyEnum.SINGLE_RACE)
        //We don't want to use Constraint Choosers during the CEX prettification, and LIA solvers must stay out of a
        //single race against bit-vector solvers, see [solverPortfolioConflict]
        Config.Smt.UseLIA.set(if (Config.Smt.UseBV.get()) { UseLIAEnum.NONE } else { UseLIAEnum.UNSAT_ONLY })
        Config.PrettifyCEXSmallBarriers.set(true) //We expect the hashing bound to be relatively small and hence use small barriers
        Config.PostProcessCEXSingleCheckTimeout.setIfUnset(100)
        Config.PostProcessCEXTimeoutSeconds.setIfUnset(600)
    }

    if(Config.BoundedModelChecking.getOrNull() != null && Config.RequireInvariantsPreRuleSemantics.get()){
        // In BMC mode, we are _not_ using the global require invariant semantics
        Config.RequireInvariantsPreRuleSemantics.set(false)
    }

    if (Config.ActiveEcosystem.getOrNull() == Ecosystem.SUI) {
        @OptIn(Config.DestructiveOptimizationsOption::class)
        Config.DestructiveOptimizationsMode.setIfUnset(DestructiveOptimizationsModeEnum.TWOSTAGE)
    }

    // the settings above can reconfigure the solver portfolio, which the command line parser checked before that
    CommandLineParser.checkLegalSolverPortfolio()
}

/** Set the verification flow that is being used for the current verification task. */
@PollutesGlobalState
private fun setActiveFlow() {
    ConfigType.MainFileName.getOrNull().let { fileName ->
        if (fileName != null) {
            when {
                ArtifactFileUtils.isTAC(fileName) && Config.ActiveEcosystem.getOrNull() == null ->
                    // We set it only if this is not set, otherwise we use what was provided with the command line option.
                    Config.ActiveEcosystem.set(Ecosystem.EVM)

                ArtifactFileUtils.isSolana(fileName) -> Config.ActiveEcosystem.set(Ecosystem.SOLANA)
                ArtifactFileUtils.isWasm(fileName) -> Config.ActiveEcosystem.set(Ecosystem.SOROBAN)
                SpecFile.getOrNull() != null -> Config.ActiveEcosystem.set(Ecosystem.EVM)
                else -> Config.ActiveEcosystem.set(Ecosystem.EVM)
            }
        } else if (Config.MoveModulePath.getOrNull() != null) {
            Config.ActiveEcosystem.set(Ecosystem.SUI)
        } else {
            Config.ActiveEcosystem.set(Ecosystem.EVM)
        }
    }
}

/**
 * some config flags that are typically used during the setup phase are expensive,
 * and we typically want to disable them in production.
 * this function warns the user if any of these flags are set.
 *
 * NOTE: this function expects [report.CVTAlertReporter] to have been initialized.
 */
private fun Config.warnIfSetupPhaseFlagsEnabled() {
    val enabledSetupFlags = listOf(
        VerifyCache,
        VerifyTACDumps,
        TestMode,
        CheckRuleDigest,
    ).filter { boolFlag -> boolFlag.getOrNull() == true }

    if (enabledSetupFlags.isNotEmpty()) {
        val names = enabledSetupFlags.joinToString(separator = ", ") { flag -> flag.option.realOpt() }

        CVTAlertReporter.reportAlert(
            CVTAlertType.GENERAL,
            CVTAlertSeverity.WARNING,
            jumpToDefinition = null,
            "The following flags have been enabled: $names. These flags may negatively affect performance",
            hint = "These flags are typically only used during the project setup phase. " +
                "Consider disabling these flags in production, or when running performance-intensive rules."
        )
    }
}

/**
 * `smt_hashingScheme` used to select between several hashing axiomatizations. There is only one scheme now
 * (plain injectivity), so the option is accepted -- so that existing configurations don't error -- but ignored.
 *
 * NOTE: this function expects [report.CVTAlertReporter] to have been initialized.
 */
private fun Config.warnIfDeprecatedHashingSchemeSet() {
    val scheme = Config.Smt.HashingScheme.getOrNull() ?: return

    CVTAlertReporter.reportAlert(
        CVTAlertType.GENERAL,
        CVTAlertSeverity.WARNING,
        jumpToDefinition = null,
        "The ${Config.Smt.HashingScheme.option.realOpt()} option is deprecated and ignored (given: \"$scheme\"); " +
            "hashing is always modeled by the plain-injectivity scheme. The option will be removed in a " +
            "future version.",
        hint = "Remove ${Config.Smt.HashingScheme.option.realOpt()} from your configuration.",
    )
}

/**
 * Validate that every configured resource file (see [Config.ResourceFiles]) is a benign text file.
 * Resource files are read by label by various checkers and should never be executables, archives or
 * scripts, so we reject them early (before verification) with a [CertoraException]. Only resources
 * that resolve to an existing file are type-checked here; their presence is enforced by the
 * consumers that read them.
 *
 * NOTE: this function expects [report.CVTAlertReporter] to have been initialized.
 */
private fun Config.validateResourceFiles() {
    val resources = ResourceFiles.getOrNull() ?: return
    for (entry in resources) {
        val path = entry.substringAfter(':').trim()
        if (path.isEmpty()) {
            continue
        }
        val file = File(ArtifactFileUtils.wrapPathWith(path, getSourcesSubdirInInternal()))
        if (!file.isFile) {
            continue
        }
        ResourceFileValidation.disallowedResourceReason(file)?.let { reason ->
            val msg = "Resource file \"$path\" is not allowed because $reason. " +
                "Resource files must be non-executable text files."
            CVTAlertReporter.reportAlert(
                CVTAlertType.GENERAL,
                CVTAlertSeverity.ERROR,
                jumpToDefinition = null,
                message = msg,
                hint = null
            )
            throw CertoraException(CertoraErrorType.BAD_CONFIG, msg)
        }
    }
}
