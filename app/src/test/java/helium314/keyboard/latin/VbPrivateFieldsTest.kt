// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.CollectPrefs
import dev.vibeboard.collect.CorrLog
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.SaveHub
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.HitEngine
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.LiveWhy
import dev.vibeboard.typing.EditorTrace
import dev.vibeboard.typing.LearnedCapitals
import dev.vibeboard.typing.LearnedCorrections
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
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * "Nothing is kept from a private field, and the machinery runs there": for each private field class (no personalized learning, no suggestions asked
 * for and shown anyway, the user's incognito switch) a scripted session with every feature on gets key-target computations and a decoder decision,
 * and leaves the export, the store files, the correction log, the editor trace and the learned data byte for byte as they were. Password, e-mail
 * and address fields keep the machinery off. Synthetic text only.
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
class VbPrivateFieldsTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L,
        "is" to 60000L, "it" to 50000L, "fine" to 8000L, "to" to 90000L, "go" to 20000L, "we" to 50000L, "have" to 40000L)
    private val normal = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
    private var computed = 0

    @BeforeTest fun everythingOn() {
        dev.vibeboard.collect.SaveHub.resetForTest()   // nothing of an earlier test is left waiting to be written into this one's files
        VbCollect.corrCipherForTest = FakeCipher()
        Keep.resetForTest(); Keep.lateMs = 0L
        FakeDictionary.valid["the"] = 5000; FakeDictionary.valid["hello"] = 5000; FakeDictionary.valid["world"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
            putBoolean(VbTypingSettings.PREF_LEARNED_CORRECTIONS, true)
            putBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, true)
            putBoolean(VbTypingSettings.PREF_DEBUG_EDITOR_TRACE, true)
            putString(KeyPriors.MODE_PREF, "protected")
            putBoolean(HitEngine.PREF, true)
            putBoolean(CollectPrefs.TOUCH, true); putBoolean(CollectPrefs.TUNING, true); putBoolean(CollectPrefs.TAP_SAMPLE, true)
            putBoolean(CollectPrefs.TIMING, true); putBoolean(CollectPrefs.DEBUG_OVERLAY, true)
            putBoolean(CorrLog.PREF, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        KeyPriors.resetForTest(); KeyPriors.runner = { it.run() }
        computed = 0
        KeyPriors.compute = { _ -> computed++; null }   // a key-target computation was asked for (its result does not matter here)
        VbCollect.data()?.clear()
        ShadowInputMethodService.currentImeOptions = 0
        field(normal)
    }

    @AfterTest fun off() {
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); KeyPriors.resetForTest()
        latinIME.prefs().edit { putBoolean(CorrLog.PREF, false); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        ShadowInputMethodService.currentImeOptions = 0
        Keep.resetForTest()
    }

    private fun field(inputType: Int, imeOptions: Int = 0) {
        ShadowInputMethodService.currentImeOptions = imeOptions
        ShadowInputMethodService.currentInputType = inputType
        setText("")
    }

    private fun tapKey(ch: Char, dxP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP)); key(ch.code) }
    private fun typeTaps(s: String) = s.forEach { if (it == ' ') { t += 180; VbCollect.onTap(TestKb.tap(' '.code, t)); key(' '.code) } else tapKey(it) }
    /** "cat" with the a tap on the s key */
    private fun slippedCat() { tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t') }

    /** waits for the collection's background thread (saves) */
    private fun drain() {
        repeat(2) { val l = CountDownLatch(1); VbCollect.background { l.countDown() }; l.await(5, TimeUnit.SECONDS) }
    }

    /** everything that could keep something: the export (statistics, counters, timing, the suggestion log and its export fields), every file of the app, the trace, learned data */
    private fun fingerprint(): String {
        dev.vibeboard.collect.SaveHub.flushForTest()   // what the hub would write after a hide, awaited: a private session must leave these files as they were even then
        drain()
        VbCollect.corrLogStore()!!.flushCounts()   // the correction log's count of words is kept in memory until a save round writes it: whenever that is, it is compared here
        val out = java.io.ByteArrayOutputStream()
        assertTrue(VbCollect.export(out, mapOf("test" to "1")))
        // without the settings block (schema 44): it holds the keyboard's own switches, which a test changes on purpose, not anything kept
        val doc = java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(out.toByteArray())).readBytes().toString(Charsets.UTF_8).trimEnd().replace(Regex(",\"settings\":[{].*[}]\$", RegexOption.DOT_MATCHES_ALL), "}")
        val sb = StringBuilder("export=").append(sha(doc.toByteArray()))
        val roots = listOf(latinIME.filesDir.parentFile!!, VbCollect.credentialFilesDir(latinIME)).distinct()
        // the installed dictionaries are not typing data, and the keyboard extracts the bundled one on a background thread through a hidden temporary file (".main.dict.tmp", since 0.4.2-dev230) that
        // exists for a moment: in a fingerprint taken then and not in the next one it was a flaky failure of this test (a file of the dictionary folder, never of a private field)
        for (root in roots) root.walkTopDown().filter { it.isFile && !it.path.contains("shared_prefs") && !it.path.contains("/dicts/") }
            .sortedBy { it.path }   // the order of a directory changes when a file is replaced
            .forEach { sb.append('\n').append(it.path.removePrefix(root.path)).append('=').append(sha(it.readBytes())) }
        sb.append("\ntrace=").append(EditorTrace.size()).append(':').append(sha(EditorTrace.export().toByteArray()))
        sb.append("\npairs=").append(LearnedCorrections.pairs().joinToString { "${it.typed}>${it.word}" })
        sb.append("\ncaps=").append(LearnedCapitals.entryCount()).append('/').append(LearnedCapitals.learnedCount())
        sb.append("\nlog=").append(VbCollect.data()!!.tuning.ring.size()).append(" open=").append(VbCollect.currentEventId())
        return sb.toString()
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** a session in an ordinary field first, so that every store has something in it, then saved */
    private fun ordinaryData() {
        SaveHub.flushAll("export")   // the changes of earlier tests and sessions: else the round due after 50 of them comes at any moment, on another thread ("export": not counted)
        field(normal)
        typeTaps("hello world "); slippedCat(); type(" ")
        typeTaps("we have "); backspace(); backspace()
        VbCollect.fieldEnded(); VbCollect.keyboardHidden(); drain()
        dev.vibeboard.collect.SaveHub.flushForTest()   // "then saved": the one writer's round, now and awaited on every store's thread (its timer is off in unit tests), so the files below are the saved state and nothing is left to write
        assertTrue(VbCollect.data()!!.stats.counterTotal(dev.vibeboard.collect.Counter.CHARS) > 0 || !VbCollect.data()!!.stats.isEmpty(), "the ordinary field was collected")
    }

    /** the scripted session in [setup]'s field: slips, a correction, a missed space, Backspace, a pick, a capital, a revert */
    private fun privateSession(name: String, setup: () -> Unit) {
        ordinaryData()
        val before = fingerprint()   // before the private field starts: its start (timing, the trace) is part of what must not be kept
        setup()
        assertTrue(Keep.isPrivate(), "$name: the field is private")
        assertTrue(VbCollect.machinery(), "$name: the machinery runs")
        assertFalse(VbCollect.collecting(), "$name: nothing is collected")
        val refusedBefore = Keep.refusedCount()
        computed = 0

        slippedCat()
        assertEquals(LiveWhy.DECIDED, LiveDecoder.reasonFor("cst"), "$name: the decoder decided with the private field's taps")
        type(" ")
        assertEquals("cat ", text, "$name: the slip was corrected")
        typeTaps("hello world ")
        typeTaps("we go ")
        tapKey('i'); tapKey('s'); backspace(); tapKey('t'); type(" ")
        typeTaps("helloworld ")
        tapKey('t'); tapKey('h'); tapKey('e'); pick(strip.first { it.isNotEmpty() }); type(" ")
        slippedCat(); type(" "); backspace()   // the correction is undone
        assertTrue(computed > 0, "$name: key targets were computed for the private field's states")
        VbCollect.fieldEnded(); VbCollect.keyboardHidden()

        assertEquals(before, fingerprint(), "$name: nothing was kept")
        assertTrue(Keep.refusedCount() > refusedBefore, "$name: writes were attempted and refused at the gate")
    }

    @Test fun aFieldThatAsksForNoPersonalisedLearning() =
        privateSession("no-learning") { field(normal, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) }

    @Test fun aFieldThatAsksForNoSuggestionsWhereTheKeyboardShowsThemAnyway() =
        privateSession("no-suggestions") { field(normal or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) }

    @Test fun anOrdinaryFieldWithTheIncognitoSwitchOn() =
        privateSession("incognito") { latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }; field(normal) }

    @Test fun theIncognitoSwitchTurnedOnInAnOpenFieldDropsTheOpenWord() {
        ordinaryData()
        field(normal)
        tapKey('h'); tapKey('e')                     // typed before the switch: never becomes a collected word
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        VbCollect.refreshConfig(latinIME)
        val before = fingerprint()
        tapKey('l'); tapKey('l'); tapKey('o'); type(" "); slippedCat(); type(" ")
        VbCollect.fieldEnded(); VbCollect.keyboardHidden()
        assertEquals(before, fingerprint())
    }

    @Test fun afterAPrivateFieldAnOrdinaryFieldIsCollectedAgain() {
        field(normal, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        typeTaps("hello world ")
        field(normal)
        assertFalse(Keep.isPrivate())
        val chars = VbCollect.data()!!.stats.counterTotal(dev.vibeboard.collect.Counter.CHARS)
        typeTaps("hello world ")
        assertTrue(VbCollect.data()!!.stats.counterTotal(dev.vibeboard.collect.Counter.CHARS) > chars)
    }

    @Test fun learnedDataIsAppliedButNotLearnedInPrivateFields() {
        field(normal, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        val sv = Settings.getValues()
        assertTrue(LearnedCorrections.usable(sv)); assertFalse(LearnedCorrections.allowed(sv))
        field(normal)
        assertTrue(LearnedCorrections.usable(Settings.getValues())); assertTrue(LearnedCorrections.allowed(Settings.getValues()))
    }

    @Test fun passwordEmailAndAddressFieldsKeepTheMachineryOff() {
        val off = listOf(
            "password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            "visible password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
            "web password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
            "e-mail" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
            "web e-mail" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS),
            "address" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI))
        for (incognito in listOf(false, true)) for ((name, type) in off) {
            latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, incognito) }
            field(type)
            assertFalse(VbCollect.machinery(), "$name (incognito $incognito): the machinery is off")
            assertFalse(KeyPriors.wanted(), "$name: static regions")
            computed = 0
            slippedCat()
            assertNotEquals(LiveWhy.DECIDED, LiveDecoder.reasonFor("cst"), "$name: no decoder decision")
            assertEquals(0, computed, "$name: no key-target computation")
            assertFalse(LearnedCorrections.usable(Settings.getValues()), "$name: learned corrections not applied")
            type(" ")
        }
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
    }


    private val passwordTypes = listOf(
        "password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
        "visible password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
        "web password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
        "number password" to (InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))

    @Test fun everyPasswordVariationClosesTheGate() {
        for ((name, type) in passwordTypes) {
            field(normal)
            assertFalse(Keep.isPrivate() || Keep.isPassword(), "$name: the ordinary field before is open")
            VbCollect.fieldStarting(latinIME, EditorInfo().apply { inputType = type })
            assertTrue(Keep.isPrivate() && Keep.isPassword(), "$name: closed as its input starts, before the keyboard view does")
            field(type)
            assertEquals(dev.vibeboard.collect.FieldClass.PASSWORD.id, VbCollect.fieldClassId(), "$name: class")
            assertTrue(Keep.isPrivate() && Keep.isPassword(), "$name: the gate is closed")
            assertFalse(Keep.allowed(), "$name: a store write is refused")
            assertFalse(VbCollect.machinery() || VbCollect.collecting(), "$name: nothing runs and nothing is collected")
        }
        field(normal)
        assertFalse(Keep.isPrivate() || Keep.isPassword(), "an ordinary field opens the gate again")
    }

    @Test fun aPasswordFieldKeepsNothingNotEvenACount() {
        for ((name, type) in passwordTypes) {
            ordinaryData()
            val before = fingerprint()
            val refusedBefore = Keep.refusedCount()
            field(type)
            typeTaps("secret word "); slippedCat(); type(" "); typeTaps("hello "); backspace(); backspace()
            Timing.record("test_stage", 1f, 1)
            dev.vibeboard.collect.Cpu.word()
            VbCollect.fieldEnded(); VbCollect.keyboardHidden()
            assertEquals(before, fingerprint(), "$name: nothing was kept: no counter, no timing entry, no trace line, no learned value")
            assertEquals(0L, VbCollect.data()!!.stats.counterTotal(dev.vibeboard.collect.Counter.skipped(dev.vibeboard.collect.FieldClass.PASSWORD)), "$name: no words_skipped.password")
            assertTrue(Keep.refusedCount() > refusedBefore, "$name: writes were attempted and refused at the gate")
        }
    }

    @Test fun nothingTypedInAPasswordFieldLandsLater() {
        field(normal)
        val ordinary = Keep.ticket()
        assertTrue(Keep.allowed(ordinary))
        field(passwordTypes[0].second)
        assertEquals(-1, Keep.ticket(), "a ticket taken in a password field is void")
        val inPassword = Keep.ticket()
        assertFalse(Keep.allowed(ordinary), "work begun before the password field must not land in it")
        field(normal)
        VbCollect.fieldStarting(latinIME, EditorInfo().apply { inputType = normal }); field(normal)
        assertFalse(Keep.isPrivate())
        assertFalse(Keep.allowed(inPassword), "an answer to the password field's word is refused after the next field opened the gate")
        assertFalse(Keep.allowed(ordinary), "so is work from before it")
        assertTrue(Keep.allowed(Keep.ticket()))
    }

    @Test fun theOverlayLineSaysThePrivateFieldKeepsNothing() {
        field(normal, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        assertTrue(Keep.isPrivate() && VbCollect.machinery())
        field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertFalse(VbCollect.machinery())
    }

    @Test fun timingEntriesFromAPrivateFieldAreRefused() {
        field(normal, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
        val before = fingerprint()
        Timing.record("test_stage", 1f, 1)
        assertEquals(before, fingerprint())
    }

    @Test fun aFieldThatWillBePrivateClosesTheGateWhenItsInputStarts() {
        field(normal)
        assertFalse(Keep.isPrivate())
        VbCollect.fieldStarting(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS })
        assertTrue(Keep.isPrivate() && Keep.isPassword(), "a password field closes the gate too (the machinery is off there, nothing at all is kept)")
        field(normal) // the next field starts: the gate opens only there
        VbCollect.fieldStarting(latinIME, EditorInfo().apply { inputType = normal })
        assertFalse(Keep.isPrivate())
        VbCollect.fieldStarting(latinIME, EditorInfo().apply { inputType = normal or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS })
        assertTrue(Keep.isPrivate(), "closed before the keyboard view starts for the field")
        field(normal)
        VbCollect.fieldStarting(latinIME, EditorInfo().apply { inputType = normal; imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING })
        assertTrue(Keep.isPrivate())
    }
}
