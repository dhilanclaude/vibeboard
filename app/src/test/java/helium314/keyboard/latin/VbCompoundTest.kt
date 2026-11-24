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
import kotlin.test.assertTrue

/**
 * Hyphens (rule version 10, docs/engine-decoder.md section "Hyphens"): a compound typed with hyphens is decided side by side whichever corrector acts, the
 * hyphen stays, known sides (a personal technical word after "non-") are kept, a run-on of a hyphenated dictionary word becomes that word (decoder acting).
 * Synthetic taps, a small fake lexicon, the real Suggest and InputLogic. The hyphen is typed without a tap (a long press), as on the phone.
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
class VbCompoundTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "is" to 60000L, "self" to 3000L, "esteem" to 2000L, "cat" to 8000L, "well" to 20000L,
        "known" to 9000L, "non" to 800L, "technical" to 2500L, "it" to 50000L, "a" to 70000L, "i" to 80000L)

    @BeforeTest fun decoderOn() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon, listOf("well-known" to 100))
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun decoderOff() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    /** a hyphen from a long press: no tap of the letter layout */
    private fun hyphen() { t += 400; key('-'.code) }

    private fun typeClean(s: String) { for (c in s) if (c == '-') hyphen() else tapKey(c) }

    private fun switchTo(on: Boolean) {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, on) }
        setText("")
    }

    /** "selg-esteen": g registered where f was aimed (f is left of g), n registered where m was aimed (m is right of n) */
    private fun typeSlippedSelfEsteem() {
        typeClean("sel"); tapKey('g', dxP = -0.62f); hyphen(); typeClean("estee"); tapKey('n', dxP = 0.62f)
    }

    @Test fun eachSideIsCorrectedAndTheHyphenStaysDecoderActing() {
        typeSlippedSelfEsteem()
        assertEquals(LiveWhy.DECIDED, LiveDecoder.reasonFor("selg-esteen"), "the hyphenated token is decided")
        type(" ")
        assertEquals("self-esteem ", text)
    }

    @Test fun eachSideIsCorrectedAndTheHyphenStaysHeliBoardActing() {
        switchTo(false)
        typeSlippedSelfEsteem()
        type(" ")
        assertEquals("self-esteem ", text)
    }

    @Test fun aPersonalTechnicalWordAfterAPrefixIsKept() {
        FakeDictionary.user["kubelet"] = 111
        for (on in listOf(true, false)) {
            switchTo(on)
            typeClean("non-kubelet")
            type(" ")
            assertEquals("non-kubelet ", text, "decoder acting: $on")
        }
        // a slip in the personal word is still corrected toward it (it is a candidate like any word the user's dictionaries know)
        switchTo(true)
        typeClean("non-kubele"); tapKey('r', dxP = -0.62f)   // r registered where t was aimed (t is right of r)
        type(" ")
        assertEquals("non-kubelet ", text)
    }

    @Test fun aCompoundOfKnownSidesIsKeptAndItsCompletionOffered() {
        typeClean("non-cat")
        type(" ")
        assertEquals("non-cat ", text)
        setText("")
        typeClean("non-tech")
        val strip = (0 until latinIME.mInputLogic.mSuggestedWords.size).map { latinIME.mInputLogic.mSuggestedWords.getWord(it) }
        assertTrue("non-technical" in strip, strip.toString())
    }

    @Test fun aRunOnOfAHyphenatedDictionaryWordBecomesIt() {
        typeClean("wellknown")
        type(" ")
        assertEquals("well-known ", text)
    }

    @Test fun tokensWithDigitsOrDoubledHyphensAreLeftAlone() {
        typeClean("x--y")
        type(" ")
        assertEquals("x--y ", text)
    }
}
