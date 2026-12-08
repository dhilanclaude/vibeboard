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
 * Words after a sign (/ @ # a backslash, $ ! : . -) and web addresses typed in ordinary fields: kept as their own classes of the personal store (one table),
 * offered in the strip, never kept in private fields, forgotten with the store. Synthetic taps.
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
open class VbSigilTest : VbInputHarness() {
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

    private fun tapKey(ch: Char) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, 0f, 0f)); key(ch.code) }
    /** a sign (or any prefix) and the letters at their key centers, then Space */
    private fun token(sign: String, name: String) { type(sign); name.forEach { tapKey(it) }; type(" ") }
    private fun known(kind: Char): Set<String> = HashSet<String>().also { s -> m.forEachHandle(kind) { h, _ -> s += h } }
    private fun addresses(): Set<String> = VbPersonal.knownAddresses().toSet()

    @Test fun aWordAfterASlashIsKeptAsThatSignsWordFromTheSecondUse() {
        token("/", "test")
        assertEquals(1, m.handleUses('/', "test")); assertTrue(known('/').isEmpty(), "known from the second use")
        token("/", "test")
        assertEquals(setOf("test"), known('/'))
        assertTrue(known('@').isEmpty() && known('#').isEmpty(), "each sign its own class")
    }

    @Test fun afterTheSignTheStripOffersTheLearnedWordsMostUsedFirst() {
        repeat(3) { token("/", "test") }; repeat(2) { token("/", "help") }
        type("/")
        assertEquals(listOf("test", "help"), strip.filter { it == "test" || it == "help" }, strip.toString())
        tapKey('t')
        assertTrue(strip.firstOrNull { it == "test" } != null, strip.toString())
    }

    @Test fun aPickRightAfterTheSignInsertsTheWordWithItsSpace() {
        repeat(2) { token("/", "test") }
        type("/"); pick("test")
        assertEquals("/test /test /test ", text)
    }

    @Test fun aSlashInsideAWordIsNoSign() {
        repeat(2) { type("and/or ") }; repeat(2) { type("km/h ") }
        assertTrue(known('/').isEmpty(), known('/').toString())
    }

    @Test fun mentionsHashtagsAndTexCommandsShareTheMechanism() {
        repeat(2) { token("@", "johnsmith") }; repeat(2) { token("#", "hello") }; repeat(2) { token("\\", "alpha") }; repeat(2) { token("$", "x") }
        assertEquals(setOf("johnsmith"), known('@')); assertEquals(setOf("hello"), known('#')); assertEquals(setOf("alpha"), known('\\')); assertEquals(setOf("x"), known('$'))
        type("@")
        assertTrue("johnsmith" in strip, strip.toString())
    }

    @Test fun aLearnedCommandIsNotCorrectedAway() {
        repeat(2) { token("/", "tset") }
        type("/"); "tset".forEach { tapKey(it) }; type(" ")
        assertTrue(text.endsWith("/tset "), text)
    }

    @Test fun nothingIsKeptInPrivateFieldsOrIncognito() {
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        repeat(2) { token("/", "test") }; repeat(2) { type("https://example.org/page ") }
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }; setText("")
        repeat(2) { token("/", "test") }; repeat(2) { type("https://example.org/page ") }
        assertTrue(known('/').isEmpty(), "nothing in private fields"); assertTrue(addresses().isEmpty())
        assertEquals(0, m.handleUses('/', "test"))
    }

    @Test fun aSignWordTypedOnceIsListedMarkedTypedOnceAndForgotten() {
        token("/", "qwixtest")
        assertTrue(known('/').isEmpty(), "not known before its second use")
        val items = dev.vibeboard.personal.LearnedEntries.load(latinIME).filter { it.kind == dev.vibeboard.personal.LearnedKind.SIGNS }
        assertEquals(listOf("/qwixtest"), items.map { it.text }, "stored at the first typing, so listed at the first typing")
        assertTrue(items[0].detail.endsWith("*"), "marked as typed once: ${items[0].detail}")
        dev.vibeboard.personal.LearnedEntries.forget(latinIME, items[0])
        assertEquals(0, m.handleUses('/', "qwixtest"))
        assertTrue(dev.vibeboard.personal.LearnedEntries.load(latinIME).none { it.kind == dev.vibeboard.personal.LearnedKind.SIGNS })
        repeat(2) { token("/", "qwixtest") }
        val twice = dev.vibeboard.personal.LearnedEntries.load(latinIME).filter { it.kind == dev.vibeboard.personal.LearnedKind.SIGNS }
        assertEquals(1, twice.size); assertTrue(!twice[0].detail.endsWith("*"), "typed twice: no longer marked")
        assertEquals(setOf("qwixtest"), known('/'))
    }

    @Test fun forgetRemovesATokenAndForgetAllRemovesEverything() {
        repeat(2) { token("/", "test") }; repeat(2) { type("https://example.org/page ") }
        assertEquals(setOf("test"), known('/')); assertEquals(setOf("https://example.org/page"), addresses())
        VbPersonal.forgetToken('/', "test"); VbPersonal.forgetToken('~', "https://example.org/page")
        assertTrue(known('/').isEmpty()); assertTrue(addresses().isEmpty())
        repeat(2) { token("/", "test") }; repeat(2) { type("https://example.org/page ") }
        VbPersonal.forgetAll()
        assertTrue(known('/').isEmpty()); assertTrue(addresses().isEmpty())
    }

    @Test fun anAddressIsKeptAsOneEntryFromTheSecondUse() {
        type("see https://example.org/page ")
        assertTrue(addresses().isEmpty(), "known from the second use")
        type("see https://example.org/page ")
        assertEquals(setOf("https://example.org/page"), addresses(), text)
        assertTrue(known('/').isEmpty(), "an address is no slash command")
    }

    @Test fun anAddressWithUserInfoIsNeverKept() {
        repeat(3) { type("https://user:secret@example.org/page ") }
        assertTrue(addresses().isEmpty(), addresses().toString())
    }

    @Test fun ordinaryTextIsNoAddress() {
        repeat(3) { type("and/or e.g./i.e john@example.org /test ") }
        assertEquals(setOf("john@example.org"), addresses(), "an e-mail address is one (VbEmailTest), the rest is ordinary text")
    }

    @Test fun aKnownAddressIsOfferedForAPrefixWithOrWithoutSchemeAndWww() {
        repeat(2) { type("see https://www.example.org/page ") }
        assertEquals(setOf("https://www.example.org/page"), addresses())
        for (prefix in listOf("https://www.exa", "www.exa", "exam")) {
            setText(""); type(prefix)
            assertTrue("https://www.example.org/page" in strip, "$prefix: $strip")
        }
    }

    @Test fun pickingAnAddressReplacesTheWholeTokenAndNothingGluesAfterIt() {
        repeat(2) { type("see https://example.org/page ") }
        setText(""); type("go to https://exa")
        assertTrue("https://example.org/page" in strip, strip.toString())
        pick("https://example.org/page")
        assertEquals("go to https://example.org/page", text)
        assertTrue(strip.isNotEmpty(), "the strip is not blank after the address")
        type(" "); assertEquals("go to https://example.org/page ", text)
    }
}
