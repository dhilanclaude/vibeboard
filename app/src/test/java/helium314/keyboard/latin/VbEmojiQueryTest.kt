// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.inputlogic.InputLogic
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The emoji query (":smi") ends at a space, a mark, a second colon or Enter, and the character that ended it is then handled exactly as it would be without
 * the colon: a mark takes the typed space away, Enter breaks the line (or sends the field's action) at once. The query is a flag of the input logic: no keyboard is loaded
 * for it, so the key-shape picture and the action key are never touched.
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
open class VbEmojiQueryTest : VbInputHarness() {
    @AfterTest fun queryOff() { InputLogic.setInlineEmojiSearchForTest(false) }

    /** the field holds [before]; the emoji query is [on] (set by hand: the test has no emoji dictionary); then [typed] is typed */
    private fun after(before: String, typed: String, on: Boolean): String {
        setText(before)
        InputLogic.setInlineEmojiSearchForTest(on)
        type(typed)
        return text
    }

    @Test fun `a mark ends the query and takes the typed space away as without the colon`() {
        for (mark in listOf(",", ".", "?", "!", ";", ")")) {
            val plain = after("word ", mark, false)
            assertEquals("word$mark ", plain, "control $mark")
            assertFalse(InputLogic.isInlineEmojiSearchAction(), "query over after $mark")
        }
        assertEquals("word :ab, ", after("word :ab ", ",", true))
        assertEquals("word :ab. ", after("word :ab ", ".", true))
    }

    @Test fun `a mark right after the query ends it`() {
        for (mark in listOf(",", ".", "?", "!", ";", ")", ":")) {
            assertEquals(after("word :ab", mark, false), after("word :ab", mark, true), mark)
            assertFalse(InputLogic.isInlineEmojiSearchAction(), "query over after $mark")
        }
    }

    @Test fun `a space ends the query`() {
        after("word :ab", " ", true)
        assertFalse(InputLogic.isInlineEmojiSearchAction())
    }

    @Test fun `shortcode characters keep the query going`() {
        for (c in listOf("b", "7", "_", "-", "+")) {
            after("word :ab", c, true)
            assertTrue(InputLogic.isInlineEmojiSearchAction(), "$c continues the query")
        }
    }

    @Test fun `the first Enter ends the query and breaks the line`() {
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        val plain = after("word :ab", "\n", false)
        assertTrue(plain.endsWith("\n"), "control '$plain'")
        assertEquals(plain, after("word :ab", "\n", true))
        assertFalse(InputLogic.isInlineEmojiSearchAction())
    }

    @Test fun `the first Enter ends the query and sends the field's action`() {
        ShadowInputMethodService.recordEditorActions = true
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_ACTION_SEND
        setInputType(InputType.TYPE_CLASS_TEXT)
        after("word :ab", "\n", true)
        assertEquals(1, ShadowInputMethodService.editorActions.size, "one Enter, one action")
        assertFalse(InputLogic.isInlineEmojiSearchAction())
    }

    /**
     * Entering and leaving the emoji query must never load another keyboard: every load asks KeyViz for a new key-shape picture and a keyboard with another action key
     * (it used to become a "close" key) had another fingerprint, so the borders and shapes vanished for a second at every ":x" and at every Backspace across a colon.
     */
    @Test fun `the emoji query does not load a keyboard`() {
        val src = java.io.File("src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java").takeIf { it.exists() }?.readText() ?: return
        val start = src.indexOf("private void setInlineEmojiSearchAction(boolean on)")
        assertTrue(start > 0)
        val body = src.substring(start, src.indexOf("\n    }\n", start))
        assertFalse("loadKeyboard" in body || "InternalAction" in body || "reloadKeyboard" in body, "the query state loads a keyboard again: $body")
        // and no other code path of the query loads one
        val queryCode = src.substring(src.indexOf("private void enterInlineEmojiSearchIfNeeded"), src.indexOf("public void updateEmojiDictionary"))
        assertFalse("loadKeyboard" in queryCode || "InternalAction" in queryCode)
    }
}
