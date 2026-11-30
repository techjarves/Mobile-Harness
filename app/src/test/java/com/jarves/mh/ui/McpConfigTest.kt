package com.jarves.mh.ui

import com.jarves.mh.runtime.normalizeMcpConfig

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpConfigTest {
    @Test
    fun `accepts a full mcp file and a bare server map`() {
        val full = """{"mcpServers":{"fetch":{"command":"uvx","args":["mcp-server-fetch"]}}}"""
        val bare = """{"web":{"type":"http","url":"https://example.com/mcp"}}"""
        assertEquals("uvx", JSONObject(normalizeMcpConfig(full)!!).getJSONObject("mcpServers").getJSONObject("fetch").getString("command"))
        assertEquals(
            "https://example.com/mcp",
            JSONObject(normalizeMcpConfig(bare)!!).getJSONObject("mcpServers").getJSONObject("web").getString("url"),
        )
    }

    @Test
    fun `rejects broken json, empty maps and servers without command or url`() {
        assertNull(normalizeMcpConfig("{not json"))
        assertNull(normalizeMcpConfig("""{"mcpServers":{}}"""))
        assertNull(normalizeMcpConfig("""{"mcpServers":{"x":{"args":[]}}}"""))
        assertNull(normalizeMcpConfig("""{"mcpServers":{"x":"npx"}}"""))
    }
}
