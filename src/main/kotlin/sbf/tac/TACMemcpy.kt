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

package sbf.tac

import datastructures.stdcollections.*
import sbf.disassembler.SbfRegister
import sbf.domains.*
import vc.data.TACCmd
import kotlin.collections.single

/** Emit TAC code for memcpy from non-stack to non-stack **/
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> memcpyNonStackToNonStack(
    info: TACMemSplitter.NonStackMemTransferInfo,
    truncateFirstCellWidth: Short? = null
): List<TACCmd.Simple> {
    val dstReg = sbfTacB.mkVar(SbfRegister.R1)
    val srcReg = sbfTacB.mkVar(SbfRegister.R2)
    val len = info.length
    val lenS = if (len == null) {
        sbfTacB.mkVar(SbfRegister.R3)
    } else {
        sbfTacB.mkConst(len)
    }
    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += Debug.startFunction("memcpy", "(dst=nonStack, src=nonStack, len=$len)")
    cmds += withReadableByteMap(info.source, "memcpy_src") { srcV ->
        withWritableByteMap(info.destination, "memcpy_dst") { dstV ->
            val inner = mutableListOf<TACCmd.Simple>()
            if (truncateFirstCellWidth != null) {
                val srcVal = vFac.mkFreshIntVar()
                inner += sbfTacB.load(srcVal, srcReg, truncateFirstCellWidth, srcV.tacVar)
                val truncated = vFac.mkFreshIntVar()
                inner += assign(truncated, sbfTacB.truncateToWidth(srcVal.asSym(), truncateFirstCellWidth))
                inner += havocByteMapLocation(info.locationsToHavoc.vars, dstV, dstReg)
                if (len != 1L) {
                    inner += TACCmd.Simple.ByteLongCopy(dstReg, srcReg, lenS, dstV.tacVar, srcV.tacVar)
                }
                inner += store(dstV.tacVar, dstReg, truncated)
            } else {
                inner += havocByteMapLocation(info.locationsToHavoc.vars, dstV, dstReg)
                inner += TACCmd.Simple.ByteLongCopy(dstReg, srcReg, lenS, dstV.tacVar, srcV.tacVar)
            }
            inner
        }
    }
    cmds += Debug.endFunction("memcpy")
    return cmds
}

/** Emit TAC code for memcpy from stack to stack **/
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> memcpyStackToStack(
    info: TACMemSplitter.StackMemTransferInfo,
    truncateFirstCellWidth: Short? = null
): List<TACCmd.Simple> {
    val len = info.length
    val srcRange = info.source
    val dstRange = info.destination
    val dstReg = sbfTacB.mkVar(SbfRegister.R1).asSym()
    val srcReg = sbfTacB.mkVar(SbfRegister.R2).asSym()
    val zeroC = sbfTacB.ZERO

    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += Debug.startFunction("memcpy","(dst=Stack$dstRange, src=Stack$srcRange, len=$len)")

    cmds += havocStackVariables(dstReg, zeroC, info.locationsToHavoc.vars)

    if (srcRange.size == 1 && dstRange.size == 1) {
        // common case: one source and one destination
        val srcSlice = srcRange.toList().single().second
        val dstSlice = dstRange.toList().single().second
        for (i in 0 until len) {
            val srcV = vFac.getByteStackVar(PTAOffset(srcSlice.lb + i)).tacVar
            val dstV = vFac.getByteStackVar(PTAOffset(dstSlice.lb + i)).tacVar
            val rhs = if (i == 0L && truncateFirstCellWidth != null) {
                sbfTacB.truncateToWidth(srcV.asSym(), truncateFirstCellWidth)
            } else {
                srcV.asSym()
            }
            cmds += assign(dstV, rhs)
        }
    } else {
        for (i in 0 until len) {
            for ((srcOffset, srcSlice) in srcRange) {
                for ((dstOffset, dstSlice) in dstRange) {
                    val srcV = vFac.getByteStackVar(PTAOffset(srcSlice.lb + i)).tacVar
                    val dstV = vFac.getByteStackVar(PTAOffset(dstSlice.lb + i)).tacVar
                    val rhs = if (i == 0L && truncateFirstCellWidth != null) {
                        sbfTacB.truncateToWidth(srcV.asSym(), truncateFirstCellWidth)
                    } else {
                        srcV.asSym()
                    }
                    cmds += weakAssign(
                        dstV,
                        sbfTacB {
                            pointsToStack(srcReg, zeroC, srcOffset) and
                            pointsToStack(dstReg, zeroC, dstOffset)
                        },
                        rhs
                    )
                }
            }
        }
    }
    cmds += Debug.endFunction("memcpy")
    return cmds
}

/** Emit TAC code for memcpy from non-stack to stack **/
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> memcpyNonStackToStack(
    info: TACMemSplitter.NonStackToStackTransferInfo,
    truncateFirstCellWidth: Short? = null
): List<TACCmd.Simple> {

    val dstRange = info.stack
    val len = info.length
    val srcReg = sbfTacB.mkVar(SbfRegister.R2)
    val dstReg = sbfTacB.mkVar(SbfRegister.R1).asSym()
    val zeroC = sbfTacB.ZERO

    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += Debug.startFunction("memcpy", "(dst=Stack$dstRange, src=non-stack, len=$len)")

    cmds += havocStackVariables(dstReg, zeroC, info.locationsToHavoc.vars)

    cmds += withReadableByteMap(info.byteMap, "memcpyNonStackToStack") { byteMapVar ->
        val inner = mutableListOf<TACCmd.Simple>()
        val byteVarsAtSrc = mapLoads(byteMapVar, srcReg, 1, len, inner)
        byteVarsAtSrc.forEachIndexed { i, srcV ->
            val rhs = if (i == 0 && truncateFirstCellWidth != null) {
                sbfTacB.truncateToWidth(srcV.asSym(), truncateFirstCellWidth)
            } else {
                srcV.asSym()
            }
            if (dstRange.size == 1) {
                // one single destination
                val dstSlice = dstRange.toList().single().second
                val dstV = vFac.getByteStackVar(PTAOffset(dstSlice.lb + i)).tacVar
                inner += assign(dstV, rhs)
            } else {
                // for each destination byte we create an ite with the old and new value from the source map
                for ((dstOffset, dstSlice) in dstRange) {
                    val dstV = vFac.getByteStackVar(PTAOffset(dstSlice.lb + i)).tacVar
                    inner += weakAssign(dstV, pointsToStack(dstReg, zeroC, dstOffset), rhs)
                }
            }
        }
        inner
    }
    cmds += Debug.endFunction("memcpy")
    return cmds
}

/** Emit TAC code for `memcpy` from stack to non-stack **/
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> memcpyStackToNonStack(
    info: TACMemSplitter.StackToNonStackTransferInfo,
    truncateFirstCellWidth: Short? = null
): List<TACCmd.Simple> {

    val srcRange = info.stack
    val len = info.length
    val srcReg = sbfTacB.mkVar(SbfRegister.R2).asSym()
    val dstReg = sbfTacB.mkVar(SbfRegister.R1)
    val zeroC = sbfTacB.ZERO

    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += Debug.startFunction("memcpy", "(dst=non-stack, src=Stack$srcRange, len=$len)")
    cmds += withWritableByteMap(info.byteMap, "memcpyStackToNonStack") { byteMapVar ->
        val inner = mutableListOf<TACCmd.Simple>()
        inner += havocByteMapLocation(info.locationsToHavoc.vars, byteMapVar, dstReg)
        // for each source byte we create an ite to resolve the actual byte and stores in the destination map
        for (i in 0 until len) {
            // create an ite that accesses to the right byte at the source
            val stackLocs = srcRange.map {
                it.key to vFac.getByteStackVar(PTAOffset(it.value.lb + i)).tacVar.asSym()
            }.toMap()
            val srcBV = vFac.mkFreshIntVar()
            val srcExpr = resolveStackAccess(srcReg, zeroC, stackLocs)
            val rhs = if (i == 0L && truncateFirstCellWidth != null) {
                sbfTacB.truncateToWidth(srcExpr, truncateFirstCellWidth)
            } else {
                srcExpr
            }
            inner += assign(srcBV, rhs)
            // store in the destination map
            inner += mapStores(byteMapVar, dstReg, PTAOffset(i), srcBV)
        }
        inner
    }
    cmds += Debug.endFunction("memcpy")
    return cmds
}
