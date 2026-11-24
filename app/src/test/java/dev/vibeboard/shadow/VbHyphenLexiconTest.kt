// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.CompoundLexicon
import dev.vibeboard.typing.VbTyping
import helium314.keyboard.latin.CapsMode
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import java.io.File
import java.util.Locale
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The phone's side of the hyphenated dictionary words (docs/engine-decoder.md, section "Hyphens"): the raw words the keyboard reads from its dictionary keep
 * the hyphenated ones, they survive the cache beside the lexicon's, and the decoder's compound lexicon is built from them. And the strip's case rule under
 * Shift and Caps Lock (section "The strip under Shift and Caps Lock"). Synthetic words.
 */
class VbHyphenLexiconTest {
    private val raw = listOf("the" to 222, "well" to 168, "known" to 150, "well-known" to 100, "T-shirt" to 104, "email" to 120, "e-mail" to 108,
        "vis-à-vis" to 95, "3-D" to 90, "NASA" to 130, "co-op" to 102)

    @Test fun theRawWordsKeepTheHyphenatedOnesAndTheLexiconDoesNot() {
        val kept = raw.filter { LexiconBuilder.keepsRaw(it.first) }.map { it.first }
        assertTrue("well-known" in kept && "T-shirt" in kept && "co-op" in kept, kept.toString())
        assertFalse("vis-à-vis" in kept || "3-D" in kept, kept.toString())
        val merged = LexiconBuilder.merge(kept.map { w -> raw.first { it.first == w } })
        assertTrue(merged.none { '-' in it.first }, "the decoder's lexicon has no hyphenated words")
        val hy = LexiconBuilder.hyphenated(raw)
        assertEquals(listOf("e-mail" to 108, "t-shirt" to 104, "co-op" to 102, "well-known" to 100), hy)
    }

    @Test fun theHyphenatedWordsSurviveTheCacheAndMakeTheCompoundLexicon() {
        val dir = createTempDirectory("hy").toFile()
        val f = File(dir, "decoder-hyphenated.bin")
        LexiconCache.write(f, "key1", LexiconBuilder.hyphenated(raw))
        val back = LexiconCache.read(f, "key1")
        assertNotNull(back)
        val lexicon = LexiconBuilder.toLexicon(LexiconBuilder.merge(raw.filter { LexiconBuilder.keepsRaw(it.first) }))
        val cl = CompoundLexicon.build(lexicon, back)
        assertNotNull(cl, "the app's compound lexicon exists")
        assertTrue(cl.isKnown("well-known") && cl.isKnown("t-shirt") && cl.isKnown("e-mail"))
        assertNotNull(cl.lpOf("well-known"), "a candidate for the run-on wellknown")
        assertEquals(null, cl.lpOf("e-mail"), "email is a word as typed: no candidate")
        dir.deleteRecursively()
    }

    private fun info(w: String, kind: Int = SuggestedWordInfo.KIND_CORRECTION) =
        SuggestedWordInfo(w, "", 100, kind, Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    /** the same entries (as the sources leave them, lower case or in a learned form) under the three shift states: the same words in the same order, only the case differs */
    @Test fun shiftChangesTheCaseOfEveryEntryNotTheEntries() {
        val base = listOf(info("hel", SuggestedWordInfo.KIND_TYPED), info("hello"), info("help"), info("iPhone"), info("LLMs"), info("hell"),
            info("brb", SuggestedWordInfo.KIND_SHORTCUT))
        fun shown(mode: CapsMode) = base.toMutableList().also { VbTyping.applyShiftCase(it, mode, Locale.ENGLISH) }.map { it.word }
        assertEquals(listOf("hel", "hello", "help", "iPhone", "LLMs", "hell", "brb"), shown(CapsMode.OFF))
        assertEquals(listOf("hel", "Hello", "Help", "iPhone", "LLMs", "Hell", "brb"), shown(CapsMode.MANUAL))
        assertEquals(listOf("hel", "Hello", "Help", "iPhone", "LLMs", "Hell", "brb"), shown(CapsMode.AUTO))
        assertEquals(listOf("hel", "HELLO", "HELP", "IPHONE", "LLMS", "HELL", "brb"), shown(CapsMode.MANUAL_LOCKED))
        for (m in CapsMode.values()) assertEquals(shown(CapsMode.OFF).map { it.lowercase() }, shown(m).map { it.lowercase() }, "same entries, same order: $m")
        // predictions (index 0 shown): Caps Lock puts every entry in capitals; duplicates the case makes are merged
        val p = mutableListOf(info("the"), info("The"), info("they"))
        VbTyping.applyShiftCase(p, CapsMode.MANUAL_LOCKED, Locale.ENGLISH, 0)
        assertEquals(listOf("THE", "THEY"), p.map { it.word })
    }

    @Test fun shiftAtTheWordStartKeepsTheLowerCaseRanking() {
        assertTrue(VbTyping.mustKeepLowercase("hel", CapsMode.OFF))
        assertTrue(VbTyping.mustKeepLowercase("Hel", CapsMode.MANUAL), "the shifted first letter is the shift state's")
        assertTrue(VbTyping.mustKeepLowercase("Hel", CapsMode.AUTO))
        assertFalse(VbTyping.mustKeepLowercase("HeL", CapsMode.MANUAL), "a capital the user typed inside the word")
        assertFalse(VbTyping.mustKeepLowercase("Hel", CapsMode.OFF), "a typed capital without Shift (resumed word): as typed")
        assertFalse(VbTyping.mustKeepLowercase("HEL", CapsMode.MANUAL_LOCKED))
    }
}
