package com.jarves.mh.runtime

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SkillLibraryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun readsPortableMetadataAndPreservesReferences() {
        val root = temporary.newFolder()
        unpackSkillArchive(zip(
            "sample/SKILL.md" to "---\nname: sample\ndescription: >-\n  Read the reference.\n---\nUse references/token.txt.\n",
            "sample/references/token.txt" to "skill-marker",
        ), root)
        val directory = File(root, "sample")
        assertEquals("sample" to "Read the reference.", readSkill(directory))
        assertEquals("skill-marker", File(directory, "references/token.txt").readText())
    }

    @Test fun installsOnceAndPersistsScopeDisableAndRemoval() {
        val root = temporary.newFolder()
        val cache = temporary.newFolder()
        val archive = zip("test-skill/SKILL.md" to
            "---\nname: test-skill\ndescription: A test skill.\n---\nRead the reference.\n")
        val library = SkillLibrary(root, cache)
        library.stageZip { archive.inputStream() }.use { source ->
            library.install(source.choices.single(), source.source, "one")
            assertThrows(IllegalArgumentException::class.java) {
                library.install(source.choices.single(), source.source, "two")
            }
        }
        val reopened = SkillLibrary(root, cache)
        val installed = reopened.enabled("one").single()
        assertTrue(reopened.enabled("two").isEmpty())
        reopened.configure(installed, null, false)
        assertTrue(reopened.enabled("one").isEmpty())
        reopened.configure(reopened.installed().single(), null, true)
        assertEquals("test-skill", reopened.enabled("two").single().name)
        reopened.uninstall(reopened.installed().single())
        assertTrue(SkillLibrary(root, cache).installed().isEmpty())
    }

    @Test fun rejectsMalformedMetadataAndArchiveTraversal() {
        val root = temporary.newFolder()
        File(root, "SKILL.md").writeText("---\nname: ../escape\ndescription: invalid\n---\n")
        assertThrows(IllegalArgumentException::class.java) { readSkill(root) }
        assertThrows(IllegalArgumentException::class.java) {
            unpackSkillArchive(zip("../escaped.txt" to "outside"), root)
        }
        assertFalse(File(root.parentFile, "escaped.txt").exists())
    }

    @Test fun pinnedFolderImportExtractsOnlyTheRequestedDirectory() {
        val root = temporary.newFolder()
        unpackSkillArchive(zip(
            "repository-sha/README.md" to "skip",
            "repository-sha/skills/target/SKILL.md" to "keep",
            "repository-sha/skills/target/references/proof" to "keep",
        ), root, "skills/target")
        assertFalse(File(root, "repository-sha/README.md").exists())
        assertTrue(File(root, "repository-sha/skills/target/references/proof").isFile)
    }

    @Test fun sharedMcpConfigurationKeepsExistingServersAndRejectsCollisions() {
        val existing = """{"mcpServers":{"custom":{"command":"custom-tool"}}}"""
        val result = JSONObject(mergeSkillMcp(existing, "rea", JSONObject().put("command", "node")))
            .getJSONObject("mcpServers")
        assertEquals("custom-tool", result.getJSONObject("custom").getString("command"))
        assertEquals("node", result.getJSONObject("rea").getString("command"))
        assertThrows(IllegalStateException::class.java) {
            mergeSkillMcp(existing, "custom", JSONObject())
        }
    }

    @Test fun deepSeekUsesTheSdkInsertOverlay() {
        val settings = JSONArray(deepSeekSkillMcp("rea", JSONObject().put("command", "node")))
        val entry = settings.getJSONObject(0).getJSONArray("insert").getJSONObject(0)
        assertEquals("@deepseek-ai/dsh-mcp-client", entry.getString("name"))
        assertEquals("stdio", entry.getJSONObject("config").getString("transport"))
        assertEquals("rea", entry.getJSONObject("config").getString("serverName"))
    }

    private fun zip(vararg entries: Pair<String, String>): File {
        val target = temporary.newFile()
        ZipOutputStream(target.outputStream()).use { output ->
            for ((name, content) in entries) {
                output.putNextEntry(ZipEntry(name))
                output.write(content.toByteArray())
                output.closeEntry()
            }
        }
        return target
    }
}
