package com.jarves.mh.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitCommitAndPushScriptTest {
    @get:Rule val temp = TemporaryFolder()

    private fun run(dir: File, vararg command: String, env: Map<String, String> = emptyMap()): Pair<Int, String> {
        val process = ProcessBuilder(*command).directory(dir).redirectErrorStream(true)
            .apply { environment().putAll(env) }.start()
        val output = process.inputStream.bufferedReader().readText()
        return process.waitFor() to output
    }

    @Test
    fun `script commits with a quoted message and pushes to origin`() {
        assumeTrue(File("/usr/bin/git").canExecute() && File("/bin/bash").canExecute())
        val remote = temp.newFolder("remote.git")
        run(remote, "git", "init", "--bare", "-q")
        val work = temp.newFolder("work")
        run(work, "git", "init", "-q")
        run(work, "git", "remote", "add", "origin", remote.absolutePath)
        File(work, "hello.txt").writeText("hi")
        val script = File(temp.root, "push.sh").apply {
            writeText(gitCommitAndPushScript("Fix: it's \"quoted\" \$(rm -rf /)", "/nonexistent/gh"))
        }
        val isolated = mapOf("HOME" to temp.root.absolutePath, "GIT_CONFIG_NOSYSTEM" to "1")
        val (exit, output) = run(work, "/bin/bash", script.absolutePath, env = isolated)
        assertEquals(output, 0, exit)
        val (_, log) = run(remote, "git", "log", "--all", "--format=%s")
        assertEquals("Fix: it's \"quoted\" \$(rm -rf /)", log.trim())

        val (secondExit, secondOutput) = run(work, "/bin/bash", script.absolutePath, env = isolated)
        assertEquals(secondOutput, 0, secondExit)
        assertTrue(secondOutput.contains("Nothing new to commit."))
    }
}
