// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Shift pressed at the end of a word ("Shift capitalizes suggestions", vb_shift_suggestions): once: the suggestions are capitalized, caps lock: all capitals, off again: as
 * they were. For a word just typed and for one gone back to. (Swiped words: VbSwipeTypingTest.)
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
class VbShiftWordEndTest : VbInputHarness() {
    private val once = KeyboardElement.ALPHABET_MANUAL_SHIFTED
    private val locked = KeyboardElement.ALPHABET_SHIFT_LOCKED
    private val off = KeyboardElement.ALPHABET

    @BeforeTest fun words() {
        FakeDictionary.typing["hello"] = listOf(word("hello"), word("hellos", 900000), word("hell", 800000))
        FakeDictionary.typing["helo"] = listOf(whitelisted("hello"), word("help", 600000))
        FakeDictionary.valid["hello"] = 200
    }

    @AfterTest fun unshift() { FakeKeyboard.element = off }

    /** Shift, as the keyboard sends it: the layout has changed already */
    private fun shift(e: KeyboardElement) {
        FakeKeyboard.element = e
        latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.SHIFT, 0, -1, -1, false))
        handleMessages()
    }

    /** the strip as it is after one press, caps lock, and off again */
    private fun cycle(): List<List<String>> = listOf(once, locked, off).map { shift(it); strip }

    /** [before], Shift in the state [e], then Space */
    private fun spaceAfter(e: KeyboardElement, before: () -> Unit): String {
        FakeKeyboard.element = off; setText(""); before()
        shift(once); if (e != once) shift(locked); if (e == off) shift(off)
        key(' '.code)
        FakeKeyboard.element = off
        return text
    }

    private fun prefs(block: android.content.SharedPreferences.Editor.() -> Unit) { latinIME.prefs().edit { block() }; setText("") }

    @Test fun `a word just typed`() {
        type("hello")
        val plain = strip
        assertEquals(listOf(listOf("hello", "Hello", "Hellos", "Hell"), listOf("hello", "HELLO", "HELLOS", "HELL"), plain), cycle())
        shift(once); pick("Hellos")
        assertEquals("Hellos ", text)
    }

    @Test fun `a word gone back to over the Space after it`() {
        type("hello "); backspace()
        assertEquals("hello", text)
        val plain = strip
        assertEquals(listOf(listOf("hello", "Hello", "Hellos", "Hell"), listOf("hello", "HELLO", "HELLOS", "HELL"), plain), cycle())
        shift(once); pick("Hellos")
        assertEquals("Hellos ", text)
    }

    @Test fun `a word gone back to with the cursor`() {
        type("the hello so "); setCursorPosition(9)
        val plain = strip
        assertEquals(listOf(listOf("hello", "Hello", "Hellos", "Hell"), listOf("hello", "HELLO", "HELLOS", "HELL"), plain), cycle())
        shift(once); pick("Hello")
        assertTrue(text.startsWith("the Hello so"), text)
    }

    @Test fun `a corrected word gone back to`() {
        type("helo ")
        assertEquals("hello ", text)
        backspace()
        if (text != "hello") { prefs { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }; type("helo "); backspace() }
        assertEquals("hello", text)
        val plain = strip
        assertEquals("hello", plain.first())
        assertEquals(listOf(listOf("hello", "Hello", "Helo", "Help"), listOf("hello", "HELLO", "HELO", "HELP"), plain), cycle())
        pick("helo")                                                     // Shift off: the typed string still restores
        assertEquals("helo ", text)
    }

    @Test fun `Space inserts the middle word, unless told not to`() {
        val ways = listOf<() -> Unit>({ type("hello") }, { type("hello "); backspace() })
        for (w in ways) {
            assertEquals("Hello ", spaceAfter(once, w))
            assertEquals("HELLO ", spaceAfter(locked, w))
            assertEquals("hello ", spaceAfter(off, w))
        }
        prefs { putBoolean(Settings.PREF_AUTOCORRECT_CAPITALIZED_SUGGESTION, false) }
        for (w in ways) for (e in listOf(once, locked, off)) assertEquals("hello ", spaceAfter(e, w))
    }

    @Test fun `a word with capitals keeps them under Shift`() {
        typeShifted("hello"); key(' '.code); backspace()
        assertEquals("Hello", text)
        shift(once)
        assertTrue(strip.drop(1).all { it.first().isUpperCase() } && "Hello" in strip, "$strip")
        assertFalse(suggestedWords.willAutoCorrect)
        shift(locked)
        assertEquals("HELLO", strip[1])
    }

    @Test fun `nothing with the switch off`() {
        prefs { putBoolean(VbTypingSettings.PREF_SHIFT_SUGGESTIONS, false) }
        for (w in listOf<() -> Unit>({ type("hello") }, { type("hello "); backspace() })) {
            FakeKeyboard.element = off; setText(""); w()
            val plain = strip
            assertEquals(listOf(plain, plain, plain), cycle())
            for (e in listOf(once, locked)) assertEquals("hello ", spaceAfter(e, w))
        }
        // a word typed with Shift or caps lock has its suggestions in that case all the same
        setText(""); typeShifted("hello")
        assertEquals(listOf("Hello", "Hello", "Hellos", "Hell"), strip)
        FakeKeyboard.element = locked; setText(""); type("HELLO")
        assertEquals("HELLOS", strip.first { it.equals("hellos", true) })
    }

    @Test fun `the next letter after Shift`() {
        type("hello "); backspace()
        shift(once)
        key('S'.code); FakeKeyboard.element = off
        assertEquals("helloS", text)
    }

    @Test fun `the cursor inside a word gone back to`() {
        val caps = listOf("hello", "Hello", "Hellos", "Hell")
        val all = listOf("hello", "HELLO", "HELLOS", "HELL")
        for (at in listOf(4, 6, 8)) for (w in listOf<() -> Unit>(
            { type("the hello so "); setCursorPosition(at) },                              // from the word memory
            { setText("the hello so "); setCursorPosition(at) },                           // text that was there before
            { type("the hello so "); setCursorPosition(9); setCursorPosition(at) },
            { type("the hxello so "); setCursorPosition(6); backspace(); setCursorPosition(at) })) { // edited inside
            fun go() { FakeKeyboard.element = off; setText(""); w(); assertEquals("the hello so ", text) }
            go()
            val plain = strip
            assertEquals(listOf(caps, all, plain), cycle(), "at $at")
            go(); shift(once); pick("Hellos")
            assertEquals("the Hellos so ", text, "the whole word is replaced")
            go(); shift(once); shift(locked); pick("HELLO")
            assertEquals("the HELLO so ", text)
            go(); shift(once); key(' '.code)                                                // Space only splits the word there
            assertEquals("the hello so ".let { it.substring(0, at) + " " + it.substring(at) }, text)
            go(); shift(once); key('S'.code)
            assertEquals("the hello so ".let { it.substring(0, at) + "S" + it.substring(at) }, text)
        }
    }

    @Test fun `the cursor inside a corrected word gone back to`() {
        fun go() { FakeKeyboard.element = off; setText(""); type("the helo so "); setCursorPosition(6); assertEquals("the hello so ", text) }
        go()
        val plain = strip
        assertEquals(listOf(listOf("hello", "Hello", "Helo", "Help"), listOf("hello", "HELLO", "HELO", "HELP"), plain), cycle())
        pick("helo")
        assertEquals("the helo so ", text)
    }

    @Test fun `nothing inside a word with the switch off`() {
        prefs { putBoolean(VbTypingSettings.PREF_SHIFT_SUGGESTIONS, false) }
        for (w in listOf<() -> Unit>({ type("the hello so "); setCursorPosition(6) }, { setText("the hello so "); setCursorPosition(6) })) {
            FakeKeyboard.element = off; setText(""); w()
            val plain = strip
            assertEquals(listOf(plain, plain, plain), cycle())
        }
    }

    @Test fun `Shift stays while the cursor moves in the word`() {
        type("the hello so "); setCursorPosition(9)
        val plain = strip
        shift(once); val caps = strip
        setCursorPosition(6)
        assertEquals(caps, strip)
        setCursorPosition(8); setCursorPosition(9)
        assertEquals(caps, strip)
        shift(off)
        assertEquals(plain, strip)
        // Shift from before the word was gone back to: shown, but Space leaves the word as it stands
        setText(""); type("hello "); shift(once); backspace()
        assertEquals(caps, strip)
        assertFalse(suggestedWords.willAutoCorrect)
        key(' '.code)
        assertEquals("hello ", text)
    }

    @Test fun `a word without suggestions is as before when Shift is off`() {
        for ((before, word) in listOf("the " to "xqzkv", "the " to "don't")) for (at in listOf(2, word.length)) {
            FakeKeyboard.element = off; setText("$before$word so "); setCursorPosition(before.length + at)
            val plain = strip
            val cap = word.replaceFirstChar { it.uppercaseChar() }
            assertEquals(listOf(listOf(word, cap), listOf(word, word.uppercase()), plain), cycle(), "$word at $at")
            shift(once); pick(cap)
            assertEquals("$before$cap so ", text)
        }
    }
}
