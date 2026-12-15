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

import datastructures.stdcollections.*
import dwarf.Offset
import dwarf.RustType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import utils.Range
import utils.SourcePosition
import vc.data.*

class DWARFNamingMetasTest : TACBuilderAuxiliaries() {

    private fun live(name: String, v: TACSymbol.Var) =
        TACCmd.Simple.AnnotationCmd(
            TACMeta.SNIPPET,
            SnippetCmd.SolanaSnippetCmd.VariableBecomingLive(
                name,
                RustType.U64,
                mapOf(Offset(0UL) to DWARFExpression.ModelValue(v)),
                persist = true
            )
        )

    private val step = TACCmd.Simple.AnnotationCmd(
        TACMeta.SNIPPET,
        SnippetCmd.ExplicitDebugStep(Range.Range("src/lib.rs", SourcePosition(3U, 0U), SourcePosition(3U, 3U)))
    )

    /** The Rust name on each assigned variable's defining occurrence, and how many annotations are left. */
    private fun namesOf(code: CoreTACProgram): Pair<Map<TACSymbol.Var, String?>, Int> {
        val cmds = code.ltacStream().map { it.cmd }.toList()
        val names = cmds.filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .associate { it.lhs to it.lhs.meta[DWARFNamingMetas.RUST_NAME] }
        return names to cmds.count { it is TACCmd.Simple.AnnotationCmd }
    }

    @Test
    fun copiedRegisterNamesTheCopyAndTheValueItCopies() {
        val prog = TACProgramBuilder {
            a assign 5
            b assign a
            addCmd(live("amount", b))
            addCmd(step)
            c assign Add(bS, 1.asTACExpr)
            d assign 7
        }
        val (names, annotations) = namesOf(DWARFNamingMetas.rewrite(prog.code))
        assertEquals(mapOf(a to "amount", b to "amount", c to null, d to null), names)
        assertEquals(0, annotations)
    }

    @Test
    fun everyDefinitionReachingAJoinIsNamed() {
        val prog = TACProgramBuilder {
            jumpCond(x)
            jump {
                a assign 1
                jump(1)
            }
            jump {
                a assign 2
                jump(1)
            }
            jumpDest(1) {
                addCmd(live("fee", a))
                b assign a
            }
        }
        val out = DWARFNamingMetas.rewrite(prog.code)
        val named = out.ltacStream().map { it.cmd }.toList()
            .filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .filter { it.lhs == a }
            .map { it.lhs.meta[DWARFNamingMetas.RUST_NAME] }
        assertEquals(listOf("fee", "fee"), named)
    }

    @Test
    fun theInnermostNameStaysUnlessItIsSelf() {
        val prog = TACProgramBuilder {
            a assign 5
            addCmd(live("self", a))
            addCmd(live("vault", a))
            b assign 6
            addCmd(live("amount", b))
            addCmd(live("total", b))
        }
        val (names, _) = namesOf(DWARFNamingMetas.rewrite(prog.code))
        assertEquals(mapOf(a to "vault", b to "amount"), names)
    }

    /** `a = 1; if (x) { a = 2 }; fee is in a; a = 3`: both assignments before the join are named, the one after is not. */
    @Test
    fun onlyTheNearestDefinitionOnEachPathIsNamed() {
        val prog = TACProgramBuilder {
            a assign 1
            jumpCond(x)
            jump {
                a assign 2
                jump(1)
            }
            jump {
                nop
                jump(1)
            }
            jumpDest(1) {
                addCmd(live("fee", a))
                a assign 3
            }
        }
        val named = DWARFNamingMetas.rewrite(prog.code).ltacStream().map { it.cmd }.toList()
            .filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .filter { it.lhs == a }
            .associate { it.rhs.toString() to it.lhs.meta[DWARFNamingMetas.RUST_NAME] }
        assertEquals(listOf("fee", "fee", null), named.values.toList())
    }

    /** `a = 1; a = 2; loop { amount is in a; a = 3 }`: the loop's assignment reaches its own head, the hidden one does not. */
    @Test
    fun aLoopsDefinitionReachesItsHead() {
        val prog = TACProgramBuilder {
            a assign 1
            a assign 2
            jump(1) {
                addCmd(live("amount", a))
                a assign 3
                jump(1)
            }
        }
        val named = DWARFNamingMetas.rewrite(prog.code).ltacStream().map { it.cmd }.toList()
            .filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .map { it.lhs.meta[DWARFNamingMetas.RUST_NAME] }
        assertEquals(listOf(null, "amount", "amount"), named)
    }

    /** A struct of two `u64` fields seen as its second field, and as an enum whose layout is not known. */
    @Test
    fun aFieldNameReplacesAByteOffset() {
        fun access(name: String, type: RustType, v: TACSymbol.Var) = TACCmd.Simple.AnnotationCmd(
            TACMeta.SNIPPET,
            SnippetCmd.SolanaSnippetCmd.DirectMemoryAccess(name, type, Offset(8UL), DWARFExpression.ModelValue(v), persist = true)
        )
        val prog = TACProgramBuilder {
            a assign 5
            addCmd(access("state", RustType.U64, a))
            addCmd(live("meta.epoch", a))
            b assign 6
            addCmd(live("meta.epoch", b))
            addCmd(access("state", RustType.U64, b))
        }
        val (names, _) = namesOf(DWARFNamingMetas.rewrite(prog.code))
        assertEquals(mapOf(a to "meta.epoch", b to "meta.epoch"), names)
    }
}
