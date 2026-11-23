// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.View
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Implements(AudioAndHapticFeedbackManager::class)
class VbShadowFeedback {
    @Implementation
    fun performHapticFeedback(view: View?, event: HapticEvent) { haptics.add(event) }
    @Implementation
    fun performAudioFeedback(code: Int, event: HapticEvent) { sounds.add(code) }

    companion object {
        val haptics = mutableListOf<HapticEvent>()
        val sounds = mutableListOf<Int>()
    }
}

/** Every deletion step has the feedback of a key press: the press, each word step of a hold, each character repeat; nothing for a repeat where nothing is deleted; every press has it. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
    VbShadowFeedback::class,
])
class VbDeletionFeedbackTest : VbInputHarness() {
    @BeforeTest fun clear() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        VbShadowFeedback.haptics.clear()
        VbShadowFeedback.sounds.clear()
    }

    /** what KeyboardActionListenerImpl does: feedback in onPressKey (repeatCount 0 for the press), then the key code */
    private fun press() {
        latinIME.hapticAndAudioFeedback(KeyCode.DELETE, 0, HapticEvent.KEY_PRESS)
        backspace()
    }

    private fun repeat(n: Int) {
        latinIME.hapticAndAudioFeedback(KeyCode.DELETE, n, HapticEvent.KEY_REPEAT)
        backspaceRepeat()
    }

    @Test fun `the press and every word step of a hold`() {
        typeAt("alpha beta gamma delta ")
        press()
        assertEquals(1, VbShadowFeedback.haptics.size)
        (1..10).forEach { repeat(it) }
        assertEquals("", text)
        assertEquals(1 + 4, VbShadowFeedback.haptics.size) // the press and four words, not ten repeats
        assertTrue(VbShadowFeedback.haptics.all { it == HapticEvent.KEY_PRESS })
        assertEquals(List(5) { KeyCode.DELETE }, VbShadowFeedback.sounds)
        releaseBackspace()
    }

    @Test fun `every character repeat when the word setting is off`() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_HOLD_BACKSPACE_WORDS, false) }
        typeAt("alpha beta ")
        press()
        (1..5).forEach { repeat(it) }
        assertEquals(6, VbShadowFeedback.haptics.size)
        assertEquals(6, VbShadowFeedback.sounds.size)
        releaseBackspace()
    }

    @Test fun `repeats give nothing where nothing is deleted, a press always has its feedback`() {
        setText("")
        latinIME.hapticAndAudioFeedback(KeyCode.DELETE, 0, HapticEvent.KEY_PRESS) // the press at the start of the field: feedback anyway
        (1..5).forEach { latinIME.hapticAndAudioFeedback(KeyCode.DELETE, it, HapticEvent.KEY_REPEAT) }
        assertEquals(1, VbShadowFeedback.haptics.size)
        assertEquals(1, VbShadowFeedback.sounds.size)
        typeAt("ab")
        VbShadowFeedback.haptics.clear()
        press()
        repeat(1) // the word step deletes the "a"
        repeat(2) // paced: nothing deleted, no feedback
        repeat(3)
        assertEquals("", text)
        assertEquals(2, VbShadowFeedback.haptics.size)
        repeat(4) // the start of the field
        repeat(5)
        assertEquals(2, VbShadowFeedback.haptics.size)
    }
}
