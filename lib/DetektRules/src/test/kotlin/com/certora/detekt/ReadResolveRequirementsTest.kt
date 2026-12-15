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

package com.certora.detekt

import io.gitlab.arturbosch.detekt.api.Finding
import io.gitlab.arturbosch.detekt.rules.KotlinCoreEnvironmentTest
import io.gitlab.arturbosch.detekt.test.*
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

@KotlinCoreEnvironmentTest
class ReadResolveRequirementsTest(val env: KotlinCoreEnvironment) {
    val library = """
        package java.io
        interface Serializable
        interface Externalizable : Serializable
    """

    fun lint(code: String): List<Finding> =
        ReadResolveRequirements(TestConfig()).lintWithContext(env, code, library)

    fun lintBoth(code: String): Pair<List<Finding>, List<Finding>> =
        SerializableObjectNeedsReadResolve(TestConfig()).lintWithContext(env, code, library) to lint(code)

    fun assertSingleFindingContaining(code: String, expectedSubstring: String) {
        val findings = lint(code)
        assertEquals(1, findings.size) { "Expected 1 finding, got: ${findings.map { it.message }}" }
        assertTrue(findings.single().message.contains(expectedSubstring)) {
            "Expected message containing '$expectedSubstring', got: '${findings.single().message}'"
        }
    }

    // --- Signature checks ---

    @Test
    fun objectWithBadSignatureFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve() = Foo
            }
        """
        assertSingleFindingContaining(code, "wrong signature")
    }

    @Test
    fun objectWithParameterizedReadResolveFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(x: Int): Any = Foo
            }
        """
        assertSingleFindingContaining(code, "wrong signature")
    }

    @Test
    fun classWithBadSignatureFails() {
        val code = """
            class Foo : java.io.Serializable {
                private fun readResolve() = Foo()
            }
        """
        assertSingleFindingContaining(code, "wrong signature")
    }

    @Test
    fun memberExtensionReadResolveFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun Foo.readResolve(): Any = Foo
            }
        """
        val (missingFindings, reqFindings) = lintBoth(code)
        assertEquals(0, missingFindings.size)
        assertEquals(1, reqFindings.size)
        assertTrue(reqFindings.single().message.contains("wrong signature"))
    }

    @Test
    fun suspendReadResolveFails() {
        val code = """
            object Foo : java.io.Serializable {
                private suspend fun readResolve(): Any = Foo
            }
        """
        val (missingFindings, reqFindings) = lintBoth(code)
        assertEquals(0, missingFindings.size)
        assertEquals(1, reqFindings.size)
        assertTrue(reqFindings.single().message.contains("wrong signature"))
    }

    @Test
    fun jvmNameRenamingAwayFromReadResolveFails() {
        val code = """
            object Foo : java.io.Serializable {
                @JvmName("other")
                fun readResolve(): Any = Foo
            }
        """
        val (missingFindings, reqFindings) = lintBoth(code)
        assertEquals(0, missingFindings.size)
        assertEquals(1, reqFindings.size)
        assertTrue(reqFindings.single().message.contains("wrong signature"))
    }

    @Test
    fun jvmNameAliasingToReadResolvePassesAndIsValidated() {
        val validCode = """
            object Foo : java.io.Serializable {
                @JvmName("readResolve")
                fun resolve(): Any = Foo
            }
        """
        val (missingValid, reqValid) = lintBoth(validCode)
        assertEquals(0, missingValid.size)
        assertEquals(0, reqValid.size)

        val badCode = """
            object Foo : java.io.Serializable {
                @JvmName("readResolve")
                fun resolve(): Any = this
            }
        """
        val (missingBad, reqBad) = lintBoth(badCode)
        assertEquals(0, missingBad.size)
        assertEquals(1, reqBad.size)
        assertTrue(reqBad.single().message.contains("Returning 'this'"))
    }

    @Test
    fun combinedRulesProduceNoDuplicates() {
        val missingCode = """
            object Foo : java.io.Serializable
        """
        val (missing1, req1) = lintBoth(missingCode)
        assertEquals(1, missing1.size)
        assertEquals(0, req1.size)

        val badSigCode = """
            object Foo : java.io.Serializable {
                private fun readResolve() = Foo
            }
        """
        val (missing2, req2) = lintBoth(badSigCode)
        assertEquals(0, missing2.size)
        assertEquals(1, req2.size)
    }

    @Test
    fun nonSerializableTypesAreIgnored() {
        val code = """
            object Foo {
                private fun readResolve(): Any = this
            }
            class Bar {
                private fun readResolve(): Any = "not a Bar"
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun enumReadResolveIsIgnored() {
        val code = """
            enum class Color : java.io.Serializable {
                RED;
                private fun readResolve(): Any = this
            }
        """
        assertEquals(0, lint(code).size)
    }

    // --- Object checks ---

    @Test
    fun objectReturningSelfByNamePasses() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = Foo
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun objectReturningSelfInBlockPasses() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any {
                    return Foo
                }
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun nestedObjectReturningQualifiedSelfPasses() {
        val code = """
            object Outer {
                object Foo : java.io.Serializable {
                    private fun readResolve(): Any = Outer.Foo
                }
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun objectReturningThisExpressionFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectReturningQualifiedThisFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this@Foo
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectReturningParenthesizedThisFailsWithThisMessage() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = (this)
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectReturningCastThisFailsWithThisMessage() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this as Foo
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectReturningThisInBlockFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any {
                    return this
                }
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectReturningThisAfterStatementsFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun checkIt() {}
                private fun readResolve(): Any {
                    checkIt()
                    return this
                }
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectReturningThisInBranchFails() {
        val code = """
            object Foo : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any = if (cond) Foo else this
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectReturningThisViaNestedReturnInExpressionBodyFails() {
        val elvisCode = """
            object Foo : java.io.Serializable {
                val cache: Foo? = null
                private fun readResolve(): Any = cache ?: return this
            }
        """
        assertSingleFindingContaining(elvisCode, "Returning 'this'")

        val ifCode = """
            object Foo : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any = if (cond) Foo else return this
            }
        """
        assertSingleFindingContaining(ifCode, "Returning 'this'")

        val runCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = run { return this }
            }
        """
        assertSingleFindingContaining(runCode, "Returning 'this'")
    }

    @Test
    fun objectReturningIncompatibleTypeViaNestedReturnInExpressionBodyFails() {
        val code = """
            object Foo : java.io.Serializable {
                val cache: Foo? = null
                private fun readResolve(): Any = cache ?: return "bad"
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun objectReturningThisViaScopeFunctionsFails() {
        val alsoCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this.also { it.hashCode() }
            }
        """
        assertSingleFindingContaining(alsoCode, "Returning 'this'")

        val applyCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this.apply { hashCode() }
            }
        """
        assertSingleFindingContaining(applyCode, "Returning 'this'")

        val takeIfCode = """
            object Foo : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any = this.takeIf { cond } ?: Foo
            }
        """
        assertSingleFindingContaining(takeIfCode, "Returning 'this'")

        val takeUnlessCode = """
            object Foo : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any = this.takeUnless { cond } ?: Foo
            }
        """
        assertSingleFindingContaining(takeUnlessCode, "Returning 'this'")

        val runCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = run { this }
            }
        """
        assertSingleFindingContaining(runCode, "Returning 'this'")

        val receiverRunCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this.run { this }
            }
        """
        assertSingleFindingContaining(receiverRunCode, "Returning 'this'")

        val withCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = with(this) { this }
            }
        """
        assertSingleFindingContaining(withCode, "Returning 'this'")

        val letCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this.let { it }
            }
        """
        assertSingleFindingContaining(letCode, "Returning 'this'")

        val implicitAlsoCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = also { it.hashCode() }
            }
        """
        assertSingleFindingContaining(implicitAlsoCode, "Returning 'this'")

        val implicitLetCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = let { it }
            }
        """
        assertSingleFindingContaining(implicitLetCode, "Returning 'this'")

        val labeledRunReturnCode = """
            object Foo : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any = run {
                    if (cond) return@run this
                    Foo
                }
            }
        """
        assertSingleFindingContaining(labeledRunReturnCode, "Returning 'this'")
    }

    @Test
    fun objectScopeFunctionsReturningSingletonPass() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = this.let { Foo }
            }
        """
        assertEquals(0, lint(code).size)

        val emptyRunCode = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = run { }
            }
        """
        assertSingleFindingContaining(emptyRunCode, "incompatible type")
    }

    @Test
    fun objectReturningThisViaNonLocalReturnFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any {
                    listOf(1).forEach {
                        return this
                    }
                    return Foo
                }
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    @Test
    fun objectWithLocalFunctionReturnPasses() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any {
                    fun helper(): Int {
                        return 42
                    }
                    val ignored = run {
                        return@run "hello"
                    }
                    helper()
                    ignored.length
                    return Foo
                }
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun objectReturningOtherObjectFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = Bar
            }
            object Bar
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun objectReturningSiblingObjectFails() {
        val code = """
            sealed class Base : java.io.Serializable {
                object Foo : Base() {
                    private fun readResolve(): Any = Bar
                }
                object Bar : Base() {
                    private fun readResolve(): Any = Bar
                }
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun objectReturningPrimitiveFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = 42
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun objectReturningNullFails() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any? = null
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun objectReturningIncompatibleTypeInBranchFails() {
        val code = """
            object Foo : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any {
                    if (cond) {
                        return "bad"
                    }
                    return Foo
                }
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun objectThrowingExceptionPasses() {
        val code = """
            object Foo : java.io.Serializable {
                private fun readResolve(): Any = throw IllegalStateException("bad")
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun objectOverridingReadResolveWithThisStillFails() {
        val code = """
            open class Base : java.io.Serializable {
                protected open fun readResolve(): Any = Base()
            }
            object Sub : Base() {
                override fun readResolve(): Any = this
            }
        """
        assertSingleFindingContaining(code, "Returning 'this'")
    }

    // --- Class checks ---

    @Test
    fun classReturningNewInstancePasses() {
        val code = """
            class Foo : java.io.Serializable {
                private fun readResolve(): Any = Foo()
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classReturningSubtypePasses() {
        val code = """
            open class Base : java.io.Serializable {
                protected fun readResolve(): Any = Sub()
            }
            class Sub : Base()
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classReturningGenericInstancePasses() {
        val code = """
            class Box<T>(val value: T) : java.io.Serializable {
                private fun readResolve(): Any = Box(value)
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classReturningThisExpressionFails() {
        val code = """
            class Foo : java.io.Serializable {
                private fun readResolve(): Any = this
            }
        """
        assertSingleFindingContaining(code, "has no effect")
    }

    @Test
    fun classReturningThisInSingleStatementBlockFails() {
        val code = """
            class Foo : java.io.Serializable {
                private fun readResolve(): Any {
                    return this
                }
            }
        """
        assertSingleFindingContaining(code, "has no effect")
    }

    @Test
    fun classReturningThisAfterValidationPasses() {
        val code = """
            class Foo(val x: Int) : java.io.Serializable {
                private fun readResolve(): Any {
                    check(x >= 0)
                    return this
                }
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classWithSideEffectingConditionReturningThisPasses() {
        val code = """
            class Foo : java.io.Serializable {
                private fun validate(): Boolean = true
                private fun readResolve(): Any = if (validate()) this else this
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classReturningNestedReturnAlongsideThisInBlockIsNotTrivial() {
        val validCode = """
            class Foo(val id: Int) : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any {
                    return if (cond) this else return Foo(id)
                }
            }
        """
        assertEquals(0, lint(validCode).size)

        val badCode = """
            class Foo(val id: Int) : java.io.Serializable {
                var cond = true
                private fun readResolve(): Any {
                    return if (cond) this else return "bad"
                }
            }
        """
        assertSingleFindingContaining(badCode, "incompatible type")
    }

    @Test
    fun classOverridingReadResolveWithThisPasses() {
        val code = """
            open class Base : java.io.Serializable {
                protected open fun readResolve(): Any = Base()
            }
            class Sub : Base() {
                override fun readResolve(): Any = this
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classReturningCachedOrThisViaElvisPasses() {
        val code = """
            class Foo(val id: Int) : java.io.Serializable {
                companion object {
                    val cache = mutableMapOf<Int, Foo>()
                }
                private fun readResolve(): Any = cache[id] ?: this
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classWithWhenTryCatchAndSmartCastPassesAndCatchesBadBranches() {
        val validCode = """
            class Foo(val x: Int) : java.io.Serializable {
                private fun find(): Foo? = null
                private fun readResolve(): Any {
                    val maybe = find()
                    if (maybe != null) {
                        return maybe
                    }
                    return when (x) {
                        0 -> try { Foo(0) } catch (_: Exception) { Foo(1) }
                        else -> this
                    }
                }
            }
        """
        assertEquals(0, lint(validCode).size)

        val smartCastAnyCode = """
            class Foo : java.io.Serializable {
                private fun anyVal(): Any = Foo()
                private fun readResolve(): Any {
                    val v = anyVal()
                    if (v is Foo) {
                        return v
                    }
                    return Foo()
                }
            }
        """
        assertEquals(0, lint(smartCastAnyCode).size)

        val badTryCatchCode = """
            class Foo : java.io.Serializable {
                private fun readResolve(): Any = try { Foo() } catch (_: Exception) { "bad" }
            }
        """
        assertSingleFindingContaining(badTryCatchCode, "incompatible type")

        val badWhenCode = """
            class Foo(val x: Int) : java.io.Serializable {
                private fun readResolve(): Any = when (x) {
                    0 -> Foo(0)
                    else -> 123
                }
            }
        """
        assertSingleFindingContaining(badWhenCode, "incompatible type")
    }

    @Test
    fun nestedSerializationProxyWithEnclosingWriteReplacePassesAndValidatesTarget() {
        val validProxy = """
            class Outer(val x: Int) : java.io.Serializable {
                private class Proxy(val x: Int) : java.io.Serializable {
                    private fun readResolve(): Any = Outer(x)
                }
                private fun writeReplace(): Any = Proxy(x)
            }
        """
        assertEquals(0, lint(validProxy).size)

        val badProxy = """
            class Outer(val x: Int) : java.io.Serializable {
                private class Proxy(val x: Int) : java.io.Serializable {
                    private fun readResolve(): Any = "nope"
                }
                private fun writeReplace(): Any = Proxy(x)
            }
        """
        assertSingleFindingContaining(badProxy, "incompatible type")
    }

    @Test
    fun classReturningCompanionObjectFails() {
        val code = """
            class StringType : java.io.Serializable {
                companion object
                private fun readResolve(): Any = StringType
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun classReturningCompanionObjectThatExtendsClassPasses() {
        val code = """
            open class Singleton : java.io.Serializable {
                companion object : Singleton()
                private fun readResolve(): Any = Singleton
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun classReturningUnrelatedTypeFails() {
        val code = """
            class Foo : java.io.Serializable {
                private fun readResolve(): Any = Bar()
            }
            class Bar
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun classReturningSupertypeFails() {
        val code = """
            open class Base : java.io.Serializable
            class Sub : Base() {
                private fun readResolve(): Any = Base()
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun classReturningAnyTypedValueFails() {
        val code = """
            class Foo : java.io.Serializable {
                private fun readResolve(): Any {
                    val x: Any = Foo()
                    return x
                }
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }

    @Test
    fun classReturningNullableTypeWithNullableSignaturePasses() {
        val code = """
            class Foo : java.io.Serializable {
                private fun find(): Foo? = null
                private fun readResolve(): Any? = find()
            }
        """
        assertEquals(0, lint(code).size)
    }

    @Test
    fun externalizableClassReturningIncompatibleTypeFails() {
        val code = """
            class Proxy : java.io.Externalizable {
                private fun readResolve(): Any = "target"
            }
        """
        assertSingleFindingContaining(code, "incompatible type")
    }
}
