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

/** The values of [Config.DumpOrReload]. */
enum class DumpOrReloadEnum {
    /** Run up to the `dumpPoint` call, write the program that reaches it, and exit. */
    DUMP,

    /** Load the input .tac file, a `dumpPoint` dump, and hand it to `debugReloaded`. */
    RELOAD,
}

val DumpOrReloadConverter = Converter {
    DumpOrReloadEnum.entries.find { e -> e.name.equals(it, ignoreCase = true) }
        ?: throw ConversionException(it, DumpOrReloadEnum::class.java)
}
