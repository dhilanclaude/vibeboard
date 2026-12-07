// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.VbComplete
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A word the user removed from the strip (long press, bin icon: the dictionary facilitator blacklists it) must not come back through the word decoder, which reads its own
 * lexicon: not as a completion, not as the autocorrection.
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
class VbBlockedWordsTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "tomorrow" to 9000L, "to" to 90000L, "on" to 40000L, "i" to 80000L, "is" to 60000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null); DecoderShadow.ngramLoadRequests = 0
        DecoderShadow.installLexiconForTest(lexicon)
        VbComplete.resetForTest()
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun tearDown() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); VbComplete.resetForTest(); FakeDictionary.blocked.clear() }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    private fun switchTo(completions: Boolean, decoder: Boolean) {
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_COMPLETIONS, completions)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, decoder)
        }
        setText("")
    }

    @Test fun aRemovedWordIsNotOfferedAsACompletion() {
        switchTo(true, false)
        "tomo".forEach { tapKey(it) }
        assertTrue("tomorrow" in strip.drop(2).take(2), "control: offered without the block: $strip")
        setText("")
        FakeDictionary.blocked.add("tomorrow")
        "tomo".forEach { tapKey(it) }
        assertFalse("tomorrow" in strip, "a removed word stays out of the strip: $strip")
    }

    @Test fun aRemovedWordIsNotTheAutocorrection() {
        switchTo(false, true)
        tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t')
        assertTrue(suggestedWords.willAutoCorrect, "control: the decoder corrects cst: $strip")
        setText("")
        FakeDictionary.blocked.add("cat")
        tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t')
        type(" ")
        assertEquals("cst ", text, "a removed word is not what Space inserts")
    }
}
