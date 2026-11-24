// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.PrevLog
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.glue.GlueSink
import dev.vibeboard.glue.LlmGlue
import dev.vibeboard.glue.LlmGlueCore
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.ScoreRequest
import dev.vibeboard.llm.ShadowScorer
import dev.vibeboard.shadow.CascadeLive
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.PrevCheck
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The right-context check of the previous word (shadow) through the real InputLogic, collector, glue and engine, with a fake model whose scores the test sets:
 * it runs once the next word is committed, fills the word event of the previous word and changes no text; nothing for a stale context, after a field change,
 * in a password field or incognito; not asked while the cascade is busy with the word being typed.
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
class VbPrevCheckTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "form" to 4000L, "from" to 50000L, "farm" to 700L, "its" to 9000L, "it's" to 20000L,
        "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "i" to 80000L)
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val stages = CopyOnWriteArrayList<String>()
    private val lowRequests = AtomicInteger()
    private val lowAnswers = AtomicInteger()
    private lateinit var core: LlmGlueCore

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) =
            VbCollect.attachLm(eventId, candidateIndex, firstTokenLogprob, wholeWordLogprob, tokenCount)
        override fun attachStage(eventId: Long, stage: String, ms: Float) = VbCollect.attachStage(eventId, stage, ms)
        override fun attachDecoderLm(eventId: Long, index: Int, wholeWordLogprob: Float?) = VbCollect.attachDecoderLm(eventId, index, wholeWordLogprob)
        override fun timing(stage: String, ms: Float, n: Int) { stages += stage }
        override fun overlay(line: String) {}
    }

    @BeforeTest fun setUp() {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false)       // the keyboard's own rules decide, as by default
            putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, false)       // no cascade request per word unless a test asks for it
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); CascadeLive.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        CascadeLive.debounceMs = 0
        PrevCheck.reset(); PrevCheck.margin = dev.vibeboard.engine.decode.PrevWordRule.DEFAULT_MARGIN; PrevCheck.enabled = true // off by default: these tests are of the check itself
        model = File.createTempFile("vb-prev", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        core = LlmGlueCore({ true }, VbCollect::currentEventId, { l -> ShadowScorer(engine, l) }, sink, hook = DecoderShadow, modelReady = { true },
            lowScorer = { c, w, done ->
                lowRequests.incrementAndGet()
                engine.scoreLow(ScoreRequest(c, w, 0L)) { o ->
                    try {
                        if (o is LlmOutcome.Done) done(DoubleArray(w.size) { i -> o.value.score.words[i].logProb.toDouble() }, 1.0) else done(null, 0.0)
                    } finally { lowAnswers.incrementAndGet() }
                }
            })
        LlmGlue.setCoreForTest(core)
        VbCollect.data()?.clear()
        setText("")
        // the model must be loaded before the lowest-priority request runs (it never loads it): one request of the shadow scoring does that
        core.warmForTest()
    }

    @AfterTest fun tearDown() {
        LlmGlue.setCoreForTest(null); engine.shutdown(); model.delete()
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); CascadeLive.reset(); CascadeLive.debounceMs = CascadeLive.DEBOUNCE_MS; PrevCheck.reset(); PrevCheck.enabled = PrevCheck.DEFAULT_ENABLED
    }

    private fun tapKey(ch: Char) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, 0f, 0f)); key(ch.code) }
    private fun word(w: String, sep: String = " ") { w.forEach { tapKey(it) }; waitModel(); type(sep); waitModel() }

    private fun waitModel() {
        val end = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < end) {
            if (core.pendingCount == 0 && lowAnswersSettled()) break
            Thread.sleep(5)
        }
        Thread.sleep(20)
        handleMessages()
    }
    /** every lowest-priority request has had its outcome (an answer, a cancellation or a drop) */
    private fun lowAnswersSettled() = lowAnswers.get() >= lowRequests.get()

    /** the checks recorded in the finished word events, by typed length */
    private fun checks(): List<Pair<Int, PrevLog>> = VbCollect.data()!!.tuning.ring.toList().mapNotNull { e -> e.decoder?.prev?.let { e.typedLength to it } }

    /** the model likes "it's the" a lot more than "its the"; with the left context alone it slightly prefers its */
    private fun modelPrefersFromBeforeThe() {
        backend.scoreOf = { _, w -> when (w) { "it's the" -> -1f; "its the" -> -40f; "its" -> -5f; "it's" -> -6f; else -> -40f } }
    }

    private fun warmUp() { word("go"); VbCollect.keyboardHidden(); VbCollect.data()?.clear(); setText("") ; core.warmForTest() }

    @Test fun afterTheNextWordTheModelComparesThePreviousWordWithItsAlternativesAndNothingVisibleChanges() {
        warmUp()
        modelPrefersFromBeforeThe()
        word("its"); word("the")
        word("cat")                                                    // the event of "its" closes two committed words later
        assertEquals("its the cat ", text, "shadow only: the text is what was typed")
        VbCollect.keyboardHidden()
        assertTrue(backend.scored.any { "it's the" in it && "its the" in it && "its" in it }, "single words and two-word strings in one request: ${backend.scored}")
        assertTrue(backend.contexts.isNotEmpty())
        val p = assertNotNull(checks().firstOrNull { it.first == 3 }?.second, "a check in the event of its: ${checks()}")
        assertEquals(PrevCheck.CHECKED, p.status)
        assertTrue(p.alts >= 1, "it's (${p.alts})")
        assertEquals(1, p.would, "a revision would be proposed (score ${p.score})")
        assertEquals(39f, p.leadRight); assertEquals(-1f, p.leadLeft)
        assertEquals(0, p.finalIs, "the user kept its")
        assertEquals(1, p.version)
    }

    @Test fun theCheckIsOffByDefaultNothingIsAskedOrRecorded() {
        assertFalse(PrevCheck.DEFAULT_ENABLED, "the user decided the check is not useful: off unless a switch turns it on")
        warmUp()
        PrevCheck.enabled = PrevCheck.DEFAULT_ENABLED
        modelPrefersFromBeforeThe()
        word("its"); word("the"); word("cat")
        VbCollect.keyboardHidden()
        assertTrue(backend.scored.none { "its the" in it }, "no request for the previous word: ${backend.scored}")
        assertTrue(checks().isEmpty(), "no prev_check element: ${checks()}")
    }

    @Test fun aSmallRightContextLeadProposesNothing() {
        warmUp()
        backend.scoreOf = { _, w -> when (w) { "it's the" -> -10f; "its the" -> -11f; "its" -> -5f; "it's" -> -6f; else -> -40f } }
        word("its"); word("the"); word("cat")
        VbCollect.keyboardHidden()
        val p = assertNotNull(checks().firstOrNull { it.first == 3 }?.second)
        assertEquals(PrevCheck.CHECKED, p.status)
        assertEquals(0, p.would)
    }

    @Test fun aWordFollowedByPunctuationIsAStaleContextAndTheModelIsNotAsked() {
        warmUp()
        modelPrefersFromBeforeThe()
        word("its", ","); type(" "); word("the"); word("cat")
        VbCollect.keyboardHidden()
        assertTrue(backend.scored.none { l -> "its the" in l }, "its was not checked: ${backend.scored}")
        assertEquals(0, lowRequests.get(), "its: stale; the (checked after cat): no alternative passes the gate")
        assertEquals(PrevCheck.STALE, assertNotNull(checks().firstOrNull { it.first == 3 }?.second, "${checks()}").status)
    }

    @Test fun aFieldChangeBetweenTheWordsMeansNoCheckAndALateAnswerIsNotAttached() {
        warmUp()
        modelPrefersFromBeforeThe()
        word("its")
        setText("")                                                    // another field (or the same one restarted)
        word("the"); word("cat")
        VbCollect.keyboardHidden()
        assertEquals(0, lowRequests.get(), "no check across a field change")
        // a check that is still running when the field changes: its answer is not attached
        VbCollect.data()?.clear(); setText(""); core.warmForTest()
        word("its")
        backend.stepDelayMs = 150
        "the".forEach { tapKey(it) }; type(" ")
        setText("")                                                    // the field changes while the model works
        backend.stepDelayMs = 0
        waitModel(); Thread.sleep(400); handleMessages()
        VbCollect.keyboardHidden()
        val p = checks().firstOrNull { it.first == 3 }?.second
        if (p != null) { assertEquals(PrevCheck.NO_ANSWER, p.status); assertNull(p.leadRight) }
        assertEquals("", text)
    }

    @Test fun nothingInAPasswordFieldOrWhileIncognito() {
        warmUp()
        modelPrefersFromBeforeThe()
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        word("its"); word("the"); word("cat")
        assertEquals(0, lowRequests.get())
        setInputType(android.text.InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setText("")
        word("its"); word("the"); word("cat")
        assertEquals(0, lowRequests.get())
        assertTrue(checks().isEmpty())
    }

    @Test fun whileTheCascadeIsBusyWithAWordTheCheckIsNotAsked() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, true) }
        warmUp()
        modelPrefersFromBeforeThe()
        word("its")
        backend.stepDelayMs = 200                                      // the model is slow: the request for "the" is still running at its Space
        core.warmForTest()
        "the".forEach { tapKey(it) }; type(" ")
        backend.stepDelayMs = 0
        waitModel(); Thread.sleep(300); waitModel()
        word("cat")
        VbCollect.keyboardHidden()
        val p = assertNotNull(checks().firstOrNull { it.first == 3 }?.second, "${checks()}")
        assertEquals(PrevCheck.BUSY, p.status)
        assertTrue(backend.scored.none { l -> "its the" in l }, "its was not checked")
    }
}
