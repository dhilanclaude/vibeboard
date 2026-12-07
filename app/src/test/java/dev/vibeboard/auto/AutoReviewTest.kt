// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import helium314.keyboard.latin.utils.prefs
import android.content.Context
import dev.vibeboard.llm.LlmAuto
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fixes of the independent review of "Let the keyboard choose": a restart in the middle of a thread tournament, "Erase collected data", a restored backup, an unreadable stored list,
 * "Keep what it chose" while a tournament runs, and the value shown with the switch off. The setting's own preference file is used (the one the field start and the screens read).
 */
@RunWith(RobolectricTestRunner::class)
class AutoReviewTest {
    private lateinit var ctx: Context
    private lateinit var prefs: android.content.SharedPreferences
    private val queued = ArrayList<Runnable>()

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        prefs = ctx.prefs()   // the settings file the keyboard reads (device-protected storage)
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

    private fun decideWait(value: Int) {
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val st = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        st[AutoSettings.C_WAIT] = AutoRules.ChooserState(AutoRules.DECIDED, value, 100, changes = 1)
    }

    private fun setTournament(arm: Int) {
        val a = AutoSettings::class.java.getDeclaredField("tourActive"); a.isAccessible = true; a.setBoolean(AutoSettings, true)
        val b = AutoSettings::class.java.getDeclaredField("tourArm"); b.isAccessible = true; b.setInt(AutoSettings, arm)
    }

    @Test fun aTournamentThatSurvivesARestartPutsItsArmInEffectAtTheNextField() {
        // the stored list says: arm 1 (the fast cores) is being measured; a new process starts with the standard arrangement in effect
        setTournament(1)
        assertEquals(-1, LlmAuto.preset)
        AutoSettings.fieldStarted(ctx); drain()
        AutoSettings.fieldStarted(ctx)
        assertEquals(AutoRules.ARMS[1].preset, LlmAuto.preset, "the arm whose numbers are collected is the arm in effect")
        assertEquals(if (AutoRules.ARMS[1].wait) 1 else 0, LlmAuto.wait)
    }

    @Test fun eraseCollectedDataForgetsEveryDecisionAndTheStoredList() {
        decideWait(100)
        AutoSettings.onAsked(true, 20f, 10f)
        AutoSettings.save(prefs)
        assertNotNull(prefs.getString(AutoSettings.STATE_PREF, null))
        prefs.edit().putBoolean(AutoSettings.K_SPELL, true).commit()   // a value of the person's own stays
        AutoSettings.forgetAll(ctx)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT), "the decided wait is gone")
        assertNull(prefs.getString(AutoSettings.STATE_PREF, null), "the stored list is gone")
        assertEquals(0, AutoSettings.progress().first, "the window of asked decisions starts again")
        assertTrue(prefs.getBoolean(AutoSettings.K_SPELL, false), "a manual value is never touched")
        assertTrue(AutoSettings.changes().isEmpty())
    }

    @Test fun aRestoredBackupReplacesTheStateInMemoryAndIsNotOverwrittenByTheNextSave() {
        decideWait(100); AutoSettings.save(prefs)
        val withDecision = prefs.getString(AutoSettings.STATE_PREF, null)!!
        // another state in memory (nothing decided), then the backup's list is put into the preferences as a restore does
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
        prefs.edit().putString(AutoSettings.STATE_PREF, withDecision).commit()
        AutoSettings.reloadAfterRestore(ctx)
        assertEquals(100, AutoSettings.valueFor(prefs, AutoSettings.K_WAIT), "the restored decision acts")
        AutoSettings.save(prefs)
        assertEquals(withDecision, prefs.getString(AutoSettings.STATE_PREF, null), "the save writes what was restored")
    }

    @Test fun aRestoredBackupWithoutAStateForgetsTheOldDecisions() {
        decideWait(100); AutoSettings.save(prefs)
        prefs.edit().remove(AutoSettings.STATE_PREF).commit()
        AutoSettings.reloadAfterRestore(ctx)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
    }

    @Test fun aListCutOffInTheMiddleStartsAgainFromTheDefaultsNotFromHalfOfIt() {
        decideWait(100); AutoSettings.save(prefs)
        val cut = prefs.getString(AutoSettings.STATE_PREF, null)!!.split(',').take(20).joinToString(",")   // the first chooser is read, then the list ends
        prefs.edit().putString(AutoSettings.STATE_PREF, cut).commit()
        AutoSettings.reloadAfterRestore(ctx)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT), "nothing of a broken list acts")
    }

    @Test fun keepWhatItChoseNeverStoresTheArmOfARunningTournament() {
        setTournament(1)
        LlmAuto.preset = 2; LlmAuto.wait = 1   // the arm being tried
        AutoSettings.keepChosenAsManual(ctx, prefs)
        assertFalse(prefs.contains(AutoSettings.K_PRESET)); assertFalse(prefs.contains(AutoSettings.K_SPIN))
    }

    @Test fun withTheSwitchOffTheRowsShowTheDefaultsInEffectNotWhatWasChosen() {
        decideWait(100)
        assertEquals(100, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_WAIT }.value)
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit(); AutoSettings.refresh(prefs)
        val r = AutoSettings.rows(prefs).first { it.key == AutoSettings.K_WAIT }
        assertEquals(2, r.state); assertEquals(80, r.value, "nothing the keyboard chose acts with the switch off")
    }

    @Test fun theRowsShowTheArmInEffectWhileATournamentRuns() {
        setTournament(1)
        LlmAuto.preset = 2; LlmAuto.wait = 1
        assertEquals(2, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_PRESET }.value)
        LlmAuto.preset = -1; LlmAuto.wait = -1
        assertEquals(0, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_PRESET }.value, "the standard one when nothing is applied")
    }

    @Test fun aStoredSwitchOffStopsAutomaticValuesBeforeTheFirstFieldOfAProcess() {
        decideWait(100); AutoSettings.save(prefs)
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit()
        AutoSettings.on = true   // a new process: the in-memory flag still has its default
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
    }
}
