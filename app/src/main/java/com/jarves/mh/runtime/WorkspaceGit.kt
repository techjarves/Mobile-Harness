package com.jarves.mh.runtime

import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

data class WorkspaceGitStatus(val index: Char, val workTree: Char) {
    val untracked: Boolean get() = index == '?' && workTree == '?'
    val conflicted: Boolean get() = index == 'U' || workTree == 'U' ||
        (index == workTree && index in listOf('A', 'D'))
    val staged: Boolean get() = !untracked && !conflicted && index != ' '
    val modified: Boolean get() = !untracked && !conflicted && workTree != ' '
}

data class WorkspaceGitDiff(
    val path: String,
    val loading: Boolean = true,
    val staged: String = "",
    val working: String = "",
    val truncated: Boolean = false,
    val failed: Boolean = false,
)

/** Porcelain v1 -z with renames disabled. Only complete NUL-terminated records count. */
internal fun parseWorkspaceGitStatus(output: String): Map<String, WorkspaceGitStatus> = buildMap {
    var cursor = 0
    while (cursor < output.length) {
        val end = output.indexOf('\u0000', cursor)
        if (end < 0) break
        val record = output.substring(cursor, end)
        if (record.length >= 4 && record[2] == ' ' && record.take(2) != "!!") {
            put(record.substring(3), WorkspaceGitStatus(record[0], record[1]))
        }
        cursor = end + 1
    }
}

internal class WorkspaceGit(private val installer: RuntimeInstaller, private val cache: File) {
    suspend fun status(workspace: File, guestPath: String): Map<String, WorkspaceGitStatus> {
        val output = git(
            workspace, guestPath, listOf(
                "status", "--porcelain=v1", "-z", "--no-renames", "--untracked-files=all", "--ignore-submodules=all",
            ), 1024 * 1024,
        )
        check(!output.truncated) { "Git status exceeds the file-list limit." }
        return parseWorkspaceGitStatus(output.text)
    }

    suspend fun diff(workspace: File, guestPath: String, path: String, status: WorkspaceGitStatus): WorkspaceGitDiff {
        val options = listOf("diff", "--no-color", "--no-ext-diff", "--no-textconv")
        val index = if (status.staged) {
            git(workspace, guestPath, options + listOf("--cached", "--", path), 64 * 1024)
        } else Output("")
        val tree = when {
            status.untracked -> git(
                workspace, guestPath, options + listOf("--no-index", "--", "/dev/null", path), 64 * 1024, setOf(0, 1),
            )
            status.modified || status.conflicted -> git(workspace, guestPath, options + listOf("--", path), 64 * 1024)
            else -> Output("")
        }
        return WorkspaceGitDiff(
            path = path, loading = false, staged = index.text, working = tree.text,
            truncated = index.truncated || tree.truncated,
        )
    }

    private data class Output(val text: String, val truncated: Boolean = false)

    private suspend fun git(
        workspace: File,
        guestPath: String,
        arguments: List<String>,
        limit: Int,
        allowedExits: Set<Int> = setOf(0),
    ): Output {
        val runtime = installer.installedRuntime()
        val log = File.createTempFile("workspace-git-", ".log", cache)
        try {
            val process = installer.process(
                runtime.proot, runtime.rootfs, workspace,
                mapOf("GIT_TERMINAL_PROMPT" to "0", "GIT_OPTIONAL_LOCKS" to "0"),
                listOf("/usr/bin/git", "--literal-pathspecs", "-c", "core.fsmonitor=false") + arguments,
                guestWorkspacePath = guestPath, outputFile = log,
            )
            try {
                process.outputStream.close()
                val result = withTimeoutOrNull(12_000L) {
                    while (process.isAlive && log.length() <= limit) delay(40)
                    if (log.length() > limit) {
                        process.destroyForcibly()
                        Output(readPreview(log, limit), truncated = true)
                    } else {
                        check(process.waitFor() in allowedExits) { "Git could not read workspace changes." }
                        Output(readPreview(log, limit), log.length() > limit)
                    }
                }
                return checkNotNull(result) { "Git did not finish reading workspace changes." }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally {
            log.delete()
        }
    }

    private fun readPreview(file: File, limit: Int): String = file.inputStream().use { source ->
        val bytes = ByteArray(limit)
        var read = 0
        while (read < bytes.size) {
            val count = source.read(bytes, read, bytes.size - read)
            if (count < 0) break
            read += count
        }
        bytes.decodeToString(0, read)
    }
}
