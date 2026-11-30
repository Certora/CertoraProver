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

package sbf


import sbf.callgraph.MutableSbfCallGraph
import sbf.disassembler.*
import sbf.domains.*
import sbf.inliner.InlinerConfigFromFile
import sbf.callgraph.SbfCallGraph
import sbf.inliner.checkFramesOverlappingStackArguments
import sbf.inliner.inline
import sbf.support.FrameOverlapsStackArguments
import sbf.cfg.BinOp
import sbf.cfg.CondOp
import sbf.testing.SbfTestDSL
import org.junit.jupiter.api.*

private val globals = GlobalVariables(DefaultElfFileView)

class InlinerTest {

    @Test
    fun test01() {
        println("====== TEST 1 =======")
        /**
         * We just check that this exception is not thrown
        *    "CFG is not well-formed: entrypoint missing exit block After inline+simplify"
        **/
        val entrypoint = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                "foo"()
                "abort"()
                goto(1)
            }
            bb(1) {
               exit()
            }
        }

        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                "abort"()
                goto(1)
            }
            bb(1) {
                exit()
            }
        }
        entrypoint.normalize()
        foo.normalize()
        entrypoint.verify(true)
        foo.verify(true)

        val prog = MutableSbfCallGraph(mutableListOf(entrypoint, foo), setOf("entrypoint"), globals)
        val inlinerConfig = InlinerConfigFromFile(listOf(), listOf())
        val memSummaries = MemorySummaries()
        println("Program\n$prog\n")
        val inlinedProg = inline("entrypoint", prog, memSummaries, inlinerConfig)
        println("Inlined program\n$inlinedProg")
    }

    @Test
    fun test02() {
        println("====== TEST 2 =======")
        /**
         * Check that the preserved function `foo` is preserved by the Inliner.
         */
        val entrypoint = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                exit()
            }
        }

        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                exit()
            }
        }
        entrypoint.normalize()
        foo.normalize()
        entrypoint.verify(true)
        foo.verify(true)

        val prog = MutableSbfCallGraph(mutableListOf(entrypoint, foo), setOf("entrypoint"), globals, preservedCFGs = setOf("foo"))
        val inlinerConfig = InlinerConfigFromFile(listOf(), listOf())
        val memSummaries = MemorySummaries()
        println("Program\n$prog\n")
        val inlinedProg = inline("entrypoint", prog, memSummaries, inlinerConfig)
        println("Inlined program\n$inlinedProg")
        assert(inlinedProg.getCFG("foo") != null) { "CFG `foo` has not been preserved" }
    }

    @Test
    fun test03() {
        println("====== TEST 3 =======")
        /**
         * Check that the preserved function `bar` is preserved by the Inliner.
         * `bar` will not be in the set of preserved functions, but it will be transitively reachable from `foo`.
         */
        val entrypoint = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                exit()
            }
        }

        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                "bar"()
                exit()
            }
        }

        val bar = SbfTestDSL.makeCFG("bar") {
            bb(0) {
                exit()
            }
        }
        entrypoint.normalize()
        foo.normalize()
        bar.normalize()
        entrypoint.verify(true)
        foo.verify(true)
        bar.verify(true)

        val prog = MutableSbfCallGraph(
            mutableListOf(entrypoint, foo, bar),
            setOf("entrypoint"),
            globals,
            preservedCFGs = setOf("foo") // Observe that bar is not preserved, but it is transitively reachable from foo.
        )
        val inlinerConfig = InlinerConfigFromFile(listOf(), listOf())
        val memSummaries = MemorySummaries()
        println("Program\n$prog\n")
        val inlinedProg = inline("entrypoint", prog, memSummaries, inlinerConfig)
        println("Inlined program\n$inlinedProg")
        assert(inlinedProg.getCFG("foo") != null) { "CFG `foo` has not been preserved" }
        assert(inlinedProg.getCFG("bar") != null) { "CFG `bar` has not been preserved" }
    }

    @Test
    fun test04() {
        println("====== TEST 4 =======")
        /**
         * Check that the preserved function `bar` is *not* preserved by the Inliner.
         * `bar` will not be in the set of preserved functions, and it is not reachable from entrypoint or any preserved
         * function.
         */
        val entrypoint = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                exit()
            }
        }

        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                exit()
            }
        }

        val bar = SbfTestDSL.makeCFG("bar") {
            bb(0) {
                exit()
            }
        }
        entrypoint.normalize()
        foo.normalize()
        bar.normalize()
        entrypoint.verify(true)
        foo.verify(true)
        bar.verify(true)

        val prog = MutableSbfCallGraph(
            mutableListOf(entrypoint, foo, bar),
            setOf("entrypoint"),
            globals,
            preservedCFGs = setOf("foo") // Bar is not preserved, and it is also not reachable from any preserved CFG.
        )
        val inlinerConfig = InlinerConfigFromFile(listOf(), listOf())
        val memSummaries = MemorySummaries()
        println("Program\n$prog\n")
        val inlinedProg = inline("entrypoint", prog, memSummaries, inlinerConfig)
        println("Inlined program\n$inlinedProg")
        assert(inlinedProg.getCFG("foo") != null) { "CFG `foo` has not been preserved" }
        assert(inlinedProg.getCFG("bar") == null) { "CFG `bar` has been preserved" }
    }

    private val noInlinerConfig = InlinerConfigFromFile(listOf(), listOf())

    /** A program whose `entrypoint` runs [entryBody] and then calls `foo`, which runs [fooBody]. */
    private fun callToFoo(
        entryBody: SbfTestDSL.BlockBuilderScope.() -> Unit,
        fooBody: SbfTestDSL.BlockBuilderScope.() -> Unit = { r0 = r5[-4096] },
    ): MutableSbfCallGraph {
        val entrypoint = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                entryBody()
                "foo"()
                exit()
            }
        }
        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                fooBody()
                exit()
            }
        }
        entrypoint.normalize()
        foo.normalize()
        return MutableSbfCallGraph(mutableListOf(entrypoint, foo), setOf("entrypoint"), globals)
    }

    private fun checkFrames(prog: SbfCallGraph) =
        checkFramesOverlappingStackArguments("entrypoint", prog, noInlinerConfig)

    private fun assertOverlapReported(function: String, frameBytes: Int, prog: SbfCallGraph) {
        val error = assertThrows<FrameOverlapsStackArguments> { checkFrames(prog) }
        Assertions.assertEquals(6002, error.userInfo.code)
        Assertions.assertTrue(
            error.userInfo.msg.startsWith("Function \"$function\" uses at least $frameBytes bytes of stack")
        ) { error.userInfo.msg }
    }

    @Test
    fun `a frame larger than the compiled frame that passes stack arguments is reported`() {
        assertOverlapReported("entrypoint", 4200, callToFoo({
            r1 = r10[-4200]
            r10[-4096] = r1
            r5 = r10
        }))
    }

    @Test
    fun `a stack address below the compiled frame counts as frame use`() {
        assertOverlapReported("entrypoint", 4400, callToFoo({
            r1 = r10
            BinOp.ADD(r1, -4400)
            r10[-4096] = r1
            r5 = r10
        }))
    }

    @Test
    fun `a stack address computed by subtraction and copies counts as frame use`() {
        assertOverlapReported("entrypoint", 4500, callToFoo({
            r1 = r10
            BinOp.SUB(r1, 4000)
            r2 = r1
            BinOp.SUB(r2, 500)
            r10[-4096] = r2
            r5 = r10
        }))
    }

    @Test
    fun `a callee whose only call is external is checked`() {
        assertOverlapReported("foo", 4200, callToFoo({}, fooBody = {
            r1 = r10[-4200]
            r5 = r10
            "sol_memset_"()
        }))
    }

    /**
     * A program whose `entrypoint` reads `r10 - 4200` and calls `foo` from a block shared by two paths, where the
     * paths set `r5` to [r5OnLeft] and [r5OnRight].
     */
    private fun sharedCallToFoo(
        r5OnLeft: SbfTestDSL.BlockBuilderScope.() -> Unit,
        r5OnRight: SbfTestDSL.BlockBuilderScope.() -> Unit,
    ): MutableSbfCallGraph {
        val entrypoint = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                r1 = r10[-4200]
                br(CondOp.EQ(r1, 0UL), 1, 2)
            }
            bb(1) {
                r5OnLeft()
                goto(3)
            }
            bb(2) {
                r5OnRight()
                goto(3)
            }
            bb(3) {
                "foo"()
                exit()
            }
        }
        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                r0 = r5[-4096]
                exit()
            }
        }
        entrypoint.normalize()
        foo.normalize()
        return MutableSbfCallGraph(mutableListOf(entrypoint, foo), setOf("entrypoint"), globals)
    }

    @Test
    fun `stack arguments passed from a call shared by several paths are seen`() {
        assertOverlapReported("entrypoint", 4200, sharedCallToFoo({ r5 = r10 }, { r5 = r10 }))
    }

    @Test
    fun `r5 is not a stack argument when only some paths set it to r10`() {
        checkFrames(sharedCallToFoo({ r5 = r10 }, {
            r5 = r10
            BinOp.ADD(r5, -40)
        }))
    }

    @Test
    fun `restoring scratch registers keeps r10 a stack address`() {
        val entrypoint = SbfTestDSL.makeCFG("entrypoint") {
            bb(0) {
                push("__muloti4", 0UL)
                pop("__muloti4", 0UL)
                goto(1)
            }
            bb(1) {
                r1 = r10[-4200]
                r5 = r10
                "foo"()
                exit()
            }
        }
        val foo = SbfTestDSL.makeCFG("foo") {
            bb(0) {
                r0 = r5[-4096]
                exit()
            }
        }
        entrypoint.normalize()
        foo.normalize()
        val prog = MutableSbfCallGraph(mutableListOf(entrypoint, foo), setOf("entrypoint"), globals)
        assertOverlapReported("entrypoint", 4200, prog)
    }

    @Test
    fun `an indirect call can pass stack arguments`() {
        assertOverlapReported("entrypoint", 4200, callToFoo({
            r1 = r10[-4200]
            r5 = r10
            callx(r2)
            r5 = 0
        }))
    }

    @Test
    fun `a register clobbered by an indirect call is no longer a stack address`() {
        checkFrames(callToFoo({
            r2 = r10
            BinOp.SUB(r2, 4000)
            callx(r3)
            BinOp.SUB(r2, 200)
            r1 = r2[0]
            r5 = r10
        }))
    }

    @Test
    fun `a frame larger than the compiled frame without stack arguments is not reported`() {
        checkFrames(callToFoo({
            r1 = r10[-4200]
        }))
    }

    @Test
    fun `the address of a local in r5 is not a stack argument`() {
        checkFrames(callToFoo({
            r1 = r10[-4200]
            r5 = r10
            BinOp.ADD(r5, -40)
        }))
    }

    @Test
    fun `a register clobbered by a call is no longer a stack address`() {
        checkFrames(callToFoo({
            r2 = r10
            BinOp.SUB(r2, 4000)
            r5 = r10
            "foo"()
            BinOp.SUB(r2, 200)
            r1 = r2[0]
        }))
    }

    @Test
    fun `stack arguments within the compiled frame are not reported`() {
        checkFrames(callToFoo({
            r1 = r10[-4000]
            r10[-4096] = r1
            r5 = r10
        }))
    }

    @Test
    fun `inlining an already inlined program does not check frames`() {
        val prog = callToFoo({
            r1 = r10[-4000]
            r10[-4096] = r1
            r5 = r10
        }, fooBody = {
            r0 = r5[-4096]
            r1 = r10[-200]
        })
        checkFrames(prog)
        val inlined = inline("entrypoint", prog, MemorySummaries(), noInlinerConfig)
        inline("entrypoint", inlined, MemorySummaries(), noInlinerConfig)
    }
}
