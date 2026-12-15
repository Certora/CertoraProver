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

import annotations.PollutesGlobalState
import config.CommandLineParser
import config.Config
import config.ConfigScope
import config.ConfigType
import datastructures.stdcollections.*
import sbf.analysis.WholeProgramMemoryAnalysis
import sbf.analysis.runGlobalInferenceAnalysis
import sbf.callgraph.CVTFunction
import sbf.callgraph.MutableSbfCallGraph
import org.junit.jupiter.api.Assertions
import sbf.cfg.BinOp
import sbf.cfg.CondOp
import sbf.cfg.SbfCFG
import sbf.cfg.resolveGetSysvarCalls
import sbf.tac.DEBUG_INLINED_FUNC_START
import sbf.tac.DEBUG_UNREACHABLE_CODE
import sbf.tac.sbfCFGsToTAC
import sbf.testing.SbfTestDSL
import kotlinx.coroutines.runBlocking
import vc.data.TACCmd
import report.DummyLiveStatsReporter
import sbf.callgraph.AnchorFunctions
import sbf.callgraph.CompilerRtFunction
import sbf.callgraph.SolanaFunction
import sbf.disassembler.*
import sbf.domains.*
import scene.SceneFactory
import scene.source.DegenerateContractSource
import smt.SmtDumpEnum
import spec.cvlast.CVLScope
import spec.cvlast.RuleIdentifier
import spec.rules.AssertRule
import vc.data.CoreTACProgram
import verifier.TACVerifier
import verifier.Verifier

@OptIn(PollutesGlobalState::class)
fun maybeEnableReportGeneration() {
    CommandLineParser.setExecNameAndDirectory()
    ConfigType.WithArtifacts.set(log.ArtifactManagerFactory.WithArtifactMode.WithArtifacts)
    Config.Smt.DumpAll.set(SmtDumpEnum.TOFILE)
    Config.ShouldDeleteSMTFiles.set(false)
}

fun dumpTAC(program: CoreTACProgram): String {
    val sb = StringBuilder()
    program.code.forEachEntry { (id, commands) ->
        sb.append("Block $id:\n")
        commands.forEach { command ->
            sb.append("\t${command}\n")
        }
    }
    sb.append("Graph\n")
    program.blockgraph.forEachEntry { (u, vs) ->
        sb.append("$u -> ${vs.joinToString(" ")}\n")
    }
    return sb.toString()
}

object DefaultElfFileView: IElfFileView {
    override fun isLittleEndian() = true
    override fun sbpfVersion() = SbpfVersion.SBF
    override fun useDynamicFrames() = false
    override fun isGlobalVariable(address: ElfAddress) = false
    override fun isReadOnlyGlobalVariable(address: ElfAddress) = false
    override fun getAsConstantString(
        address: ElfAddress,
        size: Long
    ) = ""

    override fun getAsConstantNum(
        address: ElfAddress,
        size: Long
    ): Long? = null
}

fun toTAC (cfg: SbfCFG,
           summaryFileContents: List<String> = listOf(),
           globals: GlobalVariables = GlobalVariables(DefaultElfFileView),
           extraSummaries: Map<String, MemorySummary> = mapOf(),
): CoreTACProgram {
    val prog = MutableSbfCallGraph(mutableListOf(cfg), setOf(cfg.getName()), globals)
    val memSummaries = MemorySummaries.readSpecFile(summaryFileContents, "unknown")
    CVTFunction.addSummaries(memSummaries)
    SolanaFunction.addSummaries(memSummaries)
    CompilerRtFunction.addSummaries(memSummaries)
    AnchorFunctions.addSummaries(memSummaries)
    extraSummaries.forEach { (name, summary) -> memSummaries.addSummary(name, summary) }
    val sbfTypesFac = ConstantSetSbfTypeFactory(SolanaConfig.ScalarMaxVals.get().toULong())
    val flagsFac = { BasicPTANodeFlags() }
    val memResults = if (SolanaConfig.MemorySplitter.get() == MemorySplitter.PTA) {
        val memAnalysis = WholeProgramMemoryAnalysis(
            prog,
            memSummaries,
            sbfTypesFac,
            flagsFac,
            MemoryDomainOpts(useEqualityDomain = false),
            processor = null
        )
        memAnalysis.inferAll()
        memAnalysis.getResults()
    } else {
        null
    }
    return sbfCFGsToTAC(prog, memSummaries, memResults)
}

fun toTACWithGlobalInference(prog: MutableSbfCallGraph, memSummaries: MemorySummaries): CoreTACProgram =
    ConfigScope(SolanaConfig.AggressiveGlobalDetection, true).use {
        val newCallgraph = runGlobalInferenceAnalysis(prog, memSummaries)
        val newGlobals = newCallgraph.getGlobals()
        val newCfg = newCallgraph.getCallGraphRootSingleOrFail().clone(prog.getCallGraphRootSingleOrFail().getName())
        resolveGetSysvarCalls(newCfg, newGlobals, memSummaries)
        println("$newCfg")
        val tacProg = toTAC(newCfg, globals = newGlobals)
        println(dumpTAC(tacProg))
        tacProg
    }

fun verify(program: CoreTACProgram, report: Boolean = false): Boolean {
    if (report) {
        maybeEnableReportGeneration()
    }
    val scene = SceneFactory.getScene(DegenerateContractSource("dummyScene"))
    val vRes = runBlocking { TACVerifier.verify(scene, program, DummyLiveStatsReporter) }
    val joinedRes = Verifier.JoinedResult(vRes)
    if (report) {
        // Fake rule to allow report generation
        val reportRule = CVLScope.AstScope.extendIn(CVLScope.Item::RuleScopeItem) { scope ->
            AssertRule(RuleIdentifier.freshIdentifier(program.name), false, program.name, scope)
        }
        joinedRes.reportOutput(reportRule)
    }
    return joinedRes.finalResult.isSuccess()
}

/**
 * Block 3 is CFG-reachable, but `assume(r2 == 1)` after `r2 = 0` makes its points-to pre-state bottom.
 * The splitter records nothing for the syscall, and encoding must mark that call unreachable.
 *
 * [stackOffset] is the byte distance of the sysvar buffer below `r10`.
 */
fun encodePointsToBottomSyscall(syscall: String, stackOffset: Int): CoreTACProgram {
    val cfg = SbfTestDSL.makeCFG("entrypoint") {
        bb(0) {
            r2 = 0
            br(CondOp.EQ(r2, 1), 1, 2)
        }
        bb(1) {
            assume(CondOp.EQ(r2, 1))
            goto(3)
        }
        bb(2) {
            assert(CondOp.EQ(r2, 0))
            exit()
        }
        bb(3) {
            r1 = r10
            BinOp.SUB(r1, stackOffset)
            syscall()
            exit()
        }
    }
    println("$cfg")
    val tacProg = toTAC(cfg)
    println(dumpTAC(tacProg))
    return tacProg
}

/** [syscall] is unreachable TAC: the debug annotation names it, and the inlined summary is absent. */
fun assertSyscallEncodedAsUnreachable(tacProg: CoreTACProgram, syscall: String) {
    val cmds = tacProg.code.values.flatten()
    val unreachableCalls = cmds.mapNotNull { it.maybeAnnotation(DEBUG_UNREACHABLE_CODE) }
    Assertions.assertTrue(
        unreachableCalls.any { syscall in it },
        "expected $syscall to be unreachable TAC, annotations were $unreachableCalls"
    )
    Assertions.assertTrue(cmds.mapNotNull { it.maybeAnnotation(DEBUG_INLINED_FUNC_START) }.none { syscall in it })
    Assertions.assertTrue(cmds.any { it is TACCmd.Simple.AssumeCmd && it.msg == "unreachable" })
    Assertions.assertEquals(true, verify(tacProg))
}
