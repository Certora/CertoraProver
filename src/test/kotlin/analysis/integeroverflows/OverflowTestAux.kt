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

package analysis.integeroverflows

import analysis.opt.overflow.OverflowPatternRewriter.Companion.OverflowMetaData
import analysis.opt.overflow.OverflowPatternRewriter.Companion.overflowMeta
import analysis.opt.overflow.RecipeType
import annotation.SolidityVersion
import config.Config
import config.ConfigScope
import datastructures.stdcollections.*
import infra.CVLFlow
import infra.CertoraBuild.Companion.EVMCompiler
import infra.CertoraBuild.Companion.solcOptimize
import infra.CertoraBuild.Companion.viaIR
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import report.DummyLiveStatsReporter
import rules.CompiledRule
import solver.SolverResult
import utils.*
import utils.Color.Companion.black
import utils.Color.Companion.blueBg
import vc.data.CoreTACProgram
import vc.data.TACExpr
import verifier.TACVerifier
import verifier.Verifier

object OverflowTestAux {

    private val solcVersions = listOf(
        SolidityVersion.V8_2, SolidityVersion.V8_9, SolidityVersion.V8_11,
        SolidityVersion.V8_13, SolidityVersion.V8_16, SolidityVersion.V8_19,
        SolidityVersion.V8_27
    ).map { EVMCompiler.Solidity(it.compilerName()) }

    val vyperVersions = listOf(
        // Earlier version of vyper don't support types other than int128 and uint256.
        //"vyper0.3.4", vyper is so slow we're going to skip this one.
        "vyper0.3.10",
    ).map { EVMCompiler.Vyper(it) }

    /** our tool crashes on solc8.2 with IR. is there a ticket? */
    private val noIRsupport = listOf(SolidityVersion.V8_2).map { it.compilerName() }

    private fun viaIrOptions(compiler: EVMCompiler) =
        if (compiler.isVyper || compiler.cmd in noIRsupport) {
            setOf(false)
        } else {
            setOf(false, true)
        }

    private inline fun CoreTACProgram.countE(p: (TACExpr) -> Boolean) =
        analysisCache.graph.commands.flatMap { it.cmd.subExprs() }.count(p)

    fun isMathintOutOfRangeCVLText(expr: String, signed: Boolean, width: Int) =
        if (signed) {
            "$expr > ${SignUtilities.maxSignedValueOfBitwidth(width)} || " +
                "$expr < ${SignUtilities.minSignedValueOfBitwidth(width)}"
        } else {
            "$expr > ${SignUtilities.maxUnsignedValueOfBitwidth(width)} || $expr < 0"
        }

    fun runContractAndSpec(
        contract: String,
        spec: String,
        compiler: EVMCompiler,
        withOptimize: Boolean,
        withViaIR: Boolean,
    ): Verifier.JoinedResult {
//        println(contract)
//        println()
//        println(spec)
//        println()
        val flow = CVLFlow()
        val pqAndS = flow.getProverQueryWithScene(
            contract = contract,
            cvlText = spec,
            compiler = compiler,
            buildConf = {
                solcOptimize(withOptimize)
                viaIR(withViaIR)
            }
        )
        pqAndS.errorOrNull()?.let {
            error(it.toString())
        }
        val (scene, tacs) = flow.transformResultsToTACs(pqAndS)
        val tac = tacs.find { it.tac.name == "test" }
            ?: error("failed to find tac named test, got: ${tacs.map { it.tac.name }}")

        val optimizedTac = CompiledRule.optimize(scene.toIdentifiers(), tac.tac)
        return runBlocking {
            Verifier.JoinedResult(TACVerifier.verify(scene.toIdentifiers(), optimizedTac, DummyLiveStatsReporter))
        }
    }

    /**
     * Like [runContractAndSpec] but verifies EVERY rule in [spec] against a SINGLE build of [contract],
     * returning rule-name -> result. Lets callers avoid recompiling an identical contract once per rule
     * (e.g. the `@withrevert` variant is a spec-only change, so both rules share one build).
     */
    fun runSceneMultiRule(
        contract: String,
        spec: String,
        compiler: EVMCompiler,
        withOptimize: Boolean,
        withViaIR: Boolean,
        /** optional per-rule SMT solver timeout (seconds), keyed by rule name; lets intractable
         *  (expected-timeout) rules use a short cap while tractable rules keep a safe one. null (the
         *  default) leaves SolverTimeout at the ambient/default value -- for tractable tests that must
         *  prove every rule and never want a cap. */
        solverTimeoutFor: ((String) -> Int)? = null,
    ): Map<String, Verifier.JoinedResult> {
        val flow = CVLFlow()
        val pqAndS = flow.getProverQueryWithScene(
            contract = contract,
            cvlText = spec,
            compiler = compiler,
            buildConf = {
                solcOptimize(withOptimize)
                viaIR(withViaIR)
            }
        )
        pqAndS.errorOrNull()?.let {
            error(it.toString())
        }
        val (scene, tacs) = flow.transformResultsToTACs(pqAndS)
        return tacs.associate { t ->
            val optimizedTac = CompiledRule.optimize(scene.toIdentifiers(), t.tac)
            val verify = {
                runBlocking {
                    Verifier.JoinedResult(TACVerifier.verify(scene.toIdentifiers(), optimizedTac, DummyLiveStatsReporter))
                }
            }
            val cap = solverTimeoutFor?.invoke(t.tac.name)
            t.tac.name to if (cap != null) {
                ConfigScope(Config.SolverTimeout, cap).use { verify() }
            } else {
                verify()
            }
        }
    }

    private fun binRuleName(signed: Boolean, width: Int, withRevert: Boolean) =
        "r_${if (signed) "int" else "uint"}${width}_${if (withRevert) "wr" else "nr"}"

    /** One multi-function contract per (compiler, optimize, viaIR) carrying every (signed, width)
     *  variant of `x <op> y`, plus a no-revert and a @withrevert rule per variant. */
    private fun binaryMultiFn(
        compiler: EVMCompiler, op: String, sigWidths: List<Pair<Boolean, Int>>,
    ): Pair<String, String> {
        fun ty(s: Boolean, w: Int) = (if (s) "int" else "uint") + w
        fun fn(s: Boolean, w: Int) = "testFunc_" + ty(s, w)
        val funcs = sigWidths.map { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            if (compiler.isVyper) {
                "@external\ndef $f(x: $t, y: $t) -> $t:\n    return x $op y"
            } else {
                "    function $f($t x, $t y) external returns ($t) {\n        return x $op y;\n    }"
            }
        }
        val contract = if (compiler.isVyper) {
            funcs.joinToString("\n\n")
        } else {
            "contract test {\n" + funcs.joinToString("\n") + "\n}"
        }
        val spec = sigWidths.joinToString("\n\n") { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            val nr = "rule ${binRuleName(s, w, false)}(env e, $t x, $t y) {\n" +
                "    assert $f(e, x, y) == assert_$t(x $op y);\n}"
            val wr = "rule ${binRuleName(s, w, true)}(env e, $t x, $t y) {\n" +
                "    require e.msg.value == 0;\n" +
                "    mathint mathintRes = x $op y;\n" +
                "    $t contractRes = $f@withrevert(e, x, y);\n" +
                "    if (lastReverted) {\n" +
                "        assert ${isMathintOutOfRangeCVLText("mathintRes", s, w)};\n" +
                "    } else {\n" +
                "        assert contractRes == assert_$t(mathintRes);\n" +
                "    }\n}"
            "$nr\n\n$wr"
        }
        return contract to spec
    }

    /**
     * Build-once-verify-many for a tractable binary overflow op (`x <op> y`, e.g. add/sub which are
     * LINEAR): one solc/vyper build per (compiler, optimize, viaIR) instead of one per config (~Nx fewer
     * builds). Every (signed, width, withRevert) is a rule that must prove UNSAT under the DEFAULT solver
     * (no split=false/NIA-only, which is only for nonlinear multiply; no SolverTimeout cap, since there is
     * nothing intractable to bound). [structuralCheck] asserts the op's overflow rewrite on each rule.
     */
    fun binaryOverflowCollapsed(
        op: String,
        widths: List<Int>,
        structuralCheck: (TestConfig, Pair<CoreTACProgram, String>) -> Unit,
    ) {
        val sigWidths = listOf(false, true).flatMap { s -> widths.map { w -> s to w } }
        val keys = configSequence(*widths.toIntArray())
            .map { Triple(it.compiler, it.optimize, it.viaIR) }.distinct().toList()
        keys.forEach { (compiler, optimize, viaIR) ->
            val (contract, spec) = binaryMultiFn(compiler, op, sigWidths)
            val results = runSceneMultiRule(contract, spec, compiler, optimize, viaIR)
            sigWidths.forEach { (s, w) ->
                listOf(false, true).forEach { wr ->
                    val cfg = TestConfig(compiler, s, optimize, viaIR, wr, w)
                    val res = results.getValue(binRuleName(s, w, wr))
                    val tag = "$op $compiler s=$s w=$w opt=$optimize viaIR=$viaIR wr=$wr"
                    structuralCheck(cfg, res.simpleSimpleSSATAC to tag)
                    assertEquals(SolverResult.UNSAT, res.finalResult, tag)
                }
            }
        }
    }


    data class TestConfig(
        val compiler: EVMCompiler,
        val signed: Boolean,
        val optimize: Boolean,
        val viaIR: Boolean,
        val withRevert: Boolean,
        val width: Int
    ) {
        val baseType = ite(signed, "int", "uint")
        val type = "$baseType$width"
        val isVyper = compiler.isVyper

        fun test(
            specAndContract: Pair<String, String>,
            checkFinalTac: (Pair<CoreTACProgram, String>) -> Unit,
            msg: String = this.toString(),
        ) {
//            println("Start : $msg".blueBg.black)
            val (spec, contract) = specAndContract
            val verifierResult = runContractAndSpec(
                contract = contract,
                spec = spec,
                compiler = compiler,
                withOptimize = optimize,
                withViaIR = viaIR,
            )
            checkFinalTac(verifierResult.simpleSimpleSSATAC to msg)
            assertEquals(SolverResult.UNSAT, verifierResult.finalResult, msg)
//            println("End : $msg".blueBg.black)
        }

        private fun toMeta(recipeType: RecipeType) = OverflowMetaData(recipeType, width, signed)
        val binMulMeta get() = toMeta(RecipeType.BinaryMul)
        val additionMeta get() = toMeta(RecipeType.Add)
        val subtractionMeta get() = toMeta(RecipeType.Sub)
    }


    fun TestConfig.simpleBinarySpecAndContract(op: String): Pair<String, String> {
        val contract = when {
            isVyper ->
                """
                    |@external
                    |def testFunc(x: $type, y: $type) -> ${type}:
                    |   return x $op y
                """

            else ->
                """
                    |contract test {
                    |   function testFunc($type x, $type y) external returns ($type) {
                    |       return x $op y;
                    |   }
                    |}
                    """
        }.trimMargin()

        val spec =
            if (!withRevert) {
                """
                    |rule test(env e, $type x, $type y) {
                    |   assert testFunc(e, x, y) == assert_$type(x $op y);
                    |}
                    """
            } else {
                """
                    |rule test(env e, $type x, $type y) {
                    |   require e.msg.value == 0;
                    |   mathint mathintRes = x $op y;
                    |   $type contractRes = testFunc@withrevert(e, x, y);
                    |   if (lastReverted) {
                    |      assert ${isMathintOutOfRangeCVLText("mathintRes", signed, width)};
                    |   } else {
                    |      assert contractRes == assert_$type(mathintRes);
                    |   }
                    |}
                """
            }.trimMargin()

        return spec to contract
    }


    fun checkMul(
        progAndMsg: Pair<CoreTACProgram, String>,
        vararg expectedRewrites: OverflowMetaData,
        expectedDivs: Int? = 0,
    ) {
        val (c, msg) = progAndMsg
        // #8636 drops an overflow rewrite overlapping an earlier one, which can leave its division
        // behind; pass expectedDivs=null to skip the count where the leftover is config-dependent.
        if (expectedDivs != null) {
            assertEquals(
                expectedDivs,
                c.countE { it is TACExpr.BinOp.Div || it is TACExpr.BinOp.SDiv },
                "remaining divs : $msg"
            )
        }
        assertEquals(
            0,
            c.countE { it is TACExpr.BinOp.ShiftRightLogical || it is TACExpr.BinOp.ShiftRightArithmetical },
            "remaining shifts : $msg"
        )
        checkRewrites(progAndMsg, *expectedRewrites)
    }

    fun checkAdd(progAndMsg: Pair<CoreTACProgram, String>, vararg expectedRewrites: OverflowMetaData) {
        val (c, msg) = progAndMsg
        assertEquals(
            0,
            c.countE { it is TACExpr.Vec.Add },
            "remaining adds : $msg"
        )
        checkRewrites(progAndMsg, *expectedRewrites)
    }

    fun checkSub(progAndMsg: Pair<CoreTACProgram, String>, vararg expectedRewrites: OverflowMetaData) {
        val (c, msg) = progAndMsg
        assertEquals(
            0,
            c.countE { it is TACExpr.BinOp.Sub },
            "remaining subs : $msg"
        )
        checkRewrites(progAndMsg, *expectedRewrites)
    }


    private fun checkRewrites(progAndMsg: Pair<CoreTACProgram, String>, vararg expectedRewrites: OverflowMetaData) {
        val (c, msg) = progAndMsg
        val actual = c.analysisCache.graph.commands.mapNotNull { it.cmd.meta[overflowMeta] }.toList()
        val expected = expectedRewrites.toList()
        // the groupBy is to account for multiplicity in rewrites.
        assertEquals(
            expected.groupBy { it }.mapValues { it.value.size },
            actual.groupBy { it }.mapValues { it.value.size },
            "different rewrites : $msg"
        )
    }

    fun configSequence(vararg widths: Int) = sequence {
        for (compiler in solcVersions + vyperVersions) {
            for (signed in setOf(false, true)) {
                for (optimize in setOf(false, true)) {
                    for (viaIR in viaIrOptions(compiler)) {
                        for (withRevert in setOf(false, true)) {
                            for (width in widths) {
                                yield(TestConfig(compiler, signed, optimize, viaIR, withRevert, width))
                            }
                        }
                    }
                }
            }
        }
    }

}
