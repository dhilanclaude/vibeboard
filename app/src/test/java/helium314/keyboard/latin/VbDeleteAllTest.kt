// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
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
import kotlin.test.assertFalse

/** Text typed, then deleted completely (by taps, by holding, or both): nothing of it may come back with the next letters. */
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
class VbDeleteAllTest : VbInputHarness() {
    @kotlin.test.BeforeTest fun vibeboardDefaults() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000))
    }

    private var lag = false

    /** runs [body] with an editor that tells about every change, and again with one whose reads still answer with the text from before the change */
    private fun both(body: () -> Unit) {
        for (l in listOf(false, true)) {
            lag = l
            ShadowInputMethodService.staleReadsLeft = 0
            setText("")
            try { body() } catch (e: Throwable) { throw AssertionError("lagging reads: $l: ${e.message}", e) }
        }
    }

    private fun withUpdate(laggy: Boolean = lag, op: () -> Unit) {
        val s = ShadowInputMethodService.selectionStart; val e = ShadowInputMethodService.selectionEnd
        if (laggy) { ShadowInputMethodService.staleText = ShadowInputMethodService.textBeforeCursor; ShadowInputMethodService.staleReadsLeft = 2 }
        op()
        latinIME.onUpdateSelection(s, e, ShadowInputMethodService.selectionStart, ShadowInputMethodService.selectionEnd,
            ShadowInputMethodService.composingStart, ShadowInputMethodService.composingEnd)
        handleMessages()
    }
    private fun bs() = withUpdate { backspace() }
    private fun rep(ms: Long) = withUpdate { backspaceRepeat(ms) }
    private fun letter(c: Char) = withUpdate(false) { key(c.code) }
    private fun typeU(s: String) = s.forEach { letter(it) }

    private fun tapsToEmpty() {
        var guard = 0
        while (text.isNotEmpty() && guard++ < 50) bs()
        assertEquals("", text)
    }

    /** the press (one character), then key repeats every 150 ms until [stopAt] chars are left or the text is empty; then the release */
    private fun holdTo(stopAt: Int = 0) {
        bs()
        var guard = 0
        while (text.length > stopAt && guard++ < 60) rep(150)
        releaseBackspace()
        assertEquals(stopAt, text.length.coerceAtLeast(stopAt))
    }

    private fun assertNothingComesBack(round: String) {
        val steps = "aha".map { letter(it); text }
        assertEquals(listOf("a", "ah", "aha"), steps, round)
        assertEquals("aha", composer.typedWord, round)
        assertEquals("aha", ShadowInputMethodService.composingText, round)
    }

    @Test fun `taps to empty after a typed word with a mark`() { both {
        typeU("ah,"); assertEquals("ah, ", text)
        tapsToEmpty(); assertNothingComesBack("taps")
    }
    }

    @Test fun `hold to empty after a typed word with a mark`() { both {
        typeU("ah,"); assertEquals("ah, ", text)
        holdTo(0); assertEquals("", text); assertNothingComesBack("hold")
    }
    }

    @Test fun `hold, release in the middle, then taps to empty`() { both {
        typeU("ah, bo,")
        holdTo(4)
        tapsToEmpty(); assertNothingComesBack("mixed")
    }
    }

    @Test fun `taps, then a hold to empty`() { both {
        typeU("ah, bo,")
        bs(); bs(); bs()
        holdTo(0); assertNothingComesBack("taps then hold")
    }
    }

    @Test fun `two remembered words`() { both {
        typeU("ah, ah, ")
        holdTo(0); assertNothingComesBack("two words, hold")
        typeU(", ")
        tapsToEmpty(); assertNothingComesBack("two words, taps")
    }
    }

    @Test fun `after a tapped suggestion`() { both {
        typeAt("helo")
        pick(strip.first { it != "helo" }); typeU(",")
        assertEquals("hello, ", text)
        holdTo(0); assertNothingComesBack("pick, hold")
        typeAt("helo"); pick(strip.first { it != "helo" }); typeU(",")
        tapsToEmpty(); assertNothingComesBack("pick, taps")
    }
    }

    @Test fun `the rounds one after the other like in the recording`() { both {
        typeU("ah,"); holdTo(0); assertNothingComesBack("round 1")
        typeU(", "); holdTo(0); assertNothingComesBack("round 2")
        typeU("test"); holdTo(0)
        assertFalse(text.isNotEmpty())
        assertEquals(listOf("t", "te", "tes", "test"), "test".map { letter(it); text }, "round 3")
    }
    }
}
