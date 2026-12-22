// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowInputMethodService.Companion.composingEnd
import helium314.keyboard.ShadowInputMethodService.Companion.composingStart
import helium314.keyboard.ShadowInputMethodService.Companion.selectionEnd
import helium314.keyboard.ShadowInputMethodService.Companion.selectionStart
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The strip after a pick in an empty field, in an editor that restarts its input connection right after the first text (a chat app whose send button replaces the
 * voice button, and whose field changes its flags at that moment). The next-word strip shown after the pick must still be there once the restart is over: the
 * restart sets the neutral strip, and the strip of the words that follow the typed word is asked for again from the text the editor reports (it used to stay empty
 * until the next key: no word is resumed after a restart, and the start-of-field suggestions only look at an empty field).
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
class VbPickRestartStripTest : VbInputHarness() {
    @BeforeTest fun dictionary() {
        FakeDictionary.typing["zo"] = listOf(word("zorp", 10000), word("zone", 9000))
        FakeDictionary.typing["zorp"] = listOf(word("zorp", 10000))
        FakeDictionary.nextWord = listOf(word("quibble", 10000), word("snazzle", 9000), word("is", 8000))   // the words the user's history puts after "zorp"
    }

    /** the editor restarts its connection for the same field (flags changed: the send button), reporting the text it holds and the cursor at its end */
    private fun restartWithChangedFlags() {
        val kept = text
        ShadowInputMethodService.text = kept
        selectionStart = kept.length
        selectionEnd = kept.length
        composingStart = -1
        composingEnd = -1
        val ei = EditorInfo()
        ei.inputType = ShadowInputMethodService.currentInputType
        ei.imeOptions = ShadowInputMethodService.currentImeOptions or EditorInfo.IME_ACTION_SEND
        latinIME.mHandler.onStartInput(ei, true)
        latinIME.mHandler.onStartInputView(ei, true)
        handleMessages()
    }

    @Test fun theNextWordStripStandsAfterAWordAndASpace() {
        type("zorp ")
        assertEquals("zorp ", text)
        assertTrue("quibble" in strip, "strip: $strip")
    }

    @Test fun theNextWordStripStandsAfterAPick() {
        type("zo")
        pick("zorp")
        assertTrue(text.startsWith("zorp"), "text: $text")
        assertTrue("quibble" in strip, "strip: $strip")
    }

    @Test fun aRestartAfterAPickLeavesTheNextWordStripOfTheTextTheEditorReports() {
        type("zo")
        pick("zorp")
        assertTrue("quibble" in strip, "before the restart, strip: $strip")
        restartWithChangedFlags()
        assertTrue("quibble" in strip, "after the restart, strip: $strip")
        assertTrue("snazzle" in strip, "after the restart, strip: $strip")
    }

    @Test fun aRestartRightAfterAWordAndASpaceLeavesTheNextWordStrip() {
        type("zorp ")
        restartWithChangedFlags()
        assertTrue("quibble" in strip, "after the restart, strip: $strip")
    }

    @Test fun aRestartStillResumesNoWordButTypingOnWorksAsBefore() {
        type("zorp ")
        restartWithChangedFlags()
        assertEquals("", composingText())
        type("q")
        assertEquals("zorp q", text)
    }

    private fun composingText(): String = if (composingStart >= 0 && composingEnd >= composingStart) text.substring(composingStart, composingEnd) else ""
}
