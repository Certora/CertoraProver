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

import compiler.SourceSegment
import utils.*
import datastructures.stdcollections.*
import sbf.dwarf.DWARFCfgEdgeLabel
import vc.data.GeneratedAssertKind

class MetaData private constructor(private val meta: Map<MetaKey<*>, Any>) {
    constructor(): this(mutableMapOf())

    fun<T> getVal(key: MetaKey<T>): T? = meta[key]?.uncheckedAs()

    internal val entries get() = meta.entries

    operator fun<T> plus(entry: Pair<MetaKey<T>, T>): MetaData {
        return MetaData(meta.plus(entry.uncheckedAs<Pair<MetaKey<*>, Any>>()))
    }

    operator fun<T> minus(key: MetaKey<T>): MetaData {
        return MetaData(meta.minus(key))
    }

    companion object {
        operator fun<T> invoke(entry: Pair<MetaKey<T>, T>): MetaData {
            return MetaData(mutableMapOf(entry.uncheckedAs()))
        }
    }
}

object SbfMeta {
    // These keys have relevant values
    val COMMENT = MetaKey<String>("comment")
    // unique identified to the inlined call
    val CALL_ID = MetaKey<ULong>("call_id")
    // name of the inlined function
    val INLINED_FUNCTION_NAME = MetaKey<String>("inlined_function_name")
    // number of instructions of the inlined function before any slicing/optimization
    val INLINED_FUNCTION_SIZE = MetaKey<ULong>("inlined_function_size")
    // mangled name of called function
    val MANGLED_NAME = MetaKey<String>("mangled_name")
    // number of registers used by the call
    val KNOWN_ARITY = MetaKey<Int>("external_function_arity")
    // Address of the instruction
    val SBF_ADDRESS = MetaKey<ULong>("sbf_bytecode_address")
    // Tag to be consumed by calltrace function
    val STICKY_TAG = MetaKey<String>("tag")
    val SBF_DWARF_DEBUG_ANNOTATIONS = MetaKey<List<DWARFCfgEdgeLabel>>("sbf_debug_edge_annotation")
    // The value is true if the loaded register affects the control flow of the program
    val LOADED_AS_NUM_FOR_PTA = MetaKey<Boolean>("loaded_as_number_for_pta")
    //  Promoted overflow check condition
    val PROMOTED_OVERFLOW_CHECK = MetaKey<Condition>("promoted_overflow_check")
    // The MOV instruction sets the address of a global variable to a register
    val SET_GLOBAL = MetaKey<String>("set_global")
    // If a call to a function is mocking a call to another function, this is the original function
    val MOCK_FOR = MetaKey<String>("mock_for")
    // for source line information coming from CVLR.
    val CVLR_RANGE = MetaKey<Range.Range>("cvlr.range")
    // contains source file and range information from debug symbols
    val SOURCE_SEGMENT = MetaKey<SourceSegment>("src_segment")
    // the load of 8 bytes does match the bytes written by last store
    // which was at the same offset but with width N
    val MISMATCHED_LOAD = MetaKey<Int>("mismatched_load")
    // a narrow load (width 1/2/4) whose previous store at the same offset was likely
    // wider (value N is the inferred store width); used to widen the load.
    val WIDER_STORED_LOAD = MetaKey<Int>("wider_stored_load")
    // These keys have empty strings as values. The values are irrelevant
    val HINT_OPTIMIZED_WIDE_STORE =  MetaKey<Unit>("hint_optimized_wide_store")
    val MEMCPY_PROMOTION = MetaKey<Unit>("promoted_memcpy")
    val MATH_PROMOTION = MetaKey<Unit>("math_promotion")
    val MEMCPY_ZEXT_PROMOTION = MetaKey<Unit>("promoted_memcpy_zext")
    val MEMCPY_TRUNC_PROMOTION = MetaKey<Unit>("promoted_memcpy_trunc")
    val MEMSET_PROMOTION = MetaKey<Unit>("promoted_memset")
    val UNHOISTED_STORE = MetaKey<Unit>("unhoisted_store")
    val UNHOISTED_LOAD = MetaKey<Unit>("unhoisted_load")
    val UNHOISTED_MEMCPY = MetaKey<Unit>("unhoisted_memcpy")
    val UNHOISTED_MEMCMP = MetaKey<Unit>("unhoisted_memcmp")
    val LOWERED_SELECT = MetaKey<Unit>("lowered_select")
    // On a select a removed diamond made: the address of the assignment whose value it takes when its condition is
    // true (a constant definition folded into it) or false (the false arm's assignment)
    val SELECT_TRUE_ADDRESS = MetaKey<ULong>("select_true_address")
    val SELECT_FALSE_ADDRESS = MetaKey<ULong>("select_false_address")
    val REMOVED_MEMMOVE = MetaKey<Unit>("sol_memmove_")
    val LOWERED_ASSUME = MetaKey<Unit>("lowered_assume")
    val LOWERED_OR = MetaKey<Unit>("lowered_or")
    val UNREACHABLE_FROM_COI = MetaKey<Unit>("unreachable_from_coi")
    val SAFE_MATH = MetaKey<Unit>("safe_math")
    // the call's stack-passed arguments have been loaded into registers by `lowerMuloti4Calls`
    val MULOTI4_LOWERED = MetaKey<Unit>("muloti4_lowered")
    val NARROWED_LOAD = MetaKey<Unit>("narrowed_load")
    // the assert comes from an assertion of the user, and not from one that the Prover inserted itself
    val USER_ASSERT = MetaKey<Unit>("user_assert")
    // the kind of an assert that the Prover inserted itself, lowered to [vc.data.TACMeta.GENERATED_ASSERT_KIND]
    val GENERATED_ASSERT_KIND = MetaKey<GeneratedAssertKind>("generated_assert_kind")
}

data class MetaKey<T>(val name: String)

operator fun MetaKey<Unit>.invoke() = this to Unit

fun toString(metaData: MetaData): String {
    val strB = StringBuilder()

    metaData.getVal(SbfMeta.COMMENT)?.let {
        strB.append(" /*$it*/")
    }
    for ((k, v) in metaData.entries) {
        when (k) {
            SbfMeta.HINT_OPTIMIZED_WIDE_STORE,
            SbfMeta.MEMCPY_PROMOTION,
            SbfMeta.MEMCPY_ZEXT_PROMOTION,
            SbfMeta.MEMCPY_TRUNC_PROMOTION,
            SbfMeta.MEMSET_PROMOTION,
            SbfMeta.UNHOISTED_STORE, SbfMeta.UNHOISTED_LOAD,
            SbfMeta.UNHOISTED_MEMCPY, SbfMeta.UNHOISTED_MEMCMP,
            SbfMeta.LOWERED_SELECT, SbfMeta.LOWERED_OR, SbfMeta.LOADED_AS_NUM_FOR_PTA,
            SbfMeta.REMOVED_MEMMOVE,
            SbfMeta.SAFE_MATH, SbfMeta.SET_GLOBAL, SbfMeta.NARROWED_LOAD,
            SbfMeta.MULOTI4_LOWERED,
            SbfMeta.MATH_PROMOTION -> {
                strB.append(" /*${k.name}*/")
            }
            SbfMeta.CALL_ID,
            SbfMeta.INLINED_FUNCTION_NAME, SbfMeta.INLINED_FUNCTION_SIZE,
            SbfMeta.MISMATCHED_LOAD,
            SbfMeta.WIDER_STORED_LOAD -> {
                strB.append(" /*${k.name}=${v}*/")
            }
            SbfMeta.SBF_ADDRESS -> {
                val address: ULong = v.uncheckedAs()
                strB.append(" /* 0x${address.toString(16)} */")
            }
            SbfMeta.LOWERED_ASSUME -> {}
            SbfMeta.KNOWN_ARITY -> {}
            SbfMeta.UNREACHABLE_FROM_COI -> {}
            SbfMeta.COMMENT -> {}
            SbfMeta.PROMOTED_OVERFLOW_CHECK -> {
                val cond: Condition = v.uncheckedAs()
                strB.append(" /*${k.name}: $cond*/")
            }
            SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS -> {
                metaData.getVal(SbfMeta.SBF_DWARF_DEBUG_ANNOTATIONS)?.let { scopeEnds ->
                    strB.append(scopeEnds.filter { it.persist }.joinToString("\n"))
                }
            }
            SbfMeta.MANGLED_NAME -> {}
            SbfMeta.CVLR_RANGE -> {}
            SbfMeta.SELECT_TRUE_ADDRESS, SbfMeta.SELECT_FALSE_ADDRESS -> {}
        }
    }
    return strB.toString()
}
