package com.jarves.mh.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyntaxHighlighterTest {
    private val palette = CodePalette.Dark

    private fun colorAt(text: androidx.compose.ui.text.AnnotatedString, index: Int) =
        text.spanStyles.lastOrNull { index >= it.start && index < it.end }?.item?.color

    @Test
    fun `kotlin keywords strings and comments are coloured and text is unchanged`() {
        val line = "val name = \"hi\" // note"
        val (styled, _) = highlightLine(line, CodeLanguage.C_LIKE, palette)
        assertEquals(line, styled.text)
        assertEquals(palette.keyword, colorAt(styled, 0))
        assertEquals(palette.string, colorAt(styled, line.indexOf('"')))
        assertEquals(palette.comment, colorAt(styled, line.indexOf("//")))
    }

    @Test
    fun `block comments carry across lines`() {
        val lines = listOf("/* start", "still comment", "end */ val x = 1")
        val styled = highlightCode(lines, CodeLanguage.C_LIKE, palette)!!
        assertEquals(palette.comment, colorAt(styled[1], 0))
        assertEquals(palette.keyword, colorAt(styled[2], lines[2].indexOf("val")))
        styled.forEachIndexed { i, s -> assertEquals(lines[i], s.text) }
    }

    @Test
    fun `json keys differ from string values`() {
        val line = "  \"name\": \"value\","
        val (styled, _) = highlightLine(line, CodeLanguage.JSON, palette)
        assertEquals(palette.property, colorAt(styled, line.indexOf("\"name")))
        assertEquals(palette.string, colorAt(styled, line.indexOf("\"value")))
    }

    @Test
    fun `python hash comment and shell variables`() {
        val (py, _) = highlightLine("def f(): # hi", CodeLanguage.PYTHON, palette)
        assertEquals(palette.keyword, colorAt(py, 0))
        assertEquals(palette.comment, colorAt(py, py.text.indexOf('#')))
        val (sh, _) = highlightLine("echo \$HOME", CodeLanguage.SHELL, palette)
        assertEquals(palette.property, colorAt(sh, sh.text.indexOf('$')))
    }

    @Test
    fun `markup tags and attributes`() {
        val line = "<a href=\"x\">link</a>"
        val (styled, _) = highlightLine(line, CodeLanguage.MARKUP, palette)
        assertEquals(line, styled.text)
        assertEquals(palette.keyword, colorAt(styled, 1))
        assertEquals(palette.property, colorAt(styled, line.indexOf("href")))
    }

    @Test
    fun `plain and very long files are not highlighted`() {
        assertNull(highlightCode(listOf("x"), CodeLanguage.PLAIN, palette))
        assertNull(highlightCode(List(MAX_HIGHLIGHTED_LINES + 1) { "x" }, CodeLanguage.C_LIKE, palette))
        assertTrue(CodeLanguage.fromFileName("build.gradle.kts") == CodeLanguage.C_LIKE)
        assertTrue(CodeLanguage.fromFileName("Dockerfile") == CodeLanguage.SHELL)
    }

    @Test
    fun `unterminated string and odd input never throw`() {
        listOf("\"open", "'", "`", "a\\", "@", "$", "<", "<!-- x", "0x1F", "\$ {").forEach { line ->
            CodeLanguage.entries.forEach { lang -> assertEquals(line, highlightLine(line, lang, palette).first.text) }
        }
    }
}
