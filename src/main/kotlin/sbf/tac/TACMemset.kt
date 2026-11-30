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

import sbf.SolanaConfig
import sbf.disassembler.SbfRegister
import sbf.domains.INumValue
import sbf.domains.IOffset
import sbf.domains.IPTANodeFlags
import sbf.domains.PTAOffset
import vc.data.TACCmd
import vc.data.TACSymbol
import datastructures.stdcollections.*

/**
 * Havoc the words [straddledWords] that start before a memset at `r1 + offset` and end inside it.
 *
 * If they are not known, havoc every index an access could still reach `r1 + offset` from. This also loses the bytes
 * there that the memset does not overwrite. As for a store, [SolanaConfig.optimisticOverlaps] assumes instead that
 * there are none.
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
private fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> havocStraddledWordsBelow(
    mapV: TACByteMapVariable,
    straddledWords: TACMemSplitter.StraddledWords,
    offset: Long
): List<TACCmd.Simple> {
    val r1 = sbfTacB.mkVar(SbfRegister.R1)
    return when (straddledWords) {
        is TACMemSplitter.StraddledWords.Known -> havocByteMapLocation(straddledWords.below, mapV, r1)
        is TACMemSplitter.StraddledWords.Unknown ->
            if (SolanaConfig.optimisticOverlaps()) {
                listOf()
            } else {
                (1 until WIDEST_ACCESS_BYTES).flatMap { i ->
                    mapStores(mapV, r1, PTAOffset(offset - i), vFac.mkFreshIntVar())
                }
            }
    }
}

/**
 * Havoc the words [straddledWords] that start inside a memset and end after it. The memset overwrote their cells.
 *
 * If they are not known, nothing is havoced, which is unsound.
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
private fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> havocStraddledWordsAbove(
    mapV: TACByteMapVariable,
    straddledWords: TACMemSplitter.StraddledWords
): List<TACCmd.Simple> =
    when (straddledWords) {
        is TACMemSplitter.StraddledWords.Known ->
            havocByteMapLocation(straddledWords.above, mapV, sbfTacB.mkVar(SbfRegister.R1))
        is TACMemSplitter.StraddledWords.Unknown -> listOf()
    }

/**
 * Emit TAC code for a memset of non-stack memory.
 *
 * If [value] != 0 then we create a map that always returns a non-deterministic value.
 * We could have also returned value instead but that would be potentially unsound since for memset we need to
 * know how the stored value is going to be read (i.e., word size).
 *
 * The byte map scalarizer optimization does not support map definitions.
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> memsetNonStackWithMapDef(
    mapV: TACByteMapVariable,
    len: TACSymbol,
    value: Long,
    straddledWords: TACMemSplitter.StraddledWords,
    offset: Long
): List<TACCmd.Simple> {
    val initMap = vFac.getByteMapVar("memset")
    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += havocStraddledWordsBelow(mapV, straddledWords, offset)
    cmds += assign(initMap.tacVar, sbfTacB.defineMap(value))
    val r1 = sbfTacB.mkVar(SbfRegister.R1)
    val dstOffset = if (offset == 0L) {
        r1
    } else {
        computeTACMapIndex(r1, PTAOffset(offset), cmds)
    }
    cmds += TACCmd.Simple.ByteLongCopy(
        srcBase = initMap.tacVar,
        srcOffset = TACSymbol.Zero,
        dstBase = mapV.tacVar,
        dstOffset = dstOffset,
        length = len,
    )
    cmds += havocStraddledWordsAbove(mapV, straddledWords)
    cmds += accounts.updateWrite(dstOffset, len)
    return cmds
}

/**
 * Same semantics than `memsetNonStackWithMapDef` but this version does not use a map definition.
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> memsetNonStack(
    mapV: TACByteMapVariable,
    len: Long,
    value: Long,
    straddledWords: TACMemSplitter.StraddledWords,
    offset: Long
): List<TACCmd.Simple> {
    val valueS = if (value == 0L) {
        sbfTacB.mkConst(value)
    } else {
        // this is an over-approximation. See comment in `memsetNonStackWithMapDef` for details.
        vFac.mkFreshIntVar()
    }
    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += havocStraddledWordsBelow(mapV, straddledWords, offset)
    val r1 = sbfTacB.mkVar(SbfRegister.R1)
    for (i in 0 until len) {
        cmds += mapStores(mapV, r1, PTAOffset(offset + i), valueS)
    }
    cmds += havocStraddledWordsAbove(mapV, straddledWords)
    if (len > 0) {
        val writtenAt = if (offset == 0L) {
            r1
        } else {
            computeTACMapIndex(r1, PTAOffset(offset), cmds)
        }
        cmds += accounts.updateWrite(writtenAt)
    }
    return cmds
}
