// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.FieldShapes
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.EditorTrace
import dev.vibeboard.typing.LearnedCapitals
import dev.vibeboard.typing.LearnedCorrections
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.inputlogic.InputLogic
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The per-field "learn words here" switch ([dev.vibeboard.collect.FieldLearn]) at the word-learning sites: every site asks one place ([Keep.wordsFor]), so a row's switch on makes
 * the keyboard learn words in fields of that class and in no other (the class x switch matrix), the defaults are what the keyboard did before, an address is one entry and never
 * fragments, and a password field's typed words go through a recorder that leaves nothing of the text in the trace, the logs or the export. Synthetic text only.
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
class VbFieldWordsTest : VbInputHarness() {
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "see" to 50000L, "is" to 60000L, "it" to 50000L)
    private val m get() = VbPersonal.model

    private val plain = InputType.TYPE_CLASS_TEXT
    private val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val email = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    private val uri = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI

    /** a field the matrix visits: its row, and how to open it */
    private enum class F(val row: FieldShapes.Row?) { NORMAL(null), PASSWORD(FieldShapes.Row.PASSWORD), EMAIL(FieldShapes.Row.EMAIL), WEB(FieldShapes.Row.WEB), PRIVATE(FieldShapes.Row.PRIVATE), INCOGNITO(FieldShapes.Row.INCOGNITO) }

    @BeforeTest fun setUp() {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false)
            putBoolean(VbTypingSettings.PREF_LEARNED_CORRECTIONS, true)
            putBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, true)
            putBoolean(VbTypingSettings.PREF_DEBUG_EDITOR_TRACE, true)
        }
        VbPersonal.resetForTest(); VbPersonal.lockedForTest = false; VbPersonal.inlineForTest = true; VbPersonal.init(latinIME)
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        ShadowInputMethodService.currentImeOptions = 0
        setText("")
    }

    @AfterTest fun tearDown() {
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset()
        VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        ShadowInputMethodService.currentImeOptions = 0
        EditorTrace.start(false, false, null, 0, 0, false)
        Keep.resetForTest()
    }

    /** opens a field of [f]'s kind with the words switches in [on] (every other row at its default) */
    private fun open(f: F, on: Set<FieldShapes.Row> = emptySet()) {
        latinIME.prefs().edit {
            for (r in FieldShapes.Row.values()) if (r in on) putBoolean(r.wordsKey, true) else remove(r.wordsKey)   // (nothing stored: the default; a stored value counts as the person's own choice)
            putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, f == F.INCOGNITO)
        }
        VbCollect.refreshConfig(latinIME)
        ShadowInputMethodService.currentImeOptions = if (f == F.PRIVATE) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
        ShadowInputMethodService.currentInputType = when (f) { F.PASSWORD -> password; F.EMAIL -> email; F.WEB -> uri; else -> plain }
        setText("")
    }

    private fun words(): Set<String> { val s = HashSet<String>(); m.forEachEntry { w, _ -> s += w }; return s }
    private fun learned() = VbShadowFacilitator.learnedWords
    /** every address entry of the store, whatever its uses (the strip's list of known ones is empty in an address field: nothing is used there) */
    private fun addresses(): Set<String> = HashSet<String>().also { s -> m.forEachHandle('~') { h, _ -> s += h } }
    private fun uses(a: String) = m.handleUses('~', a)

    /** types a session of words in the field and says whether any word reached the personal store and the typing history */
    private fun learnsWords(f: F, on: Set<FieldShapes.Row> = emptySet()): Boolean {
        VbPersonal.forgetAll(); learned().clear()
        open(f, on)
        type("hello world "); type("see it "); inputLogic.finishInput()
        val store = "hello" in words() || "world" in words()
        val history = "hello" in learned() || "world" in learned()
        assertEquals(store, history, "$f $on: the store and the history agree (${words()}, ${learned()})")
        return store
    }

    @Test fun defaultsLearnWordsOnlyInOrdinaryFields() {
        for (f in F.values()) {
            // e-mail and address fields never learn words (the e-mail row's switch is for whole addresses), private ones and a password field learn none
            assertEquals(f == F.NORMAL, learnsWords(f), "$f at the defaults")
        }
    }

    @Test fun aRowsSwitchOnMakesItsOwnClassLearnAndNoOther() {
        // the whole matrix: for each switch on, which classes learn words (the e-mail and address rows are for whole addresses, so no words there either way)
        for (row in FieldShapes.Row.values()) {
            if (row in setOf(FieldShapes.Row.OWN_APP, FieldShapes.Row.UNKNOWN, FieldShapes.Row.LOCKED)) continue
            for (f in F.values()) {
                val expected = f == F.NORMAL || (row == f.row && f in setOf(F.PASSWORD, F.PRIVATE, F.INCOGNITO))
                assertEquals(expected, learnsWords(f, setOf(row)), "switch $row on, field $f")
            }
        }
    }

    @Test fun anOrdinaryFieldKeepsLearningWhateverTheRowsSay() {
        assertTrue(learnsWords(F.NORMAL, FieldShapes.Row.values().toSet()))
    }

    @Test fun theIncognitoSwitchMapsToTheIncognitoRowAndAPasswordFieldToItsOwn() {
        // the always-incognito switch in an ordinary field: the incognito row decides, not the private row
        assertFalse(learnsWords(F.INCOGNITO, setOf(FieldShapes.Row.PRIVATE)))
        assertTrue(learnsWords(F.INCOGNITO, setOf(FieldShapes.Row.INCOGNITO)))
        // a password field with the incognito switch on is still the password row
        VbPersonal.forgetAll(); learned().clear()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true); putBoolean(FieldShapes.Row.INCOGNITO.wordsKey, true); putBoolean(FieldShapes.Row.PASSWORD.wordsKey, false) }
        VbCollect.refreshConfig(latinIME)
        ShadowInputMethodService.currentInputType = password; setText("")
        type("hello world "); inputLogic.finishInput()
        assertTrue(words().isEmpty() && learned().isEmpty(), "the incognito row does not open a password field: ${words()}")
    }

    @Test fun theHelpersAskTheOnePlace() {
        for (f in listOf(F.NORMAL, F.PRIVATE, F.INCOGNITO, F.PASSWORD)) for (on in listOf(false, true)) {
            open(f, if (on && f.row != null) setOf(f.row) else emptySet())
            val sv = Settings.getValues()
            val expected = f == F.NORMAL || on
            assertEquals(expected, Keep.wordsFor(sv), "wordsFor $f on=$on")
            assertEquals(expected, Keep.allowedWords(), "allowedWords $f on=$on")
            assertEquals(expected, VbPersonal.allowed(sv), "VbPersonal.allowed $f on=$on")
            if (f != F.PASSWORD) assertEquals(expected, LearnedCorrections.allowed(sv), "LearnedCorrections.allowed $f on=$on")
            assertEquals(f == F.PASSWORD && !on, Keep.passwordRefused(sv), "WordMemory's password check $f on=$on")
            val before = LearnedCapitals.entryCount()
            LearnedCapitals.swipeKept("McTesterson$f$on")
            assertEquals(expected, LearnedCapitals.entryCount() > before, "LearnedCapitals $f on=$on")
        }
    }

    @Test fun theGateFailsClosedWhenTheSettingsAndTheGateDisagree() {
        open(F.NORMAL)
        val sv = Settings.getValues()
        assertTrue(Keep.wordsFor(sv))
        // the settings of a private field with the gate of an ordinary one (the gate was not set for this field): refused
        open(F.PRIVATE, setOf(FieldShapes.Row.PRIVATE))
        val priv = Settings.getValues()
        assertTrue(Keep.wordsFor(priv))
        Keep.setField(false, false, true, true)
        assertFalse(Keep.wordsFor(priv))
    }

    @Test fun anAddressIsOneEntryInEmailFieldsAsToday() {
        VbPersonal.forgetAll(); learned().clear()
        open(F.EMAIL)
        repeat(2) { setText(""); type("sam.jones@example.com") }; setText("")
        assertEquals(setOf("sam.jones@example.com"), addresses())
        assertTrue(words().none { it.contains("sam") || it.contains("jones") }, words().toString())
        assertTrue(learned().none { it.contains("sam") || it.contains("jones") }, learned().toString())
    }

    @Test fun anAddressIsKeptNowhereWithTheEmailRowOff() {
        VbPersonal.forgetAll(); learned().clear()
        open(F.EMAIL)
        latinIME.prefs().edit { putBoolean(FieldShapes.Row.EMAIL.wordsKey, false) }
        VbCollect.refreshConfig(latinIME); setText("")
        repeat(2) { setText(""); type("sam.jones@example.com") }; setText("")
        assertTrue(addresses().isEmpty() && uses("sam.jones@example.com") == 0, "nothing kept: ${addresses()}")
        assertTrue(words().isEmpty() && learned().isEmpty())
    }

    @Test fun aWebAddressTypedInAnAddressFieldIsOneEntryWithTheWebRowOn() {
        VbPersonal.forgetAll(); learned().clear()
        // off by default: nothing
        open(F.WEB)
        repeat(2) { setText(""); type("https://example.org/docs/a/b") }; setText("")
        assertTrue(addresses().isEmpty() && uses("https://example.org/docs") == 0, "the web row is off by default")
        // on: the stored form (scheme, host, first path segment), as one entry, known from the second use; no fragment is a word
        open(F.WEB, setOf(FieldShapes.Row.WEB))
        setText(""); type("https://example.org/docs/a/b"); setText("")
        assertEquals(1, uses("https://example.org/docs"), "kept at the field's end")
        type("https://example.org/docs/a/b "); setText("")
        assertEquals(setOf("https://example.org/docs"), addresses())
        assertEquals(2, uses("https://example.org/docs"), "kept at Space and not counted again at the end")
        // a bare host is an address in an address field
        for (i in 0 until 2) { setText(""); type("news.example.net"); setText("") }
        assertTrue("news.example.net" in addresses(), addresses().toString())
        assertTrue(words().none { it.contains("example") || it.contains("docs") || it.contains("news") }, words().toString())
        assertTrue(learned().none { it.contains("example") || it.contains("docs") }, learned().toString())
        // another class is untouched by the web switch: an ordinary field typed the same learns words, a private one nothing
        assertFalse(learnsWords(F.PRIVATE, setOf(FieldShapes.Row.WEB)))
        // an address that was already in the field is not the user's typing
        VbPersonal.forgetAll()
        open(F.WEB, setOf(FieldShapes.Row.WEB))
        ShadowInputMethodService.text = "https://prefilled.example/x"; ShadowInputMethodService.selectionStart = 27; ShadowInputMethodService.selectionEnd = 27
        type("a"); setText("")
        assertTrue(addresses().isEmpty() && uses("https://prefilled.example/x") == 0 && uses("https://prefilled.example") == 0, addresses().toString())
    }

    @Test fun passwordWordsAreLearnedThroughTheRecorderWithTheSwitchOnAndLeaveNoTrace() {
        val secret = "marigold"
        VbPersonal.forgetAll(); learned().clear()
        open(F.PASSWORD, setOf(FieldShapes.Row.PASSWORD))
        assertTrue(Keep.isPassword() && Keep.allowedWords(), "the gate: a password field with words on")
        type("$secret tr0ub4dor ab9 x "); type("goldfinch"); inputLogic.finishInput()   // the last run ends with the field
        assertTrue(secret in words() && secret in learned(), "a typed run is a word: ${words()} / ${learned()}")
        assertTrue("goldfinch" in words(), "the field end commits the run")
        assertTrue(words().none { it.contains("tr") && it.contains("ub") || it.contains("ab") }, "a run with a digit is no word: ${words()}")
        assertTrue("x" !in words(), "one letter is no word")
        // nothing of the text anywhere else
        val trace = EditorTrace.export()
        val logs = ShadowLog.getLogs().joinToString("\n") { it.msg ?: "" }
        for (w in listOf(secret, "goldfinch", "tr0ub4dor")) {
            assertFalse(trace.contains(w), "the editor trace holds $w"); assertFalse(logs.contains(w), "a log holds $w")
        }
        val out = java.io.ByteArrayOutputStream()
        VbCollect.export(out, mapOf("test" to "1"))
        val doc = java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(out.toByteArray())).readBytes().toString(Charsets.UTF_8)
        assertFalse(doc.contains(secret) || doc.contains("goldfinch"), "the export holds the password text")
    }

    @Test fun passwordTextIsNotLearnedAtTheDefaultsOrInOtherFields() {
        VbPersonal.forgetAll(); learned().clear()
        open(F.PASSWORD)
        type("marigold goldfinch "); inputLogic.finishInput()
        assertTrue(words().isEmpty() && learned().isEmpty(), "password row off: ${words()}")
        // the recorder holds nothing across a field: a run typed in a password field is never committed into the next field
        open(F.PASSWORD, setOf(FieldShapes.Row.PASSWORD))
        type("marigol"); open(F.NORMAL); type("d ")
        assertTrue("marigol" !in words() && "marigol" !in learned(), "a run is not carried into the next field: ${words()}")
    }

    @Test fun backspaceTakesTheLastLetterOfTheRunAndAWholeWordDeleteDropsIt() {
        VbPersonal.forgetAll(); learned().clear()
        open(F.PASSWORD, setOf(FieldShapes.Row.PASSWORD))
        val pw = InputLogic::class.java.getDeclaredField("mVbPw").apply { isAccessible = true }.get(inputLogic) as dev.vibeboard.typing.PasswordWords
        type("marigoldx"); assertTrue(pw.active(), "the run is held")
        val tk = InputLogic::class.java.getDeclaredField("mVbPwTicket").apply { isAccessible = true }
        val tk0 = tk.getInt(inputLogic)
        backspace(); assertTrue(pw.active(), "a Backspace keeps the run")
        type(" ")
        assertTrue(tk0 >= 0)
        assertTrue("marigold" in learned() && "marigoldx" !in learned() && "marigol" !in learned(), "the typing history has the word as it stands: ${learned()}")   // (the personal store holds a word back until the next one)
        type("quartzz"); inputLogic.finishInput()
        assertTrue("marigold" in words() && "quartzz" in words(), words().toString())
    }
}
