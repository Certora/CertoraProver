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

package sbf.dwarf

import analysis.CmdPointer
import analysis.TACCommandGraph
import com.certora.collect.*
import datastructures.stdcollections.*
import dwarf.RustType
import tac.MetaKey
import tac.NBId
import utils.*
import vc.data.*
import vc.data.SnippetCmd.SolanaSnippetCmd
import vc.data.tacexprutil.asConstOrNull
import vc.data.tacexprutil.asVarOrNull
import java.math.BigInteger

/**
 * Keep-names on Solana: the DWARF snippets that name Rust locals become metas on the TAC variables they name, and all
 * the debugger's snippets are dropped.
 *
 * Snippets are commands: kept through the optimizations they hold their variables alive and block folding, copy
 * propagation and block merging (a keep-names dump had 6x the variables of the plain one). A meta on a variable's
 * defining occurrence changes nothing: the name goes where the variable goes and is lost with it. The frames and the
 * debug steps only give positions, which the commands' bytecode addresses also give.
 *
 * A local that is a reference also names the memory it points to: a load at the reference plus a constant is named
 * with the referent's field there (`record_array.data_ptr[3].active_amount`), and so is the value a store writes
 * there. This is done here, before the optimizations fold the pointer into constant addresses.
 */
object DWARFNamingMetas {
    /** The Rust value a variable is assigned: `vault`, `params.amount_in`; on its defining occurrence. */
    val RUST_NAME = MetaKey<String>("sbf.rust.name")

    /** For a Rust reference, the DWARF type id of what it points to, so a reader can lay out that memory. */
    val RUST_REFERENT = MetaKey<String>("sbf.rust.referent")

    private data class Name(
        val name: String,
        val referent: RustType?,
        val referentId: String?,
        val isSelf: Boolean,
        /** The name ends in a byte offset (`stake_state+104`): its type's layout does not say what is there. */
        val isByteOffset: Boolean,
    ) {
        /** Whether [other], a name for the same value that comes later, says more. */
        fun yieldsTo(other: Name) = isSelf || (isByteOffset && !other.isByteOffset)
    }

    fun rewrite(code: CoreTACProgram): CoreTACProgram {
        val names = mutableMapOf<CmdPointer, Name>()
        val def = ReachingDefinitions(code.analysisCache.graph)
        val dropped = mutableListOf<CmdPointer>()
        for ((ptr, cmd) in code.ltacStream()) {
            val snippet = (cmd as? TACCmd.Simple.AnnotationCmd)?.annot?.takeIf { it.k == TACMeta.SNIPPET }?.v
            val named = when (snippet) {
                is SolanaSnippetCmd.VariableBecomingLive ->
                    snippet.expressions.mapNotNull { (offset, e) ->
                        ((e as? DWARFExpression.ModelValue)?.symbol as? TACSymbol.Var)?.let {
                            it to snippet.baseVariableType.name(snippet.variableName, offset.offset)
                        }
                    }

                is SolanaSnippetCmd.DirectMemoryAccess -> {
                    val v = (snippet.expression as? DWARFExpression.ModelValue)?.symbol as? TACSymbol.Var
                    val type = snippet.baseVariableType.asNonReferenceType()
                    listOfNotNull(v?.let { it to type.name(snippet.variableName, snippet.offsetIntoStruct.offset) })
                }

                is SolanaSnippetCmd.ExplicitDebugPushAction,
                is SolanaSnippetCmd.ExplicitDebugPopAction,
                is SnippetCmd.ExplicitDebugStep -> emptyList()

                else -> continue
            }
            dropped += ptr
            for ((v, name) in named) {
                nameDefinitions(v, ptr, name, names, def)
            }
        }
        nameMemory(names, def)
        fun named(cmd: TACCmd.Simple.AssigningCmd, name: Name) = object : DefaultTACCmdMapper() {
            override fun mapLhs(t: TACSymbol.Var) =
                t.withMeta(RUST_NAME, name.name).withMetaIfNotNull(RUST_REFERENT, name.referentId)
        }.map(cmd)
        return code.patching { p ->
            names.forEachEntry { (site, name) ->
                val cmd = code.analysisCache.graph.elab(site).cmd
                if (cmd is TACCmd.Simple.AssigningCmd) {
                    p.replaceCommand(site, listOf(named(cmd, name)))
                }
            }
            dropped.forEach(p::delete)
        }
    }

    /**
     * Names every definition of [v] that reaches [ptr] (a register joins several), and through register copies the
     * definitions they copy: copy propagation keeps the copied variable and drops the copy, the one a local lives in.
     * The first name a definition gets is the innermost frame's, except that a later name replaces a `self`, and a
     * later name that reaches a field (`meta.lockup.epoch`) replaces one that stops at a byte offset
     * (`stake_state+112`, the same bytes seen through an enum whose layout DWARF does not give). Which of two such
     * names comes first depends on the order of the blocks.
     */
    private fun nameDefinitions(
        v: TACSymbol.Var,
        ptr: CmdPointer,
        name: Name,
        names: MutableMap<CmdPointer, Name>,
        def: ReachingDefinitions,
    ) {
        var todo = listOf(v to ptr)
        repeat(MAX_COPY_CHAIN) {
            todo = todo.flatMap { (u, at) ->
                def.defSitesOf(u, at).take(MAX_JOINED_DEFINITIONS).mapNotNull { site ->
                    val old = names[site]
                    if (old != null && !old.yieldsTo(name)) {
                        return@mapNotNull null
                    }
                    names[site] = name
                    val cmd = def.graph.elab(site).cmd
                    (cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs?.asVarOrNull?.let { it to site }
                }
            }
        }
    }

    /** Names each load (its result) and store (the definition of the value it writes) at a named reference plus a constant. */
    private fun nameMemory(names: MutableMap<CmdPointer, Name>, def: ReachingDefinitions) {
        val graph = def.graph
        /** The named references, with what each points to. */
        val anchors = names.entries.mapNotNull { (site, n) -> n.referent?.let { site to (n to it) } }.toMap()
        fun fieldAt(loc: TACSymbol, ptr: CmdPointer): Name? {
            var sym = loc as? TACSymbol.Var ?: return null
            var at = ptr
            var offset = BigInteger.ZERO
            repeat(MAX_ADDRESS_CHAIN) {
                val site = def.defSitesOf(sym, at).singleOrNull() ?: return null
                anchors[site]?.let { (anchor, referent) ->
                    val size = referent.size().toBigInteger().takeIf { it > BigInteger.ZERO } ?: return null
                    // past its referent, a pointer indexes an array of them: a slice's data pointer
                    val (index, rest) = offset.divideAndRemainder(size).let { it[0] to it[1] }
                    val indexed = anchor.name + "[$index]".takeIf { index > BigInteger.ZERO }.orEmpty()
                    return referent.name(indexed, rest.toLong().toULong())
                }
                val rhs = (graph.elab(site).cmd as? TACCmd.Simple.AssigningCmd.AssignExpCmd)?.rhs ?: return null
                val operands = (rhs as? TACExpr.Vec.Add)?.ls ?: (rhs as? TACExpr.Vec.IntAdd)?.ls ?: return null
                val base = operands.singleOrNull { it.asVarOrNull != null }?.asVarOrNull ?: return null
                offset += operands.singleOrNull { it.asConstOrNull != null }?.asConstOrNull ?: return null
                sym = base
                at = site
            }
            return null
        }
        for ((ptr, cmd) in graph.commands) {
            when (cmd) {
                is TACCmd.Simple.AssigningCmd.ByteLoad ->
                    fieldAt(cmd.loc, ptr)?.let { names.putIfAbsent(ptr, it) }

                is TACCmd.Simple.AssigningCmd.ByteStore -> {
                    val value = cmd.value as? TACSymbol.Var ?: continue
                    val field = fieldAt(cmd.loc, ptr) ?: continue
                    def.defSitesOf(value, ptr).singleOrNull()?.let { names.putIfAbsent(it, field) }
                }

                else -> {}
            }
        }
    }

    /**
     * The assignments to a variable that reach a command: the sets [analysis.dataflow.LooseDefAnalysis] gives, found
     * by walking back from the command to the nearest assignment on each path.
     *
     * The program here is the unoptimized one, half a million commands that assign the same registers and stack slots
     * over and over, where that analysis' dataflow joins a map of all of them at every block. The walks are short for
     * the same reason, and a variable is asked for at the same block many times.
     */
    private class ReachingDefinitions(val graph: TACCommandGraph) {
        /** For each variable, the positions of its assignments in each block, ascending. */
        private val assignments = mutableMapOf<TACSymbol.Var, MutableMap<NBId, MutableList<Int>>>()
        private val atEntry = mutableMapOf<TACSymbol.Var, MutableMap<NBId, TreapSet<CmdPointer>>>()

        init {
            for ((ptr, cmd) in graph.commands) {
                if (cmd is TACCmd.Simple.AssigningCmd) {
                    assignments.getOrPut(cmd.lhs, ::mutableMapOf).getOrPut(ptr.block, ::mutableListOf) += ptr.pos
                }
            }
        }

        /** The assignments to [v] that reach [ptr], each strictly before it. */
        fun defSitesOf(v: TACSymbol.Var, ptr: CmdPointer): Set<CmdPointer> {
            val inBlocks = assignments[v] ?: return treapSetOf()
            inBlocks[ptr.block]?.findLast { it < ptr.pos }?.let { return treapSetOf(CmdPointer(ptr.block, it)) }
            return atEntry.getOrPut(v, ::mutableMapOf).getOrPut(ptr.block) {
                var defs = treapSetOf<CmdPointer>()
                val visited = mutableSetOf<NBId>()
                val work = ArrayDeque(graph.pred(ptr.block))
                while (work.isNotEmpty()) {
                    val block = work.removeLast()
                    if (!visited.add(block)) {
                        continue
                    }
                    val last = inBlocks[block]?.last()
                    if (last != null) {
                        defs += CmdPointer(block, last)
                    } else {
                        work += graph.pred(block)
                    }
                }
                defs
            }
        }
    }

    private const val MAX_ADDRESS_CHAIN = 8
    private const val MAX_COPY_CHAIN = 4
    private const val MAX_JOINED_DEFINITIONS = 8

    /** `name.field[i].field` at byte [offset] of this type, and the referent's type id when that member is a reference. */
    private fun RustType.name(name: String, offset: ULong): Name {
        val path = StringBuilder(name)
        var type = this
        var rest = offset
        while (true) {
            when (type) {
                is RustType.Struct -> {
                    val field = type.fields
                        .filter { it.offset.offset <= rest && rest - it.offset.offset < it.fieldType().size() }
                        .maxByOrNull { it.offset.offset }
                        ?: break
                    path.append('.').append(field.name)
                    rest -= field.offset.offset
                    type = field.fieldType()
                }

                is RustType.Array -> {
                    val elementSize = type.elementType().size().takeIf { it > 0UL } ?: break
                    path.append('[').append(rest / elementSize).append(']')
                    rest %= elementSize
                    type = type.elementType()
                }

                else -> break
            }
        }
        if (rest != 0UL) {
            path.append('+').append(rest)
        }
        val reference = (type as? RustType.Reference)?.takeIf { rest == 0UL }
        return Name(
            path.toString(),
            reference?.referent(),
            reference?.referentId()?.let { "${it.offset}_${it.header_offest}" },
            isSelf = name == "self",
            isByteOffset = rest != 0UL
        )
    }

    // [RustType.Array.getByteSize] counts its elements at the default size, not theirs
    private fun RustType.size(): ULong = when (this) {
        is RustType.Array -> numberOfElements.toULong() * elementType().size()
        else -> getByteSize()
    }
}
