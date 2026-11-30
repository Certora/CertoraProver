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
import analysis.storage.BytesKeyHash
import analysis.storage.StorageAnalysis
import analysis.storage.StorageAnalysisResult
import com.certora.collect.*
import datastructures.stdcollections.*
import evm.EVM_WORD_SIZE
import kotlinx.serialization.encodeToString
import loaders.WithTACSource
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import spec.cvlast.CVLType
import tac.*
import testing.ttl.TACMockLanguage
import utils.uncheckedAs
import vc.data.*
import vc.data.TACCmd.Simple
import vc.data.TACCmd.Simple.AnnotationCmd.Annotation
import vc.data.TACMeta.ACCESS_PATHS
import vc.data.tacexprutil.asVar
import verifier.PolarityCalculator.Companion.POLARITY
import verifier.PolarityCalculator.Polarity
import verifier.SKOLEM_VAR_NAME
import java.io.File
import java.math.BigInteger
import kotlin.reflect.KClass

fun getAllConcreteSubclasses(klass : KClass<*>) : List<KClass<*>>{
    if (klass.isSealed) {
        return klass.sealedSubclasses.fold(mutableListOf()) { acc, it -> acc += getAllConcreteSubclasses(it); acc }
    }
    return listOf(klass)
}
internal class TACParserToolsKtTest: WithTACSource {

    object TACLoader : WithTACSource {}
    fun emptyInstrumentation() : InstrumentationTAC =
        InstrumentationTAC(UfAxioms.empty())


    class exhaustiveCheck(): DefaultTACCmdMapper() {
        val allCmds : MutableMap<KClass<out Simple>, Boolean> = getAllConcreteSubclasses(Simple::class).uncheckedAs<List<KClass<Simple>>>().associateWith{_ -> false}.toMutableMap()
        override fun map(t: Simple): Simple {
            allCmds.put(t::class, true)
            return t
        }
        fun getUnChecked() = allCmds.entries.filter { entry -> !entry.value }
        fun allChecked() = getUnChecked().size==0
    }

    @Test
    fun testExhaustivityOfParsing() {
        val x1 = TACSymbol.Var.stackVar(1)
        val x2 = TACSymbol.Var("x2",Tag.Bit256)
        val one = TACSymbol.One
        val zero = TACSymbol.Zero
        val b1 = BlockIdentifier(0,0,0,0,0,0)
        val b2 = BlockIdentifier(1000,0,0,0,0,0)
        val b3 = BlockIdentifier(2000,0,0,0,0,0)
        val b4 = BlockIdentifier(3000,0,0,0,0,0)
        val m1 = TACKeyword.MEMORY.toVar()
        val bytemap1 = TACSymbol.Var("bm1", Tag.ByteMap,0,MetaMap())
        val almostAllCmdsList = listOf(
            Simple.AssigningCmd.AssignExpCmd(x1,x2),
            Simple.AssigningCmd.AssignSha3Cmd(x1, one, zero),
            Simple.AssigningCmd.AssignSimpleSha3Cmd(x1, EVM_WORD_SIZE.asTACSymbol(), listOf(x2)),
            Simple.AssigningCmd.ByteLoad(x1, zero, x2),
            Simple.AssigningCmd.ByteStore(zero,zero,bytemap1),
            Simple.AssigningCmd.ByteStoreSingle(zero, zero, bytemap1),
            Simple.AssigningCmd.WordLoad(x1, zero, x2),
            Simple.AssigningCmd.AssignMsizeCmd(x1),
            Simple.AssigningCmd.AssignGasCmd(x1,),
            Simple.AssigningCmd.AssignHavocCmd(x1,),
            Simple.LabelCmd("labelCmd"),
            Simple.LabelCmd("labelCmdWithQuote\""),
            Simple.LabelCmd("labelCmd\b\r\t"),
            Simple.LabelCmd("labelCmd\\{"),
            Simple.WordStore(zero, one, x1),
            Simple.ByteLongCopy(zero, one, TACSymbol.Const(BigInteger.valueOf(1000)), x1, x2),
            Simple.LogCmd(listOf(x1)),
            Simple.CallCore(zero, zero, zero, zero, x1,zero, zero, x2,TACCallType.REGULAR_CALL,zero),
            Simple.ReturnCmd(x1, x2),
            Simple.ReturnSymCmd(one),
            Simple.RevertCmd(zero, one, TACRevertType.THROW, x1),
            Simple.AssumeCmd(TACSymbol.True, "assumeCmd"),
            Simple.AssumeExpCmd(x1.asSym()),
            Simple.AssumeNotCmd(TACSymbol.False),
            Simple.AssertCmd(TACSymbol.True,"assertCmd"),
            Simple.AnnotationCmd(Annotation(MetaKey<String>("withQuotes"), "\"string without quotes\"")),
            Simple.AnnotationCmd(MetaKey.Nothing("noValue")),
            Simple.AnnotationCmd(Annotation(MetaKey<String>("withoutQuotes"), "string without quotes")),
            Simple.AssigningCmd.AssignExpCmd(
                x1,
                TACExpr.AnnotationExp(
                    x1.asSym(),
                    ACCESS_PATHS,
                    StorageAnalysisResult.AccessPaths(
                        treapSetOf(StorageAnalysis.AnalysisPath.Root(BigInteger.ONE, StorageAnalysis.Base.STORAGE))
                    )
                )
            ),
            Simple.SummaryCmd(BytesKeyHash(x1, zero, x2, treapSetOf(b2), b1, b3, treapSetOf(x1)), MetaMap()),
            Simple.NopCmd,
            Simple.JumpdestCmd(b2,),
        )
        val vars = treapSetOf(x1, x2, m1, bytemap1)
        val symbolTable = TACSymbolTable.withVars(vars)
        val allCommandsType = mapOf<NBId, List<Simple>>(
            b1 to almostAllCmdsList,
            b2 to listOf(Simple.JumpiCmd(b3, b4,TACSymbol.True)),
            b3 to listOf(Simple.JumpCmd(b4)),
            b4 to listOf(Simple.NopCmd))
        val code : BlockNodes<TACCmd.Simple> = allCommandsType
        val graph : BlockGraph = BlockGraph(b1 to treapSetOf(b2), b2 to treapSetOf(b3,b4), b3 to treapSetOf(b4), b4 to treapSetOf())
        val coreTacProgram = CoreTACProgram(code, graph,"test" , symbolTable,
            emptyInstrumentation(), emptySet(),
            true)
        exhaustiveCheck().let {chk->
            code.values.flatten().forEach { chk.map(it) }
            Assertions.assertTrue(chk.allChecked()) {"command list not exhaustive, define missing commands in program: ${chk.getUnChecked()}"}
        }

        val path = File("test.tac")
        serializeTAC(coreTacProgram, path.absolutePath)
        val de = CoreTACProgram.fromStream(path.inputStream(),"test")
        exhaustiveCheck().let { chk ->
            de.code.values.flatten().forEach { chk.map(it) }
            Assertions.assertTrue(chk.allChecked()) {"missing commands in deserialized program: ${chk.getUnChecked()}"}
        }
        Assertions.assertDoesNotThrow {
            compareCoreTACPrograms(coreTacProgram, de)
        }
    }



    private val block = BlockIdentifier(0, 0, 0, 0, 0, 0)
    private val q = TACSymbol.Var("q", Tag.Int)
    private val annotatedQ = q.withMeta(POLARITY, Polarity.POS).withMeta(SKOLEM_VAR_NAME, "sklm!q!callId0!7")
    private val b = TACSymbol.Var("b", Tag.Bool)

    /** `forall q. body`, with the binder carrying [annotatedQ]'s metas. */
    private fun forallQ(body: TACExpr) = TACExpr.QuantifiedFormula(true, listOf(annotatedQ), body)

    /** Prints a one-block program with [cmds] and [axioms] to a file in [dir], and parses it back. */
    private fun roundTrip(
        dir: File,
        cmds: List<TACCmd.Simple>,
        vars: Set<TACSymbol.Var>,
        axioms: Map<FunctionInScope.UF, List<TACAxiom>> = mapOf(),
    ): CoreTACProgram {
        val prog = CoreTACProgram(
            mapOf(block to cmds),
            BlockGraph(block to treapSetOf()),
            "binderMeta",
            TACSymbolTable(setOf(), axioms.keys, vars.toTreapSet(), mapOf()),
            UfAxioms(axioms),
            IProcedural.empty(),
        )
        val file = File(dir, "binderMeta.tac")
        serializeTAC(prog, file.absolutePath)
        val de = file.inputStream().use { CoreTACProgram.fromStream(it, "binderMeta") }
        Assertions.assertTrue(compareCoreTACPrograms(prog, de))
        return de
    }

    private fun CoreTACProgram.rhss() =
        code.getValue(block).asSequence().filterIsInstance<Simple.AssigningCmd.AssignExpCmd>().map { it.rhs }

    private fun assertAnnotated(binder: TACSymbol.Var) {
        Assertions.assertEquals(Polarity.POS, binder.meta[POLARITY]) { "polarity lost on $binder" }
        Assertions.assertEquals("sklm!q!callId0!7", binder.meta[SKOLEM_VAR_NAME])
    }

    /**
     * The metas on a binder -- a quantifier's `quantifiedVars` or a [TACExpr.MapDefinition]'s `defParams` --
     * survive printing and parsing. [POLARITY] and [SKOLEM_VAR_NAME] live only on the binder, so this is the
     * copy [verifier.QuantiferRewriter] reads.
     *
     * [compareCoreTACPrograms] alone cannot catch a lost binder meta: it compares commands by hash, and
     * [TACSymbol.Var.hashCode] excludes the meta.
     */
    @Test
    fun binderMetaSurvivesRoundTrip(@TempDir dir: File) {
        val paramKey = MetaKey<String>("test.binder.param")
        val p = TACSymbol.Var("p", Tag.Bit256).withMeta(paramKey, "mapParam")
        val m = TACSymbol.Var("m", Tag.ByteMap)
        val de = roundTrip(
            dir,
            listOf(
                Simple.AssigningCmd.AssignExpCmd(b, forallQ(TACExpr.BinRel.Ge(annotatedQ.asSym(), annotatedQ.asSym()))),
                Simple.AssigningCmd.AssignExpCmd(m, TACExpr.MapDefinition(listOf(p.asSym()), p.asSym(), Tag.ByteMap)),
            ),
            setOf(b, m),
        )
        val binder = de.rhss().firstNotNullOfOrNull { (it as? TACExpr.QuantifiedFormula)?.quantifiedVars?.single() }
            ?: error("no quantified formula survived the round trip")
        assertAnnotated(binder)
        val defParam = de.rhss().firstNotNullOfOrNull { (it as? TACExpr.MapDefinition)?.defParams?.single() }
            ?: error("no map definition survived the round trip")
        Assertions.assertEquals("mapParam", defParam.s.meta[paramKey])
    }

    /**
     * A use of a binder in the body keeps its own meta, not the binder's: here the binder is annotated, one use
     * carries the same metas and the other none, as CVL's quantifiers build them.
     */
    @Test
    fun bodyUseKeepsItsOwnMeta(@TempDir dir: File) {
        val de = roundTrip(
            dir,
            listOf(Simple.AssigningCmd.AssignExpCmd(b, forallQ(TACExpr.BinRel.Ge(annotatedQ.asSym(), q.asSym())))),
            setOf(b),
        )
        val body = de.rhss().firstNotNullOfOrNull { (it as? TACExpr.QuantifiedFormula)?.body as? TACExpr.BinRel.Ge }
            ?: error("no quantified formula survived the round trip")
        assertAnnotated(body.o1.asVar)
        Assertions.assertTrue(body.o2.asVar.meta.isEmpty()) { "bare use took on ${body.o2.asVar.meta}" }
    }

    /** A UF axiom's binder metas survive too; axioms are printed and parsed apart from the commands. */
    @Test
    fun axiomBinderMetaSurvivesRoundTrip(@TempDir dir: File) {
        val f = FunctionInScope.UF(
            name = "f",
            paramSorts = listOf(Tag.Int),
            returnSort = Tag.Int,
            cvlResultType = CVLType.PureCVLType.Primitive.Mathint,
            cvlParamTypes = listOf(CVLType.PureCVLType.Primitive.Mathint),
            declarationName = "f",
        )
        val de = roundTrip(
            dir,
            listOf(Simple.AssigningCmd.AssignExpCmd(b, TACSymbol.True.asSym())),
            setOf(b),
            mapOf(f to listOf(TACAxiom(forallQ(TACExpr.BinRel.Ge(q.asSym(), q.asSym()))))),
        )
        val axiom = de.ufAxioms[f]?.single()?.exp as? TACExpr.QuantifiedFormula
            ?: error("no quantified axiom survived the round trip")
        assertAnnotated(axiom.quantifiedVars.single())
    }

    /** A one-command dump declaring [name], after [header]. */
    private fun reload(header: String, name: String) = CoreTACProgram.fromStream(
        listOf(
            header + "TACSymbolTable {",
            "\tUserDefined {",
            "\t}",
            "\tBuiltinFunctions {",
            "\t}",
            "\tUninterpretedFunctions {",
            "\t}",
            "\t$name:bool",
            "}",
            "Program {",
            "\tBlock 0_0_0_0_0_0 Succ [] {",
            "\t\tAssignHavocCmd $name",
            "\t}",
            "}",
            "Axioms {",
            "}",
            "Metas {}",
        ).joinToString("\n").byteInputStream(),
        "test"
    )

    @Test
    fun reloadRestoresAllocatorHeader() {
        val now = Allocator.counters()
        val callId = (now.freshIds[Allocator.Id.CALL_ID.name] ?: 1) + 1000
        val header = inlinedTACJson.encodeToString(
            now.copy(freshNumber = now.freshNumber + 1000, freshIds = mapOf(Allocator.Id.CALL_ID.name to callId, "NoSuchId" to 5))
        )
        reload("// Allocator $header\n", "x")
        Assertions.assertTrue(Allocator.getFreshNumber() > now.freshNumber + 1000)
        Assertions.assertTrue(Allocator.getFreshId(Allocator.Id.CALL_ID) >= callId)
    }

    @Test
    fun reloadWithoutHeaderStartsFreshNumbersAboveNames() {
        val n = Allocator.counters().freshNumber + 1000
        reload("", "tacTmp!unfold$n!${n + 1}")
        Assertions.assertTrue(Allocator.getFreshNumber() > n + 1)
    }

    @Test
    fun largestNumberInName() {
        Assertions.assertEquals(7785, largestNumberIn("tacTmp!unfold7784!7785"))
        Assertions.assertEquals(0, largestNumberIn("x"))
        Assertions.assertEquals(12, largestNumberIn("a99999999999b12"))
    }

    @Test
    fun testQuotesInsideStringInJson() {
        val annot =
            Annotation(MetaKey<String>("the string have quotes") ,"string with \"quotes\"")
        val ser = inlinedTACJson.encodeToString<Annotation<String>>(annot)
        val de = inlinedTACJson.decodeFromString<Annotation<String>>(ser)
        Assertions.assertEquals(annot,de)
    }

    @Test
    fun generatedAssertKindRoundTrips() {
        GeneratedAssertKind.entries.forEach { kind ->
            val meta = MetaMap(TACMeta.GENERATED_ASSERT_KIND to kind)
            val ser = inlinedTACJson.encodeToString(MetaMap.Serializer, meta)
            val de = inlinedTACJson.decodeFromString(MetaMap.Serializer, ser)
            Assertions.assertEquals(kind, de[TACMeta.GENERATED_ASSERT_KIND])
        }
    }

    //Test that a metaMap can be used as a key in a Map<MetaMap, *> (used when serializing tac files)
    @Test
    fun TestMetaMapUniqueness() {
        val mkey1 = MetaKey<Boolean>("I'm Booly")
        val mkey2 = MetaKey<BigInteger>("I'm BigI")
        val mm1 = MetaMap().plus(mkey1 to true).
                    plus(mkey2 to BigInteger.ONE)
        val mm2 = MetaMap().plus(MetaKey<Boolean>("I'm Booly") to true).
                    plus(MetaKey<BigInteger>("I'm BigI") to BigInteger.ONE)
        val mm3 = MetaMap().plus(mkey1 to false).
            plus(mkey2 to BigInteger.TWO)
        Assertions.assertTrue(mapOf(mm1 to 1, mm2 to 2)[mm1]==2) //same metas, value should be updated
        Assertions.assertFalse(mapOf(mm1 to 1, mm2.plus(MetaKey<Int>("IntKey") to 5) to 2)[mm1]==2)
        Assertions.assertFalse(mapOf(mm1 to 1).containsKey(mm3)) //mm3 is the same keys but different values
    }

    @Test
    fun parseExpr01() {
        val exp = "$namePrefix:$tag".parseExpr()
        assertTrue(exp is TACExpr.Sym)
        val expSym = exp as TACExpr.Sym
        assertTrue(expSym.s is TACSymbol.Var)
        val sym = expSym.s as TACSymbol.Var
        assertTrue(sym.callIndex == 0)
    }


    @Test
    fun parseExpr02() {
        val exp = "$namePrefix$callIndexPrefix$callIndex:$tag".parseExpr()
        assertTrue(exp is TACExpr.Sym)
        val expSym = exp as TACExpr.Sym
        assertTrue(expSym.s is TACSymbol.Var)
        val sym = expSym.s as TACSymbol.Var
        assertTrue(sym.callIndex == callIndex)
    }

    @Test
    fun parseExpr03() {
        val zero = (TACSymbol.Const(BigInteger.ZERO).asSym())
        val exp = TACExpr.BinBoolOp.LAnd(listOf(zero, TACExpr.BinRel.Le(zero, zero)))
        val cmd = Simple.AssigningCmd.AssignExpCmd(TACSymbol.Var("L1020", Tag.Bit256),exp)
        Assertions.assertDoesNotThrow {
            val tac = TACMockLanguage.make {
                L1020 = "LAnd(0x0 (0x0 <= 0x0))"
            }
            Assertions.assertEquals(tac.code.values.first().first() , cmd)
        }
    }

    private val callIndexPrefix = TACIdentifiers.callIndexPrefix

    private val namePrefix = "blabla"
    private val callIndex = 13
    val tag = Tag.Bool

}
