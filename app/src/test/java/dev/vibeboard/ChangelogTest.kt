// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * CHANGELOG.md is merged with git's union driver (.gitattributes), so two branches that add a bullet at the same place never conflict, but the driver can keep a line twice and leave stray
 * blank lines or a marker behind. This test makes the gate fail on exactly those leftovers; the fix is to delete the second copy.
 */
class ChangelogTest {
    // unit tests run in the module directory (app/)
    private val appDir = File(".").absoluteFile.let { if (File(it, "src/main").isDirectory) it else File(it, "app") }.canonicalFile
    private val file = File(appDir.parentFile, "CHANGELOG.md")

    private fun lines(): List<String> {
        assertTrue(file.isFile, "CHANGELOG.md not found at $file: wrong working directory?")
        return file.readLines()
    }

    @Test fun noBulletAppearsTwice() {
        val seen = HashMap<String, Int>()
        val dups = lines().withIndex().filter { (_, l) -> l.trimStart().startsWith("- ") || l.trimStart().startsWith("* ") }
            .mapNotNull { (i, l) -> val first = seen.putIfAbsent(l.trim(), i + 1); if (first != null) "line ${i + 1} repeats line $first: ${l.trim().take(80)}" else null }
        assertTrue(dups.isEmpty(), "duplicate bullets (a union merge kept both copies):\n" + dups.joinToString("\n"))
    }

    @Test fun noMergeMarkersAndNoDoubledBlankLines() {
        val ls = lines()
        val markers = ls.withIndex().filter { (_, l) -> l.startsWith("<<<<<<<") || l.startsWith("=======") || l.startsWith(">>>>>>>") }.map { (i, _) -> "marker at line ${i + 1}" }
        val blanks = ls.withIndex().filter { (i, l) -> i > 0 && l.isBlank() && ls[i - 1].isBlank() }.map { (i, _) -> "doubled blank line at ${i + 1}" }
        assertTrue(markers.isEmpty() && blanks.isEmpty(), (markers + blanks).joinToString("\n"))
    }
}
