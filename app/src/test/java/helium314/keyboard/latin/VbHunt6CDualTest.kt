// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.collect.VbCollect
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.predict.DualPredict
import dev.vibeboard.shadow.DualModel
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Bug hunt 6, letter C: the counters of the two-model next-word comparison ([DualPredict]) when a sample is voided while its answers are on the way. */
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
class VbHunt6CDualTest : VbInputHarness() {
    private lateinit var liveFile: File
    private lateinit var cmpFile: File
    private lateinit var live: LlmEngine
    private lateinit var cmp: LlmEngine
    private val liveBackend = FakeBackend()
    private val cmpBackend = FakeBackend()

    private fun count(name: String) = VbCollect.data()!!.stats.counterTotal(name)

    private fun waitFor(cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(3)
        assertTrue(cond())
    }

    @BeforeTest fun engines() {
        liveFile = File.createTempFile("vb-h6c-live", ".gguf").apply { writeText("GGUF") }
        cmpFile = File.createTempFile("vb-h6c-cmp", ".gguf").apply { writeText("GGUF") }
        live = LlmEngine(liveBackend).also { it.setModel(liveFile.path) }
        cmp = LlmEngine(cmpBackend, threadName = "vb-llm2").also { it.setModel(cmpFile.path) }
        waitFor { live.state != LlmEngine.State.NoModel && cmp.state != LlmEngine.State.NoModel }
        val a = CountDownLatch(2)
        live.preload { _, _ -> a.countDown() }; cmp.preload { _, _ -> a.countDown() }
        assertTrue(a.await(30, TimeUnit.SECONDS))
        DualModel.onForTest = true; DualModel.comparisonEngineForTest = cmp; DualModel.liveEngineForTest = live
        DualPredict.reset()
        VbCollect.data()?.clear()
    }

    @AfterTest fun tearDown() {
        live.shutdown(); cmp.shutdown(); liveFile.delete(); cmpFile.delete()
        DualModel.onForTest = null; DualModel.comparisonEngineForTest = null; DualModel.liveEngineForTest = null
        DualPredict.reset()
    }

    private fun quiet() {
        waitFor { live.idleNow() && cmp.idleNow() }
        Thread.sleep(150)
        waitFor { live.idleNow() && cmp.idleNow() }
    }

    @Test fun aCommitBeforeTheAnswersCountsTheSampleLateAndNothingElse() {
        liveBackend.stepDelayMs = 150   // the live answer is still on its way when the word is committed
        DualPredict.onRequest("see you", live, true)
        assertEquals(1L, count("dual.pred.sampled"))
        DualPredict.onCommitted("soon")
        quiet()
        assertEquals(1L, count("dual.pred.late"))
        assertEquals(0L, count("dual.pred.answered"), "a voided sample has its count: its late answers are not answered samples")
        assertEquals(0L, count("dual.pred.dropped"))
        assertEquals(0, cmpBackend.calls.count { it == "nextWords" }, "the comparison model is not asked about a voided sample")
    }

    @Test fun aSampleReplacedByAnotherTextIsCountedUnusedOnceAndItsLateAnswerIsNotCounted() {
        liveBackend.stepDelayMs = 150
        DualPredict.onRequest("first text", live, true)
        DualPredict.onRequest("second text", live, false)   // replaces it: unused
        quiet()
        assertEquals(1L, count("dual.pred.unused"))
        assertEquals(0L, count("dual.pred.answered"))
        assertEquals(0L, count("dual.pred.dropped"))
    }
}
