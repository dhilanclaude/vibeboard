// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The project uses American spelling in everything the user sees. This test fails when a user-visible string Vibeboard wrote
 * (the vb_* string resources, and the string literals in dev/vibeboard and in the :llm module) contains a British form from
 * src/test/resources/american_spelling_words.txt. To fix it, edit the string, or let the conversion tool do it. It does not look
 * at lower-case identifier-like literals (keys, stored values), `${...}` parts, or strings that contain both spellings (search
 * keywords). Counter names, export fields and identifiers keep their old spelling on purpose; they are not user-visible.
 */
class AmericanSpellingTest {
    // unit tests run in the module directory (app/)
    private val appDir = File(".").absoluteFile.let { if (File(it, "src/main").isDirectory) it else File(it, "app") }.canonicalFile
    private val root = appDir.parentFile

    private val words: Map<String, String> = buildMap {
        File(appDir, "src/test/resources/american_spelling_words.txt").readLines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                val colon = line.indexOf(':')
                if (colon > 0 && '=' !in line) {
                    val (b, a) = line.substring(0, colon).split("/")
                    line.substring(colon + 1).trim().split(Regex("\\s+")).forEach { e ->
                        val end = if (e == "-") "" else e
                        put((b + end).lowercase(), (a + end).lowercase())
                    }
                } else if ('=' in line) put(line.substringBefore('=').trim().lowercase(), line.substringAfter('=').trim().lowercase())
            }
    }
    private val wordRe = Regex(
        "(?<![\\w./@$#:\\\\])(?<!--)(" + words.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) } + ")(?![\\w/=]|\\.\\w)",
        RegexOption.IGNORE_CASE,
    )
    private val templ = Regex("\\$\\{[^{}]*(?:\\{[^{}]*\\}[^{}]*)*\\}|\\$[A-Za-z_]\\w*")
    private val identLike = Regex("[a-z0-9_.:/#\\-]+")
    private val literal = Regex("\"((?:[^\"\\\\\\n]|\\\\.)*)\"")
    private val noLiterals = setOf("llm/src/main/java/dev/vibeboard/llm/Benchmark.kt")  // benchmark prompts are data

    private fun british(text: String): List<String> {
        val t = templ.replace(text, " ")
        return wordRe.findAll(t).map { it.value }.filter { w ->
            !Regex("(?<!\\w)" + Regex.escape(words.getValue(w.lowercase())) + "(?!\\w)", RegexOption.IGNORE_CASE).containsMatchIn(t)
        }.toList()
    }

    @Test fun wordListLoads() {
        assertTrue(words.size > 150, "word list has ${words.size} entries: wrong working directory?")
        assertEquals("color", words["colour"])
        assertEquals("centers", words["centres"])
        assertEquals("organization", words["organisation"])
    }

    @Test fun userVisibleStringsUseAmericanSpelling() {
        val bad = mutableListOf<String>()
        val res = File(appDir, "src/main/res/values/strings.xml").readText()
        for (m in Regex("<string\\b[^>]*\\bname=\"(vb_[^\"]*)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(res)) {
            val hits = british(m.groupValues[2].replace(Regex("<[^>]*>"), " "))
            if (hits.isNotEmpty()) bad += "string resource ${m.groupValues[1]}: $hits in \"${m.groupValues[2].take(80)}\""
        }
        val dirs = listOf(File(appDir, "src/main/java/dev/vibeboard"), File(root, "llm/src/main/java"))
        val sources = dirs.flatMap { d -> d.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
        assertTrue(sources.size > 20, "found ${sources.size} source files: wrong working directory?")
        for (f in sources) {
            if (f.relativeTo(root).path in noLiterals) continue
            f.readLines().forEachIndexed { i, line ->
                val s = line.trim()
                if (s.startsWith("//") || s.startsWith("*") || s.startsWith("/*")) return@forEachIndexed
                for (m in literal.findAll(line)) {
                    val body = m.groupValues[1]
                    if (identLike.matches(body)) continue
                    val hits = british(body)
                    if (hits.isNotEmpty()) bad += "${f.relativeTo(root).path}:${i + 1}: $hits in \"${body.take(80)}\""
                }
            }
        }
        assertTrue(bad.isEmpty(), "British spelling in user-visible text (use American; scripts/vibeboard_american.sh fixes it):\n" + bad.joinToString("\n"))
    }
}
