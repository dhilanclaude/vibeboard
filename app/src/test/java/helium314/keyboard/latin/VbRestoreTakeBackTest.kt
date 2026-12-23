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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A word the user restored (rejected its autocorrection) is learned with the next key, and not at all when it is deleted or replaced right away, before
 * anything else is typed (InputLogic.vbHoldRestore, vbSettleRestore). The fake facilitator stands in for the history dictionary.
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
class VbRestoreTakeBackTest : VbInputHarness() {
    @BeforeTest fun undoOn() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true); putBoolean(VbTypingSettings.PREF_LEARN_ON_RESTORE, true) }
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000), word("Mondays", 400000))
    }

    private val learned get() = VbShadowFacilitator.restoredWords

    @Test fun `Backspace into the word just restored, nothing is learned, and the word is corrected again next time`() {
        typeAt("monady ")
        assertEquals("monday ", text)
        backspace()
        assertEquals("monady", text, "the undo")
        assertTrue(learned.isEmpty(), "not known yet whether it stays")
        backspace()
        assertEquals("monad", text)
        backspace()
        setText("")
        assertTrue(learned.isEmpty(), "rejected the correction, then the word: neither is learned")
        typeAt("monady ")
        assertEquals("monday ", text, "nothing protects the word any more")
    }

    @Test fun `after a mark, the Backspace that deletes the mark keeps it, the next one into the word drops it`() {
        typeAt("monady,")
        backspace(); backspace()
        assertEquals("monady,", text)
        backspace()
        assertEquals("monady", text)
        backspace()
        setText("")
        assertTrue(learned.isEmpty())
    }

    @Test fun `after a mark, only the mark deleted, the word is learned with the next key`() {
        typeAt("monady,")
        backspace(); backspace(); backspace()
        assertEquals("monady", text)
        type(" ")
        assertEquals(listOf("monady"), learned)
    }

    @Test fun `a held Backspace over the restored word drops it too`() {
        setText("so ")
        typeAt("monady ")
        backspace()
        assertEquals("so monady", text)
        backspaceRepeat()
        releaseBackspace()
        setText("")
        assertTrue(learned.isEmpty(), "$learned")
    }

    @Test fun `a key typed after the restore keeps it, whatever is deleted later`() {
        typeAt("monady ")
        backspace()
        type(" ")
        assertEquals("monady ", text)
        assertEquals(listOf("monady"), learned)
        repeat(4) { backspace() }
        setText("")
        typeAt("monady ")
        assertEquals("monady ", text, "the restore still protects the word")
    }

    @Test fun `a restore by tapping the typed string is dropped the same way, after the space that followed the pick`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        typeAt("monady ")
        backspace()
        assertEquals("monday", text)
        pick("monady")
        assertEquals("monady ", text)
        backspace()
        assertEquals("monady", text)
        backspace()
        setText("")
        assertTrue(learned.isEmpty(), "$learned")
    }

    @Test fun `with the setting off nothing is held`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARN_ON_RESTORE, false) }
        typeAt("monady ")
        backspace()
        assertEquals("monady", text)
        type(" ")
        assertTrue(learned.isEmpty())
    }

    @Test fun `the word left standing when the field ends is learned`() {
        typeAt("monady ")
        backspace()
        setText("")
        assertEquals(listOf("monady"), learned)
    }

    @Test fun `a slide on Backspace that selects and deletes the word drops it`() {
        type("so "); typeAt("monady ")
        backspace()
        assertEquals("so monady", text)
        val logic = latinIME.mInputLogic
        logic.vbFinishInputForDeleteSwipe(); logic.mConnection.setSelection(5, 9)     // the finger slides back
        logic.vbFinishInputForDeleteSwipe(); logic.mConnection.setSelection(3, 9)
        logic.vbFinishInputForDeleteSwipe(); backspace()                              // and lifts
        assertEquals("so ", text)
        setText("")
        assertTrue(learned.isEmpty(), "$learned")
    }

    @Test fun `another suggestion picked over the restored word drops it`() {
        typeAt("monady ")
        backspace()
        assertEquals("monady", text)
        val other = strip.first { it.equals("monday", ignoreCase = true) }
        pick(other)
        assertEquals(other, text.trim())
        setText("")
        assertTrue(learned.isEmpty(), "$learned")
    }

    @Test fun `a word the history already had gets no use from a restore that is deleted`() {
        repeat(3) {
            typeAt("monady ")
            assertEquals("monday ", text, "round $it")
            backspace()
            repeat(6) { backspace() }
            setText("")
        }
        assertTrue(learned.isEmpty(), "$learned")
    }
}
