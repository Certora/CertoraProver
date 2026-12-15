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
import sbf.cfg.BinOp
import sbf.cfg.CondOp
import sbf.disassembler.SbfRegister
import sbf.domains.INumValue
import sbf.domains.IOffset
import sbf.domains.IPTANodeFlags
import sbf.domains.PTAOffset
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACSymbol
import datastructures.stdcollections.*
import utils.*
import java.math.BigInteger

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
 * A non-zero memset's byte repeated over a word of [size] bytes.
 *
 * A cell of a non-stack byte map is read whole, whatever the width of the load, so the cells a memset writes can only
 * hold the bytes it writes if it is known at which width they are read. Under [SolanaConfig.optimisticMemset] they
 * are assumed to be read at most as words of [SolanaConfig.WordSize] bytes, and a narrower non-stack load (or
 * non-stack-source `memcpy_zext` / `memcpy_trunc`) is truncated to its width: a cell from which such a word fits in
 * the region holds this word. Plain equal-width `memcpy` copies whole cells and is not truncated. The other cells,
 * and every cell without the flag, are nondet.
 */
private class RepeatedWord(val value: BigInteger, val size: Long) {
    companion object {
        fun ofMemset(value: Long): RepeatedWord? =
            runIf(value != 0L && SolanaConfig.optimisticMemset()) {
                val size = SolanaConfig.WordSize.get().toLong()
                val byte = BigInteger.valueOf(value and 0xff)
                RepeatedWord((0 until size).fold(BigInteger.ZERO) { acc, _ -> acc.shiftLeft(8).or(byte) }, size)
            }
    }
}

/**
 * Emit TAC code for a memset of non-stack memory. See [RepeatedWord] for the value of the cells if [value] != 0.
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
    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += havocStraddledWordsBelow(mapV, straddledWords, offset)
    val r1 = sbfTacB.mkVar(SbfRegister.R1)
    val dstOffset = if (offset == 0L) {
        r1
    } else {
        computeTACMapIndex(r1, PTAOffset(offset), cmds)
    }
    fun copyFrom(srcMap: TACExpr, copyLen: TACSymbol) {
        val initMap = vFac.getByteMapVar("memset")
        cmds += assign(initMap.tacVar, srcMap)
        cmds += TACCmd.Simple.ByteLongCopy(
            srcBase = initMap.tacVar,
            srcOffset = TACSymbol.Zero,
            dstBase = mapV.tacVar,
            dstOffset = dstOffset,
            length = copyLen,
        )
    }
    copyFrom(
        if (value == 0L) {
            sbfTacB.defineMap(BigInteger.ZERO)
        } else {
            sbfTacB.unconstrainedMap()
        },
        len
    )
    RepeatedWord.ofMemset(value)?.let { word ->
        val wordsLen = vFac.mkFreshIntVar()
        val lastWordStart = sbfTacB.mkConst(word.size - 1)
        cmds += assign(
            wordsLen,
            sbfTacB.ite(
                sbfTacB.mkCondOpExp(CondOp.GT, len.asSym(), lastWordStart.asSym()),
                sbfTacB.mkBinOpExp(BinOp.SUB, len.asSym(), lastWordStart.asSym(), useMathInt = false),
                TACSymbol.Zero.asSym()
            )
        )
        copyFrom(sbfTacB.defineMap(word.value), wordsLen)
    }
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
    val nondetOrZero = if (value == 0L) {
        sbfTacB.mkConst(value)
    } else {
        vFac.mkFreshIntVar()
    }
    val word = RepeatedWord.ofMemset(value)
    val cmds = mutableListOf<TACCmd.Simple>()
    cmds += havocStraddledWordsBelow(mapV, straddledWords, offset)
    val r1 = sbfTacB.mkVar(SbfRegister.R1)
    for (i in 0 until len) {
        val valueS = if (word != null && i + word.size <= len) {
            sbfTacB.mkConst(word.value)
        } else {
            nondetOrZero
        }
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
