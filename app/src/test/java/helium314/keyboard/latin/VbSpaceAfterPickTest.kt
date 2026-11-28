// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.TextReplacements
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
import kotlin.test.assertTrue

/** Tapping a suggestion inserts a real space (vb_space_after_pick), InputLogic WEAK space state. */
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
class VbSpaceAfterPickTest : VbInputHarness() {
    private fun helo() {
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000), word("help", 8000))
    }

    private fun setOff() = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, false) }

    @Test fun `tapping a correction adds a space at once`() {
        helo()
        typeAt("helo")
        pick("hello")
        assertEquals("hello ", text)
        type("x")
        assertEquals("hello x", text) // one space
    }

    @Test fun `tapping a completion adds a space`() {
        FakeDictionary.typing["hel"] = listOf(word("hello", 100), word("help", 90))
        typeAt("hel")
        pick("hello")
        assertEquals("hello ", text)
    }

    @Test fun `tapping a next word prediction adds a space, also after a pick`() {
        helo()
        FakeDictionary.nextWord = listOf(word("the", 300), word("to", 280))
        typeAt("helo")
        pick("hello")
        assertEquals("hello ", text)
        pick("the")
        assertEquals("hello the ", text)
        type("x")
        assertEquals("hello the x", text)
    }

    @Test fun `backspace right after a pick deletes the space and the word is back with its candidates`() {
        helo()
        typeAt("helo")
        pick("hello")
        backspace()
        assertEquals("hello", text)
        assertTrue(composer.isResumedFromMemory)
        assertEquals("hello", composer.typedWord)
        // picked word in the middle, typed string on its left, other candidates after
        assertEquals(listOf("hello", "helo", "hell", "help"), strip)
        pick("helo")
        assertEquals("helo ", text)
    }

    @Test fun `a second backspace deletes a letter as usual`() {
        helo()
        typeAt("helo")
        pick("hello")
        backspace()
        backspace()
        assertEquals("hell", text)
    }

    @Test fun `a mark right after the automatic space replaces it`() {
        helo()
        listOf(".", ",", "!", "?", ":", ";", ")", "]", "}").forEach { mark ->
            setText("")
            typeAt("helo")
            pick("hello")
            type(mark)
            assertEquals("hello$mark" + (if (".,;:!?)]}".contains(mark)) " " else ""), text, "mark $mark")
            type("x") // autospace after punctuation applies to the next word
            assertEquals("hello$mark x", text, "mark $mark")
        }
    }

    @Test fun `other characters after the automatic space leave it alone`() {
        helo()
        typeAt("helo")
        pick("hello")
        type("(")
        assertEquals("hello (", text)
    }

    @Test fun `a space typed after a pick is a real second space`() {
        helo()
        typeAt("helo")
        pick("hello")
        type(" ")
        assertEquals("hello  ", text)
        type(" ")
        assertEquals("hello   ", text)
        type("x")
        assertEquals("hello   x", text)
    }

    @Test fun `with double space period on, a space typed after a pick makes the period`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true) }
        helo()
        typeAt("helo")
        pick("hello")
        type(" ")
        assertEquals("hello. ", text)
        type(" ")
        assertEquals("hello.  ", text)
    }

    @Test fun `with double space period off two spaces stay`() {
        assertEquals(false, latinIME.prefs().getBoolean(helium314.keyboard.latin.settings.Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true))   // the harness stores the setting off (it is on by default since generation 1)
        setText("")
        type("word  ")
        assertEquals("word  ", text)
    }

    @Test fun `a space the user typed is removed by a mark too`() {
        helo()
        typeAt("hello ,")
        assertEquals("hello, ", text)
        setText("")
        typeAt("helo")
        pick("hello")
        type(" ") // a real second space
        type(",")
        assertEquals("hello ,", text)
    }

    @Test fun `no second space if a space follows the cursor`() {
        helo()
        typeAt("helo world")
        setCursorPosition(4)
        pick("hello")
        assertEquals("hello world", text)
    }

    @Test fun `automatic I, text replacements and lower case keep working after a pick`() {
        helo()
        TextReplacements.publish("en", mapOf("omw" to "On my way"))
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000))
        typeAt("helo")
        pick("hello")
        typeAt("i ")
        typeAt("omw ")
        typeAt("monady ")
        assertEquals("hello I On my way monday ", text)
    }

    @Test fun `no real space in URL and email fields, and none if autospace after suggestion is off`() {
        helo()
        listOf(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).forEach {
            fun run(): String {
                ShadowInputMethodService.text = ""
                setInputType(it)
                typeAt("helo")
                pick("hello")
                assertEquals("hello", text) // phantom space: nothing inserted yet
                typeAt("x")
                return text
            }
            val on = run()
            setOff()
            assertEquals(run(), on, "inputType $it")
            latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, true) }
        }
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_SUGGESTION, false) }
        ShadowInputMethodService.text = ""
        setInputType(InputType.TYPE_CLASS_TEXT)
        typeAt("helo")
        pick("hello")
        assertEquals("hello", text)
    }

    @Test fun `switched off it is the phantom space`() {
        setOff()
        helo()
        typeAt("helo")
        pick("hello")
        assertEquals("hello", text)
        typeAt("x")
        assertEquals("hello x", text)
        setText("")
        typeAt("helo")
        pick("hello")
        backspace() // deletes a letter, and the word memory has nothing to match
        assertEquals("hell", text)
        setText("")
        typeAt("helo")
        pick("hello")
        type(",")
        assertEquals("hello,", text)
    }
}
