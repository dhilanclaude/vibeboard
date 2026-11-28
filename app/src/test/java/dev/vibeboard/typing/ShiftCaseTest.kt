// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.latin.CapsMode
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What decides the case of the next-word predictions: the text asks for a capital, Shift and Caps Lock only set the case of the same words. */
class ShiftCaseTest {
    private fun words(vararg w: String) = SuggestedWords(ArrayList(w.map { SuggestedWordInfo(it, "", 100, SuggestedWordInfo.KIND_PREDICTION, Dictionary.PhonyDictionary("null"),
        SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE) }), null, null, false, false, false, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
    private fun inCase(mode: CapsMode, vararg w: String) = VbTyping.predictionsInCase(words(*w), mode, Locale.ENGLISH).suggestedWordInfoList.map { it.word }

    @Test fun onlyTheTextsAutomaticCapitalAsksForASentenceStart() {
        assertFalse(VbTyping.textAsksCapital(0))
        assertTrue(VbTyping.textAsksCapital(android.text.TextUtils.CAP_MODE_SENTENCES))
    }

    @Test fun theCaseOfTheSameWordsInTheSameOrder() {
        val w = arrayOf("looks", "should", "seems")
        assertEquals(listOf("looks", "should", "seems"), inCase(CapsMode.OFF, *w))
        assertEquals(listOf("Looks", "Should", "Seems"), inCase(CapsMode.MANUAL, *w))
        assertEquals(listOf("Looks", "Should", "Seems"), inCase(CapsMode.AUTO, *w))
        assertEquals(listOf("LOOKS", "SHOULD", "SEEMS"), inCase(CapsMode.MANUAL_LOCKED, *w))
        assertEquals(listOf("LOOKS", "SHOULD", "SEEMS"), inCase(CapsMode.AUTO_LOCKED, *w))
    }

    @Test fun aLearnedCapitalFormIsAFormNotADifferentWordOrOrder() {
        // a word the user always capitalizes may show capitalized with Shift off; the words and their order are the same under every shift state
        val w = arrayOf("GPU", "should", "seems")
        val off = inCase(CapsMode.OFF, *w)
        assertEquals(listOf("GPU", "should", "seems"), off)
        for (m in listOf(CapsMode.MANUAL, CapsMode.MANUAL_LOCKED)) assertEquals(off.map { it.lowercase() }, inCase(m, *w).map { it.lowercase() })
    }

    @Test fun aWordWithItsOwnCapitalsKeepsItUnderShiftAndEveryWordIsCapitalUnderCapsLock() {
        assertEquals(listOf("iPhone", "Should", "I"), inCase(CapsMode.MANUAL, "iPhone", "should", "I"))
        assertEquals(listOf("IPHONE", "SHOULD", "I"), inCase(CapsMode.MANUAL_LOCKED, "iPhone", "should", "I"))
    }
}
