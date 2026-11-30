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

import bridge.SingleDeployedContract
import bridge.types.SolidityTypeDescription
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.file
import com.github.ajalt.clikt.parameters.types.int
import datastructures.stdcollections.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import prefixgen.FileUtils.deserialize
import prefixgen.data.FixedPrefix
import prefixgen.data.InitialBinding
import prefixgen.data.TaggedFile.Companion.into
import utils.*
import java.io.File
import java.nio.file.Path
import kotlin.io.path.relativeTo

/**
 * Collects the states an exploration reached. The [Explorer] writes a tree of test cases (see [TestCase.walk]). A
 * test case is *completed* when the fuzzer found a counterexample that runs its whole sequence (see
 * [TestCase.isCompleted]); a *leaf* is a completed test case none of whose extensions was completed
 * ([TestCase.isLeaf]). For each leaf the harvester replays the sequence with the values of the counterexample, using
 * the same [Concretizer] that the [Resumer] uses, and records:
 *
 * - the calls (method, sighash, effective sender after alias resolution, arguments, bound return values) and the
 *   self-contained Solidity lines that replay them ([Concretizer.Binding.LOCAL]);
 * - the leaf's [TestCase.searchDepth];
 * - how many other leaves have the same sequence of (method, sender) pairs. Only the first leaf of each such
 *   sequence is kept, in order of decreasing depth, then by path.
 *
 * A leaf of a concrete exploration (`--concretization-depth` >= 0) starts with a fixed prefix built by the
 * [Resumer] from the counterexample of another test case, which the prefix records as its [FixedPrefix.source]. The
 * harvester follows these links and replays the whole chain, so the calls of the prefix are reported too.
 *
 * The vocabulary is computed by [SequenceGenerator.vocabularyExclusion], so it is exactly the set of methods the
 * exploration could call. Methods left out because of their arguments are listed with the reason, as these are the
 * ones a harness helper could make reachable.
 *
 * The output (schema `ti-states/3`) is meant for tools that pick interesting states to start tests from.
 */
@Suppress("ForbiddenMethodCall") // println for the summary, as in the other entry points
object Harvester {
    const val schema = "ti-states/3"

    @KSerializable
    data class CallRecord(
        val contract: String,
        val method: String,
        val sighash: String,
        val sender: String,
        val args: List<String>,
        val returns: List<String>
    )

    /**
     * A reached state: the replay of the leaf at [leaf] (relative to the root of the tree) and its [depth], the
     * [TestCase.searchDepth] of the leaf. [duplicates] counts the other leaves with the same calls and senders.
     */
    @KSerializable
    data class StateRecord(
        val id: Int,
        val leaf: String,
        val depth: Int,
        val calls: List<CallRecord>,
        val solidity: String,
        val duplicates: Int
    )

    @KSerializable
    data class OutsideVocabulary(
        val signature: String,
        val reason: String
    )

    @KSerializable
    data class Failure(
        val leaf: String,
        val error: String
    )

    @KSerializable
    data class States(
        val schema: String,
        val contract: String,
        val leaves: Int,
        val states: List<StateRecord>,
        @SerialName("methods_reached")
        val methodsReached: List<String>,
        @SerialName("methods_in_vocabulary")
        val methodsInVocabulary: List<String>,
        @SerialName("methods_never_reached")
        val methodsNeverReached: List<String>,
        @SerialName("methods_outside_vocabulary")
        val methodsOutsideVocabulary: Map<String, OutsideVocabulary>,
        val failures: List<Failure>
    )

    /**
     * A leaf that cannot be replayed, with a reason for the failure list.
     */
    class HarvestException(msg: String) : RuntimeException(msg)

    /**
     * The replay of a leaf: the self-contained Solidity [lines] and the [calls], over the whole chain of concrete
     * prefixes and the leaf's own sequence.
     */
    data class Replay(
        val lines: List<String>,
        val calls: List<Concretizer.ConcreteCall>
    )

    /**
     * The completed test cases whose counterexamples together replay [leaf], oldest first: [leaf] itself, after the
     * [FixedPrefix.source] of its prefix, after the source of that test case's prefix, and so on until a test case
     * whose prefix is empty. [byPath] maps the paths that [FixedPrefix.source] holds to the test cases of the tree.
     */
    fun prefixChain(leaf: TestCase, byPath: Map<String, TestCase>): List<TestCase> {
        val chain = ArrayDeque(listOf(leaf))
        var prefix = leaf.resumeData().fixedPrefix
        while(prefix.currCalls.isNotEmpty() || prefix.setup.isNotEmpty()) {
            val path = prefix.source ?: throw HarvestException("the concrete prefix does not record the test case it was built from")
            val source = byPath[path] ?: throw HarvestException("$path, the source of a concrete prefix, is not in the tree")
            if(source in chain) {
                throw HarvestException("the concrete prefixes from $path form a cycle")
            }
            if(!source.isCompleted()) {
                throw HarvestException("$path, the source of a concrete prefix, has no counterexample")
            }
            if(source.currentSequence() != prefix.currCalls) {
                throw HarvestException("the calls of $path differ from those of the concrete prefix built from it")
            }
            chain.addFirst(source)
            prefix = source.resumeData().fixedPrefix
        }
        return chain
    }

    /**
     * Replay [leaf] from the start of the exploration: concretize each test case of its [prefixChain] with its own
     * counterexample, in the self-contained [Concretizer.Binding.LOCAL] form, and join the results. A resumed
     * sequence continues the identifier numbering of its source (see [SequenceGenerator.ResumeData.counter]), so the
     * segments do not declare the same identifiers.
     */
    fun replay(leaf: TestCase, byPath: Map<String, TestCase>): Replay {
        val segments = prefixChain(leaf, byPath).map { t ->
            Concretizer.concretize(t.resumeData(), t.runData().calldata, Concretizer.Binding.LOCAL)
        }
        return Replay(
            lines = segments.flatMap { it.lines },
            calls = segments.flatMap { it.calls }
        )
    }

    /**
     * The result of replaying one leaf.
     */
    private sealed interface Outcome {
        val leaf: String

        data class Replayed(override val leaf: String, val depth: Int, val replay: Replay) : Outcome

        data class Failed(override val leaf: String, val error: String) : Outcome
    }

    fun harvest(
        outDir: Path,
        sdcs: Map<String, SingleDeployedContract>,
        initialBindings: Map<String, InitialBinding>,
        targetContract: String,
        maxLeaves: Int = 0
    ): States {
        val target = SequenceGenerator.findTargetContract(sdcs, targetContract)
        val vocabulary = sortedSetOf<String>()
        val outside = linkedMapOf<String, OutsideVocabulary>()
        for(m in target.methods) {
            when(val why = SequenceGenerator.vocabularyExclusion(m)) {
                null -> vocabulary.add(m.name)
                SequenceGenerator.VocabularyExclusion.STORAGE_ARGUMENT,
                SequenceGenerator.VocabularyExclusion.UNBUILDABLE_ARGUMENT -> outside[m.name] = OutsideVocabulary(
                    signature = m.getABIString(),
                    reason = why.reason
                )
                else -> { }
            }
        }
        val receivers = initialBindings.filterValues { b ->
            b.ty is SolidityTypeDescription.Contract && b.ty.contractName == targetContract
        }.keys

        fun TestCase.path() = testName.relativeTo(outDir).toString()
        val tree = TestCase.walk(outDir).toList()
        val byPath = tree.associateBy { it.path() }
        val allLeaves = tree.filter(TestCase::isLeaf).sortedWith(compareBy<TestCase> { -it.searchDepth }.thenBy { it.path() })
        val leaves = if(maxLeaves > 0) { allLeaves.take(maxLeaves) } else { allLeaves }

        val outcomes = leaves.map { leaf ->
            runCatching { replay(leaf, byPath) }.fold(
                onSuccess = { r ->
                    if(r.calls.none { it.contract in receivers }) {
                        Outcome.Failed(leaf.path(), "no call on the target")
                    } else {
                        Outcome.Replayed(leaf.path(), leaf.searchDepth, r)
                    }
                },
                onFailure = { e -> Outcome.Failed(leaf.path(), "${e::class.simpleName}: ${e.message}") }
            )
        }

        /**
         * One state per sequence of (method, sender) pairs, from its first leaf in the order above.
         */
        val states = outcomes.filterIsInstance<Outcome.Replayed>()
            .groupBy { o -> o.replay.calls.map { it.functionName to it.sender } }
            .values
            .mapIndexed { id, group ->
                val first = group.first()
                StateRecord(
                    id = id,
                    leaf = first.leaf,
                    depth = first.depth,
                    calls = first.replay.calls.map {
                        CallRecord(it.contract, it.functionName, it.sighash, it.sender, it.args, it.returns)
                    },
                    solidity = first.replay.lines.joinToString("\n"),
                    duplicates = group.size - 1
                )
            }
        val reached = states.flatMapTo(sortedSetOf()) { s ->
            s.calls.filter { it.contract in receivers }.map { it.method }
        }
        return States(
            schema = schema,
            contract = targetContract,
            leaves = leaves.size,
            states = states,
            methodsReached = reached.toList(),
            methodsInVocabulary = vocabulary.toList(),
            methodsNeverReached = vocabulary.filter { it !in reached },
            methodsOutsideVocabulary = outside,
            failures = outcomes.filterIsInstance<Outcome.Failed>().map { Failure(it.leaf, it.error) }
        )
    }

    @OptIn(ExperimentalSerializationApi::class)
    val json = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        encodeDefaults = true
    }

    @JvmStatic
    fun main(args: Array<String>) {
        object : CliktCommand("Harvester"), Start.StartupMixin {
            override fun help(context: Context): String =
                "Replay the leaves of an exploration tree with their counterexamples and write the reached states as JSON"

            val sdcFile by sdcFile()
            val binding by binding()

            val targetContract by argument(
                help = "The name of the contract type the exploration targeted"
            )

            val outputDir by argument(
                help = "The exploration tree written by the Explorer"
            ).file(mustExist = true, canBeFile = false, canBeDir = true)

            val resultFile by argument(
                help = "The JSON file to write the states to"
            ).file(mustExist = false, canBeFile = true, canBeDir = false)

            val maxLeaves by option(
                help = "Harvest at most this many leaves, deepest first (0 = all)"
            ).int().default(0)

            override fun run() {
                val res = harvest(
                    outDir = outputDir.toPath().toAbsolutePath().normalize(),
                    sdcs = sdcFile.into<Map<String, SingleDeployedContract>>().deserialize(),
                    initialBindings = binding.into<Map<String, InitialBinding>>().deserialize(),
                    targetContract = targetContract,
                    maxLeaves = maxLeaves
                )
                resultFile.absoluteFile.parentFile?.mkdirs()
                File(resultFile.absolutePath).writeText(json.encodeToString(States.serializer(), res) + "\n")
                println("${res.leaves} leaves, ${res.states.size} distinct states, ${res.failures.size} failures; wrote $resultFile")
                if(res.methodsNeverReached.isNotEmpty()) {
                    println("methods never reached: ${res.methodsNeverReached.joinToString(", ")}")
                }
                if(res.methodsOutsideVocabulary.isNotEmpty()) {
                    println("methods PrefixGen cannot call: ${res.methodsOutsideVocabulary.keys.joinToString(", ")}")
                }
                for(f in res.failures.take(5)) {
                    println("  failure ${f.leaf}: ${f.error}")
                }
            }
        }.main(args)
    }
}
