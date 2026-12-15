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

package config

import cli.ConversionException
import cli.Converter
import datastructures.stdcollections.*

enum class DestructiveOptimizationsModeEnum {
    /** Disable destructive optimizations */
    DISABLE,
    /** Enable destructive optimizations and then verify violations without them */
    TWOSTAGE,
    /** Enable destructive optimizations and then verify violations without them. Fail when a violation can not be checked */
    TWOSTAGE_CHECKED,
    /** Enable destructive optimizations and interpret the results on the original unoptimized core program. */
    TWOSTAGE_INTERPRETED,
    /** Enable destructive optimizations */
    ENABLE,
    /**
     * As [ENABLE], but the annotations that carry source names survive (see [keepsNamingAnnotations]), so a dump can
     * be mapped back to the source. It is for dumping: the kept annotations hold variables alive, and a dump reloaded
     * under [ENABLE] loses them again before it is solved.
     */
    ENABLE_KEEP_NAMES,
    /**
     * It keeps the source names as [ENABLE_KEEP_NAMES] does, so a dump maps back to the source. It solves as [TWOSTAGE] does: a violation or a witness found
     * with destructive optimizations is solved again on the rule's own program, which gives its call trace.
     */
    TWOSTAGE_KEEP_NAMES,
}

val DestructiveOptimizationsModeConverter = Converter {
    when (it.lowercase()) {
        "disable", "false", "no", "default"
            -> DestructiveOptimizationsModeEnum.DISABLE
        "twostage" -> DestructiveOptimizationsModeEnum.TWOSTAGE
        "twostage-checked" -> DestructiveOptimizationsModeEnum.TWOSTAGE_CHECKED
        "twostage-interpreted" -> DestructiveOptimizationsModeEnum.TWOSTAGE_INTERPRETED
        "enable", "true", "yes"
            -> DestructiveOptimizationsModeEnum.ENABLE
        "enable-keep-names", "keep-names"
            -> DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES
        "twostage-keep-names" -> DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES
        else -> throw ConversionException(it, DestructiveOptimizationsModeEnum::class.java)
    }
}

fun DestructiveOptimizationsModeEnum.isTwoStageMode(): Boolean {
    return when(this) {
        DestructiveOptimizationsModeEnum.TWOSTAGE,
        DestructiveOptimizationsModeEnum.TWOSTAGE_CHECKED,
        DestructiveOptimizationsModeEnum.TWOSTAGE_INTERPRETED,
        DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES -> true
        DestructiveOptimizationsModeEnum.DISABLE,
        DestructiveOptimizationsModeEnum.ENABLE,
        DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES -> false
    }
}

/**
 * Whether a program that nothing marked otherwise is optimized destructively: the default of
 * `CoreTACProgram.destructiveOptimizations`. Only [ENABLE] and [ENABLE_KEEP_NAMES], which differ only in which
 * annotations survive.
 *
 * The two-stage modes mark their rounds themselves, the first destructive and the second not. Until the split, their
 * programs (the front end, the scene-wide instrumentation) are not destructive, so that they keep the call-trace
 * snippets the second round's call trace is built from.
 */
fun DestructiveOptimizationsModeEnum.destructiveByDefault(): Boolean {
    return when (this) {
        DestructiveOptimizationsModeEnum.ENABLE,
        DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES -> true
        DestructiveOptimizationsModeEnum.DISABLE,
        DestructiveOptimizationsModeEnum.TWOSTAGE,
        DestructiveOptimizationsModeEnum.TWOSTAGE_CHECKED,
        DestructiveOptimizationsModeEnum.TWOSTAGE_INTERPRETED,
        DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES -> false
    }
}

/** Whether the annotations that carry source names survive the destructive optimizations, for the sake of the dump. */
fun DestructiveOptimizationsModeEnum.keepsNamingAnnotations(): Boolean {
    return this == DestructiveOptimizationsModeEnum.ENABLE_KEEP_NAMES ||
        this == DestructiveOptimizationsModeEnum.TWOSTAGE_KEEP_NAMES
}