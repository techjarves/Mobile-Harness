package com.jarves.mh.network

import android.content.Context
import com.jarves.mh.R
import com.jarves.mh.model.ProviderKind
import com.jarves.mh.model.ProviderProtocol
import com.jarves.mh.model.openAiApiRoot
import com.jarves.mh.ui.AppStrings
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DiscoveredModel(val id: String, val displayName: String = id, val isFree: Boolean = false)

sealed interface ModelDiscoveryResult {
    data class Success(val models: List<DiscoveredModel>, val endpoint: String) : ModelDiscoveryResult
    data class Failure(val message: String, val providerMessage: String? = null) : ModelDiscoveryResult
}

sealed interface ConnectionValidation {
    data class Success(val message: String) : ConnectionValidation
    data class Failure(
        val message: String,
        val providerMessage: String? = null,
        val label: String = "Failed",
    ) : ConnectionValidation
}

/**
 * [context] is optional so existing call sites keep compiling; pass the application
 * context to return user-facing messages in the language picked inside the app.
 */
class ProviderApiClient(private val context: Context? = null) {
    private fun text(@androidx.annotation.StringRes id: Int, fallback: String, vararg args: Any): String =
        context?.let { AppStrings.get(it, id, *args) } ?: fallback

    suspend fun discoverModels(
        baseUrl: String,
        apiKey: String,
        protocol: ProviderProtocol,
        customHeaders: Map<String, String> = emptyMap(),
    ): ModelDiscoveryResult = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) {
            return@withContext ModelDiscoveryResult.Failure(text(R.string.rt_api_enter_base_url, "Enter a base URL first."))
        }

        if (apiKey.isBlank() && openAiApiRoot(baseUrl) == ProviderKind.XINDU.defaultBaseUrl) {
            return@withContext ModelDiscoveryResult.Failure(text(R.string.st_discover_need_key, "Enter an API key first."))
        }

        var authError = false
        var lastMessage = text(
            R.string.rt_api_no_model_list,
            "This provider did not expose a model list. You can enter a custom model name.",
        )
        var lastProviderMessage: String? = null
        for (endpoint in modelEndpoints(baseUrl, protocol)) {
            // OpenRouter's complete catalog is public. Fetch it anonymously even when
            // OpenRouter is configured through Custom API so an account-scoped key does
            // not reduce discovery to the models allowed by that key's preferences.
            // The saved key is still used for validation and all inference requests.
            val discoveryKey = if (isOpenRouterCatalogEndpoint(endpoint)) "" else apiKey
            val response = request(endpoint, "GET", discoveryKey, protocol = protocol, customHeaders = customHeaders)
            when {
                response.code == 401 || response.code == 403 -> {
                    authError = true
                    lastProviderMessage = providerErrorMessage(response.body)
                }
                response.code in 200..299 -> {
                    val models = chatCapableModels(ModelResponseParser.parse(response.body), endpoint)
                    if (models.isEmpty()) lastProviderMessage = providerErrorMessage(response.body)
                    if (models.isNotEmpty()) return@withContext ModelDiscoveryResult.Success(models, endpoint)
                    lastMessage = text(
                        R.string.rt_api_empty_model_list,
                        "The provider replied, but its model list was empty or unsupported.",
                    )
                }
                response.code > 0 && response.code != 404 -> {
                    lastMessage = friendlyHttpError(response.code)
                    lastProviderMessage = providerErrorMessage(response.body)
                }
                response.error != null -> lastMessage = response.error
            }
        }
        ModelDiscoveryResult.Failure(
            if (authError) {
                text(R.string.rt_api_check_saved_key, "Check the saved API key, then try refreshing again.")
            } else {
                lastMessage
            },
            lastProviderMessage,
        )
    }

    /**
     * NVIDIA's /models lists embedding, reranking, image, speech and safety models alongside chat
     * models, but the coding agents can only use /chat/completions. Hide the ones that cannot work.
     */
    private fun chatCapableModels(models: List<DiscoveredModel>, endpoint: String): List<DiscoveredModel> {
        if (!endpoint.contains("integrate.api.nvidia.com")) return models
        val chat = models.filterNot { model ->
            val id = model.id.lowercase()
            NON_CHAT_NVIDIA_MODEL_MARKERS.any { it in id }
        }
        return chat.ifEmpty { models }
    }

    suspend fun validate(
        baseUrl: String,
        model: String,
        apiKey: String,
        protocol: ProviderProtocol,
        discoveredModels: List<DiscoveredModel>,
        openRouterProviderOrder: String = "",
        openRouterAllowFallbacks: Boolean = true,
        customHeaders: Map<String, String> = emptyMap(),
    ): ConnectionValidation = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || model.isBlank() ||
            (apiKey.isBlank() && openAiApiRoot(baseUrl) == ProviderKind.XINDU.defaultBaseUrl)
        ) {
            return@withContext ConnectionValidation.Failure(text(R.string.rt_api_required_fields, "Base URL, model, and API key are required."))
        }
        val endpoint = messagesEndpoint(baseUrl, protocol)
        val body = validationBody(model, protocol, openRouterProviderOrder, openRouterAllowFallbacks)
        // Gateways may need to cold-start a model before returning the first token.
        // A ten-second validation timeout produced false "network" failures even
        // though discovery and the endpoint itself were healthy.
        val response = request(endpoint, "POST", apiKey, body, protocol, readTimeoutMs = 45_000, customHeaders = customHeaders)
        when {
            response.code in 200..299 -> {
                val reply = runCatching { JSONObject(response.body) }.getOrNull()
                val resultField = when (protocol) {
                    ProviderProtocol.OPENAI_CHAT -> "choices"
                    ProviderProtocol.OPENAI_RESPONSES -> "output"
                    else -> "content"
                }
                if (reply != null && reply.isNull("error") && reply.optString("status") != "failed" &&
                    (reply.optJSONArray(resultField)?.length() ?: 0) > 0
                ) {
                    ConnectionValidation.Success(text(R.string.rt_api_connection_verified, "Connection verified."))
                } else {
                    ConnectionValidation.Failure(
                        text(R.string.rt_api_review_settings, "Review the model, protocol, and endpoint settings."),
                        providerErrorMessage(response.body),
                        text(R.string.rt_api_label_provider_error, "Provider error"),
                    )
                }
            }
            response.code == 401 || response.code == 403 -> ConnectionValidation.Failure(
                text(R.string.rt_api_check_key, "Check this API key or select another saved key."),
                providerErrorMessage(response.body),
                text(R.string.rt_api_label_rejected, "Rejected"),
            )
            response.code == 404 -> ConnectionValidation.Failure(
                text(R.string.rt_api_check_base_url, "Check the Base URL and selected gateway protocol."),
                providerErrorMessage(response.body),
                text(R.string.rt_api_label_endpoint_error, "Endpoint error"),
            )
            response.code == 400 && response.body.contains("model", ignoreCase = true) ->
                ConnectionValidation.Failure(
                    text(R.string.rt_api_refresh_models, "Refresh the model list or select a different model."),
                    providerErrorMessage(response.body),
                    text(R.string.rt_api_label_model_error, "Model error"),
                )
            response.code == 429 -> ConnectionValidation.Failure(
                text(R.string.rt_api_rate_limited_retry, "Wait a moment, then retry or use another API key."),
                providerErrorMessage(response.body),
                text(R.string.rt_api_label_rate_limited, "Rate limited"),
            )
            response.code in 500..599 -> ConnectionValidation.Failure(
                text(R.string.rt_api_provider_unavailable, "The provider is temporarily unavailable. Try again shortly."),
                providerErrorMessage(response.body),
                text(R.string.rt_api_label_provider_error, "Provider error"),
            )
            response.code > 0 -> ConnectionValidation.Failure(
                text(R.string.rt_api_review_settings, "Review the model, protocol, and endpoint settings."),
                providerErrorMessage(response.body),
                text(R.string.rt_api_label_request_failed, "Request failed"),
            )
            response.error?.contains("timeout", ignoreCase = true) == true ||
                response.error?.contains("timed out", ignoreCase = true) == true ->
                ConnectionValidation.Failure(
                    text(R.string.rt_api_check_connection, "Check your connection and try again."),
                    response.error,
                    text(R.string.rt_api_label_timed_out, "Timed out"),
                )
            else -> ConnectionValidation.Failure(
                text(R.string.rt_api_check_internet, "Check your internet connection and provider settings."),
                response.error,
                text(R.string.rt_api_label_network_error, "Network error"),
            )
        }
    }

    private fun request(
        endpoint: String,
        method: String,
        apiKey: String,
        body: String? = null,
        protocol: ProviderProtocol,
        connectTimeoutMs: Int = 12_000,
        readTimeoutMs: Int = 20_000,
        customHeaders: Map<String, String> = emptyMap(),
    ): HttpResult {
        if (!LocalNetwork.isPlainHttpAllowed(endpoint)) {
            return HttpResult(0, "", text(R.string.rt_api_http_public, "Plain http:// is only allowed for local network addresses. Use https:// for this server."))
        }
        return runCatching {
            val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
                if (apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
                if (endpoint.startsWith("https://opencode.ai/zen/")) {
                    // OpenCode Zen expects requests to identify the OpenCode client and session.
                    setRequestProperty("User-Agent", "opencode/1.18.20")
                    setRequestProperty("x-session-id", "session-${UUID.randomUUID()}")
                }
                openCodeGoHeaders(endpoint, "ses_${UUID.randomUUID().toString().replace("-", "")}")
                    .forEach { (name, value) -> setRequestProperty(name, value) }
                if (protocol != ProviderProtocol.OPENROUTER && protocol != ProviderProtocol.OPENAI_CHAT &&
                    protocol != ProviderProtocol.OPENAI_RESPONSES
                ) {
                    setRequestProperty("anthropic-version", "2023-06-01")
                    if (apiKey.isNotBlank()) setRequestProperty("x-api-key", apiKey)
                }
                if (customHeaders.isNotEmpty()) {
                    instanceFollowRedirects = false
                    customHeaders.forEach(::setRequestProperty)
                }
                if (body != null) doOutput = true
            }
            if (body != null) connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseBody = stream?.bufferedReader()?.use { reader ->
                buildString {
                    val buffer = CharArray(8 * 1024)
                    while (length < MAX_PROVIDER_RESPONSE_CHARS) {
                        val count = reader.read(buffer, 0, minOf(buffer.size, MAX_PROVIDER_RESPONSE_CHARS - length))
                        if (count <= 0) break
                        append(buffer, 0, count)
                    }
                }
            }.orEmpty()
            connection.disconnect()
            HttpResult(code, responseBody)
        }.getOrElse { HttpResult(0, "", it.message ?: text(R.string.rt_api_network_failed, "Network connection failed")) }
    }

    internal fun modelEndpoints(baseUrl: String, protocol: ProviderProtocol): List<String> {
        val base = baseUrl.trim().trimEnd('/')
        val withoutAnthropic = base.removeSuffix("/anthropic")
        val candidates = when (protocol) {
            ProviderProtocol.OPENROUTER -> listOf("$base/v1/models")
            ProviderProtocol.OPENAI_CHAT, ProviderProtocol.OPENAI_RESPONSES -> listOf("${openAiApiRoot(base)}/models")
            else -> listOf("$base/v1/models", "$base/models", "$withoutAnthropic/models", "$withoutAnthropic/v1/models")
        }
        return candidates.distinct()
    }

    internal fun messagesEndpoint(baseUrl: String, protocol: ProviderProtocol): String {
        val base = baseUrl.trim().trimEnd('/')
        return when (protocol) {
            ProviderProtocol.OPENROUTER -> "$base/v1/messages"
            ProviderProtocol.OPENAI_CHAT -> "${openAiApiRoot(base)}/chat/completions"
            ProviderProtocol.OPENAI_RESPONSES -> "${openAiApiRoot(base)}/responses"
            else -> if (base.endsWith("/v1")) "$base/messages" else "$base/v1/messages"
        }
    }

    private fun isOpenRouterCatalogEndpoint(endpoint: String): Boolean = runCatching {
        val url = URL(endpoint)
        url.host.equals("openrouter.ai", ignoreCase = true) &&
            url.path.trimEnd('/').endsWith("/models")
    }.getOrDefault(false)

    internal fun validationBody(
        model: String,
        protocol: ProviderProtocol,
        openRouterProviderOrder: String = "",
        openRouterAllowFallbacks: Boolean = true,
    ): String = when (protocol) {
        ProviderProtocol.OPENAI_RESPONSES -> JSONObject()
            .put("model", model)
            .put(
                "input",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "content",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "input_text")
                                    .put("text", "Hello, reply with 1 word."),
                            ),
                        ),
                ),
            )
            .toString()
        ProviderProtocol.OPENAI_CHAT -> JSONObject()
            .put("model", model)
            .put("max_tokens", VALIDATION_MAX_TOKENS)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Reply OK")))
            .toString()
        else -> JSONObject()
            .put("model", model)
            .put("max_tokens", VALIDATION_MAX_TOKENS)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "Reply OK")))
            .also { body ->
                val providers = openRouterProviderOrder.split(',')
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .distinct()
                if (protocol == ProviderProtocol.OPENROUTER && providers.isNotEmpty()) {
                    body.put(
                        "provider",
                        JSONObject()
                            .put("order", JSONArray(providers))
                            .put("allow_fallbacks", openRouterAllowFallbacks),
                    )
                }
            }
            .toString()
    }

    private fun friendlyHttpError(code: Int): String = when (code) {
        429 -> text(R.string.rt_api_rate_limit_reached, "The provider rate limit was reached. Wait a moment and try again.")
        in 500..599 -> text(R.string.rt_api_unavailable_http, "The provider is temporarily unavailable (HTTP $code).", code)
        else -> text(R.string.rt_api_http_error, "The provider returned HTTP $code. Check the URL and account access.", code)
    }

    internal fun providerErrorMessage(body: String): String? {
        if (body.isBlank()) return null
        val extracted = runCatching {
            val root = JSONObject(body)
            when (val error = root.opt("error")) {
                is JSONObject -> error.optString("message").ifBlank { error.optString("detail") }
                is String -> error
                else -> root.optString("message").ifBlank { root.optString("detail") }
            }
        }.getOrNull().orEmpty()
        if (extracted.isBlank()) return null
        return extracted
            .replace(Regex("(?i)bearer\\s+\\S+"), "Bearer ••••")
            .replace(Regex("(?i)sk-[a-z0-9_-]{8,}"), "sk-••••")
            .replace(Regex("(?i)oc_sk_[a-z0-9_-]{8,}"), "oc_sk_••••")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(280)
    }

    private data class HttpResult(val code: Int, val body: String, val error: String? = null)

    private companion object {
        // Some OpenAI-compatible providers reject values below three. Eight remains
        // small while working across OpenAI chat, Anthropic-compatible and router APIs.
        const val VALIDATION_MAX_TOKENS = 8
        const val MAX_PROVIDER_RESPONSE_CHARS = 2 * 1024 * 1024
        val NON_CHAT_NVIDIA_MODEL_MARKERS = listOf(
            "embed", "rerank", "retriever", "flux", "sdxl", "stable-diffusion",
            "parakeet", "whisper", "canary", "riva", "tts", "asr", "ocdrnet", "paddleocr",
            "nemoretriever", "clip", "deplot", "kosmos", "cosmos-predict", "guard",
            "reward", "video-detector", "nemotron-parse",
        )
    }
}

object ModelResponseParser {
    fun parse(json: String): List<DiscoveredModel> = runCatching {
        val trimmed = json.trim()
        val array = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            else -> {
                val root = JSONObject(trimmed)
                if (!root.isNull("error")) return@runCatching emptyList<DiscoveredModel>()
                root.optJSONArray("data") ?: root.optJSONArray("models") ?: JSONArray()
            }
        }
        buildList {
            for (index in 0 until array.length()) {
                when (val item = array.opt(index)) {
                    is String -> add(DiscoveredModel(item))
                    is JSONObject -> {
                        val id = item.optString("id").ifBlank { item.optString("name") }
                        if (id.isNotBlank()) {
                            val label = item.optString("display_name").ifBlank { item.optString("displayName") }.ifBlank { id }
                            val pricing = item.optJSONObject("pricing")
                            val free = id.endsWith(":free", ignoreCase = true) || pricing?.let {
                                listOf("prompt", "completion", "request").all { field ->
                                    it.optString(field, "0").toDoubleOrNull() == 0.0
                                }
                            } == true
                            add(DiscoveredModel(id, label, free))
                        }
                    }
                }
            }
        }.distinctBy { it.id }.sortedWith(compareByDescending<DiscoveredModel> { it.isFree }.thenBy { it.displayName.lowercase() })
    }.getOrDefault(emptyList())
}

/** OpenCode Go lives under /inference/go/; OpenCode Zen shares the host but not this path. */
internal fun isOpenCodeGoEndpoint(endpoint: String): Boolean =
    endpoint.startsWith("https://opencode.ai/inference/go/", ignoreCase = true)

/**
 * OpenCode Go requires a session id on every inference call. The catalog is public,
 * but sending the same identifying headers there is harmless and keeps one code path.
 */
internal fun openCodeGoHeaders(endpoint: String, sessionId: String): Map<String, String> =
    if (!isOpenCodeGoEndpoint(endpoint)) {
        emptyMap()
    } else {
        mapOf(
            "User-Agent" to "MobileHarness/${com.jarves.mh.BuildConfig.VERSION_NAME}",
            "x-opencode-session" to sessionId,
        )
    }
