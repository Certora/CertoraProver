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

package verifier

import config.Config
import config.DumpOrReloadEnum
import datastructures.stdcollections.*
import log.*
import utils.*
import vc.data.CoreTACProgram
import vc.data.parser.compareCoreTACPrograms
import vc.data.parser.serializeTAC
import java.io.File
import java.io.FileInputStream
import kotlin.system.exitProcess

/*
 * Debugging aids for studying one part of the pipeline on one program, without running everything before it each time:
 *
 * 1. Add `dumpPoint(p)` just before the code to study, and run with `-dumpOrReload dump` (and `-rule` to choose the
 *    rule). The first program to reach the call is written to `dumpPoint/<its name>.tac`, and the Prover exits. To
 *    choose the file name, pass it: `dumpPoint(p, "beforeIntervals")`, or `dumpPoint(p, "beforeIntervals-${p.name}")`
 *    to keep the program's name after a prefix.
 * 2. Put the code to study in [debugReloaded], and run on that file as the input, with `-dumpOrReload reload` and the
 *    same other flags. The program is loaded and handed to [debugReloaded]; the Prover exits when it returns.
 *
 * Neither the `dumpPoint` call nor [debugReloaded]'s body is meant to be committed.
 */

private const val DUMP_DIR = "dumpPoint"

/** Taken by the program being dumped, so that one reaching the call concurrently waits until the process exits. */
private val dumpLock = Any()

/**
 * Under `-dumpOrReload dump`, writes [p] to `dumpPoint/<name>.tac` (relative to the working directory) and exits; [name]
 * is the program's name unless given, sanitized and shortened as every dump's file name is
 * ([ArtifactFileUtils.sanitizePath]). Does nothing under `-dumpOrReload reload`, and fails without the flag, so a call
 * left in the code is noticed.
 */
fun dumpPoint(p: CoreTACProgram, name: String = p.name) {
    when (Config.DumpOrReload.getOrNull()) {
        DumpOrReloadEnum.DUMP -> synchronized(dumpLock) {
            // the name [serializeTAC] would sanitize it to anyway, so that the file is where we say it is
            val file = File(ArtifactFileUtils.sanitizePath(File(DUMP_DIR, "$name.tac").path))
            file.parentFile.mkdirs()
            // [serializeTAC] picks a fresh name rather than overwrite, and the dump has to be where we say it is
            file.delete()
            serializeTAC(p, file.path)
            // a check that throws here is a dump that does not reload as written: still worth having, with the warning
            val roundTrip = runCatching {
                compareCoreTACPrograms(p, FileInputStream(file).use { CoreTACProgram.fromStream(it, p.name) })
            }.exceptionOrNull()?.let { "\nWARNING: the dump does not reload exactly as the program was: ${it.message}" }
            Logger.always(
                "dumpPoint: wrote ${p.name} (${p.code.values.sumOf { it.size }} commands) to ${file.absolutePath}" +
                    roundTrip.orEmpty() +
                    "\nRerun on it, as the input .tac file, with `-${Config.DumpOrReload.name} reload` and the same " +
                    "other flags; it runs `debugReloaded` on it.",
                respectQuiet = false
            )
            exitProcess(0)
        }

        // the code [debugReloaded] runs may pass through the call again
        DumpOrReloadEnum.RELOAD -> Unit

        null -> error(
            "dumpPoint reached with ${p.name}, but -${Config.DumpOrReload.name} is not set. " +
                "A dumpPoint call is for debugging only: run with `-${Config.DumpOrReload.name} dump`, or remove it."
        )
    }
}

/**
 * What a `-dumpOrReload reload` run does with the program it loaded. Replace the body with the code to study, e.g.
 * `CompiledRule.optimize(SceneFactory.EMPTY_SCENE.toIdentifiers(), p)`, timing it as needed. The Prover exits when
 * it returns.
 */
@Suppress("RedundantSuspendModifier") // the code put here may well call suspending functions
suspend fun debugReloaded(p: CoreTACProgram) {
    error("Reloaded ${p.name}: put the code to run on it in `debugReloaded` (verifier/DumpPoint.kt)")
}

/**
 * Loads [fileName], written by [dumpPoint], runs [debugReloaded] on it, and exits: the rest of a normal run (stats,
 * reports, the report popup) has nothing to say about a debugging run.
 */
suspend fun reloadDumpPoint(fileName: String): Nothing {
    val p = FileInputStream(fileName).use {
        CoreTACProgram.fromStream(it, ArtifactFileUtils.getBasenameOnly(fileName))
    }
    Logger.always("dumpPoint: reloaded ${p.name} (${p.code.values.sumOf { it.size }} commands)", respectQuiet = false)
    debugReloaded(p)
    Logger.always("dumpPoint: debugReloaded returned; exiting", respectQuiet = false)
    exitProcess(0)
}
