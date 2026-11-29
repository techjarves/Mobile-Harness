package com.jarves.mh.runtime

import com.jarves.mh.ui.formatAntigravityModelName
import com.jarves.mh.ui.parseAntigravityModelList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravitySignInFixesTest {
    @Test
    fun knownOlderAntigravityVersionsReceiveThePinnedUpdate() {
        org.junit.Assert.assertTrue(isBelowAntigravityMinimum("1.1.27"))
        org.junit.Assert.assertTrue(isBelowAntigravityMinimum("1.5.9"))
        org.junit.Assert.assertFalse(isBelowAntigravityMinimum("1.5.20"))
        org.junit.Assert.assertFalse(isBelowAntigravityMinimum("1.5.21"))
        org.junit.Assert.assertFalse(isBelowAntigravityMinimum("1.10.0"))
    }

    @Test
    fun `license picker listing Google AI Pro is not a finished sign-in`() {
        val screen = "Antigravity CLI\nLicenses are provided by your organisation admin.\n" +
            "Select available license:\n> Google AI Pro (my-project)\n  Free tier"
        assertFalse(isSignedInScreen(screen))
    }

    @Test
    fun `main screen after the license picker counts as signed in`() {
        val screen = "Select available license:\n> Google AI Pro\n" +
            "Antigravity CLI · signed in as someone@example.com\n? for shortcuts"
        assertTrue(isSignedInScreen(screen))
    }

    @Test
    fun `plain main screen without a license step still counts as signed in`() {
        assertTrue(isSignedInScreen("Antigravity CLI\nGoogle AI Ultra\n"))
        assertTrue(isSignedInScreen("? for shortcuts"))
    }

    @Test
    fun `ineligible account is never treated as signed in`() {
        assertFalse(isSignedInScreen("Account ineligible: region not supported\n? for shortcuts"))
    }

    @Test
    fun `quota error is not hidden behind an auth line in the log tail`() {
        val message = antigravityFriendlyError(
            "Error: RESOURCE_EXHAUSTED: Quota exhausted for model gemini-3.1-pro-high",
            "[Auth Error] token refresh scheduled",
        )
        assertTrue(message, message.contains("quota", ignoreCase = true))
        assertTrue(message != ANTIGRAVITY_SIGN_IN_MESSAGE)
    }

    @Test
    fun `unavailable model asks to pick another model instead of signing in`() {
        val message = antigravityFriendlyError(
            "\"gemini-3.6-flash-low\" is no longer available. Please use the /model command to select a valid model.",
            "Authentication required. Please visit the URL to sign in.",
        )
        assertTrue(message, message.contains("model", ignoreCase = true))
        assertTrue(message != ANTIGRAVITY_SIGN_IN_MESSAGE)
    }

    @Test
    fun `generic auth text in the log tail alone does not sign the user out`() {
        val message = antigravityFriendlyError("exit status 1", "[Auth Error] not logged in")
        assertTrue(message != ANTIGRAVITY_SIGN_IN_MESSAGE)
    }

    @Test
    fun `agy's definitive auth message in the log tail still asks for sign in`() {
        val message = antigravityFriendlyError(
            "exit status 1",
            "Error: authentication required. Run 'agy' to log in, then retry.",
        )
        assertEquals(ANTIGRAVITY_SIGN_IN_MESSAGE, message)
    }

    @Test
    fun `model names are formatted without a fixed table`() {
        assertEquals("Gemini 3.8 Flash (High)", formatAntigravityModelName("gemini-3.8-flash-high"))
        assertEquals("Gemini 3.8 Flash", formatAntigravityModelName("gemini-3.8-flash-medium"))
        assertEquals("Gemini 4 Argon", formatAntigravityModelName("gemini-4-argon"))
        assertEquals("Claude Sonnet 4.6", formatAntigravityModelName("claude-sonnet-4-6"))
        assertEquals("Claude Opus 5.5 (Thinking)", formatAntigravityModelName("claude-opus-5-5-thinking"))
        assertEquals("GPT OSS 120B", formatAntigravityModelName("gpt-oss-120b-medium"))
        assertEquals("Gemini 3.1 Pro (Low)", formatAntigravityModelName("gemini-3.1-pro-low"))
    }

    @Test
    fun `model list parser accepts bullets headers and parenthesised ids`() {
        val output = """
            Fetching available models...
            Available models:
            * gemini-4-argon-high    Gemini 4 Argon (High)
            - gemini-3.8-flash-medium
            • Claude Sonnet 5.5 (claude-sonnet-5-5)
            > gpt-oss-120b-medium
            gemini-3.8-flash-medium
            Error: none
        """.trimIndent()
        assertEquals(
            listOf("gemini-4-argon-high", "gemini-3.8-flash-medium", "claude-sonnet-5-5", "gpt-oss-120b-medium"),
            parseAntigravityModelList(output.lineSequence()),
        )
    }
}
