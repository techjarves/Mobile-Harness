package com.jarves.mh.runtime

import android.content.Context
import com.jarves.mh.model.AgentKind
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal suspend fun testMcpConnection(context: Context, server: ManagedMcpServer): List<String> =
    withContext(Dispatchers.IO) {
        validateMcpServer(server)
        val installer = RuntimeInstaller(context)
        val runtime = installer.installedRuntime()
        val job = Files.createTempDirectory(context.cacheDir.toPath(), "mcp-test-").toFile()
        try {
            context.assets.open("mcp/probe.cjs").use { input ->
                File(job, "probe.cjs").outputStream().use { input.copyTo(it) }
            }
            val config = checkNotNull(nativeMcpConfig(AgentKind.CLAUDE_CODE, server.config))
            File(job, "server.json").writeText(config.toString())
            val output = File(job, "output")
            val process = installer.process(
                runtime.proot, runtime.rootfs, job, emptyMap(),
                listOf("/usr/local/bin/node", "/workspace/probe.cjs", "/workspace/server.json"),
                outputFile = output, emulateHardLinks = false, prepareAgentWorkspace = false,
            )
            try {
                process.outputStream.close()
                check(withTimeoutOrNull(15_000) {
                    while (process.isAlive) {
                        check(output.length() <= 128 * 1024) { "The MCP test returned too much output." }
                        delay(75)
                    }
                    true
                } == true) { "The MCP connection timed out." }
                check(output.isFile && output.length() <= 128 * 1024) { "The MCP test returned an invalid result." }
                val result = output.useLines { lines ->
                    lines.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.lastOrNull()
                } ?: error("Could not start the MCP connection test.")
                check(!result.has("error")) { result.optString("error") }
                val tools = result.getJSONArray("tools")
                (0 until tools.length()).map(tools::getString)
            } finally {
                if (process.isAlive) {
                    process.destroyForcibly()
                    process.waitFor()
                }
            }
        } finally {
            job.deleteRecursively()
        }
    }
