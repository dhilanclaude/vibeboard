// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.collect.BackupTransport
import dev.vibeboard.collect.CorrLog
import dev.vibeboard.collect.CorrReview
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.SecureStore
import dev.vibeboard.collect.TaughtOutcome
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.ui.CorrTeach
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.SpaceRepair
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Review my corrections" through the real InputLogic: each teaching action on a correction log entry and its undo, the block list respected by the
 * keyboard's own corrector, the decoder, the missing-space repair and the learned pairs, nothing taught from private fields, and the numbers-only export
 * and the backup copy. Synthetic words only ("wierd" is autocorrected to "weird" by the keyboard's own rules).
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
class VbReviewTest : VbInputHarness() {
    private var t = 100_000L
    private val store get() = assertNotNull(VbCollect.corrLogStore())

    @BeforeTest fun setUp() {
        VbCollect.corrCipherForTest = FakeCipher()
        store.clear()
        VbCollect.data()?.clear()
        LearnedCorrections.resetForTest(); LearnedCorrections.nowHourForTest = 1000L
        FakeDictionary.typing["wierd"] = listOf(word("weird", 20000000))
        FakeDictionary.valid["weird"] = 4000; FakeDictionary.valid["wired"] = 3000
        latinIME.prefs().edit { putBoolean(CorrLog.PREF, true) }
        setText("")
    }

    @AfterTest fun tearDown() {
        LearnedCorrections.resetForTest(); DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); SpaceRepair.resetForTest(); store.clear()
        latinIME.prefs().edit { putBoolean(CorrLog.PREF, false); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
    }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP)); key(ch.code) }
    private fun typeTaps(s: String) = s.forEach { if (it == ' ') key(' '.code) else tapKey(it) }
    private fun counter(name: String) = VbCollect.data()!!.stats.counterTotal(name)

    private fun settle() {
        VbCollect.keyboardHidden()
        val l = CountDownLatch(1)
        VbCollect.corrLogTask { l.countDown() }
        assertTrue(l.await(10, TimeUnit.SECONDS))
    }

    /** the newest entry of [typed], with its marks (the field is ended first so that the word is final) */
    private fun item(typed: String): CorrReview.Item { setText(""); settle(); return CorrReview.items(store.readAll().entries).first { it.row.typed == typed } }
    private fun again(s: String): String { setText(""); typeTaps(s); return text }

    @Test fun aWrongCorrectionIsBlockedForGoodAndTheUndoAllowsItAgain() {
        assertEquals("so weird ", again("so wierd "))
        val i = item("wierd")
        assertTrue(i.row.corrected); assertEquals("weird", i.row.committed)
        val m = assertNotNull(CorrTeach.wrong(store, i))
        assertTrue(m.wrong); assertTrue(LearnedCorrections.isBlocked("wierd", "weird"))
        assertEquals("so wierd ", again("so wierd "), "the keyboard's own correction is not made again")
        assertEquals("wierd ", again("wierd "), "nor at the start of a message")
        assertTrue(counter("review.blocked_heliboard") >= 2); assertEquals(1L, counter("review.wrong"))
        setText(""); settle()
        val i2 = CorrReview.items(store.readAll().entries).first { it.row.key == i.row.key }
        assertTrue(i2.mark!!.wrong)
        assertNotNull(CorrTeach.undoWrong(store, i2))
        assertFalse(LearnedCorrections.isBlocked("wierd", "weird"))
        assertEquals("so weird ", again("so wierd "))
    }

    @Test fun itShouldHaveBeenIsAppliedAtOnceAtTheNextOccurrenceInThatPosition() {
        assertEquals("so weird ", again("so wierd "))
        val i = item("wierd")
        assertFalse(i.row.startOfSentence)
        val m = assertNotNull(CorrTeach.should(store, i, "wired"))
        assertEquals(TaughtOutcome.SHOULD, m.label); assertEquals("wired", m.final)
        assertTrue(LearnedCorrections.pairs().single().taught)
        assertEquals("so wired ", again("so wierd "), "automatic at once, in the middle of a sentence")
        assertEquals(1L, counter("review.should"))
        val i2 = CorrReview.items(store.readAll().entries).first { it.row.key == i.row.key }
        assertEquals("wired", i2.finalWord)
        assertNotNull(CorrTeach.undoLabel(store, i2))
        assertEquals(0, LearnedCorrections.pairCount())
        assertEquals("so weird ", again("so wierd "))
    }

    @Test fun keepAsTypedProtectsTheWordFromEveryCorrector() {
        assertEquals("so weird ", again("so wierd "))
        val i = item("wierd")
        val m = assertNotNull(CorrTeach.keep(store, i, addToWords = false))
        assertEquals(TaughtOutcome.KEEP, m.label); assertEquals("wierd", m.final); assertFalse(m.personal)
        assertTrue(LearnedCorrections.isProtected("wierd"))
        assertEquals("so wierd ", again("so wierd "))
        // a later "it should have been" replaces the protection (the newest instruction wins)
        val i2 = CorrReview.items(store.readAll().entries).first { it.row.key == i.row.key }
        assertNotNull(CorrTeach.should(store, i2, "wired"))
        assertFalse(LearnedCorrections.isProtected("wierd"))
        assertEquals("so wired ", again("so wierd "))
        val i3 = CorrReview.items(store.readAll().entries).first { it.row.key == i.row.key }
        assertNotNull(CorrTeach.undoLabel(store, i3))
        assertEquals("so weird ", again("so wierd "))
    }

    @Test fun theFinalTextWasRightGoesToTheWordEventAsNumbersOnly() {
        assertEquals("so weird ", again("so wierd "))
        val i = item("wierd")
        assertTrue(i.row.ref != 0)
        assertNotNull(CorrTeach.right(store, i))
        val ev = VbCollect.data()!!.tuning.ring.toList().single { it.ref == i.row.ref }
        val tg = assertNotNull(ev.taught)
        assertEquals(listOf(TaughtOutcome.RIGHT, 0, 1), tg.take(3)); assertEquals(0, tg[4])
        CorrTeach.wrong(store, CorrReview.items(store.readAll().entries).first { it.row.key == i.row.key })
        val out = ByteArrayOutputStream()
        assertTrue(VbCollect.export(out, emptyMap()))
        val json = String(GZIPInputStream(out.toByteArray().inputStream()).readBytes(), Charsets.UTF_8)
        assertTrue(json.contains("\"pred\",\"ref\",\"taught\""), "the event fields name ref and taught")
        assertTrue(Regex(",${i.row.ref},\\[3,0,1,-?\\d+,1\\]\\]").containsMatchIn(json), "the event row ends with its ref and the corrected outcome")
        assertTrue(Regex("\"learned_corrections_blocked\":\"1\"").containsMatchIn(json))
        assertTrue(Regex("\"learned_corrections_protected\":\"0\"").containsMatchIn(json))
        assertFalse(json.contains("wierd") || json.contains("weird"), "no text in the numbers-only export")
        // undo takes the outcome back to the block alone
        val i2 = CorrReview.items(store.readAll().entries).first { it.row.key == i.row.key }
        CorrTeach.undoLabel(store, i2)
        assertContentEquals(intArrayOf(TaughtOutcome.NONE, -1, -1, -2, 1), VbCollect.data()!!.tuning.ring.toList().single { it.ref == i.row.ref }.taught)
    }

    @Test fun nothingIsTaughtFromPrivateFieldsButTheBlockHoldsEverywhere() {
        for (type in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI)) {
            setInputType(InputType.TYPE_CLASS_TEXT or type); setText(""); typeTaps("hello wierd "); settle()
        }
        setInputType(InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setText(""); typeTaps("so wierd "); settle()
        assertEquals(0, CorrReview.items(store.readAll().entries).size, "no entries, so nothing can be taught from these fields")
        assertTrue(LearnedCorrections.block("wierd", "weird"))
        assertEquals("so wierd ", again("so wierd "), "the block holds in an incognito field too: it only ever leaves the typed string")
    }

    @Test fun theBackupCopyCarriesWhatWasTaughtOnlyWithTheSwitchOn() {
        LearnedCorrections.block("wierd", "weird"); LearnedCorrections.protect("ttyping"); LearnedCorrections.teach("hiw", "his", false)
        val dir = createTempDirectory("vbreviewbk").toFile()
        val st = SecureStore(File(dir, "c.bin"), FakeCipher(), LearnedCorrections.model, { 0L }, { true })
        st.load(); st.save(force = true)
        val text = String(SecureStore.gunzip(LearnedCorrections.model.encodeForTransport()), Charsets.UTF_8)
        assertTrue(text.contains("B\twierd\tweird") && text.contains("P\tttyping") && text.contains("T\thiw\this"))
        val on = BackupTransport(File(dir, "bk"), File(dir, "id"), { true })
        on.sync(BackupTransport.Part.CORRECTIONS, st)
        assertTrue(on.exists(BackupTransport.Part.CORRECTIONS))
        val off = BackupTransport(File(dir, "bk2"), File(dir, "id2"), { false })
        off.afterLoad(BackupTransport.Part.CORRECTIONS, st)
        assertFalse(off.exists(BackupTransport.Part.CORRECTIONS), "backup off: no copy")
        // Forget all takes everything taught with it
        LearnedCorrections.forgetAll()
        assertEquals(0, LearnedCorrections.blockedCount()); assertEquals(0, LearnedCorrections.protectedCount()); assertEquals(0, LearnedCorrections.pairCount())
    }

    // ---- the other correctors

    private val lexicon = Lexicon.of("the" to 100000L, "cat" to 8000L, "hat" to 5000L, "is" to 60000L, "it" to 50000L, "go" to 20000L,
        "hello" to 20000L, "world" to 20000L, "and" to 90000L, "to" to 90000L, "a" to 100000L)

    // the missing-space repair test's lexicon (VbSpaceRepairTest)
    private val spaceLexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "from" to 30000L, "form" to 6000L,
        "that" to 40000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "on" to 40000L, "said" to 20000L, "i" to 80000L,
        "see" to 30000L, "you" to 90000L, "later" to 9000L, "good" to 30000L, "night" to 9000L, "nice" to 9000L, "work" to 20000L, "a" to 100000L)

    private fun decoderOn(corrects: Boolean, repair: Boolean, lex: Lexicon = lexicon) {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true); putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, corrects); putBoolean(SpaceRepair.PREF, repair)
        }
        SpaceRepair.resetForTest(); SpaceRepair.runner = { it.run() }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lex)
        setText("")
    }

    @Test fun theDecoderRespectsTheBlock() {
        decoderOn(corrects = true, repair = false)
        typeTaps("the "); tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t'); key(' '.code)
        assertEquals("the cat ", text)
        val i = item("cst")
        assertNotNull(CorrTeach.wrong(store, i))
        setText(""); typeTaps("the "); tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t'); key(' '.code)
        assertEquals("the cst ", text, "the decoder leaves the typed string")
        assertTrue(counter("review.blocked_decoder") >= 1)
    }

    @Test fun theMissingSpaceRepairRespectsTheBlock() {
        FakeDictionary.valid["the"] = 5000
        decoderOn(corrects = false, repair = true, lex = spaceLexicon)
        typeTaps("hello"); tapKey('b', dyP = 0.46f); typeTaps("world"); type(" ")
        assertEquals("hello world ", text)
        assertTrue(LearnedCorrections.block("hellobworld", "hello world"))
        setText(""); typeTaps("hello"); tapKey('b', dyP = 0.46f); typeTaps("world"); type(" ")
        assertFalse(text == "hello world ", "not split again: $text")
        assertTrue(counter("review.blocked_space") >= 1)
    }

    @Test fun theLearnedPairsRespectTheBlock() {
        repeat(3) { setText(""); typeTaps("so wierd"); pick("weird"); setText("") }
        LearnedCorrections.block("wierd", "weird")
        FakeDictionary.typing.remove("wierd")              // the keyboard's own rules would not correct it any more: only the pair could
        assertEquals("so wierd ", again("so wierd "))
        LearnedCorrections.unblock("wierd", "weird")
        assertEquals("so weird ", again("so wierd "), "the pair is used again once unblocked")
    }
}
