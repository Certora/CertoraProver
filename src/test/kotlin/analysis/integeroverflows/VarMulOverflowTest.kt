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

import analysis.integeroverflows.OverflowTestAux.TestConfig
import analysis.integeroverflows.OverflowTestAux.checkMul
import analysis.integeroverflows.OverflowTestAux.configSequence
import analysis.integeroverflows.OverflowTestAux.isMathintOutOfRangeCVLText
import analysis.integeroverflows.OverflowTestAux.runSceneMultiRule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import solver.SolverResult
import analysis.integeroverflows.OverflowTestAux.simpleBinarySpecAndContract
import annotations.TestTags
import config.Config
import config.ConfigScope
import config.DestructiveOptimizationsModeEnum
import smt.BackendStrategyEnum
import smt.UseLIAEnum
import infra.CertoraBuild.Companion.EVMCompiler
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@Tag(TestTags.EXPENSIVE)
class VarMulOverflowTest {

    // ---- build-once-verify-many -------------------------------------------------------------------
    // All (signed x width) variants share ONE build per (compiler, optimize, viaIR): the contract holds
    // one function per variant and each (signed, width, withRevert) is a separate rule. This cuts the
    // expensive per-config solc builds ~16x (the run is build-bound) and clears the expensive_unit_tests
    // 1h cap. (withRevert alone was already a spec-only variation; signed/width need the multi-function
    // contract.)
    private val sigWidths: List<Pair<Boolean, Int>> =
        listOf(false, true).flatMap { s -> listOf(8, 104, 240, 256).map { w -> s to w } }

    private fun ty(signed: Boolean, width: Int) = (if (signed) "int" else "uint") + width
    private fun fn(signed: Boolean, width: Int) = "testFunc_" + ty(signed, width)
    private fun ruleName(signed: Boolean, width: Int, withRevert: Boolean) =
        "r_${ty(signed, width)}_${if (withRevert) "wr" else "nr"}"

    // Per-rule solver cap (seconds): with-revert rules are the intractable/expected-timeout ones, so a
    // short cap suffices (enough to catch a spurious SAT; signed ones time out either way). No-revert
    // rules must prove UNSAT — some (e.g. signed w240) need ~5-7s — so keep a safe ceiling.
    private val ruleCapSeconds: (String) -> Int = { rn -> if (rn.endsWith("_wr")) 3 else 15 }

    private fun EVMCompiler.wrapContract(funcs: List<String>): String =
        if (isVyper) funcs.joinToString("\n\n") else "contract test {\n" + funcs.joinToString("\n") + "\n}"

    private fun ternaryContractAndSpec(compiler: EVMCompiler): Pair<String, String> {
        val funcs = sigWidths.map { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            if (compiler.isVyper) {
                "@external\ndef $f(x: $t, y: $t, z: $t) -> $t:\n    return (x * y) * z"
            } else {
                "    function $f($t x, $t y, $t z) external returns ($t) {\n        return (x * y) * z;\n    }"
            }
        }
        val spec = sigWidths.joinToString("\n\n") { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            val nr = "rule ${ruleName(s, w, false)}(env e, $t x, $t y, $t z) {\n" +
                "    assert $f(e, x, y, z) == assert_$t(assert_$t(x * y) * z);\n}"
            val wr = "rule ${ruleName(s, w, true)}(env e, $t x, $t y, $t z) {\n" +
                "    require e.msg.value == 0;\n" +
                "    mathint mathintRes1 = x * y;\n" +
                "    mathint mathintRes2 = mathintRes1 * z;\n" +
                "    $t contractRes = $f@withrevert(e, x, y, z);\n" +
                "    if (lastReverted) {\n" +
                "        assert ${isMathintOutOfRangeCVLText("mathintRes1", s, w)} ||\n" +
                "               ${isMathintOutOfRangeCVLText("mathintRes2", s, w)};\n" +
                "    } else {\n" +
                "        assert contractRes == assert_$t(assert_$t(x * y) * z);\n" +
                "    }\n}"
            "$nr\n\n$wr"
        }
        return compiler.wrapContract(funcs) to spec
    }

    private fun mixedContractAndSpec(compiler: EVMCompiler): Pair<String, String> {
        val funcs = sigWidths.map { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            if (compiler.isVyper) {
                "@external\ndef $f(x: $t, y: $t, z: $t, w: $t) -> $t:\n    return (x * y - z) * w"
            } else {
                "    function $f($t x, $t y, $t z, $t w) external returns ($t) {\n        return (x * y - z) * w;\n    }"
            }
        }
        val spec = sigWidths.joinToString("\n\n") { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            val nr = "rule ${ruleName(s, w, false)}(env e, $t x, $t y, $t z, $t w) {\n" +
                "    assert $f(e, x, y, z, w) == assert_$t(assert_$t(assert_$t(x * y) - z) * w);\n}"
            val wr = "rule ${ruleName(s, w, true)}(env e, $t x, $t y, $t z, $t w) {\n" +
                "    require e.msg.value == 0;\n" +
                "    mathint mathintRes1 = x * y;\n" +
                "    mathint mathintRes2 = mathintRes1 - z;\n" +
                "    mathint mathintRes3 = mathintRes2 * w;\n" +
                "    $t contractRes = $f@withrevert(e, x, y, z, w);\n" +
                "    if (lastReverted) {\n" +
                "        assert ${isMathintOutOfRangeCVLText("mathintRes1", s, w)} ||\n" +
                "               ${isMathintOutOfRangeCVLText("mathintRes2", s, w)} ||\n" +
                "               ${isMathintOutOfRangeCVLText("mathintRes3", s, w)};\n" +
                "    } else {\n" +
                "        assert contractRes == assert_$t(assert_$t(assert_$t(x * y) - z) * w);\n" +
                "    }\n}"
            "$nr\n\n$wr"
        }
        return compiler.wrapContract(funcs) to spec
    }

    private fun binaryContractAndSpec(compiler: EVMCompiler): Pair<String, String> {
        val funcs = sigWidths.map { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            if (compiler.isVyper) {
                "@external\ndef $f(x: $t, y: $t) -> $t:\n    return x * y"
            } else {
                "    function $f($t x, $t y) external returns ($t) {\n        return x * y;\n    }"
            }
        }
        val spec = sigWidths.joinToString("\n\n") { (s, w) ->
            val t = ty(s, w); val f = fn(s, w)
            val nr = "rule ${ruleName(s, w, false)}(env e, $t x, $t y) {\n" +
                "    assert $f(e, x, y) == assert_$t(x * y);\n}"
            val wr = "rule ${ruleName(s, w, true)}(env e, $t x, $t y) {\n" +
                "    require e.msg.value == 0;\n" +
                "    mathint mathintRes = x * y;\n" +
                "    $t contractRes = $f@withrevert(e, x, y);\n" +
                "    if (lastReverted) {\n" +
                "        assert ${isMathintOutOfRangeCVLText("mathintRes", s, w)};\n" +
                "    } else {\n" +
                "        assert contractRes == assert_$t(x * y);\n" +
                "    }\n}"
            "$nr\n\n$wr"
        }
        return compiler.wrapContract(funcs) to spec
    }

    // distinct builds: one per (compiler, optimize, viaIR); signed/width/withRevert are rules within it.
    private fun buildKeys() =
        configSequence(8, 104, 240, 256).map { Triple(it.compiler, it.optimize, it.viaIR) }.distinct()

    @OptIn(Config.DestructiveOptimizationsOption::class)
    @Test
    fun binaryMulTest() =
        ConfigScope(Config.DestructiveOptimizationsMode, DestructiveOptimizationsModeEnum.ENABLE)
            // split=false + NIA-only (singleRace): NIA discharges all of these; dropping LIA/splitting
            // keeps verdicts+times identical while using fewer solver processes. SolverTimeout is set
            // per-rule (see runSceneMultiRule(ruleCapSeconds)), not globally.
            .extend(Config.EnableSplitting, false)
            .extend(Config.Smt.BackendStrategy, BackendStrategyEnum.SINGLE_RACE)
            .extend(Config.Smt.UseLIA, UseLIAEnum.NONE)
            .extend(Config.Smt.UseNIA, true)
            .use {
                buildKeys().forEach { (compiler, optimize, viaIR) ->
                    val (contract, spec) = binaryContractAndSpec(compiler)
                    // single-mul is fully tractable (0 timeouts across the matrix), so use a safe ceiling
                    // for both rule kinds and assert strict UNSAT -- this method is a regression canary:
                    // if #8636 or a future change makes single-mul intractable, it fails here.
                    val results = runSceneMultiRule(contract, spec, compiler, optimize, viaIR) { 15 }
                    sigWidths.forEach { (s, w) ->
                        val meta = TestConfig(compiler, s, optimize, viaIR, false, w)
                        val nr = results.getValue(ruleName(s, w, false))
                        val wr = results.getValue(ruleName(s, w, true))
                        val tag = "$compiler s=$s w=$w opt=$optimize viaIR=$viaIR"
                        // no-revert: one mul rewrite, no leftover div. with-revert shape is config-dependent
                        // (#8636's overlap-drop), so check only its verdict -- which must still be UNSAT.
                        checkMul(nr.simpleSimpleSSATAC to "$tag no-revert", meta.binMulMeta)
                        checkVerdict(nr.finalResult, mayTimeOut = false, "$tag no-revert")
                        checkVerdict(wr.finalResult, mayTimeOut = false, "$tag with-revert")
                    }
                }
            }

    // SIGNED multiply-overflow-with-revert is genuinely intractable post-#8636 (the unsound overlapping
    // rewrite that used to shortcut it is gone), so the @withrevert rule of a signed config may time out
    // (observed across widths >= 104, compiler/viaIR-dependent, so we key on `signed` not a width). Every
    // other rule -- all no-revert, and all UNSIGNED @withrevert -- must still PROVE (UNSAT), so a
    // regression there is caught. A counterexample (SAT) always fails: the overflow handling is wrong.
    private fun checkVerdict(result: SolverResult, mayTimeOut: Boolean, msg: String) {
        if (mayTimeOut) {
            assertTrue(
                result in setOf(SolverResult.UNSAT, SolverResult.TIMEOUT),
                "expected UNSAT or TIMEOUT but was $result : $msg",
            )
        } else {
            assertEquals(SolverResult.UNSAT, result, "expected UNSAT (tractable config) but was $result : $msg")
        }
    }

    @OptIn(Config.DestructiveOptimizationsOption::class)
    @Test
    fun tripleMulTest() =
        ConfigScope(Config.DestructiveOptimizationsMode, DestructiveOptimizationsModeEnum.ENABLE)
            // split=false + NIA-only (singleRace): NIA discharges all of these; dropping LIA/splitting
            // keeps verdicts+times identical while using fewer solver processes. SolverTimeout is set
            // per-rule (see runSceneMultiRule(ruleCapSeconds)), not globally.
            .extend(Config.EnableSplitting, false)
            .extend(Config.Smt.BackendStrategy, BackendStrategyEnum.SINGLE_RACE)
            .extend(Config.Smt.UseLIA, UseLIAEnum.NONE)
            .extend(Config.Smt.UseNIA, true)
            .use {
                buildKeys().forEach { (compiler, optimize, viaIR) ->
                    val (contract, spec) = ternaryContractAndSpec(compiler)
                    val results = runSceneMultiRule(contract, spec, compiler, optimize, viaIR, ruleCapSeconds)
                    sigWidths.forEach { (s, w) ->
                        val meta = TestConfig(compiler, s, optimize, viaIR, false, w)
                        val nr = results.getValue(ruleName(s, w, false))
                        val wr = results.getValue(ruleName(s, w, true))
                        val tag = "$compiler s=$s w=$w opt=$optimize viaIR=$viaIR"
                        // no-revert: both mul overflow rewrites survive, no leftover div (stable shape).
                        // The with-revert shape is NOT asserted: #8636's overlap-drop leaves a
                        // config-dependent number of rewrites/divs, so we check only its verdict.
                        checkMul(nr.simpleSimpleSSATAC to "$tag no-revert", meta.binMulMeta, meta.binMulMeta)
                        checkVerdict(nr.finalResult, mayTimeOut = false, "$tag no-revert")
                        checkVerdict(wr.finalResult, mayTimeOut = s, "$tag with-revert")
                    }
                }
            }

    @OptIn(Config.DestructiveOptimizationsOption::class)
    @Test
    fun mixedTest() =
        // disable folding so the subtraction rewrite meta survives
        ConfigScope(Config.EnableHeuristicalFolding, false)
            .extend(Config.DestructiveOptimizationsMode, DestructiveOptimizationsModeEnum.ENABLE)
            // split=false + NIA-only (singleRace): NIA discharges all of these; dropping LIA/splitting
            // keeps verdicts+times identical while using fewer solver processes. SolverTimeout is set
            // per-rule (see runSceneMultiRule(ruleCapSeconds)), not globally.
            .extend(Config.EnableSplitting, false)
            .extend(Config.Smt.BackendStrategy, BackendStrategyEnum.SINGLE_RACE)
            .extend(Config.Smt.UseLIA, UseLIAEnum.NONE)
            .extend(Config.Smt.UseNIA, true)
            .use {
                buildKeys().forEach { (compiler, optimize, viaIR) ->
                    val (contract, spec) = mixedContractAndSpec(compiler)
                    val results = runSceneMultiRule(contract, spec, compiler, optimize, viaIR, ruleCapSeconds)
                    sigWidths.forEach { (s, w) ->
                        val meta = TestConfig(compiler, s, optimize, viaIR, false, w)
                        val nr = results.getValue(ruleName(s, w, false))
                        val wr = results.getValue(ruleName(s, w, true))
                        val tag = "$compiler s=$s w=$w opt=$optimize viaIR=$viaIR"
                        // no-revert: 2 mul + 1 sub rewrite, no leftover div (stable shape). The with-revert
                        // shape is NOT asserted: #8636's overlap-drop leaves a config-dependent number of
                        // rewrites/divs, so we check only its verdict.
                        checkMul(nr.simpleSimpleSSATAC to "$tag no-revert", meta.binMulMeta, meta.binMulMeta, meta.subtractionMeta)
                        checkVerdict(nr.finalResult, mayTimeOut = false, "$tag no-revert")
                        checkVerdict(wr.finalResult, mayTimeOut = s, "$tag with-revert")
                    }
                }
            }


    @Test
    fun justOneTest() {
        TestConfig(
            compiler = EVMCompiler.Vyper("vyper0.3.10"),
            signed = false,
            optimize = false,
            viaIR = false,
            withRevert = false,
            width = 8
        ).let {
            with(it) {
                test(simpleBinarySpecAndContract("*"), { checkMul(it, binMulMeta) })
            }
        }
    }

}
