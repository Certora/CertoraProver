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
import org.jetbrains.kotlin.psi.*

@RequiresTypeResolution
class SerializableObjectNeedsReadResolve(config: Config) : Rule(config) {

    override val issue = Issue(
        javaClass.simpleName,
        Severity.Defect,
        "Finds kotlin singleton objects which implement Serializable but do not have a readResolve method.",
        Debt.TWENTY_MINS
    )

    override fun visitObjectDeclaration(declaration: KtObjectDeclaration) {
        super.visitObjectDeclaration(declaration)

        // We're only interested in singleton "object" declarations, not anonymous classes.
        if (declaration.isObjectLiteral()) {
            return
        }

        // Only look at Serializable objects
        val objectDesc = bindingContext.getDescriptor(declaration) ?: return
        if (!objectDesc.implementsJavaSerializable) {
            return
        }

        // Does the object have a readResolve method?  (Signature and body are validated by ReadResolveRequirements.)
        if (objectDesc.findAnyReadResolveMethod() == null) {
            report(CodeSmell(
                issue,
                Entity.from(declaration.nameIdentifier ?: declaration),
                "Serializable object missing 'readResolve' method.  Add 'private fun readResolve(): Any = ${declaration.name}'"
            ))
        }
    }

    companion object {
        /**
         * Look for any method directly declared in this object that is named `readResolve` in Kotlin or via `@JvmName`.
         */
        fun ClassDescriptor.findAnyReadResolveMethod(): FunctionDescriptor? =
            unsubstitutedMemberScope.getContributedDescriptors()
                .filterIsInstance<FunctionDescriptor>()
                .firstOrNull {
                    it.containingDeclaration == this &&
                        it.kind == CallableMemberDescriptor.Kind.DECLARATION &&
                        (it.name.asString() == "readResolve" || it.jvmMethodName == "readResolve")
                }
    }
}
