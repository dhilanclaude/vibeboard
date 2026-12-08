// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.personal.PersonalPrefs
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.CorrectionTracker
import dev.vibeboard.typing.LearnedCorrections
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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The personal language store through the real InputLogic: what is recorded when, where nothing is, and what it changes. Synthetic text only. */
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
class VbPersonalStoreTest : VbInputHarness() {
    private val m get() = VbPersonal.model
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "go" to 20000L, "is" to 60000L, "it" to 50000L, "to" to 90000L)

    @BeforeTest fun storeOn() {
        VbPersonal.resetForTest()
        VbPersonal.lockedForTest = false
        VbPersonal.inlineForTest = true
        VbPersonal.init(latinIME)
        setText("")
    }

    @AfterTest fun storeOff() { VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest(); DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    private fun endField() { setText("") }

    @Test fun aWordIsKeptWhenTheNextWordComesAndALinkNeedsBothTyped() {
        type("see you ")
        assertEquals(1.0, m.countOf("see"), 1e-3)
        assertEquals(0.0, m.countOf("you"), "pending until the next word")
        assertEquals("you", VbPersonal.pendingForTest())
        type("soon ")
        endField()
        assertEquals(1.0, m.countOf("you", "see"), 1e-3)
        assertEquals(1.0, m.countOf("soon", "you", "see"), 1e-3)
        assertEquals(1.0, m.countOf("soon"), 1e-3)
    }

    @Test fun aWordDeletedRightAwayIsNotKeptAndTheRetypedWordIs() {
        type("see yuo ")
        repeat(4) { backspace() }
        type("you soon ")
        endField()
        assertEquals(0.0, m.countOf("yuo"))
        assertEquals(1.0, m.countOf("you", "see"), 1e-3)
        assertEquals(1.0, m.countOf("soon", "you"), 1e-3)
    }

    @Test fun aRevertedAutocorrectionTeachesTheTypedWordNotTheCorrection() {
        FakeDictionary.typing["teh"] = listOf(word("the", 600000))
        type("teh ")
        assertEquals("the ", text)
        backspace()                                          // reverts the autocorrection (HeliBoard's setting, on in this harness)
        assertEquals("teh", text.trimEnd())
        type(" cat ")
        endField()
        assertEquals(0.0, m.countOf("the"), "the correction the user rejected")
        assertEquals(1.0, m.countOf("teh"), 1e-3)
    }

    @Test fun anAcceptedCorrectionTeachesTheCorrectedWord() {
        FakeDictionary.typing["teh"] = listOf(word("the", 600000))
        type("teh cat ")
        endField()
        assertEquals(1.0, m.countOf("the"), 1e-3)
        assertEquals(0.0, m.countOf("teh"))
        assertEquals(1.0, m.countOf("cat", "the"), 1e-3)
    }

    @Test fun numbersAndSecretLikeTokensAreNotStoredAndBreakTheChain() {
        type("my code abc12345 is ok and 123456 done ")
        endField()
        for (w in listOf("abc12345", "123456")) assertEquals(0.0, m.countOf(w), w)
        assertEquals(0.0, m.countOf("is", "abc12345"))
        assertEquals(1.0, m.countOf("ok", "is"), 1e-3)
        assertEquals(1.0, m.countOf("code", "my"), 1e-3)
    }

    @Test fun nothingIsRecordedInPrivateFieldsOrWithLearningOff() {
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
        ).forEach { setInputType(it); type("secret words here "); endField() }
        assertTrue(m.isEmpty())
        setInputType(InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setText(""); type("secret words here "); endField()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putBoolean(Settings.PREF_KEY_USE_PERSONALIZED_DICTS, false) }
        setText(""); type("secret words here "); endField()
        assertTrue(m.isEmpty())
        latinIME.prefs().edit { putBoolean(Settings.PREF_KEY_USE_PERSONALIZED_DICTS, true) }
        setText(""); type("open words here "); endField()
        assertEquals(1.0, m.countOf("words", "open"), 1e-3)
    }

    @Test fun nothingIsRecordedOrUsedWhileTheDeviceIsLocked() {
        VbPersonal.lockedForTest = true
        setText("")
        type("lock screen reply ")
        endField()
        assertTrue(m.isEmpty())
        m.observe("seeded", null, null, 1)
        assertNull(VbPersonal.modelForUse())
        VbPersonal.lockedForTest = false
        setText("")
        assertTrue(VbPersonal.modelForUse() != null)
    }

    @Test fun withTheSwitchOffNothingIsRecordedOrUsed() {
        latinIME.prefs().edit { putBoolean(PersonalPrefs.PREF, false) }
        VbPersonal.prefChanged(false)
        setText("")
        type("see you soon ")
        endField()
        assertTrue(m.isEmpty())
        m.observe("seeded", null, null, 1)
        assertNull(VbPersonal.modelForUse())
        VbPersonal.prefChanged(true)
        assertTrue(VbPersonal.modelForUse() != null)
    }

    @Test fun forgetTheLastHourAndRemoveAWord() {
        VbPersonal.nowHourForTest = 1000L
        type("call me later "); endField()
        VbPersonal.nowHourForTest = 1010L
        type("call me now "); endField()
        assertEquals(2.0, m.countOf("me", "call"), 1e-3)
        VbPersonal.forgetRecent(1)
        assertEquals(1.0, m.countOf("me", "call"), 1e-3)
        assertEquals(0.0, m.countOf("now"))
        VbPersonal.removeWord("Me")
        assertEquals(0.0, m.countOf("me"))
        assertEquals(0, m.counts().pairs)
        assertTrue(m.countOf("call") > 0)
        VbPersonal.forgetAll()
        assertTrue(m.isEmpty())
        VbPersonal.nowHourForTest = null
    }

    @Test fun theStoreIsNeverInTheExport() {
        type("zanzibar quokka marmalade zanzibar quokka "); endField()
        assertTrue(m.countOf("quokka", "zanzibar") > 0)
        val data = VbCollect.data() ?: return
        val out = java.io.ByteArrayOutputStream()
        CollectCodec.writeGzip(data, mapOf("app_version" to "test"), out)
        val json = String(java.util.zip.GZIPInputStream(out.toByteArray().inputStream()).readBytes())
        for (w in listOf("zanzibar", "quokka", "marmalade")) assertFalse(w in json, w)
    }

    // ---- the tap decoder

    private fun decoderOn() {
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

    private fun tapKey(ch: Char, dxP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP, 0f)); key(ch.code) }
    private fun slippedCat() { tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t') }

    @Test fun aWordIsKnownToTheDecoderAtItsSecondKeptUseAndTheLogSaysSoWithoutTheWord() {
        decoderOn()
        slippedCat(); type(" ")
        assertEquals("cat ", text, "unknown everywhere: corrected")
        setText("")
        m.observe("cst", null, null, 1)                         // kept once: counted, but an unnoticed typo must not become protected
        slippedCat(); type(" ")
        assertEquals("cat ", text, "one kept use is not enough")
        setText("")
        m.observe("cst", null, null, 1)                         // the second kept use
        slippedCat(); type(" ")
        assertEquals("cst ", text)
        VbCollect.keyboardHidden()
        val ev = VbCollect.data()!!.tuning.ring.toList().filter { it.decoder != null }
        assertTrue(ev.last().decoder!!.knownViaUser)
        assertTrue(ev.last().decoder!!.personalStore >= 0, "the store was in use")
        assertEquals(dev.vibeboard.shadow.LiveDecoder.RULE_VERSION, ev.last().decoder!!.ruleVersion, "the shadow logs the version of the live rule")
        // switched off: today's decision exactly
        latinIME.prefs().edit { putBoolean(PersonalPrefs.PREF, false) }
        VbPersonal.prefChanged(false)
        setText("")
        slippedCat(); type(" ")
        assertEquals("cat ", text)
        VbCollect.keyboardHidden()
        assertEquals(-1, VbCollect.data()!!.tuning.ring.toList().filter { it.decoder != null }.last().decoder!!.personalStore)
    }

    @Test fun aRestoredWordIsKeptAndKnownAtOnceAndCountedOnce() {
        decoderOn()
        slippedCat()
        assertTrue(suggestedWords.willAutoCorrect)
        pick("cst")                                              // the typed string tapped: the correction is rejected (vb_learn_on_restore)
        assertEquals("cst ", text)
        assertTrue(m.userF("cst") >= 100, "known at once")
        type("now ")
        endField()
        assertEquals(1.0, m.countOf("cst"), 1e-3)
    }

    @Test fun aRestoredWordDeletedRightAwayIsTakenBack() {
        decoderOn()
        type("so ")
        slippedCat()
        pick("cst")                                              // restored: kept and known at once
        assertEquals("so cst ", text)
        assertTrue(m.userF("cst") >= 100)
        backspace()                                              // the space after the pick
        assertTrue(m.userF("cst") >= 100, "still kept: only the space went")
        backspace()                                              // into the word: the restore is taken back
        assertEquals("so cs", text)
        assertEquals(-1, m.userF("cst"), "no longer known")
        assertEquals(0.0, m.countOf("cst"), 1e-9)
        assertEquals(0.0, m.countOf("cst", "so"), 1e-9)
        endField()
        assertEquals(0.0, m.countOf("cst"), 1e-9, "the field ends without it")
        assertEquals(1.0, m.countOf("so"), 1e-3, "the word before it stays kept")
    }

    @Test fun inEmailAndAddressFieldsTheStoreIsNotUsedAtAll() {
        m.observe("seeded", null, null, 1); m.observe("seeded", null, null, 1)
        assertTrue(VbPersonal.modelForUse() != null)
        for (t in listOf(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI)) {
            setInputType(InputType.TYPE_CLASS_TEXT or t)
            assertNull(VbPersonal.modelForUse(), "variation $t")
        }
        setInputType(InputType.TYPE_CLASS_TEXT)
        assertTrue(VbPersonal.modelForUse() != null)
    }

    // ---- learning with doubt (docs/engine-decoder.md): the original hazard, synthetic strings

    private fun fixes(w: String): Int { var f = -1; m.forEachEntry { x, i -> if (x == w) f = i.fixes }; return f }

    @Test fun aFragmentLeftThreeTimesIsNotProtectedAfterwardsAndAMadeUpNameUsedThreeTimesIs() {
        DecoderShadow.installLexiconForTest(lexicon)
        repeat(3) { type("ca is zorblat it "); endField() }
        assertEquals(3.0, m.countOf("ca"), 0.05)
        assertEquals(3.0, m.countOf("zorblat"), 0.05)
        assertTrue(m.userF("zorblat") >= 100, "a made-up name outside every dictionary, kept three times, is the user's word")
        assertTrue(m.userF("ca") < 0, "the beginning of a common word kept three times is not protected yet")
        assertTrue(m.doubts("ca"))
        type("ca is it "); endField()
        assertTrue(m.userF("ca") >= 100, "the fourth time the user means it")
    }

    @Test fun aWordFixedByHandMoreOftenThanKeptLosesItsProtectionAndAJustTypedWordIsNoFix() {
        DecoderShadow.installLexiconForTest(lexicon)
        repeat(2) { type("zorblat it "); endField() }
        assertTrue(m.userF("zorblat") >= 100)
        VbPersonal.onFixed("zorblat")
        assertEquals(1, fixes("zorblat"))
        assertTrue(m.userF("zorblat") >= 100, "once after two keeps is not more often than kept")
        VbPersonal.onStripPick("zorblat", "Zorblat")         // the same string with another capital: no fix
        assertEquals(1, fixes("zorblat"))
        VbPersonal.onStripPick("zorblat", "zorbit")           // another word picked from the strip over it
        assertEquals(2, fixes("zorblat"))
        assertTrue(m.userF("zorblat") < 0, "fixed twice, kept twice")
        // a word typed a moment ago is the recorder's pending word: deleting it is the unlearning, not a fix
        type("blargh ")
        assertEquals("blargh", VbPersonal.pendingForTest())
        VbPersonal.onFixed("blargh")
        endField()
        assertEquals(0, fixes("blargh"))
    }
    @Test fun aLearnedCorrectionDoesNotTakeATargetTheStoreDoubts() {
        DecoderShadow.installLexiconForTest(lexicon)
        repeat(3) { type("ca is zorblat it "); endField() }
        assertTrue(m.doubts("ca"), "a fragment kept three times is doubted")
        assertTrue(m.userF("zorblat") >= 100)
        LearnedCorrections.resetForTest()
        assertFalse(LearnedCorrections.acceptsTarget("ca")); assertFalse(LearnedCorrections.acceptsTarget("Ca"), "by the normalized form")
        assertTrue(LearnedCorrections.acceptsTarget("zorblat")); assertTrue(LearnedCorrections.acceptsTarget("never-seen"))
        // the user's own correction to the fragment makes no pair; one to a word the store knows does
        LearnedCorrections.finished(CorrectionTracker.Outcome("cst", "ca", 0, true, null, "pick"))
        assertEquals(0, LearnedCorrections.pairCount())
        LearnedCorrections.finished(CorrectionTracker.Outcome("zorblta", "zorblat", 0, true, null, "pick"))
        assertEquals(1, LearnedCorrections.pairCount())
        LearnedCorrections.resetForTest()
    }

}
