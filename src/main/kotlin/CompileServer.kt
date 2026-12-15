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
@file:Suppress("MissingPackageDeclaration")

import allocator.Allocator
import annotations.PollutesGlobalState
import config.*
import datastructures.stdcollections.*
import dependencyinjection.setupDependencyInjection
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import log.*
import parallel.coroutines.establishMainCoroutineScope
import report.*
import spec.converters.EVMMoveSemantics
import spec.cvlast.typedescriptors.theSemantics
import utils.*
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

/**
 * The flags a request may set: each is read per query (a fresh object per formula reads it), never kept from setup,
 * so setting it around one compile gives what a cold compile with it on the command line gives.
 */
private val perRequest: Map<String, ConfigType.BooleanCmdLine> =
    listOf(Config.GroundQuantifiers).associateBy { "-${it.name}" }

/** The scope setting every [perRequest] flag for one compile, from the request's `flags`; null if one is not one. */
private fun scopeOf(flags: List<String>): ConfigScope? {
    if (flags.size % 2 != 0) {
        return null
    }
    val given = flags.chunked(2).associate { (k, v) -> k to v }
    if (given.keys.any { it !in perRequest }) {
        return null
    }
    return perRequest.entries.fold(ConfigScope()) { scope, (flag, opt) ->
        val value = given[flag]?.let { it.toBooleanStrictOrNull() ?: return null } ?: requireNotNull(opt.default)
        scope + ConfigScope(opt, value)
    }
}

/**
 * A warm TAC compiler for external tools. It is started with the arguments of a cold compile of a TAC dump (the dump
 * path only seeds the config), sets up once, and then compiles one dump per request. A compile so pays neither the
 * JVM start nor the warm-up: a small dump takes ~0.5 s instead of ~3.5 s.
 *
 * The socket is `-DcompileServer.socket=PATH` (a Unix domain socket). One request per connection, one JSON line each
 * way, served one at a time:
 *
 *     {"tac": "/abs/dump.tac", "flags": ["-smt_groundQuantifiers", "false"]}
 *         ->  {"formulas": ["/abs/.../x.smt2", ...], "tacResult": "SUCCESS" | null}  or  {"error": "..."}
 *
 * The formulas are the files this compile added under the working directory's `emv-*` / `formulas`; the caller reads
 * and deletes them. Every compile starts from the [Allocator] counters as they were after setup, so its fresh names
 * are those of a cold run of the same dump, and the formula is byte-identical.
 *
 * A request may set the [perRequest] flags for its own compile (one it leaves out gets its default). Every other flag
 * is the server's, so a caller keeps one server per argument list. The server exits when its parent process is gone.
 */
@OptIn(PollutesGlobalState::class)
fun main(args: Array<String>) {
    val socket = requireNotNull(System.getProperty("compileServer.socket")) { "-DcompileServer.socket=PATH is required" }
    theSemantics = EVMMoveSemantics
    CommandLineParser.registerConfigurations()
    Config.MainJarRun.set(true)
    CommandLineParser.setExecNameAndDirectory()
    ConfigType.WithArtifacts.set(ArtifactManagerFactory.WithArtifactMode.WithArtifacts)
    CommandLineParser.processArgsAndConfig(args)
    autoConfig()
    establishMainCoroutineScope(exitTimeout = 10.seconds) { _ ->
        CVTAlertReporter().init()
        OutPrinter.init()
        setupDependencyInjection()
        drawOneTimeNamesEarly()
        val fresh = Allocator.counters()
        // the working directory is the server's own, so every directory in it is a run's `emv-*`
        val runDirs = { File(".").absoluteFile.listFiles(File::isDirectory).orEmpty().toList() }

        fun formulas() = runDirs().flatMapToSet { dir ->
            File(dir, "formulas").listFiles { f -> f.extension == "smt2" }.orEmpty().map(File::getAbsolutePath)
        }
        fun outputJsons() = runDirs().map { File(it, "Reports/output.json") }.filter(File::isFile)

        suspend fun compile(tac: String, scope: ConfigScope): JsonObject {
            Allocator.rewindTo(fresh)
            outputJsons().forEach(File::delete)
            val before = formulas()
            return try {
                scope.use { handleTACFlow(tac) }
                val tacResult = outputJsons().firstOrNull()
                    ?.let { Json.parseToJsonElement(it.readText()).jsonObject["tacResult"]?.jsonPrimitive?.content }
                buildJsonObject {
                    putJsonArray("formulas") {
                        (formulas() - before).forEach(::add)
                    }
                    put("tacResult", tacResult)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // a failed compile is answered, not fatal: the caller recompiles it cold to classify the failure
                buildJsonObject { put("error", e.toString().take(500)) }
            }
        }

        // a caller killed outright (SIGKILL) cannot stop its servers, so each server stops when its parent is gone
        val parent = ProcessHandle.current().parent().orElse(null)
        Thread {
            while (parent?.isAlive != false) {
                Thread.sleep(2000)
            }
            exitProcess(0)
        }.apply { isDaemon = true }.start()

        File(socket).delete()
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
            server.bind(UnixDomainSocketAddress.of(socket))
            while (true) {
                server.accept().use conn@{ ch ->
                    // closing either stream closes the channel, so neither is closed before the answer is written
                    val request = Channels.newInputStream(ch).bufferedReader().readLine() ?: return@conn
                    // a malformed request is answered, so it does not stop the server
                    val q = runCatching { Json.parseToJsonElement(request).jsonObject }.getOrNull()
                    val tac = runCatching { q?.get("tac")?.jsonPrimitive?.contentOrNull }.getOrNull()
                    val scope = runCatching {
                        scopeOf(q?.get("flags")?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty())
                    }.getOrNull()
                    val reply = when {
                        tac == null -> buildJsonObject { put("error", "no tac in $request") }
                        scope == null -> buildJsonObject {
                            put("error", "flags other than ${perRequest.keys} in $request")
                        }
                        else -> compile(tac, scope)
                    }
                    Channels.newOutputStream(ch).let {
                        it.write("$reply\n".toByteArray())
                        it.flush()
                    }
                }
            }
        }
    }
    exitProcess(0)
}
