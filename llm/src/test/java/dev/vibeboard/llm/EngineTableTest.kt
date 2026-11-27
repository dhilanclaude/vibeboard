// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The key-target table request ([LlmEngine.predictTable]) among the other jobs (docs section 76): a prefetch never replaces it, it runs before the prefetches, and it does not wait behind a running prediction or shadow job. */
class EngineTableTest {
    private lateinit var model: File
    private val engines = ArrayList<LlmEngine>()

    @BeforeTest fun setUp() { model = File.createTempFile("vb-llm", ".gguf").apply { writeText("GGUF") } }
    @AfterTest fun tearDown() { engines.forEach { it.shutdown() }; model.delete() }

    private fun engine(b: FakeBackend): LlmEngine {
        b.topTokenList = listOf(TokenScore(1, -1f))
        val e = LlmEngine(b, "", LlmEngine.Settings()).also { engines += it }
        e.setModel(model.path)
        val l = CountDownLatch(1)
        e.score(ScoreRequest("warm up ", listOf("a"))) { l.countDown() }
        assertTrue(l.await(5, TimeUnit.SECONDS), "the model loads")
        return e
    }

    private val outcomes: MutableMap<String, Any?> = Collections.synchronizedMap(HashMap())
    private val order: MutableList<String> = Collections.synchronizedList(ArrayList())
    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!cond()) { assertTrue(System.currentTimeMillis() < end, "timed out: $what"); Thread.sleep(2) }
    }

    @Test fun aPrefetchDoesNotReplaceAWaitingTableRequestAndComesAfterIt() {
        val b = FakeBackend(stepDelayMs = 40)
        val e = engine(b)
        e.score(ScoreRequest("d0 ", listOf("x")), Purpose.DECISION) { }   // runs first: the others wait
        waitFor("d0 runs") { "d0 " in b.contexts }
        e.prefetch("prefetch before ") { c -> outcomes["pre1"] = c; if (c != null) order += "pre1" }
        e.predictTable("table ") { o -> outcomes["table"] = o; if (o is LlmOutcome.Done<*>) order += "table" }
        e.prefetch("prefetch after ") { c -> outcomes["pre2"] = c; if (c != null) order += "pre2" }   // replaces the first prefetch, not the table request
        waitFor("all answered") { "table" in outcomes && "pre2" in outcomes && "pre1" in outcomes }
        assertIs<LlmOutcome.Done<*>>(outcomes["table"], "the table request was served")
        assertEquals(null, outcomes["pre1"], "the older prefetch was replaced by the newer one")
        assertEquals(listOf("table", "pre2"), order.toList(), "the table request first")
    }

    @Test fun aTableRequestAbortsARunningPredictionAndPutsBackAShadowJob() {
        val b = FakeBackend(stepDelayMs = 60)
        val e = engine(b)
        e.predict("older words ", 5, { listOf("y") }) { o -> outcomes["pred"] = o }
        waitFor("the prediction runs") { "older words " in b.contexts }
        e.predictTable("table ") { o -> outcomes["table"] = o }
        waitFor("answered") { "table" in outcomes && "pred" in outcomes }
        assertIs<LlmOutcome.Done<*>>(outcomes["table"])
        assertIs<LlmOutcome.Superseded>(outcomes["pred"], "the prediction of the earlier words does not hold the table up")
        // a log-only job that runs is put back and done afterwards
        e.score(ScoreRequest("shadow ", listOf("x")), Purpose.SHADOW) { o -> outcomes["shadow"] = o }
        waitFor("the shadow job runs") { "shadow " in b.contexts }
        e.predictTable("table two ") { o -> outcomes["table2"] = o }
        waitFor("answered two") { "table2" in outcomes && "shadow" in outcomes }
        assertIs<LlmOutcome.Done<*>>(outcomes["table2"]); assertIs<LlmOutcome.Done<*>>(outcomes["shadow"], "put back, then served")
    }

    @Test fun aNewerTableRequestAbortsARunningTableRequest() {
        val b = FakeBackend(stepDelayMs = 60)
        val e = engine(b)
        e.predictTable("speculative ") { o -> outcomes["spec"] = o }
        waitFor("the speculative request runs") { "speculative " in b.contexts }
        e.predictTable("real ") { o -> outcomes["real"] = o }
        waitFor("answered") { "spec" in outcomes && "real" in outcomes }
        assertIs<LlmOutcome.Superseded>(outcomes["spec"], "only the newest word slot can use a table: the older one is aborted")
        assertIs<LlmOutcome.Done<*>>(outcomes["real"])
    }

    @Test fun cancelTableDropsAWaitingRequestAndAbortsARunningOneAndNothingElse() {
        val b = FakeBackend(stepDelayMs = 60)
        val e = engine(b)
        e.score(ScoreRequest("d0 ", listOf("x")), Purpose.DECISION) { o -> outcomes["d0"] = o }   // a decision runs: nothing aborts it
        waitFor("d0 runs") { "d0 " in b.contexts }
        val waiting = e.predictTable("waiting ") { o -> outcomes["waiting"] = o }
        e.prefetch("prefetch ") { c -> outcomes["pre"] = c }
        assertTrue(e.cancelTable(waiting), "a waiting request is dropped")
        assertEquals(false, e.cancelTable(waiting), "once")
        assertEquals(false, e.cancelTable(null))
        waitFor("answered") { "waiting" in outcomes && "d0" in outcomes && "pre" in outcomes }
        assertIs<LlmOutcome.Superseded>(outcomes["waiting"])
        assertIs<LlmOutcome.Done<*>>(outcomes["d0"], "a pending decision is never touched")
        assertTrue("waiting " !in b.contexts, "it never ran")
        // a running request is aborted; the job that waits behind it still runs
        val running = e.predictTable("running ") { o -> outcomes["running"] = o }
        waitFor("it runs") { "running " in b.contexts }
        e.prefetch("prefetch two ") { c -> outcomes["pre2"] = c }
        assertTrue(e.cancelTable(running))
        waitFor("answered two") { "running" in outcomes && "pre2" in outcomes }
        assertIs<LlmOutcome.Superseded>(outcomes["running"])
        assertTrue(outcomes["pre2"] != null, "the prefetch behind it was served")
        // a request that is not the one asked about is left alone
        val other = e.predictTable("other ") { o -> outcomes["other"] = o }
        assertEquals(false, e.cancelTable(Any()))
        waitFor("other answered") { "other" in outcomes }
        assertIs<LlmOutcome.Done<*>>(outcomes["other"]); assertTrue(other != null)
    }

    @Test fun aPrefetchStillDoesNotAbortARunningPrediction() {
        val b = FakeBackend(stepDelayMs = 40)
        val e = engine(b)
        e.predict("older words ", 5, { listOf("y") }) { o -> outcomes["pred"] = o }
        waitFor("the prediction runs") { "older words " in b.contexts }
        e.prefetch("prefetch ") { c -> outcomes["pre"] = c }
        waitFor("answered") { "pre" in outcomes && "pred" in outcomes }
        assertIs<LlmOutcome.Done<*>>(outcomes["pred"])
    }
}
