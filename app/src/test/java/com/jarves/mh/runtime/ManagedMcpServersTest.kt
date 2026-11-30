package com.jarves.mh.runtime

import com.jarves.mh.model.AgentKind
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedMcpServersTest {
    @Test fun convertsSharedHttpToEachNativeFormatAndKeepsItsHeaders() {
        val source = JSONObject("""{"serverUrl":"https://example.invalid/mcp","headers":{"Authorization":"Bearer fixture"}}""")
        val claude = checkNotNull(nativeMcpConfig(AgentKind.CLAUDE_CODE, source))
        val agy = checkNotNull(nativeMcpConfig(AgentKind.ANTIGRAVITY, source))
        val dsh = checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, source))
        assertEquals("http", claude.getString("type"))
        assertEquals("https://example.invalid/mcp", claude.getString("url"))
        assertEquals("https://example.invalid/mcp", agy.getString("serverUrl"))
        assertFalse(agy.has("type"))
        assertEquals("streamable-http", dsh.getString("transport"))
        for (config in listOf(claude, agy, dsh)) {
            assertEquals("Bearer fixture", config.getJSONObject("headers").getString("Authorization"))
        }
    }

    @Test fun deepSeekCanAddTwoServersInTheSameOverlay() {
        val local = JSONObject("""{"command":"node","args":["file name.cjs",""],"env":{"LABEL":"hello world"}}""")
        val remote = JSONObject("""{"url":"https://example.invalid/mcp","type":"http"}""")
        val all = mapOf(
            "local" to checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, local)),
            "remote" to checkNotNull(nativeMcpConfig(AgentKind.DEEPSEEK_HARNESS, remote)),
        )
        val entries = JSONArray(deepSeekMcpOverlay(all)).getJSONObject(0).getJSONArray("insert")
        val localConfig = entries.getJSONObject(0).getJSONObject("config")
        val remoteConfig = entries.getJSONObject(1).getJSONObject("config")
        assertEquals("local", localConfig.getString("serverName"))
        assertEquals("stdio", localConfig.getString("transport"))
        assertEquals("", localConfig.getJSONArray("args").getString(1))
        assertEquals("hello world", localConfig.getJSONObject("env").getString("LABEL"))
        assertEquals("remote", remoteConfig.getString("serverName"))
        assertEquals("streamable-http", remoteConfig.getString("transport"))
    }

    @Test fun migratesExistingClaudeEntriesWithTheirOriginalScopeAndPermissions() {
        val old = """{"mcpServers":{"legacy":{"url":"https://example.invalid/sse","type":"sse"},
            "paused":{"command":"node","disabled":true}}}"""
        val restored = decodeMcpServers(encodeMcpServers(migrateLegacyMcpServers(old, emptyList())))
            .associateBy { it.name }
        val legacy = restored.getValue("legacy")
        assertEquals(setOf(AgentKind.CLAUDE_CODE), legacy.agents)
        assertFalse(legacy.allowClaudeTools)
        assertEquals("sse", nativeMcpConfig(AgentKind.CLAUDE_CODE, legacy.config)?.getString("type"))
        assertNull(nativeMcpConfig(AgentKind.ANTIGRAVITY, legacy.config))
        assertFalse(restored.getValue("paused").enabled)
    }

    @Test fun importKeepsAgentSelectionAndRejectsUnexpectedTransports() {
        val agents = setOf(AgentKind.DEEPSEEK_HARNESS)
        val entries = importMcpServers("""{"remote":{"url":"http://127.0.0.1:18791/mcp"}}""", agents)
        assertEquals(agents, entries.single().agents)
        assertTrue(entries.single().enabled)
        assertThrows(IllegalArgumentException::class.java) {
            importMcpServers("""{"remote":{"url":"http://example.invalid/mcp"}}""", agents)
        }
        assertThrows(IllegalArgumentException::class.java) {
            importMcpServers("""{"mobile_harness_rea":{"command":"node"}}""", agents)
        }
    }
}
