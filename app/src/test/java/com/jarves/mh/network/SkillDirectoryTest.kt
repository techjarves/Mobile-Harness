package com.jarves.mh.network

import org.junit.Assert.assertEquals
import org.junit.Test

class SkillDirectoryTest {
    @Test fun parsesLeaderboardPagesAndStopsAtTheEnd() {
        val first = SkillDirectory.parsePage(
            """
            {"page":0,"hasMore":true,"skills":[
              {"source":"vercel-labs/skills","skillId":"find-skills","name":"Find Skills"},
              {"source":"vercel-labs/skills","skillId":"find-skills","name":"Duplicate"},
              {"source":"provider.com","skillId":"non-github","name":"Non-GitHub"}
            ]}
            """.trimIndent(),
            requestedPage = 0,
        )
        val last = SkillDirectory.parsePage(
            """{"page":1,"hasMore":false,"skills":[]}""",
            requestedPage = 1,
        )
        assertEquals(listOf("vercel-labs/skills/find-skills"), first.skills.map { it.id })
        assertEquals(1, first.nextPage)
        assertEquals(null, last.nextPage)
    }

    @Test fun mapsPublicGithubResultsAndDropsDuplicatesAndInvalidSources() {
        val results = SkillDirectory.parse(
            """
            {"skills":[
              {"id":"vercel-labs/skills/find-skills","name":"Find Skills","source":"vercel-labs/skills"},
              {"id":"vercel-labs/skills/find-skills","name":"find-skills","source":"vercel-labs/skills"},
              {"id":"owner/../skill","name":"skill","source":"owner/.."},
              {"id":"another-owner/skills/unrelated","name":"unrelated","source":"owner/skills"},
              {"id":"owner/skills/../../unrelated","name":"skill","source":"owner/skills"},
              {"id":"owner/skills/test-kit","name":"Test Kit","source":"owner/skills"}
            ]}
            """.trimIndent(),
        )
        assertEquals(listOf("Find Skills", "Test Kit"), results.map { it.name })
        assertEquals("https://github.com/vercel-labs/skills", results.first().githubUrl)
        assertEquals("find-skills", results.first().slug)
    }
}
