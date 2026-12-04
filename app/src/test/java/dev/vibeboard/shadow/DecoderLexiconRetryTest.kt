// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.TimingLog
import dev.vibeboard.engine.decode.Lexicon
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A process whose first lexicon build found no extracted main dictionary retries while it has no lexicon: from [DecoderShadow.wanted] (asked on the typing
 * path), on the builder thread, never two at once, rate limited, and not any more once a lexicon exists. The clock is injected; the build itself is replaced by
 * a stand-in that does what [DecoderShadow]'s build does first (the read-only lookup of the file) and installs a small lexicon (no native dictionary here).
 */
@RunWith(RobolectricTestRunner::class)
class DecoderLexiconRetryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val locale = Locale.forLanguageTag("en-US")
    private val dir get() = File(DictionaryInfoUtils.getCacheDirectoryForLocale(locale, context)!!)
    private val lexicon = Lexicon.of("the" to 1000L, "and" to 900L)
    private val attempts = AtomicInteger(0)
    private var now = 1_000_000L
    private lateinit var log: TimingLog

    @BeforeTest fun setUp() {
        dev.vibeboard.collect.Keep.resetForTest()   // a class that ran before may have left the gate closed (a private field)
        DecoderShadow.awaitBuilderForTest()   // a build that an earlier class left in flight must not be the one that runs (or blocks, `building`) in this test
        DecoderShadow.reset(); DecoderShadow.resetRetryForTest(); DecoderShadow.inlineForTest = false
        DecoderShadow.enabled = true; DecoderShadow.liveCorrects = false
        dir.listFiles()?.forEach { it.delete() }
        log = TimingLog { 1L }; Timing.log = log; Timing.enabled = true
        DecoderShadow.setAppForTest(context)
        DecoderShadow.nowForTest = { now }
        DecoderShadow.buildForTest = { ctx ->
            attempts.incrementAndGet()
            if (DictionarySources.mainDictFile(ctx, locale) == null) Timing.record("decoder_lexicon_nodict", 0f, 1)
            else DecoderShadow.installLexiconForTest(lexicon)
        }
    }

    @AfterTest fun tearDown() {
        DecoderShadow.awaitBuilderForTest()
        DecoderShadow.nowForTest = null; DecoderShadow.resetRetryForTest(); DecoderShadow.setAppForTest(null); DecoderShadow.reset()
        Timing.log = null; dir.listFiles()?.forEach { it.delete() }
    }

    /** one typing-path trigger, then wait for the build it started (if any) */
    private fun trigger(): Boolean { val w = DecoderShadow.wanted(); DecoderShadow.awaitBuilderForTest(); return w }
    private fun retries() = log.stages["decoder_lexicon_retry"]?.count ?: 0L

    @Test fun noFileAtFirstThenFileAppearsAndALaterTriggerBuilds() {
        assertEquals(false, trigger())                       // attempt 1: nothing extracted yet
        assertEquals(1, attempts.get()); assertEquals(0, DecoderShadow.lexiconSize)
        assertEquals(1L, log.stages["decoder_lexicon_nodict"]!!.count)
        File(dir, "main.dict").writeBytes(byteArrayOf(1, 2, 3))
        now += 5_000; assertEquals(false, trigger())          // too early: nothing happens
        assertEquals(1, attempts.get())
        now += 10_000; assertEquals(true, trigger().let { DecoderShadow.wanted() })   // 15 s after attempt 1: builds
        assertEquals(2, attempts.get()); assertEquals(lexicon.size, DecoderShadow.lexiconSize)
        assertEquals(2L, retries())
        assertEquals(3L, File(dir, "main.dict").length(), "the retry must not write the dictionary file")
    }

    @Test fun retriesAreRateLimited() {
        trigger(); assertEquals(1, attempts.get())
        val start = now
        now = start + 14_999; trigger(); assertEquals(1, attempts.get())
        now = start + 15_000; trigger(); assertEquals(2, attempts.get())
        now = start + 29_999; trigger(); assertEquals(2, attempts.get())
        now = start + 30_000; trigger(); assertEquals(3, attempts.get())
        // after the first two minutes: once a minute
        now = start + 125_000; trigger(); assertEquals(4, attempts.get())
        now = start + 125_000 + 59_999; trigger(); assertEquals(4, attempts.get())
        now = start + 125_000 + 60_000; trigger(); assertEquals(5, attempts.get())
        assertEquals(5L, retries())
    }

    @Test fun noRetryOnceALexiconExists() {
        File(dir, "main.dict").writeBytes(byteArrayOf(1))
        assertEquals(true, trigger().let { DecoderShadow.wanted() })
        assertEquals(1, attempts.get())
        for (i in 1..20) { now += 90_000; trigger() }
        assertEquals(1, attempts.get(), "a lexicon exists: only the 3-minute identity check is left")
        dir.listFiles()?.forEach { it.delete() }              // the file disappears later: the lexicon stays
        now += 600_000; assertEquals(true, trigger()); assertEquals(1, attempts.get())
        assertEquals(lexicon.size, DecoderShadow.lexiconSize)
    }

    @Test fun nothingRunsOnTheCallingThreadAndNeverTwoAtOnce() {
        val inBuild = CountDownLatch(1); val release = CountDownLatch(1)
        DecoderShadow.buildForTest = { attempts.incrementAndGet(); inBuild.countDown(); release.await(60, TimeUnit.SECONDS) }
        val me = Thread.currentThread()
        assertEquals(false, DecoderShadow.wanted())           // returns while the build is still blocked: it did not run here
        assertTrue(inBuild.await(60, TimeUnit.SECONDS))
        assertNotEquals(me, DecoderShadow.buildThreadForTest)
        assertEquals("vb-lexicon", DecoderShadow.buildThreadForTest!!.name)
        now += 20_000; DecoderShadow.wanted(); DecoderShadow.wanted()   // due, but a build is still running
        assertEquals(1, attempts.get())
        release.countDown(); DecoderShadow.awaitBuilderForTest()
        now += 20_000; DecoderShadow.wanted(); DecoderShadow.awaitBuilderForTest()
        assertEquals(2, attempts.get())
    }

    @Test fun switchedOffMeansNoRetry() {
        DecoderShadow.enabled = false
        trigger(); now += 100_000; trigger()
        assertEquals(0, attempts.get())
    }
}
