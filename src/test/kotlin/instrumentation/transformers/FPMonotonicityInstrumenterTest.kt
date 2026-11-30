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

import analysis.maybeNarrow
import evm.MAX_EVM_UINT256
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import vc.data.*
import vc.data.TACProgramBuilder.BuiltTACProgram

class FPMonotonicityInstrumenterTest : TACBuilderAuxiliaries() {

    private val fp = TACKeyword.MEM64.toVar()
    private val fpS = fp.asSym()

    /** Checks the instrumenter assumes `v >= fp` exactly for the written values [written] of [prog]. */
    private fun assertAssumed(prog: BuiltTACProgram, vararg written: TACExpr) {
        val assumed = FPMonotonicityInstrumenter.assumeStrictlyMonotonicFP(prog.code).ltacStream().toList()
            .mapNotNull { it.maybeNarrow<TACCmd.Simple.AssigningCmd.AssignExpCmd>() }
            .filter { it.cmd.lhs.namePrefix.contains("!newFPMonotone") }
            .mapTo(mutableSetOf()) { it.cmd.rhs.toString() }
        assertEquals(written.mapTo(mutableSetOf()) { TACExpr.BinRel.Ge(it, fpS).toString() }, assumed)
    }

    @Test
    fun allocation() {
        val prog = TACProgramBuilder {
            a assign fpS
            b assign Add(aS, cS)
            fp assign bS
        }
        assertAssumed(prog, bS)
    }

    @Test
    fun allocationInPlace() {
        val prog = TACProgramBuilder {
            fp assign Add(fpS, 0x20.asTACExpr)
        }
        assertAssumed(prog, TACExpr.Vec.Add(fpS, 0x20.asTACExpr))
    }

    /** Saves the pointer, allocates twice, restores it (it goes down), and allocates again. */
    @Test
    fun restoreIsNotAssumedMonotone() {
        val prog = TACProgramBuilder {
            d assign fpS
            a assign fpS
            b assign Add(aS, cS)
            fp assign bS
            e assign fpS
            f assign Add(eS, 0x20.asTACExpr)
            fp assign fS
            fp assign dS
            g assign fpS
            h assign Add(gS, 0x20.asTACExpr)
            fp assign hS
        }
        assertAssumed(prog, bS, fS, hS)
    }

    /** Uses the slot `0x40` as scratch, as gas-optimized hashing does: `mstore(0x40, x) ... mstore(0x40, fmp)`. */
    @Test
    fun scratchIsNotAssumedMonotone() {
        val prog = TACProgramBuilder {
            d assign fpS
            fp assign cS
            e assign fpS
            fp assign dS
        }
        assertAssumed(prog)
    }

    /** A long copy over the slot `0x40` writes the copied word, conditionally if its length is symbolic. */
    @Test
    fun longCopyIsNotAssumedMonotone() {
        val prog = TACProgramBuilder {
            havoc(e)
            fp assign eS
            havoc(f)
            fp assign Ite(xS, fS, fpS)
        }
        assertAssumed(prog)
    }

    /** `b` keeps its value, so reassigning the variable it was computed from does not matter. */
    @Test
    fun baseReassignedBeforeTheWrite() {
        val prog = TACProgramBuilder {
            a assign fpS
            b assign Add(aS, cS)
            a assign 5
            fp assign bS
        }
        assertAssumed(prog, bS)
    }

    @Test
    fun reassignedValueIsNotAnAllocation() {
        val prog = TACProgramBuilder {
            a assign fpS
            b assign Add(aS, cS)
            b assign 5
            fp assign bS
        }
        assertAssumed(prog)
    }

    /** `p + 0x40` is computed from the pointer before the allocation of `r`, so the second write lowers it. */
    @Test
    fun staleBaseIsNotAnAllocation() {
        val prog = TACProgramBuilder {
            d assign fpS
            e assign fpS
            f assign Add(eS, 0x20.asTACExpr)
            fp assign fS
            fp assign Add(dS, 0x40.asTACExpr)
        }
        assertAssumed(prog, fS)
    }

    /** The pointer is read after a join of two allocations. */
    @Test
    fun allocationAfterJoin() {
        val prog = TACProgramBuilder {
            jumpCond(x)
            jump {
                a assign fpS
                b assign Add(aS, cS)
                fp assign bS
                jump(1)
            }
            jump {
                e assign fpS
                f assign Add(eS, 0x40.asTACExpr)
                fp assign fS
                jump(1)
            }
            jumpDest(1) {
                d assign fpS
                h assign Add(dS, 0x20.asTACExpr)
                fp assign hS
            }
        }
        assertAssumed(prog, bS, fS, hS)
    }

    /** The written value has a definition on each branch, both above the pointer. */
    @Test
    fun valueDefinedOnTwoBranches() {
        val prog = TACProgramBuilder {
            jumpCond(x)
            jump {
                b assign Add(fpS, 0x20.asTACExpr)
                jump(1)
            }
            jump {
                b assign Add(fpS, cS)
                jump(1)
            }
            jumpDest(1) {
                fp assign bS
            }
        }
        assertAssumed(prog, bS)
    }

    @Test
    fun valueAboveThePointerOnOneBranchOnly() {
        val prog = TACProgramBuilder {
            jumpCond(x)
            jump {
                b assign Add(fpS, 0x20.asTACExpr)
                jump(1)
            }
            jump {
                b assign cS
                jump(1)
            }
            jumpDest(1) {
                fp assign bS
            }
        }
        assertAssumed(prog)
    }

    /** `abi.encode` allocates through a chain of adds: `((fp + 0x20) + 0x20) + 0x20`. */
    @Test
    fun allocationThroughAChainOfAdds() {
        val prog = TACProgramBuilder {
            d assign fpS
            e assign Add(0x20.asTACExpr, dS)
            f assign Add(eS, 0x20.asTACExpr)
            h assign Add(fS, cS)
            fp assign hS
        }
        assertAssumed(prog, hS)
    }

    @Test
    fun subtractionInTheChainIsNotAnAllocation() {
        val prog = TACProgramBuilder {
            d assign fpS
            e assign Sub(dS, 0x20.asTACExpr)
            f assign Add(eS, 0x20.asTACExpr)
            fp assign fS
        }
        assertAssumed(prog)
    }

    @Test
    fun negativeSizeIsNotAnAllocation() {
        val prog = TACProgramBuilder {
            a assign fpS
            b assign Add(aS, (MAX_EVM_UINT256 - 0x1f.toBigInteger()).asTACExpr)
            fp assign bS
        }
        assertAssumed(prog)
    }

    @Test
    fun copiedBaseAndValue() {
        val prog = TACProgramBuilder {
            a assign fpS
            e assign aS
            b assign Add(cS, eS)
            f assign bS
            fp assign fS
        }
        assertAssumed(prog, fS)
    }
}
