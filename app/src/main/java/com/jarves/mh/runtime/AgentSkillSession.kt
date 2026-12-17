package com.jarves.mh.runtime

import android.content.Context
import com.jarves.mh.model.AgentKind
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

internal class AgentSkillSession private constructor(
    private val staging: File,
    private val reaStatus: File?,
    private val skills: Map<String, String>,
    val binds: List<Pair<File, String>>,
    val arguments: List<String>,
) : AutoCloseable {
    fun prompt(request: String, selected: String?): String {
        if (selected == null) return request
        val path = checkNotNull(skills[selected]) { "The selected skill is unavailable in this project." }
        val rea = if (selected == REA_SKILL) {
            "\nUse the Mobile Harness REA MCP tools for supported static inspections of project files. Start with inspect_artifact with a path for APK or ZIP inventory. Desktop-only providers are available from Files."
        } else ""
        return "$request\n\nUse the selected skill. Read $path/SKILL.md and follow its relevant instructions.$rea"
    }

    override fun close() {
        val status = reaStatus
        if (status != null) runCatching {
            if (File(staging, "rea-connected").isFile) {
                status.parentFile?.mkdirs()
                status.writeText(OnDeviceRea.version)
            } else {
                status.delete()
            }
        }
        staging.deleteRecursively()
    }

    companion object {
        private const val sessionPath = "/opt/mobile-harness-skills-session"
        private const val reaServer = BUILT_IN_REA_SERVER
        private const val agyMcpPath = "/root/.gemini/config/mcp_config.json"

        private fun statusFile(context: Context, kind: AgentKind) =
            File(context.filesDir, "skill-status/${kind.stableId}-rea")

        fun reaConnected(context: Context, kind: AgentKind): Boolean = runCatching {
            statusFile(context, kind).readText() == OnDeviceRea.version
        }.getOrDefault(false)

        suspend fun prepare(
            context: Context,
            runtime: InstalledRuntime,
            kind: AgentKind,
            projectId: String,
            workspace: File,
            guestWorkspace: String,
            selected: String?,
        ): AgentSkillSession? {
            val enabled = SkillLibrary(context).enabled(projectId)
            val managed = ManagedMcpServers(context).list().filter { it.enabled && kind in it.agents }
            if (kind == AgentKind.CLAUDE_CODE) File(runtime.rootfs, "root/.mobile-harness/mcp.json").delete()
            if (enabled.isEmpty() && selected == null && managed.isEmpty()) return null
            val staging = Files.createTempDirectory(context.cacheDir.toPath(), "agent-skills-").toFile()
            try {
                val binds = mutableListOf(staging to sessionPath)
                val paths = mutableMapOf<String, String>()
                val personal = when (kind) {
                    AgentKind.CLAUDE_CODE -> "/root/.claude/skills"
                    AgentKind.DEEPSEEK_HARNESS -> "/root/.agents/skills"
                    AgentKind.ANTIGRAVITY -> "/root/.gemini/config/skills"
                    AgentKind.CURSOR_CLI -> "/root/.cursor/skills"
                }
                val competing = when (kind) {
                    AgentKind.CLAUDE_CODE -> listOf(".claude/skills")
                    AgentKind.DEEPSEEK_HARNESS -> listOf(".agents/skills", ".dsh/skills")
                    AgentKind.ANTIGRAVITY -> listOf(".agents/skills", ".agent/skills")
                    AgentKind.CURSOR_CLI -> listOf(".cursor/skills")
                }
                val legacyPersonal = when (kind) {
                    AgentKind.CLAUDE_CODE -> emptyList()
                    AgentKind.DEEPSEEK_HARNESS -> listOf("root/.dsh/skills")
                    AgentKind.ANTIGRAVITY -> listOf("root/.gemini/antigravity-cli/skills", "root/.gemini/skills")
                    AgentKind.CURSOR_CLI -> emptyList()
                }
                for (skill in enabled) {
                    if (skill.name == REA_SKILL && selected != REA_SKILL && !OnDeviceRea(context).skillInstalled()) continue
                    val target = "$personal/${skill.name}"
                    if (File(runtime.rootfs, target.removePrefix("/")).exists() ||
                        competing.any { File(workspace, "$it/${skill.name}").exists() } ||
                        legacyPersonal.any { File(runtime.rootfs, "$it/${skill.name}").exists() }) {
                        check(skill.name != selected) { "The selected skill conflicts with an existing agent skill." }
                        continue
                    }
                    val copy = File(staging, "skills/${skill.name}")
                    copySkillDirectory(skill.directory, copy)
                    binds += copy to target
                    paths[skill.name] = target
                }
                check(selected == null || paths.containsKey(selected)) { "The selected skill is unavailable in this project." }
                val servers = managed.mapNotNull { server ->
                    nativeMcpConfig(kind, server.config)?.let { server.name to it }
                }.toMap().toMutableMap()
                val reaEnabled = REA_SKILL in paths
                if (reaEnabled) {
                    val rea = OnDeviceRea(context)
                    rea.prepareSkill()
                    rea.installAndroidProcessAdapter(staging, fakeRoot = true)
                    context.assets.open("rea/skill-mcp.cjs").use { source ->
                        File(staging, "skill-mcp.cjs").outputStream().use { source.copyTo(it) }
                    }
                    val home = File(staging, "rea-home").apply { mkdir() }
                    check(home.isDirectory)
                    val server = JSONObject()
                        .put("command", "/usr/local/bin/node")
                        .put("args", JSONArray(listOf("$sessionPath/skill-mcp.cjs",
                            "${OnDeviceRea.installedPrefix}/${OnDeviceRea.entrypoint}", guestWorkspace)))
                        .put("env", JSONObject()
                            .put("PATH", "$sessionPath/bin:/usr/local/bin:/usr/bin:/bin")
                            .put("HOME", "$sessionPath/rea-home").put("TMPDIR", "$sessionPath/rea-home")
                            .put("MH_REA_CONNECTION_MARKER", "$sessionPath/rea-connected"))
                    check(reaServer !in servers) { "The MCP server name $reaServer is reserved for REA." }
                    servers[reaServer] = checkNotNull(nativeMcpConfig(kind, server))
                }
                val arguments = if (servers.isEmpty()) emptyList() else when (kind) {
                    AgentKind.CLAUDE_CODE -> {
                        File(staging, "mcp.json").writeText(mergeMcpConfigs("", servers))
                        val rules = managed.filter { it.allowClaudeTools && it.name in servers }
                            .map { "mcp__${it.name}__*" } + if (reaEnabled) listOf("mcp__${reaServer}__*") else emptyList()
                        buildList {
                            addAll(listOf("--mcp-config", "$sessionPath/mcp.json"))
                            if (rules.isNotEmpty()) addAll(listOf("--allowedTools", rules.joinToString(",")))
                        }
                    }
                    AgentKind.ANTIGRAVITY -> {
                        val existing = File(runtime.rootfs, agyMcpPath.removePrefix("/"))
                            .takeIf(File::isFile)?.readText().orEmpty()
                        val file = File(staging, "mcp.json").apply {
                            writeText(mergeMcpConfigs(existing, servers))
                        }
                        binds += file to agyMcpPath
                        emptyList()
                    }
                    AgentKind.DEEPSEEK_HARNESS -> {
                        File(staging, "dsh-mcp.yaml").writeText(deepSeekMcpOverlay(servers))
                        listOf("--patch", "$sessionPath/dsh-mcp.yaml")
                    }
                    // Cursor reads a selected skill from the bound directory. Its launch flags
                    // stay unchanged, so a managed MCP server is not injected into argv.
                    AgentKind.CURSOR_CLI -> emptyList()
                }
                val status = if (reaEnabled) statusFile(context, kind) else null
                return AgentSkillSession(staging, status, paths, binds, arguments)
            } catch (failure: Exception) {
                staging.deleteRecursively()
                throw failure
            }
        }
    }
}

internal fun mergeSkillMcp(existing: String, name: String, server: JSONObject): String =
    mergeMcpConfigs(existing, mapOf(name to server))

internal fun mergeMcpConfigs(existing: String, incoming: Map<String, JSONObject>): String {
    val config = if (existing.isBlank()) JSONObject() else JSONObject(existing)
    val servers = if (config.has("mcpServers")) config.getJSONObject("mcpServers") else JSONObject()
    for ((name, server) in incoming) {
        check(!servers.has(name)) { "The MCP server name $name is already in use." }
        servers.put(name, server)
    }
    return config.put("mcpServers", servers).toString()
}

internal fun deepSeekSkillMcp(name: String, server: JSONObject): String =
    deepSeekMcpOverlay(mapOf(name to checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, server))))
