// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.startup

import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.startup.StartupJobs.Job
import dev.vibeboard.startup.StartupJobs.State
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.App
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.ShadowFacilitator2
import helium314.keyboard.latin.ShadowKeyboardSwitcher
import helium314.keyboard.latin.define.CrashReportExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Start-up never waits unbounded, a failing job is isolated, and the keyboard still starts (docs/engine-decoder.md section 112). */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class,
    helium314.keyboard.latin.ShadowHandler::class,
    ShadowFacilitator2::class,
])
class StartupJobsTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    @Test fun aFailingAndAStallingJobDoNotStopTheKeyboard() {
        val release = CountDownLatch(1)
        try {
            val t0 = System.nanoTime()
            val outcomes = App.startUp(app, waitMs = 1_000, extra = listOf(
                Job("failing") { throw IllegalStateException("a start-up job that fails") },
                Job("stalling") { release.await(60, TimeUnit.SECONDS) },
            )).associateBy { it.name }
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue(ms < dev.vibeboard.testing.LoadScale.bound(4_000L), "start-up took $ms ms with a stalling job")
            assertEquals(State.FAILED, outcomes.getValue("failing").state)
            assertEquals(State.LATE, outcomes.getValue("stalling").state)
            for (name in listOf("settings", "foldable", "toolbar", "pinned clips", "dynamic defaults"))
                assertEquals(State.DONE, outcomes.getValue(name).state, "$name: ${outcomes[name]}")
            // the keyboard service starts and its input logic exists
            val ime = Robolectric.setupService(LatinIME::class.java)
            assertNotNull(LatinIME::class.java.getDeclaredField("mInputLogic").apply { isAccessible = true }.get(ime))
        } finally { release.countDown() }
    }

    @Test fun aFailedStepDoesNotStopTheNextStepOrTheOtherJobs() {
        val second = AtomicBoolean(false); val other = AtomicBoolean(false)
        val outcomes = StartupJobs.runAndWait(listOf(
            Job("two steps", listOf("first" to Runnable { throw RuntimeException("first") }, "second" to Runnable { second.set(true) })),
            Job("other") { other.set(true) },
        ), waitMs = 5_000).associateBy { it.name }
        assertTrue(second.get() && other.get())
        assertEquals(State.FAILED, outcomes.getValue("two steps").state)
        assertEquals(listOf("first"), outcomes.getValue("two steps").failedSteps)
        assertEquals(State.DONE, outcomes.getValue("other").state)
        assertTrue(StartupJobs.isolated("throws") { throw OutOfMemoryError("simulated") } == false)
    }

    /** The handler without a previous handler (as in the unit tests' JVM) and with a previous handler that throws. */
    @Test fun theCrashHandlerNeverThrows() {
        CrashReportExceptionHandler(app).uncaughtException(Thread.currentThread(), RuntimeException("no previous handler"))
        val old = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> throw NullPointerException("the previous handler throws") }
            val h = CrashReportExceptionHandler(app)
            assertTrue(h.install())
            h.uncaughtException(Thread.currentThread(), RuntimeException("previous handler throws"))
        } finally { Thread.setDefaultUncaughtExceptionHandler(old) }
    }

    /** The exact path of the hang: a coroutine on Dispatchers.Default throws with this handler as the default one, and its
     *  job must still complete (before the fix the handler threw and the job stayed active for ever). */
    @Test fun aThrowingCoroutineStillCompletes() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        try {
            Thread.setDefaultUncaughtExceptionHandler(null)
            assertTrue(CrashReportExceptionHandler(app).install())
            val job = CoroutineScope(Dispatchers.Default).launch { throw IllegalStateException("a start-up job that fails") }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!job.isCompleted && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue(job.isCompleted, "the failed job never completed")
        } finally { Thread.setDefaultUncaughtExceptionHandler(old) }
    }
}
