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
import sbf.cfg.CondOp
import sbf.cfg.SbfInstruction
import sbf.cfg.SbfMeta
import sbf.disassembler.SbfRegister
import sbf.domains.*
import vc.data.*
import java.math.BigInteger

/**
 * Build a list of [TACByteStackVariable]s by walking the stack range starting at [start]
 * for [length] bytes, stepping by [wordSize]. Used to scalarize stack ranges for memcmp encoding.
 */
internal fun <TFlags : IPTANodeFlags<TFlags>> createStackVarsFromRange(
    start: PTAOffset,
    length: Long,
    wordSize: Byte,
    vFac: TACVariableFactory<TFlags>,
): List<TACByteStackVariable> {
    check(length.mod(wordSize.toInt()) == 0) { "createStackVarsFromRange precondition: length must be multiple of wordSize" }
    val vars = ArrayList<TACByteStackVariable>()
    for (i in 0 until length step wordSize.toLong()) {
        vars.add(vFac.getByteStackVar(start + i))
    }
    return vars
}

private data class ResolvedStackOffset(val expr: TACExpr, val alreadyInWidth: Boolean)

/**
 * Emit TAC to model the load `*([base] + [o])`
 *
 * **Important**: the TAC generation depends on whether the pointer analysis decided to split or merge cells during the transfer
 * function of the load. The information is encoded in [reconstructedValues]
 *
 * @param variables maps offsets to TAC stack variables. There are potentially multiple offsets in case the pointer analysis kept track of sets.
 * @param reconstructedValues non-empty only when the load width does not match the last store width, causing the pointer analysis
 * to reconstruct the cell via split or merge. Maps each affected offset to its value, if the scalar domain knows it, and
 * to the bytes of the stack variables it is made of. The value is that constant if there is one, else those bytes. An offset whose bytes do not
 * cover the load exactly reads an unconstrained value.
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> stackLoad(
    inst: SbfInstruction.Mem,
    base: TACExpr.Sym.Var,
    o: TACExpr.Sym.Const,
    variables : Map<PTAOffset, TACByteStackVariable>,
    reconstructedValues: Map<PTAOffset, PTAMemSplitter.ReconstructedIntegerValue<TACByteStackVariable>>,
    lhs: TACSymbol.Var
): List<TACCmd.Simple> {
    check(inst.isLoad)

    val isNarrowedLoad = inst.metaData.getVal(SbfMeta.NARROWED_LOAD) != null
    val width = inst.access.width

    /** The value at [offset], or null if its bytes are unknown or do not cover the load exactly. */
    fun resolveOffset(offset: PTAOffset, tacVar: TACByteStackVariable): ResolvedStackOffset? {
        val reconstructed = reconstructedValues[offset]
            ?: return ResolvedStackOffset(tacVar.tacVar.asSym(), alreadyInWidth = false)
        // `reconstructed.v` arises for 8-byte merges, where a known constant is sign-extended like 8-byte stack
        // variables and immediates (while the byte encoding is the zero-extended 64-bit value, so a reconstructed
        // negative constant only equals a negative immediate through here). Using `mkConst(it.toULong(), width)`
        // preserves sign-extension for 8-byte merges and would zero-extend if a narrow constant were ever produced.
        val expr = reconstructed.v.toLongOrNull()?.let { sbfTacB.mkConst(it.toULong(), width).asSym() }
            ?: reconstructed.bytes?.let { reconstructFromStackBytes(it, width.toLong()) }
            ?: return null
        return ResolvedStackOffset(expr, alreadyInWidth = true)
    }

    val resolved = variables.mapValues { (offset, tacVar) -> resolveOffset(offset, tacVar) }
    val havocked = resolved.filterValues { it == null }.mapValues { vFac.mkFreshIntVar() }
    val stackLocs = resolved.mapValues { (offset, res) -> res?.expr ?: havocked.getValue(offset).asSym() }
    val allInWidth = resolved.values.all { it != null && it.alreadyInWidth }

    val debugCmds = if (havocked.isEmpty()) {
        listOf()
    } else {
        val msg = "Warning: this read on the stack does not match the last written bytes, " +
                  "but the pointer analysis is able to over-approximate the bytes from the last writes. " +
                  "Because of this over-approximation spurious counterexamples are possible."
        listOf(Debug.ptaSplitOrMerge(msg, havocked.values.toList()))
    }

    val rhs = resolveStackAccess(base, o, stackLocs)
    return debugCmds + listOf(
        assign(lhs, if (isNarrowedLoad && !allInWidth) { sbfTacB.truncateToWidth(rhs, width) } else { rhs })
    )
}

/**
 * Return the [width]-byte value made of [bytes], or null if [bytes] do not cover each of the [width] bytes exactly once
 * with pieces of 1, 2, 4, or 8 bytes.
 *
 * Every piece is masked, even one that starts at byte 0 of its variable: the source variable may come from a wider
 * store, an unwritten/havoced slot, or a non-stack memcpy, so bits above the extracted bytes can be arbitrary.
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
private fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> reconstructFromStackBytes(
    bytes: List<ReconstructedBytes<TACByteStackVariable>>,
    width: Long
): TACExpr? {
    val sortedBytes = bytes.sortedBy { it.loadedByte }
    val pieceStarts = sortedBytes.runningFold(0L) { start, b -> start + b.size }
    val isExactCover = sortedBytes.map { it.loadedByte } == pieceStarts.dropLast(1) && pieceStarts.last() == width
    if (!isExactCover || sortedBytes.any { it.size !in listOf(1L, 2L, 4L, 8L) }) {
        return null
    }
    return sortedBytes
        .map { b ->
            val v = b.source.tacVar.asSym()
            val shiftedDown = if (b.sourceByte == 0L) { v } else { sbfTacB { v shiftRLog mkConst(b.sourceByte * 8) } }
            val piece = sbfTacB.mask(shiftedDown, b.size * 8)
            if (b.loadedByte == 0L) { piece } else { sbfTacB { piece shiftL mkConst(b.loadedByte * 8) } }
        }
        // The pieces occupy disjoint bits, so adding them is the same as or-ing them, and easier on the solver.
        .reduce { acc, piece -> sbfTacB { acc add piece } }
}

/**
 *  Emit TAC to model writing [value] to ([base] + [o])
 *
 *  Assume that [stackLocs] = `[o1->v1, o2->v2]`
 *
 *  Then, it emits the following TAC:
 *
 *  ```
 *  v1 := ite(base + o == r10 + o1, value, v1)
 *  v2 := ite(base + o == r10 + o2, value, v2)
 *  ```
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> stackStore(
    base: TACExpr.Sym.Var,
    o: TACExpr.Sym.Const,
    stackLocs : Map<PTAOffset, TACByteStackVariable>,
    value: TACExpr
): List<TACCmd.Simple> {
    val cmds = mutableListOf<TACCmd.Simple>()
    if (stackLocs.size == 1) {
        val targetVar = stackLocs.toList().single().second.tacVar
        cmds += assign(targetVar, value)
    } else {
        for ((offset, stackVar) in stackLocs) {
            val targetVar = stackVar.tacVar
            cmds += weakAssign(targetVar, pointsToStack(base, o, offset), value)
        }
    }
    return cmds
}

/**
 * Return TAC expression `base + o == r10 + stackOffset`
 **/
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> pointsToStack(
    base: TACExpr.Sym.Var,
    o: TACExpr.Sym.Const,
    stackOffset: PTAOffset
): TACExpr {
    val stackPtr = sbfTacB.mkVar(SbfRegister.R10).asSym()
    val lhs = if (o.s.value == BigInteger.ZERO) {
        base
    } else {
        sbfTacB { base add o }
    }
    val rhs = if (globals.elf.useDynamicFrames()) {
        check(stackOffset >= 0) { "pointsToStack expects the stack to grow upwards" }
        sbfTacB { stackPtr add mkConst(stackOffset.v) }
    } else {
        check(stackOffset <= 0) { "pointsToStack expects the stack to grow downwards" }
        sbfTacB { stackPtr sub mkConst(-stackOffset.v) }
    }
    return CondOp.EQ(lhs, rhs, sbfTacB)
}

/**
 * Assume that [stackLocs] = `[o1->v1, o2->v2, o3->v3]`
 *
 * Then, it returns the ITE-expression:
 * ```
 * ite(base + o == r10 + o1,
 *     v1,
 *     ite(base + o == r10 + o2,
 *         v2,
 *         v3
 *     )
 * )
 * ```
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> resolveStackAccess(
    base: TACExpr.Sym.Var,
    o: TACExpr.Sym.Const,
    stackLocs : Map<PTAOffset, TACExpr>
): TACExpr {
    check(stackLocs.isNotEmpty()) {"resolveStackAccess does not expect an empty map"}
    val reversedStackLocs = stackLocs.toList().reversed()
    val initialExpr: TACExpr = reversedStackLocs.first().second
    return reversedStackLocs
        .drop(1)
        .fold(initialExpr) { acc, (offset, symbol) ->
            sbfTacB {
                switch(
                    pointsToStack(base, o, offset) to symbol,
                    default = acc
                )
            }
        }
}

