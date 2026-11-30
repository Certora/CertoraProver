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

package sbf.cfg

import sbf.callgraph.SolanaFunction
import sbf.disassembler.SbfRegister
import datastructures.stdcollections.*

/**
 * `r0 := __rust_realloc(r1 = ptr, r2 = old_size, r3 = align, r4 = new_size)` becomes an allocation of `new_size`
 * bytes followed by a copy of the first `min(old_size, new_size)` bytes of `ptr`:
 * ```
 *   r5 := r1
 *   r1 := r4
 *   r4 := select(r2 <= r1, r2, r1)
 *   r2 := r3
 *   r0 := __rust_alloc(r1, r2)
 *   r1 := r0
 *   r2 := r5
 *   r3 := r4
 *   sol_memcpy_(r1, r2, r3)
 *   r0 := r1
 * ```
 * The old block is not freed, as for `__rust_dealloc`. r1 to r5 are caller-saved, so the call may clobber them.
 */
fun expandReallocCalls(cfg: MutableSbfCFG) {
    for (block in cfg.getMutableBlocks().values) {
        val remap = block.getLocatedInstructions()
            .filter { (it.inst as? SbfInstruction.Call)?.isReallocFn() == true }
            .associateWith { expandRealloc(it.inst.metaData) }
        if (remap.isNotEmpty()) {
            block.replaceInstructions(remap)
        }
    }
}

private fun expandRealloc(metaData: MetaData): List<SbfInstruction> {
    val r0 = Value.Reg(SbfRegister.R0)
    val r1 = Value.Reg(SbfRegister.R1)
    val r2 = Value.Reg(SbfRegister.R2)
    val r3 = Value.Reg(SbfRegister.R3)
    val r4 = Value.Reg(SbfRegister.R4)
    val r5 = Value.Reg(SbfRegister.R5)
    fun mov(dst: Value.Reg, src: Value.Reg) = SbfInstruction.Bin(BinOp.MOV, dst, src, is64 = true, metaData = metaData)
    return listOf(
        mov(r5, r1),
        mov(r1, r4),
        SbfInstruction.Select(r4, Condition(CondOp.LE, r2, r1), r2, r1, metaData),
        mov(r2, r3),
        SbfInstruction.Call(name = "__rust_alloc", metaData = metaData),
        mov(r1, r0),
        mov(r2, r5),
        mov(r3, r4),
        SolanaFunction.toCallInst(SolanaFunction.SOL_MEMCPY, metaData),
        mov(r0, r1)
    )
}
