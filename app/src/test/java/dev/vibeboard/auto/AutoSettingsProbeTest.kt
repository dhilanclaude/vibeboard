// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/** The measurements the field start reads (CPU of the model threads, model installed, learned counts) come from a cache that is refreshed off the main thread, at most every 30 s. */
@RunWith(RobolectricTestRunner::class)
class AutoSettingsProbeTest {
    private var now = 1_000_000L
    private var reads = 0
    private val queued = ArrayList<Runnable>()

    @Before fun setUp() {
        AutoSettings.resetForTest()
        AutoSettings.probeClockMs = { now }
        AutoSettings.probeRunner = { queued.add(it) }
        AutoSettings.probeReader = { reads++; AutoSettings.Probe(reads * 100L, true, reads.toLong() to 1L) }
    }

    @After fun tearDown() {
        AutoSettings.probeClockMs = { System.nanoTime() / 1_000_000L }
        AutoSettings.probeRunner = { r -> dev.vibeboard.collect.VbCollect.background(r) }
        AutoSettings.resetForTest()
    }

    private fun drain() { val q = ArrayList(queued); queued.clear(); q.forEach { it.run() } }

    @Test fun theFirstCallOnlyAsksAndReadsNothingOnTheCallingThread() {
        val c = RuntimeEnvironment.getApplication()
        assertNull(AutoSettings.probeFor(c)); assertEquals(0, reads); assertEquals(1, queued.size)
        drain(); assertEquals(1, reads)
        assertEquals(100L, AutoSettings.probeFor(c)!!.cpuNs); assertEquals(0, queued.size)
    }

    @Test fun aFreshCacheIsReturnedUnchangedAndStaleOnesAreRefreshedOnce() {
        val c: Context = RuntimeEnvironment.getApplication()
        AutoSettings.probeFor(c); drain()
        val p = AutoSettings.probeFor(c); assertNotNull(p)
        now += 29_999; assertSame(p, AutoSettings.probeFor(c)); assertEquals(0, queued.size)
        now += 1; assertSame(p, AutoSettings.probeFor(c), "the old values are still served while the new reading is on its way")
        assertEquals(1, queued.size)
        assertSame(p, AutoSettings.probeFor(c)); assertEquals(1, queued.size, "one request per period")
        drain(); assertEquals(200L, AutoSettings.probeFor(c)!!.cpuNs); assertEquals(2L to 1L, AutoSettings.probeFor(c)!!.learned)
    }

    @Test fun aFailingReadingKeepsTheLastValues() {
        val c: Context = RuntimeEnvironment.getApplication()
        AutoSettings.probeFor(c); drain()
        AutoSettings.probeReader = { throw IllegalStateException() }
        now += 31_000; AutoSettings.probeFor(c); drain()
        assertEquals(100L, AutoSettings.probeFor(c)!!.cpuNs)
    }

    @Test fun fieldStartedDoesNotTouchTheSourcesItself() {
        val c: Context = RuntimeEnvironment.getApplication()
        AutoSettings.fieldStarted(c); assertEquals(0, reads); assertEquals(1, queued.size)
        drain(); AutoSettings.fieldStarted(c); assertEquals(1, reads)
    }
}
