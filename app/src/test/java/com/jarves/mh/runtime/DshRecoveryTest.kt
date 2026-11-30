package com.jarves.mh.runtime

import com.jarves.mh.model.ProviderKind
import com.jarves.mh.model.ProviderProfile
import com.jarves.mh.ui.liveTail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DshRecoveryTest {
    private val interrupted = DshSdkRunResult(completed = false, failure = "", sawActivity = true)

    @Test
    fun `mid-turn exit after activity is resumed automatically`() {
        assertTrue(shouldAutoContinueDsh(interrupted, userStopped = false, continuesSoFar = 0))
    }

    @Test
    fun `auto-continue stops after the cap, on user stop, on errors and before any activity`() {
        assertFalse(shouldAutoContinueDsh(interrupted, userStopped = false, continuesSoFar = MAX_DSH_AUTO_CONTINUES))
        assertFalse(shouldAutoContinueDsh(interrupted, userStopped = true, continuesSoFar = 0))
        assertFalse(shouldAutoContinueDsh(interrupted.copy(failure = "HTTP 401"), userStopped = false, continuesSoFar = 0))
        assertFalse(shouldAutoContinueDsh(interrupted.copy(sawActivity = false), userStopped = false, continuesSoFar = 0))
        assertFalse(shouldAutoContinueDsh(interrupted.copy(completed = true), userStopped = false, continuesSoFar = 0))
    }

    @Test
    fun `interrupted runs that started a tool require explicit continuation`() {
        assertFalse(shouldAutoContinueDsh(interrupted.copy(sawToolActivity = true), userStopped = false, continuesSoFar = 0))
    }

    @Test
    fun `continuation prompt carries the original request`() {
        val prompt = dshContinuationPrompt("Build a todo app")
        assertTrue(prompt.contains("stopped unexpectedly"))
        assertTrue(prompt.endsWith("Build a todo app"))
    }

    @Test
    fun `settings raise the five minute stream idle limit for official and custom routes`() {
        val official = DshRouteMapper.forProfile(ProviderProfile(kind = ProviderKind.DEEPSEEK, model = "deepseek-v4-flash"))
        val officialYaml = buildDshSettings(official, ProviderProfile(kind = ProviderKind.DEEPSEEK, model = "deepseek-v4-flash"))
        assertTrue(officialYaml, officialYaml.contains("llm-deepseek:\n  streamIdleTimeoutMs: $DSH_STREAM_IDLE_TIMEOUT_MS"))

        val customProfile = ProviderProfile(kind = ProviderKind.OPENCODE_ZEN, model = "m")
        val customYaml = buildDshSettings(DshRouteMapper.forProfile(customProfile), customProfile)
        assertTrue(customYaml, customYaml.contains("      streamIdleTimeoutMs: $DSH_STREAM_IDLE_TIMEOUT_MS"))
    }

    @Test
    fun `live thinking shows the newest words`() {
        assertEquals("short text", liveTail("short   text", 20))
        val tail = liveTail("a".repeat(50) + " newest words", 14)
        assertTrue(tail, tail.startsWith("…") && tail.endsWith("newest words"))
    }
}
