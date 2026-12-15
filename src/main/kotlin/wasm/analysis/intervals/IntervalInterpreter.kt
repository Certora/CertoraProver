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

package wasm.analysis.intervals

import datastructures.stdcollections.*
import analysis.LTACCmd
import analysis.LTACCmdView
import analysis.TACCommandGraph
import analysis.numeric.*
import analysis.numeric.simplequalifiedint.SimpleQualifiedIntExpressionInterpreter
import analysis.numeric.simplequalifiedint.SimpleQualifiedIntAbstractInterpreter
import analysis.numeric.simplequalifiedint.SimpleQualifiedInt
import analysis.numeric.simplequalifiedint.SimpleQualifiedIntQualifierManager
import analysis.numeric.simplequalifiedint.SimpleQualifiedIntState
import analysis.numeric.simplequalifiedint.StatementInterpreter
import com.certora.collect.*
import evm.MASK_SIZE
import tac.Tag
import utils.*
import vc.data.AssigningSummary
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACKeyword
import vc.data.TACMeta
import vc.data.TACSymbol
import vc.data.asTACSymbol
import wasm.host.soroban.Val
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

class IntervalInterpreter(
    val graph: TACCommandGraph,
): SimpleQualifiedIntAbstractInterpreter<SimpleQualifiedIntState>(SimpleQualifiedIntQualifierManager(graph.cache.gvn)) {
    override fun postStep(stepped: SimpleQualifiedIntState, l: LTACCmd): SimpleQualifiedIntState = stepped

    override fun project(l: LTACCmd, w: SimpleQualifiedIntState): SimpleQualifiedIntState = w

    private val expressionInterpreter = object : SimpleQualifiedIntExpressionInterpreter<SimpleQualifiedIntState>() {

        // Override to handle wasm-specific expressions: in particular
        // soroban vecs/maps store Vals, which are 64 bit values, which we can
        // use as an invariant here.
        override fun stepExpression(
            lhs: TACSymbol.Var,
            rhs: TACExpr,
            toStep: SimpleQualifiedIntState,
            input: SimpleQualifiedIntState,
            whole: SimpleQualifiedIntState,
            l: LTACCmdView<TACCmd.Simple.AssigningCmd.AssignExpCmd>
        ): SimpleQualifiedIntState {
            return super.stepExpression(lhs, rhs, toStep, input, whole, l).let { s ->
                when (rhs) {
                    is TACExpr.Select -> {
                        val selInfo = rhs.extractMultiDimSelectInfo()
                        if (selInfo.base !is TACExpr.Sym.Var || !selInfo.base.s.meta.containsKey(TACMeta.SOROBAN_ENV)) {
                            return s
                        }
                        when (selInfo.base.s) {
                            // Our host implementation guarantees
                            // these only store vals (which are 64 bits)
                            TACKeyword.SOROBAN_VEC_MAPPINGS.toVar(),
                            TACKeyword.SOROBAN_MAP_MAPPINGS.toVar() -> {
                                val v = IntValue(BigInteger.ZERO, MASK_SIZE(8 * Val.sizeInBytes))
                                toStep.copy(toStep.s.updateEntry(lhs, v) { old, n ->
                                    old?.copy(x = old.x.withLowerBound(n.x.lb).withUpperBound(n.x.ub))
                                        ?: SimpleQualifiedInt(n)
                                })
                            }

                            else -> s
                        }
                    }

                    else -> s
                }
            }
        }
    }

    /*
     * Bytemap entries at constant addresses, kept as synthetic entries in the state. A `ByteStore` to a
     * constant address records the value stored, and a `ByteLoad` from that address in the same bytemap
     * reads it back, as TAC's key-per-address bytemaps do. Any other write to a bytemap forgets that
     * bytemap's entries it may touch, and no more: a pointer reloaded from a forgotten entry is unbounded,
     * and one store through it makes [wasm.analysis.memory.MemoryPartitionAnalysis] treat all of memory as
     * writable.
     */
    private data class Slot(val base: String, val addr: BigInteger)

    /** A bytemap's identity, ignoring meta. */
    private fun TACSymbol.Var.bytemapId() = "$namePrefix!$callIndex"

    private val slots = ConcurrentHashMap<TACSymbol.Var, Slot>()

    private fun slotVar(base: TACSymbol.Var, addr: BigInteger) =
        TACSymbol.Var("$SLOT_PREFIX${base.bytemapId()}!$addr", Tag.Bit256).also { slots[it] = Slot(base.bytemapId(), addr) }

    /** Forget [base]'s slots at addresses in [range], or all of [base]'s slots when [range] is null. */
    private fun forgetSlots(s: SimpleQualifiedIntState, base: TACSymbol.Var, range: IntValue?): SimpleQualifiedIntState =
        s.s.keys
            .filter { v ->
                slots[v]?.let { slot ->
                    slot.base == base.bytemapId() && (range == null || (slot.addr >= range.lb && slot.addr <= range.ub))
                } == true
            }
            .takeIf { it.isNotEmpty() }
            ?.let { gone -> SimpleQualifiedIntState(gone.fold(s.s) { m, v -> m - v }) }
            ?: s

    /**
     * [s] restricted to the variables in [live], the slots of the bytemaps in [live], and the qualifiers that relate
     * only variables in [live].
     */
    fun retainLive(s: SimpleQualifiedIntState, live: Set<TACSymbol.Var>): SimpleQualifiedIntState {
        val liveBytemaps = live.mapNotNullToSet { v -> v.takeIf { it.tag == Tag.ByteMap }?.bytemapId() }
        return s.s
            .retainAllKeys { v -> v in live || slots[v]?.base in liveBytemaps }
            .updateValues { _, av ->
                if (av.qual.all { it.relatesOnly(live) }) {
                    av
                } else {
                    av.withQualifiers(av.qual.filter { it.relatesOnly(live) })
                }
            }
            .let(::SimpleQualifiedIntState)
    }

    /** The bytemaps [cmd] may write, other than through a `ByteStore` or `ByteLongCopy`. */
    private fun bytemapsWritten(cmd: TACCmd.Simple): Collection<TACSymbol.Var> = when (cmd) {
        is TACCmd.Simple.SummaryCmd ->
            ((cmd.summ as? AssigningSummary)?.let { it.mustWriteVars + it.mayWriteVars } ?: cmd.summ.variables)
                .filter { it.tag == Tag.ByteMap }
        is TACCmd.Simple.AssigningCmd -> listOf(cmd.lhs).filter { it.tag == Tag.ByteMap }
        else -> listOf()
    }

    private fun stepMemory(cmd: TACCmd.Simple, input: SimpleQualifiedIntState, s: SimpleQualifiedIntState): SimpleQualifiedIntState =
        when (cmd) {
            is TACCmd.Simple.AssigningCmd.ByteLoad -> {
                val loc = input.interpret(cmd.loc).x
                val slot = loc.takeIf { it.isConstant }?.let { input.s[slotVar(cmd.base, it.c)] }
                slot?.let { SimpleQualifiedIntState(s.s + (cmd.lhs to SimpleQualifiedInt(it.x))) } ?: s
            }
            is TACCmd.Simple.AssigningCmd.ByteStore -> {
                val loc = input.interpret(cmd.loc).x
                if (loc.isConstant) {
                    val value = input.interpret(cmd.value).x
                    val slot = slotVar(cmd.base, loc.c)
                    if (value == IntValue.Nondet) {
                        SimpleQualifiedIntState(s.s - slot)
                    } else {
                        SimpleQualifiedIntState(s.s + (slot to SimpleQualifiedInt(value)))
                    }
                } else {
                    forgetSlots(s, cmd.base, loc.takeIf { it != IntValue.Nondet })
                }
            }
            is TACCmd.Simple.ByteLongCopy -> {
                val dst = input.interpret(cmd.dstOffset).x
                val len = input.interpret(cmd.length).x
                if (len.isConstant && len.c == BigInteger.ZERO) {
                    s
                } else {
                    // The copy writes the keys [dst, dst + len).
                    val range = runIf(dst != IntValue.Nondet && len != IntValue.Nondet) {
                        IntValue(dst.lb, dst.ub + len.ub - BigInteger.ONE)
                    }
                    forgetSlots(s, cmd.dstBase, range)
                }
            }
            else -> bytemapsWritten(cmd).fold(s) { acc, base -> forgetSlots(acc, base, null) }
        }

    override val statementInterpreter = object : StatementInterpreter<SimpleQualifiedIntState>(
        expressionInterpreter = expressionInterpreter,
        pathSemantics = pathSemantics
    ) {
        override fun stepCommand(l: LTACCmd, toStep: SimpleQualifiedIntState, input: SimpleQualifiedIntState, whole: SimpleQualifiedIntState): SimpleQualifiedIntState =
            super.stepCommand(l, toStep, input, whole).let { stepped ->
                stepMemory(l.cmd, input, stepped)
            }.let { s ->
                when (val cmd = l.cmd) {
                    is TACCmd.Simple.SummaryCmd -> {
                        when (val summ = cmd.summ) {
                            is Val.CheckValid -> {
                                val result = SimpleQualifiedInt(
                                    x = IntValue(BigInteger.ZERO, BigInteger.ONE),
                                    qual = setOf(
                                        SimpleIntQualifier.Condition(
                                            op1 = summ.v,
                                            condition = ConditionQualifier.Condition.LT,
                                            op2 = BigInteger.TWO.pow(8 * Val.sizeInBytes).asTACSymbol(),
                                        )
                                    )
                                )
                                return SimpleQualifiedIntState(s.s + (summ.out to result))
                            }
                        }
                        return s
                    }

                    else -> s
                }
            }
    }

    private companion object {
        const val SLOT_PREFIX = "wasm!mem!slot!"
    }
}
