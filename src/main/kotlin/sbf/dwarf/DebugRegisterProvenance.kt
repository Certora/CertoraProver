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
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package sbf.dwarf

import datastructures.stdcollections.*
import sbf.cfg.*
import sbf.disassembler.SbfRegister
import utils.*

/**
 * Keeps the debugger from showing a variable with another value than its own.
 *
 * DWARF puts a variable in a register at an address: the value of the definitions of that register that reach the
 * address. The CFG passes move, remove and replace definitions, and they ignore the debugger's reads (so that debug
 * information never changes what they decide), so after them a [SbfInstruction.Debug] can read a register that holds
 * something else: a value loaded later, or one computed for another purpose.
 *
 * [record] runs when a function is annotated: on each `Debug` instruction it records, for each register the
 * debugger reads there, the addresses of the definitions that reach it. [prune] runs on the program that is
 * translated to TAC: a variable whose register is now reached by other definitions is dropped from the debugger's
 * information there. A variable is kept when the definitions reaching its register are among those it recorded:
 * some may no longer reach (their path is gone), and a removed diamond's [SbfInstruction.Select] stands for the
 * definitions of its two values.
 */
object DebugRegisterProvenance {
    /** On a `Debug` instruction: for each register its variables read, the addresses of the reaching definitions. */
    private val REACHING_DEFS = MetaKey<Map<Int, Set<ULong>>>("sbf_dwarf_reaching_defs")

    /** A definition without an address: made by a pass, or (before inlining) a call or the function's entry. */
    private val UNKNOWN: ULong = ULong.MAX_VALUE

    fun record(cfg: MutableSbfCFG) {
        val reaching = reachingDefsAtDebugs(cfg, callsAreUnknown = true)
        for (b in cfg.getMutableBlocks().values) {
            for (locInst in b.getLocatedInstructions()) {
                val debug = locInst.inst as? SbfInstruction.Debug ?: continue
                // a register reached from the entry or a call gets its definitions from the caller or callee
                val known = reaching[locInst]?.filterValues { UNKNOWN !in it }?.takeIf { it.isNotEmpty() } ?: continue
                b.replaceInstruction(locInst.pos, debug.copyInst(debug.metaData + (REACHING_DEFS to known)))
            }
        }
    }

    /**
     * [falseArm], a `Debug` instruction of a removed diamond's false arm, which now runs after the diamond's select on
     * both paths. A variable that the true arm's [trueArm] instructions name too (the same label: DWARF puts it in the
     * same register where the arms join) holds the select's value on both paths, so its register also accepts what
     * the true arm recorded. A variable only the false arm names keeps its record, and the true path's value drops it.
     */
    fun joinedArms(falseArm: SbfInstruction.Debug, trueArm: List<SbfInstruction.Debug>): SbfInstruction.Debug {
        val recorded = falseArm.metaData.getVal(REACHING_DEFS) ?: return falseArm
        fun SbfInstruction.Debug.labels() = metaData.getVal(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS).orEmpty()
        val joined = recorded.mapNotNull { (reg, defs) ->
            val reading = falseArm.labels().filter { label -> label.usedRegisters().any { it.index == reg } }
            val twins = trueArm.filter { t -> reading.isNotEmpty() && t.labels().containsAll(reading) }
            when {
                twins.isEmpty() -> reg to defs
                // the true arm's register came from the entry or a call: nothing to check it against
                twins.any { it.metaData.getVal(REACHING_DEFS)?.get(reg) == null } -> null
                else -> reg to defs + twins.flatMap { it.metaData.getVal(REACHING_DEFS)!![reg]!! }
            }
        }.toMap()
        return falseArm.copyInst(falseArm.metaData + (REACHING_DEFS to joined))
    }

    /** Drops the variables whose register no longer holds their value; returns how many were dropped. */
    fun prune(cfg: MutableSbfCFG): Int {
        val reaching = reachingDefsAtDebugs(cfg, callsAreUnknown = false)
        var dropped = 0
        for (b in cfg.getMutableBlocks().values) {
            for (locInst in b.getLocatedInstructions()) {
                val debug = locInst.inst as? SbfInstruction.Debug ?: continue
                val recorded = debug.metaData.getVal(REACHING_DEFS) ?: continue
                val now = reaching[locInst] ?: continue
                val wrong = recorded.keys.filterToSet { reg -> !keepsValue(recorded[reg]!!, now[reg].orEmpty()) }
                if (wrong.isEmpty()) {
                    continue
                }
                val labels = debug.metaData.getVal(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS).orEmpty()
                val kept = labels.filter { label -> label.usedRegisters().none { it.index in wrong } }
                dropped += labels.size - kept.size
                b.replaceInstruction(
                    locInst.pos,
                    SbfInstruction.Debug(
                        kept.flatMapToSet { it.usedRegisters() },
                        debug.metaData + (SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS to kept)
                    )
                )
            }
        }
        return dropped
    }

    /** Whether definitions [now] give a register the value the [recorded] ones gave it. */
    private fun keepsValue(recorded: Set<ULong>, now: Set<ULong>) = now.isNotEmpty() && recorded.containsAll(now)

    /**
     * For each `Debug` instruction, the addresses of the definitions reaching each register it reads. An inlined call
     * saves the callee-saved registers and restores them on return, so the analysis restores their definitions too.
     */
    private fun reachingDefsAtDebugs(
        cfg: SbfCFG,
        callsAreUnknown: Boolean
    ): Map<LocatedSbfInstruction, Map<Int, Set<ULong>>> {
        data class State(val regs: Map<Int, Set<ULong>>, val saved: List<Map<Int, Set<ULong>>>) {
            fun join(o: State) = State(
                (regs.keys + o.regs.keys).associateWith { regs[it].orEmpty() + o.regs[it].orEmpty() },
                saved.zip(o.saved) { a, b -> (a.keys + b.keys).associateWith { a[it].orEmpty() + b[it].orEmpty() } }
            )
        }

        fun addressOf(inst: SbfInstruction) = when {
            inst is SbfInstruction.Call && callsAreUnknown -> UNKNOWN
            else -> inst.metaData.getVal(SbfMeta.SBF_ADDRESS) ?: UNKNOWN
        }

        /** The definitions of [v] in [s]: those reaching a register; a constant has none known. */
        fun defsOf(s: State, v: Value) = (v as? Value.Reg)?.let { s.regs[it.index] } ?: setOf(UNKNOWN)

        fun step(s: State, inst: SbfInstruction): State = when {
            // a removed diamond's select is, on each path, the value of that path's definition: the assignment it took
            // that value from, or what reaches its operand
            inst is SbfInstruction.Select -> {
                fun side(key: MetaKey<ULong>, v: Value) = inst.metaData.getVal(key)?.let(::setOf) ?: defsOf(s, v)
                val defs = side(SbfMeta.SELECT_TRUE_ADDRESS, inst.trueVal) + side(SbfMeta.SELECT_FALSE_ADDRESS, inst.falseVal)
                s.copy(regs = s.regs + (inst.dst.index to defs))
            }
            inst.isSaveScratchRegisters() ->
                s.copy(saved = s.saved + listOf(CALLEE_SAVED.associateWith { s.regs[it].orEmpty() }))
            inst.isRestoreScratchRegisters() && s.saved.isNotEmpty() ->
                State(s.regs + s.saved.last(), s.saved.dropLast(1))
            inst.writeRegister.isEmpty() -> s
            else -> addressOf(inst).let { def ->
                s.copy(regs = s.regs + inst.writeRegister.associate { it.index to setOf(def) })
            }
        }

        val inState = mutableMapOf(cfg.getEntry() to State(SbfRegister.entries.associate { it.value.toInt() to setOf(UNKNOWN) }, listOf()))
        val work = ArrayDeque(listOf(cfg.getEntry()))
        while (work.isNotEmpty()) {
            val b = work.removeFirst()
            val out = b.getInstructions().fold(inState[b]!!, ::step)
            for (succ in b.getSuccs()) {
                val old = inState[succ]
                val new = old?.join(out) ?: out
                if (new != old) {
                    inState[succ] = new
                    work += succ
                }
            }
        }
        return buildMap {
            for ((b, start) in inState) {
                var s = start
                for (locInst in b.getLocatedInstructions()) {
                    if (locInst.inst is SbfInstruction.Debug) {
                        put(
                            locInst,
                            locInst.inst.readRegisters.filter { it.r != SbfRegister.R10 }
                                .associate { it.index to s.regs[it.index].orEmpty() }
                        )
                    }
                    s = step(s, locInst.inst)
                }
            }
        }
    }

    private val CALLEE_SAVED = listOf(SbfRegister.R6, SbfRegister.R7, SbfRegister.R8, SbfRegister.R9).map { it.value.toInt() }

    private val Value.Reg.index get() = r.value.toInt()
}
