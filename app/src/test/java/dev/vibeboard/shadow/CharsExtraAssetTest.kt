// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** assets/chars-extra-en.txt: the strings the decoder's character model learns from besides the dictionary (docs/engine-decoder.md section 14). */
class CharsExtraAssetTest {
    private val lines = File("src/main/assets/${DecoderShadow.CHARS_EXTRA_ASSET}").readLines()

    @Test fun theListHasTheShapeTheLoaderExpects() {
        assertTrue(lines.size in 5000..9000, "${lines.size} strings")
        val shape = Regex("^[a-z]+('[a-z]+)?$")
        assertTrue(lines.all { shape.matches(it) && it.length <= 24 }, "one string per line, a-z with at most one inner apostrophe")
        assertEquals(lines.size, lines.toSet().size, "no duplicates")
        assertTrue(File("src/main/assets/${DecoderShadow.CHARS_EXTRA_ASSET}").length() < 100_000, "a small asset")
    }

    @Test fun theNoticeNamesTheAssetAndItsSources() {
        val notice = File("src/main/assets/ngram-en.NOTICE.txt").readText()
        assertTrue("chars-extra-en.txt" in notice && "oasst1" in notice && "hh-rlhf" in notice)
    }
}
