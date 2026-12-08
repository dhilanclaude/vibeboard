// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/** vb_absorb_space_after_pick (default off): the first space typed right after the space a tapped suggestion added is swallowed. */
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
open class VbAbsorbSpaceTest : VbInputHarness() {
    private fun helo() { FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000), word("help", 8000)) }
    private fun on() = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, true) }
    private fun doubleSpacePeriod() = latinIME.prefs().edit { putBoolean(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true) }
    private fun picked() { helo(); typeAt("helo"); pick("hello") }

    @Test fun `the setting is on by default since generation 1, the harness stores it off`() {
        assertEquals(true, VbTypingSettings.DEFAULT_ABSORB_SPACE_AFTER_PICK)
        picked(); assertEquals("hello ", text)
    }

    @Test fun `off, as today a space typed after a pick is a second space`() {
        picked(); type(" ")
        assertEquals("hello  ", text)
        type("x"); assertEquals("hello  x", text)
    }

    @Test fun `off with double space period a space typed after a pick makes the period, as before`() {
        doubleSpacePeriod(); picked(); type(" ")
        assertEquals("hello. ", text)
    }

    @Test fun `on, the first space typed right after a pick is swallowed`() {
        on(); picked(); type(" ")
        assertEquals("hello ", text)
        type("x"); assertEquals("hello x", text)
    }

    @Test fun `on with double space period, the swallowed space does not turn into a period`() {
        on(); doubleSpacePeriod(); picked(); type(" ")
        assertEquals("hello ", text)
        type(" ") // the second one is an ordinary space again
        assertEquals("hello  ", text)
    }

    @Test fun `on, only the first space is swallowed`() {
        on(); picked(); type("  ")
        assertEquals("hello  ", text)
    }

    @Test fun `on, a space after anything else is typed as usual`() {
        on(); picked(); type("x ")
        assertEquals("hello x ", text)
        setText(""); typeAt("hello "); assertEquals("hello ", text) // a word typed by hand and then Space
    }

    @Test fun `on, a mark typed after the pick still replaces the automatic space`() {
        on(); picked(); type(",")
        assertEquals("hello, ", text)
    }

    // ---- after the immediate automatic space of a mark (a person who types ". " must not get two spaces)
    @Test fun `a typed space after the space of a mark is swallowed when absorbing is on`() {
        on()
        type("word. next"); assertEquals("word. next", text)
        setText(""); type("word, next"); assertEquals("word, next", text)
        setText(""); type("word.5"); assertEquals("word. 5", text)
    }

    @Test fun `with absorbing off the typed space is a second space as before`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, false) }
        type("word. next"); assertEquals("word.  next", text)
    }

    @Test fun `a swallowed space after a mark never makes a period, and a mark typed next still replaces the space`() {
        on(); doubleSpacePeriod()
        type("word. "); assertEquals("word. ", text)
        setText(""); type("word.,"); assertEquals("word.,", text.trimEnd())
        setText(""); type("hello  "); assertEquals("hello. ", text)   // the double space after a word is still a period
    }

    @Test fun `a person typing a sentence with taps gets single spaces and a capital after the period`() {
        on(); doubleSpacePeriod()
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        typeShifted("hello"); type(". "); typeShifted("how"); type(" are you, friend")
        assertEquals("Hello. How are you, friend", text)
    }
}
