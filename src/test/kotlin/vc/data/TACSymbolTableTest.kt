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

package vc.data

import com.certora.collect.*
import datastructures.stdcollections.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import spec.cvlast.CVLType
import tac.MetaKey
import tac.Tag

class TACSymbolTableTest {
    private val vBits = TACSymbol.Var("v", Tag.Bit256)
    private val vBool = TACSymbol.Var("v", Tag.Bool)
    private val vBoolAt3 = TACSymbol.Var("v", Tag.Bool, callIndex = 3)
    private val w = TACSymbol.Var("w", Tag.Bit256)

    @Test
    fun fullCheckFindsClash() {
        assertThrows<IllegalStateException> { TACSymbolTable(vBits, vBool) }
        assertThrows<IllegalStateException> { TACSymbolTable.withVars(setOf(vBits, w, vBool)) }
        assertDoesNotThrow { TACSymbolTable(vBits, vBoolAt3, w) }
        assertDoesNotThrow { TACSymbolTable.withVars(setOf(vBits, vBoolAt3, w)) }
        val table = TACSymbolTable(vBits, w)
        assertEquals(setOf(vBool, w), table.copy(vars = treapSetOf(vBool, w)).vars)
    }

    @Test
    fun equalityIsByContents() {
        val table = TACSymbolTable(vBits, w)
        assertEquals(table, TACSymbolTable(w, vBits))
        assertEquals(table.hashCode(), TACSymbolTable(w, vBits).hashCode())
        assertEquals(table, table.copy())
        assertNotEquals(table, TACSymbolTable(vBits))
    }

    @Test
    fun incrementalCheckFindsClash() {
        val table = TACSymbolTable(vBits, vBoolAt3)
        assertThrows<IllegalStateException> { table.mergeDecls(setOf(w, vBool)) }
        assertThrows<IllegalStateException> { table.merge(TACSymbolTable(vBool)) }
        assertThrows<IllegalStateException> { TACSymbolTable(vBool).merge(table) }
        assertEquals(setOf(vBits, vBoolAt3, w), table.mergeDecls(setOf(w, vBits)).vars)
        assertEquals(setOf(vBits, vBoolAt3, w), table.merge(TACSymbolTable(w)).vars)
    }

    private fun program(vararg vars: TACSymbol.Var) =
        TACProgramBuilder { nop }.code.let { code ->
            code.copy(symbolTable = TACSymbolTable.withVars(vars.toSet()))
        }

    @Test
    fun patchingFindsClash() {
        val code = program(vBits, w)
        assertThrows<IllegalStateException> { code.patching { it.addVarDecl(vBool) } }
        assertThrows<IllegalStateException> {
            code.patching { it.replaceVarDecl(w, TACSymbol.Var("v", Tag.Int)) }
        }
        // replacing a var by one of the same name is not a clash, as the old one is gone
        assertEquals(
            setOf(vBool, w),
            code.patching { it.replaceVarDecl(vBits, vBool) }.symbolTable.vars
        )
        assertEquals(setOf(vBits, vBoolAt3, w), code.patching { it.addVarDecl(vBoolAt3) }.symbolTable.vars)
    }

    private fun uf(name: String, returnSort: Tag) =
        FunctionInScope.UF(
            name = name,
            paramSorts = listOf(),
            returnSort = returnSort,
            cvlResultType = CVLType.PureCVLType.Primitive.Bool,
            cvlParamTypes = listOf(),
            declarationName = name,
        )

    @Test
    fun addUfDeclaresItsVar() {
        val g = uf("g", Tag.Bool)
        val patched = program(vBits).patching { it.addUf(g) }
        assertEquals(setOf(vBits, TACSymbol.Var("g", Tag.Bool)), patched.symbolTable.vars)
        assertTrue(g in patched.symbolTable.uninterpretedFunctions())
    }

    @Test
    fun varResolverReturnsStoredKeywordVars() {
        val key = MetaKey<String>("test.var.resolver")
        val address = TACKeyword.ADDRESS.toVar(3).withMeta(key, "stored")
        val callerOtherCall = TACKeyword.CALLER.toVar(4)
        val table = TACSymbolTable(address, callerOtherCall, TACKeyword.CALLER.toVar())
        val resolver = VarResolver(table, 3)
        assertSame(address, resolver.address)
        assertTrue(key in resolver.address.meta)
        // not in the table, so a fresh var of the keyword
        assertEquals(TACKeyword.CALLER.toVar(3), resolver.caller)
        assertNotSame(callerOtherCall, resolver.caller)
        // a keyword var with another tag is still found
        val timestampAsInt = TACSymbol.Var(TACKeyword.TIMESTAMP.getName(), Tag.Int, callIndex = 3)
        assertSame(timestampAsInt, VarResolver(TACSymbolTable(timestampAsInt), 3).timestamp)
    }
}
