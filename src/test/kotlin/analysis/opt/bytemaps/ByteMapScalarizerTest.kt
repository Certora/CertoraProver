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
package analysis.opt.bytemaps

import analysis.CmdPointer
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import rules.MapModel
import rules.MapOrigin
import rules.RuleChecker.CmdPointerList
import rules.TWOSTAGE_META_MAPORIGIN
import rules.TWOSTAGE_META_MAP_MODEL
import rules.TWOSTAGE_META_MODEL
import rules.TWOSTAGE_META_VARORIGIN
import tac.StartBlock
import tac.Tag
import vc.data.TACBuilderAuxiliaries
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACProgramBuilder
import vc.data.TACSymbol
import vc.data.state.TACValue

class ByteMapScalarizerTest : TACBuilderAuxiliaries() {
    private val seven: TACValue = TACValue.valueOf(7L)

    /** Checks that the [analysis.opt.bytemaps.ScalarizerCalculator] detects the bases we expect it to detect */
    private fun assertScalarizedBases(prog: TACProgramBuilder.BuiltTACProgram, vararg expectedBases: TACSymbol.Var) {
        val bases = ScalarizerCalculator.goodBases(prog.code) { true }
        Assertions.assertEquals(expectedBases.toSet(), bases)
    }

    @Test
    fun basic() {
        val prog = TACProgramBuilder {
            bMap1[0x12a] assign b
            bMap2 assign bMap1
            c assign bMap2[0x12a]
        }
        assertScalarizedBases(prog, bMap1, bMap2)
    }

    @Test
    fun mapDefinitionTest() {
        val prog = TACProgramBuilder {
            bMap1 assign mapDef(listOf(aS), Add(aS, One), Tag.ByteMap)
            bMap2 assign bMap1
            c assign bMap2[0]
            d assign bMap2[2]
        }
        assertScalarizedBases(prog, bMap1, bMap2)
    }

    @Test
    fun dontMiss() {
        val prog = TACProgramBuilder {
            bMap1 assign mapDef(listOf(aS), ite(Lt(aS, bS), TACExpr.Unconstrained(Tag.Bit256), Zero), Tag.ByteMap)
            c assign bMap1[1]
            d assign bMap1[2]
            e assign bMap1[3]
        }
        assertScalarizedBases(prog, bMap1)
    }

    private fun origin(i: Int) = CmdPointer(StartBlock, i)

    private fun scalarHavocs(prog: TACProgramBuilder.BuiltTACProgram) =
        BytemapScalarizer.go(prog.code, { true }).analysisCache.graph.commands
            .mapNotNull { (_, cmd) ->
                (cmd as? TACCmd.Simple.AssigningCmd.AssignHavocCmd)?.takeIf { it.lhs.tag != Tag.ByteMap }
            }
            .associateBy { it.lhs.namePrefix }

    /**
     * Each scalar of a havoced map is that havoc at its location, and says so: the TwoStage rerun fixes the original
     * map there to the model's value of the scalar, whichever of its loads the optimizations merged or dropped. The
     * loads keep their own metas. Both used to be dropped, leaving every value read from a havoced account unfixed.
     */
    @Test
    fun mapHavocOriginReachesItsScalars() {
        val prog = TACProgramBuilder {
            havoc(bMap1)
            addMetaToLastCmd(TWOSTAGE_META_VARORIGIN, CmdPointerList(origin(1)))
            c assign bMap1[0x10]
            addMetaToLastCmd(TWOSTAGE_META_VARORIGIN, CmdPointerList(origin(2)))
            d assign bMap1[0x20]
            assumeExp(Eq(cS, dS))
        }
        Assertions.assertEquals(
            mapOf(
                "bMap1_10" to MapOrigin(listOf(origin(1)), 0x10.toBigInteger()),
                "bMap1_20" to MapOrigin(listOf(origin(1)), 0x20.toBigInteger()),
            ),
            scalarHavocs(prog).mapValues { it.value.meta[TWOSTAGE_META_MAPORIGIN] }
        )
        Assertions.assertEquals(
            listOf(listOf(origin(2))),
            BytemapScalarizer.go(prog.code, { true }).analysisCache.graph.commands
                .filter { (_, cmd) -> cmd.getLhs() == c }
                .map { (_, cmd) -> cmd.meta[TWOSTAGE_META_VARORIGIN]?.ptrs }
                .toList()
        )
    }

    /** In the rerun, a havoced map fixed at some locations fixes its scalars there. */
    @Test
    fun mapModelFixesItsScalars() {
        val prog = TACProgramBuilder {
            havoc(bMap1)
            addMetaToLastCmd(TWOSTAGE_META_MAP_MODEL, MapModel(mapOf(0x10.toBigInteger() to seven)))
            c assign bMap1[0x10]
            d assign bMap1[0x20]
            assumeExp(Eq(cS, dS))
        }
        Assertions.assertEquals(
            mapOf("bMap1_10" to seven, "bMap1_20" to null),
            scalarHavocs(prog).mapValues { it.value.meta[TWOSTAGE_META_MODEL] }
        )
    }
}
