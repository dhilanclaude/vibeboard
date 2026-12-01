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

    @Test fun theSuggestionsOfAFinishedWordGetTheCaseOfShiftWithTheWordInTheMiddle() {
        fun at(mode: CapsMode, word: String, vararg w: String, asIs: List<String> = emptyList()) = VbTyping.wordInCase(words(*w), word, mode, Locale.ENGLISH, true, asIs)
        fun SuggestedWords.list() = suggestedWordInfoList.map { it.word }
        val shift = at(CapsMode.MANUAL, "hello", "hello", "hells", "help")
        assertEquals(listOf("hello", "Hello", "Hells", "Help"), shift.list())
        assertTrue(shift.willAutoCorrect)
        assertEquals("hello", shift.typedWordInfo!!.word)
        assertEquals(listOf("hello", "HELLO", "HELLS", "HELP"), at(CapsMode.MANUAL_LOCKED, "hello", "hello", "hells", "help").list())
        // the word is not first, and the list has it twice
        assertEquals(listOf("hello", "Hello", "Helo", "Help"), at(CapsMode.MANUAL, "hello", "helo", "hello", "hello", "help").list())
        // nothing changes: nothing to correct
        assertFalse(at(CapsMode.MANUAL, "Hello", "Hello", "hells").willAutoCorrect)
        assertEquals(listOf("hello", "Hello", "hel lo"), at(CapsMode.MANUAL, "hello", "hello", "hel lo", asIs = listOf("hel lo")).list())
        for (m in listOf(CapsMode.OFF, CapsMode.AUTO, CapsMode.AUTO_LOCKED)) { val w = words("hello", "hells"); assertTrue(VbTyping.wordInCase(w, "hello", m, Locale.ENGLISH, true) === w) }
        val other = words("world"); assertTrue(VbTyping.wordInCase(other, "hello", CapsMode.MANUAL, Locale.ENGLISH, true) === other, "not the suggestions of that word")
    }

    @Test fun aWordShownInAnotherCaseIsKnown() {
        for (s in listOf("straße", "Straße", "STRASSE")) assertTrue(VbTyping.isCaseOf(s, "straße", Locale.GERMAN), s)
        assertFalse(VbTyping.isCaseOf("Strasse", "straße", Locale.GERMAN))
        assertFalse(VbTyping.isCaseOf("Hells", "hello", Locale.ENGLISH))
    }

    @Test fun anEmailAddressKeepsItsForm() {
        assertEquals(listOf("sam", "Sam", "sam@example.org"), VbTyping.wordInCase(words("sam", "sam@example.org"), "sam", CapsMode.MANUAL, Locale.ENGLISH, true).suggestedWordInfoList.map { it.word })
    }

    @Test fun shiftAfterTheWordIsNotTheShiftItWasTypedWith() {
        for (w in listOf("hello", "Hello", "don't", "h", "a1")) assertTrue(VbTyping.shiftAfterWord(w), w)
        for (w in listOf("HELLO", "H", "mcDON", "DON'", "", "12")) assertFalse(VbTyping.shiftAfterWord(w), w)
    }
}
