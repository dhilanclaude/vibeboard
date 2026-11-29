// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.startup

import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.App
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The start-up hang seen in 4 of 35 unit-test runs: a start-up job of App.onCreate threw, the uncaught-exception handler
 * threw in its turn (it had no previous handler to call), the job never completed and `runBlocking { joinAll() }` waited
 * forever. Here a real start-up job throws: the stored version code has the wrong type, so the version upgrade's
 * getInt fails. Before the fix this test hung until the watchdog interrupted it.
 */
@RunWith(RobolectricTestRunner::class)
class StartupHangTest {
    @Test fun aStartUpJobThatThrowsDoesNotHangTheStart() {
        val app = ApplicationProvider.getApplicationContext<App>()
        app.prefs().edit { putString(Settings.PREF_VERSION_CODE, "not a number") }
        val testThread = Thread.currentThread()
        var interrupted = false
        val watchdog = Thread { try { Thread.sleep(20_000); interrupted = true; testThread.interrupt() } catch (_: InterruptedException) {} }
        watchdog.isDaemon = true
        watchdog.start()
        val t0 = System.nanoTime()
        try { app.onCreate() } catch (e: Throwable) { if (!interrupted) throw e }
        val ms = (System.nanoTime() - t0) / 1_000_000
        watchdog.interrupt(); Thread.interrupted()
        assertTrue(!interrupted && ms < 15_000, "App.onCreate returned after $ms ms (interrupted by the watchdog: $interrupted)")
    }
}
