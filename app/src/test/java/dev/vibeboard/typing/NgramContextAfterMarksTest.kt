// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.NgramContextUtils
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The previous words the suggestions and the key prior read after punctuation: mid-sentence marks (comma, colon, semicolon, a closing bracket or quote) continue the
 * sentence, so the word before them is the context; a sentence terminator ends it. The stock code returned no context after a comma, so nothing was predicted there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class NgramContextAfterMarksTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private fun words(text: String, n: Int = 1): List<String> =
        NgramContextUtils.getNgramContextFromNthPreviousWord(text, Settings.getValues().mSpacingAndPunctuations, n).extractPrevWordsContextArray().toList()

    @Test fun aCommaContinuesTheSentence() {
        assertEquals(listOf("the", "station"), words("we met at the station, ").takeLast(2))
        assertEquals(listOf("the", "station"), words("we met at the station,").takeLast(2))
        assertEquals("station", words("we met at the station, wor", 2).last(), "a word being typed after the comma")
    }

    @Test fun aColonASemicolonAndClosingMarksContinueTheSentence() {
        for (mark in listOf(":", ";", ",", ")", "\"", "),", "\")")) assertEquals("station", words("we met at the station$mark ").last(), mark)
        assertEquals("hello", words("we said \"hello\" ").last())
        assertEquals("station", words("we met (at the station) ").last())
    }

    @Test fun aSentenceTerminatorStillEndsTheSentence() {
        for (text in listOf("we met at the station. ", "we met at the station? ", "we met at the station! ", "we met at the station.) ", "we met at the station.\n"))
            assertEquals(NgramContext.BEGINNING_OF_SENTENCE_TAG, words(text).last(), text)
    }

    @Test fun aPlainWordAndMarksWithNothingBeforeAreAsBefore() {
        assertEquals("station", words("we met at the station ").last())
        assertTrue(words(", ").none { it == "," }, "no word before a lone comma")
        assertTrue(words("a- ").none { it == "a-" }, "a word ending in a connector is no context")
    }
}
