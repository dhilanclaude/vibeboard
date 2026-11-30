// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.personal.Boundary
import dev.vibeboard.engine.predict.AssetFollowers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The starters shipped with the app (assets/starters-en.txt) are what the bundled n-gram gives at a sentence start: the file is checked against the n-gram itself, so that a new n-gram asset
 * cannot leave a stale list behind. Also the file format, and that the list is a sensible handful of ordinary words.
 */
class StarterTableTest {
    private val assets = File("src/main/assets")

    /** the n-gram's followers of the sentence start, as the strip's table asks for them (AssetFollowers.top at the sentence boundary), words only, the best 24 */
    private fun fromNgram(): List<String> {
        val asset = File(assets, "ngram-en.bin").inputStream().use { NgramAsset.read(it) }
        return AssetFollowers(asset).top(Boundary.forNgram(listOf(Boundary.marker(Boundary.SENTENCE))), 15, 25)
            .filter { w -> w.isNotEmpty() && w.all { it.isLetter() || it == '\'' } }.take(ShippedStarters.COUNT)
    }

    @Test fun theShippedFileEqualsWhatTheNgramGives() {
        val shipped = ShippedStarters.parse(File(assets, ShippedStarters.ASSET).readLines().asSequence())
        assertEquals(fromNgram(), shipped, "regenerate assets/starters-en.txt from assets/ngram-en.bin (see the header of the file)")
    }

    @Test fun theListIsAHandfulOfOrdinaryLowerCaseWords() {
        val shipped = ShippedStarters.parse(File(assets, ShippedStarters.ASSET).readLines().asSequence())
        assertEquals(ShippedStarters.COUNT, shipped.size)
        assertTrue(shipped.all { it == it.lowercase() && it.length in 1..12 })
        assertEquals(shipped.size, shipped.toSet().size, "no word twice")
        assertTrue("the" in shipped && "i" in shipped, "the most common sentence starts are there: $shipped")
    }

    @Test fun theFormatIgnoresCommentsBlankLinesAndOddEntries() {
        assertEquals(listOf("the", "i", "don't"), ShippedStarters.parse(sequenceOf("# header", "the", "", "  i  # trailing", "don't", "12", "a-b", "x y")))
    }
}
