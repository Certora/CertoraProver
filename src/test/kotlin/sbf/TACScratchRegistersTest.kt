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

import sbf.cfg.*
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*
import org.junit.jupiter.params.*
import org.junit.jupiter.params.provider.*
import sbf.tac.TACTranslationError

/** Tests for the TAC encoding of `__CVT_save_scratch_registers` and `__CVT_restore_scratch_registers` (CERT-10194). */
class TACScratchRegistersTest {

    /**
     * `f` is an inlined call that clobbers r6 and has a panic path. On the panic path, another inlined call `g`
     * never returns, so the scratch registers saved for `g` are never restored.
     *
     * The restore of `f` must read the registers saved for `f`, whichever successor of block 0 is translated first.
     * The parameters cover both orders of the labels and of the branch targets, so that the test does not depend on
     * how the successors of a block are ordered.
     */
    @ParameterizedTest
    @CsvSource("1, 2, true", "1, 2, false", "2, 1, true", "2, 1, false")
    fun `restore after a save that is never restored on a panic path`(panic: Long, ret: Long, panicIsFalseTarget: Boolean) {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r6 = 5
                push("f", 1UL)
                r6 = 7
                "CVT_nondet_u64"()
                if (panicIsFalseTarget) {
                    br(CondOp.EQ(r0, 0), ret, panic)
                } else {
                    br(CondOp.NE(r0, 0), panic, ret)
                }
            }
            bb(panic) {
                push("g", 2UL)
                "abort"()
                exit()
            }
            bb(ret) {
                pop("f", 1UL)
                assert(CondOp.EQ(r6, 5))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /** Nested inlined calls: each restore reads the registers of its own save. */
    @Test
    fun `nested save and restore`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r6 = 5
                push("f", 1UL)
                r6 = 7
                push("g", 2UL)
                r6 = 9
                pop("g", 2UL)
                assert(CondOp.EQ(r6, 7))
                pop("f", 1UL)
                assert(CondOp.EQ(r6, 5))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /** A restore whose call id was never saved is an error. It must not read the registers of another save. */
    @Test
    fun `restore without a save with the same call id`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r6 = 5
                push("f", 1UL)
                r6 = 7
                pop("f", 2UL)
                exit()
            }
        }

        println("$cfg")
        expectException<TACTranslationError> {
            toTAC(cfg)
        }
    }

    /** Two restores that share a call id, one in each successor of a branch: both read the registers of the save. */
    @Test
    fun `two restores with the same call id`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r6 = 5
                push("f", 1UL)
                r6 = 7
                "CVT_nondet_u64"()
                br(CondOp.EQ(r0, 0), 1, 2)
            }
            bb(1) {
                pop("f", 1UL)
                assert(CondOp.EQ(r6, 5))
                exit()
            }
            bb(2) {
                pop("f", 1UL)
                assert(CondOp.EQ(r6, 5))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }

    /** Two saves that share a call id, one in each successor of a branch: the restore after the join reads them. */
    @Test
    fun `two saves with the same call id`() {
        val cfg = SbfTestDSL.makeCFG("test") {
            bb(0) {
                r6 = 5
                "CVT_nondet_u64"()
                br(CondOp.EQ(r0, 0), 1, 2)
            }
            bb(1) {
                push("f", 1UL)
                r6 = 7
                goto(3)
            }
            bb(2) {
                push("f", 1UL)
                r6 = 8
                goto(3)
            }
            bb(3) {
                pop("f", 1UL)
                assert(CondOp.EQ(r6, 5))
                exit()
            }
        }

        println("$cfg")
        val tacProg = toTAC(cfg)
        println(dumpTAC(tacProg))
        Assertions.assertEquals(true, verify(tacProg))
    }
}
