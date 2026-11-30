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

package analysis.opt

import config.Config
import config.ConfigScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import smt.CoverageInfoEnum
import vc.data.*
import vc.data.TACProgramBuilder.BuiltTACProgram
import vc.data.TACProgramBuilder.Companion.testProgString

class LastAssertsAsAssumesTest : TACBuilderAuxiliaries() {

    private fun runAndCompare(original: BuiltTACProgram, expected: BuiltTACProgram) {
        val expectedString = testProgString(expected.code.withDestructiveOptimizations(true))
        val result = LastAssertsAsAssumes.rewrite(original.code.withDestructiveOptimizations(true))
        assertEquals(expectedString, testProgString(result))
    }

    private fun unchanged(original: BuiltTACProgram) = runAndCompare(original, original)

    @Test
    fun singleLastAssert() {
        runAndCompare(
            TACProgramBuilder {
                x assign Lt(aS, 100.asTACExpr)
                assert(x)
            },
            TACProgramBuilder {
                x assign Lt(aS, 100.asTACExpr)
                assumeNot(x)
                assert(TACSymbol.False)
            }
        )
    }

    /** The assert keeps its message and meta. */
    @Test
    fun assertIsKept() {
        val key = tac.MetaKey<String>("last.assert.test")
        val prog = TACProgramBuilder {
            x assign Lt(aS, 100.asTACExpr)
            addCmd(TACCmd.Simple.AssertCmd(x, "the message").plusMeta(key, "kept"))
        }
        val assert = asserts(LastAssertsAsAssumes.rewrite(prog.code)).single()
        assertEquals(TACSymbol.False, assert.o)
        assertEquals("the message", assert.msg)
        assertEquals("kept", assert.meta[key])
    }

    private fun asserts(code: CoreTACProgram) =
        code.analysisCache.graph.commands.map { it.cmd }.filterIsInstance<TACCmd.Simple.AssertCmd>().toList()

    private fun conditions(code: CoreTACProgram) =
        code.analysisCache.graph.commands
            .mapNotNull { (it.cmd as? TACCmd.Simple.AnnotationCmd)?.annot?.v as? LastAssertsAsAssumes.Condition }
            .toList()

    /** A program that keeps the call trace gets the condition in an annotation; a second run changes nothing. */
    @Test
    fun conditionAnnotation() {
        val prog = TACProgramBuilder {
            x assign Lt(aS, 100.asTACExpr)
            assert(x)
        }.code.withDestructiveOptimizations(false)
        val once = LastAssertsAsAssumes.rewrite(prog)
        assertEquals(listOf(LastAssertsAsAssumes.Condition(x, listOf())), conditions(once))
        assertSame(once, LastAssertsAsAssumes.rewrite(once))
        assertEquals(listOf<Any>(), conditions(LastAssertsAsAssumes.rewrite(prog.withDestructiveOptimizations(true))))
    }

    @Test
    fun twoLastAssertsOnDifferentBranches() {
        runAndCompare(
            TACProgramBuilder {
                jumpCond(z)
                jump {
                    x assign Lt(aS, 100.asTACExpr)
                    assert(x)
                }
                jump {
                    y assign Gt(aS, 5.asTACExpr)
                    assert(y)
                }
            },
            TACProgramBuilder {
                jumpCond(z)
                jump {
                    x assign Lt(aS, 100.asTACExpr)
                    assumeNot(x)
                    assert(TACSymbol.False)
                }
                jump {
                    y assign Gt(aS, 5.asTACExpr)
                    assumeNot(y)
                    assert(TACSymbol.False)
                }
            }
        )
    }

    /** `assert x` can reach `assert y`: a run that passes it may still fail `y`. */
    @Test
    fun assertThatReachesAnotherInItsBlock() {
        runAndCompare(
            TACProgramBuilder {
                assert(x)
                assert(y)
            },
            TACProgramBuilder {
                assert(x)
                assumeNot(y)
                assert(TACSymbol.False)
            }
        )
    }

    /** `assert x` reaches `assert y` through one of its successors only, and that is enough. */
    @Test
    fun assertThatReachesAnotherOnOneBranch() {
        unchangedExceptBranch(withAssertAfterJoin = false)
        unchangedExceptBranch(withAssertAfterJoin = true)
    }

    private fun unchangedExceptBranch(withAssertAfterJoin: Boolean) {
        fun TACProgramBuilder.BlockBuilder.lastAssert(cond: TACSymbol.Var, transformed: Boolean) {
            if (transformed) {
                assumeNot(cond)
                assert(TACSymbol.False)
            } else {
                assert(cond)
            }
        }
        fun prog(transformed: Boolean) = TACProgramBuilder {
            assert(x)
            jumpCond(z)
            jump {
                lastAssert(y, transformed && !withAssertAfterJoin)
                jump(1)
            }
            jump {
                jump(1)
            }
            jumpDest(1) {
                if (withAssertAfterJoin) {
                    lastAssert(u, transformed)
                } else {
                    nop
                }
            }
        }
        runAndCompare(prog(transformed = false), prog(transformed = true))
    }

    /** `assert true` is no assert: the one before it is a last assert, and it gets no assume itself. */
    @Test
    fun assertTrue() {
        unchanged(TACProgramBuilder { assert(TACSymbol.True) })
        runAndCompare(
            TACProgramBuilder {
                assert(x)
                assert(TACSymbol.True)
            },
            TACProgramBuilder {
                assumeNot(x)
                assert(TACSymbol.False)
                assert(TACSymbol.True)
            }
        )
    }

    /** No run passes an `assert false`, so there is nothing to assume; it still is an assert for those before it. */
    @Test
    fun assertFalse() {
        unchanged(
            TACProgramBuilder {
                assert(x)
                assert(TACSymbol.False)
            }
        )
    }

    /** A partial program may be followed by more asserts. */
    @Test
    fun partialProgram() {
        val code = TACProgramBuilder { assert(x) }.code.withDestructiveOptimizations(true).withCoiOptimizations(false)
        assertSame(code, LastAssertsAsAssumes.rewrite(code))
    }

    /** With coverage info, the assert has to stay in the unsat core. */
    @Test
    fun coverageInfo() {
        val code = TACProgramBuilder { assert(x) }.code.withDestructiveOptimizations(true)
        ConfigScope(Config.CoverageInfoMode, CoverageInfoEnum.BASIC).use {
            assertSame(code, LastAssertsAsAssumes.rewrite(code))
        }
    }
}
