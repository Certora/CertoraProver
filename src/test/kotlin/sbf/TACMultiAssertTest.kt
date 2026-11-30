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

import analysis.maybeNarrow
import config.Config
import config.ConfigScope
import utils.*
import sbf.cfg.*
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*
import spec.cvlast.RuleIdentifier
import spec.rules.EcosystemAgnosticRule
import spec.cvlast.SpecType
import sbf.tac.TACMultiAssert
import sbf.tac.solanaOptimize
import vc.data.CoreTACProgram
import vc.data.TACCmd
import vc.data.TACMeta
import vc.data.TACSymbol
import verifier.VerificationFlow


class TACMultiAssertTest {

    private fun numberOfAsserts(code: CoreTACProgram): Int {
        var counter = 0
        code.parallelLtacStream().forEach {
            it.maybeNarrow<TACCmd.Simple.AssertCmd>()?.let {
                counter++
            }
        }
        return counter
    }


    private fun assertsOf(code: CoreTACProgram) = code
        .parallelLtacStream()
        .mapNotNull { it.maybeNarrow<TACCmd.Simple.AssertCmd>() }
        .toList()

    /** The number of asserts of the split that were turned into assumes in [code]. */
    private fun assumedAsserts(code: CoreTACProgram) = code
        .parallelLtacStream()
        .filter { it.cmd is TACCmd.Simple.AssumeCmd && TACMeta.ASSERT_ID in it.cmd.meta }
        .count()
        .toInt()

    /** What [VerificationFlow] does to the final program of a Solana subrule. */
    private fun finalize(code: CoreTACProgram, rule: EcosystemAgnosticRule) =
        TACMultiAssert.decideAssertsOfTheSplit(TACMultiAssert.assumeProverAsserts(code, rule), rule)

    private fun baseRule(tacProg: CoreTACProgram) = EcosystemAgnosticRule(
        ruleIdentifier = RuleIdentifier.freshIdentifier(tacProg.name),
        ruleType = SpecType.Single.FromUser.SpecFile,
    )

    /**
     * The asserts of the test DSL stand for assertions of the user; this drops the mark from the last one, which
     * models an assert that the Prover inserted itself, as it does for an unresolved CPI call.
     */
    private fun withProverAssert(code: CoreTACProgram): CoreTACProgram {
        val (ptr, cmd) = assertsOf(code).maxBy { it.cmd.meta[TACMeta.ASSERT_ID]!! }
        return code.patching { p ->
            p.update(ptr, cmd.withMeta(cmd.meta - TACMeta.CVL_USER_DEFINED_ASSERT))
        }
    }

    private fun twoAsserts() = SbfTestDSL.makeCFG("twoAsserts") {
        bb(0) {
            "CVT_nondet_u64"()
            r1 = r0
            assert(CondOp.LE(r1, 1000UL))
            assert(CondOp.LE(r1, 2000UL))
            exit()
        }
    }

    @Test
    fun test1() {
        val cfg = SbfTestDSL.makeCFG("test1") {
            bb(0) {
                "CVT_nondet_u64"()
                r1 = r0
                assume(CondOp.LE(r1, 1000UL))
                "CVT_nondet_u64"()
                r2 = r0
                assume(CondOp.LE(r2, 1000UL))
                r3 = r1
                BinOp.ADD(r3, r2)
                assert(CondOp.LE(r3, 2000UL))
                r3 = r1
                BinOp.SUB(r3, r2)
                assert(CondOp.GE(r3, 0UL))
                exit()
            }

        }

        val tacProg = toTAC(cfg)
        println("=== Original TAC ===\n${dumpTAC(tacProg)}")

        ConfigScope(Config.MultiAssertCheck, true).use {
            val rules = VerificationFlow.splitAsserts(
                SolanaEncodedRule(
                    rule = EcosystemAgnosticRule(
                        ruleIdentifier = RuleIdentifier.freshIdentifier(tacProg.name),
                        ruleType = SpecType.Single.FromUser.SpecFile,
                    ),
                    code = tacProg,
                )
            )
            Assertions.assertEquals(true, rules.size == 2)
            var counter = 0
            rules.forEach {
                counter++
                val code = it.code
                println("=== TAC for assert === $counter\n${dumpTAC(code)}")
                Assertions.assertEquals(true, numberOfAsserts(code) == 1)
                Assertions.assertEquals(true, verify(code))
            }
        }
    }

    @Test
    fun testEmptyAssertsReturnsSingleRule() {
        val cfg = SbfTestDSL.makeCFG("testEmpty") {
            bb(0) {
                "CVT_nondet_u64"()
                r1 = r0
                assume(CondOp.LE(r1, 1000UL))
                exit()
            }
        }

        val tacProg = toTAC(cfg)
        println("=== Original TAC ===\n${dumpTAC(tacProg)}")

        ConfigScope(Config.MultiAssertCheck, true).use {
            val rules = VerificationFlow.splitAsserts(
                SolanaEncodedRule(
                    rule = EcosystemAgnosticRule(
                        ruleIdentifier = RuleIdentifier.freshIdentifier(tacProg.name),
                        ruleType = SpecType.Single.FromUser.SpecFile,
                    ),
                    code = tacProg,
                )
            )
            Assertions.assertEquals(1, rules.size)
            Assertions.assertEquals(0, numberOfAsserts(rules.single().code))
        }
    }

    /**
     * An assert that the Prover inserted is part of the split like any other, so the subrule that was generated for
     * it is where it is checked - it is not assumed there.
     */
    @Test
    fun theAssertOfASubRuleIsKeptWhoeverInsertedIt() {
        val tacProg = withProverAssert(toTAC(twoAsserts()))

        ConfigScope(Config.MultiAssertCheck, true).use {
            val rules = VerificationFlow.splitAsserts(
                SolanaEncodedRule(rule = baseRule(tacProg), code = tacProg)
            )
            Assertions.assertEquals(2, rules.size)

            for (rule in rules) {
                val finalized = TACMultiAssert.assumeProverAsserts(rule.code, rule.rule)
                Assertions.assertEquals(1, assertsOf(finalized).size, "in ${rule.rule.declarationId}")
            }
        }
    }

    /** Two asserts of equivalent conditions: every path that fails one of them fails the other one too. */
    private fun twoEquivalentAsserts() = SbfTestDSL.makeCFG("twoEquivalentAsserts") {
        bb(0) {
            "CVT_nondet_u64"()
            r1 = r0
            assert(CondOp.LE(r1, 1001UL))
            r2 = r1
            BinOp.RSH(r2, 1)
            assert(CondOp.LE(r2, 500UL))
            exit()
        }
    }

    /**
     * Splits [tacProg] and finalizes each subrule as [sbf.SolanaVerificationFlow] does, and checks that some subrule
     * is violated whenever the unsplit rule is.  The optimizations of the highest level are on, as some of them read
     * an assume as a fact about the values of the whole program, and not only of the paths that go on past it.
     */
    private fun checkSomeSubRuleIsViolated(tacProg: CoreTACProgram) {
        Assertions.assertFalse(verify(tacProg), "the unsplit rule is violated")
        ConfigScope(Config.MultiAssertCheck, true).extend(SolanaConfig.TACOptLevel, 3).use {
            val rules = VerificationFlow.splitAsserts(
                SolanaEncodedRule(rule = baseRule(tacProg), code = tacProg)
            )
            val verified = rules.map { rule ->
                val finalized = finalize(solanaOptimize(rule.code, rule.rule), rule.rule)
                println("=== ${rule.rule.declarationId} ===\n${dumpTAC(finalized)}")
                verify(finalized)
            }
            Assertions.assertTrue(verified.any { !it }, "some subrule is violated, got $verified")
        }
    }

    @Test
    fun aPathThatFailsTwoUserAssertsFailsASubRule() {
        checkSomeSubRuleIsViolated(toTAC(twoEquivalentAsserts()))
    }

    /**
     * Turns the first and the last assert of [code] into asserts that the Prover added without an id of the split,
     * as the loop unroller does for its unwinding conditions, so that they are checked in the subrule of the Prover.
     */
    private fun withProverAssertsAround(code: CoreTACProgram): CoreTACProgram {
        val asserts = assertsOf(code).sortedBy { it.cmd.meta[TACMeta.ASSERT_ID]!! }
        return code.patching { p ->
            for ((ptr, cmd) in listOf(asserts.first(), asserts.last())) {
                p.update(ptr, cmd.withMeta(cmd.meta - TACMeta.CVL_USER_DEFINED_ASSERT - TACMeta.ASSERT_ID))
            }
        }
    }

    /**
     * A Prover assert, a user assert and a Prover assert, where every path that fails the first fails the second
     * too.  The third assert holds whenever the second does, and keeps the second from being the last assert of the
     * subrule of the Prover.  [withProverAssertsAround] makes the first and the third asserts the Prover's.
     */
    private fun proverUserProver() = SbfTestDSL.makeCFG("proverUserProver") {
        bb(0) {
            "CVT_nondet_u64"()
            r1 = r0
            assert(CondOp.LE(r1, 1001UL))
            r2 = r1
            BinOp.RSH(r2, 1)
            assert(CondOp.LE(r2, 500UL))
            assert(CondOp.LT(r1, 2000UL))
            exit()
        }
    }

    @Test
    fun aPathThatFailsAProverAndAUserAssertFailsASubRule() {
        checkSomeSubRuleIsViolated(withProverAssertsAround(toTAC(proverUserProver())))
    }

    /**
     * In the subrule of an assert, the asserts that come before it are assumed and the ones after it are dropped,
     * so that no subrule assumes an assert whose own subrule assumes it back.
     */
    @Test
    fun onlyTheAssertsBeforeTheCheckedOneAreAssumed() {
        val tacProg = toTAC(twoAsserts())
        ConfigScope(Config.MultiAssertCheck, true).use {
            val (first, second) = VerificationFlow.splitAsserts(
                SolanaEncodedRule(rule = baseRule(tacProg), code = tacProg)
            ).sortedBy {
                (it.rule.ruleType as SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.SpecFile).assertId
            }
            Assertions.assertEquals(0, assumedAsserts(first.code))
            Assertions.assertEquals(1, assumedAsserts(second.code))
        }
    }

    /** A Prover assert that comes after the assert of a subrule is dropped there, not assumed. */
    @Test
    fun aProverAssertAfterTheCheckedOneIsDropped() {
        val tacProg = toTAC(twoAsserts())

        ConfigScope(Config.MultiAssertCheck, true).use {
            val subRule = VerificationFlow.splitAsserts(
                SolanaEncodedRule(rule = baseRule(tacProg), code = tacProg)
            ).first()

            val (ptr, _) = assertsOf(subRule.code).single()
            val proverAssert = TACCmd.Simple.AssertCmd(TACSymbol.False, "a check of the Prover")
            val withProverAssert = subRule.code.patching { p -> p.addAfter(ptr, listOf(proverAssert)) }
            Assertions.assertEquals(2, assertsOf(withProverAssert).size)

            val finalized = TACMultiAssert.assumeProverAsserts(withProverAssert, subRule.rule)
            Assertions.assertEquals(1, assertsOf(finalized).size)
            Assertions.assertTrue(
                finalized.parallelLtacStream().noneMatch {
                    (it.cmd as? TACCmd.Simple.AssumeCmd)?.cond == TACSymbol.False
                }
            )
        }
    }

    /**
     * In the subrule of the Prover, a user assert that comes after one of the Prover's asserts is dropped, so that
     * it does not cut a path that fails both.
     */
    @Test
    fun aUserAssertAfterAProverAssertIsDroppedInTheSubRuleOfTheProver() {
        val tacProg = withProverAssertsAround(toTAC(proverUserProver()))

        ConfigScope(Config.MultiAssertCheck, true).use {
            val proverSubRule = VerificationFlow.splitAsserts(
                SolanaEncodedRule(rule = baseRule(tacProg), code = tacProg)
            ).single { it.rule.ruleType is SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AutoGenerated }

            val finalized = finalize(proverSubRule.code, proverSubRule.rule)
            Assertions.assertEquals(2, assertsOf(finalized).size)
            Assertions.assertEquals(0, assumedAsserts(finalized))
        }
    }

    /**
     * When the Prover may still add asserts, the subrule of the Prover keeps the asserts of the split until the end
     * of its pipeline, and then decides on them whatever the ecosystem.
     */
    @Test
    fun theSubRuleOfTheProverDecidesOnTheAssertsOfTheSplitAtTheEnd() {
        val tacProg = withProverAssertsAround(toTAC(proverUserProver()))

        ConfigScope(Config.MultiAssertCheck, true).extend(SolanaConfig.TACSoundSignedMath, true).use {
            val proverSubRule = VerificationFlow.splitAsserts(
                SolanaEncodedRule(rule = baseRule(tacProg), code = tacProg)
            ).single { it.rule.ruleType is SpecType.Single.GeneratedFromBasicRule.MultiAssertSubRule.AutoGenerated }
            Assertions.assertEquals(3, assertsOf(proverSubRule.code).size)

            val decided = TACMultiAssert.decideAssertsOfTheSplit(proverSubRule.code, proverSubRule.rule)
            Assertions.assertEquals(2, assertsOf(decided).size)
            Assertions.assertTrue(assertsOf(decided).none { TACMeta.CVL_USER_DEFINED_ASSERT in it.cmd.meta })
        }
    }

    /** An assert that the Prover adds to a subrule after the split has no id of the split, and is assumed. */
    @Test
    fun aProverAssertAddedAfterTheSplitIsAssumed() {
        val tacProg = toTAC(twoAsserts())

        ConfigScope(Config.MultiAssertCheck, true).use {
            val subRule = VerificationFlow.splitAsserts(
                SolanaEncodedRule(rule = baseRule(tacProg), code = tacProg)
            ).first()

            val (ptr, _) = assertsOf(subRule.code).single()
            val withProverAssert = subRule.code.patching { p ->
                p.addBefore(ptr, listOf(TACCmd.Simple.AssertCmd(TACSymbol.True, "a check of the Prover")))
            }
            Assertions.assertEquals(2, assertsOf(withProverAssert).size)

            val finalized = TACMultiAssert.assumeProverAsserts(withProverAssert, subRule.rule)
            Assertions.assertEquals(1, assertsOf(finalized).size)
        }
    }
}
