/*
 *     The Certora Prover
 *     Copyright (C) 2025  Certora Ltd.
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, version 3 of the License.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY, without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR a PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package analysis.opt

import analysis.storage.StorageAnalysis
import analysis.storage.StorageAnalysis.AnalysisPath
import analysis.storage.StorageAnalysisResult
import analysis.storage.toNonIndexed
import config.Config
import evm.MAX_EVM_UINT256
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import spec.CVLExpressionCompiler.Companion.OBSOLETE_VAR
import tac.MetaKey
import tac.Tag
import utils.minus
import vc.data.CoreTACProgram
import vc.data.HashFamily
import vc.data.TACBuilderAuxiliaries
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACMeta
import vc.data.TACProgramBuilder
import vc.data.TACSymbol
import vc.data.asTACExpr
import java.math.BigInteger

class StorageHashSimplifierTest : TACBuilderAuxiliaries() {

    /** storage mappings at slot 0, with access paths as the storage analysis would put them */
    private val m = storageMap("m")
    private val m2 = storageMap("m2")

    /** the path of `m[key]` with `m` at [slot], or of `m[key][key]` with [depth] 2 */
    private fun pathOf(key: TACSymbol.Var, loc: TACSymbol.Var, depth: Int = 1, slot: Int = 0): AnalysisPath {
        var path: AnalysisPath = AnalysisPath.Root(slot.toBigInteger(), StorageAnalysis.Base.STORAGE)
        repeat(depth) { i ->
            if (i > 0) {
                path = AnalysisPath.StructAccess(path, BigInteger.ZERO)
            }
            path = AnalysisPath.MapAccess(path, key, TACSymbol.Zero, loc)
        }
        return path
    }

    /** a storage mapping whose stable path is that of [pathOf] with [depth] */
    private fun storageMap(name: String, depth: Int = 1) =
        TACSymbol.Var(name, Tag.WordMap)
            .withMeta(StorageAnalysis.Base.STORAGE.storageKey, BigInteger.ONE)
            .withMeta(TACMeta.STABLE_STORAGE_PATH, pathOf(a, a, depth).toNonIndexed())

    private fun accessPaths(key: TACSymbol.Var, loc: TACSymbol.Var, depth: Int = 1, slot: Int = 0) =
        StorageAnalysisResult.AccessPaths(setOf(pathOf(key, loc, depth, slot)))

    private fun locOf(name: String, key: TACSymbol.Var, depth: Int = 1, slot: Int = 0): TACSymbol.Var {
        val loc = TACSymbol.Var(name, Tag.Bit256)
        return loc.withMeta(TACMeta.ACCESS_PATHS, accessPaths(key, loc, depth, slot))
    }

    private val la = locOf("la", a)
    private val lb = locOf("lb", b)

    private val testMeta = MetaKey.Nothing("test.storage.cmd.meta")

    private fun load(lhs: TACSymbol.Var, loc: TACSymbol.Var, base: TACSymbol.Var = m) =
        TACCmd.Simple.AssigningCmd.WordLoad(lhs, loc, base).let { it.copy(meta = it.meta + testMeta) }

    private fun store(loc: TACSymbol.Var, value: TACSymbol, base: TACSymbol.Var = m) =
        TACCmd.Simple.WordStore(loc, value, base).let { it.copy(meta = it.meta + testMeta) }

    private val CoreTACProgram.cmds get() = analysisCache.graph.commands.map { it.cmd }.toList()

    private fun CoreTACProgram.wordAccesses() =
        cmds.count { it is TACCmd.Simple.AssigningCmd.WordLoad || it is TACCmd.Simple.WordStore }

    /** `loc := keccak(key, slot)`: the computation the access paths of [loc] describe */
    private fun TACProgramBuilder.BlockBuilder.hash(loc: TACSymbol.Var, key: TACSymbol.Var, slot: TACExpr = 0.asTACExpr) =
        loc assign TACExpr.SimpleHash(64.asTACExpr, listOf(key.asSym(), slot), HashFamily.Keccack)

    /** the locations of `m[a]` and `m[b]` */
    private fun TACProgramBuilder.BlockBuilder.locations() {
        hash(la, a)
        hash(lb, b)
    }

    private fun CoreTACProgram.ghostMaps() =
        cmds.flatMap { it.getFreeVarsOfRhs() + listOfNotNull(it.getLhs()) }.filter { it.tag is Tag.GhostMap }.toSet()

    @Test
    fun loadAndStoreBecomeGhostMapAccesses() {
        val prog = TACProgramBuilder {
            locations()
            addCmd(store(la, c))
            addCmd(load(d, lb))
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        assertEquals(0, res.wordAccesses())
        val ghost = res.ghostMaps().single()
        assertEquals(Tag.GhostMap(listOf(Tag.Int), Tag.Bit256), ghost.tag)
        val select = res.cmds.filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>().single { it.lhs == d }
        val rhs = select.rhs as TACExpr.Select
        assertEquals(ghost.asSym() to bS, rhs.base to rhs.loc)
        // the rewritten commands keep their metas (source ranges, two-stage var origins, ...)
        assertTrue(res.cmds.filter { testMeta in it.meta }.size == 2) { "lost the storage commands' metas" }
    }

    /** a map used as a whole (here, compared) can't change its type, nor can those it is assigned from */
    @Test
    fun mapComparedAsWholeIsKept() {
        val prog = TACProgramBuilder {
            locations()
            addCmd(store(la, c))
            addCmd(load(d, lb, base = m2))
            x assign Eq(m.asSym(), m2.asSym())
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        assertEquals(2, res.wordAccesses())
        assertTrue(res.ghostMaps().isEmpty())
    }

    /** only the all-zero storage can become a ghost map; any other definition keeps the base as it is */
    @Test
    fun nonZeroMapDefinitionIsKept() {
        val prog = TACProgramBuilder {
            locations()
            m assign TACExpr.MapDefinition(
                listOf(TACSymbol.Var("i", Tag.Bit256).asSym()),
                TACExpr.Sym.Const(TACSymbol.One),
                Tag.WordMap
            )
            addCmd(load(d, lb))
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        assertEquals(1, res.wordAccesses())
        assertTrue(res.ghostMaps().isEmpty())
    }

    /** bases of one class accessed with different depths are left alone (and don't crash) */
    @Test
    fun conflictingAritiesAreKept() {
        val deepMap = storageMap("deep", depth = 2)
        val prog = TACProgramBuilder {
            locations()
            m assign deepMap.asSym()
            addCmd(store(la, c))
            val ld = locOf("ld", b, depth = 2)
            hash(ld, b, TACExpr.SimpleHash(64.asTACExpr, listOf(bS, 0.asTACExpr), HashFamily.Keccack))
            addCmd(load(d, ld, base = deepMap))
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        assertEquals(2, res.wordAccesses())
        assertTrue(res.ghostMaps().isEmpty())
    }

    /**
     * Two mappings the storage splitter put in one base (e.g., because of `mapping storage p = c ? m : n`): `m[a]`
     * and `n[b]` have the same indices but are different locations, so the base is left alone.
     */
    @Test
    fun aliasedPathsAreKept() {
        val prog = TACProgramBuilder {
            locations()
            addCmd(store(la, c))
            addCmd(load(d, locOf("lb", b, slot = 1)))
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        assertEquals(2, res.wordAccesses())
        assertTrue(res.ghostMaps().isEmpty())
    }

    /** a map definition inside an expression keeps the base it may be equal to */
    @Test
    fun nestedMapDefinitionIsKept() {
        val prog = TACProgramBuilder {
            locations()
            m2 assign TACExpr.TernaryExp.Ite(
                yS,
                TACExpr.MapDefinition(
                    listOf(TACSymbol.Var("i", Tag.Bit256).asSym()),
                    TACExpr.Sym.Const(TACSymbol.Zero),
                    Tag.WordMap
                ),
                m.asSym()
            )
            addCmd(load(d, lb, base = m2))
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        assertEquals(1, res.wordAccesses())
        assertTrue(res.ghostMaps().isEmpty())
    }

    /** a select from a store in one expression, where the rewritten store is a multi-dim one */
    @Test
    fun selectOfNestedStore() {
        val deepMap = storageMap("deep", depth = 2)
        val ls = TACSymbol.Var("ls", Tag.Bit256)
        val ll = TACSymbol.Var("ll", Tag.Bit256)
        val prog = TACProgramBuilder {
            locations()
            hash(ls, a, TACExpr.SimpleHash(64.asTACExpr, listOf(aS, 0.asTACExpr), HashFamily.Keccack))
            hash(ll, b, TACExpr.SimpleHash(64.asTACExpr, listOf(bS, 0.asTACExpr), HashFamily.Keccack))
            d assign TACExpr.AnnotationExp(
                TACExpr.Select(
                    TACExpr.AnnotationExp(
                        TACExpr.Store(deepMap.asSym(), ls.asSym(), cS),
                        TACMeta.ACCESS_PATHS,
                        accessPaths(a, ls, depth = 2)
                    ),
                    ll.asSym()
                ),
                TACMeta.ACCESS_PATHS,
                accessPaths(b, ll, depth = 2)
            )
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        val ghost = res.ghostMaps().single()
        assertEquals(Tag.GhostMap(listOf(Tag.Int, Tag.Int), Tag.Bit256), ghost.tag)
    }

    /**
     * An index the CVL compiler folded away (marked [OBSOLETE_VAR]) is left in the annotation but holds no key: the
     * base is left alone.
     */
    @Test
    fun obsoleteIndexIsKept() {
        val folded = TACSymbol.Var("folded", Tag.Bit256).withMeta(OBSOLETE_VAR)
        val lf = TACSymbol.Var("lf", Tag.Bit256).let { it.withMeta(TACMeta.ACCESS_PATHS, accessPaths(folded, it)) }
        val prog = TACProgramBuilder {
            locations()
            hash(lf, e)
            addCmd(store(lf, c))
            addCmd(load(d, lb))
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog)
        assertEquals(2, res.wordAccesses())
        assertTrue(res.ghostMaps().isEmpty())
    }

    /**
     * A dynamic-array element's hashed slot `hash + i` does not wrap, and `hash > max_solidity_slot`. The rewrite drops
     * that sum, so the late pass bounds `i` with an assume. A mapping key gets none.
     */
    @Test
    fun arrayIndexKeepsItsNoWrapBound() {
        fun arrayPath(index: TACSymbol) =
            AnalysisPath.ArrayAccess(AnalysisPath.Root(BigInteger.ONE, StorageAnalysis.Base.STORAGE), index, TACSymbol.Zero)
        val arr = TACSymbol.Var("arr", Tag.WordMap)
            .withMeta(StorageAnalysis.Base.STORAGE.storageKey, BigInteger.ONE)
            .withMeta(TACMeta.STABLE_STORAGE_PATH, arrayPath(a).toNonIndexed())
        val dataLoc = TACSymbol.Var("data", Tag.Bit256)
        val elemLoc = TACSymbol.Var("elem", Tag.Bit256)
            .let { it.withMeta(TACMeta.ACCESS_PATHS, StorageAnalysisResult.AccessPaths(setOf(arrayPath(a)))) }
        val prog = TACProgramBuilder {
            hash(dataLoc, a, slot = 1.asTACExpr)
            elemLoc assign Add(dataLoc.asSym(), aS)
            addCmd(store(elemLoc, c, base = arr))
            hash(lb, b)
            addCmd(load(d, lb))
            x assign Eq(dS, cS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog).let(StorageHashSimplifier::boundArrayIndices)
        assertEquals(2, res.ghostMaps().size)
        val maxIndex = MAX_EVM_UINT256 - 1 - Config.MaxBaseStorageSlot.get()
        assertEquals(
            listOf(TACExpr.BinRel.Le(aS, maxIndex.asTACExpr).toString()),
            res.cmds.filterIsInstance<TACCmd.Simple.AssumeExpCmd>().map { it.cond.toString() }
        )
    }

    /**
     * In `arr[i].m[k][j]` the keys are `i`, `k` and `j`, and only the array indices `i` and `j` get a bound, both in
     * the store (a [TACExpr.MultiDimStore]) and in the load (a nest of selects).
     */
    @Test
    fun nestedArrayIndicesKeepTheirNoWrapBound() {
        fun pathOf(outer: TACSymbol.Var, key: TACSymbol.Var, inner: TACSymbol.Var, loc: TACSymbol.Var): AnalysisPath {
            val root = AnalysisPath.Root(BigInteger.ONE, StorageAnalysis.Base.STORAGE)
            val elem = AnalysisPath.StructAccess(AnalysisPath.ArrayAccess(root, outer, TACSymbol.Zero), BigInteger.ZERO)
            val value = AnalysisPath.StructAccess(AnalysisPath.MapAccess(elem, key, TACSymbol.Zero, loc), BigInteger.ZERO)
            return AnalysisPath.ArrayAccess(value, inner, TACSymbol.Zero)
        }
        fun locOf(name: String, outer: TACSymbol.Var, key: TACSymbol.Var, inner: TACSymbol.Var) =
            TACSymbol.Var(name, Tag.Bit256).let {
                it.withMeta(TACMeta.ACCESS_PATHS, StorageAnalysisResult.AccessPaths(setOf(pathOf(outer, key, inner, it))))
            }
        val arr = TACSymbol.Var("arr", Tag.WordMap)
            .withMeta(StorageAnalysis.Base.STORAGE.storageKey, BigInteger.ONE)
            .withMeta(TACMeta.STABLE_STORAGE_PATH, pathOf(a, b, c, a).toNonIndexed())
        val storeLoc = locOf("storeLoc", a, b, c)
        val loadLoc = locOf("loadLoc", d, e, f)
        val prog = TACProgramBuilder {
            // stand-ins for the hashing: the locations' computations only need to use all the keys
            storeLoc assign Add(aS, bS, cS)
            loadLoc assign Add(dS, eS, fS)
            addCmd(store(storeLoc, g, base = arr))
            addCmd(load(h, loadLoc, base = arr))
            x assign Eq(hS, gS)
            assert(x)
        }.code
        val res = StorageHashSimplifier.go(prog).let(StorageHashSimplifier::boundArrayIndices)
        assertEquals(0, res.wordAccesses())
        assertTrue(res.cmds.any { (it as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs is TACExpr.MultiDimStore })
        val maxIndex = MAX_EVM_UINT256 - 1 - Config.MaxBaseStorageSlot.get()
        assertEquals(
            listOf(aS, cS, dS, fS).map { TACExpr.BinRel.Le(it, maxIndex.asTACExpr).toString() },
            res.cmds.filterIsInstance<TACCmd.Simple.AssumeExpCmd>().map { it.cond.toString() }
        )
    }
}
