package io.github.hohojia886.pixeltweaks

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DocumentationExistenceTest {

    @Test
    fun testAllMarkdownDocumentsExist() {
        val docs = listOf(
            "Comments.md",
            "Logger.md",
            "README.md",
            "README_ZHT.md",
            "ChangeLogs.md",
            "CHANGELOG_ZHT.md",
        )
        docs.forEach { name ->
            val file = if (File(name).exists()) File(name) else File("../$name")
            assertTrue("$name must exist in project root", file.exists())
            assertTrue("$name must not be empty", file.length() > 0)
        }
    }
}
