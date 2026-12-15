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

import config.ConfigType
import datastructures.stdcollections.*
import sbf.SolanaConfig
import sbf.cfg.LocatedSbfInstruction
import sbf.cfg.SBF_EXTERNAL_START
import sbf.cfg.SBF_HEAP_END
import sbf.cfg.SBF_HEAP_START
import sbf.cfg.SBF_INPUT_END
import sbf.cfg.SbfInstruction
import sbf.disassembler.SbfRegister
import sbf.domains.*
import sbf.sbfLogger
import vc.data.TACCmd

/** Default summary for an external call **/
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
internal fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> summarizeCall(
    locInst: LocatedSbfInstruction
): List<TACCmd.Simple> {
    val inst = locInst.inst
    check(inst is SbfInstruction.Call) { "summarizeCall expects only call instructions" }

    val summary = memSummaries.getSummary(inst.name)
    val returnValue = summary?.returnValue
    val summaryArgs = if (summary?.onlyReadsArgs == true) {
        listOf()
    } else {
        mem.getTACMemoryFromSummary(locInst).orEmpty()
    }
    val cmds = mutableListOf(Debug.externalCall(inst))
    // When the summary types r0, memory arguments such as `*(u64*)(r0+8)` describe the returned pointer. Otherwise
    // they describe the pointer r0 held before the call.
    returnValue?.let { cmds += summarizeReturnValue(it) }
    if (summaryArgs.isNotEmpty()) {
        for ((i, arg) in summaryArgs.withIndex()) {
            val (tacV, useAssume) = when (val v = arg.variable) {
                is TACMemSplitter.SummaryArgVariable.Stack -> v.v.tacVar to false
                is TACMemSplitter.SummaryArgVariable.NonStack -> {
                    val lhs = vFac.mkFreshIntVar()
                    cmds += withReadableByteMap(v.target, "summary_arg") { mapVar ->
                        val inner = mutableListOf<TACCmd.Simple>()
                        val idx = computeTACMapIndex(sbfTacB.mkVar(arg.reg), arg.offset, inner)
                        inner += sbfTacB.load(lhs, idx, arg.width.toShort(), mapVar.tacVar)
                        inner
                    }
                    lhs to true
                }
            }

            when (arg.type) {
                MemSummaryArgumentType.PTR_HEAP -> {
                    val allocatedSize = allocationSize(arg.allocatedSpace, SolanaConfig.TACHeapAllocSize) {
                        "$i-th parameter at $locInst"
                    }
                    // let's assume this summary for foo
                    //  ```
                    //  #[type((*i64)(r1+0):ptr_external(1024))]
                    //  #[type((*i64)(r1+8):ptr_external(1024))]
                    //
                    //   r1 = r10[-200]
                    //   "foo"()
                    //   r2 = r1[0]
                    //   r3 = r1[8]
                    //  ```
                    //  The call to `foo` will add some TAC like this
                    //  ```
                    //   let x := ByteLoad(M, r1)
                    //   let y := ByteLoad(M, r1+8)
                    //   x := some fixed address
                    //   y := x + 1024
                    //  ```
                    //  As a result `r2 = r1[0]` won't know that `r2` should be x.
                    //  If the 3rd parameter of `alloc` (see below) is true then the TAC will be like this
                    //   ```
                    //   let x = ByteLoad(M, r1)
                    //   let y = ByteLoad(M, r1+8)
                    //   assume(x == some fixed address) // this propagates back to M
                    //   assume(y == x + 1024)           // this propagates back to M
                    //   ```
                    cmds += heapMemAlloc.alloc(tacV, allocatedSize, useAssume)
                }
                MemSummaryArgumentType.PTR_EXTERNAL -> {
                    val allocatedSize = allocationSize(arg.allocatedSpace, SolanaConfig.TACExternalAllocSize) {
                        "$i-th parameter at $locInst"
                    }
                    cmds += extMemAlloc.alloc(tacV, allocatedSize, useAssume)
                }
                else -> cmds += havoc(tacV)
            }

        }
    }
    if (returnValue == null) {
        cmds += havoc(sbfTacB.mkVar(SbfRegister.R0))
    }
    if (summary == null) {
        unsupportedCalls.add(inst.name)
        cmds += translateUnresolvedCall(locInst)
    }
    return cmds
}

/**
 * Havocs r0 within the memory region of [returnValue]'s pointer type, the region the pointer domain gives it in
 * `processReturnArgument`.
 *
 * r0 is not pinned to a fresh block: the same call can be reached in several loop iterations, each returning a
 * different pointer, and a returned pointer can carry tag bits in its low bits (as `std::io::Error` does). Distinct
 * pointer-analysis nodes are distinct TAC maps, so a range that overlaps other objects adds no aliasing.
 *
 * A typed r0 is never null or a small dangling value, so a summary must not give a pointer type to a function that can
 * return one (e.g. `Option<Box<T>>`).
 */
context(SbfCFGToTAC<TNum, TOffset, TFlags>)
private fun<TNum : INumValue<TNum>, TOffset : IOffset<TOffset>, TFlags: IPTANodeFlags<TFlags>> summarizeReturnValue(
    returnValue: MemSummaryArgument
): List<TACCmd.Simple> {
    val r0 = sbfTacB.mkVar(SbfRegister.R0)
    val region = when (returnValue.type) {
        MemSummaryArgumentType.PTR_HEAP -> SBF_HEAP_START.toBigInteger() ..< SBF_HEAP_END.toBigInteger()
        MemSummaryArgumentType.PTR_EXTERNAL, MemSummaryArgumentType.PTR_INPUT ->
            SBF_EXTERNAL_START.toBigInteger() ..< SBF_INPUT_END.toBigInteger()
        else -> null
    }
    return listOf(havoc(r0)) + region?.let { inRange(r0, it) }.orEmpty()
}

private fun allocationSize(allocatedSpace: ULong, default: ConfigType.IntCmdLine, what: () -> String): ULong =
    if (allocatedSpace > 0UL) {
        allocatedSpace
    } else {
        default.get().toULong().also { sbfLogger.warn { "TAC allocation of unknown size: fixing $it bytes for ${what()}" } }
    }
