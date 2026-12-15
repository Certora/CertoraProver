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

import com.certora.detekt.utils.*
import io.gitlab.arturbosch.detekt.api.*
import io.gitlab.arturbosch.detekt.api.internal.RequiresTypeResolution
import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.resolve.*
import org.jetbrains.kotlin.resolve.calls.smartcasts.IdentifierInfo
import org.jetbrains.kotlin.resolve.calls.util.getResolvedCall
import org.jetbrains.kotlin.resolve.descriptorUtil.fqNameSafe
import org.jetbrains.kotlin.resolve.scopes.receivers.ExtensionReceiver
import org.jetbrains.kotlin.resolve.scopes.receivers.ImplicitClassReceiver
import org.jetbrains.kotlin.resolve.scopes.receivers.ReceiverValue
import org.jetbrains.kotlin.types.KotlinType
import org.jetbrains.kotlin.types.isError
import org.jetbrains.kotlin.types.typeUtil.*

@RequiresTypeResolution
class ReadResolveRequirements(config: Config) : Rule(config) {

    override val issue = Issue(
        javaClass.simpleName,
        Severity.Defect,
        "Validates that 'readResolve' methods on Serializable classes and objects have a valid signature, " +
            "do not improperly return 'this', and return a compatible type.",
        Debt.TWENTY_MINS
    )

    private data class ReturnedExpr(val expr: KtExpression, val nonNullable: Boolean = false)

    override fun visitNamedFunction(function: KtNamedFunction) {
        super.visitNamedFunction(function)

        val containingClassOrObject = (function.parent as? KtClassBody)?.parent as? KtClassOrObject ?: return
        if (containingClassOrObject is KtObjectDeclaration && containingClassOrObject.isObjectLiteral()) {
            return
        }

        val classDesc = bindingContext.getDescriptor(containingClassOrObject) ?: return
        if (!classDesc.implementsJavaSerializable || classDesc.isEnum || classDesc.kind == ClassKind.ENUM_ENTRY) {
            return
        }

        val funcDesc = bindingContext[BindingContext.FUNCTION, function] ?: return
        if (function.name != "readResolve" && funcDesc.jvmMethodName != "readResolve") {
            return
        }

        // Java serialization only calls a non-suspend, zero-arg JVM method named `readResolve` returning `Object`
        // (which in Kotlin is `Any` or `Any?`).
        if (!funcDesc.hasValidSerializationHookSignature("readResolve")) {
            val kindName = when {
                classDesc.isObject -> "object"
                classDesc.isInterface -> "interface"
                else -> "class"
            }
            val exampleSig = if (classDesc.isInterface) {
                "fun readResolve(): Any"
            } else {
                "private fun readResolve(): Any"
            }
            report(CodeSmell(
                issue,
                Entity.from(function),
                "Serializable $kindName has 'readResolve' method with wrong signature.  " +
                    "It should take no parameters and return 'Any' (e.g. '$exampleSig')."
            ))
            return
        }

        if (function.bodyExpression == null) {
            return
        }

        if (!classDesc.isObject && funcDesc.overriddenDescriptors.isEmpty() && isTrivialReturnThis(function, classDesc)) {
            report(CodeSmell(
                issue,
                Entity.from(function),
                "Returning 'this' from 'readResolve' in a class has no effect; remove 'readResolve'."
            ))
            return
        }

        val proxyTargetType = if (!classDesc.isObject) findProxyTargetType(classDesc) else null
        val baseExpectedType = proxyTargetType ?: classDesc.defaultType.replaceArgumentsWithStarProjections()
        val expectedType = if (!classDesc.isObject && funcDesc.returnType?.isMarkedNullable == true) {
            baseExpectedType.makeNullable()
        } else {
            baseExpectedType
        }

        for ((expr, nonNullable) in collectReturnedExpressions(function)) {
            if (classDesc.isObject && expr.evaluatesToThisOf(classDesc)) {
                report(CodeSmell(
                    issue,
                    Entity.from(expr),
                    "Returning 'this' from 'readResolve' in an object breaks singleton semantics.  " +
                        "Return '${containingClassOrObject.name}' instead."
                ))
                continue
            }

            val candidateTypes = possibleTypesOf(expr, nonNullable)
            if (candidateTypes.isEmpty()) {
                continue
            }

            if (candidateTypes.none { it.isSubtypeOf(expectedType) }) {
                report(CodeSmell(
                    issue,
                    Entity.from(expr),
                    "'readResolve' returns incompatible type '${candidateTypes.first()}'; expected a subtype of '$expectedType'."
                ))
            }
        }
    }

    private fun FunctionDescriptor.hasValidSerializationHookSignature(expectedJvmName: String): Boolean =
        jvmMethodName == expectedJvmName &&
            !isSuspend &&
            extensionReceiverParameter == null &&
            valueParameters.isEmpty() &&
            typeParameters.isEmpty() &&
            returnType?.isAnyOrNullableAny() == true

    /**
     * If [classDesc] is nested inside an enclosing class whose `writeReplace()` returns an instance of [classDesc],
     * treat [classDesc] as a serialization proxy and return the enclosing class's type as the expected target of
     * `readResolve()`.
     */
    private fun findProxyTargetType(classDesc: ClassDescriptor): KotlinType? {
        val outerClassDesc = classDesc.containingDeclaration as? ClassDescriptor ?: return null
        val writeReplaceDesc = outerClassDesc.unsubstitutedMemberScope
            .getContributedDescriptors()
            .filterIsInstance<FunctionDescriptor>()
            .firstOrNull {
                it.containingDeclaration == outerClassDesc &&
                    it.kind == CallableMemberDescriptor.Kind.DECLARATION &&
                    it.hasValidSerializationHookSignature("writeReplace")
            } ?: return null

        val writeReplaceFunc = writeReplaceDesc.kotlinSource as? KtNamedFunction ?: return null
        val selfTypeNullable = classDesc.defaultType.replaceArgumentsWithStarProjections().makeNullable()
        val returnsProxy = collectReturnedExpressions(writeReplaceFunc).any { (expr, nonNullable) ->
            possibleTypesOf(expr, nonNullable).any { exprType ->
                !exprType.isNothingOrNullableNothing() && exprType.isSubtypeOf(selfTypeNullable)
            }
        }
        return if (returnsProxy) {
            outerClassDesc.defaultType.replaceArgumentsWithStarProjections()
        } else {
            null
        }
    }

    private fun possibleTypesOf(expr: KtExpression, nonNullable: Boolean): List<KotlinType> {
        val types = buildList {
            bindingContext[BindingContext.SMARTCAST, expr]?.defaultType?.let { add(it) }
            if (expr is KtNameReferenceExpression) {
                val varDesc = bindingContext[BindingContext.REFERENCE_TARGET, expr] as? VariableDescriptor
                val dataFlowInfo = bindingContext[BindingContext.EXPRESSION_TYPE_INFO, expr]?.dataFlowInfo
                if (varDesc != null && dataFlowInfo != null) {
                    for (entry in dataFlowInfo.completeTypeInfo) {
                        val dfv = entry._1
                        if (dfv.isStable && (dfv.identifierInfo as? IdentifierInfo.Variable)?.variable == varDesc) {
                            for (t in entry._2) {
                                add(t)
                            }
                        }
                    }
                }
            }
            bindingContext.getType(expr)?.let { add(it) }
        }.filter { !it.isError }

        return if (nonNullable) types.map { it.makeNotNullable() } else types
    }

    private fun isTrivialReturnThis(function: KtNamedFunction, classDesc: ClassDescriptor): Boolean {
        val body = function.bodyExpression ?: return false
        return if (!function.hasBlockBody()) {
            body.isDirectThisOf(classDesc)
        } else {
            val block = function.bodyBlockExpression ?: return false
            val singleReturn = block.statements.singleOrNull() as? KtReturnExpression ?: return false
            singleReturn.returnedExpression?.isDirectThisOf(classDesc) == true
        }
    }

    private fun collectReturnedExpressions(function: KtNamedFunction): List<ReturnedExpr> {
        val body = function.bodyExpression ?: return emptyList()
        val result = mutableListOf<ReturnedExpr>()
        if (!function.hasBlockBody()) {
            result.addAll(leafReturnExpressions(body))
        }

        // Always walk the full body for explicit returns targeting `function` — this handles both block-body returns
        // and nested returns inside expression bodies (e.g. `= cache ?: return this` or `= run { return this }`).
        body.accept(object : DetektVisitor() {
            override fun visitReturnExpression(expression: KtReturnExpression) {
                super.visitReturnExpression(expression)
                if (expression.targetsFunction(function)) {
                    expression.returnedExpression?.let {
                        result.addAll(leafReturnExpressions(it))
                    }
                }
            }
        })
        return result
    }

    private fun KtReturnExpression.targetsFunction(function: KtNamedFunction): Boolean {
        val label = getTargetLabel()
        if (label != null) {
            return bindingContext[BindingContext.LABEL_TARGET, label] == function
        }
        val enclosing = parents.firstOrNull {
            (it is KtDeclarationWithBody && it !is KtFunctionLiteral) || it is KtClassOrObject
        }
        return enclosing == function
    }

    private fun leafReturnExpressions(expr: KtExpression, nonNullable: Boolean = false): List<ReturnedExpr> = when (expr) {
        is KtParenthesizedExpression -> expr.expression?.let { leafReturnExpressions(it, nonNullable) }.orEmpty()
        is KtAnnotatedExpression -> expr.baseExpression?.let { leafReturnExpressions(it, nonNullable) }.orEmpty()
        is KtLabeledExpression -> expr.baseExpression?.let { leafReturnExpressions(it, nonNullable) }.orEmpty()
        is KtBlockExpression -> expr.statements.lastOrNull()
            ?.let { leafReturnExpressions(it, nonNullable) }.orEmpty()
        is KtReturnExpression -> emptyList() // Handled by collectReturnedExpressions's return visitor
        is KtIfExpression -> buildList {
            expr.then?.let { addAll(leafReturnExpressions(it, nonNullable)) }
            expr.`else`?.let { addAll(leafReturnExpressions(it, nonNullable)) }
        }
        is KtWhenExpression -> expr.entries.flatMap { entry ->
            entry.expression?.let { leafReturnExpressions(it, nonNullable) }.orEmpty()
        }
        is KtTryExpression -> buildList {
            addAll(leafReturnExpressions(expr.tryBlock, nonNullable))
            for (catchClause in expr.catchClauses) {
                catchClause.catchBody?.let { addAll(leafReturnExpressions(it, nonNullable)) }
            }
        }
        is KtBinaryExpression -> if (expr.operationToken == KtTokens.ELVIS) {
            buildList {
                expr.left?.let { addAll(leafReturnExpressions(it, nonNullable = true)) }
                expr.right?.let { addAll(leafReturnExpressions(it, nonNullable)) }
            }
        } else {
            listOf(ReturnedExpr(expr, nonNullable))
        }
        is KtCallExpression -> scopeFunctionLambda(expr, receiverRequired = false)?.let { lambda ->
            lambdaReturnedExpressions(expr, lambda, nonNullable)
        } ?: listOf(ReturnedExpr(expr, nonNullable))
        is KtDotQualifiedExpression -> (expr.selectorExpression as? KtCallExpression)
            ?.let { scopeFunctionLambda(it, receiverRequired = true) }
            ?.let { lambda -> lambdaReturnedExpressions(expr, lambda, nonNullable) }
            ?: listOf(ReturnedExpr(expr, nonNullable))
        else -> listOf(ReturnedExpr(expr, nonNullable))
    }

    /**
     * Returns the [KtFunctionLiteral] for `run { ... }`, `with(x) { ... }`, `x.run { ... }`, or `x.let { ... }`,
     * whose return value is the lambda's result.
     */
    private fun scopeFunctionLambda(call: KtCallExpression, receiverRequired: Boolean): KtFunctionLiteral? {
        val fqName = call.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe ?: return null
        val isMatchingScopeFn = if (receiverRequired) {
            fqName == kotlinRunFqName || fqName == kotlinLetFqName
        } else {
            fqName == kotlinRunFqName || fqName == kotlinWithFqName || fqName == kotlinLetFqName
        }
        if (!isMatchingScopeFn) {
            return null
        }
        val lambdaArg = call.lambdaArguments.singleOrNull()?.getLambdaExpression()
            ?: (call.valueArguments.lastOrNull()?.getArgumentExpression() as? KtLambdaExpression)
        return lambdaArg?.functionLiteral
    }

    private fun lambdaReturnedExpressions(
        callExpr: KtExpression,
        functionLiteral: KtFunctionLiteral,
        nonNullable: Boolean,
    ): List<ReturnedExpr> {
        val block = functionLiteral.bodyBlockExpression ?: return listOf(ReturnedExpr(callExpr, nonNullable))
        if (block.statements.isEmpty()) {
            return listOf(ReturnedExpr(callExpr, nonNullable))
        }
        val result = mutableListOf<ReturnedExpr>()
        block.statements.lastOrNull()?.let {
            result.addAll(leafReturnExpressions(it, nonNullable))
        }
        block.accept(object : DetektVisitor() {
            override fun visitReturnExpression(expression: KtReturnExpression) {
                super.visitReturnExpression(expression)
                val label = expression.getTargetLabel() ?: return
                if (bindingContext[BindingContext.LABEL_TARGET, label] == functionLiteral) {
                    expression.returnedExpression?.let {
                        result.addAll(leafReturnExpressions(it, nonNullable))
                    }
                }
            }
        })
        return result
    }

    /**
     * True iff [this] directly refers to [classDesc]'s `this` without side-effecting calls or control flow.
     */
    private fun KtExpression.isDirectThisOf(classDesc: ClassDescriptor): Boolean = when (this) {
        is KtThisExpression -> {
            val target = bindingContext[BindingContext.REFERENCE_TARGET, instanceReference]
            target == classDesc || target == classDesc.thisAsReceiverParameter
        }
        is KtParenthesizedExpression -> expression?.isDirectThisOf(classDesc) == true
        is KtAnnotatedExpression -> baseExpression?.isDirectThisOf(classDesc) == true
        is KtLabeledExpression -> baseExpression?.isDirectThisOf(classDesc) == true
        is KtPostfixExpression -> operationToken == KtTokens.EXCLEXCL && baseExpression?.isDirectThisOf(classDesc) == true
        is KtBinaryExpressionWithTypeRHS -> left.isDirectThisOf(classDesc)
        else -> false
    }

    /**
     * True iff [this] evaluates to [classDesc]'s `this`, including through receiver-returning scope functions
     * (`also`, `apply`, `takeIf`, `takeUnless`) and lambda receivers/parameters bound to `this` (`run`, `with`, `let`).
     */
    private fun KtExpression.evaluatesToThisOf(classDesc: ClassDescriptor): Boolean = when (this) {
        is KtThisExpression -> {
            val target = bindingContext[BindingContext.REFERENCE_TARGET, instanceReference]
            when {
                target == classDesc || target == classDesc.thisAsReceiverParameter -> true
                else -> receiverTargetIsThisOf(target, classDesc)
            }
        }
        is KtNameReferenceExpression -> {
            val target = bindingContext[BindingContext.REFERENCE_TARGET, this] as? ValueParameterDescriptor
            val lambda = (target?.containingDeclaration as? FunctionDescriptor)?.kotlinSource as? KtFunctionLiteral
            lambda != null && letReceiverEvaluatesToThisOf(lambda, classDesc)
        }
        is KtQualifiedExpression -> {
            val call = selectorExpression as? KtCallExpression
            val fqName = call?.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe
            fqName in receiverReturningScopeFunctions && receiverExpression.evaluatesToThisOf(classDesc)
        }
        is KtCallExpression -> {
            val fqName = getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe
            fqName in receiverReturningScopeFunctions && callReceiverEvaluatesToThisOf(this, classDesc)
        }
        is KtParenthesizedExpression -> expression?.evaluatesToThisOf(classDesc) == true
        is KtAnnotatedExpression -> baseExpression?.evaluatesToThisOf(classDesc) == true
        is KtLabeledExpression -> baseExpression?.evaluatesToThisOf(classDesc) == true
        is KtPostfixExpression -> operationToken == KtTokens.EXCLEXCL && baseExpression?.evaluatesToThisOf(classDesc) == true
        is KtBinaryExpressionWithTypeRHS -> left.evaluatesToThisOf(classDesc)
        else -> false
    }

    private fun receiverTargetIsThisOf(target: DeclarationDescriptor?, classDesc: ClassDescriptor): Boolean {
        val funcDesc = when (target) {
            is FunctionDescriptor -> target
            is ReceiverParameterDescriptor -> target.containingDeclaration as? FunctionDescriptor
            else -> null
        } ?: return false
        val lambda = funcDesc.kotlinSource as? KtFunctionLiteral ?: return false
        return runOrWithReceiverEvaluatesToThisOf(lambda, classDesc)
    }

    private fun receiverValueIsThisOf(receiver: ReceiverValue?, classDesc: ClassDescriptor): Boolean = when (receiver) {
        is ImplicitClassReceiver -> receiver.classDescriptor == classDesc
        is ExtensionReceiver -> receiverTargetIsThisOf(receiver.declarationDescriptor, classDesc)
        else -> false
    }

    private fun callReceiverEvaluatesToThisOf(call: KtCallExpression, classDesc: ClassDescriptor): Boolean {
        val explicitReceiver = (call.parent as? KtQualifiedExpression)?.receiverExpression
        if (explicitReceiver != null) {
            return explicitReceiver.evaluatesToThisOf(classDesc)
        }
        val resolvedCall = call.getResolvedCall(bindingContext) ?: return false
        return receiverValueIsThisOf(resolvedCall.extensionReceiver, classDesc)
    }

    private fun enclosingCallOf(lambda: KtFunctionLiteral): KtCallExpression? {
        val lambdaExpr = lambda.parent as? KtLambdaExpression ?: return null
        return when (val arg = lambdaExpr.parent) {
            is KtLambdaArgument -> arg.parent as? KtCallExpression
            is KtValueArgument -> (arg.parent as? KtValueArgumentList)?.parent as? KtCallExpression
            else -> null
        }
    }

    private fun letReceiverEvaluatesToThisOf(lambda: KtFunctionLiteral, classDesc: ClassDescriptor): Boolean {
        val call = enclosingCallOf(lambda) ?: return false
        val fqName = call.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe ?: return false
        return fqName == kotlinLetFqName && callReceiverEvaluatesToThisOf(call, classDesc)
    }

    private fun runOrWithReceiverEvaluatesToThisOf(lambda: KtFunctionLiteral, classDesc: ClassDescriptor): Boolean {
        val call = enclosingCallOf(lambda) ?: return false
        val fqName = call.getResolvedCall(bindingContext)?.resultingDescriptor?.fqNameSafe ?: return false
        return when (fqName) {
            kotlinRunFqName -> callReceiverEvaluatesToThisOf(call, classDesc)
            kotlinWithFqName ->
                call.valueArguments.firstOrNull()?.getArgumentExpression()?.evaluatesToThisOf(classDesc) == true
            else -> false
        }
    }

    companion object {
        private val kotlinRunFqName = FqName("kotlin.run")
        private val kotlinLetFqName = FqName("kotlin.let")
        private val kotlinWithFqName = FqName("kotlin.with")
        private val receiverReturningScopeFunctions = setOf(
            FqName("kotlin.also"),
            FqName("kotlin.apply"),
            FqName("kotlin.takeIf"),
            FqName("kotlin.takeUnless"),
        )
    }
}
