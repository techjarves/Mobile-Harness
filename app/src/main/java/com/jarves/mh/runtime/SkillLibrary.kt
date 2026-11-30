package com.jarves.mh.runtime

import android.content.Context
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.apache.commons.compress.archivers.zip.ZipFile
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor

internal data class InstalledSkill(
    val name: String,
    val description: String,
    val source: String,
    val directory: File,
    val projectId: String?,
    val enabled: Boolean,
)

internal data class FeaturedSkill(
    val title: String,
    val name: String,
    val publisher: String,
    val description: String,
    val url: String,
    val requirement: String? = null,
)

internal const val REA_SKILL = "reverse-engineer-anything"

internal val featuredSkills = listOf(
    FeaturedSkill("REA", REA_SKILL, "morluto", "Inspect project artifacts from chat.", "https://github.com/morluto/rea", "REA runtime"),
    FeaturedSkill("Frontend Design", "frontend-design", "Anthropic", "Design and build web interfaces.",
        "https://github.com/anthropics/skills/tree/e4bb5d960d87126ff3b3a8af1a104b7db67560ba/skills/frontend-design"),
    FeaturedSkill("React Best Practices", "vercel-react-best-practices", "Vercel", "Review React and Next.js performance.",
        "https://github.com/vercel-labs/agent-skills/tree/5a37a6329fbad3666c3207392a6a7c0110e92efb/skills/react-best-practices"),
    FeaturedSkill("Systematic Debugging", "systematic-debugging", "Superpowers", "Find the root cause of bugs.",
        "https://github.com/obra/superpowers/tree/22f0b463e7a5e579904dd6211a520321035526f7/skills/systematic-debugging"),
    FeaturedSkill("Test-Driven Development", "test-driven-development", "Superpowers", "Write and verify changes with tests.",
        "https://github.com/obra/superpowers/tree/22f0b463e7a5e579904dd6211a520321035526f7/skills/test-driven-development"),
    FeaturedSkill("Web App Testing", "webapp-testing", "Anthropic", "Exercise local web apps with Playwright.",
        "https://github.com/anthropics/skills/tree/e4bb5d960d87126ff3b3a8af1a104b7db67560ba/skills/webapp-testing", "Playwright browser"),
)

internal data class SkillImport(val directory: File, val choices: List<File>, val source: String) : AutoCloseable {
    override fun close() { directory.deleteRecursively() }
}

internal class SkillLibrary(private val root: File, private val cache: File) {
    constructor(context: Context) : this(File(context.filesDir, "skills"), context.cacheDir)

    fun installed(): List<InstalledSkill> = synchronized(lock) {
        root.listFiles().orEmpty().mapNotNull { folder ->
            if (!validName(folder.name)) return@mapNotNull null
            runCatching {
                val metadata = JSONObject(File(folder, "metadata.json").readText())
                val content = File(folder, "content")
                InstalledSkill(folder.name, readSkill(content).second, metadata.getString("source"), content,
                    metadata.optString("projectId").ifEmpty { null }, metadata.optBoolean("enabled", true))
            }.getOrNull()
        }.sortedBy { it.name }
    }

    fun stageZip(openArchive: () -> InputStream): SkillImport =
        stage("ZIP import") { file ->
            openArchive().use { it.copyBounded(file, MAX_ARCHIVE) }
            null
        }

    fun enabled(projectId: String): List<InstalledSkill> =
        installed().filter { it.enabled && (it.projectId == null || it.projectId == projectId) }

    fun stageGitHub(address: String, requestedSkill: String? = null): SkillImport {
        val url = URI(address.trim())
        val parts = url.path.orEmpty().trim('/').split('/')
        require(url.scheme == "https" && url.host == "github.com" && url.port == -1 && url.userInfo == null &&
            url.query == null && url.fragment == null && parts.size >= 2 && parts.all(::safeSegment) &&
            (parts.size == 2 || parts.size >= 4 && parts[2] == "tree")) { "Enter a public GitHub repository or skill folder URL." }
        val owner = parts[0]
        val repo = parts[1].removeSuffix(".git")
        require(safeSegment(repo)) { "Invalid repository name." }
        val snapshot = parts.getOrNull(3) ?: "HEAD"
        val path = parts.drop(4).joinToString("/")
        return stage(address.trim(), requestedSkill) { archive ->
            val connection = URI("https://codeload.github.com/$owner/$repo/zip/$snapshot").toURL()
                .openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                check(connection.responseCode == 200) { "GitHub returned HTTP ${connection.responseCode}." }
                connection.inputStream.use { it.copyBounded(archive, MAX_ARCHIVE) }
            } finally {
                connection.disconnect()
            }
            path
        }
    }

    private fun stage(source: String, requestedSkill: String? = null, fetch: (File) -> String?): SkillImport {
        val job = Files.createTempDirectory(cache.toPath(), "skill-import-").toFile()
        try {
            val archive = File(job, "source.zip")
            val subpath = fetch(archive)
            val contents = File(job, "unpacked").apply { mkdir() }
            unpackSkillArchive(archive, contents, subpath)
            val search = if (subpath == null) contents else {
                val repository = requireNotNull(contents.listFiles()?.singleOrNull()) { "Invalid GitHub archive." }
                File(repository, subpath)
            }
            val choices = search.walkTopDown().maxDepth(12)
                .filter { it.isDirectory && File(it, "SKILL.md").isFile }
                .filter { directory ->
                    val name = runCatching { readSkill(directory).first }.getOrNull()
                    name != null && (requestedSkill == null || name == requestedSkill || directory.name == requestedSkill)
                }
                .take(200).toList()
            require(choices.isNotEmpty()) {
                if (requestedSkill == null) "No valid SKILL.md was found."
                else "This skill could not be found in its source repository."
            }
            return SkillImport(job, choices, source)
        } catch (failure: Exception) {
            job.deleteRecursively()
            throw failure
        }
    }

    fun install(directory: File, source: String, projectId: String?) = synchronized(lock) {
        val (name, _) = readSkill(directory)
        root.mkdirs()
        val destination = File(root, name)
        require(!destination.exists()) { "A skill named $name is already installed." }
        val staging = Files.createTempDirectory(root.toPath(), ".install-").toFile()
        try {
            copySkillDirectory(directory, File(staging, "content"))
            File(staging, "metadata.json").writeText(metadata(source, projectId, true))
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            staging.deleteRecursively()
        }
    }

    fun configure(skill: InstalledSkill, projectId: String?, enabled: Boolean): Unit = synchronized(lock) {
        val folder = File(root, skill.name)
        check(folder.isDirectory)
        val staging = File(folder, "metadata.tmp")
        staging.writeText(metadata(skill.source, projectId, enabled))
        Files.move(staging.toPath(), File(folder, "metadata.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun uninstall(skill: InstalledSkill): Unit = synchronized(lock) {
        require(validName(skill.name))
        check(File(root, skill.name).deleteRecursively()) { "Could not uninstall ${skill.name}." }
    }

    private fun metadata(source: String, projectId: String?, enabled: Boolean) = JSONObject()
        .put("source", source).put("projectId", projectId.orEmpty()).put("enabled", enabled).toString()

    companion object {
        private val lock = Any()
        private const val MAX_ARCHIVE = 32L * 1024 * 1024
    }
}

private fun safeSegment(value: String) =
    value.matches(Regex("[A-Za-z0-9._-]+")) && value !in setOf(".", "..")

private fun validName(name: String) = name.length in 1..64 && name.matches(Regex("[a-z0-9]+(?:-[a-z0-9]+)*"))

internal fun readSkill(directory: File): Pair<String, String> {
    val skillFile = File(directory, "SKILL.md")
    require(skillFile.isFile && skillFile.length() <= 512 * 1024)
    val source = skillFile.readText().removePrefix("\uFEFF").replace("\r\n", "\n")
    require(source.startsWith("---\n")) { "SKILL.md needs YAML frontmatter." }
    val end = source.indexOf("\n---\n", 4)
    require(end in 4..16_384) { "Invalid skill frontmatter." }
    val options = LoaderOptions().apply { maxAliasesForCollections = 0; nestingDepthLimit = 12 }
    val header = Yaml(SafeConstructor(options)).load<Any>(source.substring(4, end)) as? Map<*, *>
    val name = header?.get("name") as? String
    val description = header?.get("description") as? String
    require(name != null && validName(name) && !description.isNullOrBlank() && description.length <= 1024) {
        "Provide a valid name and description in SKILL.md."
    }
    return name to description
}

internal fun copySkillDirectory(source: File, destination: File) {
    check(source.copyRecursively(destination)) { "Could not copy the skill files." }
    source.walkTopDown().filter { it.isFile && it.canExecute() }.forEach {
        check(File(destination, it.relativeTo(source).path).setExecutable(true, true))
    }
}

internal fun unpackSkillArchive(archive: File, root: File, githubSubpath: String? = null) {
    val rootPath = root.canonicalFile.toPath()
    var count = 0
    var remaining = 64L * 1024 * 1024
    ZipFile.builder().setFile(archive).get().use { zip ->
        for (entry in zip.entries) {
            require(++count <= 10_000) { "The ZIP contains too many entries." }
            val path = entry.name
            require(path.isNotEmpty() && !path.startsWith('/') && '\\' !in path &&
                path.trimEnd('/').split('/').none { it.isEmpty() || it == "." || it == ".." || ':' in it }) {
                "The ZIP contains an unsafe path."
            }
            val repositoryPath = path.substringAfter('/', "").trimEnd('/')
            if (!githubSubpath.isNullOrEmpty() &&
                repositoryPath != githubSubpath && !repositoryPath.startsWith("$githubSubpath/")) continue
            // A whole repository may have unrelated symlinks. Exact skill and ZIP imports reject them.
            if (githubSubpath == "" && entry.isUnixSymlink) continue
            require(!entry.isUnixSymlink && zip.canReadEntryData(entry)) { "Unsupported ZIP entry." }
            val output = File(root, path).canonicalFile
            require(output.toPath().startsWith(rootPath) && output.toPath() != rootPath)
            if (entry.isDirectory) {
                check(output.isDirectory || output.mkdirs()) { "The ZIP contains conflicting paths." }
            } else {
                output.parentFile?.mkdirs()
                require(output.createNewFile()) { "The ZIP contains duplicate paths." }
                remaining -= zip.getInputStream(entry).use { it.copyBounded(output, remaining) }
                if (entry.unixMode and 0b001001001 != 0) output.setExecutable(true, true)
            }
        }
    }
}

private fun InputStream.copyBounded(output: File, limit: Long): Long = output.outputStream().use { target ->
    var size = 0L
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        size += count
        require(size <= limit) { "The skill archive exceeds the size limit." }
        target.write(buffer, 0, count)
    }
    size
}
