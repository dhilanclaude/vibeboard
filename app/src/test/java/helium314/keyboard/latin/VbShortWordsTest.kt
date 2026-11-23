// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.LiveWhy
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
 * Short words (rule version 8, docs/engine-decoder.md section "Short words"): a token of one tap is decoded, so a "j" that slipped from "i" becomes "I"
 * (the decoder's "i" takes the automatic capital), while a letter tapped where it was meant stays. Synthetic taps, a small fake lexicon, the real
 * Suggest and InputLogic (as VbDecoderCorrectsTest).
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
class VbShortWordsTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "i" to 80000L, "a" to 70000L, "it" to 50000L, "is" to 60000L, "in" to 50000L,
        "think" to 20000L, "so" to 40000L, "to" to 90000L, "on" to 40000L, "hello" to 20000L, "cat" to 8000L, "see" to 30000L, "soon" to 9000L)

    @BeforeTest fun decoderOn() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun decoderOff() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    private fun switchTo(on: Boolean) {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, on) }
        setText("")
    }

    /** the keyboard registered j, the tap lies above it towards i (the top edge of j's row) */
    private fun slippedI() = tapKey('j', dxP = 0.12f, dyP = -0.6f)

    @Test fun aLoneJThatSlippedFromIBecomesCapitalI() {
        slippedI()
        assertEquals(LiveWhy.DECIDED, LiveDecoder.reasonFor("j"), "a one-tap token is decoded")
        type(" ")
        assertEquals("I ", text)
    }

    @Test fun aLetterTappedWhereItWasMeantStays() {
        tapKey('k'); type(" ")
        assertEquals("k ", text)
        setText("")
        tapKey('x'); type(" ")
        assertEquals("x ", text)
        setText("")
        tapKey('a'); type(" ")
        assertEquals("a ", text)
    }

    @Test fun aOneLetterChatAbbreviationTypedCleanlyStays() {
        tapKey('s'); tapKey('e'); tapKey('e'); type(" ")
        tapKey('u'); type(" ")
        assertEquals("see u ", text, "u for you next to i: protected as a chat letter")
        setText("")
        tapKey('k'); type(" ")
        assertEquals("k ", text)
    }

    @Test fun withTheSwitchOffNothingChanges() {
        switchTo(false)
        slippedI(); type(" ")
        assertEquals("j ", text)
        assertEquals(LiveWhy.OFF, LiveDecoder.reasonFor("j"))
    }

    @Test fun aTypedIStillGetsTheAutomaticCapitalWithoutTheDecoder() {
        val before = LiveDecoder.decisions
        tapKey('i'); type(" ")
        assertEquals("I ", text)
        assertEquals(before, LiveDecoder.decisions, "the automatic I is a forced correction: the decoder is not asked")
    }
}
