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

package prefixgen

import bridge.types.SolidityTypeDescription
import datastructures.stdcollections.*
import prefixgen.CodeGen.pp
import prefixgen.data.*
import prefixgen.fuzzer.RunData
import spec.cvlast.typedescriptors.EVMTypeDescriptor
import utils.*
import utils.ModZm.Companion.from2s
import java.math.BigInteger

/**
 * Turns a fuzz test (its [SequenceGenerator.ResumeData]) and one counterexample calldata of that test into
 * straight-line Solidity that replays the sequence with the values the fuzzer chose.
 *
 * The calldata is decoded with [RunData.parseBindings], using the struct fields and top-level parameters that the
 * [Compiler] recorded in the resume data, so the decoding follows the layout of the generated test exactly.
 * Each [Discriminator] is resolved the way the compiled test resolves it ([Discriminator.getChosenAliasIndex]):
 * the raw value modulo (number of aliases + 1), where 0 selects the fresh input, and a choice of a variable that
 * is itself an alias falls back to the fresh input.
 *
 * Two output forms exist, see [Binding].
 */
object Concretizer {

    /**
     * How the replay declares the variables it binds.
     */
    enum class Binding {
        /**
         * For the [Resumer]: fresh input values and the return values that a later binding aliases become
         * storage variables of the fuzz contract (see [Concretization.storageVars]), so that extensions of the
         * sequence can alias them. Everything else is a local. The lines are wrapped in a block so that the locals
         * of one concrete segment do not stay on the stack of `bind()` while later segments run; no later segment
         * refers to them, as only storage variables are offered as aliases.
         */
        STORAGE,

        /**
         * Self-contained lines for pasting into a test function: every binding is a local declaration, and every
         * return value is bound.
         */
        LOCAL
    }

    /**
     * One external call of the replay. [sender] is the identifier the prank uses after alias resolution: for a
     * sender that aliases another variable this is the aliased variable, otherwise the sender's own fresh binding.
     * [args] are the pretty-printed argument expressions, [returns] the identifiers bound to return values.
     */
    data class ConcreteCall(
        val contract: String,
        val functionName: String,
        val sighash: String,
        val sender: Identifier,
        val args: List<String>,
        val returns: List<Identifier>
    )

    /**
     * A binding of [boundId] to the fresh input value [value] of type [ty] chosen by the fuzzer.
     */
    data class FreshValue(
        val boundId: Identifier,
        val ty: SolidityTypeDescription,
        val value: SimpleValue
    )

    /**
     * The result of [concretize]. [storageVars] is empty for [Binding.LOCAL]. [resolvedDiscriminators] maps each
     * discriminator to the chosen alias index (0 = fresh value), [aliasChoices] each binding that took an alias to
     * that alias, and [bindings] holds the decoded raw values by input id.
     */
    data class Concretization(
        val lines: List<String>,
        val storageVars: Set<VarDef>,
        val calls: List<ConcreteCall>,
        val freshValues: List<FreshValue>,
        val resolvedDiscriminators: Map<Discriminator, Int>,
        val aliasChoices: Map<Identifier, Alias>,
        val bindings: Map<String, SimpleValue>
    )

    /**
     * The Solidity literal for the raw [value] read for an input of type [valueType]. There is no distinction between
     * whether the input is an input state field or a top level value, they are intermixed in the decoded bindings
     * (see [RunData.Companion.parseBindings]).
     *
     * Addresses are written as `address(uint160(0x00...))`: a 40 digit hex literal must carry a valid EIP-55
     * checksum to compile, and the 42 digit form avoids the check. `bytesK` values use a hex string literal for the
     * same reason (a `bytes20` value is also 40 hex digits). Strings and bytes use hex string literals because the
     * fuzzer's strings are often not valid UTF-8.
     */
    fun literal(value: SimpleValue, valueType: SolidityTypeDescription): String {
        fun word(): SimpleValue.Word {
            check(value is SimpleValue.Word) { "Expected a word for a value of type $valueType, got $value" }
            return value
        }
        fun addressHex() = "0x00" + word().hexString.substring(12 * 2)
        return when(valueType) {
            is SolidityTypeDescription.UserDefined.ValueType,
            is SolidityTypeDescription.StaticArray,
            is SolidityTypeDescription.Mapping,
            is SolidityTypeDescription.Array,
            is SolidityTypeDescription.UserDefined.Struct,
            is SolidityTypeDescription.Function -> throw IllegalStateException("not a valid const type: $valueType")
            is SolidityTypeDescription.Contract -> "${valueType.contractName}(address(uint160(${addressHex()})))"
            is SolidityTypeDescription.PackedBytes -> {
                /**
                 * A lot the string/bytes bodies that foundry chooses are not valid utf-8 string, or are just ugly.
                 * Luckily, solidity has a "hex string literal" syntax, so we use that.
                 */
                check(value is SimpleValue.HexString)
                "hex\"" + value.hexString + "\""
            }
            is SolidityTypeDescription.StringType -> {
                check(value is SimpleValue.HexString)
                "string(hex\"" + value.hexString + "\")"
            }
            is SolidityTypeDescription.Primitive -> {
                val w = word()
                when(val desc = valueType.toDescriptor()) {
                    is EVMTypeDescriptor.EVMContractTypeDescriptor -> throw IllegalStateException("Expected to find it in contract case above")
                    is EVMTypeDescriptor.BytesK -> "${valueType.primitiveName.name}(hex\"${w.hexString.substring(0, desc.bytewidth * 2)}\")"
                    is EVMTypeDescriptor.EVMEnumDescriptor -> throw IllegalStateException("Should be caught in enum overrides")
                    is EVMTypeDescriptor.IntK -> "int${desc.bitwidth}(${w.toBigInt().from2s().toString(10)})"
                    is EVMTypeDescriptor.UIntK -> "uint${desc.bitwidth}(${w.toBigInt().toString(10)})"
                    is EVMTypeDescriptor.UserDefinedValueType -> throw IllegalStateException("not a valid const type")
                    EVMTypeDescriptor.address -> "address(uint160(${addressHex()}))"
                    EVMTypeDescriptor.bool -> if(w.toBigInt() == BigInteger.ZERO) { "false" } else { "true" }
                }
            }
            is SolidityTypeDescription.UserDefined.Enum -> throw IllegalStateException("Should have been caught in enum overrides")
        }
    }

    /**
     * Recursively pretty print an expression; matches the [Compiler]'s printing.
     */
    private fun SymExp.print(): String = when(this) {
        is SymExp.StaticArrayLiteral -> elems.joinToString(",", prefix = "[", postfix = "]") { elem ->
            elemTy + "(" + elem.print() + ")"
        }
        is SymExp.StructLiteral -> "$structName(${fields.joinToString(",\n") { it.print() }})"
        is SymExp.Symbol -> rawId
    }

    /**
     * Replay the [resumeData.ast][SequenceGenerator.ResumeData.ast] with the values decoded from [calldata] (hex,
     * without a leading `0x`). The [SequenceGenerator.ResumeData.fixedPrefix] is not part of the output; the
     * caller decides how to combine it with the new lines.
     */
    fun concretize(
        resumeData: SequenceGenerator.ResumeData,
        calldata: String,
        binding: Binding
    ): Concretization {
        val bindings = RunData.parseBindings(calldata, resumeData.structIds, resumeData.topLevelParams)

        /**
         * the discriminators used for potentially aliased variables.
         */
        val disc = resumeData.ast.associateNotNull { a ->
            when(a) {
                is SimpleSolidityAst.BindArray,
                is SimpleSolidityAst.BindEnum,
                is SimpleSolidityAst.FunctionCall,
                is SimpleSolidityAst.SemanticLine,
                is SimpleSolidityAst.Literal -> null
                is SimpleSolidityAst.BindMust -> a.boundId to a.discriminator
                is SimpleSolidityAst.BindInputChoice -> a.boundId `to?` a.aliases
            }
        }

        /**
         * Resolve the discriminators using the concrete bindings.
         * Recall that just because the discriminator for some variable == k > 0
         * that does not mean we use alias k - 1, as that referent may itself be an alias.
         * The "normalization" is handled by [Discriminator.getChosenAliasIndex].
         */
        val resolvedDisc = disc.values.associateWith {
            it.getChosenAliasIndex(valuation = bindings, disc)
        }

        fun Discriminator.resolve() = resolvedDisc[this]!!

        /**
         * The alias chosen by [d], or null if [d] chose the fresh value.
         */
        fun chosenAlias(d: Discriminator): Alias? {
            val sel = d.resolve()
            return if(sel == 0) { null } else { d.aliases[sel - 1] }
        }

        /**
         * Find out which alias selections were non-zero, and get the referenced IDs.
         */
        val usedAliases = disc.values.mapNotNullToSet { d -> chosenAlias(d)?.id }

        /**
         * The alias each aliasing binding resolved to; its id is the effective sender of a call.
         */
        val aliasChoices = disc.mapNotNull { (bound, d) -> chosenAlias(d)?.let { bound to it } }.toMap()

        /**
         * Compute the new storage variables to add to the [FixedPrefix],
         * and the new code to append.
         */
        val lines = mutableListOf<String>()
        val newStorageVars = mutableSetOf<VarDef>()
        val calls = mutableListOf<ConcreteCall>()
        val fresh = mutableListOf<FreshValue>()

        for(a in resumeData.ast) {
            when(a) {
                is SimpleSolidityAst.BindArray -> {
                    /**
                     * Get the concrete chosen length. No need for the array prototypes, we know the length so we
                     * can just "inline" allocate and initialize the array.
                     */
                    val len = bindings[a.lengthSym]!!.bounded(a.elems.size + 1)
                    lines.add("${a.elemType.pp()}[] memory ${a.rawId} = new ${a.elemType.pp()}[]($len);")
                    for(i in 0 ..< len) {
                        lines.add("${a.rawId}[$i] = ${a.elems[i].rawId};")
                    }
                }
                is SimpleSolidityAst.BindEnum -> {
                    /**
                     * Bind the symbolic name of the enum based off the chosen ordinal by foundry.
                     */
                    val ordinal = bindings[a.inputDiscriminator]!!.bounded(a.ty.enumMembers.size)
                    lines.add("${a.ty.qualifiedName} ${a.rawId} = ${a.ty.qualifiedName}.${a.ty.enumMembers[ordinal].name};")
                }
                is SimpleSolidityAst.BindInputChoice -> {
                    /**
                     * If this is a fresh input value, then we need to create a storage binding
                     * that our extended fuzz test can alias against.
                     * If, however, this binding is an alias, we can just create a binding
                     * local to the `bind` function.
                     */
                    val alias = a.aliases?.let(::chosenAlias)
                    if(alias != null) {
                        /**
                         * otherwise, use the alias syntax. NB that the referent identifier must be in scope;
                         * its either an extant storage variable, a prior "fresh value" which was just
                         * promoted to a new storage variable, OR a variable bound by a previous function call
                         * (in which case that variable has also been promoted to a storage var).
                         * In [Binding.LOCAL] all of these are locals declared earlier in the replay.
                         */
                        lines.add("${a.ty.pp()} ${a.boundId} = ${alias.apply()};")
                        continue
                    }
                    /**
                     * If a fresh value, get the syntax for the value chosen by foundry
                     */
                    val value = bindings[a.inputId]!!
                    fresh.add(FreshValue(a.boundId, a.ty, value))
                    val rhs = literal(value, a.ty)
                    when(binding) {
                        Binding.STORAGE -> {
                            newStorageVars.add(VarDef(a.ty, a.boundId))
                            lines.add("${a.boundId} = $rhs;")
                        }
                        Binding.LOCAL -> lines.add("${a.ty.pp()} ${a.boundId} = $rhs;")
                    }
                }
                is SimpleSolidityAst.BindMust -> {
                    /**
                     * A simpler version of the above bind case, no need to pretty print a value representation.
                     */
                    val alias = chosenAlias(a.discriminator)
                    check(alias != null) { "Must alias ${a.boundId} points to the fresh identifier" }
                    lines.add("${a.ty.pp()} ${a.boundId} = ${alias.apply()};")
                }
                /**
                 * perform the function call, and bind any aliased
                 * return values (all of them in [Binding.LOCAL]).
                 */
                is SimpleSolidityAst.FunctionCall -> {
                    /**
                     * Whether to bind the return value [vd] at all. In [Binding.STORAGE] only return values that
                     * a later binding aliases are kept (in storage, as future possible referents).
                     */
                    fun keep(vd: VarDef?) = vd != null && (binding == Binding.LOCAL || vd.rawId in usedAliases)

                    val postCallOps = mutableListOf<String>()
                    val binds = a.binds.orEmpty()
                    val lhs = if(binds.none(::keep)) {
                        ""
                    } else if(binds.size == 1) {
                        val vd = binds.single()!!
                        when(binding) {
                            Binding.STORAGE -> {
                                newStorageVars.add(vd)
                                "${vd.rawId} = "
                            }
                            Binding.LOCAL -> "${vd.asDecl} = "
                        }
                    } else {
                        binds.joinToString(", ", prefix = "(", postfix = ") = ") { vd ->
                            if(vd == null || !keep(vd)) {
                                "/* not bound */"
                            } else {
                                when(binding) {
                                    /**
                                     * If the return value here is used as a referent, add it to storage
                                     * as a future possible referent. Tuple assignment cannot target storage and
                                     * declare at once, so go through a local.
                                     */
                                    Binding.STORAGE -> {
                                        newStorageVars.add(vd)
                                        val bindName = "${vd.rawId}_Bind"
                                        postCallOps.add("${vd.rawId} = $bindName;")
                                        "${vd.ty.pp()} $bindName"
                                    }
                                    Binding.LOCAL -> vd.asDecl
                                }
                            }
                        }
                    }

                    /**
                     * pretty print the args.
                     */
                    val args = a.args.map { it.print() }
                    /**
                     * make the call, prank the selected sender, and call.
                     */
                    lines.add("vm.prank(${a.asSender.rawId});")
                    lines.add("$lhs${a.contract}.${a.functionName}(${args.joinToString(", ")});")
                    /**
                     * bind into storage.
                     */
                    lines.addAll(postCallOps)
                    calls.add(
                        ConcreteCall(
                            contract = a.contract,
                            functionName = a.functionName,
                            sighash = a.sighash,
                            sender = aliasChoices[a.asSender.rawId]?.id ?: a.asSender.rawId,
                            args = args,
                            returns = binds.mapNotNull { vd -> vd?.takeIf(::keep)?.rawId }
                        )
                    )
                }
                /**
                 * Literal lines explain the generated test (e.g. which argument is bound next); the replay leaves
                 * them out.
                 */
                is SimpleSolidityAst.Literal -> { }
                is SimpleSolidityAst.SemanticLine -> lines.add(a.line)
            }
        }
        return Concretization(
            lines = when(binding) {
                Binding.STORAGE -> listOf("{") + lines + "}"
                Binding.LOCAL -> lines
            },
            storageVars = newStorageVars,
            calls = calls,
            freshValues = fresh,
            resolvedDiscriminators = resolvedDisc,
            aliasChoices = aliasChoices,
            bindings = bindings
        )
    }
}
