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

import bridge.Method
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import prefixgen.data.SimpleSolidityAst
import prefixgen.data.TaggedFile.Companion.into
import prefixgen.selection.Selector
import prefixgen.selection.SelectorGenerator

/**
 * Generation on a synthetic contract `Box` with `fill(uint256[])` and `spawn(uint256) returns (address)`, set up
 * with four address bindings, so every sender must alias one of them.
 */
class SequenceGeneratorTest {
    private fun only(name: String) = object : SelectorGenerator {
        override fun selectorFor(universe: List<Method>): Selector =
            Selector { _, _, _ -> universe.asSequence().filter { it.name == name } }
    }

    private fun generate(method: String, depth: Int) = SequenceGenerator(
        setupCodeFile = Fixtures.path("box.setup.txt").toFile(),
        initialBindingFile = Fixtures.path("box.bindings.json").toFile().into(),
        sdcDataFile = Fixtures.path("box.sdc.json").toFile().into(),
        targetContractType = "Box",
        maxDepth = depth,
        generator = only(method)
    ).entry().toList().map { (it as SequenceGenerator.Artifact).data }

    @Test
    fun arrayElementsAreSeparateBindings() {
        val data = generate("fill", 1).single()
        val array = data.ast.filterIsInstance<SimpleSolidityAst.BindArray>().single()
        assertEquals(SequenceGenerator.maxArrayLen, array.elems.size)
        assertEquals(array.elems.size, array.elems.toSet().size, "elements ${array.elems}")
        val bound = data.ast.filterIsInstance<SimpleSolidityAst.BindInputChoice>().map { it.boundId }
        assertTrue(bound.containsAll(array.elems.map { it.rawId }))
    }

    @Test
    fun senderNeverAliasesTheReturnValueOfItsOwnCall() {
        for(data in generate("spawn", 2)) {
            val mustAliases = data.ast.filterIsInstance<SimpleSolidityAst.BindMust>().associate { it.boundId to it.discriminator }
            for(call in data.ast.filterIsInstance<SimpleSolidityAst.FunctionCall>()) {
                val own = call.binds.orEmpty().mapNotNull { it?.rawId }
                assertEquals(1, own.size)
                val candidates = mustAliases[call.asSender.rawId]!!.aliases.map { it.id }
                assertTrue(own.none { it in candidates }, "sender of a call may alias its return value: $candidates")
            }
            /**
             * The second sender may alias the first call's return value.
             */
            val calls = data.ast.filterIsInstance<SimpleSolidityAst.FunctionCall>()
            val firstReturn = calls.first().binds!!.single()!!.rawId
            assertTrue(firstReturn in mustAliases[calls.last().asSender.rawId]!!.aliases.map { it.id })
        }
    }
}
