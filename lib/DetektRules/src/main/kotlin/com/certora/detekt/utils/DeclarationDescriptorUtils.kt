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

package com.certora.detekt.utils

import org.jetbrains.kotlin.descriptors.*
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.*
import org.jetbrains.kotlin.resolve.source.*

/**
 * Try to find Kotlin source code for this declaration
 */
val DeclarationDescriptorWithSource.kotlinSource get() = source.getPsi() as KtElement?

private val jvmNameFqName = FqName("kotlin.jvm.JvmName")

/**
 * The JVM bytecode name of this function, accounting for `@JvmName`.
 */
val FunctionDescriptor.jvmMethodName: String
    get() = annotations.findAnnotation(jvmNameFqName)
        ?.allValueArguments
        ?.get(Name.identifier("name"))
        ?.value as? String
        ?: name.asString()
