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
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.int
import datastructures.stdcollections.*
import prefixgen.FileUtils.deserialize
import prefixgen.FileUtils.serialize
import prefixgen.data.*
import prefixgen.data.TaggedFile.Companion.into
import prefixgen.selection.SelectorGenerator
import utils.*
import java.math.BigInteger
import kotlin.io.path.createDirectory
import kotlin.io.path.exists

/**
 * Resumes a sequence with fixed choice of arguments taken from a fuzzer CEX.
 */
object Resumer {

    /**
     * Computes the new fixed prefix to add to the current test case which fixes the
     * choices of arguments to the fuzz test.
     *
     * For example, suppose our Fuzz test was (conceptually):
     * ```
     * contract FuzzTest {
     *     uint inputVar4;
     *     function bind() {
     *        inputVar4 = 5;
     *        myContract.foo(inputVar4);
     *     }
     *
     *     function testFuzz_interestingInputs(uint inputVar5) external {
     *         vm.assumeNoRevert();
     *         myContract.bar(inputVar5);
     *         vm.assertTrue(false);
     *     }
     * }
     * ```
     *
     * And foundry found that the choice of `inputVar5 == 16` led the `bar` call to not revert.
     * This function then updates the prefix in `bind()` to be:
     *
     * ```
     *   function bind() {
     *      inputVar4 = 5;
     *      myContract.foo(inputVar4);
     *      inputVar5 = 16;
     *      myContract.bar(inputVar5);
     *   }
     * ```
     *
     * And then begins generating fresh fuzz tests from the state reached via these
     * concrete args. This occasional "compaction" of the symbolic sequences to "concrete" prefixes is crucial
     * for the scalability of this exploration (I mean, probably).
     *
     * [targetContractType] the target contract type to exercise in [SequenceGenerator].
     * [resumeFile] the file containing the [prefixgen.SequenceGenerator.ResumeData].
     * [calldata] the calldata to interpret using the struct/param information in the referenced [prefixgen.SequenceGenerator.ResumeData]
     * [mutationDataPath] record which enums and alias discriminators were chosen in this counterexample represented by [calldata].
     * this [prefixgen.Mutator.RegenerationData] can be consumed by the [Mutator] to find different concrete arguments (in particular,
     * with different aliasing choices) for the same sequence.
     * [depth] the length of the new sequence to generate
     * [selector] the selector strategy to use for the new sequence.
     * [source] the path of the resumed test case relative to the root of the exploration tree, recorded as the
     * [FixedPrefix.source] of the new prefix; null outside an exploration.
     */
    fun resume(
        targetContractType: String,
        resumeFile: TaggedFile<SequenceGenerator.ResumeData>,
        calldata: String,
        mutationDataPath: TaggedFile<Mutator.RegenerationData>,
        depth: Int,
        selector: SelectorGenerator,
        source: String?
    ): Sequence<SequenceGenerator.ResumableArtifact> {
        val resumeData = resumeFile.deserialize()

        /**
         * The concrete replay of this test's sequence, with fresh values and aliased return values promoted to
         * storage so the extensions can alias them.
         */
        val concrete = Concretizer.concretize(resumeData, calldata, Concretizer.Binding.STORAGE)
        val bindings = concrete.bindings

        /**
         * the generator for the fuzz test extension
         */
        val generator = SequenceGenerator(
            resumeData.sceneData, targetContractType, depth, selector
        )

        /**
         * Record the choice of booleans and aliases for later reduction or mutation.
         */
        val mutationData = Mutator.RegenerationData(
            aliasSelectors = concrete.resolvedDiscriminators.mapKeys { it.key.discriminator },
            selectedBools = resumeData.structIds.filter { (ty, _) ->
                ty is SolidityTypeDescription.Primitive && ty.primitiveName == PrimitiveType.bool
            }.associate {
                it.rawId to ((bindings[it.rawId]!! as SimpleValue.Word).toBigInt() != BigInteger.ZERO)
            },
        )
        mutationDataPath.serialize(mutationData)

        val newSequence = resumeData.fixedPrefix.currCalls + resumeData.ast.mapNotNull {
            (it as? SimpleSolidityAst.FunctionCall)?.sighash
        }

        val storageVars = resumeData.fixedPrefix.storageVars + concrete.storageVars
        return generator.resume(
            idCounter = resumeData.counter,
            // Update the fixed prefix with new bindings, new code, and new function calls
            fixedPrefix = FixedPrefix(
                storageVars = storageVars,
                setup = resumeData.fixedPrefix.setup + concrete.lines,
                currCalls = newSequence,
                source = source
            ),
            imports = resumeData.importManager
        )
    }

    @JvmStatic
    fun main(args: Array<String>) {
        object : PrefixGenCommand("Resumer", "Resume a concrete sequence generated by the fuzzer") {
            val calldata by argument(
                help = "The raw calldata string of the CEX found by the fuzzer (without a leading 0x)"
            )

            val dataFile by argument(
                help = "The resume data json file. Usually has extension `.resume.json`"
            ).file(
                mustExist = true,
                canBeFile = true,
                canBeDir = false
            )

            val outputDirPath by argument(
                help = "The output directory into which to generate the extensions"
            ).file(
                mustExist = false,
                canBeFile = false,
                canBeDir = true
            )

            val mutationDataPath by argument(
                "mutationDataPath",
                help = "The file to record the key concrete values from the given CEX, for use in the Mutator command."
            ).file(
                canBeFile = true,
                mustExist = false,
                canBeDir = false
            )

            val depth by option(
                help = "The length of the extended sequences"
            ).int().default(3)

            override fun run() {
                val paths = outputDirPath.toPath()
                if(!paths.exists()) {
                    paths.createDirectory()
                }
                for((ind, r) in resume(
                    targetContractType = targetContract,
                    resumeFile = dataFile.into(),
                    calldata = calldata,
                    mutationDataPath = mutationDataPath.into(),
                    depth = depth,
                    selector = samplingStrategy,
                    source = null
                ).take(samples).withIndex()) {
                    r.saveToPath(paths.resolve("harness$ind").toAbsolutePath().toString())
                }
            }
        }.main(args)
    }
}
