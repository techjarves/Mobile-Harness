package com.jarves.mh.runtime

import android.content.Context
import com.jarves.mh.data.ApiKeyVault
import com.jarves.mh.data.AppPreferences
import com.jarves.mh.model.AgentKind
import java.net.URI
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

internal const val BUILT_IN_REA_SERVER = "mobile_harness_rea"

internal data class ManagedMcpServer(
    val name: String,
    val config: JSONObject,
    val agents: Set<AgentKind>,
    val enabled: Boolean = true,
    val allowClaudeTools: Boolean = true,
)

internal enum class McpTransport { HTTP, STDIO }

internal fun mcpTransport(config: JSONObject): McpTransport? {
    val command = config.optString("command")
    val endpoint = config.optString("url").ifBlank { config.optString("serverUrl") }
    return when (config.optString("type")) {
        "stdio" -> McpTransport.STDIO.takeIf { command.isNotBlank() && endpoint.isBlank() }
        "http", "streamable-http" -> McpTransport.HTTP.takeIf { endpoint.isNotBlank() && command.isBlank() }
        "" -> when {
            command.isNotBlank() && endpoint.isBlank() -> McpTransport.STDIO
            endpoint.isNotBlank() && command.isBlank() -> McpTransport.HTTP
            else -> null
        }
        else -> null
    }
}

internal fun validateMcpServer(server: ManagedMcpServer) {
    require(server.name.matches(Regex("[A-Za-z0-9_-]{1,32}"))) {
        "Use a server name of up to 32 letters, numbers, underscores, or hyphens."
    }
    require(!server.name.equals(BUILT_IN_REA_SERVER, ignoreCase = true)) { "This name is reserved for REA." }
    require(server.agents.isNotEmpty()) { "Select at least one agent." }
    val config = server.config
    when (mcpTransport(config)) {
        McpTransport.HTTP -> {
            val address = config.optString("url").ifBlank { config.optString("serverUrl") }
            val uri = runCatching { URI(address) }.getOrNull()
            require(uri?.host != null && uri.userInfo == null && uri.fragment == null &&
                (uri.scheme == "https" || uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1", "[::1]"))) {
                "Use an HTTPS MCP endpoint or an HTTP loopback endpoint."
            }
            requireStringMap(config, "headers")
        }
        McpTransport.STDIO -> {
            require(config.opt("command") is String && config.optString("command").none { it.isISOControl() }) {
                "Enter an executable name or path."
            }
            if (config.has("args")) {
                val args = config.optJSONArray("args")
                require(args != null && (0 until args.length()).all { args.opt(it) is String }) { "Arguments must be strings." }
            }
            requireStringMap(config, "env")
        }
        null -> error("Choose a Streamable HTTP endpoint or a stdio command.")
    }
}

private fun requireStringMap(config: JSONObject, key: String) {
    if (!config.has(key)) return
    val map = config.optJSONObject(key)
    require(map != null && map.keys().asSequence().all {
        val value = map.opt(it)
        it.isNotBlank() && it.none(Char::isISOControl) && value is String &&
            (key != "headers" || value.none { c -> c == '\r' || c == '\n' })
    }) { "Enter $key as names and string values." }
}

internal fun importMcpServers(json: String, agents: Set<AgentKind>): List<ManagedMcpServer> {
    val root = JSONObject(json)
    val entries = if (root.has("mcpServers")) root.getJSONObject("mcpServers") else root
    require(entries.length() in 1..40) { "Provide between 1 and 40 MCP servers." }
    return entries.keys().asSequence().map { name ->
        val config = entries.getJSONObject(name)
        val disabled = config.optBoolean("disabled")
        config.remove("disabled")
        ManagedMcpServer(name, config, agents, enabled = !disabled).also(::validateMcpServer)
    }.toList()
}

internal class ManagedMcpServers(context: Context) {
    private val preferences = AppPreferences(context)
    private val vault = ApiKeyVault(context)

    fun list(): List<ManagedMcpServer> = synchronized(lock) {
        val encrypted = vault.get(vaultId)
        check(encrypted != null || vault.list(vaultId).isEmpty()) { "The encrypted MCP configuration could not be opened." }
        val saved = encrypted?.let { decodeMcpServers(String(Base64.getDecoder().decode(it), Charsets.UTF_8)) }.orEmpty()
        val legacy = preferences.mcpServersJson
        if (legacy.isBlank()) return@synchronized saved
        val combined = migrateLegacyMcpServers(legacy, saved)
        persist(combined)
        preferences.mcpServersJson = ""
        combined
    }

    fun put(servers: List<ManagedMcpServer>, replacing: String? = null) = synchronized(lock) {
        val existing = list().filterNot { it.name == replacing }
        servers.forEach(::validateMcpServer)
        val updated = existing + servers
        require(updated.size <= 40) { "The MCP server list is full." }
        require(updated.map { it.name.lowercase() }.distinct().size == updated.size) { "A server already uses this name." }
        persist(updated)
    }

    fun toggle(name: String) = synchronized(lock) {
        persist(list().map { if (it.name == name) it.copy(enabled = !it.enabled) else it })
    }

    fun remove(name: String) = synchronized(lock) {
        persist(list().filterNot { it.name == name })
    }

    private fun persist(servers: List<ManagedMcpServer>) {
        // ApiKeyVault normalizes token whitespace. Encode the full configuration to preserve values exactly.
        vault.put(vaultId, Base64.getEncoder().encodeToString(encodeMcpServers(servers).toByteArray()))
    }

    companion object {
        private val lock = Any()
        private const val vaultId = "mobile-harness-mcp-registry"
    }
}

internal fun migrateLegacyMcpServers(legacy: String, saved: List<ManagedMcpServer>): List<ManagedMcpServer> {
    val entries = JSONObject(normalizeMcpConfig(legacy) ?: legacy).getJSONObject("mcpServers")
    val names = saved.map { it.name.lowercase() }.toSet()
    val migrated = entries.keys().asSequence().filter { it.lowercase() !in names }.map { name ->
        val config = entries.getJSONObject(name)
        val disabled = config.optBoolean("disabled")
        config.remove("disabled")
        ManagedMcpServer(name, config, setOf(AgentKind.CLAUDE_CODE), enabled = !disabled, allowClaudeTools = false)
    }.toList()
    return saved + migrated
}

internal fun encodeMcpServers(servers: List<ManagedMcpServer>): String = JSONArray(servers.map {
    JSONObject().put("name", it.name).put("config", it.config)
        .put("agents", JSONArray(it.agents.map(AgentKind::stableId)))
        .put("enabled", it.enabled).put("allowClaudeTools", it.allowClaudeTools)
}).toString()

internal fun decodeMcpServers(json: String): List<ManagedMcpServer> {
    val items = JSONArray(json)
    return (0 until items.length()).map { index ->
        val item = items.getJSONObject(index)
        val agents = item.getJSONArray("agents")
        val ids = (0 until agents.length()).map { agents.getString(it) }
        ManagedMcpServer(
            item.getString("name"), item.getJSONObject("config"),
            AgentKind.entries.filter { it.stableId in ids }.toSet(),
            item.getBoolean("enabled"), item.optBoolean("allowClaudeTools"),
        )
    }
}

internal fun nativeMcpConfig(kind: AgentKind, config: JSONObject): JSONObject? {
    val result = JSONObject(config.toString())
    val transport = mcpTransport(config)
    if (transport == null) return result.takeIf { kind == AgentKind.CLAUDE_CODE }
    if (kind == AgentKind.DEEPSEEK_HARNESS) {
        val settings = JSONObject().put("transport", if (transport == McpTransport.HTTP) "streamable-http" else "stdio")
        val fields = if (transport == McpTransport.HTTP) listOf("url", "headers") else listOf("command", "args", "env", "cwd")
        for (field in fields) {
            val value = if (field == "url") result.optString("url").ifBlank { result.optString("serverUrl") } else result.opt(field)
            if (value != null) settings.put(field, value)
        }
        return settings
    }
    if (transport == McpTransport.HTTP) {
        val endpoint = result.optString("url").ifBlank { result.optString("serverUrl") }
        result.remove("url")
        result.remove("serverUrl")
        result.remove("type")
        if (kind == AgentKind.CLAUDE_CODE) result.put("type", "http").put("url", endpoint)
        else result.put("serverUrl", endpoint)
    } else if (kind == AgentKind.CLAUDE_CODE) {
        result.put("type", "stdio")
    } else {
        result.remove("type")
    }
    return result
}

internal fun deepSeekMcpOverlay(servers: Map<String, JSONObject>): String {
    val entries = servers.map { (name, config) ->
        JSONObject().put("id", "mh-mcp-$name").put("name", "@deepseek-ai/dsh-mcp-client")
            .put("config", JSONObject(config.toString()).put("serverName", name))
    }
    return JSONArray().put(JSONObject().put("insert", JSONArray(entries))).toString(2)
}

/**
 * Accepts either Claude Code's {"mcpServers": {...}} file or a bare {"name": {...}} map of
 * servers and returns the canonical, pretty-printed file, or null when it is not usable.
 */
internal fun normalizeMcpConfig(text: String): String? = runCatching {
    val root = JSONObject(text)
    val servers = root.optJSONObject("mcpServers") ?: root
    if (servers.length() == 0) return@runCatching null
    val keys = servers.keys().asSequence().toList()
    keys.forEach { name ->
        val server = servers.optJSONObject(name) ?: return@runCatching null
        val hasCommand = server.optString("command").isNotBlank()
        val hasUrl = server.optString("url").isNotBlank()
        if (!hasCommand && !hasUrl) return@runCatching null
    }
    JSONObject().put("mcpServers", servers).toString(2)
}.getOrNull()
