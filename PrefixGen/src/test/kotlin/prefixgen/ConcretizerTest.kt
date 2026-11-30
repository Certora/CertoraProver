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

import bridge.types.PrimitiveType
import bridge.types.SolidityTypeDescription
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import prefixgen.CodeGen.pp
import prefixgen.data.SimpleSolidityAst
import prefixgen.data.SimpleValue
import prefixgen.data.VarDef
import spec.cvlast.typedescriptors.EVMTypeDescriptor
import utils.ModZm.Companion.from2s

/**
 * Checks the decoding of counterexamples against the expectation files next to each fixture. The expectations were
 * computed by a separate implementation that decodes the calldata with its own ABI reader:
 * - `calls`: method, sighash, effective sender, argument and return identifiers of each call;
 * - `fresh`: the value of each binding to a fresh input (integers in decimal, everything else as `0x` hex);
 * - `aliases`: the expression each aliasing binding uses;
 * - `array_lines`: the statements that build the dynamic array arguments.
 */
class ConcretizerTest {
    companion object {
        /**
         * A static input struct; a `bytes` field (dynamic struct) with return values; a choice between a fresh
         * value and an alias; a `bytes` field with dynamic array arguments, also with a calldata variant that
         * chooses non-empty arrays.
         */
        @JvmStatic
        fun fixtures() = listOf("static_struct", "bytes_and_returns", "alias_choice", "bytes_and_arrays", "bytes_and_longer_arrays")
    }

    private fun expected(name: String) = Json.parseToJsonElement(
        Fixtures.path("leaves/$name.expected.json").toFile().readText()
    ).jsonObject

    private fun concretize(name: String, binding: Concretizer.Binding): Concretizer.Concretization {
        val leaf = Fixtures.leaf(name)
        return Concretizer.concretize(Fixtures.resumeData(leaf), Fixtures.calldata(leaf), binding)
    }

    /**
     * The value of [f] in the notation of the expectation files.
     */
    private fun normalized(f: Concretizer.FreshValue): String {
        val v = f.value
        if(v is SimpleValue.HexString) {
            return "0x" + v.hexString.lowercase()
        }
        val w = v as SimpleValue.Word
        return when(val ty = f.ty) {
            is SolidityTypeDescription.Contract -> "0x" + w.hexString.substring(24).lowercase()
            is SolidityTypeDescription.Primitive -> when(val d = ty.toDescriptor()) {
                is EVMTypeDescriptor.UIntK -> w.toBigInt().toString()
                is EVMTypeDescriptor.IntK -> w.toBigInt().from2s().toString()
                is EVMTypeDescriptor.BytesK -> "0x" + w.hexString.substring(0, 2 * d.bytewidth).lowercase()
                EVMTypeDescriptor.address -> "0x" + w.hexString.substring(24).lowercase()
                EVMTypeDescriptor.bool -> (w.toBigInt().signum() != 0).toString()
                else -> fail("unexpected fresh value type $ty")
            }
            else -> fail("unexpected fresh value type $ty")
        }
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    fun decodesLikeTheReference(name: String) {
        val exp = expected(name)
        val c = concretize(name, Concretizer.Binding.LOCAL)

        val expCalls = exp["calls"]!!.jsonArray.map { it.jsonObject }
        assertEquals(expCalls.size, c.calls.size, "number of calls")
        for((e, call) in expCalls.zip(c.calls)) {
            assertEquals(e["contract"]!!.jsonPrimitive.content, call.contract)
            assertEquals(e["method"]!!.jsonPrimitive.content, call.functionName)
            assertEquals(e["sighash"]!!.jsonPrimitive.content, call.sighash)
            assertEquals(e["sender"]!!.jsonPrimitive.content, call.sender, "sender of ${call.functionName}")
            assertEquals(e["args"]!!.jsonArray.map { it.jsonPrimitive.content }, call.args)
            assertEquals(e["returns"]!!.jsonArray.map { it.jsonPrimitive.content }, call.returns)
        }

        val expFresh = exp["fresh"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(expFresh, c.freshValues.associate { it.boundId to normalized(it) })

        val expAliases = exp["aliases"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(expAliases, c.aliasChoices.mapValues { it.value.apply() })

        val expArrayLines = exp["array_lines"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(expArrayLines, c.lines.filter { it in expArrayLines.toSet() })
    }

    /**
     * Every identifier the replay uses is declared before it is used, by a local declaration or a storage
     * variable, and no assignment is malformed.
     */
    @ParameterizedTest
    @MethodSource("fixtures")
    fun storageFormDeclaresEverything(name: String) {
        val data = Fixtures.resumeData(Fixtures.leaf(name))
        val c = concretize(name, Concretizer.Binding.STORAGE)
        assertEquals("{", c.lines.first())
        assertEquals("}", c.lines.last())
        assertTrue(c.lines.none { "= =" in it }, "malformed assignment in ${c.lines}")
        for(f in c.freshValues) {
            assertTrue(VarDef(f.ty, f.boundId) in c.storageVars, "${f.boundId} is not a storage variable")
            assertTrue("${f.boundId} = ${Concretizer.literal(f.value, f.ty)};" in c.lines)
        }
        for(a in data.ast) {
            when(a) {
                is SimpleSolidityAst.BindMust -> assertTrue(
                    "${a.ty.pp()} ${a.boundId} = ${c.aliasChoices[a.boundId]!!.apply()};" in c.lines,
                    "${a.boundId} is not declared"
                )
                is SimpleSolidityAst.BindInputChoice -> c.aliasChoices[a.boundId]?.let { alias ->
                    assertTrue("${a.ty.pp()} ${a.boundId} = ${alias.apply()};" in c.lines, "${a.boundId} is not declared")
                }
                is SimpleSolidityAst.FunctionCall -> assertTrue("vm.prank(${a.asSender.rawId});" in c.lines)
                else -> { }
            }
        }
        /**
         * Return values are kept only when a later binding aliases them.
         */
        val aliased = c.aliasChoices.values.map { it.id }.toSet()
        for(call in c.calls) {
            assertTrue(call.returns.all { it in aliased })
        }
    }

    @Test
    fun localFormBindsAllReturnValues() {
        val c = concretize("bytes_and_returns", Concretizer.Binding.LOCAL)
        assertEquals(listOf(listOf("returnVal2"), listOf("returnVal9"), listOf("returnVal18")), c.calls.map { it.returns })
        assertTrue(c.lines.any { it.matches(Regex("bytes memory returnVal2 = \\w+\\.op1\\(boundVar1\\);")) }, "${c.lines}")
        assertTrue(c.storageVars.isEmpty())
    }

    @Test
    fun literalsAvoidChecksummedAddressLiterals() {
        val word = SimpleValue.Word("000000000000000000000000" + "ab".repeat(20))
        assertEquals(
            "address(uint160(0x00${"ab".repeat(20)}))",
            Concretizer.literal(word, SolidityTypeDescription.Primitive(PrimitiveType.address))
        )
        assertEquals(
            "Token(address(uint160(0x00${"ab".repeat(20)})))",
            Concretizer.literal(word, SolidityTypeDescription.Contract("Token"))
        )
        val bytesWord = SimpleValue.Word("cd".repeat(20) + "00".repeat(12))
        assertEquals(
            "bytes20(hex\"${"cd".repeat(20)}\")",
            Concretizer.literal(bytesWord, SolidityTypeDescription.Primitive(PrimitiveType.bytes20))
        )
        val negative = SimpleValue.Word("f".repeat(64))
        assertEquals("int8(-1)", Concretizer.literal(negative, SolidityTypeDescription.Primitive(PrimitiveType.int8)))
        assertEquals("string(hex\"ff00\")", Concretizer.literal(SimpleValue.HexString(2, "ff00"), SolidityTypeDescription.StringType()))
    }
}
