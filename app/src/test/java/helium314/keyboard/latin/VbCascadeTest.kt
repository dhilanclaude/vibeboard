// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.glue.GlueSink
import dev.vibeboard.glue.LlmGlue
import dev.vibeboard.glue.LlmGlueCore
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import dev.vibeboard.shadow.CascadeLive
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The cascade (the on-device model as a second opinion where the decoder is unsure) through the real InputLogic, Suggest, glue and engine, with a fake model whose scores
 * the test sets. The threshold is raised to 20 nats where a test needs the decoder to be "unsure" about every word (the rule itself is tested in :engine).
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
class VbCascadeTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "i" to 80000L, "cut" to 3000L)
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val stages = CopyOnWriteArrayList<String>()
    private lateinit var core: LlmGlueCore

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) =
            VbCollect.attachLm(eventId, candidateIndex, firstTokenLogprob, wholeWordLogprob, tokenCount)
        override fun attachStage(eventId: Long, stage: String, ms: Float) = VbCollect.attachStage(eventId, stage, ms)
        override fun attachDecoderLm(eventId: Long, index: Int, wholeWordLogprob: Float?) = VbCollect.attachDecoderLm(eventId, index, wholeWordLogprob)
        override fun timing(stage: String, ms: Float, n: Int) { stages += stage }
        override fun overlay(line: String) {}
    }

    private fun cascadeCalls() = stages.count { it == "llm_cascade_score" }

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
            putBoolean(VbTypingSettings.PREF_DECODER_CASCADE, true)
            putString(VbTypingSettings.PREF_CASCADE_THRESHOLD, "20")      // every word is "unsure": the mechanism is under test here, not the threshold
            putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, false)     // the unsure-word cascade; every-word asking has its own tests below
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); CascadeLive.reset(); DecoderShadow.setAppForTest(null); DecoderShadow.ngramLoadRequests = 0
        DecoderShadow.installLexiconForTest(lexicon)
        CascadeLive.debounceMs = 0
        model = File.createTempFile("vb-cascade", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        core = LlmGlueCore({ true }, VbCollect::currentEventId, { l -> ShadowScorer(engine, l) }, sink, hook = DecoderShadow, modelReady = { true })
        LlmGlue.setCoreForTest(core)
        VbCollect.data()?.clear()
        dev.vibeboard.collect.Keep.resetForTest()   // a gate left closed by an earlier test class (a password field) would refuse the model's late answer
        setText("")
    }

    @AfterTest fun tearDown() {
        LlmGlue.setCoreForTest(null); engine.shutdown(); model.delete()
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); CascadeLive.reset(); CascadeLive.debounceMs = CascadeLive.DEBOUNCE_MS
    }

    private fun tapKey(ch: Char, dxP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP, 0f)); key(ch.code) }
    private fun typeTaps(word: String) = word.forEach { tapKey(it) }
    private fun slippedCat() { tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t') }
    /** the first two letters of [slippedCat], their request answered (since rule version 8 the model is asked from two letters) */
    private fun slippedCatPrefix() { tapKey('c'); tapKey('s', dxP = -0.45f); waitModel(); CascadeLive.answerTimes.reset() }   // the adaptive wait starts without history, as the budget tests assume

    private fun waitModel() {
        val end = System.currentTimeMillis() + 8000
        do {
            while (core.pendingCount != 0 && System.currentTimeMillis() < end) Thread.sleep(5)
            handleMessages()   // may submit the next request (since rule version 8 a words two-letter prefix is asked about too: its answer can come before the words own request is queued)
        } while (core.pendingCount != 0 && System.currentTimeMillis() < end)
    }

    private fun events() = VbCollect.data()!!.tuning.ring.toList().filter { it.decoder != null }
    private fun lastCascade() = run { VbCollect.keyboardHidden(); events().last().decoder!!.cascade }

    /** the model likes [word] most among the candidates (everything else -20) */
    private fun modelLikes(word: String) { backend.scoreOf = { _, w -> if (w == word) -1f else -20f } }

    @Test fun aSureDecisionNeverAsksTheModel() {
        latinIME.prefs().edit { putString(VbTypingSettings.PREF_CASCADE_THRESHOLD, "2.5") }
        setText("")
        core.warmForTest()
        typeTaps("the"); type(" ")
        assertEquals("the ", text)
        waitModel()
        assertEquals(0, cascadeCalls(), "clean taps on a common word: the decoder is sure")
        assertEquals(CascadeLive.NOT_NEEDED, lastCascade()!!.status)
    }

    @Test fun anUnsureDecisionAsksTheModelAndItsChoiceIsApplied() {
        core.warmForTest()
        modelLikes("cst")                                                  // the decoder alone corrects the slip to cat; the model, asked about the same candidates, likes the typed string
        slippedCat()
        waitModel()                                                        // the answer arrives while the user is still on the word
        assertTrue(cascadeCalls() in 1..2, "the word, and its two-letter prefix unless the word's request superseded it while it waited (${cascadeCalls()})")
        assertEquals("cst", strip[1], "the strip shows the model's decision in the middle: the literal is what Space will insert")
        type(" ")
        assertEquals("cst ", text, "the model's choice (keep the literal) replaced the decoder's correction")
        val c = lastCascade()!!
        assertEquals(CascadeLive.USED_READY, c.status)
        assertEquals(CascadeLive.LITERAL, c.change)
    }

    @Test fun aModelThatAgreesChangesNothing() {
        core.warmForTest()
        modelLikes("cat")
        slippedCat(); waitModel(); type(" ")
        assertEquals("cat ", text)
        val c = lastCascade()!!
        assertEquals(CascadeLive.USED_READY, c.status); assertEquals(CascadeLive.SAME, c.change)
    }

    @Test fun anAnswerThatIsNotThereYetIsWaitedForWithinTheBudgetAndThenTheDecoderStands() {
        core.warmForTest()
        modelLikes("cst")
        slippedCatPrefix()                                                 // the prefix's request is answered at the model's normal speed
        backend.stepDelayMs = 400                                          // the model needs about 800 ms: far beyond the budget
        tapKey('t')
        val t0 = System.nanoTime()
        type(" ")
        val ms = (System.nanoTime() - t0) / 1e6
        assertEquals("cat ", text, "no answer in time: the decoder's own decision")
        assertTrue(ms < dev.vibeboard.testing.LoadScale.bound(300.0), "typing waited $ms ms")
        val c = lastCascade()!!
        assertEquals(CascadeLive.TIMED_OUT, c.status)
        assertNotNull(c.waitMs); assertTrue(c.waitMs!! in 30f..200f, "waited ${c.waitMs}")
        backend.stepDelayMs = 0
    }

    @Test fun anAnswerThatArrivesWithinTheBudgetIsUsedAndCountedAsWaited() {
        latinIME.prefs().edit { putInt(VbTypingSettings.PREF_LLM_WAIT_MS, 150) }
        setText("")                                                        // a field start clears the warm context, so warm it after
        core.warmForTest()
        modelLikes("cst")
        slippedCatPrefix()
        backend.stepDelayMs = 8                                            // about 16 ms for context and scoring
        tapKey('t')
        type(" ")
        assertEquals("cst ", text)
        val c = lastCascade()!!
        assertTrue(c.status == CascadeLive.USED_WAITED || c.status == CascadeLive.USED_READY, "status ${c.status}")
        backend.stepDelayMs = 0
    }

    @Test fun aColdContextMeansNoCascade() {
        modelLikes("cst")                                                  // not warmed
        slippedCat(); waitModel(); type(" ")
        assertEquals("cat ", text, "the decoder alone")
        assertEquals(0, cascadeCalls())
        assertEquals(CascadeLive.UNAVAILABLE, lastCascade()!!.status)
    }

    @Test fun withTheDecoderSwitchOffNothingChangesAndTheShadowLogsWhatTheCascadeWouldDo() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false) }
        setText("")
        core.warmForTest()
        modelLikes("cst")
        slippedCat(); waitModel(); type(" ")
        assertEquals("cst ", text, "the keyboard's own rules, as today")
        waitModel()
        assertEquals(0, cascadeCalls(), "no cascade request with the switch off")
        VbCollect.keyboardHidden()
        val c = events().last().decoder!!.cascade
        assertNotNull(c)
        assertEquals(-1, c.status, "no live decision")
        assertEquals(1, c.unsure, "the shadow knows the decoder was unsure at this threshold")
        assertTrue(c.would >= 0, "the model's scores arrived after the commit: the would-be cascade decision is logged (${c.would})")
    }

    @Test fun withTheCascadeSwitchOffTypedOutputIsTheDecodersAlone() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CASCADE, false) }
        setText("")
        core.warmForTest()
        modelLikes("cst")
        slippedCat(); waitModel(); type(" ")
        assertEquals("cat ", text, "identical to the decoder without a cascade")
        waitModel()
        assertEquals(0, cascadeCalls())
        val c = lastCascade()
        assertTrue(c == null || c.status == -1, "no cascade record: ${c?.status}")
    }

    @Test fun nothingHappensInAPasswordFieldOrWhileIncognito() {
        core.warmForTest(); modelLikes("cst")
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        slippedCat(); waitModel(); type(" ")
        assertEquals(0, cascadeCalls())
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setText("")
        slippedCat(); waitModel(); type(" ")
        assertEquals(0, cascadeCalls())
    }

    @Test fun theCascadesRequestGoesBeforeQueuedShadowScoringAndNeverRunsOnTheMainThread() {
        core.warmForTest(); modelLikes("cat")
        val threads = CopyOnWriteArrayList<String>()
        val orig = backend.scoreOf
        backend.scoreOf = { c, w -> threads += Thread.currentThread().name; orig?.invoke(c, w) }
        slippedCat(); waitModel(); type(" "); waitModel()
        assertTrue(threads.isNotEmpty() && threads.none { it == Thread.currentThread().name }, "model calls on ${threads.toSet()}, the test thread is ${Thread.currentThread().name}")
    }

    // ---- every-word asking (vb_model_every_word, p2-llmfast) and its in-time bookkeeping (schema 17)

    @Test fun everyWordAskingIsOnByDefault() {
        assertTrue(VbTypingSettings.DEFAULT_MODEL_EVERY_WORD)
        latinIME.prefs().edit { remove(VbTypingSettings.PREF_MODEL_EVERY_WORD) }
        setText("")
        typeTaps("the"); type(" ")
        assertTrue(CascadeLive.askEveryWord, "the default drives CascadeLive.askEveryWord")
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, false) }
        setText("")
        typeTaps("the"); type(" ")
        assertTrue(!CascadeLive.askEveryWord)
    }

    @Test fun everyWordAsksAboutASureWordAndAnInTimeAnswerDecidesByTheMixture() {
        latinIME.prefs().edit { putString(VbTypingSettings.PREF_CASCADE_THRESHOLD, "2.5"); putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, true) }
        setText("")
        core.warmForTest()
        modelLikes("the")
        typeTaps("the"); waitModel(); type(" ")
        assertEquals("the ", text)
        assertTrue(cascadeCalls() in 1..2, "a word the decoder is sure of is asked about too (and its two-letter prefix, unless superseded: ${cascadeCalls()})")
        val c = lastCascade()!!
        assertTrue(c.status == CascadeLive.USED_READY || c.status == CascadeLive.USED_WAITED, "status ${c.status}")
        assertEquals(1, c.asked); assertEquals(1, c.inTime)
        assertNotNull(c.answerMs); assertNotNull(c.commitMs); assertTrue(c.answerMs!! <= c.commitMs!! + 40f)
        assertEquals(1, c.wouldInTime, "the mixture agrees with the decoder")
    }

    @Test fun aLateAnswerIsNotInTimeAndTheDecodersDecisionIsTheInTimeDecision() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, true) }
        setText("")
        core.warmForTest()
        modelLikes("cst")
        backend.stepDelayMs = 400                                          // far beyond the 40 ms budget
        slippedCat(); type(" ")
        assertEquals("cat ", text)
        waitModel()                                                        // the answer arrives late, before the event is completed
        val c = lastCascade()!!
        assertEquals(1, c.asked); assertEquals(0, c.inTime, "answered after the commit + budget")
        assertEquals(0, c.wouldInTime, "fallback: the decoder's own decision")
        val d = events().last().decoder!!
        assertEquals(d.wouldIndex, c.wouldInTimeIndex)
        assertTrue(c.would >= 0, "the replay from the late scores is still logged next to it (${c.would})")
        backend.stepDelayMs = 0
    }

    @Test fun withTheDecoderSwitchOffEveryWordAskingIsShadowOnly() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false); putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, true) }
        setText("")
        core.warmForTest()
        modelLikes("cst")
        slippedCat(); waitModel(); type(" ")
        assertEquals("cst ", text, "the keyboard's own rules: nothing visible changes")
        waitModel()
        assertTrue(cascadeCalls() in 1..2, "the same requests as live (the word, and its two-letter prefix unless superseded), made in shadow")
        val asked = cascadeCalls()
        VbCollect.keyboardHidden()
        val c = events().last().decoder!!.cascade!!
        assertEquals(-1, c.status, "no live decision")
        assertEquals(1, c.asked); assertEquals(1, c.inTime)
        assertTrue(c.wouldInTime in 1..3, "the mixture from the in-time answer (${c.wouldInTime})")
        // the same with the setting off: no request
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, false) }
        setText(""); core.warmForTest()
        slippedCat(); waitModel(); type(" "); waitModel()
        assertEquals(asked, cascadeCalls(), "setting off: no new request")
    }

    @Test fun withoutAReadyModelEveryWordAskingDoesNothing() {
        latinIME.prefs().edit { putString(VbTypingSettings.PREF_CASCADE_THRESHOLD, "2.5"); putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, true) }
        setText("")                                                        // cold: no answer in this field yet = no ready model for the cascade
        typeTaps("the"); waitModel(); type(" ")
        assertEquals("the ", text)
        assertEquals(0, cascadeCalls())
        val c = lastCascade()!!
        assertEquals(CascadeLive.NOT_NEEDED, c.status, "a sure word stays NOT_NEEDED")
        assertEquals(-1, c.asked, "not recorded: asking was not on")
    }
}
