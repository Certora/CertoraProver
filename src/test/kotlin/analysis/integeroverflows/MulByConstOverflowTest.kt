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
import analysis.integeroverflows.OverflowTestAux.configSequence
import analysis.integeroverflows.OverflowTestAux.isMathintOutOfRangeCVLText
import analysis.integeroverflows.OverflowTestAux.runContractAndSpec
import analysis.integeroverflows.OverflowTestAux.runSceneMultiRule
import analysis.numeric.MAX_UINT
import analysis.opt.overflow.OverflowPatternRewriter.Companion.OverflowMetaData
import analysis.opt.overflow.OverflowPatternRewriter.Companion.overflowMeta
import analysis.opt.overflow.RecipeType
import annotations.TestTags.EXPENSIVE
import datastructures.stdcollections.*
import evm.EVM_BITWIDTH256
import infra.CertoraBuild.Companion.EVMCompiler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import solver.SolverResult
import utils.*
import utils.SignUtilities.maxSignedValueOfBitwidth
import utils.SignUtilities.maxUnsignedValueOfBitwidth
import utils.SignUtilities.minSignedValueOfBitwidth
import vc.data.CoreTACProgram
import vc.data.TACExpr
import java.math.BigInteger

/**
 * #8636 ("drop overflow rewrites overlapping an earlier one") makes the ConstMul overflow rewrite
 * config-dependent: present for some constants, dropped for others (e.g. x*2 at int8; x*-128 keeps it).
 * The rewrite is a solver *optimization*, not a correctness requirement -- the overflow semantics come
 * from the contract's checked arithmetic -- so we no longer assert its exact count, only that no
 * *unexpected* rewrite appears and no raw div/shift leaks. Correctness stays the UNSAT verdict.
 */
private fun checkConstMulStructure(prog: CoreTACProgram, expectedMeta: OverflowMetaData, msg: String) {
    val cmds = prog.analysisCache.graph.commands
    assertEquals(
        0,
        cmds.flatMap { it.cmd.subExprs() }.count {
            it is TACExpr.BinOp.Div || it is TACExpr.BinOp.SDiv ||
                it is TACExpr.BinOp.ShiftRightLogical || it is TACExpr.BinOp.ShiftRightArithmetical
        },
        "leftover div/shift : $msg",
    )
    assertTrue(
        cmds.mapNotNull { it.cmd.meta[overflowMeta] }.all { it == expectedMeta },
        "unexpected overflow rewrite (expected only $expectedMeta) : $msg",
    )
}

@Tag(EXPENSIVE)
class MulByConstOverflowTest {

    data class ConstMulTestConfig(
        val basicConfig: TestConfig,
        val c: BigInteger,
        val constIsFirst: Boolean,
    ) {
        // the result is widened to 256 bits when a small unsigned type is multiplied by a large constant.
        private val resWidth: Int
            get() = with(basicConfig) {
                if (!signed && c > maxUnsignedValueOfBitwidth(width)) EVM_BITWIDTH256 else width
            }
        private val resType: String get() = with(basicConfig) { "$baseType$resWidth" }

        /** the `x <op> c` function under [name] (solc returns baseType256; vyper returns the width type). */
        fun functionDef(name: String): String = with(basicConfig) {
            val mul = ite(constIsFirst, "$c * x", "x * $c")
            if (isVyper) {
                "@external\ndef $name(x: $type) -> $type:\n    return $mul"
            } else {
                "    function $name($type x) external returns (${baseType}256) {\n        return $mul;\n    }"
            }
        }

        fun noRevertRule(fn: String, rule: String): String = with(basicConfig) {
            "rule $rule($type x, env e) {\n    assert $fn(e, x) == assert_$resType(x * $c);\n}"
        }

        fun withRevertRule(fn: String, rule: String): String = with(basicConfig) {
            "rule $rule($type x, env e) {\n" +
                "    require e.msg.value == 0;\n" +
                "    mathint mathintRes = x * $c;\n" +
                "    $baseType contractRes = $fn@withrevert(e, x);\n" +
                "    if (lastReverted) {\n" +
                "        assert ${isMathintOutOfRangeCVLText("mathintRes", signed, resWidth)};\n" +
                "    } else {\n" +
                "        assert contractRes == assert_$resType(mathintRes);\n" +
                "    }\n}"
        }

        val constMulMeta: OverflowMetaData
            get() = with(basicConfig) {
                // this is for the strange cases where we multiply a small uint with a large constant.
                val actualWidth = if (!signed && c > BigInteger.TWO.pow(EVM_BITWIDTH256 - 8)) {
                    EVM_BITWIDTH256
                } else {
                    width
                }
                OverflowMetaData(RecipeType.ConstMul, actualWidth, signed)
            }

        private fun specAndContract(): Pair<String, String> = with(basicConfig) {
            val fn = functionDef("testFunc")
            val contract = if (isVyper) fn else "contract test {\n$fn\n}"
            val spec = if (!withRevert) noRevertRule("testFunc", "test") else withRevertRule("testFunc", "test")
            spec to contract
        }

        fun test() =
            basicConfig.test(
                specAndContract(),
                { (prog, msg) -> checkConstMulStructure(prog, constMulMeta, msg) },
                toString(),
            )
    }

    private fun TestConfig.constants() =
        if (signed) {
            sequenceOf(
                BigInteger.TWO,
                -BigInteger.TWO,
                -BigInteger.ONE,
                BigInteger.TEN,
                -BigInteger.TEN,
                minSignedValueOfBitwidth(width),
                maxSignedValueOfBitwidth(width),
                minSignedValueOfBitwidth(width) / 10,
                maxSignedValueOfBitwidth(width) / 10
            )
        } else {
            sequenceOf(
                BigInteger.TWO,
                BigInteger.TEN,
                maxUnsignedValueOfBitwidth(width),
                maxUnsignedValueOfBitwidth(width) / 10,
                (MAX_UINT / 10).takeIf { width != EVM_BITWIDTH256 && !compiler.isVyper },
                MAX_UINT.takeIf { width != EVM_BITWIDTH256 && !compiler.isVyper },
            ).filterNotNull()
        }

    // distinct builds: one per (compiler, optimize, viaIR); signed/width/constant/order/withRevert are rules.
    private fun buildKeys() =
        configSequence(8, 104, 240, 256).map { Triple(it.compiler, it.optimize, it.viaIR) }.distinct().toList()

    // Split per width into separate @Test methods: mulByConstant is one ~40min test, and CI distributes work
    // per-method, so a monolithic method lands entirely on one container and blows the 1h container cap. Four
    // ~10min methods sort adjacently, so the round-robin deals them to 4 different containers.
    @Test fun mulByConstant8() = mulByConstantForWidth(8)
    @Test fun mulByConstant104() = mulByConstantForWidth(104)
    @Test fun mulByConstant240() = mulByConstantForWidth(240)
    @Test fun mulByConstant256() = mulByConstantForWidth(256)

    private fun mulByConstantForWidth(width: Int) {
        // build-once-verify-many (collapse): one solc/vyper build per (compiler, optimize, viaIR) carrying a
        // function per (signed, constant, order) for this width; each (that x withRevert) is a rule verified
        // against that single scene -- ~Nx fewer builds than rebuilding per config. Mul-by-constant is LINEAR,
        // so the default solver proves every rule (no split=false/NIA-only, no SolverTimeout cap). The ConstMul
        // overflow rewrite is #8636-config-dependent, so the structural check only forbids unexpected rewrites.
        data class Variant(val cfg: ConstMulTestConfig, val fn: String, val nr: String, val wr: String)
        buildKeys().forEach { (compiler, optimize, viaIR) ->
            val variants = buildList {
                for (signed in listOf(false, true)) {
                    val base = TestConfig(
                        compiler = compiler, signed = signed, optimize = optimize,
                        viaIR = viaIR, withRevert = false, width = width,
                    )
                    base.constants().toList().forEachIndexed { ci, c ->
                        for (constIsFirst in listOf(false, true)) {
                            val tag = "${if (signed) "int" else "uint"}${width}_k${ci}_${if (constIsFirst) "cf" else "xf"}"
                            add(Variant(ConstMulTestConfig(base, c, constIsFirst), "f_$tag", "r_${tag}_nr", "r_${tag}_wr"))
                        }
                    }
                }
            }
            val contract = variants.joinToString(if (compiler.isVyper) "\n\n" else "\n") { it.cfg.functionDef(it.fn) }
                .let { if (compiler.isVyper) it else "contract test {\n$it\n}" }
            val spec = variants.joinToString("\n\n") { v ->
                v.cfg.noRevertRule(v.fn, v.nr) + "\n\n" + v.cfg.withRevertRule(v.fn, v.wr)
            }
            val results = runSceneMultiRule(contract, spec, compiler, optimize, viaIR)
            variants.forEach { v ->
                listOf(v.nr, v.wr).forEach { rn ->
                    val res = results.getValue(rn)
                    val tag = "$rn $compiler opt=$optimize viaIR=$viaIR w=$width"
                    checkConstMulStructure(res.simpleSimpleSSATAC, v.cfg.constMulMeta, tag)
                    assertEquals(SolverResult.UNSAT, res.finalResult, tag)
                }
            }
        }
    }

    /**
     * `x * -1` at width 256 is the one case where the positive no-overflow bound `minSigned / c` lands
     * exactly on the 2s-complement encoding of `minSigned`. Unless it is capped at `maxSigned`, the
     * no-overflow condition becomes a tautology and the revert at `x == minSigned` is erased.
     */
    @Test
    fun minusOneMulByConstReverts() {
        val contract = """
            |contract test {
            |   function testFunc(int256 x) external returns (int256) {
            |       return x * (-1);
            |   }
            |}
            """.trimMargin()
        val spec = """
            |rule test(int256 x, env e) {
            |   require e.msg.value == 0;
            |   testFunc@withrevert(e, x);
            |   assert !lastReverted;
            |}
            """.trimMargin()
        val result = runContractAndSpec(
            contract = contract,
            spec = spec,
            compiler = EVMCompiler.Solidity("solc8.28"),
            withOptimize = false,
            withViaIR = false,
        )
        assertEquals(SolverResult.SAT, result.finalResult)
    }

    @Test
    fun oneMulByConst() {
        ConstMulTestConfig(
            TestConfig(
                compiler = EVMCompiler.Solidity("solc8.2"),
                signed = true,
                optimize = false,
                viaIR = false,
                withRevert = false,
                width = 8
            ),
            c = BigInteger("-128"),
            constIsFirst = false
        ).let(ConstMulTestConfig::test)
    }


}
