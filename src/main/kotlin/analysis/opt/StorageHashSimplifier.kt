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

import algorithms.UnionFind
import analysis.CmdPointer
import analysis.storage.StorageAnalysis.AnalysisPath
import analysis.storage.StorageAnalysisResult
import analysis.storage.baseOrNull
import analysis.storage.indices
import analysis.storage.toNonIndexed
import config.Config
import datastructures.add
import datastructures.mutableMultiMapOf
import datastructures.stdcollections.*
import evm.MAX_EVM_UINT256
import log.*
import spec.CVLExpressionCompiler.Companion.OBSOLETE_VAR
import tac.Tag
import utils.*
import vc.data.*
import vc.data.TACCmd.Simple.AssigningCmd.AssignExpCmd
import vc.data.TACExpr.Select.Companion.buildMultiDimSelect
import vc.data.TACMeta.ACCESS_PATHS
import vc.data.tacexprutil.asVarOrNull
import vc.data.tacexprutil.postTransform
import vc.data.tacexprutil.subs
import java.math.BigInteger

private val logger = Logger(LoggerTypes.STORAGE_HASH_SIMPLIFIER)

private val AnalysisPath.hasWordOffset: Boolean
    get() = this is AnalysisPath.WordOffset || baseOrNull?.hasWordOffset == true

/**
 * Looks for solidity non-indexed-paths that can be simplified into multi-dim maps. That is:
 * ```
 *    x := Select(base:wordmap, <complex hash expression of i, j>)
 * ```
 * will change to:
 * ```
 *    x := Select(base:ghostMap, i, j)
 * ```
 * This can be done easily because storage analysis worked very hard to calculate the access-paths of storage accesses.
 * The reason we use a [Tag.GhostMap] is purely technical - it's the only tag that is multi dimensional...
 *
 * For this transformation to work:
 *   1. The storage access needs to have exactly one access-path.
 *   2. That path's non-indexed form is the base's [TACMeta.STABLE_STORAGE_PATH]. The indices drop the root slot and
 *      the struct offsets, so they tell locations apart only within one non-indexed path. The storage splitter gives
 *      paths that may alias (e.g., `mapping storage m = c ? a : b`) a single base, so `a[k]` and `b[k]` can be
 *      accesses to the same base with the same indices.
 *   3. This should be true to all equivalent bases, i.e., bases that have assignment relationship such as:
 *       + `a := b`
 *       + `a := ite(b, c)`
 *       + `a := store(b, ...)`
 *   4. All accesses to the bases of a class have the same number of indices.
 *   5. No index is [OBSOLETE_VAR]: the rewrite makes the indices the accesses' operands, while until then they were
 *      only annotations, and the CVL compiler leaves an annotation naming a temporary it folded away.
 */
class StorageHashSimplifier private constructor(private val code: CoreTACProgram) {
    private val g = code.analysisCache.graph

    /** Equivalence classes of wordmap variables, variables in a class should be transformed together */
    private val baseClasses = UnionFind<TACSymbol.Var>()

    /** wordmap variables that are known to be non-transformable */
    private val badBases = mutableSetOf<TACSymbol.Var>()

    /** The variables bound by the quantifiers enclosing the expression being traversed */
    private var boundVars: Set<TACSymbol.Var> = emptySet()

    /** Indices bound by a quantifier: they are no program variables, and the rewrite declares them */
    private val boundIndices = mutableSetOf<TACSymbol.Var>()

    /** The arities a wordmap variable is accessed with */
    private val arities = mutableMultiMapOf<TACSymbol.Var, Int>()

    /** The arity of the class of [base], or null if its bases are never accessed or accessed with different arities */
    private fun classArity(base: TACSymbol.Var) =
        baseClasses.getEquivalenceClass(base).flatMapToSet { arities[it].orEmpty() }.singleOrNull()

    private fun addBases(bases: Set<TACSymbol.Var>, indices: List<TACSymbol>) {
        bases.forEach { arities.add(it, indices.size) }
        baseClasses.union(bases)
    }

    private fun storageAccess(base: TACExpr, paths: StorageAnalysisResult.AccessPaths?): Set<TACSymbol.Var> {
        val bases = traverseExpr(base)
        val path = paths?.paths?.singleOrNull()?.takeIf { !it.hasWordOffset }
        val indices = path?.indices()
        if (indices.isNullOrEmpty() ||
            base.tag != Tag.WordMap ||
            indices.any { it is TACSymbol.Var && (OBSOLETE_VAR in it.meta || it.tag is Tag.CVLArray) } ||
            bases.any { it.meta[TACMeta.STABLE_STORAGE_PATH] != path.toNonIndexed() }
        ) {
            // There should be exactly one path, and all its indices should be "alive", see (5) in the class doc. E.g.,
            // in direct storage access in quantifiers, the folding into one expression of
            //   `storageMap1[storageMap2[..]]`
            // leaves the access-path annotation of the `storageMap1` access with variables that no longer exist.
            // This does not harm grounding, but we can't rewrite it.
            //
            // The path must also be the one non-indexed path of its bases, see (2) in the class doc.
            //
            // If the test fails, we traverse as if there is no AnnotationExp (and so mark `bases` as bad).
            badBases += bases
        } else {
            indices.filterIsInstance<TACSymbol.Var>().filterTo(boundIndices) { it in boundVars }
            addBases(bases, indices)
        }
        return bases
    }

    private fun load(base: TACExpr, loc: TACExpr, paths: StorageAnalysisResult.AccessPaths?) {
        traverseExpr(loc)
        storageAccess(base, paths)
    }

    private fun store(
        base: TACExpr,
        loc: TACExpr,
        value: TACExpr,
        paths: StorageAnalysisResult.AccessPaths?
    ): Set<TACSymbol.Var> {
        traverseExpr(loc)
        traverseExpr(value)
        return storageAccess(base, paths)
    }

    /**
     * Traverses [e] recursively.
     * Returns the set of word-map variables that this expression may be equal to, e.g.:
     *    `ite(cond, v1:wordMap, v2:wordMap)`
     * will return `{v1, v2}`.
     *
     * Also marks bases as "bad" if they can't be transformed.
     */
    private fun traverseExpr(e: TACExpr): Set<TACSymbol.Var> =
        when (e) {
            is TACExpr.Sym.Var -> runIf(e.tag == Tag.WordMap) {
                setOf(e.s)
            }

            is TACExpr.TernaryExp.Ite -> {
                traverseExpr(e.i)
                traverseExpr(e.e) + traverseExpr(e.t)
            }

            // we reach this only if this select is not wrapped with an storage access annotation expression.
            is TACExpr.Select -> {
                traverseExpr(e.loc)
                badBases += traverseExpr(e.base)
                null
            }

            // we reach this only if this store is not wrapped with an storage access annotation expression.
            is TACExpr.Store -> {
                traverseExpr(e.loc)
                traverseExpr(e.value)
                traverseExpr(e.base).also { badBases += it }
            }

            is TACExpr.AnnotationExp<*> ->
                if (e.annot.k != ACCESS_PATHS) {
                    traverseExpr(e.o)
                } else {
                    when (val o = e.o) {
                        is TACExpr.Select -> {
                            load(o.base, o.loc, e.annot.v.uncheckedAs())
                            null
                        }

                        is TACExpr.Store ->
                            store(o.base, o.loc, o.value, e.annot.v.uncheckedAs())

                        else -> `impossible!`
                    }
                }

            // a non-zero or nested definition makes its lhs bad, see [calc]
            is TACExpr.MapDefinition -> null

            is TACExpr.QuantifiedFormula -> {
                val outer = boundVars
                boundVars = outer + e.quantifiedVars
                badBases += traverseExpr(e.body)
                boundVars = outer
                null
            }

            // a map in any other position (e.g., compared as a whole) can't change its type
            else -> {
                e.getOperands().forEach { badBases += traverseExpr(it) }
                null
            }

        }.orEmpty()


    /**
     * Returns the set of storage base variables we can replace.
     */
    private fun calc(): Set<TACSymbol.Var> {
        g.commands.forEach { (_, cmd) ->
            when (cmd) {
                is AssignExpCmd -> {
                    val (lhs, rhs) = cmd
                    // only the all-zero storage, assigned as is, can become a ghost map of the same default
                    if (rhs.subs.any {
                            it is TACExpr.MapDefinition && it.tag == Tag.WordMap &&
                                (it !== rhs || it.definition.evalAsConst() != BigInteger.ZERO)
                        }
                    ) {
                        badBases += lhs
                    }
                    val rhsBases = traverseExpr(rhs)
                    if (rhsBases.isNotEmpty()) {
                        check(lhs.tag == Tag.WordMap)
                        baseClasses.union(rhsBases + lhs)
                    }
                }

                is TACCmd.Simple.AssigningCmd.WordLoad ->
                    load(cmd.base.asSym(), cmd.loc.asSym(), cmd.locAccessPaths)

                is TACCmd.Simple.WordStore ->
                    store(cmd.base.asSym(), cmd.loc.asSym(), cmd.value.asSym(), cmd.locAccessPaths)

                is TACCmd.Simple.AssumeExpCmd ->
                    traverseExpr(cmd.cond)

                // a map named by an annotation (e.g., the storage-comparison witness's base) is read as a word map by
                // the call trace, so it keeps its type
                is TACCmd.Simple.AnnotationCmd ->
                    cmd.annot.mentionedVariables.filterTo(badBases) { it.tag == Tag.WordMap }

                else -> Unit
            }
        }

        // start with all bases as candidates, removing classes that didn't get one arity (no arity means they were
        // never accessed or written to).
        val goodBasesReps = baseClasses.getAllRepresentatives()
            .filter { rep ->
                (classArity(rep) != null).also { ok ->
                    if (!ok && baseClasses.getEquivalenceClass(rep).any(arities::containsKey)) {
                        logger.warn { "Bases of the class of $rep have different arities" }
                    }
                }
            }
            .toMutableSet()

        // remove all classes we know are bad.
        badBases
            .mapNotNull(baseClasses::getRepresentativeOrNull)
            .forEach { goodBasesReps -= it }

        logger.info {
            "Classes = $baseClasses\n" +
                "Bad = $badBases\n" +
                "Good = ${goodBasesReps.flatMapToSet(baseClasses::getEquivalenceClass)}\n"
        }

        return goodBasesReps.flatMapToSet(baseClasses::getEquivalenceClass)
    }


    private fun rewrite(goodBases: Set<TACSymbol.Var>): CoreTACProgram {
        val patcher = ConcurrentPatchingProgram(code)

        fun tagAccordingTo(base: TACSymbol.Var) =
            Tag.GhostMap(
                List(classArity(base)!!) { Tag.Int },
                Tag.Bit256
            )

        val baseToNewBase = goodBases.associateWith {
            TACSymbol.Var(it.namePrefix + "_g", tagAccordingTo(it), it.callIndex, it.meta)
        }

        val newBases = baseToNewBase.values.toSet()
        patcher.addVarDecls(newBases)

        fun TACExpr.isNewBase(): Boolean =
            when (this) {
                is TACExpr.Sym.Var -> s in newBases
                is TACExpr.TernaryExp.Ite -> t.isNewBase() || e.isNewBase()
                is TACExpr.AnnotationExp<*> -> o.isNewBase()
                is TACExpr.Store -> base.isNewBase()
                // an inner store that was already rewritten
                is TACExpr.MultiDimStore -> base.isNewBase()
                is TACExpr.Select -> base.isNewBase()
                is TACExpr.MapDefinition -> false
                else -> `impossible!`
            }

        fun indices(paths: StorageAnalysisResult.AccessPaths) =
            paths.paths.single().indices()!!.map {
                if (it is TACSymbol.Var && it in boundIndices) {
                    patcher.addVar(it)
                }
                it.asSym()
            }

        /** This will run first, and so the rest of the transformations can count on bases being new */
        val baseMapper = object : DefaultTACCmdMapper() {
            override fun mapVar(t: TACSymbol.Var) = baseToNewBase[t]?.copy(meta = t.meta) ?: t
        }

        fun newStoreExp(paths: StorageAnalysisResult.AccessPaths, base: TACExpr, value: TACExpr): TACExpr? =
            runIf<TACExpr>(base.isNewBase()) {
                val indices = indices(paths)
                if (indices.size > 1) {
                    TACExpr.MultiDimStore(base, indices, value)
                } else {
                    TACExpr.Store(base, indices.single(), value)
                }
            }

        fun newLoadExp(paths: StorageAnalysisResult.AccessPaths, base: TACExpr): TACExpr? =
            runIf(base.isNewBase()) {
                buildMultiDimSelect(base, indices(paths))
            }


        fun TACExpr.rewriteExp() =
            postTransform { e ->
                if (e is TACExpr.AnnotationExp<*> && e.annot.k == ACCESS_PATHS) {
                    when (val o = e.o) {
                        is TACExpr.Select -> newLoadExp(e.annot.v.uncheckedAs(), o.base) ?: e
                        is TACExpr.Store -> newStoreExp(e.annot.v.uncheckedAs(), o.base, o.value) ?: e
                        else -> `impossible!`
                    }
                } else {
                    e
                }
            }

        fun rewriteMapDefinition(ptr: CmdPointer, cmd: AssignExpCmd) {
            val (lhs, rhs) = cmd
            check(rhs.tag is Tag.WordMap)
            check(rhs is TACExpr.MapDefinition)
            check(rhs.definition.evalAsConst() == BigInteger.ZERO)
            val newTag = lhs.tag as Tag.GhostMap
            patcher.replace(
                ptr,
                cmd.copy(
                    rhs = rhs.copy(
                        defParams = newTag.paramSorts.map { patcher.newTempVar("param", it).asSym() },
                        tag = newTag
                    )
                )
            )
        }

        code.parallelLtacStream().forEach { (ptr, origCmd) ->
            val cmd = baseMapper.map(origCmd)
            if (cmd is AssignExpCmd &&
                origCmd.getLhs() in baseToNewBase &&
                cmd.rhs is TACExpr.MapDefinition
            ) {
                rewriteMapDefinition(ptr, cmd)
                return@forEach
            }
            val newCmd = when (cmd) {
                is AssignExpCmd ->
                    cmd.rhs.rewriteExp().let { cmd.copy(rhs = it) }

                is TACCmd.Simple.AssumeExpCmd ->
                    cmd.cond.rewriteExp().let { cmd.copy(cond = it) }

                is TACCmd.Simple.AssigningCmd.WordLoad ->
                    cmd.locAccessPaths?.let { paths ->
                        newLoadExp(paths, cmd.base.asSym())?.let { loadExp ->
                            AssignExpCmd(cmd.lhs, loadExp, cmd.meta)
                        }
                    }

                is TACCmd.Simple.WordStore ->
                    cmd.locAccessPaths?.let { paths ->
                        newStoreExp(paths, cmd.base.asSym(), cmd.value.asSym())?.let { storeExp ->
                            AssignExpCmd(cmd.base, storeExp, cmd.meta)
                        }
                    }

                else -> null
            } ?: cmd
            if (newCmd != origCmd) {
                patcher.replace(ptr, newCmd)
            }
        }

        logger.trace {
            patcher.debugPrinter().toString(code, javaClass.simpleName)
        }
        return patcher.toCode()
    }


    companion object {
        /**
         * `x := Select(base, i)`  ~~>  `assume i <= 2^256 - 2 - max_solidity_slot; x := Select(base, i)`
         * (when `base` is a map [rewrite] made and `i` is at a dynamic-array position of its path; stores alike)
         *
         * In the hashed form, the element's slot is `hash + i`, and the storage axioms give `hash > max_solidity_slot`
         * and, since the offset does not wrap, `hash + i < 2^256`. The rewritten access no longer computes that sum, so
         * the bound goes with it once nothing else reads it (in destructive mode, the call-trace snippets that print it
         * are gone): a havoced array length of `2^256 - 1` would let `push` wrap the length to 0.
         *
         * To run after the last optimization: the assume keeps its index alive, and so only the accesses that are still
         * there get one. The array positions come from the map's [TACMeta.STABLE_STORAGE_PATH], which the passes in
         * between keep, while the index variables themselves may have been replaced by then.
         *
         * Only the accesses as [rewrite] makes them of the program's own loads and stores get a bound: a command whose
         * right-hand side is the access, to a map variable.
         */
        fun boundArrayIndices(code: CoreTACProgram): CoreTACProgram {
            val maxIndex = (MAX_EVM_UINT256 - 1 - Config.MaxBaseStorageSlot.get()).asTACExpr

            /** For each index of an access with [path], whether it is a dynamic-array index, outermost first */
            fun arrayPositions(path: StorageAnalysisResult.NonIndexedPath): List<Boolean> =
                when (path) {
                    is StorageAnalysisResult.NonIndexedPath.Root -> emptyList()
                    is StorageAnalysisResult.NonIndexedPath.StructAccess -> arrayPositions(path.base)
                    is StorageAnalysisResult.NonIndexedPath.ArrayAccess -> arrayPositions(path.base) + true
                    is StorageAnalysisResult.NonIndexedPath.MapAccess -> arrayPositions(path.base) + false
                    is StorageAnalysisResult.NonIndexedPath.StaticArrayAccess -> arrayPositions(path.base) + false
                }

            /** The variable array indices of the access [cmd] is, if it is one to a map [rewrite] made */
            fun arrayIndices(cmd: TACCmd.Simple): List<TACSymbol.Var> {
                val (base, keys) = when (val rhs = (cmd as? AssignExpCmd)?.rhs) {
                    is TACExpr.Select -> {
                        // a multi-dimensional select is a nest of selects
                        val keys = mutableListOf<TACExpr>()
                        var cur: TACExpr = rhs
                        while (cur is TACExpr.Select) {
                            keys += cur.loc
                            cur = cur.base
                        }
                        cur to keys.reversed()
                    }
                    is TACExpr.Store -> rhs.base to listOf(rhs.loc)
                    is TACExpr.MultiDimStore -> rhs.base to rhs.locs
                    else -> return emptyList()
                }
                val positions = base.asVarOrNull
                    ?.takeIf { it.tag is Tag.GhostMap }
                    ?.meta?.get(TACMeta.STABLE_STORAGE_PATH)
                    ?.let(::arrayPositions)
                    ?: return emptyList()
                return keys.zip(positions).filter { it.second }.mapNotNull { it.first.asVarOrNull }
            }

            return code.patching { p ->
                for ((ptr, cmd) in code.analysisCache.graph.commands) {
                    val indices = arrayIndices(cmd)
                    if (indices.isNotEmpty()) {
                        p.addBefore(
                            ptr,
                            indices.map { TACCmd.Simple.AssumeExpCmd(TACExpr.BinRel.Le(it.asSym(), maxIndex)) }
                        )
                    }
                }
            }
        }

        fun go(code: CoreTACProgram) =
            if (Config.StorageHashSimplifier.get()) {
                StorageHashSimplifier(code).run {
                    rewrite(calc())
                }
            } else {
                code
            }
    }
}
