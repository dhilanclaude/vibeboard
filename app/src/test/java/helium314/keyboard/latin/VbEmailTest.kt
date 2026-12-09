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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Learn e-mail addresses": an address typed in full is one entry of the personal store, offered whole in ordinary and e-mail fields; its pieces are no words
 * of the store or of the typing history. Synthetic text.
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
open class VbEmailTest : VbInputHarness() {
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
    private fun known(kind: Char): Set<String> = HashSet<String>().also { s -> m.forEachHandle(kind) { h, _ -> s += h } }
    private fun addresses(): Set<String> = VbPersonal.knownAddresses().toSet()

    private val emailField = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    private val webEmailField = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
    private val plain = android.text.InputType.TYPE_CLASS_TEXT
    private val mails = listOf("sam@example.com", "sam.jones@example.com", "sam-jones@mail.example.org", "sam_j+x@example.com", "sam2@example.com")
    private fun words(): Set<String> { val s = HashSet<String>(); m.forEachEntry { w, _ -> s += w }; return s }
    private fun uses(a: String) = m.handleUses('~', a)
    private fun learned() = VbShadowFacilitator.learnedWords
    private fun off() { latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARN_EMAILS, false) }; setText("") }

    @Test fun onByDefaultAndKeptWholeFromTheSecondUseInEveryForm() {
        assertTrue(VbTypingSettings.DEFAULT_LEARN_EMAILS)
        for (mail in mails) {
            VbPersonal.forgetAll(); setText(""); learned().clear()
            type("write $mail please ")
            assertEquals("write $mail please ", text)
            assertEquals(1, uses(mail), mail); assertTrue(addresses().isEmpty(), "known from the second use")
            setText(""); type("write $mail please ")
            assertEquals(setOf(mail), addresses(), mail)
            val pieces = mail.split('.', '_', '+', '@', '-').toSet() + listOf("sam@example", "jones@example", "x@example", "sam2@example", "sam-jones@mail")
            assertTrue((words() intersect pieces).isEmpty(), "$mail: ${words()}"); assertTrue((learned().toSet() intersect pieces).isEmpty(), "$mail: ${learned()}")
            assertTrue("write" in learned() && "please" in learned(), learned().toString())
        }
    }

    @Test fun withTheSwitchOffNothingIsKeptOrOfferedAndTheWordsAreLearnedAsBefore() {
        repeat(2) { setText(""); type("to sam.jones@example.com now ") }
        off()
        learned().clear(); type("to sam.jones@example.com now ")
        assertEquals(2, uses("sam.jones@example.com")); assertTrue("sam" in learned(), learned().toString())
        setText(""); type("sam"); assertTrue(strip.none { '@' in it }, strip.toString())
        setInputType(emailField); setText(""); type("sam"); assertTrue(strip.none { it == "sam.jones@example.com" }, strip.toString())
    }

    @Test fun offeredWholeInOrdinaryTextAndThePickReplacesTheToken() {
        repeat(2) { setText(""); type("to sam.jones@example.com now ") }
        setText(""); type("hi sa"); assertTrue("sam.jones@example.com" !in strip, "from the third character: $strip")
        type("m"); assertTrue("sam.jones@example.com" in strip, strip.toString())
        pick("sam.jones@example.com")
        assertEquals("hi sam.jones@example.com", text.trimEnd())
        assertEquals(3, uses("sam.jones@example.com"))
        type(" now "); assertEquals(3, uses("sam.jones@example.com"), "the Space after a pick does not count it again")
        setText(""); type("hi sam-"); type("jo"); assertTrue("sam.jones@example.com" !in strip)
    }

    @Test fun aPickAfterPartOfTheDomain() {
        repeat(2) { setText(""); type("to sam@mail.example.com now ") }
        setText(""); type("to sam@mail.ex"); assertTrue("sam@mail.example.com" in strip, strip.toString())
        pick("sam@mail.example.com")
        assertEquals("to sam@mail.example.com", text.trimEnd())
    }

    @Test fun keptAndOfferedInEmailFieldsWhereNothingElseIs() {
        for (f in listOf(emailField, webEmailField)) {
            VbPersonal.forgetAll(); learned().clear(); setInputType(f)
            repeat(2) { setText(""); type("sam.jones@example.com"); setText("") }     // the field ends right after it
            assertEquals(2, uses("sam.jones@example.com"))
            repeat(2) { setText(""); type("hello there ") }
            setText(""); type("s")
            assertTrue("sam.jones@example.com" in strip, strip.toString())
            pick("sam.jones@example.com"); assertEquals("sam.jones@example.com", text.trimEnd())
            assertTrue(learned().isEmpty(), learned().toString())
            setInputType(plain); setText("")
            assertTrue(words().none { it == "hello" || it == "there" || it == "sam" }, words().toString())
        }
    }

    @Test fun nothingInPasswordIncognitoNoLearningOrNoSuggestionFieldsNorInUrlFields() {
        for (f in listOf(plain or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD, plain or android.text.InputType.TYPE_TEXT_VARIATION_URI,
                emailField or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, plain or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)) {
            setInputType(f); repeat(2) { setText(""); type("sam@example.com "); setText("") }
            assertEquals(0, uses("sam@example.com"), "input type $f")
        }
        for (f in listOf(plain, emailField)) {
            ShadowInputMethodService.currentImeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setInputType(f); repeat(2) { setText(""); type("sam@example.com "); setText("") }
            ShadowInputMethodService.currentImeOptions = 0
            assertEquals(0, uses("sam@example.com"), "no learning, $f")
            latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
            repeat(2) { setText(""); type("sam@example.com "); setText("") }
            latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }; setText("")
            assertEquals(0, uses("sam@example.com"), "incognito, $f")
        }
    }

    @Test fun anAddressThatWasThereOrNotTypedIsNotKept() {
        setText("sam@example.com"); type(" hello there "); setText("")
        setInputType(emailField); setText("sam@example.com"); setText("")
        assertEquals(0, uses("sam@example.com"))
    }

    @Test fun ordinaryWordsAndHandlesAreLearnedAsBefore() {
        type("see you. then "); type("hello world "); setText("")
        assertTrue(learned().containsAll(listOf("see", "you", "then", "hello", "world")), learned().toString())
        assertEquals(listOf("see", "you", "then", "hello", "world"), learned().filter { it in setOf("see", "you", "then", "hello", "world") })
        repeat(2) { type("@john_smith ") }
        assertTrue(known('@').any { it.startsWith("john") }, known('@').toString()); assertTrue(addresses().isEmpty())
    }

    @Test fun anAddressTypedOnceIsListedMarkedTypedOnceAndForgottenWithEveryCopy() {
        type("to sam@example.com now ")
        assertTrue(addresses().isEmpty(), "not offered before its second use")
        val items = dev.vibeboard.personal.LearnedEntries.load(latinIME).filter { it.kind == dev.vibeboard.personal.LearnedKind.ADDRESSES }
        assertEquals(listOf("sam@example.com"), items.map { it.text }, "stored at the first typing, so listed at the first typing")
        assertTrue(items[0].detail.endsWith("*"), "marked as typed once: ${items[0].detail}")
        dev.vibeboard.personal.LearnedEntries.forget(latinIME, items[0])
        assertEquals(0, uses("sam@example.com")); assertTrue(words().none { it.contains("sam@") })
        assertTrue(dev.vibeboard.personal.LearnedEntries.load(latinIME).none { it.kind == dev.vibeboard.personal.LearnedKind.ADDRESSES })
        repeat(2) { setText(""); type("to sam@example.com now ") }
        val twice = dev.vibeboard.personal.LearnedEntries.load(latinIME).filter { it.kind == dev.vibeboard.personal.LearnedKind.ADDRESSES }
        assertEquals(1, twice.size); assertFalse(twice[0].detail.endsWith("*"), "typed twice: no longer marked")
        assertEquals(setOf("sam@example.com"), addresses(), "offering still starts at the second use")
    }

    @Test fun forgottenLikeAnyEntry() {
        repeat(2) { setText(""); type("to sam@example.com now ") }
        VbPersonal.forgetToken('~', "sam@example.com"); assertTrue(addresses().isEmpty())
        repeat(2) { setText(""); type("to sam@example.com now ") }
        assertEquals(setOf("sam@example.com"), addresses()); VbPersonal.forgetAll(); assertTrue(addresses().isEmpty())
    }

    // an e-mail field that asked for no suggestions (EmailOnlyStrip): the strip shows the learned addresses alone, and nothing is learned there
    private val noSuggestionEmail = emailField or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private fun learnInEmailField(mail: String) { setInputType(emailField); repeat(2) { setText(""); type(mail); setText("") }; assertEquals(2, uses(mail)) }

    @Test fun offeredAloneInAnEmailFieldThatAskedForNoSuggestions() {
        learnInEmailField("sam.jones@example.com")
        for (always in listOf(true, false)) for (f in listOf(noSuggestionEmail, webEmailField or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)) {
            latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, always) }   // on by default: the field would show dictionary words and skip the addresses
            setInputType(f); setText(""); type("s")
            assertTrue(Settings.getValues().mVbEmailOnlyStrip, "input type $f, always show suggestions $always")
            assertEquals(listOf("s", "sam.jones@example.com"), strip, "the typed string and the address, nothing else")
            type("am.jo"); assertEquals(listOf("sam.jo", "sam.jones@example.com"), strip, "after the period too (one token in an e-mail field)")
            pick("sam.jones@example.com"); assertEquals("sam.jones@example.com", text.trimEnd(), "the pick replaces the whole token")
            assertEquals(2, uses("sam.jones@example.com"), "nothing is learned in a field that asked for no suggestions")
            setText(""); type("hello"); assertTrue(strip.all { it == "hello" }, "no dictionary word: $strip")
            setText(""); type("x"); assertTrue(strip.all { it == "x" }, "no address begins so: $strip")
        }
        assertTrue(learned().isEmpty(), learned().toString())
    }

    @Test fun noAddressOnlyStripWhereAddressesAreNotOffered() {
        learnInEmailField("sam@example.com")
        setInputType(plain or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS); setText(""); type("s")
        assertFalse(Settings.getValues().mVbEmailOnlyStrip, "only e-mail fields"); assertTrue(strip.none { '@' in it }, strip.toString())
        ShadowInputMethodService.currentImeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setInputType(noSuggestionEmail); setText(""); type("s")
        ShadowInputMethodService.currentImeOptions = 0
        assertFalse(Settings.getValues().mVbEmailOnlyStrip, "no learning"); assertTrue(strip.none { '@' in it }, strip.toString())
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setInputType(noSuggestionEmail); setText(""); type("s")
        val incognitoStrip = Settings.getValues().mVbEmailOnlyStrip; val incognitoWords = strip   // (read before the switch goes back: that reloads the settings)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        assertFalse(incognitoStrip, "incognito"); assertTrue(incognitoWords.none { '@' in it }, incognitoWords.toString())
        off(); setInputType(noSuggestionEmail); setText(""); type("s")
        assertFalse(Settings.getValues().mVbEmailOnlyStrip, "Learn e-mail addresses off"); assertTrue(strip.none { '@' in it }, strip.toString())
    }

    @Test fun offeredInLowerCaseAtASentenceStart() {
        repeat(2) { setText(""); type("to sam@example.com now ") }
        setText(""); typeShifted("sam"); assertTrue("sam@example.com" in strip, strip.toString())
    }
}
