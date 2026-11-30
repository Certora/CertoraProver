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

package move

import analysis.CommandWithRequiredDecls.Companion.mergeMany
import datastructures.stdcollections.*
import config.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import tac.*
import tac.generation.*
import utils.*
import vc.data.*

/**
    Provides support for hashing for CVLM "ghost" and "hash" functions.
 */
object CvlmHash {
    /**
        We create a separate hash family for each hash (or ghost) function.  Hopefully this eases the burden on the
        solvers, since they don't need to reason about all hash functions as a group.
     */
    @KSerializable
    private data class FunctionHashFamily(val function: MoveFunctionName) : HashFamily.CvlmHashFamily() {
        override fun toString() = "cvlm_hash_fun_${function.toVarName()}"
    }

    /**
        Used for hashing individual (complex) arguments of a function call, before hashing the whole set of arguments.
     */
    @KSerializable
    private data class ArgumentHashFamily(val function: MoveFunctionName) : HashFamily.CvlmHashFamily() {
        override fun toString() = "cvlm_hash_arg_${function.toVarName()}"
    }

    // Type IDs so hashes can include the type arguments of the function.  The key is the type (for nongeneric types)
    // or the type name (for generic types).  Rules are compiled concurrently, so IDs must come from an atomic counter;
    // the map's size is not a unique ID when different keys are inserted at the same time.
    private val rawTypeIds = ConcurrentHashMap<Any, Int>()
    private val nextRawTypeId = AtomicInteger()
    private fun rawTypeId(key: Any) = rawTypeIds.computeIfAbsent(key) { nextRawTypeId.getAndIncrement() }

    private class CachedTypeId(
        private val type: MoveType.Value,
        private val idExpr: TACExpr
    ) : SummarizationContext.Initializer() {
        val id = TACSymbol.Var("tacMvTypeId!${type.symNameExt()}", Tag.Bit256)
        override fun initialize() = mergeMany(
            assign(id) { idExpr },
            MoveCallTrace.recordTypeId(type, id)
        )
        override fun equals(other: Any?) = when {
            other === this -> true
            other !is CachedTypeId -> false
            type != other.type -> false
            else -> {
                // It's illegal for a program to define two different type IDs for the same type.  Let's fail early
                // here if that happens.
                check(idExpr == other.idExpr) {
                    "CachedTypeId equality with different expressions: $idExpr vs ${other.idExpr}"
                }
                true
            }
        }
        override fun hashCode() = type.hashCode()
    }

    /**
        Gets an expression giving an ID for the given type.  For deterministic types, this is a fixed ID, which we
        will record in the call trace.  For nondet types, we indirect though MOVE_NONDET_TYPE_EQUIV so the solver
        can choose an ID, which may or may not be one of the IDs we assigned to a deterministic type.
     */
    context(SummarizationContext)
    fun typeId(type: MoveType.Value): TACExpr {
        val hash = when {
            type is MoveType.Nondet -> {
                TACExpr.Select(
                    base = TACKeyword.MOVE_NONDET_TYPE_EQUIV.toVar().ensureHavocInit().asSym(),
                    loc = type.id.asTACExpr
                )
            }
            type is MoveType.Datatype && type.typeArguments.isNotEmpty() -> {
                // Generic type: get an id for the type name, and hash it with the type parameter ids
                // We need this hashing so that if e.g. `Foo` == `Nondet(1)`, then `Bar<Foo>` == `Bar<Nondet(1)>`
                val argIds = type.typeArguments.map { typeId(it) }
                val typeNameId = rawTypeId(type.name).asTACExpr
                TACExpr.SimpleHash(
                    length = (1 + argIds.size).asTACExpr,
                    args = listOf(typeNameId) + argIds,
                    hashFamily = HashFamily.MoveTypeId
                )
            }
            else -> {
                // Non-generic type: just get the id for the type, and hash it
                TACExpr.SimpleHash(
                    length = 1.asTACExpr,
                    args = listOf(rawTypeId(type).asTACExpr),
                    hashFamily = HashFamily.MoveTypeId
                )
            }
        }
        val cached = CachedTypeId(type, hash)
        ensureInit(cached)
        return cached.id.asSym()
    }

    /**
        Generates TAC code to hash the arguments of the given [call] into [dst].
     */
    context(SummarizationContext)
    fun hashArguments(dst: TACSymbol.Var, call: MoveCall, skipFirstArg: Boolean = false): MoveCmdsWithDecls {
        return hashArguments(dst, call.callee.name, call.callee.typeArguments, call.args, skipFirstArg)
    }

    context(SummarizationContext)
    fun hashArguments(
        dst: TACSymbol.Var,
        name: MoveFunctionName,
        typeArguments: List<MoveType.Value>,
        args: List<TACSymbol.Var>,
        skipFirstArg: Boolean = false
    ): MoveCmdsWithDecls {
        val hashArgs = mutableListOf<TACExpr>()

        // Add any type arguments to the hash
        hashArgs.addAll(typeArguments.map { typeId(it) })

        // Unwrap any reference arguments to get the values
        val unwrappedArgs = mutableListOf<TACSymbol.Var>()
        val unwrapArgs = mergeMany(
            args.letIf(skipFirstArg) { it.drop(1) }.mapNotNull {
                when (val tag = it.tag) {
                    is MoveTag.Ref -> {
                        // Unwrap references to get the value
                        val unwrapped = TACKeyword.TMP(tag.refType.toTag(), "unwrapped")
                        unwrappedArgs.add(unwrapped)
                        TACCmd.Move.ReadRefCmd(
                            dst = unwrapped,
                            ref = it
                        ).withDecls(unwrapped)
                    }
                    else -> {
                        // Non-reference arguments can be used directly
                        unwrappedArgs.add(it)
                        null
                    }
                }
            }
        )

        // Simplify the value arguments by first hashing any complex values (structs, vectors) individually
        val hashComplexArgs = mergeMany(
            unwrappedArgs.mapNotNull {
                when (it.tag) {
                    is MoveTag -> {
                        val simplified = TACKeyword.TMP(Tag.Bit256, "simplified")
                        hashArgs.add(simplified.asSym())
                        TACCmd.Move.HashCmd(
                            dst = simplified,
                            loc = it,
                            hashFamily = ArgumentHashFamily(name)
                        ).withDecls(simplified)
                    }
                    else -> {
                        // Non-complex arguments can be used directly
                        hashArgs.add(it.asSym())
                        null
                    }
                }
            }
        )

        // Finally, hash the simplified values together to get the final hash
        return mergeMany(
            unwrapArgs,
            hashComplexArgs,
            assign(dst) {
                SimpleHash(
                    hashArgs.size.asTACExpr,
                    hashArgs,
                    FunctionHashFamily(name)
                )
            }
        )
    }
}
