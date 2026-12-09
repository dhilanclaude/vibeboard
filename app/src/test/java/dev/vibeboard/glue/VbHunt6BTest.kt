// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.glue

import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.ShadowScorer
import dev.vibeboard.shadow.CascadeLive
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Bug hunt 6, letter B: the model request path. An answer is kept in a ticket per typed word and candidate set; two things must hold:
 * the answer for the text before an earlier word is not applied to a later word of the same spelling, and a request that ended without an answer
 * (replaced by a newer key's request) is asked again when the same string is typed again.
 */
class VbHunt6BTest {
    private lateinit var model: File
    private lateinit var engine: LlmEngine
    private val backend = FakeBackend()
    private val sink = object : GlueSink {
        override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) = false
        override fun attachStage(eventId: Long, stage: String, ms: Float) = false
        override fun timing(stage: String, ms: Float, n: Int) {}
        override fun overlay(line: String) {}
    }

    private fun core() = LlmGlueCore({ true }, { 0L }, { l -> ShadowScorer(engine, l) }, sink,
        modelReady = { engine.state == LlmEngine.State.Ready || engine.state == LlmEngine.State.Unloaded },
        prefetcher = { c -> engine.prefetch(c) }, busy = { engine.busyMs to engine.busyTokens })

    @BeforeTest fun setUp() {
        model = File.createTempFile("vb-hunt6b", ".gguf").apply { writeText("GGUF") }
        engine = LlmEngine(backend).also { it.setModel(model.path) }
        val end = System.currentTimeMillis() + 8000
        while (engine.state == LlmEngine.State.NoModel && System.currentTimeMillis() < end) Thread.sleep(5)
        CascadeLive.resetForTest(); CascadeLive.askEveryWord = true
        val c = core(); c.warmForTest(); LlmGlue.setCoreForTest(c)
    }

    @AfterTest fun tearDown() { backend.stepDelayMs = 0; engine.shutdown(); model.delete(); CascadeLive.resetForTest(); CascadeLive.askEveryWord = false; LlmGlue.setCoreForTest(null) }

    private fun result(literal: String, vararg hyp: Pair<String, Double>) = DecodeResult(
        literal, hyp.map { (t, s) -> Hypothesis(t, -1.0, -5.0, s, t == literal, 1) }, hyp.first().first)

    private fun ask(w: String, context: String): CascadeLive.Eval {
        val e = CascadeLive.evaluate(w, result(w, w to 0.0, w + "s" to -20.0), false, CascadeLive.Settings(2.5, 60))
        CascadeLive.submitPending(w) { context }
        return e
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!ok() && System.currentTimeMillis() < end) Thread.sleep(2)
        assertTrue(ok(), what)
    }

    @Test fun anAnswerForTheTextBeforeAnEarlierWordIsNotUsedForALaterWordOfTheSameSpelling() {
        val first = ask("tehx", "I said ").ticket!!
        until("the first answer") { first.finished }
        // the word is committed (the text before the cursor changes), then the same string is typed again after other text
        LlmGlue.onCommit("tehx") { null }
        val again = ask("tehx", "You said something else, then ")
        assertEquals(-1, again.status, "a new request is made for the new context; the old answer is not used")
        assertTrue(again.ticket !== first)
    }

    @Test fun aRequestThatEndedWithoutAnAnswerIsAskedAgainWhenTheSameStringIsTypedAgain() {
        backend.stepDelayMs = 60
        ask("aone", "I said ")
        // the first request must be running before the next two come: a decision request replaces a waiting one, never a running one. Without this wait,
        // when the worker had not taken "aone" yet, "btwo" replaced it, and a pause of this thread (the full suite) let the worker take "btwo" before "cthr" came
        until("the first request runs") { engine.workState() == "decision" }
        val b = ask("btwo", "I said ").ticket!!
        ask("cthr", "I said ")          // replaces the waiting request of "btwo" (or it never ran): that one ends without an answer
        until("the replaced request ended") { b.finished }
        assertFalse(b.lm != null, "no answer for the replaced request")
        // the user deletes back to the same string: it must be asked again, not stay "unavailable" for the rest of the field
        val again = ask("btwo", "I said ")
        assertEquals(-1, again.status, "asked again")
    }
}
