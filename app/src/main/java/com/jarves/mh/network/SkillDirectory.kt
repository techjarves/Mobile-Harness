package com.jarves.mh.network

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

internal data class DirectorySkill(val name: String, val slug: String, val repository: String) {
    val id: String get() = "$repository/$slug"
    val githubUrl: String get() = "https://github.com/$repository"
}

internal data class DirectoryPage(val skills: List<DirectorySkill>, val nextPage: Int?)

internal object SkillDirectory {
    private val githubRepository = Regex("[A-Za-z0-9-]{1,39}/[A-Za-z0-9_.-]{1,100}")
    private val identifier = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")

    fun search(query: String): List<DirectorySkill> {
        require(query.length in 2..160)
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        return parse(get("/api/search?q=$encoded&limit=20"))
    }

    fun browse(page: Int): DirectoryPage {
        require(page >= 0)
        // The public leaderboard used by skills.sh has its own endpoint and response shape.
        return parsePage(get("/api/skills/all-time/$page"), page)
    }

    private fun get(path: String): String {
        val connection = URI("https://skills.sh$path").toURL()
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            check(connection.responseCode == HttpURLConnection.HTTP_OK)
            return connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                val output = ByteArrayOutputStream()
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= 256 * 1024)
                    output.write(buffer, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(body: String): List<DirectorySkill> =
        parseSkills(JSONObject(body).getJSONArray("skills"), leaderboard = false).take(20)

    internal fun parsePage(body: String, requestedPage: Int): DirectoryPage {
        val response = JSONObject(body)
        check(response.getInt("page") == requestedPage)
        return DirectoryPage(
            parseSkills(response.getJSONArray("skills"), leaderboard = true),
            if (response.getBoolean("hasMore")) requestedPage + 1 else null,
        )
    }

    private fun parseSkills(rows: JSONArray, leaderboard: Boolean): List<DirectorySkill> {
        val seen = mutableSetOf<String>()
        return (0 until rows.length()).asSequence().mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val repository = row.optString("source")
            if (!githubRepository.matches(repository) || repository.substringAfter('/') in setOf(".", "..")) {
                return@mapNotNull null
            }
            val slug = if (leaderboard) {
                row.optString("skillId")
            } else {
                val id = row.optString("id")
                val prefix = "$repository/"
                if (!id.startsWith(prefix)) return@mapNotNull null
                id.removePrefix(prefix)
            }
            val name = row.optString("name").trim()
            if (!identifier.matches(slug) || name.isEmpty() || name.length > 120 ||
                name.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }) {
                return@mapNotNull null
            }
            DirectorySkill(name, slug, repository).takeIf { seen.add(it.id.lowercase()) }
        }.toList()
    }
}
