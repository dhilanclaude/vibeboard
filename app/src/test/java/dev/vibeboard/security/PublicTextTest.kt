// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The repository is public: comments, tests and docs say "the user" (or describe the case) and never name the owner or an internal branch (p3-...). */
class PublicTextTest {
    private val skip = setOf("PublicTextTest.kt")
    private val bad = Regex("""\b[Tt]he owner\b|\bowner's (decision|request|rule|report|case|layout|phone)|\bp3-[a-z0-9]+|\(branches? p""")

    @Test fun noOwnerAndNoInternalBranchNamesInSourcesTestsAndDocs() {
        val roots = listOf(File("src"), File("../docs"), File("../engine/src"), File("../engine-eval/src"))
        val hits = mutableListOf<String>()
        for (r in roots) r.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java", "md", "kts") && it.name !in skip }.forEach { f ->
            f.readLines().forEachIndexed { i, l -> if (bad.containsMatchIn(l)) hits += "${f.path}:${i + 1}" }
        }
        assertEquals(emptyList(), hits.take(20), "public text names the owner or an internal branch")
    }
}
