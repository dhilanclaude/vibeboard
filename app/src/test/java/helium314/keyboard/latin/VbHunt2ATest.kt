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
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Bug hunt 2, area A: automatic space, pulled marks, absorbed space, with the editor's callbacks late or on. */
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
class VbHunt2ATest : VbInputHarness() {
    private val originalAsync = ShadowInputMethodService.asyncBatch

    @BeforeTest fun setup() {
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, true)
            putBoolean(VbTypingSettings.PREF_PUNCT_EATS_TYPED_SPACE, true)
            putBoolean(VbTypingSettings.PREF_AUTOSPACE_IMMEDIATE, true)
            putBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, true)
            putBoolean(Settings.PREF_AUTO_CAP, true)
        }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        setText("")
    }

    @AfterTest fun restore() { ShadowInputMethodService.asyncBatch = originalAsync }

    private fun prefs(block: android.content.SharedPreferences.Editor.() -> Unit) { latinIME.prefs().edit { block() }; setText(text) }
    private val capital get() = inputLogic.getCurrentAutoCapsState(Settings.getValues()) != 0


    private fun drainMessages() { while (true) { val m = vbNextMessage() ?: break; latinIME.mHandler.handleMessage(m) } }

    /** types the characters ('\b' is Backspace) with the editor telling about its changes at most [lag] events late */
    private fun fast(s: String, lag: Int): String {
        ShadowInputMethodService.asyncBatch = true
        setText("")
        for (c in s) {
            if (c == '\b') latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
            else latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(c.code))
            drainMessages()
            while (ShadowInputMethodService.pendingUpdates.size > lag) deliverEditorUpdates()
        }
        handleMessages()
        return text
    }

    @Test fun `with punctuation eating off, a mark after an absorbed space replaces it`() {
        prefs { putBoolean(VbTypingSettings.PREF_PUNCT_EATS_TYPED_SPACE, false) }
        type("word. ")
        assertEquals("word. ", text)
        type(",")
        assertEquals("word.,", text.trimEnd(), "a mark typed after the swallowed space goes against the previous mark")
    }

    @Test fun `with punctuation eating off, a mark after an absorbed space of a pick replaces it`() {
        prefs { putBoolean(VbTypingSettings.PREF_PUNCT_EATS_TYPED_SPACE, false) }
        FakeDictionary.typing["helo"] = listOf(FakeDictionary.word("hello", 10000))
        typeAt("helo"); pick("hello")
        type(" ,")
        assertEquals("hello, ", text)
    }

    @Test fun `the capital after a mark that pulled a typed space back`() {
        type("hello .")
        assertEquals("hello. ", text)
        assertTrue(capital, "a sentence starts after the period")
        setText(""); type("what ?")
        assertEquals("what? ", text)
        assertTrue(capital)
    }

    @Test fun `the capital stays after a swallowed space`() {
        type("Hello. ")
        assertEquals("Hello. ", text)
        assertTrue(capital)
        type("(see) .")
        assertEquals("Hello. (see). ", text)
        assertTrue(capital)
    }

    @Test fun `a number then a mark with a typed space between`() {
        type("version 5 .")
        assertEquals("version 5. ", text)
    }

    @Test fun `a comma after a closing bracket and the automatic space, typed and re-entered`() {
        type("(a) ,")
        assertEquals("(a), ", text)
        setText("(a) ")
        type(",")
        assertEquals("(a), ", text)
        setText("(a)")
        type(" ,")
        assertEquals("(a), ", text)
    }

    @Test fun `pulling back in the middle of text keeps the text after the cursor apart`() {
        setText("one two")
        setCursorPosition(4)
        type(",")
        assertEquals("one, two", text)
        setText("one (two) three")
        setCursorPosition(10)
        type(",")
        assertEquals("one (two), three", text)
    }
}
