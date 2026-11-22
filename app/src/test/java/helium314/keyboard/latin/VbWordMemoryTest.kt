// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.TextReplacements
import dev.vibeboard.typing.VbTypingSettings
import dev.vibeboard.typing.WordMemory
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Going back to a word that was committed: what HeliBoard does (word memory off) and what Vibeboard does (word memory on).
 * The fake dictionary answers by typed word, so the strip contents tell whether the remembered list or a fresh one is shown;
 * the touch coordinates tell whether the real touches or key centres are in the composer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbWordMemoryTest : VbInputHarness() {
    private val memoryReader = InputLogic::class.java.getDeclaredField("mVbWordMemory").apply { isAccessible = true }
    private val memory get() = memoryReader.get(inputLogic) as WordMemory

    // HeliBoard behaviour: no word memory and the phantom space after a pick
    private fun memoryOff() = latinIME.prefs().edit {
        putBoolean(VbTypingSettings.PREF_WORD_MEMORY, false)
        putBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, false)
    }

    private fun helo(vararg others: String) {
        // typo that is not autocorrected: low scores
        FakeDictionary.typing["helo"] = (others.toList().ifEmpty { listOf("hello", "hell", "help") }).mapIndexed { i, w -> word(w, 10000 - i * 1000) }
    }

    private fun monady() {
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000), word("Mondays", 400000))
    }

    /** x coordinates of the composing word, as the composer would hand them to the dictionary */
    private fun composerXs(): List<Int> = composer.inputPointers.let { p -> (0 until composer.typedWord.length).map { p.xCoordinates[it] } }
    private fun typedXs(word: String) = word.map { it.code * 3 }

    // ======================= stock HeliBoard (word memory off) =======================

    @Test fun `stock (a) word committed unchanged, space, backspace resumes it with key centres and fresh suggestions`() {
        memoryOff()
        helo()
        typeAt("helo")
        val whileTyping = strip
        type(" ")
        assertEquals("helo ", text)
        backspace()
        assertEquals("helo", text)
        assertEquals("helo", composer.typedWord)
        assertTrue(composer.isResumed)
        assertFalse(composer.isResumedFromMemory)
        assertNotEquals(typedXs("helo"), composerXs()) // real touches are gone, key centres of the (here: fake) keyboard
        // suggestions are computed again for the resumed word: the typed word is not shown in the middle any more
        assertEquals(listOf("helo", "hello", "hell", "help"), strip)
        assertEquals(listOf("helo", "helo", "hello", "hell", "help"), whileTyping)
        // resumed words are never autocorrected, so Space leaves it
        type(" ")
        assertEquals("helo ", text)
    }

    @Test fun `stock (b) autocorrected word, backspace reverts, the resumed word gets fresh suggestions`() {
        memoryOff()
        monady()
        typeAt("monady")
        type(" ")
        assertEquals("monday ", text)
        backspace() // revertCommit
        assertEquals("monady", text)
        assertEquals("monady", composer.typedWord)
        assertTrue(composer.isResumed)
        assertNotEquals(typedXs("monady"), composerXs())
        // fresh computation: typed word first (not shown), then the dictionary's suggestions, resumed so no autocorrection
        assertFalse(suggestedWords.willAutoCorrect)
        assertEquals(listOf("monady", "monday", "money", "mondays"), strip)
    }

    @Test fun `stock (c) picked word, space, backspace resumes it, the typed string is gone`() {
        memoryOff()
        FakeDictionary.typing["mon"] = listOf(word("Monday", 100), word("Money", 90), word("Month", 80))
        typeAt("mon")
        pick("monday")
        assertEquals("monday", text)
        type(" ")
        assertEquals("monday ", text)
        backspace()
        assertEquals("monday", text)
        assertEquals("monday", composer.typedWord)
        assertFalse("mon" in strip) // what was typed is not offered
    }

    @Test fun `stock (d) backspacing back to an earlier word resumes it fresh`() {
        memoryOff()
        helo()
        typeAt("helo wrold ")
        repeat(7) { backspace() }
        assertEquals("helo", text)
        assertTrue(composer.isResumed)
        assertFalse(composer.isResumedFromMemory)
        assertNotEquals(typedXs("helo"), composerXs())
    }

    @Test fun `stock (e) tapping into an earlier word resumes it fresh`() {
        memoryOff()
        helo()
        typeAt("helo wrold ")
        setCursorPosition(4)
        assertEquals("helo", composer.typedWord)
        assertTrue(composer.isResumed)
        assertNotEquals(typedXs("helo"), composerXs())
    }

    // ======================= Vibeboard word memory =======================

    @Test fun `(a) typo left as is, space, backspace shows the original list and the real touches`() {
        helo()
        typeAt("helo")
        val original = strip
        assertEquals(listOf("helo", "helo", "hello", "hell", "help"), original)
        type(" ")
        assertEquals("helo ", text)
        backspace()
        assertEquals("helo", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(typedXs("helo"), composerXs())
        assertEquals(original, strip)
        assertFalse(suggestedWords.willAutoCorrect)
        // still the same after the pending suggestion update has been handled
        inputLogic.performUpdateSuggestionStripSync(Settings.getValues(), InputStyle.TYPING)
        handleMessages()
        assertEquals(original, strip)
    }

    @Test fun `(a) typo left as is, backspace, pick the correction from the strip`() {
        helo()
        typeAt("helo ")
        backspace()
        pick("hello")
        assertEquals("hello ", text) // the space after the tapped word is a real one
        type("x")
        assertEquals("hello x", text)
    }

    @Test fun `(a) space again leaves the resumed word as it is`() {
        helo()
        FakeDictionary.typing["helo"] = listOf(word("hello", 700000), word("hell", 600000)) // would be autocorrected when typed
        typeAt("helo")
        assertTrue(suggestedWords.willAutoCorrect)
        // commit as typed with the typed word in the strip
        pick("helo")
        assertEquals("helo ", text)
        type(" ")
        assertEquals("helo ", text)
        backspace()
        assertTrue(composer.isResumedFromMemory)
        type(" ")
        assertEquals("helo ", text) // no autocorrection: the user has looked at it
    }

    @Test fun `(a) editing the resumed word brings back autocorrection`() {
        helo()
        FakeDictionary.typing["helol"] = listOf(word("hello", 700000), word("hell", 500000))
        typeAt("helo ")
        backspace()
        assertTrue(composer.isResumedFromMemory)
        typeAt("l")
        assertFalse(composer.isResumedFromMemory)
        assertFalse(composer.isResumed)
        assertEquals("helol", text)
        type(" ")
        assertEquals("hello ", text)
    }

    @Test fun `(b) autocorrected wrong, backspace reverts and the strip keeps the rejected correction`() {
        monady()
        typeAt("monady")
        val original = strip
        assertEquals(listOf("monady", "monday", "monady", "money", "mondays"), original)
        type(" ")
        assertEquals("monday ", text)
        backspace()
        assertEquals("monady", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(typedXs("monady"), composerXs())
        // committed word in the middle, typed string to its left, other candidates after
        assertEquals(listOf("monday", "monady", "money", "mondays"), strip)
        assertFalse(suggestedWords.willAutoCorrect)
        // tapping the correction applies it
        pick("monday")
        assertEquals("monday ", text)
    }

    @Test fun `(b) autocorrected wrong, backspace, pick the typed string restores it`() {
        monady()
        typeAt("monady ")
        backspace()
        pick("monady")
        assertEquals("monady ", text)
        type("x")
        assertEquals("monady x", text)
    }

    @Test fun `(b) after the revert Space keeps the typed word, and going back again shows the original list`() {
        monady()
        typeAt("monady ")
        backspace()
        type(" ")
        assertEquals("monady ", text) // no new autocorrection
        backspace()
        assertEquals("monady", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(typedXs("monady"), composerXs())
        // committed as typed now: the original list again, with the correction in the middle
        assertEquals(listOf("monady", "monday", "monady", "money", "mondays"), strip)
    }

    @Test fun `(c) picked word, space, backspace offers the typed string left of the picked word`() {
        FakeDictionary.typing["mon"] = listOf(word("Monday", 100), word("Money", 90), word("Month", 80))
        typeAt("mon")
        pick("monday")
        assertEquals("monday ", text)
        type(" ")
        assertEquals("monday ", text)
        backspace()
        assertEquals("monday", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("monday", "mon", "money", "month"), strip)
        pick("mon")
        assertEquals("mon ", text)
    }

    @Test fun `(d) backspacing back two words shows the original list of the first word`() {
        helo()
        FakeDictionary.typing["wrold"] = listOf(word("world", 10000), word("wold", 9000))
        typeAt("helo")
        val original = strip
        typeAt(" wrold ")
        repeat(7) { backspace() }
        assertEquals("helo", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(typedXs("helo"), composerXs())
        assertEquals(original, strip)
    }

    @Test fun `(d) the last 8 words are remembered, older ones are not`() {
        helo()
        typeAt("helo ")
        FakeDictionary.defaultTyping = listOf(word("other", 10000), word("others", 9000))
        typeAt("a b c d e f g h ")
        assertEquals(WordMemory.MAX_WORDS, memory.size)
        repeat(16 + 1) { backspace() }
        assertEquals("helo", text)
        assertFalse(composer.isResumedFromMemory)
    }

    @Test fun `(e) tapping into an earlier word shows its original list`() {
        helo()
        FakeDictionary.typing["wrold"] = listOf(word("world", 10000), word("wold", 9000))
        typeAt("helo")
        val original = strip
        typeAt(" wrold ")
        setCursorPosition(4) // end of helo
        assertTrue(composer.isResumedFromMemory)
        assertEquals(original, strip)
        assertEquals(typedXs("helo"), composerXs())
        setCursorPosition(2) // inside helo
        assertTrue(composer.isResumedFromMemory)
        assertEquals(original, strip)
        setCursorPosition(10) // end of wrold
        assertEquals("wrold", composer.typedWord)
        assertEquals(listOf("wrold", "wrold", "world", "wold"), strip)
    }

    @Test fun `the same word typed twice in different places keeps both lists apart`() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000))
        typeAt("abc helo ")
        FakeDictionary.typing["helo"] = listOf(word("halo", 10000), word("hale", 9000))
        typeAt("xyz helo ")
        setCursorPosition(8) // end of the first helo
        assertEquals(listOf("helo", "helo", "hello", "hell"), strip)
        setCursorPosition(17) // end of the second
        assertEquals(listOf("helo", "helo", "halo", "hale"), strip)
    }

    @Test fun `a word whose text is not in the field any more is not matched`() {
        helo()
        typeAt("abc helo ")
        // the word is there again, but not what is in front of it: not the same place
        ShadowInputMethodService.text = "x helo "
        ShadowInputMethodService.selectionStart = 6
        ShadowInputMethodService.selectionEnd = 6
        latinIME.onUpdateSelection(9, 9, 6, 6, -1, -1)
        handleMessages()
        assertEquals("helo", composer.typedWord)
        assertFalse(composer.isResumedFromMemory)
    }

    @Test fun `memory is cleared when the field changes, the keyboard hides and the cursor jumps away`() {
        helo()
        typeAt("helo ")
        assertEquals(1, memory.size)
        setText("helo ") // new field
        assertEquals(0, memory.size)
        backspace()
        assertFalse(composer.isResumedFromMemory)

        setText("")
        typeAt("helo ")
        assertEquals(1, memory.size)
        latinIME.mHandler.onFinishInputView(true)
        latinIME.mHandler.onFinishInput()
        assertEquals(0, memory.size)

        setText("")
        typeAt("helo ! more ")
        assertTrue(memory.size > 0)
        setCursorPosition(5) // between the space and the !: no word there, the cursor jumped
        typeAt("aa ")
        assertEquals(1, memory.size) // only the word typed after the jump
    }

    @Test fun `never kept for password fields`() {
        helo()
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        typeAt("helo ")
        assertEquals(0, memory.size)
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        typeAt("helo ")
        assertEquals(0, memory.size)
    }

    @Test fun `with the setting off nothing is remembered`() {
        memoryOff()
        helo()
        typeAt("helo ")
        assertEquals(0, memory.size)
    }

    // ======================= rule 2, 3 and 6 on resumed words =======================

    @Test fun `automatic I on a resumed word`() {
        typeAt("i ")
        assertEquals("I ", text)
        backspace()
        assertEquals("i", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals(listOf("I", "i"), strip)
        type(" ")
        assertEquals("i ", text) // the user undid it
        backspace()
        // edit the word: a normal word again, automatic I applies as on a fresh word
        FakeDictionary.typing["im"] = listOf(whitelisted("I'm"))
        typeAt("m")
        assertFalse(composer.isResumedFromMemory)
        type(" ")
        assertEquals("I'm ", text)
    }

    @Test fun `text replacement on a resumed word`() {
        TextReplacements.publish("en", mapOf("omw" to "On my way"))
        typeAt("omw ")
        assertEquals("On my way ", text)
        backspace()
        assertEquals("omw", text)
        assertEquals(listOf("On my way", "omw"), strip)
        type(" ")
        assertEquals("omw ", text)
        backspace()
        backspace() // edit: delete the w
        typeAt("w")
        type(" ")
        assertEquals("On my way ", text)
    }
}
