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

import analysis.icfg.Inliner
import bridge.EVMExternalMethodInfo
import compiler.SolidityFunctionStateMutability
import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import scene.MethodAttribute
import spec.CVLInvocationCompiler
import vc.data.MethodRef
import vc.data.TACBuilderAuxiliaries
import vc.data.TACCmd
import vc.data.TACProgramBuilder
import java.math.BigInteger

class RevertPathGeneratorTest : TACBuilderAuxiliaries() {
    private fun method(name: String) =
        MethodRef(BigInteger.ONE, null, MethodAttribute.Common) to EVMExternalMethodInfo(
            sigHash = null,
            name = name,
            argTypes = listOf(),
            resultTypes = listOf(),
            stateMutability = SolidityFunctionStateMutability.nonpayable,
            isConstant = false,
            isLibrary = false,
            contractName = "C",
            contractInstanceId = BigInteger.ONE,
            sourceSegment = null,
        )

    private fun TACProgramBuilder.BlockBuilder.push(name: String, id: Int, isNoRevert: Boolean) {
        val (ref, info) = method(name)
        addCmd(
            TACCmd.Simple.AnnotationCmd(
                Inliner.CallStack.STACK_PUSH,
                Inliner.CallStack.PushRecord(ref, null, Inliner.CallConventionType.FromCVL, id, info, isNoRevert)
            )
        )
    }

    private fun TACProgramBuilder.BlockBuilder.pop(name: String, id: Int) {
        addCmd(
            TACCmd.Simple.AnnotationCmd(Inliner.CallStack.STACK_POP, Inliner.CallStack.PopRecord(method(name).first, id))
        )
    }

    private fun TACProgramBuilder.BlockBuilder.revertConfluence() =
        addCmd(TACCmd.Simple.AnnotationCmd(CVLInvocationCompiler.REVERT_CONFLUENCE))

    /**
     * A `@withrevert` call `f` runs a CVL call `g` without `@withrevert`, and `g` runs `h`, also without it, e.g., from
     * a hook. `g`'s revert path pops it and goes to its own revert confluence, its return path goes back to `f`. A
     * revert of `h` must leave `g` through `g`'s revert confluence.
     */
    @Test
    fun nestedRevertLeavesThroughTheRevertConfluence() {
        val prog = TACProgramBuilder {
            push("f", 1, isNoRevert = false)
            push("g", 2, isNoRevert = true)
            jumpCond(x)
            jump {
                pop("g", 2)
                jump(1) {
                    revertConfluence()
                    jump(4)
                }
            }
            jump {
                push("h", 3, isNoRevert = true)
                jumpCond(y)
                jump {
                    pop("h", 3)
                    jump(2) {
                        revertConfluence()
                        jump(3)
                    }
                }
                jump {
                    pop("h", 3)
                    jump(3) {
                        pop("g", 2)
                        jump(4) {
                            pop("f", 1)
                            jump(5) {
                                nop
                            }
                        }
                    }
                }
            }
        }
        val g = RevertPathGenerator.transform(prog.code).analysisCache.graph
        val shortcut = g.succ(prog.block(2)).single()
        assertEquals(setOf(prog.block(1)), g.succ(shortcut))
        // `g`'s revert confluence in turn leaves `f`.
        assertEquals(setOf(prog.block(5)), g.succ(g.succ(prog.block(1)).single()))
    }
}
