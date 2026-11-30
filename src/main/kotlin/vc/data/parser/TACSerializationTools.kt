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

package vc.data.parser

import allocator.Allocator
import com.certora.collect.*
import config.Config
import datastructures.stdcollections.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.plus
import tac.*
import utils.*
import vc.data.*
import vc.data.parser.infix.TACInfixExprParser
import vc.data.parser.infix.TacInfixLexer
import vc.data.tacexprutil.subs
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.FileInputStream
import java.io.FileWriter
import java.io.InputStream
import java.util.function.Function

annotation class CustomTacParser

val mapOfMetaMapSerializer = MapSerializer(Int.serializer(), MetaMap.Serializer)

sealed class CmdArguments {
    data class TACExprArg(val exp: TACExpr): CmdArguments()
    data class BlockID(val blockIds: NBId): CmdArguments()
    data class TACString(val str:String): CmdArguments()
    companion object {

        fun lift(expr: TACExpr) = TACExprArg(expr)
        fun lift(blockId: NBId) = BlockID(blockId)
        //fun lift(sym:TACSymbol) = TACSymbolArg(sym)
        fun lift(strArg:String) = TACString(strArg)

    }
}

/**
 * cup parser intermediate representation classes: needs some post processing, to get the final TACProgram
 */

val META_REF_INDEX = MetaKey<Int>("vc.data.parser.META_REF_INDEX")
//used by cup parser
fun varWithMetaRefIndex(v: TACSymbol.Var,i: Int) = v.withMeta(META_REF_INDEX , i)
fun varWithoutMetaRefIndex(v: TACSymbol.Var) = v.withMeta { it - META_REF_INDEX }
data class ProgramCupOutput(val blocks : Map<NBId, List<Function<TACCmdParserImplementation, TACCmd.Simple>>>,
                            val graph : Map<NBId, Set<NBId>>)

data class TACSymbolTableCupOutput(val userDefined: Map<String, Tag.UserDefined>, val bifs: BuiltinFunctions,
                                   val uifs: Map<String, FunctionInScope.UF>, val tagged : Set<TACSymbol.Var> )

data class CupOutput(val programCupOutput: ProgramCupOutput, val symbolTable: TACSymbolTableCupOutput,
                     val axioms: UfAxioms, val jsonOfMetas:String) {

    fun processCmds(symbolTable: TACSymbolTable, mapOfMetaMap: Map<Int, MetaMap>) : Map<NBId, List<TACCmd.Simple>>{
        val parser = TACCmdParserImplementation(symbolTable, mapOfMetaMap)
        val entries : Set<Map.Entry<NBId,List<Function<TACCmdParserImplementation, TACCmd.Simple>>>> = programCupOutput.blocks.entries
        val metaRefMapper = MetaRefToMetaMapper(mapOfMetaMap)
        //replace meta reference with the actual metas
        return entries.associateBy({it.key},{it.value.map{cmdTmp -> cmdTmp.apply(parser).let { cmd -> metaRefMapper.map(cmd) }}})
            .toPreferredMap()
    }

    fun processAxioms(mapOfMetaMap: Map<Int, MetaMap>): UfAxioms {
        val metaRefMapper = MetaRefToMetaMapper(mapOfMetaMap)
        return UfAxioms(
            axioms.mapTo { it }.mapValues { (_, l) -> l.map { TACAxiom(metaRefMapper.mapExpr(it.exp)) } }
        )
    }
}


/**
 * Starts a text dump's first line: a comment (the lexer skips it) holding the allocator's counters when the dump was
 * written. Names in the dump carry numbers drawn from those counters; a reload raises the counters to these values so the
 * names it makes from then on cannot collide with names already in the dump.
 */
private const val ALLOCATOR_HEADER = "// Allocator "

/** Longest allocator header we read; it is a few dozen counters. */
private const val ALLOCATOR_HEADER_MAX_LENGTH = 1 shl 16

fun serializeTAC(tacProgram: TACProgram<*>, filename: String) {
    val (fileWriter, actualFileName) = ArtifactFileUtils.getWriterAndActualFileName(filename)
    val symbolTable = tacProgram.symbolTable
    val code = tacProgram.code
    val blocks = tacProgram.blockgraph
    val ufAxioms = if (tacProgram is WithUFAxioms) { tacProgram.ufAxioms } else { UfAxioms.empty() }
    val metas: MutableMap<MetaMap, Int> = mutableMapOf()
    val bifs: Set<FunctionInScope.Builtin> = if (tacProgram is CoreTACProgram || tacProgram is CanonicalTACProgram<*,*>) {
        /**
         * In order to be able to deserialize bif applications from the name they're given when serializing those
         * applications, we collect here all the bifs so that we can later write into the tac file a mapping from name
         * to bif.
         * Note that we don't support deserialization for non [CoreTACProgram]s anyway, so no need to do this in that case.
         */
        val ret = mutableSetOf<FunctionInScope.Builtin>()
        val bifCollector = object : AbstractDefaultTACCmdMapper() {
            override fun mapExpr(expr: TACExpr, index: Int): TACExpr {
                ret.addAll(
                    expr.subs.filterIsInstance<TACExpr.Apply>()
                        .map { it.f }
                        .filterIsInstance<TACExpr.TACFunctionSym.BuiltIn>()
                        .map { it.bif.toInScopeBuiltinFunc() }
                )

                return expr
            }

            override fun mapSymbol(t: TACSymbol, index: Int) = t
            override fun mapVar(t: TACSymbol.Var, index: Int) = t
            override fun mapLhs(t: TACSymbol.Var, index: Int) = t
            override fun mapConstant(t: TACSymbol.Const, index: Int) = t
        }
        tacProgram.code.values.flatten().forEach {
            if (it is TACCmd.Simple) {
                bifCollector.map(it)
            }
        }
        ret
    } else {
        setOf()
    }

    fileWriter.use { w ->
        w.appendLine(ALLOCATOR_HEADER + inlinedTACJson.encodeToString(Allocator.Counters.serializer(), Allocator.counters()))
        writeTACSymbolTable(w, symbolTable, bifs, metas)
        writeProgram(w, code, blocks, metas)
        writeAxiom(w, symbolTable, ufAxioms, metas)
        writeMetas(w, metas)
    }
    if (Config.VerifyTACDumps.get() && tacProgram is CoreTACProgram) {
        val deserialized = CoreTACProgram.parseStream(FileInputStream(actualFileName), ArtifactFileUtils.getBasenameOnly(actualFileName)) {
                nodes, blockgraph, typescope, axioms ->
            CoreTACProgram(
                nodes,
                blockgraph,
                filename,
                typescope,
                axioms,
                IProcedural.empty(),
            )
        }

        if (!compareCoreTACPrograms(tacProgram, deserialized)) {
            throw SerializationException("deserialized tac program is different")
        }
    }
}

/**
 * The Metas table: one JSON object, written one meta map per line (`  "id": [...]`) -- a third of the pretty-printed
 * size it was, and still a line per map for line-oriented readers.
 */
private fun writeMetas(w: FileWriter, metas: Map<MetaMap, Int>) {
    val mapOfMetaMap = metas.entries.associate { it.value to it.key }
    BufferedWriter(w).use { bufferedWriter ->
        bufferedWriter.write("Metas {")
        mapOfMetaMap.entries.forEachIndexed { i, (id, metaMap) ->
            bufferedWriter.write(if (i == 0) { "\n" } else { ",\n" })
            bufferedWriter.write("  \"$id\": ")
            bufferedWriter.write(inlinedTACJson.encodeToString(MetaMap.Serializer, metaMap))
        }
        bufferedWriter.write("\n}")
    }
    if (Config.VerifyTACDumps.get()) {
        testMetaMapSerialization(mapOfMetaMap)
    }
}

private fun writeAxiom(
    w: FileWriter,
    symbolTable: TACSymbolTable,
    ufAxioms: UfAxioms,
    metas: MutableMap<MetaMap, Int>
) {
    //Axioms
    w.appendLine("Axioms {")
    symbolTable.uninterpretedFunctions().forEach { func ->
        ufAxioms[func]?.apply { w.appendLine("\t\t${func.name}") }?.forEach { axiom ->
            w.appendLine("\t\t\tAxiom ${axiom.exp.printExpr(metas)}")
        }
    }
    w.appendLine("}")
}
private fun writeProgram(
    w: FileWriter,
    code: BlockNodes<TACCmd>,
    blocks: BlockGraph,
    metas: MutableMap<MetaMap, Int>
) {
    w.appendLine("Program {")
    code.forEachEntry { (id, commands) ->
        w.appendLine("\tBlock $id Succ ${blocks[id]} {")
        commands.forEach { cmd ->
            w.appendLine("\t\t${cmd.printCmd(metas)}")
        }
        w.appendLine("\t}")
    }
    w.appendLine("}") //close Program
}



private fun writeTACSymbolTable(
    w: FileWriter,
    symbolTable: TACSymbolTable,
    bifs: Set<FunctionInScope.Builtin>,
    metas: MutableMap<MetaMap, Int>
) {
    w.appendLine("TACSymbolTable {")
    //user defined:
    w.appendLine("\tUserDefined {")
    symbolTable.userDefinedTypes.forEach {
        w.appendLine("\t\t${it.decl}")
    }
    w.appendLine("\t}")
    //Bifs:
    w.appendLine("\tBuiltinFunctions {")
    val mappedBifs = bifs.associateBy(
        { it.name },
        { inlinedTACJson.encodeToString(TACBuiltInFunction.serializer(), it.tacBif) })
    check(mappedBifs.size == bifs.size) { "bif mapping should be 1-to-1. name is not unique. " +
        "Got bifs $bifs" }
    check(mappedBifs.keys.all { TACIdentifiers.valid(it) }) { "unique alias must match identifier pattern. " +
        "Found mismatch in ${mappedBifs.keys.filterNot{TACIdentifiers.valid(it)}}" }
    mappedBifs.forEachEntry {
        w.appendLine("\t\t${it.key}:$jsonPrefixInCmd${it.value}")
    }
    w.appendLine("\t}")
    //Uifs:
    w.appendLine("\tUninterpretedFunctions {")
    check(symbolTable.uninterpretedFunctions().associateBy { it.name }.size == symbolTable.uninterpretedFunctions().size) {
        "duplicate uninterpreted functions ${symbolTable.uninterpretedFunctions() - symbolTable.uninterpretedFunctions().associateBy { it.name }.values}"
    }
    symbolTable.uninterpretedFunctions().forEach { func ->
        w.appendLine("\t\t${func.name}:$jsonPrefixInCmd${inlinedTACJson.encodeToString(FunctionInScope.UF.serializer(), func)}")
    }
    w.appendLine("\t}")
    //Vars:
    symbolTable.vars.forEach { variable ->
        w.appendLine(
            "\t${variable.printDeclaration()}${
                printMetaString(
                    metas,
                    variable.meta
                )
            }"
        )
    }
    w.appendLine("}") //typescope
}

/**
 * The whole structure of [cmd], including what its printed form leaves out: the [tac.Tag] of every expression node
 * and the metas. Used to describe a command that differs from its own parse but prints the same.
 */
private fun fullStructure(cmd: Any?): String =
    (cmd as? TACCmd.Simple)?.let {
        runCatching { inlinedTACJson.encodeToString(TACCmd.Simple.serializer(), it) }.getOrNull()
    } ?: cmd.toString()

/**
 * Every [TACSymbol.Var] a command mentions, in traversal order, including the binders of a quantifier and of a
 * [TACExpr.MapDefinition] ([DefaultTACCmdMapper] routes all of them through `mapVar`).
 */
private fun varOccurrences(cmd: TACCmd.Simple): List<TACSymbol.Var> {
    val occurrences = mutableListOf<TACSymbol.Var>()
    object : DefaultTACCmdMapper() {
        override fun mapVar(t: TACSymbol.Var) = t.also { occurrences += it }
    }.map(cmd)
    return occurrences
}

/**
 * Checks that the round trip kept every variable's meta: an entry an occurrence had is there after it, with the same
 * value.
 *
 * [compareCoreTACPrograms] compares commands by hash, and [TACSymbol.Var.hashCode] excludes the meta, so on its own it
 * cannot see a printer that drops one. The occurrences are compared positionally rather than as a set, because the same
 * variable typically appears elsewhere in the command with its meta, so a set comparison would find nothing missing.
 *
 * An entry an occurrence gains is no loss: a reload gives every occurrence its variable's meta from the symbol table,
 * and a program can carry the same variable with a meta in one command and without it in another.
 */
private fun compareVarMetas(p1: CoreTACProgram, p2: CoreTACProgram) {
    fun lost(v1: TACSymbol.Var, v2: TACSymbol.Var) = v1.meta.map.any { (k, value) -> v2.meta.map[k] != value }
    for ((b, cmds1) in p1.code) {
        val cmds2 = p2.code[b] ?: throw SerializationException("block $b did not survive deserialization")
        for ((c1, c2) in cmds1.zip(cmds2)) {
            val occurrences = varOccurrences(c1).zip(varOccurrences(c2))
            occurrences.find { (v1, v2) -> lost(v1, v2) }?.let { (v1, v2) ->
                throw SerializationException(
                    "meta of `$v1` did not survive the round trip: ${v1.meta} became ${v2.meta}\n" +
                        "before: ${fullStructure(c1)}\n" +
                        "after: ${fullStructure(c2)}"
                )
            }
        }
    }
}

/**
 * utility function to Compares 2 programs. (not checking meta maps
 * serialization, it is checked after serializing [testMetaMapSerialization]
 * It is tested there because metas in vars was excluded for Var.hashCode and it is not available after parsing...
 */
fun compareCoreTACPrograms(p1: CoreTACProgram, p2: CoreTACProgram) : Boolean {
    fun compareSymbolTables(s1: TACSymbolTable, s2:TACSymbolTable) {
        //compare vars
        check(s1.vars.hashCode() == s2.vars.hashCode())
        //compare user defined
        check(s1.types().hashCode() == s2.types().hashCode())
            {"userDefined types different:\n ${s1.types()},\n ${s2.types()}"}
        //compare UFs
        check(s1.uninterpretedFunctions().hashCode() == s2.uninterpretedFunctions().hashCode())
            {"UF are different: ${s1.uninterpretedFunctions()},${s2.uninterpretedFunctions()}"}
    }
    fun compareCodeBlock(b1: BlockNodes<*>, b2: BlockNodes<*>) {
        check(b1.entries.size == b2.entries.size) {"block sizes are different pre and post deserialization"}
        b1.entries.sortedBy{blcks -> blcks.key}.zip(b2.entries.sortedBy { blks -> blks.key })
        .find { blkPair -> blkPair.first.value.hashCode() != blkPair.second.value.hashCode() }?.let{
        (e1,e2) ->
            check(e1.value.size == e2.value.size) {"cmd list size is different. diff: ${e1.value - e2.value}"}
            e1.value.zip(e2.value).find {cmdPair -> cmdPair.first.hashCode() != cmdPair.second.hashCode()}?.let {
            cmdPair ->
                throw SerializationException(
                    "cmds are different $cmdPair\n" +
                        "before: ${fullStructure(cmdPair.first)}\n" +
                        "after: ${fullStructure(cmdPair.second)}"
                )
            } ?:
            throw SerializationException("unknown difference $e1, $e2")
        }
    }
    compareCodeBlock(p1.code, p2.code)
    compareVarMetas(p1, p2)
    compareSymbolTables(p1.symbolTable,p2.symbolTable)
    check(p1.ufAxioms.hashCode() == p2.ufAxioms.hashCode()) { "axioms are different" }
    return true
}



fun String.parseExpr() : TACExpr {
    val inputStream: InputStream = this.byteInputStream()
    val csf = java_cup.runtime.ComplexSymbolFactory()
    val tacjfLexLexer = TacInfixLexer(csf,inputStream.reader())
    val infixParser = TACInfixExprParser(tacjfLexLexer,csf)
    val exprOutput = infixParser.parse().value as TACExpr
    return exprOutput
}

/**
 * args: [sourceName] used for logging error message
 */
fun <T> DeserializeTacStream(inputStream: InputStream, sourceName: String?, constructor: (
    nodes: BlockNodes<TACCmd.Simple>,
    blockGraph: BlockGraph,
    symbolTable: TACSymbolTable,
    axioms: UfAxioms) -> T) : T {
    val reader = inputStream.bufferedReader()
    val counters = readAllocatorHeader(reader)
    val csf = java_cup.runtime.ComplexSymbolFactory()
    val tacjfLexLexer = TacLexer(csf, reader)
    val tacParser = ParserTAC(tacjfLexLexer, csf)
    tacParser.setFileName(sourceName.orEmpty())

    val parsed = tacParser.parse()
    val parsedObject = (parsed.value as CupOutput)  // debug_parse
    //metas:
    val mapOfMetaMaps = jsonToMetaMap(parsedObject.jsonOfMetas)
    val symbolTableParsed = TACSymbolTable(
        parsedObject.symbolTable.userDefined.values.toTreapSet(),
        parsedObject.symbolTable.uifs.values.toTreapSet(),
        parsedObject.symbolTable.tagged.mapToTreapSet { it.withResolvedMetaRefs(mapOfMetaMaps) },
        mapOf()
    )

    if (counters != null) {
        Allocator.restore(counters)
    } else {
        Allocator.freshNumbersAbove(parsedObject.symbolTable.tagged.maxOfOrNull { largestNumberIn(it.namePrefix) } ?: 0)
    }
    val parsedBlocks = parsedObject.processCmds(symbolTableParsed, mapOfMetaMaps)
    val graph = parsedObject.programCupOutput.graph.toMap()
    //make the graph sorted, for some reason it makes the splitting fail the test
    val sortedGraph = graph.keys.toList().sorted().associateTo(MutableBlockGraph()) { it to graph[it]!!.toList().sorted().toTreapSet() }
    return constructor(parsedBlocks,sortedGraph,symbolTableParsed, parsedObject.processAxioms(mapOfMetaMaps))

}

/**
 * The allocator counters in [reader]'s header line, or null if it has none; [reader] is left at its start, so the lexer
 * still sees the header (as a comment) and reports the same line numbers.
 */
private fun readAllocatorHeader(reader: BufferedReader): Allocator.Counters? {
    reader.mark(ALLOCATOR_HEADER_MAX_LENGTH)
    val prefix = buildString {
        repeat(ALLOCATOR_HEADER.length) { reader.read().takeIf { it >= 0 }?.let { append(it.toChar()) } }
    }
    val counters = if (prefix == ALLOCATOR_HEADER) {
        inlinedTACJson.decodeFromString(Allocator.Counters.serializer(), reader.readLine())
    } else {
        null
    }
    reader.reset()
    return counters
}

/**
 * The largest number in [name], or 0. For a dump without an allocator header (an older dump, or a file written by
 * hand or by another tool): the fresh-number counter is raised above every number in its var names. This covers
 * [Allocator.getFreshNumber] only, not [Allocator.getFreshId] (`H<N>`, `temp<N>`, call indices, block ids) or
 * `havocdSha<N>`. It also takes numbers that are not fresh numbers (`uint256`, digits inside hex constants), which
 * only makes later fresh numbers larger than needed.
 */
fun largestNumberIn(name: String): Int {
    var best = 0
    var start = -1
    for (i in 0..name.length) {
        val isDigit = i < name.length && name[i].isDigit()
        if (isDigit && start < 0) {
            start = i
        } else if (!isDigit && start >= 0) {
            name.substring(start, i).toIntOrNull()?.let { best = maxOf(best, it) }
            start = -1
        }
    }
    return best
}

fun jsonToMetaMap(json: String) = ReadableTACJson.decodeFromString(mapOfMetaMapSerializer, json)
fun jsonToHashFamily(json: String) = inlinedTACJson.decodeFromString(HashFamily.serializer(), json)
fun jsonToTACBif(json: String) = inlinedTACJson.decodeFromString(TACBuiltInFunction.serializer(), json);
fun jsonToUF(json: String) = inlinedTACJson.decodeFromString(FunctionInScope.UF.serializer(), json)

@OptIn(ExperimentalSerializationApi::class)
val ReadableTACJson = Json {
    serializersModule = serializersmodules.GeneralUtils + serializersmodules.Shared + serializersmodules.CertoraProver
    allowStructuredMapKeys = true
    classDiscriminator = "#class" //used this to distinguish easily between members that are named "type"
    prettyPrint = true
    prettyPrintIndent = "  "
}

@OptIn(ExperimentalSerializationApi::class)
val inlinedTACJson = Json(from= ReadableTACJson) {
    prettyPrint = false
    prettyPrintIndent = Json.Default.configuration.prettyPrintIndent
}

private fun testMetaMapSerialization(mapOfMetaMap : Map<Int, MetaMap>) {
    mapOfMetaMap.values.forEach { mm ->
        val jsonned = ReadableTACJson.encodeToString(MetaMap.Serializer, mm)
        val deserializeMetaMap = ReadableTACJson.decodeFromString(MetaMap.Serializer, jsonned)
        check(mm == deserializeMetaMap) {
            "MetaMap serialization failed: $mm != $jsonned"
        }
    }
}
