// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.typing.NextChar
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A comma or period typed in the middle of text gets its automatic space at once when a letter or digit follows the cursor, just as at the end
 * of the text (before, the space came only when the next character was typed). A space, a closing bracket or quote or another mark after the
 * cursor still means no space; URL, email, password and number fields and the switched-off autospace are unchanged.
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
class VbMarkSpaceMiddleTest : VbInputHarness() {
    /** types [input] with the cursor at the start of a field that holds [after] */
    private fun before(after: String, input: String): String {
        setText(after)
        setCursorPosition(0)
        type(input)
        return text
    }

    @Test fun `at the end of the text the space comes at once`() {
        assertEquals("word, ", before("", "word,"))
        assertEquals("word. ", before("", "word."))
    }

    @Test fun `in the middle before a letter the space comes at once`() {
        assertEquals("word, there", before("there", "word,"))
        assertEquals("word. there", before("there", "word."))
        assertEquals("word; there", before("there", "word;"))
        assertEquals("word! there", before("there", "word!"))
        assertEquals("word? there", before("there", "word?"))
    }

    @Test fun `in the middle before a digit the space comes at once`() {
        assertEquals("word, 5 apples", before("5 apples", "word,"))
        assertEquals("word. 5 apples", before("5 apples", "word."))
    }

    @Test fun `the space is really there before the next character, which adds no second one`() {
        setText("there")
        setCursorPosition(0)
        type("word,")
        assertEquals(6, inputLogic.mConnection.expectedSelectionStart)
        type("x")
        assertEquals("word, xthere", text)
    }

    @Test fun `Backspace takes just the automatic space in the middle too`() {
        before("there", "word,")
        backspace()
        assertEquals("word,there", text)
    }

    @Test fun `before a space it gets none, and no second space comes with the next character`() {
        assertEquals("word, there", before(" there", "word,"))
        assertEquals("word. there", before(" there", "word."))
        setText(" there")
        setCursorPosition(0)
        type("word,x")
        assertEquals("word, x there", text)
    }

    @Test fun `before a closing bracket, a closing quote or another mark it gets none`() {
        listOf(")", "]", "}", "\"", ",", ".", "!", "?", ";", ":").forEach { tail ->
            val r = before("$tail there", "word,")
            assertEquals("word,$tail there", r, "before '$tail'")
        }
    }

    @Test fun `URL, email, password and number fields are unchanged`() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_NUMBER,
        ).forEach {
            ShadowInputMethodService.text = ""
            setInputType(it)
            assertEquals("word,there", before("there", "word,"), "inputType $it")
            assertEquals("word.there", before("there", "word."), "inputType $it")
            assertEquals("12.5", before("5", "12."), "inputType $it")
        }
        ShadowInputMethodService.text = ""
        setInputType(InputType.TYPE_CLASS_TEXT)
    }

    @Test fun `with autospace after punctuation off nothing is added`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTOSPACE_AFTER_PUNCTUATION, false) }
        assertEquals("word,there", before("there", "word,"))
        assertEquals("word.5", before("5", "word."))
    }

    @Test fun `numbers typed in a text field are not split`() {
        assertEquals("12.5", before("5", "12."))
        assertEquals("3,000", before("000", "3,"))
    }

    @Test fun `the picks and swiped words still stay out of a word`() {
        assertTrue(NextChar.blocksSpace(NextChar.WORD))
        assertFalse(NextChar.blocksSpace(NextChar.WORD, mark = true))
        assertTrue(NextChar.blocksSpace(NextChar.SPACE, mark = true))
        assertTrue(NextChar.blocksSpace(NextChar.MARK, mark = true))
    }
}
