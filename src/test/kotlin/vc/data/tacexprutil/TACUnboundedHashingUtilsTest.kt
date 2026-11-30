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

package vc.data.tacexprutil

import config.Config
import evm.EVM_BYTES_IN_A_WORD
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tac.Tag
import utils.*
import vc.data.HashFamily
import vc.data.TACCmd
import vc.data.TACExpr
import vc.data.TACExprFactUntyped
import vc.data.TACSymbol
import vc.data.asTACExpr
import java.math.BigInteger

class TACUnboundedHashingUtilsTest {
    private val map = TACSymbol.Var("m", Tag.ByteMap)
    private val len = TACSymbol.Var("len", Tag.Bit256)
    private val boundWords = Config.PreciseHashingLengthBound.get().divRoundUp(EVM_BYTES_IN_A_WORD)

    /** the hash of [length] bytes of [map], with the temporaries it is unfolded into inlined back */
    private fun hash(length: TACExpr, leadingConstants: List<BigInteger>): TACExpr {
        val hashing = TACUnboundedHashingUtils.fromByteMapRange(
            hashFamily = HashFamily.Keccack,
            map = map,
            length = length,
            leadingConstants = leadingConstants,
        )
        val defs = hashing.cmdsToAdd
            .filterIsInstance<TACCmd.Simple.AssigningCmd.AssignExpCmd>()
            .associate { it.lhs to it.rhs }
        val inliner = object : DefaultTACExprTransformer() {
            override fun transformVar(exp: TACExpr.Sym.Var) = defs[exp.s]?.let(::transform) ?: exp
        }
        return inliner.transform(hashing.exp)
    }

    /** the hashed words, printed, so that tags of subexpressions don't matter */
    private fun words(hash: TACExpr) = (hash as TACExpr.SimpleHash).args.map(TACExpr::toString)

    /**
     * The hash of [len] bytes of [map] as a case split on [len]: for each case, the upper bound on [len] that
     * selects it, mapped to the words it hashes. Beyond the last case the hash is an unconstrained variable.
     */
    private fun cases(leadingConstants: List<BigInteger>): Map<BigInteger, List<String>> =
        buildMap {
            var e = hash(len.asSym(), leadingConstants)
            while (e is TACExpr.TernaryExp.Ite) {
                val cond = e.i as TACExpr.BinRel.Le
                assertEquals(len, cond.o1.asVarOrNull)
                this[cond.o2.asConst] = words(e.t)
                e = e.e
            }
            assertTrue(e.isVar && e.asVarOrNull != len)
        }

    private fun word(i: Int) =
        TACExprFactUntyped { Select(map.asSym(), Add(TACExpr.zeroExpr, number(i * EVM_BYTES_IN_A_WORD))) }.toString()

    private fun bytes(words: Int) = (words * EVM_BYTES_IN_A_WORD).toBigInteger()

    @Test
    fun noLeadingConstants() {
        assertEquals(
            (0..boundWords).associate { n -> bytes(n) to List(n, ::word) },
            cases(emptyList()),
        )
    }

    /** A length of exactly the leading constants hashes them alone, as a constant length does. */
    @Test
    fun lengthOfExactlyTheLeadingConstants() {
        val c0 = BigInteger.valueOf(0x11)
        val c1 = BigInteger.valueOf(0x22)
        val constants = listOf(c0, c1).map { it.asTACExpr.toString() }
        assertEquals(
            (0..boundWords).associate { n -> bytes(n + 2) to constants + List(n) { word(it + 2) } },
            cases(listOf(c0, c1)),
        )
        assertEquals(constants, words(hash(bytes(2).asTACExpr, listOf(c0, c1))))
    }
}
