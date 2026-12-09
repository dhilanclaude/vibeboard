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
 * A word the user restored (rejected its autocorrection) and then deleted right away, before typing anything else: what the restore learned is taken back
 * (InputLogic.vbTakeBackRestore). The fake facilitator stands in for the history dictionary (VbShadowFacilitator.takeBackRestoredWord).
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

    private val takenBack get() = VbShadowFacilitator.takenBackWords

    @Test fun `Backspace into the word just restored takes the restore back, and the word is corrected again next time`() {
        typeAt("monady ")
        assertEquals("monday ", text)
        backspace()
        assertEquals("monady", text, "the undo")
        assertEquals(listOf("monady"), VbShadowFacilitator.restoredWords)
        assertTrue(takenBack.isEmpty())
        backspace()
        assertEquals("monad", text)
        assertEquals(listOf("monady"), takenBack, "rejected the correction, then the word: neither is learned")
        backspace()
        assertEquals(listOf("monady"), takenBack, "once")
        setText("")
        typeAt("monady ")
        assertEquals("monday ", text, "nothing protects the word any more")
    }

    @Test fun `after a mark, the Backspace that deletes the mark keeps it, the next one into the word takes it back`() {
        typeAt("monady,")
        backspace(); backspace()
        assertEquals("monady,", text)
        backspace()
        assertEquals("monady", text)
        assertTrue(takenBack.isEmpty(), "only the mark went")
        backspace()
        assertEquals(listOf("monady"), takenBack)
    }

    @Test fun `a held Backspace over the restored word takes it back too`() {
        setText("so ")
        typeAt("monady ")
        backspace()
        assertEquals("so monady", text)
        backspaceRepeat()
        releaseBackspace()
        assertEquals(listOf("monady"), takenBack, "text \"$text\"")
    }

    @Test fun `a key typed after the restore keeps it, whatever is deleted later`() {
        typeAt("monady ")
        backspace()
        type(" ")
        assertEquals("monady ", text)
        repeat(4) { backspace() }
        assertTrue(takenBack.isEmpty(), "text \"$text\"")
        setText("")
        typeAt("monady ")
        assertEquals("monady ", text, "the restore still protects the word")
    }

    @Test fun `a restore by tapping the typed string is taken back the same way, after the space that followed the pick`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        typeAt("monady ")
        backspace()
        assertEquals("monday", text)
        pick("monady")
        assertEquals("monady ", text)
        assertEquals(listOf("monady"), VbShadowFacilitator.restoredWords)
        backspace()
        assertEquals("monady", text)
        assertTrue(takenBack.isEmpty(), "only the space went")
        backspace()
        assertEquals(listOf("monady"), takenBack)
    }

    @Test fun `nothing is taken back when the restore learned nothing`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARN_ON_RESTORE, false) }
        typeAt("monady ")
        backspace()
        assertEquals("monady", text)
        backspace()
        assertTrue(takenBack.isEmpty())
    }
}
