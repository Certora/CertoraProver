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

package instrumentation.transformers

import analysis.NonTrivialDefAnalysis
import config.Config
import datastructures.stdcollections.*
import rules.TWOSTAGE_META_BLOCKORIGIN
import tac.MetaMap
import tac.Tag
import utils.*
import vc.data.*
import vc.data.TACKeyword.*
import vc.data.TACMeta.DIRECT_STORAGE_ACCESS_TYPE
import vc.data.TACMeta.STORAGE_KEY
import vc.data.TACSymbol.Var.Companion.KEYWORD_ENTRY
import vc.data.tacexprutil.*

object HeuristicalFolding {
    /**
     * Whether the encoding of this operation needs axioms or a modulo: arithmetic over bits (mod 2^256), nonlinear or
     * dividing integer arithmetic, bitwise operations, arrays and hashing. No such operation is folded into another
     * expression, and nothing is folded into its operands, so its axioms are always stated over variables.
     */
    private fun TACExpr.isAxiomatized() =
        when (this) {
            is TACExpr.Vec.Add,
            is TACExpr.BinOp.Sub,
            is TACExpr.Vec.Mul,
            is TACExpr.BinOp.Div,
            is TACExpr.BinOp.SDiv,
            is TACExpr.BinOp.Mod,
            is TACExpr.BinOp.SMod,
            is TACExpr.BinOp.Exponent,
            is TACExpr.TernaryExp.AddMod,
            is TACExpr.TernaryExp.MulMod,

            is TACExpr.Vec.IntMul,
            is TACExpr.BinOp.IntDiv,
            is TACExpr.BinOp.IntMod,
            is TACExpr.BinOp.IntExponent,

            is TACExpr.BinOp.BWAnd,
            is TACExpr.BinOp.BWOr,
            is TACExpr.BinOp.BWXOr,
            is TACExpr.BinOp.ShiftLeft,
            is TACExpr.BinOp.ShiftRightLogical,
            is TACExpr.BinOp.ShiftRightArithmetical,
            is TACExpr.BinOp.SignExtend,

            is TACExpr.Select,
            is TACExpr.Store,
            is TACExpr.MultiDimStore,
            is TACExpr.LongStore,
            is TACExpr.MapDefinition,
            is TACExpr.SimpleHash ->
                true

            else -> false
        }

    /** Folds the single-use values of [p], which is in DSA form (checked), into their uses, as [Folder] decides. */
    fun rewrite(p: CoreTACProgram): CoreTACProgram {
        if (!Config.EnableHeuristicalFolding.get()) {
            return p
        }
        DSAChecker.requireDsa(p, "HeuristicalFolding")
        // The program is whole here, so what BMC protects while optimizing functions standalone is not protected.
        return Folder(p, FilteringFunctions.default(p)).go()
    }

    /*
    when we have:
    x := exp
    splitStorage := x

    the TACDSA simplifier throws away splitStorage with its nice meta information.
    So we rewrite the above to:
    x := exp
    splitStorage := exp
    (exp has no side effects.)
 */
    fun foldSplitStores(p: CoreTACProgram): CoreTACProgram {
        val patching = p.toPatchingProgram()
        val g = p.analysisCache.graph
        val nonTrivialdef = NonTrivialDefAnalysis(g)
        val def = p.analysisCache.def
        patching.forEachOriginal { cmdPointer, simple ->
            if (simple is TACCmd.Simple.AssigningCmd.AssignExpCmd && simple.lhs.meta.containsKey(STORAGE_KEY) &&
                simple.lhs.meta.containsKey(TACMeta.SCALARIZATION_SORT) && simple.rhs is TACExpr.Sym.Var
            ) {
                /* [simple] is an assignment of a variable to a split storage scalar */
                val nonTrivialDefOfRhs = nonTrivialdef.getDefAsExpr<TACExpr>(simple.rhs.s, cmdPointer)
                if (nonTrivialDefOfRhs != null) {
                    val varsInDef = TACExprFreeVarsCollector.getFreeVars(nonTrivialDefOfRhs.exp)
                    if (varsInDef.all {
                            def.defSitesOf(it, nonTrivialDefOfRhs.ptr) == def.defSitesOf(
                                it,
                                cmdPointer
                            )
                        }) {
                        /* [defOfStore.exp] is defined at [cmdPointer] the same as at [defOfStore.ptr]; therefore
                        * the folding is safe.
                        * */
                        patching.update(
                            cmdPointer
                        ) { simple.copy(rhs = nonTrivialDefOfRhs.exp) }
                    }
                }
            }
        }

        return patching.toCode(p, TACCmd.Simple.NopCmd)
    }

    /**
     * Folds the values of [p] referenced once into the expression reading them, and deletes their definitions, to save
     * on variables. A value is folded when:
     *  - its definition may go: a scalar defined once, erasable by [filtering], and not a direct storage access, a
     *    `BALANCE` or an `EXTCODESIZE` ([mayFold]);
     *  - neither its expression nor the operation it would land under is axiomatized ([isAxiomatized]), so axioms
     *    are always stated over variables - no bigger axiom formulas, in particular the array axioms, and no more
     *    `uninterp_mod_256` applications;
     *  - its one reference is in an assignment or an assume, as an operand folding replaces, not through a meta or an
     *    annotation ([foldableReferencesOf]);
     *  - it nests fewer than [Config.MaxHeuristicFoldingDepth] folded values, itself included.
     * Copies read more than once are left to [AssignmentInliner], which runs just before.
     *
     * In DSA form every value's definition comes before its uses, so this is one count and one walk forward:
     *  1. the references of each variable are counted, one per occurrence, so that a fold never duplicates an
     *     expression; a reference folding can't replace counts as well, and keeps the value;
     *  2. each command is rewritten with its operands' folded expressions, and a value to fold is recorded with its
     *     own expression, folded likewise, instead of being written, so a chain folds whole into the command its last
     *     value is read in. Its definition is deleted where it stands, as its one reference now holds the expression.
     */
    private class Folder(private val p: CoreTACProgram, private val filtering: FilteringFunctions) {
        private val g = p.analysisCache.graph
        private val dsaDef = p.analysisCache.dsaDef
        private val maxDepth = Config.MaxHeuristicFoldingDepth.get()
        private val order = p.topoSortFw

        private val keywordsNotFolded = setOf(BALANCE, EXTCODESIZE).mapToSet { it.getName() }

        /** Whether the value [cmd] defines may be folded, as far as its definition goes. */
        private fun mayFold(cmd: TACCmd.Simple.AssigningCmd.AssignExpCmd): Boolean {
            val lhs = cmd.lhs
            // Map-typed assignments are left for `DSAToSSA`, which runs next and merges a map's arm definitions at its
            // join by ITEs referring to values defined only on some incoming paths; only scalars are folded here.
            return lhs.tag !is Tag.Map &&
                dsaDef.singleDefOf(lhs) != null &&
                cmd.rhs.subs.none { it.isAxiomatized() } &&
                // folding a value erases its definition, which must then be erasable
                filtering.isErasable(cmd) &&
                DIRECT_STORAGE_ACCESS_TYPE !in lhs.meta &&
                lhs.meta[KEYWORD_ENTRY]?.name !in keywordsNotFolded
        }

        /**
         * The references of [cmd] to variables, one per occurrence, if a value can be folded into it - an assignment
         * or an assume: those folding replaces, and the rest - operands of an axiomatized operation, and references
         * through metas and annotations ([subsFull]). Null for any other command, all of whose references stay.
         */
        private fun foldableReferencesOf(cmd: TACCmd.Simple): Pair<List<TACSymbol.Var>, List<TACSymbol.Var>>? {
            fun of(e: TACExpr): Pair<List<TACSymbol.Var>, List<TACSymbol.Var>> {
                val foldable = mutableListOf<TACSymbol.Var>()
                val kept = mutableListOf<TACSymbol.Var>()
                fun collect(x: TACExpr, underAxiomatized: Boolean) {
                    when (val v = x.asVarOrNull) {
                        null -> x.getOperands().forEach { collect(it, x.isAxiomatized()) }
                        else -> if (underAxiomatized) { kept += v } else { foldable += v }
                    }
                }
                collect(e, underAxiomatized = false)
                val inMetas = e.subsFull.mapNotNull { it.asVarOrNull }.toMutableList()
                (foldable + kept).forEach { inMetas.remove(it) }
                return foldable to kept + inMetas
            }
            return when (cmd) {
                is TACCmd.Simple.AssigningCmd.AssignExpCmd -> of(cmd.rhs)
                is TACCmd.Simple.AssumeExpCmd -> of(cmd.cond)
                is TACCmd.Simple.AssumeCmd -> of(cmd.cond.asSym())
                is TACCmd.Simple.AssumeNotCmd -> of(cmd.cond.asSym())
                else -> null
            }
        }

        /** The expression each folded value stands for, its own folded operands already in it. */
        private val folded = mutableMapOf<TACSymbol.Var, TACExpr>()

        /** How many folded values are nested in each expression of [folded], itself included. */
        private val foldDepth = mutableMapOf<TACSymbol.Var, Int>()

        /** [e] with the folded values it reads replaced by their expressions. */
        private fun substituted(e: TACExpr) =
            e.postTransform { (it as? TACExpr.Sym.Var)?.let { v -> folded[v.s] } ?: it }

        /** Maps the commands other than assignments: their expressions, and the conditions of plain assumes. */
        private val mapper = object : DefaultTACCmdMapper() {
            override fun mapExpr(expr: TACExpr) = substituted(expr)

            // An assume folded into an expression assume does not keep the metas: some (`TWOSTAGE_META_VARORIGIN`)
            // are only for the commands a model gives a value to, as the call trace's interpreter expects.
            override fun mapAssumeCmd(t: TACCmd.Simple.AssumeCmd): TACCmd.Simple =
                substituted(t.cond.asSym()).let { cond ->
                    cond.asVarOrNull?.let { t.copy(cond = it) } ?: TACCmd.Simple.AssumeExpCmd(cond)
                }

            override fun mapAssumeNotCmd(t: TACCmd.Simple.AssumeNotCmd): TACCmd.Simple =
                substituted(t.cond.asSym()).let { cond ->
                    cond.asVarOrNull?.let { t.copy(cond = it) }
                        ?: TACCmd.Simple.AssumeExpCmd(TACExpr.UnaryExp.LNot(cond))
                }
        }

        fun go(): CoreTACProgram {
            // 1. the variables referenced once, where a value can be folded; a reference folding can't replace keeps it
            val foldableOnce = g.commands
                .flatMap { (_, cmd) ->
                    foldableReferencesOf(cmd)
                        ?.let { (foldable, kept) -> foldable.map { it to true } + kept.map { it to false } }
                        ?: cmd.getFreeVarsOfRhsExtended().map { it to false }
                }
                .onlyUniqueBy { (v, _) -> v }
                .mapNotNullToSet { (v, foldable) -> v.takeIf { foldable } }

            // 2. forward: each command is rewritten with its operands' folded expressions, and the definition of a
            // value referenced once, where it can be folded, is folded on and deleted.
            val patcher = p.toPatchingProgram()
            for ((ptr, cmd) in g.lcmdSequence(order)) {
                if (cmd !is TACCmd.Simple.AssigningCmd.AssignExpCmd) {
                    val newCmd = mapper.map(cmd)
                    if (newCmd != cmd) {
                        patcher.update(ptr, newCmd)
                    }
                    continue
                }
                val rhs = cmd.rhs
                val newRhs = substituted(rhs)
                val depth = 1 + (rhs.getFreeVars().maxOfOrNull { foldDepth[it] ?: 0 } ?: 0)
                val folds = mayFold(cmd) &&
                    (maxDepth == -1 || depth < maxDepth) &&
                    cmd.lhs in foldableOnce
                if (folds) {
                    folded[cmd.lhs] = newRhs
                    foldDepth[cmd.lhs] = depth
                    patcher.delete(ptr)
                } else if (newRhs != cmd.rhs) {
                    patcher.update(ptr, cmd.copy(rhs = newRhs, meta = mapper.mapMeta(cmd.meta)))
                }
            }
            return patcher.toCode(p)
        }
    }

    fun removeAnnotations(c: CoreTACProgram): CoreTACProgram {
        // replace the annotation commands that are not of the "nothing value"
        // with labels (could do so that it matches their codemap representation, but punting on it)
        // why keep the nothing value? because for example some of them are used to compute splitting scores,
        // so if we remove them, splitting is disabled.
        val g = c.analysisCache.graph
        val p = c.toPatchingProgram()
        g.commands.filter { it.cmd is TACCmd.Simple.AnnotationCmd && it.cmd.annot.v.toString() != MetaMap.Companion.nothing.toString()
            /** This annotation is only maintained in the twostage modes.
             * It's important that we keep this annotation to limit the search space in the second round */
            && (it.cmd.annot.k != TWOSTAGE_META_BLOCKORIGIN)
            /** The keep-names modes keep their naming annotations as annotations: tools parse them, not label text. */
            && !(c.keepsNamingAnnotations && AnnotationRemovers.namesSource(it.cmd.annot))
        }
            .forEach {
                p.update(it.ptr) { TACCmd.Simple.LabelCmd(it.cmd.toString())}
            }
        return p.toCode(c)
    }

}
