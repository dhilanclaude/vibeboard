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
import helium314.keyboard.latin.FakeDictionary.word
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
 * vb_learn_on_restore: a word restored by tapping the typed string after an autocorrection (Backspace, then the left token of the strip) is learned at once,
 * so that one restore protects it, with the decoder switch on and off, through the real InputLogic. The fake facilitator stands in for the history
 * dictionary: what it does for a restored word (valid at once) is the native behavior argued in docs/engine-decoder.md section 14, which a JVM test cannot run.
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
class VbLearnOnRestoreTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "i" to 80000L, "cut" to 3000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)   // the Vibeboard default: the word comes back with its strip
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null); DecoderShadow.ngramLoadRequests = 0
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun tearDown() { DecoderShadow.inlineForTest = false; DecoderShadow.nowForTest = null; DecoderShadow.reset(); LiveDecoder.reset() }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    private fun switchTo(on: Boolean) {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, on) }
        setText("")
    }

    /** "cat" with the a tap landing on the s key */
    private fun slippedCat() { tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t') }

    /** "cst" typed with the middle tap on the d key, but so near to s that "cst" explains it (a slip on the restored word) */
    private fun slipOnCst() { tapKey('c'); tapKey('d', dxP = -0.55f); tapKey('t') }

    /** Backspace after the correction, then the left token of the strip: what the user does to get the typed word back */
    private fun restore(typed: String, corrected: String) {
        backspace()
        assertEquals(corrected, text, "Backspace only removes the space")
        pick(typed)
        assertEquals("$typed ", text)
        type("a")                                                   // something typed after it: the restored word stays
    }

    @Test fun oneRestoreProtectsTheWordWithTheSwitchOn() {
        slippedCat(); type(" ")
        assertEquals("cat ", text, "the decoder corrects the slip")
        restore("cst", "cat")
        assertEquals(listOf("cst"), VbShadowFacilitator.restoredWords, "learned with the next key, as a restored word")
        assertEquals(111, FakeDictionary.user["cst"])
        setText("")
        slippedCat(); type(" ")
        assertEquals("cst ", text, "one restore was enough: the same taps are no longer corrected")
    }

    @Test fun oneRestoreProtectsTheWordWithTheSwitchOff() {
        FakeDictionary.typing["cst"] = listOf(word("cat", 20000000))
        switchTo(false)
        slippedCat(); type(" ")
        assertEquals("cat ", text, "stock autocorrect changes it")
        restore("cst", "cat")
        assertEquals(listOf("cst"), VbShadowFacilitator.restoredWords)
        setText("")
        slippedCat(); type(" ")
        assertEquals("cst ", text, "stock autocorrect leaves the restored word alone")
    }

    @Test fun withoutThePreferenceTheRestoreIsAnOrdinaryAdditionAndTheWordStaysUnprotected() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARN_ON_RESTORE, false) }
        setText("")
        slippedCat(); type(" ")
        restore("cst", "cat")
        assertTrue(VbShadowFacilitator.restoredWords.isEmpty())
        assertTrue("cst" in VbShadowFacilitator.learnedWords, "added the ordinary way (it becomes valid at its second use)")
        setText("")
        slippedCat(); type(" ")
        assertEquals("cat ", text, "corrected again, as before this preference existed")
    }

    @Test fun tappingTheTypedStringBeforeSpaceRestoresToo() {
        slippedCat()
        assertTrue(suggestedWords.willAutoCorrect)
        pick("cst")
        assertEquals("cst ", text)
        type("a")
        assertEquals(listOf("cst"), VbShadowFacilitator.restoredWords)
    }

    @Test fun aWordTypedAndKeptWithoutAnyRestoreIsLearnedTheOrdinaryWay() {
        tapKey('g'); tapKey('o'); type(" ")
        assertTrue(VbShadowFacilitator.restoredWords.isEmpty())
        assertTrue("go" in VbShadowFacilitator.learnedWords)
        // picking a suggestion that is not the typed string of a correction is not a restore either
        setText("")
        slippedCat(); type(" ")
        backspace()
        pick("cat")
        assertTrue(VbShadowFacilitator.restoredWords.isEmpty())
    }

    @Test fun aSlipOnTheRestoredWordIsCorrectedToIt() {
        slippedCat(); type(" ")
        restore("cst", "cat")
        // the decoder reads the user dictionaries again at the next idle moment, not after the usual 60 s
        var now = 200_000L
        DecoderShadow.nowForTest = { now }
        now += 4_000; DecoderShadow.idleCheckForTest(now)
        setText("")
        slipOnCst(); type(" ")
        assertEquals("cst ", text, "the slip on the restored word is corrected to it, not to the lexicon word cat")
    }

    @Test fun nothingIsLearnedInAPasswordField() {
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        slippedCat(); type(" ")
        backspace()
        assertTrue(VbShadowFacilitator.restoredWords.isEmpty() && VbShadowFacilitator.learnedWords.isEmpty() && FakeDictionary.user.isEmpty(),
            "restored: ${VbShadowFacilitator.restoredWords}, learned: ${VbShadowFacilitator.learnedWords}")
    }

    @Test fun nothingIsLearnedWhileIncognito() {
        slippedCat(); type(" ")
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        VbShadowFacilitator.learnedWords.clear()                          // what the first word's own commit learned, before incognito
        setText("")
        slippedCat(); type(" ")
        backspace()
        val strip = strip
        if ("cst" in strip) pick("cst")
        assertTrue(VbShadowFacilitator.restoredWords.isEmpty() && VbShadowFacilitator.learnedWords.isEmpty() && FakeDictionary.user.isEmpty(),
            "restored: ${VbShadowFacilitator.restoredWords}, learned: ${VbShadowFacilitator.learnedWords}")
    }

    @Test fun backspaceThatRevertsTheAutocorrectionRestoresToo() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true) }
        setText("")
        slippedCat(); type(" ")
        assertEquals("cat ", text)
        backspace()
        assertEquals("cst", text, "the stock revert puts the typed string back")
        type(" ")
        assertEquals("cst ", text)
        assertEquals(listOf("cst"), VbShadowFacilitator.restoredWords)
    }
}
