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
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** An option during which the keyboard crashed or hit an ANR is remembered and never tried again; the revert and the pause stay as they were. */
@RunWith(RobolectricTestRunner::class)
class AutoCrashBanTest {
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
    private fun field(name: String) = AutoSettings::class.java.getDeclaredField(name).also { it.isAccessible = true }
    private fun setLong(name: String, v: Long) = field(name).setLong(AutoSettings, v)
    private fun setInt(name: String, v: Int) = field(name).setInt(AutoSettings, v)
    private fun tourArm(): Int = field("tourArm").getInt(AutoSettings)
    private fun tourActive(): Boolean = field("tourActive").getBoolean(AutoSettings)
    @Suppress("UNCHECKED_CAST") private fun states() = field("states").get(AutoSettings) as Array<AutoRules.ChooserState>

    @Test fun aCrashDuringATournamentArmRemembersThatArm() {
        fieldStart(); type(150); AutoSettings.fieldStarted(ctx)
        assertTrue(tourActive())
        setInt("tourArm", 1)
        AutoSettings.onCrash(ctx)
        assertTrue(AutoSettings.bannedForTest(AutoSettings.C_ARM, AutoRules.ARMS[1].id))
        assertFalse(AutoSettings.bannedForTest(AutoSettings.C_ARM, AutoRules.ARMS[2].id))
        assertFalse(tourActive(), "the revert and the pause rule is unchanged: the tournament is dropped")
        assertTrue(AutoSettings.pausedNow())
    }

    @Test fun aCrashDuringTheStandardArmRemembersNothing() {
        fieldStart(); type(150); AutoSettings.fieldStarted(ctx)
        assertTrue(tourActive()); assertEquals(0, tourArm())
        AutoSettings.onCrash(ctx)
        assertEquals(0, AutoSettings.bannedCountForTest())
    }

    @Test fun aRememberedArmIsSkippedByTheNextTournamentAndNeverChosen() {
        fieldStart(); type(150); AutoSettings.fieldStarted(ctx)
        setInt("tourArm", 1)
        AutoSettings.onCrash(ctx)
        setLong("pausedUntil", -1L)
        val seen = HashSet<Int>()
        repeat(4) { // up to four tournaments, each measures only the arms that are not remembered
            type(10_001); fieldStart(); fieldStart()
            repeat(AutoRules.ARMS.size * AutoRules.ARM_ROUNDS + 2) { if (tourActive()) seen.add(tourArm()); type(300); ask(200); AutoSettings.fieldStarted(ctx) }
        }
        assertTrue(seen.isNotEmpty(), "a tournament ran")
        assertFalse(seen.contains(1), "the remembered arm was measured again: $seen")
        val st = states()[AutoSettings.C_ARM]
        assertNotEquals(AutoRules.ARMS[1].id, st.effective(AutoRules.ARMS[0].id), "the remembered arm was chosen")
    }

    @Test fun aChoiceThatWasPutBackAfterACrashIsRememberedAndNotChosenAgain() {
        setLong("totalWords", 1000L)
        states()[AutoSettings.C_WAIT] = AutoRules.ChooserState(phase = AutoRules.DECIDED, value = 100, sinceWords = 900L)
        AutoSettings.onCrash(ctx)
        assertTrue(AutoSettings.bannedForTest(AutoSettings.C_WAIT, 100))
        assertNotEquals(100, AutoSettings.valueFor(prefs, AutoSettings.K_WAIT), "put back at once")
        // a pool that would pick 100 again: nothing is decided, however often it looks
        setLong("pausedUntil", -1L)
        repeat(6) {
            repeat(1600) { k -> AutoSettings.onAsked(true, if (k % 4 == 0) 100f else 10f, 10f) }
            setLong("lastEvalWords", -1L); type(500); fieldStart()
            assertNotEquals(100, AutoSettings.valueFor(prefs, AutoSettings.K_WAIT), "the remembered wait was chosen again")
        }
    }

    @Test fun aDuelStateThatWentWithACrashIsNotProposedAgain() {
        setLong("totalWords", 1000L)
        val base = if (dev.vibeboard.shadow.LiveDecoder.DEFAULT_EAGER_SPLIT) 1 else 0
        val other = 1 - base
        states()[AutoSettings.C_SPLIT] = AutoRules.ChooserState(phase = AutoRules.DECIDED, value = other, sinceWords = 900L)   // a duel decided against the default 100 words ago
        AutoSettings.onCrash(ctx)
        assertTrue(AutoSettings.bannedForTest(AutoSettings.C_SPLIT, other))
    }

    @Test fun theRememberedOptionsSurviveARestartAndAnOlderListStillReads() {
        fieldStart(); type(150); AutoSettings.fieldStarted(ctx)
        setInt("tourArm", 2)
        AutoSettings.onCrash(ctx)
        val text = AutoSettings.encode()
        AutoSettings.coldStartForTest()
        AutoSettings.decode(text)
        assertTrue(AutoSettings.bannedForTest(AutoSettings.C_ARM, AutoRules.ARMS[2].id))
        // a list written before this change ends before the remembered options and reads as none
        val old = text.split(',').dropLast(2).joinToString(",")   // drops the count (1) and the one option
        AutoSettings.coldStartForTest()
        AutoSettings.decode(old)
        assertEquals(0, AutoSettings.bannedCountForTest())
        assertEquals(text.split(',')[4], AutoSettings.encode().split(',')[4], "the word clock still reads")
    }
}
