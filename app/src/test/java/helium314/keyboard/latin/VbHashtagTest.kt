// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.HandleCorrect
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.SpaceRepair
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
 * Hashtags (a token that starts with "#"): the same rules as handles, as their own kind. Synthetic taps.
 * a handle typed before (dev.vibeboard.shadow.HandleCorrect), offered as completions, never mixed with words, nothing in private fields. Synthetic taps.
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
open class VbHashtagTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "john" to 9000L, "smith" to 6000L, "jane" to 5000L, "how" to 40000L,
        "are" to 60000L, "you" to 90000L, "hey" to 20000L, "is" to 60000L, "it" to 50000L, "a" to 100000L, "i" to 80000L)
    private val m get() = VbPersonal.model

    @BeforeTest fun setUp() {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false)
        }
        VbPersonal.resetForTest(); VbPersonal.lockedForTest = false; VbPersonal.inlineForTest = true; VbPersonal.init(latinIME)
        HandleCorrect.resetForTest(); SpaceRepair.resetForTest(); SpaceRepair.runner = { it.run() }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun tearDown() {
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); SpaceRepair.resetForTest(); HandleCorrect.resetForTest()
        VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest()
    }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f, registered: Char = ch) {
        t += 180
        VbCollect.onTap(TestKb.tap(registered.code, t, dxP, dyP))
        key(registered.code)
    }
    /** "@" and the handle's letters at their key centers, then Space */
    private fun handle(name: String) { type("#"); name.forEach { tapKey(it) }; type(" ") }
    /** "#johnsmith" whose last tap was meant for h but landed just across the border on j (the keyboard registered j) */
    private fun slippedJohnSmith() { type("#"); "johnsmit".forEach { tapKey(it) }; tapKey('j', dxP = -0.45f) }   // offsets are from the registered key's center
    private fun known(): Set<String> = HashSet<String>().also { s -> m.forEachHandle('#') { h, _ -> s += h } }
    private fun switch(pref: String, on: Boolean) { latinIME.prefs().edit { putBoolean(pref, on) }; setText("") }

    @Test fun aHandleIsLearnedFromTheSecondUseAsAHandleOnly() {
        handle("johnsmith")
        assertEquals(1, m.handleUses('#', "johnsmith")); assertTrue(known().isEmpty(), "known from the second use")
        handle("johnsmith")
        assertEquals(setOf("johnsmith"), known())
        // never a word: not in the store's words, not a context, not a user word of the decoder
        assertEquals(-1, m.userF("johnsmith")); assertEquals(0.0, m.countOf("johnsmith"))
        val words = ArrayList<String>(); VbPersonal.forEachTrieWord { w, _ -> words += w }
        assertTrue(words.none { it.contains("johnsmith") }, words.toString())
    }

    @Test fun aUsernameWithAnUnderscoreIsKeptWhole() {
        repeat(2) { type("#"); "john".forEach { tapKey(it) }; type("_"); "smith".forEach { tapKey(it) }; type(" ") }
        assertEquals(setOf("john_smith"), known())
        assertEquals(0, m.handleUses('#', "john"))
    }

    @Test fun aNeighbourKeySlipIsCorrectedTowardAKnownHandle() {
        handle("johnsmith"); handle("johnsmith")
        slippedJohnSmith(); type(" ")
        assertTrue(text.endsWith("#johnsmith "), text)
        assertEquals(1L, VbCollect.data()!!.stats.counterTotal("hashtags.corrected"))
    }

    @Test fun anUnknownHandleOrACleanTapOnAnotherKeyIsLeftAlone() {
        handle("johnsmith"); handle("johnsmith")
        handle("janesmith")
        assertTrue(text.endsWith("#janesmith "), text)
        handle("johnsmitj")                                              // the j tapped at its center: meant
        assertTrue(text.endsWith("#johnsmitj "), text)
    }

    @Test fun aHandleTypedOnceBeforeIsNeverCorrected() {
        handle("johnsmith"); handle("johnsmith"); handle("johnsmitj")
        slippedJohnSmith(); type(" ")
        assertTrue(text.endsWith("#johnsmitj "), text)
    }

    @Test fun wordsAndHandlesDoNotMix() {
        repeat(2) { "johnsmith".forEach { tapKey(it) }; type(" ") }          // an ordinary word, twice
        assertTrue(known().isEmpty(), "an ordinary word is no handle")
        slippedJohnSmith(); type(" ")
        assertTrue(text.endsWith("#johnsmitj "), text)                       // no known handle: left alone
        handle("hello"); handle("hello")
        assertTrue("hello" in known(), known().toString())
        assertEquals(-1, m.userF("hello"), "a handle never becomes a word of the store")
    }

    @Test fun knownHandlesAreOfferedAsCompletions() {
        handle("johnsmith"); handle("johnsmith")
        type("#"); "joh".forEach { tapKey(it) }
        assertTrue("johnsmith" in strip, strip.toString())
    }

    @Test fun nothingIsKeptInPrivateFields() {
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        handle("johnsmith"); handle("johnsmith")
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        switch(Settings.PREF_ALWAYS_INCOGNITO_MODE, true)
        handle("johnsmith"); handle("johnsmith")
        switch(Settings.PREF_ALWAYS_INCOGNITO_MODE, false)
        assertEquals(0, m.handleUses('#', "johnsmith"))
    }

    @Test fun aRestoreThroughTheStripProtectsTheTypedHandle() {
        handle("johnsmith"); handle("johnsmith")
        slippedJohnSmith(); type(" ")
        assertTrue(text.endsWith("#johnsmith "), text)
        backspace()
        assertTrue("johnsmitj" in strip, strip.toString())
        pick("johnsmitj")
        assertTrue(text.endsWith("#johnsmitj "), text)
        assertTrue("johnsmitj" in known(), "a restore makes it known at once")
        slippedJohnSmith(); type(" ")
        assertTrue(text.endsWith("#johnsmitj "), text)
    }

    @Test fun withTheDecoderActingTheSameHappens() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        handle("johnsmith"); handle("johnsmith")
        slippedJohnSmith(); type(" ")
        assertTrue(text.endsWith("#johnsmith "), text)
        handle("janesmith")
        assertTrue(text.endsWith("#janesmith "), text)
    }

    private fun knownAt(): Set<String> = HashSet<String>().also { s -> m.forEachHandle('@') { h, _ -> s += h } }
    private fun at(name: String) { type("@"); name.forEach { tapKey(it) }; type(" ") }

    @Test fun aHashtagIsNeverCorrectedTowardAHandleNorAHandleTowardAHashtag() {
        at("johnsmith"); at("johnsmith")                                 // a known handle
        assertTrue(known().isEmpty(), "a handle is no hashtag")
        slippedJohnSmith(); type(" ")
        assertTrue(text.endsWith("#johnsmitj "), text)                   // the hashtag slip is not pulled toward the handle
        handle("johnsmith"); handle("johnsmith")                         // now a known hashtag as well
        assertEquals(setOf("johnsmith"), known()); assertEquals(setOf("johnsmith"), knownAt())
        type("@"); "johnsmit".forEach { tapKey(it) }; tapKey('j', dxP = -0.45f); type(" ")
        assertTrue(text.endsWith("@johnsmith "), text)                   // the handle slip is corrected toward the handle
    }

    @Test fun aHashtagIsNotACorrectedToADictionaryWord() {
        FakeDictionary.typing["helo"] = listOf(helium314.keyboard.latin.FakeDictionary.word("hello", 10000))
        type("#"); "helo".forEach { tapKey(it) }; type(" ")
        assertTrue(text.endsWith("#helo "), text)
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        type("#"); "helo".forEach { tapKey(it) }; type(" ")
        assertTrue(text.endsWith("#helo "), text)
    }

    @Test fun aHashAndANumberAHeadingOrAHashInsideAWordAreLeftAlone() {
        repeat(2) { type("#"); "42".forEach { tapKey(it) }; type(" ") }
        repeat(2) { type("# "); "heading".forEach { tapKey(it) }; type(" ") }
        repeat(2) { "c".forEach { tapKey(it) }; type("#"); "sharp".forEach { tapKey(it) }; type(" ") }
        assertTrue(known().isEmpty(), known().toString())
        assertEquals(0, m.handleUses('#', "42")); assertEquals(0, m.handleUses('#', "heading")); assertEquals(0, m.handleUses('#', "sharp"))
        assertTrue(m.userF("heading") >= -1)
    }

    @Test fun aHashtagIsKeptAcrossUnderscores() {
        repeat(2) { type("#"); "john".forEach { tapKey(it) }; type("_"); "smith".forEach { tapKey(it) }; type(" ") }
        assertEquals(setOf("john_smith"), known())
    }

    @Test fun aUsernameWithAnUnderscoreIsKeptWholeWithUrlDetection() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        repeat(2) { type("#"); "john".forEach { tapKey(it) }; type("_"); "smith".forEach { tapKey(it) }; type(" ") }
        assertEquals(setOf("john_smith"), known())
        assertEquals(0, m.handleUses('#', "john"))
    }

    @Test fun aHashtagIsKeptAcrossUnderscoresWithUrlDetection() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        repeat(2) { type("#"); "john".forEach { tapKey(it) }; type("_"); "smith".forEach { tapKey(it) }; type(" ") }
        assertEquals(setOf("john_smith"), known())
    }
}
