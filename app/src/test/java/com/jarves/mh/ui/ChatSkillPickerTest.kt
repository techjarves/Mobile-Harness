package com.jarves.mh.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatSkillPickerTest {
    @Test fun slashOpensThePickerAndAcceptsSkillQueries() {
        assertEquals("", slashSkillQuery("/"))
        assertEquals("react-best", slashSkillQuery("/react-best"))
        assertEquals("REA", slashSkillQuery("/REA"))
    }

    @Test fun pathsAndMessagesRemainOrdinaryDraftText() {
        assertNull(slashSkillQuery("/workspace/project"))
        assertNull(slashSkillQuery("Read /workspace/project"))
        assertNull(slashSkillQuery("/custom command"))
    }
}
