package com.jarves.mh.runtime

import android.content.Context
import android.util.Log
import com.jarves.mh.BuildConfig
import com.jarves.mh.network.ReaCapabilities
import com.jarves.mh.network.ReaMode
import com.jarves.mh.network.ReaTarget
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal class OnDeviceRea(private val context: Context) {
    private val installer = RuntimeInstaller(context)

    suspend fun analyze(target: ReaTarget, mode: ReaMode): JSONObject = withContext(Dispatchers.IO) {
        jobs.withLock {
            val command = checkNotNull(commands[mode.id]) { "This analysis requires a REA companion." }
            val runtime = installer.installedRuntime()
            val job = Files.createTempDirectory(context.cacheDir.toPath(), "rea-phone-").toFile()
            try {
                check(File(job, "home").mkdir())
                val digest = MessageDigest.getInstance("SHA-256")
                val extension = target.name.substringAfterLast('.', "").lowercase()
                    .takeIf { it.matches(Regex("[a-z0-9]{1,16}")) } ?: "bin"
                val artifact = File(job, "artifact.$extension")
                val stream = checkNotNull(context.contentResolver.openInputStream(target.uri)) {
                    "Could not open the analysis target."
                }
                val bytes = stream.use { input ->
                    artifact.outputStream().use { output -> copyBounded(input, output, maxTargetBytes, digest) }
                }
                require(bytes > 0) { "The analysis target is empty." }
                val guestTarget = if (mode.id == "javascript") prepareJavaScript(job, artifact, extension) else artifact.name
                ensureInstalled(runtime, job)
                installAndroidProcessAdapter(job)
                val result = File(job, "evidence.json")
                val arguments = listOf(
                    "/bin/sh", "-c",
                    """cd "$guestWork" && exec "$node" "${'$'}@" > evidence.json""",
                    "rea", "$installedPrefix/$entrypoint", command.executable, "$guestWork/$guestTarget",
                ) + command.flags + listOf("--format", "json", "--full-output")
                val exit = run(runtime, job, arguments, 120_000L, result)
                check(result.length() <= maxResultBytes) { "The REA output exceeded the evidence size limit." }
                val evidence = result.takeIf { it.isFile && it.length() > 0 }
                    ?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }
                if (exit != 0 || evidence == null || !evidence.optBoolean("ok", true)) {
                    if (BuildConfig.DEBUG) logRuntimeFailure(job, "analysis", exit)
                    val reason = evidence?.optJSONObject("error")?.optString("message").orEmpty()
                    error(reason.take(400).ifBlank { "REA could not complete this analysis on the phone." })
                }
                JSONObject()
                    .put("mode", mode.id)
                    .put("reaVersion", version)
                    .put("execution", "on-device")
                    .put("targetName", target.name)
                    .put("uploadSha256", digest.digest().joinToString("") { "%02x".format(it) })
                    .put("evidence", evidence)
            } finally {
                job.deleteRecursively()
            }
        }
    }

    suspend fun prepareSkill(): File = withContext(Dispatchers.IO) {
        jobs.withLock {
            val runtime = installer.installedRuntime()
            val job = Files.createTempDirectory(context.cacheDir.toPath(), "rea-setup-").toFile()
            try {
                check(File(job, "home").mkdir())
                ensureInstalled(runtime, job)
                File(runtime.rootfs, installedPrefix.removePrefix("/") + "/node_modules/rea-agents/skills/" + REA_SKILL)
                    .also { check(File(it, "SKILL.md").isFile) { "REA skill files are missing." } }
            } finally {
                job.deleteRecursively()
            }
        }
    }

    fun skillInstalled(): Boolean {
        val runtime = runCatching { installer.installedRuntime() }.getOrNull() ?: return false
        val install = File(runtime.rootfs, installedPrefix.removePrefix("/"))
        return File(install, ".installed").takeIf(File::isFile)?.readText() == version && File(install, entrypoint).isFile
    }

    private suspend fun ensureInstalled(runtime: InstalledRuntime, job: File) {
        val install = File(runtime.rootfs, installedPrefix.removePrefix("/"))
        val marker = File(install, ".installed")
        if (marker.isFile && marker.readText() == version && File(install, entrypoint).isFile) return

        // Stage alongside the final directory so an interrupted install is never activated.
        val staging = File(runtime.rootfs, stagingPrefix.removePrefix("/"))
        staging.deleteRecursively()
        check(staging.mkdirs()) { "Could not stage the REA installation." }
        try {
            for (name in listOf("package.json", "package-lock.json")) {
                context.assets.open("rea/$name").use { input ->
                    File(staging, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
            listOf("user-npmrc", "global-npmrc").forEach { File(job, "home/$it").createNewFile() }
            val exit = run(runtime, job, listOf(
                node, npm, "ci", "--prefix", stagingPrefix,
                "--registry=https://registry.npmjs.org/", "--ignore-scripts", "--omit=dev",
                "--no-audit", "--no-fund", "--loglevel=error",
                "--userconfig=$guestWork/home/user-npmrc", "--globalconfig=$guestWork/home/global-npmrc",
                "--cache=$guestWork/home/npm-cache", "--fetch-retries=1", "--fetch-timeout=25000",
            ), 240_000L)
            check(exit == 0 && File(staging, entrypoint).isFile) {
                if (BuildConfig.DEBUG) logRuntimeFailure(job, "installation", exit)
                "Could not set up REA. Check your connection and retry."
            }
            File(staging, marker.name).writeText(version)
            if (install.exists()) check(install.deleteRecursively()) { "Could not replace the old REA installation." }
            check(staging.renameTo(install)) { "Could not activate REA." }
        } finally {
            staging.deleteRecursively()
        }
    }

    internal fun installAndroidProcessAdapter(job: File, fakeRoot: Boolean = false) {
        val tools = File(job, "bin").apply { mkdir() }
        // Ubuntu procps probes procfs files Android hides. Use the real app UID and
        // Android's process list so REA can still verify ownership before spawning workers.
        val ps = "/system/bin/toybox ps -w -u ${android.os.Process.myUid()} -o PID=,PPID=,PGID=,UID=,STAT=,CMDLINE="
        val command = if (fakeRoot) "$ps | /usr/bin/sed -E 's/^([[:space:]]*[0-9]+[[:space:]]+[0-9]+[[:space:]]+[0-9]+[[:space:]]+)[0-9]+/\\1" + "0/'" else "exec $ps"
        File(tools, "ps").apply {
            writeText("""
                |#!/bin/sh
                |if [ "${'$'}#" -eq 2 ] && [ "${'$'}1" = "-axo" ] && [ "${'$'}2" = "pid=,ppid=,pgid=,uid=,stat=,command=" ]; then
                |    $command
                |fi
                |exec /usr/bin/ps "${'$'}@"
            """.trimMargin() + "\n")
            check(setExecutable(true, true)) { "Could not prepare the Android process adapter." }
        }
    }

    private suspend fun run(
        runtime: InstalledRuntime,
        job: File,
        arguments: List<String>,
        deadline: Long,
        result: File? = null,
    ): Int {
        val log = File(job, "rea-runtime.log")
        val process = installer.process(
            runtime.proot, runtime.rootfs, job,
            environment = buildMap {
                put("HOME", "$guestWork/home")
                put("NO_COLOR", "1")
                if (result != null) {
                    put("PATH", "$guestWork/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
                    put("TMPDIR", "$guestWork/home")
                }
            },
            guestCommand = arguments,
            guestWorkspacePath = guestWork,
            emulateHardLinks = false,
            outputFile = log,
            fakeRoot = result == null,
        )
        try {
            process.outputStream.close()
            val exit = withTimeoutOrNull(deadline) {
                while (process.isAlive) {
                    check(log.length() <= maxResultBytes && (result?.length() ?: 0) <= maxResultBytes) {
                        "The REA output exceeded the evidence size limit."
                    }
                    delay(100)
                }
                process.waitFor()
            }
            return checkNotNull(exit) {
                if (result == null) "REA setup timed out. Check your connection and retry."
                else "The REA analysis timed out."
            }
        } finally {
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor()
            }
        }
    }

    private fun logRuntimeFailure(job: File, phase: String, exit: Int) {
        val details = if (phase == "installation") {
            File(job, "rea-runtime.log").takeIf { it.isFile && it.length() <= 128 * 1024 }
                ?.readText()?.takeLast(1200).orEmpty()
        } else {
            ""
        }
        Log.d("OnDeviceRea", "REA $phase exited with $exit. $details")
    }

    private suspend fun prepareJavaScript(job: File, artifact: File, extension: String): String {
        if (extension == "asar") return artifact.name
        val application = File(job, "application").apply { mkdir() }
        if (extension != "zip") {
            require(extension in scriptExtensions) { "Choose a JavaScript file, ASAR, or ZIP archive." }
            check(artifact.renameTo(File(application, artifact.name))) { "Could not stage the script." }
            return application.name
        }
        val root = application.canonicalFile.toPath()
        ZipInputStream(artifact.inputStream().buffered()).use { archive ->
            var total = 0L
            var files = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = archive.nextEntry ?: break
                require(++files <= 12_000) { "The ZIP exceeds the file-count limit." }
                val destination = File(application, entry.name).canonicalFile
                require(destination.toPath().startsWith(root) && destination.toPath() != root && '\\' !in entry.name) {
                    "The ZIP contains an unsafe path."
                }
                if (entry.isDirectory) {
                    require(archive.read() == -1) { "The ZIP contains data in a directory entry." }
                    check(destination.isDirectory || destination.mkdirs())
                } else {
                    destination.parentFile?.mkdirs()
                    check(destination.createNewFile()) { "The ZIP contains duplicate files." }
                    total += destination.outputStream().use { copyBounded(archive, it, maxTargetBytes - total) }
                }
                archive.closeEntry()
            }
        }
        return application.name
    }

    private suspend fun copyBounded(
        input: InputStream, output: OutputStream, limit: Long, digest: MessageDigest? = null,
    ): Long {
        val buffer = ByteArray(64 * 1024)
        var size = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) return size
            size += count
            require(size <= limit) { "This target exceeds the 256 MiB analysis limit." }
            output.write(buffer, 0, count)
            digest?.update(buffer, 0, count)
        }
    }

    private data class Command(val label: String, val executable: String, val flags: List<String> = emptyList())

    companion object {
        internal const val version = "6.7.0"
        internal const val installedPrefix = "/opt/mobile-harness-rea-$version"
        private const val stagingPrefix = "$installedPrefix.installing"
        private const val guestWork = "/workspace/rea-job"
        private const val node = "/usr/local/bin/node"
        private const val npm = "/usr/local/lib/nodejs/lib/node_modules/npm/bin/npm-cli.js"
        internal const val entrypoint = "node_modules/rea-agents/scripts/rea.mjs"
        private const val maxTargetBytes = 256L * 1024 * 1024
        private const val maxResultBytes = 8L * 1024 * 1024
        private val jobs = Mutex()
        private val scriptExtensions = setOf("js", "mjs", "cjs", "jsx", "ts", "tsx")
        private val commands = linkedMapOf(
            "inventory" to Command("Artifact inventory", "inspect-artifact"),
            "javascript" to Command(
                "JavaScript or Electron", "analyze-javascript-application",
                listOf("--max-semantic-nodes", "10000", "--max-heap-mb", "384", "--analysis-timeout-ms", "90000"),
            ),
            "managed" to Command(".NET assembly", "inspect-managed-artifact"),
            "pe" to Command("Windows PE resources", "inspect-pe-resources"),
            "go" to Command("Go build metadata", "inspect-go-binary"),
            "rust" to Command("Rust dependency metadata", "inspect-rust-binary"),
            "sqlite" to Command("SQLite schema", "inspect-sqlite-database"),
            "har" to Command("Browser network recording", "inspect-web-network-capture", listOf("har")),
            "saz" to Command("Fiddler network recording", "inspect-web-network-capture", listOf("saz")),
            "qlog" to Command("QUIC network recording", "inspect-web-network-capture", listOf("qlog")),
        )
        val capabilities = ReaCapabilities(version, commands.map { (id, spec) -> ReaMode(id, spec.label) }, maxTargetBytes)
    }
}
