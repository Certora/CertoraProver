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
import bridge.types.PrimitiveType
import bridge.types.SolidityTypeDescription
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prefixgen.CodeGen.storagePP
import prefixgen.FileUtils.deserialize
import prefixgen.FileUtils.serialize
import prefixgen.data.SimpleSolidityAst
import prefixgen.data.TaggedFile.Companion.into
import prefixgen.data.VarDef
import prefixgen.selection.Selector
import prefixgen.selection.SelectorGenerator
import java.io.File
import java.nio.file.Path

class ResumerTest {
    /**
     * Picks every method of the vocabulary at every level.
     */
    private val everything = object : SelectorGenerator {
        override fun selectorFor(universe: List<Method>): Selector = Selector { _, _, _ -> universe.asSequence() }
    }

    private fun vaultScene() = SequenceGenerator.SceneData(
        setupFile = Fixtures.path("vault.setup.txt").toString(),
        initialBinding = Fixtures.path("vault.bindings.json").toString(),
        sdcFile = Fixtures.path("vault.sdc.json").toString()
    )

    /**
     * The toy vault leaf, with its scene pointing at the toy vault's setup, bindings and SDC.
     */
    private fun vaultLeaf(dir: Path): File {
        val leaf = Fixtures.leaf("static_struct")
        val f = dir.resolve("leaf${TestCase.resumeExtension}").toFile()
        f.into<SequenceGenerator.ResumeData>().serialize(Fixtures.resumeData(leaf).copy(sceneData = vaultScene()))
        return f
    }

    private fun resume(dir: Path, depth: Int) = Resumer.resume(
        targetContractType = "Vault",
        resumeFile = vaultLeaf(dir).into(),
        calldata = Fixtures.calldata(Fixtures.leaf("static_struct")),
        mutationDataPath = dir.resolve("leaf${TestCase.mutateExtension}").toFile().into(),
        depth = depth,
        selector = everything,
        source = "leaf"
    ).toList().map { it as SequenceGenerator.Artifact }

    @Test
    fun concreteHarnessAtDepthZero(@TempDir dir: Path) {
        val artifact = resume(dir, 0).single()
        val data = artifact.data
        assertTrue(data.ast.isEmpty())
        /**
         * Nothing is left to fuzz: no input struct, and only the placeholder parameter that makes forge fuzz the test.
         */
        assertTrue(data.structIds.isEmpty())
        assertFalse("struct InputState" in artifact.solFile)
        assertEquals(
            listOf(VarDef(SolidityTypeDescription.Primitive(PrimitiveType.uint8), Compiler.placeholderParamName)),
            data.topLevelParams
        )
        assertTrue("uint8 ${Compiler.placeholderParamName}" in artifact.solFile)

        val setup = data.fixedPrefix.setup
        assertEquals("{", setup.first())
        assertEquals("}", setup.last())
        assertEquals(
            listOf(
                "boundVar1 = uint256(4097);",
                "address phantomRef2 = alice;",
                "vm.prank(phantomRef2);",
                "vault.deposit(boundVar1);",
                "boundVar5 = uint256(1000);",
                "address phantomRef6 = alice;",
                "vm.prank(phantomRef6);",
                "vault.withdraw(boundVar5);",
                "boundVar9 = true;",
                "address phantomRef10 = owner;",
                "vm.prank(phantomRef10);",
                "vault.setPaused(boundVar9);",
                "boundVar13 = uint16(5);",
                "address phantomRef14 = owner;",
                "vm.prank(phantomRef14);",
                "vault.setFee(boundVar13);"
            ),
            setup.filter { it != "{" && it != "}" }
        )
        assertEquals(setOf("boundVar1", "boundVar5", "boundVar9", "boundVar13"), data.fixedPrefix.storageVars.map { it.rawId }.toSet())
        for(vd in data.fixedPrefix.storageVars) {
            assertTrue("${vd.ty.storagePP()} ${vd.rawId};" in artifact.solFile, "${vd.rawId} not declared")
        }
        assertEquals(listOf("b6b55f25", "2e1a7d4d", "16c38b3c", "8e005553"), data.fixedPrefix.currCalls)
        assertEquals("leaf", data.fixedPrefix.source)

        val mutation = dir.resolve("leaf${TestCase.mutateExtension}").toFile().into<Mutator.RegenerationData>().deserialize()
        assertEquals(mapOf("inputField8" to true), mutation.selectedBools)
        assertEquals(setOf(1, 2), mutation.aliasSelectors.values.toSet())
    }

    @Test
    fun extensionsStartFromTheConcretePrefix(@TempDir dir: Path) {
        val artifacts = resume(dir, 1)
        assertEquals(setOf("deposit", "withdraw", "setFee", "setPaused", "pause"), artifacts.map { a ->
            a.data.ast.filterIsInstance<SimpleSolidityAst.FunctionCall>().single().functionName
        }.toSet())
        for(a in artifacts) {
            assertEquals(5, a.data.fixedPrefix.currCalls.size + a.data.ast.count { it is SimpleSolidityAst.FunctionCall })
            /**
             * The fresh values of the prefix are storage variables, so the new call may alias them.
             */
            val aliases = a.data.ast.flatMap { n ->
                when(n) {
                    is SimpleSolidityAst.BindInputChoice -> n.aliases?.aliases.orEmpty()
                    is SimpleSolidityAst.BindMust -> n.discriminator.aliases
                    else -> listOf()
                }
            }.map { it.id }
            assertTrue(aliases.none { it.startsWith("phantomRef") }, "a local of the prefix is offered as an alias: $aliases")
        }
    }
}
