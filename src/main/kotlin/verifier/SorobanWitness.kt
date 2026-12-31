/*
 * The Certora Prover
 * SPDX-License-Identifier: GPL-3.0-only
 */
package verifier

import cli.Ecosystem
import config.Config
import datastructures.stdcollections.*
import smtlibutils.data.FactorySmtScript
import smtlibutils.data.SatResult
import smtlibutils.data.SmtExp
import smtlibutils.data.SmtIntpFunctionSymbol
import smtlibutils.data.Sort
import solver.Z3SolverInfo
import vc.data.TACCmd.Simple.AssigningCmd.AssignExpCmd
import vc.data.TACCmd.Simple.AssigningCmd.AssignHavocCmd
import vc.data.TACCmd.Simple.AssumeExpCmd
import vc.data.TACExpr
import vc.data.TACKeyword
import vc.data.TACSymbol
import vc.data.TACSymbol.Var.Companion.hasKeyword
import vc.gen.LExpVC
import wasm.host.soroban.Val

/** Try a small ledger alongside the full query. Only SAT can answer the original query. */
internal object SorobanWitness {
    fun candidate(vc: LExpVC, exact: Executable): Executable? {
        if (Config.ActiveEcosystem.get() != Ecosystem.SOROBAN ||
            !vc.tacProgramMetadata.ruleAndSplitId.splitAddress.isRoot ||
            exact.config.solverInfo != Z3SolverInfo || exact.query.info.getUnsatCore) {
            return null
        }
        val hints = hints(vc, exact)
        if (hints.isEmpty()) {
            return null
        }
        return Executable(
            exact.raceDescription,
            exact.query.supplement(hints),
            exact.script,
            exact.config.copy(name = "Soroban-small-witness"),
            winsRace = { it is SatResult.SAT },
            interpretation = LExpVcChecker.Interpretation.UnderApproximation
        )
    }

    private fun TACExpr.variable() = (this as? TACExpr.Sym.Var)?.s
    private fun TACExpr.constant() = (this as? TACExpr.Sym.Const)?.s?.value

    private fun hints(vc: LExpVC, exact: Executable): List<SmtExp> = with(FactorySmtScript) {
        val commands = vc.tacProgram.analysisCache.graph.commands.map { it.cmd }.toList()
        val inputs = commands.filterIsInstance<AssignHavocCmd>().map { it.lhs }.distinct()
        // Lower bounds are only clues about input types. Misclassification
        // can make the extra query infeasible; the exact query is unchanged.
        val tags = commands.filterIsInstance<AssumeExpCmd>().flatMap { it.subExprs() }
            .filterIsInstance<TACExpr.BinRel.Ge>().mapNotNull { ge ->
                val variable = ge.o1.variable() ?: return@mapNotNull null
                ge.o2.constant()?.let { variable to it }
            }.toMap()
        val addresses = inputs.filter { tags[it] == Val.Tag.AddressObject.value.toBigInteger() }
        val amounts = inputs.filter { tags[it] == Val.Tag.I128Small.value.toBigInteger() }
        if (addresses.size < 2 || amounts.isEmpty()) {
            return emptyList()
        }

        val declarations = exact.query.symbolTable.getAllDeclaredFuns()
            .filter { it.param_sorts.isEmpty() }.associateBy { it.id.sym }
        fun term(v: TACSymbol.Var, sort: Sort = Sort.BV256Sort): SmtExp? =
            declarations[v.smtRep]?.takeIf { it.res_sort == sort }?.let { qualIdentifier(it.id, null, sort) }
        fun bv(n: Int) = bitvector(n.toBigInteger(), 256)
        fun amount(n: Int) = bv(n * Val.TAG_MUL + Val.Tag.I128Small.value)
        val constraints = mutableListOf<SmtExp>()
        // Try distinct participants. A trailing address after the amount
        // often observes a balance: try the first participant as that observer.
        val observer = addresses.last().takeIf { inputs.indexOf(it) > inputs.indexOf(amounts.last()) }
        // Give allocations disjoint handle ranges without fixing their tag byte.
        val fresh = commands.filterIsInstance<AssignHavocCmd>()
            .filter { it.meta[Val.WASM_FRESH_HANDLE] != null }.map { it.lhs }.toSet()
        for ((index, v) in inputs.withIndex()) {
            val x = term(v) ?: continue
            constraints.add(when {
                v in addresses -> {
                    val handle = if (v == observer) { 1 } else { addresses.indexOf(v) + 1 }
                    x eq bv(handle * Val.TAG_MUL + Val.Tag.AddressObject.value)
                }
                v in amounts -> x eq amount(1)
                v in fresh ->
                    apply(SmtIntpFunctionSymbol.BV.BinOp.BvLShr(256), x, bv(Val.TAG_BITS)) eq bv(index + addresses.size + 1)
                else -> x bvult256 bv(65536)
            })
        }
        // Prefer inline arithmetic (object bit clear) and small persistent
        // ledger entries. This can also constrain inactive branches.
        val masks = mutableSetOf<TACSymbol.Var>()
        for (cmd in commands.filterIsInstance<AssignExpCmd>()) {
            when (val rhs = cmd.rhs) {
                is TACExpr.BinOp.BWAnd -> if (rhs.o2.constant() == 0x40.toBigInteger()) {
                    masks.add(cmd.lhs)
                }
                is TACExpr.BinRel.Eq -> if (rhs.o1.variable() in masks && rhs.o2.constant() == 0.toBigInteger()) {
                    term(cmd.lhs, Sort.BoolSort)?.let { constraints.add(it) }
                }
                is TACExpr.Select -> {
                    val map = (rhs.base as? TACExpr.Select)?.base?.variable() ?: continue
                    if (rhs.loc.constant() == 1.toBigInteger() && map.hasKeyword(TACKeyword.SOROBAN_CONTRACT_DATA)) {
                        val x = term(cmd.lhs) ?: continue
                        constraints.add(or((0..2).map { x eq amount(it) }))
                    }
                }
                else -> Unit
            }
        }
        constraints
    }
}
