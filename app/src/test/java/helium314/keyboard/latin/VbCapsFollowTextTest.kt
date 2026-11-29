// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sentence capitalization follows the text before the cursor, not the event that asked for an automatic space: a capital after a period only where
 * a sentence really starts (the period is followed by a space or a line break), never inside a token such as "www.site.com", "e.g." or "3.14".
 * In a field that asks for sentence capitalization, with auto-capitalization on (the shipped default).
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
class VbCapsFollowTextTest : VbInputHarness() {
    /** what the keyboard's automatic shift would be now (0: no capital) */
    private val caps get() = inputLogic.getCurrentAutoCapsState(Settings.getValues())
    private val capital get() = caps != 0

    private fun prefs(block: android.content.SharedPreferences.Editor.() -> Unit) { latinIME.prefs().edit { block() }; setText(text) }

    @BeforeTest fun sentenceField() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CAP, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        setText("")
    }

    /** a key that only switches the layout (the symbols key), as the keyboard sends it before a ")" or a quote */
    private fun layoutKey(code: Int = KeyCode.SYMBOL_ALPHA) {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(code, 0, -1, -1, false))
        handleMessages()
    }

    @Test fun `no capital after a period inside an address, whose automatic space the text refused`() {
        type("see www.")
        assertEquals("see www.", text, "no automatic space inside an address")
        assertTrue(!capital, "no space follows the period: no sentence starts there")
        type("site.")
        assertEquals("see www.site.", text)
        assertTrue(!capital)
        type("com ok")
        assertEquals("see www.site.com ok", text)
    }

    @Test fun `the same with the automatic space typed only before the next word (immediate space off)`() {
        prefs { putBoolean(VbTypingSettings.PREF_AUTOSPACE_IMMEDIATE, false) }
        type("see www.")
        assertTrue(!capital, "the phantom space will be refused: it does not count as a space")
        setText("")
        type("it works.")
        assertEquals("it works.", text)
        assertTrue(capital, "the phantom space will be inserted before the next word: a sentence starts")
    }

    @Test fun `a capital after the end of a sentence, with its automatic space`() {
        type("it works.")
        assertEquals("it works. ", text)
        assertTrue(capital)
        for (mark in listOf("?", "!")) {
            setText(""); type("really$mark")
            assertEquals("really$mark ", text); assertTrue(capital, "after $mark")
        }
    }

    @Test fun `no capital after a decimal point, an abbreviation or a period with automatic spaces off`() {
        type("pi is 3.")
        assertTrue(!capital, "3.")
        setText(""); type("e.g.")
        assertEquals("e.g.", text); assertTrue(!capital, "e.g.")
        prefs { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, false) }
        setText(""); type("it works.")
        assertEquals("it works.", text); assertTrue(!capital, "no space, no sentence start")
        type(" ")
        assertTrue(capital, "the user's own space ends the sentence")
    }

    @Test fun `a closing parenthesis or quote typed from the symbols layout takes the automatic space of the period`() {
        type("(see this.")
        layoutKey(); key(')'.code); layoutKey(KeyCode.ALPHA)
        assertEquals("(see this.) ", text)
        assertTrue(capital)
        setText(""); type("he said \"stop.")
        layoutKey(); key('"'.code)
        assertEquals("he said \"stop.\" ", text)
        assertTrue(capital)
        setText(""); type("so.")
        layoutKey(KeyCode.SHIFT); layoutKey(KeyCode.SHIFT); key(','.code)
        assertEquals("so., ", text, "Shift pressed and released in between: the comma still takes the space")
    }

    @Test fun `a capital after a line break`() {
        setText("hi\n")   // (the harness's editor has no Enter action)
        assertTrue(capital)
    }

    @Test fun `an e-mail address whose local part has a period is joined again when its at sign comes, without the automatic capital`() {
        type("email sam.")
        assertEquals("email sam. ", text, "nothing tells an address yet: the period ends a sentence")
        FakeKeyboard.element = KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
        key('J'.code)
        FakeKeyboard.element = KeyboardElement.ALPHABET
        type("ones@example.com ok")
        assertEquals("email sam.jones@example.com ok", text)
    }

    @Test fun `deleting back across the period takes the capital away`() {
        type("the end.")
        assertTrue(capital)
        backspace()
        assertEquals("the end.", text)
        assertTrue(!capital, "the automatic space is gone: nothing follows the period")
        backspace()
        assertEquals("the end", text)
        assertTrue(!capital)
    }

    @Test fun `the double space period and the absorbed space keep the capital, with absorbing on and off`() {
        prefs { putBoolean(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true) }
        type("the end  ")
        assertEquals("the end. ", text); assertTrue(capital)
        for (absorb in listOf(true, false)) {
            prefs { putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, absorb) }
            setText(""); type("the end. ")
            assertEquals(if (absorb) "the end. " else "the end.  ", text, "absorb $absorb")
            assertTrue(capital, "absorb $absorb")
        }
    }

    @Test fun `a domain ending typed after the automatic space loses the capital that space brought`() {
        type("visit google.")
        assertEquals("visit google. ", text); assertTrue(capital)
        FakeKeyboard.element = KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
        key('C'.code)
        FakeKeyboard.element = KeyboardElement.ALPHABET
        type("om ")
        assertEquals("visit google.com ", text)
    }

    @Test fun `a domain ending the user capitalized with Shift keeps its capital`() {
        type("visit google.")
        typeShifted("com ")
        assertEquals("visit google.Com ", text)
    }

    @Test fun `nothing typed in an address or e-mail field is learned, and words of ordinary fields are`() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) {
            setInputType(InputType.TYPE_CLASS_TEXT or variation); setText("")
            type("teh ")
            assertTrue(VbShadowFacilitator.learnedWords.none { it.equals("teh", true) }, "variation $variation: ${VbShadowFacilitator.learnedWords}")
        }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); setText("")
        type("so teh ")
        assertTrue(VbShadowFacilitator.learnedWords.any { it.equals("teh", true) }, "an ordinary field learns as before")
    }
}
