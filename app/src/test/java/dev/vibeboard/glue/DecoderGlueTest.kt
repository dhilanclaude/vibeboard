// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.collect.CommitKind
import dev.vibeboard.collect.RelativeScores
import dev.vibeboard.collect.DecoderCandidate
import dev.vibeboard.collect.DecoderEvent
import dev.vibeboard.collect.TuningCandidate
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.collect.TuningOutcome
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The decoder strings travel through the glue to the same model call as the keyboard's candidates; the hook is only used when wanted. */
class DecoderGlueTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val tuning = TuningLog { 0L }
    private var live = 0L
    private var llmOn = true
    private var wanted = true
    private val captures = CopyOnWriteArrayList<String>()
    private val runs = CopyOnWriteArrayList<String>()
    private var decoderStrings = listOf("hello", "hullo", "hrllo")
    private lateinit var core: LlmGlueCore

    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) =
            tuning.attachLm(eventId, candidateIndex, firstTokenLogprob, wholeWordLogprob, tokenCount)
        override fun attachStage(eventId: Long, stage: String, ms: Float) = tuning.attachStage(eventId, stage, ms)
        override fun timing(stage: String, ms: Float, n: Int) {}
        override fun overlay(line: String) {}
        override fun attachDecoderLm(eventId: Long, index: Int, wholeWordLogprob: Float?) = tuning.attachDecoderLm(eventId, index, wholeWordLogprob)
    }

    private val hook = object : DecoderHook {
        override fun wanted() = wanted
        override fun capture(typed: String): Any? { captures += typed; return typed }
        override fun run(eventId: Long, captured: Any, typed: String): List<String> {
            runs += typed
            val cands = decoderStrings.mapIndexed { i, _ -> DecoderCandidate(-1f, -2f, 5, 1, i == decoderStrings.size - 1) }
            return if (tuning.attachDecoder(eventId, DecoderEvent(0.1f, 10, false, 5, false, cands), decoderStrings)) decoderStrings else emptyList()
        }
    }

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-dglue", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        core = LlmGlueCore({ llmOn }, { live }, { l -> ShadowScorer(engine, l) }, sink, hook = hook)   // jobs run on the calling thread
    }

    @AfterTest fun tearDown() { engine.shutdown(); model.delete() }

    private fun suggest(typed: String, words: List<String>): Long {
        val id = tuning.begin(1, typed.length, words.map { TuningCandidate(0, 0, 0, it.length, 0, it == typed) }, typed, words)
        if (live != 0L) tuning.discard(live)
        live = id
        core.onSuggestions(id, typed) { words }
        return id
    }

    private fun commit(typed: String, text: String) { core.onCommit(typed) { n -> text.takeLast(n) }; live = 0L }

    private fun waitIdle() {
        val end = System.currentTimeMillis() + 8000
        while (core.pendingCount != 0 && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals(0, core.pendingCount)
    }

    private fun finish(id: Long) { tuning.finish(id, TuningOutcome(0, CommitKind.SPACE, false), "hello") }

    @Test fun decoderStringsAreScoredInTheSameCallAsTheKeyboardsCandidatesAndDeduplicated() {
        val id = suggest("hrllo", listOf("hrllo", "hello", "Hello"))
        commit("hrllo", "say hrllo")
        waitIdle()
        assertEquals(1, backend.scored.size, "the model is called once per token")
        assertEquals(listOf("hrllo", "hello", "Hello", "hullo"), backend.scored.single(), "keyboard candidates first, then the decoder's strings that are not among them")
        finish(id)
        val e = tuning.ring.toList().single()
        val exp = { w: String -> FakeBackend().let { it.load("m", 512, 1); it.setContext("say "); it.score(w) } }
        val rel = { w: String -> RelativeScores.round((exp(w).logProb - exp("hrllo").logProb).toFloat()) }   // schema 10: relative to the typed string
        assertEquals(rel("hello"), e.candidates[1].lmWholeWordLogprob)
        val d = assertNotNull(e.decoder)
        assertEquals(listOf("hello", "hullo", "hrllo").map { rel(it) }, d.candidates.map { it.lmWholeWordLogprob })   // a shared string shares its score
    }

    @Test fun withoutAModelTheDecoderStillRunsAndNoRequestIsMade() {
        llmOn = false
        val id = suggest("hrllo", listOf("hrllo", "hello"))
        commit("hrllo", "say hrllo")
        assertEquals(listOf("hrllo"), runs)
        assertTrue(backend.scored.isEmpty() && backend.calls.isEmpty())
        finish(id)
        val d = assertNotNull(tuning.ring.toList().single().decoder)
        assertEquals(3, d.candidates.size)
        assertTrue(d.candidates.all { it.lmWholeWordLogprob == null })
    }

    @Test fun whenTheHookIsNotWantedNothingIsCapturedAndNoDecoderRuns() {
        wanted = false
        val id = suggest("hello", listOf("hello", "help"))
        commit("hello", "say hello")
        waitIdle()
        assertTrue(captures.isEmpty() && runs.isEmpty())
        assertEquals(listOf(listOf("hello", "help")), backend.scored.toList())     // the model path is as before
        finish(id)
        assertEquals(null, tuning.ring.toList().single().decoder)
    }

    @Test fun aPickedPredictionHasNoTokenAndIsNotDecoded() {
        val id = suggest("", listOf("the", "a"))
        commit("", "so ")
        waitIdle()
        assertTrue(captures.isEmpty())
        assertEquals(listOf(listOf("the", "a")), backend.scored.toList())
        finish(id)
    }
}
