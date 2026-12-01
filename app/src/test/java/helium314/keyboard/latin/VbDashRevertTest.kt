// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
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

/**
 * A word that was autocorrected, then Backspace over its Space: typing on goes on from the word as corrected ("the-"), not from the string that was
 * typed ("teh-"). The typed string comes back only through the strip (or Backspace, with its setting on).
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
class VbDashRevertTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "that" to 40000L, "it" to 50000L, "is" to 60000L, "thes" to 10L)

    @BeforeTest fun decoderOn() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)   // the Vibeboard default
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null); DecoderShadow.ngramLoadRequests = 0; DecoderShadow.captureNanos = 0; DecoderShadow.captureCount = 0
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun decoderOff() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    private fun tapKey(ch: Char) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, 0f, 0f))
        key(ch.code)
    }

    private fun typeTaps(word: String) = word.forEach { tapKey(it) }

    /** the keyboard's own corrector (the dictionary's suggestion) */
    private fun stockCorrectedThenBackspace(): String {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false) }
        setText("")
        FakeDictionary.typing["teh"] = listOf(FakeDictionary.word("the", 20000000))
        typeTaps("teh"); type(" ")
        assertEquals("the ", text, "the correction")
        backspace()
        return text
    }

    /** the decoder's correction: "cat" typed with the a landing on the s key */
    private fun decoderCorrectedThenBackspace(): String {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true) }
        setText("")
        tapKey('c'); t += 180; VbCollect.onTap(TestKb.tap('s'.code, t, -0.45f, 0f)); key('s'.code); tapKey('t'); type(" ")
        assertEquals("cat ", text, "the correction")
        backspace()
        return text
    }

    @Test fun aDashAfterBackspaceOverACorrectedWordContinuesTheCorrectedWord() {
        assertEquals("the", stockCorrectedThenBackspace())
        tapKey('-')
        assertEquals("the-", text)
        setText("")
        assertEquals("cat", decoderCorrectedThenBackspace())
        tapKey('-')
        assertEquals("cat-", text)
    }

    @Test fun anApostropheAfterBackspaceOverACorrectedWordContinuesTheCorrectedWord() {
        stockCorrectedThenBackspace()
        tapKey('\'')
        assertEquals("the'", text)
    }

    @Test fun aLetterAfterBackspaceOverACorrectedWordContinuesTheCorrectedWord() {
        stockCorrectedThenBackspace()
        tapKey('s')
        assertEquals("thes", text)
    }

    @Test fun theTypedStringStillComesBackThroughTheStrip() {
        stockCorrectedThenBackspace()
        assertEquals(listOf("the", "teh"), strip.take(2))
        pick("teh")
        assertEquals("teh ", text)
    }

    @Test fun aDashAfterACorrectionThatChangedTheLengthContinuesTheCorrectedWord() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false) }
        setText("")
        FakeDictionary.typing["helo"] = listOf(FakeDictionary.word("hello", 20000000))
        typeTaps("helo"); type(" ")
        assertEquals("hello ", text)
        backspace()
        tapKey('-')
        assertEquals("hello-", text)
    }

    @Test fun aWordThatWasNotCorrectedIsUnchanged() {
        typeTaps("cat"); type(" ")
        assertEquals("cat ", text)
        backspace()
        tapKey('-')
        assertEquals("cat-", text)
    }

    @Test fun withBackspaceRevertingTheDashFollowsTheRevertedWord() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true); putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false) }
        setText("")
        FakeDictionary.typing["teh"] = listOf(FakeDictionary.word("the", 20000000))
        typeTaps("teh"); type(" ")
        backspace()
        assertEquals("teh", text, "the setting asks for the undo")
        tapKey('-')
        assertEquals("teh-", text)
    }
}
