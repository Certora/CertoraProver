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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import vc.data.CoreTACProgram
import vc.data.TACBuilderAuxiliaries
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACProgramBuilder

/**
 * Tests for [DSANormalizer], through what [DSAToSSA] makes of its result: each input is DSA form that [DSAToSSA] alone
 * does not merge.
 */
class DSANormalizerTest : TACBuilderAuxiliaries() {

    private val m = wordMapVar("m")
    private val mSrcA = wordMapVar("mSrcA")
    private val mSrcB = wordMapVar("mSrcB")
    private val mOther = wordMapVar("mOther")

    /** [DSANormalizer] keeps the program in DSA form, and [DSAToSSA] accepts its result. */
    private fun normalizeAndMerge(code: CoreTACProgram): CoreTACProgram =
        DSANormalizer.rewrite(code)
            .also { DSAChecker.requireDsa(it, "DSAToSSA, in the test") }
            .let(DSAToSSA::rewrite)

    /**
     * DSA allows reading a multi-def map in its own arm after the arm's write. After [DSAToSSA] the map is defined
     * only in the successor, so such a read must read what the arm wrote - a fresh map, or the plain variable.
     */
    @Test
    fun armLocalReadsReadTheArmValue() {
        val prog = TACProgramBuilder {
            havoc(x)
            havoc(mSrcA)
            havoc(mSrcB)
            jumpCond(x)
            jump(2) {
                m assign mSrcA.asSym()
                a assign Select(m.asSym(), Zero)
                jump(1) {
                    c assign Select(m.asSym(), Zero)
                    assert(x)
                }
            }
            jump(3) {
                m assign Store(mSrcB.asSym(), Zero, v = Zero)
                b assign Select(m.asSym(), Zero)
                jump(1)
            }
        }

        val rewritten = normalizeAndMerge(prog.code)
        DSAChecker.checkFinalDSA(rewritten)

        fun readsOfM(block: Int) = rewritten.code.entries.single { it.key == prog.block(block) }.value
            .count { m in it.getFreeVarsOfRhs() }
        assertEquals(0, readsOfM(2))
        assertEquals(0, readsOfM(3))
        val armReads = rewritten.code.values.flatten()
            .filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .filter { it.lhs == a || it.lhs == b }
            .associate { it.lhs to (it.rhs as TACExpr.Select).base }
        assertEquals(mSrcA.asSym(), armReads[a])
        assertEquals(false, armReads[b] == m.asSym())
    }

    /**
     * Arms 2 and 3 write `m` and read it, arm 4 does not touch it, and nothing reads `m` at or below their join 1 -
     * DSA form whose join is not clean, which the passes before this one may leave by erasing arm 4's dead write.
     * There is nothing for [DSAToSSA] to merge then: each arm's reads read what the arm wrote, and `m` is gone.
     */
    @Test
    fun armLocalOnlyMapAtAnUncleanJoin() {
        val prog = TACProgramBuilder {
            havoc(x)
            havoc(y)
            havoc(mSrcA)
            havoc(mSrcB)
            jumpCond(x)
            jump(2) {
                m assign mSrcA.asSym()
                a assign Select(m.asSym(), Zero)
                jump(1) {
                    assert(x)
                }
            }
            jump(5) {
                jumpCond(y)
                jump(3) {
                    m assign Store(mSrcB.asSym(), Zero, v = Zero)
                    b assign Select(m.asSym(), Zero)
                    jump(1)
                }
                jump(4) {
                    nop
                    jump(1)
                }
            }
        }
        DSAChecker.requireDsa(prog.code, "the test's input")

        val rewritten = normalizeAndMerge(prog.code)
        DSAChecker.checkFinalDSA(rewritten)

        val cmds = rewritten.code.values.flatten()
        assertEquals(false, cmds.any { m in it.getFreeVarsOfRhs() || it.getModifiedVar() == m })
        val armReads = cmds
            .filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .filter { it.lhs == a || it.lhs == b }
            .associate { it.lhs to (it.rhs as TACExpr.Select).base }
        assertEquals(mSrcA.asSym(), armReads[a])
        assertEquals(false, armReads[b] == m.asSym())
        // no merge, so no reachability variables to havoc
        assertEquals(4, cmds.count { it is TACCmd.Simple.AssigningCmd.AssignHavocCmd })
    }

    /**
     * Arm 2 was cut into a leaf after writing and reading `m`, and arms 3 and 4 write `m` and join at 1, which reads
     * it. The leaf's write reaches nothing outside it: arms 3 and 4 are merged as usual, and the leaf's read reads
     * what the leaf wrote.
     */
    @Test
    fun leafMapWriteBesideAMerge() {
        val prog = TACProgramBuilder {
            havoc(x)
            havoc(y)
            havoc(mSrcA)
            havoc(mSrcB)
            jumpCond(x)
            jump(2) {
                m assign Store(mSrcA.asSym(), Zero, v = Zero)
                a assign Select(m.asSym(), Zero)
                assert(False)
            }
            jump(5) {
                jumpCond(y)
                jump(3) {
                    m assign mSrcA.asSym()
                    jump(1) {
                        c assign Select(m.asSym(), Zero)
                        assert(x)
                    }
                }
                jump(4) {
                    m assign mSrcB.asSym()
                    jump(1)
                }
            }
        }
        DSAChecker.requireDsa(prog.code, "the test's input")

        val rewritten = normalizeAndMerge(prog.code)
        DSAChecker.checkFinalDSA(rewritten)

        val cmds = rewritten.code.values.flatten()
        val mWrites = cmds.filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>().filter { it.lhs == m }
        assertEquals(1, mWrites.size)
        assertEquals(true, mWrites.single().rhs is TACExpr.TernaryExp.Ite)
        val leafRead = cmds.filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>().single { it.lhs == a }
        assertEquals(false, (leafRead.rhs as TACExpr.Select).base == m.asSym())
        // the 4 input havocs, and one reachability variable for each of the two arms merged
        assertEquals(6, cmds.count { it is TACCmd.Simple.AssigningCmd.AssignHavocCmd })
    }

    /**
     * Arm 2 was cut into a leaf after writing and reading `m`, and arm 3, the only other one writing it, goes on to
     * 1, which reads it. Arm 3's write is then the one definition reaching 1, and stays; the leaf's read reads what
     * the leaf wrote.
     */
    @Test
    fun leafMapWriteBesideASingleWriteGoingOn() {
        val prog = TACProgramBuilder {
            havoc(x)
            havoc(mSrcA)
            havoc(mSrcB)
            jumpCond(x)
            jump(2) {
                m assign Store(mSrcA.asSym(), Zero, v = Zero)
                a assign Select(m.asSym(), Zero)
                assert(False)
            }
            jump(3) {
                m assign mSrcB.asSym()
                jump(1) {
                    c assign Select(m.asSym(), Zero)
                    assert(x)
                }
            }
        }
        DSAChecker.requireDsa(prog.code, "the test's input")

        val rewritten = normalizeAndMerge(prog.code)
        DSAChecker.checkFinalDSA(rewritten)

        val cmds = rewritten.code.values.flatten().filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
        assertEquals(listOf(mSrcB.asSym()), cmds.filter { it.lhs == m }.map { it.rhs })
        assertEquals(m.asSym(), (cmds.single { it.lhs == c }.rhs as TACExpr.Select).base)
        assertEquals(false, (cmds.single { it.lhs == a }.rhs as TACExpr.Select).base == m.asSym())
    }

    /**
     * Arm 2 was cut into a leaf after writing `mOther`, copying it to `m` and reading `m`; arm 3 writes both and goes
     * on to 1. In the leaf both get the leaf's own name, and the read of `m` reads what the leaf wrote to `mOther`,
     * not `mOther`, which is no longer defined there.
     */
    @Test
    fun leafCopyOfAMapRenamedInTheSameArm() {
        val prog = TACProgramBuilder {
            havoc(x)
            havoc(mSrcA)
            havoc(mSrcB)
            jumpCond(x)
            jump(2) {
                mOther assign Store(mSrcA.asSym(), Zero, v = Zero)
                m assign mOther.asSym()
                a assign Select(m.asSym(), Zero)
                assert(False)
            }
            jump(3) {
                mOther assign Store(mSrcB.asSym(), Zero, v = Zero)
                m assign mOther.asSym()
                jump(1) {
                    c assign Select(m.asSym(), Zero)
                    assert(x)
                }
            }
        }
        DSAChecker.requireDsa(prog.code, "the test's input")

        val rewritten = normalizeAndMerge(prog.code)
        DSAChecker.checkFinalDSA(rewritten)

        val cmds = rewritten.code.values.flatten().filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
        val leafBase = (cmds.single { it.lhs == a }.rhs as TACExpr.Select).base
        assertEquals(false, leafBase == m.asSym() || leafBase == mOther.asSym())
        assertEquals(1, cmds.count { it.lhs == mOther })
    }
}
