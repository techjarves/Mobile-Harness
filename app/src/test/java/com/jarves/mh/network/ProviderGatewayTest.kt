package com.jarves.mh.network

import com.jarves.mh.model.ProviderKind
import com.jarves.mh.model.ProviderProtocol
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderGatewayTest {
    private val client = ProviderApiClient()

    /** Exercise the real HTTP client against an isolated loopback listener. */
    private fun withReply(json: String, requests: Int = 1, check: suspend (String) -> Unit) {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val worker = thread(isDaemon = true) {
                repeat(requests) {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        val headers = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                        val length = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(':')?.trim()?.toInt() ?: 0
                        repeat(length) { input.read() }
                        val hasKey = headers.any { it.equals("Authorization: Bearer fixture-only", ignoreCase = true) }
                        val status = if (hasKey) "200 OK" else "401 Unauthorized"
                        val response = "HTTP/1.1 $status\r\nConnection: close\r\nContent-Length: ${json.length}\r\n\r\n$json"
                        socket.getOutputStream().write(response.toByteArray())
                    }
                }
            }
            runBlocking { check("http://127.0.0.1:${server.localPort}/tenant/v1") }
            worker.join(5_000)
        }
    }

    @Test
    fun discoveryUsesTheKeyAndAnOperationAppearsOnlyOnce() {
        withReply("""{"data":[{"id":"model-b"},{"id":"model-a"}]}""", requests = 6) { root ->
            for (protocol in listOf(ProviderProtocol.OPENAI_CHAT, ProviderProtocol.OPENAI_RESPONSES)) {
                for (suffix in listOf("/models", "/chat/completions", "/responses")) {
                    val pasted = "  $root$suffix///  "
                    val result = client.discoverModels(pasted, "fixture-only", protocol) as ModelDiscoveryResult.Success
                    assertEquals("$root/models", result.endpoint)
                    assertEquals(listOf("model-a", "model-b"), result.models.map { it.id })
                    val path = if (protocol == ProviderProtocol.OPENAI_CHAT) "chat/completions" else "responses"
                    assertEquals("$root/$path", client.messagesEndpoint(pasted, protocol))
                }
            }
        }
    }

    @Test
    fun preservesATenantRootNamedModels() {
        val base = "https://host.example/tenant/models"
        assertEquals("$base/chat/completions", client.messagesEndpoint(base, ProviderProtocol.OPENAI_CHAT))
        assertEquals("$base/responses", client.messagesEndpoint(base, ProviderProtocol.OPENAI_RESPONSES))
        assertEquals(listOf("$base/models"), client.modelEndpoints(base, ProviderProtocol.OPENAI_CHAT))
        assertEquals("$base/chat/completions", client.messagesEndpoint("$base/chat/completions", ProviderProtocol.OPENAI_CHAT))
    }

    @Test
    fun http200ErrorDoesNotVerifyAConnectionOrReturnMisleadingModels() {
        withReply("""{"error":{"message":"Access denied"},"data":[{"id":"stale"}],"choices":[{}]}""", requests = 2) { root ->
            val protocol = ProviderProtocol.OPENAI_CHAT
            val models = client.discoverModels(root, "fixture-only", protocol) as ModelDiscoveryResult.Failure
            assertEquals("Access denied", models.providerMessage)
            val result = client.validate(root, "test", "fixture-only", protocol, emptyList()) as ConnectionValidation.Failure
            assertEquals("Access denied", result.providerMessage)
        }
    }

    @Test
    fun validationRejectsLoginPagesAndAcceptsBothOpenAiReplyShapes() {
        withReply("<html>Sign in</html>") { root ->
            assertTrue(client.validate(root, "test", "fixture-only", ProviderProtocol.OPENAI_CHAT, emptyList())
                is ConnectionValidation.Failure)
        }
        for ((protocol, reply) in listOf(
            ProviderProtocol.OPENAI_CHAT to """{"choices":[{"message":{"content":"OK"}}]}""",
            ProviderProtocol.OPENAI_RESPONSES to """{"error":null,"output":[{"type":"message"}]}""",
        )) {
            withReply(reply) { root ->
                assertTrue(client.validate(root, "test", "fixture-only", protocol, emptyList())
                    is ConnectionValidation.Success)
            }
        }
    }

    @Test
    fun xinduRequiresAKeyBeforeDiscoveryOrValidation() = runBlocking {
        val base = ProviderKind.XINDU.defaultBaseUrl
        val protocol = ProviderProtocol.OPENAI_RESPONSES
        val discovery = client.discoverModels(base, " ", protocol) as ModelDiscoveryResult.Failure
        assertEquals("Enter an API key first.", discovery.message)
        val validation = client.validate(base, "gpt-6.3-astra", "", protocol, emptyList()) as ConnectionValidation.Failure
        assertEquals("Base URL, model, and API key are required.", validation.message)
    }
}
