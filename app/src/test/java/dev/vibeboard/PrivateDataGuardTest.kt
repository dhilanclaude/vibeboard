// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The repository is meant to be public. Nothing derived from the maintainer's own typing, devices or development machines belongs in it:
 * no storage bucket or machine names, no host paths, no export file names, no device model. This test fails when one of those patterns
 * appears in the docs, the sources or the string resources (third-party code and build output are not looked at). The patterns are
 * written in pieces so that this file does not match itself.
 */
class PrivateDataGuardTest {
    private val appDir = File(".").absoluteFile.let { if (File(it, "src/main").isDirectory) it else File(it, "app") }.canonicalFile
    private val root = appDir.parentFile

    private val patterns: List<Pair<String, Regex>> = listOf(
        "storage bucket" to Regex("spot" + "-batch"),
        "storage path" to Regex("g" + "s://"),
        "development machine" to Regex("\\bvb" + "(dev|emu\\w*|fix\\w*)\\b"),
        "export file name" to Regex("[Ee]xport 20" + "2\\d-"),
        "export file name" to Regex("\\.json\\.gz\\b.*20" + "2\\d-\\d\\d-\\d\\d"),
        "device model" to Regex("Pixel" + " \\d"),
        "device model" to Regex("Tensor" + " G\\d"),
        "host path" to Regex("/home/" + "claude"),
        "host path" to Regex("claude" + "-stuff"),
        "host path" to Regex("runs/" + "vibeboard"),
    )

    private val scanned = setOf("kt", "java", "xml", "md", "txt", "kts", "gradle", "sh")
    private val skipDirs = setOf("build", "third_party", ".git", ".gradle")

    private fun files(): List<File> {
        val tops = listOf("app/src", "engine/src", "engine-eval/src", "llm/src", "docs", "tools").map { File(root, it) } +
            listOf("README.md", "PRIVACY.md", "NOTICE", "CONTRIBUTING.md", "AI_USAGE.md").map { File(root, it) }
        return tops.filter { it.exists() }.flatMap { t ->
            t.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && (it.extension in scanned || it.name == "NOTICE") }.toList()
        }.filter { it.name != "PrivateDataGuardTest.kt" }
    }

    @Test fun patternsMatchWhatTheyShould() {
        // the guard itself must work: a sample of each kind of text it is meant to catch
        val bucket = "gs" + "://spot" + "-batch-1/results"
        val hits = patterns.filter { (_, re) -> re.containsMatchIn(bucket) }
        assertTrue(hits.size == 2, "bucket text matched by ${hits.map { it.first }}")
        assertTrue(patterns.any { (_, re) -> re.containsMatchIn("worked on VM vb" + "dev today") })
        assertTrue(patterns.any { (_, re) -> re.containsMatchIn("4 on a Pixel" + " 8") })
        assertTrue(patterns.any { (_, re) -> re.containsMatchIn("the export 2026" + "-11-23c") })
        assertTrue(patterns.none { (_, re) -> re.containsMatchIn("the keyboard view's pixel grid, a Pixel launcher") })
    }

    @Test fun noPrivateDataInTheRepository() {
        val all = files()
        assertTrue(all.size > 100, "found ${all.size} files: wrong working directory?")
        val bad = mutableListOf<String>()
        for (f in all) f.readLines().forEachIndexed { i, line ->
            for ((what, re) in patterns) if (re.containsMatchIn(line)) bad += "${f.relativeTo(root).path}:${i + 1}: $what: \"${line.trim().take(80)}\""
        }
        assertTrue(bad.isEmpty(), "private data in the repository (remove it; a public justification belongs in its place):\n" + bad.joinToString("\n"))
    }
}
