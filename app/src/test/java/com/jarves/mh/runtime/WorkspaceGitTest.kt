package com.jarves.mh.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceGitTest {
    @Test
    fun parsesIndexAndTreeFlagsWhilePreservingLiteralPaths() {
        val status = parseWorkspaceGitStatus(
            "MM staged name.txt\u0000 M :(glob)*.txt\u0000?? nested/line\nbreak.js\u0000UU conflict.kt\u0000 M unfinished",
        )
        assertEquals(4, status.size)
        assertTrue(status.getValue("staged name.txt").staged)
        assertTrue(status.getValue("staged name.txt").modified)
        assertTrue(status.getValue(":(glob)*.txt").modified)
        assertTrue(status.getValue("nested/line\nbreak.js").untracked)
        assertTrue(status.getValue("conflict.kt").conflicted)
        assertFalse(status.getValue("conflict.kt").staged)
    }
}
