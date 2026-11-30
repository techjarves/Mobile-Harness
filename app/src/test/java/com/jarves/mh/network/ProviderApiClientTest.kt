package com.jarves.mh.network

import com.jarves.mh.model.ProviderProtocol
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderApiClientTest {
    @Test
    fun customHeadersAreSentForModelDiscoveryAndValidation() = runBlocking {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                repeat(3) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        val firstLine = input.readLine()
                        val headers = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                        val length = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.toInt() ?: 0
                        repeat(length) { input.read() }
                        val hasHeader = headers.any { it.equals("X-Tenant: qa-workspace", ignoreCase = true) }
                        val hasVersion = headers.any { it.equals("anthropic-version: 2023-06-01", ignoreCase = true) }
                        val status = if (hasHeader && hasVersion) "200 OK" else "401 Unauthorized"
                        val body = if (firstLine.startsWith("GET ")) {
                            """{"data":[{"id":"qa-model"}]}"""
                        } else {
                            """{"content":[{"type":"text","text":"OK"}]}"""
                        }
                        val response = "HTTP/1.1 $status\r\nConnection: close\r\nContent-Length: ${body.length}\r\n\r\n$body"
                        socket.getOutputStream().write(response.toByteArray())
                    }
                }
            }
            val api = ProviderApiClient()
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val headers = mapOf("X-Tenant" to "qa-workspace")
            val protocol = ProviderProtocol.ANTHROPIC_GATEWAY
            val discovery = api.discoverModels(baseUrl, "", protocol, headers)
            assertEquals(listOf("qa-model"), (discovery as ModelDiscoveryResult.Success).models.map { it.id })
            assertTrue(api.validate(baseUrl, "qa-model", "", protocol, emptyList(), customHeaders = headers)
                is ConnectionValidation.Success)
            assertTrue(api.validate(baseUrl, "qa-model", "", protocol, emptyList())
                is ConnectionValidation.Failure)
            worker.join(5_000)
        }
    }

    @Test
    fun openAiResponsesProbeUsesStructuredInputWithoutOutputCap() {
        val body = JSONObject(
            ProviderApiClient().validationBody(
                model = "muse-spark-1.3-contributor-free",
                protocol = ProviderProtocol.OPENAI_RESPONSES,
            ),
        )

        assertEquals("muse-spark-1.3-contributor-free", body.getString("model"))
        val message = body.getJSONArray("input").getJSONObject(0)
        assertEquals("user", message.getString("role"))
        val content = message.getJSONArray("content").getJSONObject(0)
        assertEquals("input_text", content.getString("type"))
        assertEquals("Hello, reply with 1 word.", content.getString("text"))
        assertEquals(false, body.has("max_output_tokens"))
    }

    @Test
    fun openRouterProbeIncludesRequestedProviderOrder() {
        val body = JSONObject(
            ProviderApiClient().validationBody(
                model = "anthropic/claude-sonnet-4.6",
                protocol = ProviderProtocol.OPENROUTER,
                openRouterProviderOrder = " anthropic, amazon-bedrock, anthropic ",
                openRouterAllowFallbacks = false,
            ),
        )

        val routing = body.getJSONObject("provider")
        assertEquals(listOf("anthropic", "amazon-bedrock"), routing.getJSONArray("order").let { array ->
            (0 until array.length()).map(array::getString)
        })
        assertFalse(routing.getBoolean("allow_fallbacks"))
        assertEquals(8, body.getInt("max_tokens"))
    }

    @Test
    fun chatAndAnthropicCompatibleProbesUseProviderSafeTokenLimit() {
        val client = ProviderApiClient()
        val chat = JSONObject(client.validationBody("chat-model", ProviderProtocol.OPENAI_CHAT))
        val anthropic = JSONObject(client.validationBody("claude-model", ProviderProtocol.ANTHROPIC))

        assertEquals(8, chat.getInt("max_tokens"))
        assertEquals(8, anthropic.getInt("max_tokens"))
    }

    @Test
    fun openCodeGoEndpointsTargetAnthropicMessages() {
        val client = ProviderApiClient()
        val base = "https://opencode.ai/inference/go/anthropic"

        assertEquals(
            "https://opencode.ai/inference/go/anthropic/v1/messages",
            client.messagesEndpoint(base, ProviderProtocol.ANTHROPIC_GATEWAY),
        )
        assertEquals(
            "https://opencode.ai/inference/go/anthropic/v1/models",
            client.modelEndpoints(base, ProviderProtocol.ANTHROPIC_GATEWAY).first(),
        )
    }

    @Test
    fun openCodeGoRequestsCarrySessionAndMobileHarnessAgent() {
        val headers = openCodeGoHeaders(
            "https://opencode.ai/inference/go/anthropic/v1/messages",
            sessionId = "ses_abc123",
        )

        assertEquals("ses_abc123", headers["x-opencode-session"])
        assertTrue(headers.getValue("User-Agent").startsWith("MobileHarness/"))
    }

    @Test
    fun otherEndpointsGetNoOpenCodeGoHeaders() {
        assertTrue(openCodeGoHeaders("https://api.deepseek.com/anthropic/v1/messages", "ses_abc123").isEmpty())
        assertTrue(openCodeGoHeaders("https://opencode.ai/zen/v1/responses", "ses_abc123").isEmpty())
    }

    @Test
    fun openCodeGoKeysAreRedactedFromProviderErrors() {
        val message = ProviderApiClient().providerErrorMessage(
            """{"error":{"message":"invalid credential oc_sk_abc12345"}}""",
        )

        assertTrue(message!!.contains("oc_sk_••••"))
        assertFalse(message.contains("oc_sk_abc12345"))
    }
}
