// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import dev.vibeboard.collect.Cpu
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Tournament rest and position: the automatic settings core. */
@RunWith(RobolectricTestRunner::class)
class AutoTournamentRestTest {
    private lateinit var ctx: Context
    private lateinit var prefs: android.content.SharedPreferences
    private val queued = ArrayList<Runnable>()

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        prefs = ctx.prefs()
        prefs.edit().clear().commit()
        AutoSettings.resetForTest()
        AutoSettings.refresh(prefs)
        AutoSettings.probeClockMs = { 1_000_000L }
        AutoSettings.probeRunner = { queued.add(it) }
        AutoSettings.probeReader = { AutoSettings.Probe(1L, true, null) }
    }

    @After fun tearDown() {
        AutoSettings.probeClockMs = { System.nanoTime() / 1_000_000L }
        AutoSettings.probeRunner = { r -> dev.vibeboard.collect.VbCollect.background(r) }
        AutoSettings.resetForTest()
    }

    private fun drain() { val q = ArrayList(queued); queued.clear(); q.forEach { it.run() } }
    private fun fieldStart() { AutoSettings.fieldStarted(ctx); drain(); AutoSettings.fieldStarted(ctx) }
    private fun type(n: Int) { repeat(n) { Cpu.word() } }
    private fun ask(n: Int) { repeat(n) { AutoSettings.onAsked(true, 20f, 10f) } }
    private fun tourActive(): Boolean { val f = AutoSettings::class.java.getDeclaredField("tourActive"); f.isAccessible = true; return f.getBoolean(AutoSettings) }
    private fun armState(): AutoRules.ChooserState {
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") return (f.get(AutoSettings) as Array<AutoRules.ChooserState>)[AutoSettings.C_ARM]
    }

    /** runs a whole tournament, [askedPerSlot] asked decisions in each 300-word slot; returns after the last slot */
    private fun runTournament(askedPerSlot: Int) {
        fieldStart()
        type(150); AutoSettings.fieldStarted(ctx)
        assertTrue(tourActive(), "the tournament starts after 150 words")
        repeat(AutoRules.ARMS.size * AutoRules.ARM_ROUNDS) { type(300); ask(askedPerSlot); AutoSettings.fieldStarted(ctx) }
    }

    @Test fun controlAFullTournamentDecidesAndStops() {
        runTournament(200)
        assertFalse(tourActive(), "finished")
        assertEquals(AutoRules.DECIDED, armState().phase, "identical arms: keep the standard is a decision")
        type(10); AutoSettings.fieldStarted(ctx)
        assertFalse(tourActive(), "no new tournament right after")
    }

    /** the model is asked about fewer than 200 of the 300 words of a slot (400 per arm needed): proposeArm gives null, the state does not move, and the next field start begins another tournament at once */
    @Test fun aTournamentWithTooFewAskedDecisionsDoesNotRunAgainAtOnce() {
        runTournament(100)
        assertFalse(tourActive(), "finished")
        type(10); AutoSettings.fieldStarted(ctx)
        assertFalse(tourActive(), "a new tournament must not start the moment the last one ended without a decision")
    }

    @Test fun afterTheTournamentTheRoundAndArmAreBackAtZero() {
        runTournament(200)
        assertFalse(tourActive())
        assertEquals(0 to AutoRules.ARM_ROUNDS * AutoRules.ARMS.size, AutoSettings.tourPosition(), "an idle tournament shows position 0")
    }
}
