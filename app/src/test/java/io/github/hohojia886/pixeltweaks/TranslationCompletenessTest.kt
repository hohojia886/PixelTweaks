package io.github.hohojia886.pixeltweaks

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TranslationCompletenessTest {

    @Test
    fun testAllLanguagesHaveAllStringKeys() {
        val resDir = File("src/main/res")
        if (!resDir.exists()) {
            println("Resource directory not found relative to working directory")
            return
        }

        val baseStringsFile = File(resDir, "values/strings.xml")
        assertTrue("Base strings.xml must exist", baseStringsFile.exists())

        val baseKeys = extractStringKeys(baseStringsFile)
        assertTrue("Base keys must not be empty", baseKeys.isNotEmpty())

        val langDirs = resDir.listFiles { file ->
            file.isDirectory && file.name.startsWith("values-")
        } ?: emptyArray()

        val missingKeysMap = mutableMapOf<String, MutableList<String>>()
        val extraKeysMap = mutableMapOf<String, MutableList<String>>()

        langDirs.forEach { langDir ->
            val langStringsFile = File(langDir, "strings.xml")
            if (langStringsFile.exists()) {
                val langKeys = extractStringKeys(langStringsFile)
                val missing = baseKeys.filter { it !in langKeys }
                if (missing.isNotEmpty()) {
                    missingKeysMap[langDir.name] = missing.toMutableList()
                }
                val extra = langKeys.filter { it !in baseKeys }
                if (extra.isNotEmpty()) {
                    extraKeysMap[langDir.name] = extra.toMutableList()
                }
            }
        }

        if (missingKeysMap.isNotEmpty() || extraKeysMap.isNotEmpty()) {
            val failureMsg = buildString {
                if (missingKeysMap.isNotEmpty()) {
                    appendLine("Missing translation keys found in language resources:")
                    missingKeysMap.forEach { (lang, missing) ->
                        appendLine("  Language [$lang] missing (${missing.size}) keys: $missing")
                    }
                }
                if (extraKeysMap.isNotEmpty()) {
                    appendLine("Stale extra keys found in language resources:")
                    extraKeysMap.forEach { (lang, extra) ->
                        appendLine("  Language [$lang] has (${extra.size}) extra keys: $extra")
                    }
                }
            }
            assertTrue(failureMsg, missingKeysMap.isEmpty() && extraKeysMap.isEmpty())
        }
    }

    private fun extractStringKeys(file: File): Set<String> {
        val keys = mutableSetOf<String>()
        val regex = Regex("""<string\s+name="([^"]+)"""")
        file.forEachLine { line ->
            val match = regex.find(line)
            if (match != null) {
                keys.add(match.groupValues[1])
            }
        }
        return keys
    }
}
