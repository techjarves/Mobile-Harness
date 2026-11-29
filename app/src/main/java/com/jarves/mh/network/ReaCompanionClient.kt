package com.jarves.mh.network

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ReaMode(val id: String, val label: String)

internal data class ReaCapabilities(
    val version: String,
    val modes: List<ReaMode>,
    val maxInputBytes: Long,
)

internal data class ReaTarget(val uri: Uri, val name: String)

internal class ReaCompanionClient(private val context: Context) {
    fun target(uri: Uri): ReaTarget {
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return ReaTarget(uri, name ?: uri.lastPathSegment.orEmpty().substringAfterLast('/').ifBlank { "artifact" })
    }

    suspend fun capabilities(endpoint: String, token: String): ReaCapabilities = withContext(Dispatchers.IO) {
        val response = request(endpoint, token, "/v1/capabilities", limit = 64 * 1024)
        require(response.optInt("protocol") == 1) { "This companion uses an unsupported REA protocol version." }
        val modes = response.getJSONArray("modes")
        ReaCapabilities(
            response.getString("reaVersion"),
            (0 until modes.length()).map { index ->
                val mode = modes.getJSONObject(index)
                ReaMode(mode.getString("id"), mode.getString("label"))
            },
            response.getLong("maxInputBytes").coerceIn(1L, MAX_TARGET_BYTES),
        )
    }

    suspend fun analyze(
        endpoint: String,
        token: String,
        target: ReaTarget,
        mode: ReaMode,
        limit: Long,
    ): JSONObject = withContext(Dispatchers.IO) {
        require(mode.id.matches(Regex("[a-z][a-z0-9-]{0,31}"))) { "Invalid REA analysis type." }
        val temp = File.createTempFile("rea-upload-", ".bin", context.cacheDir)
        try {
            val stream = checkNotNull(context.contentResolver.openInputStream(target.uri)) { "Could not open the analysis target." }
            stream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var bytes = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        bytes += count
                        require(bytes <= limit) { "The target is larger than the companion's upload limit." }
                        output.write(buffer, 0, count)
                    }
                    require(bytes > 0) { "The analysis target is empty." }
                }
            }
            val extension = target.name.substringAfterLast('.', "").lowercase()
                .takeIf { it.matches(Regex("[a-z0-9]{1,16}")) }.orEmpty()
            request(
                endpoint, token, "/v1/analyze/${mode.id}", MAX_EVIDENCE_BYTES,
                upload = temp, extension = extension,
            ).put("targetName", target.name)
        } finally {
            temp.delete()
        }
    }

    private suspend fun request(
        endpoint: String,
        token: String,
        path: String,
        limit: Int,
        upload: File? = null,
        extension: String = "",
    ): JSONObject {
        val base = parseEndpoint(endpoint)
        require(token.matches(Regex("[A-Za-z0-9_-]{24,256}"))) { "Enter the pairing token from the REA companion." }
        val connection = base.resolve(path).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 135_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            if (upload != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(upload.length())
                connection.setRequestProperty("Content-Type", "application/octet-stream")
                connection.setRequestProperty("X-Artifact-Extension", extension)
                connection.outputStream.use { output ->
                    upload.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            val status = connection.responseCode
            val response = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.use { stream ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= limit) { "The companion response exceeds the evidence size limit." }
                        output.write(buffer, 0, count)
                    }
                    output.toString(Charsets.UTF_8.name())
                }.orEmpty()
            val json = runCatching { JSONObject(response) }.getOrNull()
            check(status in 200..299) { json?.optString("error")?.takeIf(String::isNotBlank) ?: "REA companion returned HTTP $status." }
            return checkNotNull(json) { "The companion response was not valid JSON." }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val MAX_TARGET_BYTES = 256L * 1024 * 1024
        private const val MAX_EVIDENCE_BYTES = 9 * 1024 * 1024

        internal fun parseEndpoint(endpoint: String): URI {
            val uri = runCatching { URI(endpoint.trim()) }.getOrNull()
            require(uri != null && uri.host != null && uri.userInfo == null && uri.query == null &&
                uri.fragment == null && uri.path in listOf("", "/") && uri.port in -1..65535 &&
                (uri.scheme == "https" || uri.scheme == "http" && uri.host == "127.0.0.1")
            ) { "Use an HTTPS companion address or the USB address http://127.0.0.1:8765." }
            return uri
        }
    }
}
