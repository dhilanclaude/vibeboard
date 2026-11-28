// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.collect.BackupTransport
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.SecureStore
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.LiveWhy
import dev.vibeboard.typing.CorrectionModel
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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
/**
 * Learned corrections (vb_learned_corrections) through the real InputLogic and Suggest: learning from the user's own corrections only,
 * automatic use above the thresholds with the usual undo, per position, both acting systems, private fields, the export. Synthetic pairs.
 */
class VbLearnedCorrectionsTest : VbInputHarness() {
    private var t = 100_000L

    @BeforeTest fun setUp() {
        LearnedCorrections.model.clear()
        LearnedCorrections.nowHourForTest = 1000L
        // "wont" is a word of its own; the keyboard offers "won't" but never corrects to it by itself
        FakeDictionary.typing["wont"] = listOf(word("wont", 2_000_000), word("won't", 1_000_000), word("want", 900_000))
        FakeDictionary.valid["wont"] = 100; FakeDictionary.valid["won't"] = 100
        setText("")
    }

    @AfterTest fun tearDown() { LearnedCorrections.nowHourForTest = null; DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    /** a new field (the previous one ends: its words are counted) */
    private fun newField() = setText("")

    /** "so wont" then the user taps "won't" in the strip; then the field ends */
    private fun pickCorrection(prefix: String = "so ") {
        newField()
        type(prefix + "wont")
        val offered = strip.drop(1).firstOrNull { it.equals("won't", ignoreCase = true) }
        assertNotNull(offered, "offered by the dictionary: $strip")
        pick(offered)
        assertEquals(prefix + "won't ", text.lowercase())
        newField()
    }

    private fun typeAndSpace(s: String): String { newField(); type("$s "); return text }

    // ---------- learning and use, HeliBoard's autocorrect acting ----------

    @Test fun threePicksMakeItAutomaticAndTheTypedStringIsOneTapAway() {
        assertEquals("so wont ", typeAndSpace("so wont"), "nothing learned yet")
        repeat(2) { pickCorrection() }
        newField(); type("so wont")
        assertTrue(!suggestedWords.willAutoCorrect, "two corrections: offered, not applied")
        assertTrue("won't" in strip.subList(1, 3), "offered next to what Space inserts: $strip")
        type(" "); assertEquals("so wont ", text)
        newField()
        repeat(3) { pickCorrection() }
        newField(); type("so wont")
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(listOf("won't", "wont"), strip.subList(1, 3), "the correction in the middle, the typed string next to it")
        type(" ")
        assertEquals("so won't ", text)
        assertEquals(1, LearnedCorrections.pairCount())
    }

    @Test fun reopeningAndPickingCountsAndTheKeyboardsOwnCorrectionDoesNot() {
        // the keyboard's own autocorrection creates nothing
        FakeDictionary.typing["teh"] = listOf(word("the", 20_000_000)); FakeDictionary.valid["the"] = 5000
        repeat(4) { assertEquals("so the ", typeAndSpace("so teh")) }
        newField()
        assertEquals(0, LearnedCorrections.pairCount(), "corrections made by the keyboard are not learned")
        // the user's own: type, Space, Backspace into the word, pick the variant
        newField(); type("so wont ")
        backspace()
        assertEquals("so wont", text)
        pick("won't")
        assertEquals("so won't", text.trimEnd())
        newField()
        assertEquals(1, LearnedCorrections.pairCount())
        assertEquals(1.0, LearnedCorrections.pairs().single().correctedTotal, 1e-9)
    }

    @Test fun backspacingIntoTheWordAndRetypingItCounts() {
        for (prefix in listOf("", "so ")) {
            LearnedCorrections.model.clear()
            newField(); type(prefix + "vexqo ")
            repeat(6) { backspace() }
            assertEquals(prefix, text, "the word and its space are gone")
            type("vexqa ")
            assertEquals(prefix + "vexqa ", text)
            newField()
            assertEquals(1, LearnedCorrections.pairCount(), "prefix '$prefix'")
            assertEquals(1.0, LearnedCorrections.pairs().single().correctedTotal, 1e-9)
        }
    }

    @Test fun typingAndLeavingWeakensAndAnUndoWeakensTwice() {
        repeat(3) { pickCorrection() }
        assertEquals("so won't ", typeAndSpace("so won"+"t").also { newField() })
        // undo by Backspace right after the automatic correction
        newField(); type("so wont ")
        assertEquals("so won't ", text)
        backspace()
        assertEquals("so wont", text.trimEnd(), "Backspace restores the typed string")
        newField()
        val p = LearnedCorrections.pairs().single()
        assertEquals(4.0, p.correctedTotal, 1e-9, "3 picks + 1 kept application")
        assertEquals(3.0, p.leftTotal, 1e-9, "the undo counts three times")
        assertEquals("so wont ", typeAndSpace("so wont"), "4 of 7: offered, not applied")
        newField()
        assertEquals(4.0, LearnedCorrections.pairs().single().leftTotal, 1e-9, "typed and left: one more against")
    }

    @Test fun automaticAtTheStartOfAMessageOnlyOfferedInTheMiddle() {
        repeat(3) { pickCorrection(prefix = "") }               // at the start of the field
        repeat(3) { assertEquals("so wont ", typeAndSpace("so wont")) } // left in the middle of a sentence
        newField()
        assertEquals("won't ", typeAndSpace("wont").lowercase(), "sentence start: automatic")
        newField(); type("ok. wont ")
        assertTrue(text.lowercase().endsWith(" won't ") && "wont" !in text.lowercase(), "after a full stop too: $text")
        newField(); type("so wont")
        assertFalse(suggestedWords.willAutoCorrect, "in the middle: the possessive-like use stays")
        type(" "); assertEquals("so wont ", text)
    }

    @Test fun theTypedCapitalIsKept() {
        repeat(3) { pickCorrection(prefix = "") }
        newField(); typeShifted("W"); type("ont ")
        assertEquals("Won't ", text)
    }

    // ---------- private fields and the switch ----------

    @Test fun nothingIsLearnedInPrivateFieldsOrWithTheSwitchOff() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        repeat(3) { pickCorrection() }
        assertEquals(0, LearnedCorrections.pairCount(), "incognito")
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putBoolean(VbTypingSettings.PREF_LEARNED_CORRECTIONS, false) }
        repeat(3) { pickCorrection() }
        assertEquals(0, LearnedCorrections.pairCount(), "switch off")
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_LEARNED_CORRECTIONS, true) }
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        newField(); type("wont"); if ("won't" in strip) pick("won't"); newField()
        assertEquals(0, LearnedCorrections.pairCount(), "e-mail field")
        setInputType(InputType.TYPE_CLASS_TEXT)
        repeat(3) { pickCorrection() }
        assertEquals(1, LearnedCorrections.pairCount())
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        assertEquals("so won't ", typeAndSpace("so wont"), "applied in incognito too, as read-only knowledge")
        assertEquals(1, LearnedCorrections.pairCount(), "and nothing learned there")
    }

    // ---------- the export and the backup copy ----------

    @Test fun theExportHasCountsOnly() {
        repeat(3) { pickCorrection() }
        val out = ByteArrayOutputStream()
        assertTrue(VbCollect.export(out, emptyMap()))
        val json = String(GZIPInputStream(out.toByteArray().inputStream()).readBytes(), Charsets.UTF_8)
        assertTrue(json.contains("\"learned_corrections_pairs\":\"1\""), json.take(300))
        assertTrue(json.contains("\"learned_corrections_automatic_pairs\":\"1\""), "automatic now")
        assertTrue(json.contains("\"learned_corrections_automatic\":\"0\""), "but it has not corrected anything yet")
        assertFalse(json.contains("won't") || json.contains("wont"), "no text of a pair")
    }

    private fun exportJson(): String {
        val out = ByteArrayOutputStream()
        assertTrue(VbCollect.export(out, emptyMap()))
        return String(GZIPInputStream(out.toByteArray().inputStream()).readBytes(), Charsets.UTF_8)
    }

    private fun meta(json: String, key: String): String? = Regex("\"$key\":\"([^\"]*)\"").find(json)?.groupValues?.get(1)

    @Test fun theExportCountsWhatThePairsDidNotOnlyWhatTheyAreAtTheEnd() {
        repeat(3) { pickCorrection() }                                    // the 2nd and 3rd time the pair is already offered
        assertEquals("so won't ", typeAndSpace("so wont")); newField()    // automatic, kept
        newField(); type("so wont "); assertEquals("so won't ", text)       // automatic ...
        backspace(); assertEquals("so wont", text.trimEnd()); newField()  // ... and undone: the pair is below the automatic threshold again
        assertEquals("so wont ", typeAndSpace("so wont")); newField()     // offered, left
        val json = exportJson()
        assertEquals("1", meta(json, "learned_corrections_pairs"))
        assertEquals("2", meta(json, "learned_corrections_automatic"), "two automatic corrections happened (one undone)")
        assertEquals("3", meta(json, "learned_corrections_offered"), "offered for three committed words")
        assertEquals("1", meta(json, "learned_corrections_undone"))
        assertEquals("0", meta(json, "learned_corrections_automatic_pairs"), "after the undo no pair is automatic")
        assertFalse(json.contains("won't") || json.contains("wont"), "no text of a pair")
    }

    @Test fun theBackupCopyFollowsTheSwitch() {
        repeat(3) { pickCorrection() }
        val dir = createTempDirectory("vbcorrbk").toFile()
        val st = SecureStore(File(dir, "c.bin"), FakeCipher(), LearnedCorrections.model, { 0L }, { true })
        st.load(); st.save(force = true)
        val on = BackupTransport(File(dir, "bk"), File(dir, "id"), { true })
        on.sync(BackupTransport.Part.CORRECTIONS, st)
        assertTrue(on.exists(BackupTransport.Part.CORRECTIONS))
        val off = BackupTransport(File(dir, "bk"), File(dir, "id"), { false })
        off.afterLoad(BackupTransport.Part.CORRECTIONS, st)
        assertFalse(off.exists(BackupTransport.Part.CORRECTIONS), "backup off: no copy")
    }

    // ---------- the word decoder acting ----------

    private val lexicon = Lexicon.of("the" to 100000L, "so" to 50000L, "and" to 90000L, "wont" to 3000L, "won't" to 2000L, "want" to 9000L, "ok" to 20000L)

    private fun decoderOn() {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        newField()
    }

    private fun typeTaps(word: String) = word.forEach { t += 180; VbCollect.onTap(TestKb.tap(it.code, t, 0f, 0f)); key(it.code) }

    @Test fun decoderOnAStrongPairStandsLikeAnExplicitReplacement() {
        decoderOn()
        repeat(3) { pickCorrection() }
        newField(); type("so "); typeTaps("wont")
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(LiveWhy.STOCK_EXPLICIT, LiveDecoder.reasonFor("wont"))
        type(" ")
        assertEquals("so won't ", text)
    }

    @Test fun decoderOnAWeakPairIsACandidateWithItsPrior() {
        decoderOn()
        newField(); type("so "); typeTaps("wont"); type(" ")
        assertEquals("so wont ", text, "no pair: the decoder keeps the more frequent literal")
        // two corrections and nothing against: offered, and to the decoder a prior of the share (0.95 -> +2.9 nats)
        repeat(2) { pickCorrection() }
        val m = assertNotNull(LearnedCorrections.lookup("wont", false, Settings.getValues().mVbTyping, true))
        assertFalse(m.automatic)
        newField(); type("so "); typeTaps("wont")
        assertEquals("won't", LiveDecoder.outputFor("wont"), "the decoder takes the pair in this context")
        type(" ")
        assertEquals("so won't ", text)
        // 2 corrections of 3: prior ln 2 = 0.7 nats, below the apostrophe margin: the decoder keeps the literal
        newField() // (the field above ends first: its kept correction is counted before the pair is replaced below)
        LearnedCorrections.model.clear()
        repeat(2) { LearnedCorrections.model.observe("wont", "won't", CorrectionModel.MID, true, null, 1000L) }
        LearnedCorrections.model.observe("wont", "wont", CorrectionModel.MID, false, null, 1000L)
        newField(); type("so "); typeTaps("wont")
        assertTrue("won't" in strip, "still offered: $strip")
        type(" ")
        assertEquals("so wont ", text)
    }

    @Test fun theShadowDecodeGetsTheLearnedCorrectionCandidateAsTheLiveDecodeDoes() {
        decoderOn()
        // a lexicon without the corrected form: only the learned correction (a candidate with its prior, passed to the decoder as the extra candidate) can put it among the readings
        DecoderShadow.installLexiconForTest(Lexicon.of("the" to 100000L, "so" to 50000L, "and" to 90000L, "wont" to 3000L, "want" to 9000L, "ok" to 20000L))
        fun candidatesOfTheLastWord(): Int { VbCollect.keyboardHidden(); return VbCollect.data()!!.tuning.ring.toList().filter { it.decoder != null }.last().decoder!!.candidates.size }
        newField(); type("so "); typeTaps("wont"); type(" ")
        val without = candidatesOfTheLastWord()
        val hour = System.currentTimeMillis() / 3_600_000L
        repeat(2) { LearnedCorrections.model.observe("wont", "won't", CorrectionModel.MID, true, null, hour) }
        assertNotNull(LearnedCorrections.lookup("wont", false, Settings.getValues().mVbTyping, true))
        newField(); type("so "); typeTaps("wont"); type(" ")
        assertEquals(without + 1, candidatesOfTheLastWord(), "the shadow ranking holds the learned correction too, as the live decode ranks it")
    }

}
