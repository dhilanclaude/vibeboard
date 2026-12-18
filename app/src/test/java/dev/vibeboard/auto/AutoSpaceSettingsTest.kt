// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Forgiving space bar chosen by the keyboard, through AutoSettings: the framework's conventions. The decision shows under "Chosen by the keyboard"; a value the person set always wins; the master switch,
 * "erase collected data", a backup restore, a restart and a crash behave as for every other automatic setting.
 */
@RunWith(RobolectricTestRunner::class)
class AutoSpaceSettingsTest {
    private lateinit var ctx: Context
    private lateinit var prefs: android.content.SharedPreferences
    private val K = AutoSettings.K_FORGIVE

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        prefs = ctx.prefs()
        prefs.edit().clear().commit()
        AutoSettings.resetForTest()
        AutoSettings.refresh(prefs)
        AutoSpace.gate = { true }; AutoSpace.counter = { }
    }

    @After fun tearDown() { AutoSettings.resetForTest() }

    /** [taps] space taps of which [saved] were saved touches, as the touch path reports them while the chooser looks */
    private fun feed(taps: Int, saved: Int) {
        repeat(taps) { AutoSpace.keyDown(32, 0, 0, 138, it * 1000L) }
        repeat(saved) { AutoSpace.rescued(false, Long.MAX_VALUE / 2, Long.MAX_VALUE / 2 + 50) }
    }

    private fun look(words: Long) = AutoSettings.evaluateTypingForTest(prefs, words)
    private fun row() = AutoSettings.rows(prefs).first { it.key == K }

    /** evidence of a typist whose taps land past the edge: 2 % of space taps, two looks 500 words apart */
    private fun turnOn(at: Long = 0L): Long {
        look(at); assertTrue(AutoSpace.wanted)
        feed(600, 12); look(at + 600)
        feed(600, 12); look(at + 1200)
        return at + 1200
    }

    @Test fun itStartsOffAndAutomaticWithNothingDecided() {
        assertNull(AutoSettings.valueFor(prefs, K)); assertFalse(AutoSettings.spaceForgiveOn())
        val r = row(); assertEquals(0, r.state, "automatic"); assertEquals(0, r.value); assertEquals(AutoRules.LEARNING, r.phase)
        assertTrue(K in AutoSettings.KEYS)
        assertTrue(AutoSettings.chosenRows(prefs).none { it.key == K }, "at its default: not listed as chosen")
    }

    @Test fun evidenceOfATypistWhoLandsPastTheEdgeTurnsItOnAfterTwoLooks() {
        look(0)
        feed(600, 12); look(600)
        assertNull(AutoSettings.valueFor(prefs, K), "one look is not enough: the same proposal twice, 500 words apart")
        assertFalse(AutoSettings.spaceForgiveOn())
        feed(600, 12); look(1200)
        assertEquals(1, AutoSettings.valueFor(prefs, K)); assertTrue(AutoSettings.spaceForgiveOn())
        assertEquals(1, row().value); assertEquals(1, row().changes)
        val chosen = AutoSettings.chosenRows(prefs).first { it.key == K }
        assertEquals(1, chosen.value); assertTrue(chosen.evidence in 1500..2500, "about 2,000 saved touches per 100,000 space taps: ${chosen.evidence}")
        val e = AutoSettings.changes().last()
        assertEquals(listOf(12L, 0L, 1L, AutoRules.Reason.EVIDENCE.toLong(), 1200L), e.toList())
        assertTrue(AutoSettings.exportJson(prefs).contains("\"vb_space_forgiving\""), "the export's auto member lists the row")
    }

    @Test fun evidenceOfATypistWhoLandsOnTheBarNeverTurnsItOn() {
        look(0)
        var words = 0L
        repeat(40) { i -> feed(500, if (i % 4 == 3) 1 else 0); words += 500; look(words); assertFalse(AutoSettings.spaceForgiveOn(), "at $words words") }
        assertTrue(AutoSettings.valueFor(prefs, K) != 1)
        assertTrue(AutoSettings.chosenRows(prefs).none { it.key == K })
        assertTrue(AutoSettings.changes().none { it[0] == 12L })
    }

    @Test fun aValueThePersonSetAlwaysWins() {
        prefs.edit().putBoolean(K, false).commit()
        look(0)
        assertFalse(AutoSpace.wanted, "nothing is counted for a setting the person set")
        feed(1200, 30); look(600); look(1200); look(2400)
        assertEquals(0L, AutoSpace.progress()[0]); assertNull(AutoSettings.valueFor(prefs, K))
        assertEquals(1, row().state, "manual"); assertEquals(0, row().value)
        // switched on by the person: evidence of a typist who lands on the bar cannot take it away
        prefs.edit().putBoolean(K, true).commit()
        var words = 3000L
        repeat(30) { feed(500, 0); words += 500; look(words) }
        assertNull(AutoSettings.valueFor(prefs, K)); assertEquals(1, row().value, "the row shows the person's value in effect"); assertEquals(1, row().state)
        assertTrue(AutoSettings.chosenRows(prefs).none { it.key == K }, "a value the person set is not 'chosen by the keyboard'")
        // back to automatic gives it back to the keyboard
        assertTrue(AutoSettings.backToAutomatic(ctx, prefs, K)); assertFalse(prefs.contains(K)); assertEquals(0, row().state)
    }

    @Test fun anAutomaticValueIsNeverStoredAsTheSetting() {
        turnOn(); AutoSettings.save(prefs)
        assertFalse(prefs.contains(K), "the decision lives in the keyboard's own numbers, never in the preference")
        assertTrue(prefs.contains(AutoSpace.PREF))
    }

    @Test fun keepingItMakesItTheSettingOfThePerson() {
        turnOn()
        assertTrue(AutoSettings.keepOne(ctx, prefs, K)); assertTrue(prefs.getBoolean(K, false)); assertEquals(1, row().state)
    }

    @Test fun itGoesOffAgainOnlyWhenTheEvidenceDropsClearly() {
        var words = turnOn()
        assertEquals(1, AutoSettings.valueFor(prefs, K))
        // taps that land on the bar from now on: the window fades; the decision stays through the rest of 2,000 words and until the evidence is clearly low
        var offAt = -1L
        repeat(60) { feed(500, 0); words += 500; look(words); if (offAt < 0 && AutoSettings.valueFor(prefs, K) == 0) offAt = words }
        assertTrue(offAt > 1200 + AutoRules.COOLDOWN_WORDS, "not within the rest: $offAt")
        assertTrue(offAt > 0, "it went off again")
        assertFalse(AutoSettings.spaceForgiveOn()); assertTrue(AutoSettings.chosenRows(prefs).none { it.key == K })
        assertEquals(listOf(12L, 1L, 0L), AutoSettings.changes().last().toList().take(3))
    }

    @Test fun itStaysOnWhileTheEvidenceStaysHigh() {
        var words = turnOn()
        repeat(40) { feed(500, 5); words += 500; look(words); assertTrue(AutoSettings.spaceForgiveOn(), "at $words") }
    }

    @Test fun aCrashPutsItBackAndItIsNeverTriedAgain() {
        var words = turnOn()
        AutoSettings.onCrash(ctx)
        assertFalse(AutoSettings.spaceForgiveOn()); assertEquals(0, AutoSettings.valueFor(prefs, K))
        assertTrue(AutoSettings.bannedForTest(AutoSettings.C_FORGIVE, 1))
        repeat(20) { feed(600, 20); words += 600; look(words) }
        assertFalse(AutoSettings.spaceForgiveOn(), "the banned value is not chosen again however clear the evidence")
    }

    @Test fun theMasterSwitchOffStopsIt() {
        turnOn(); assertTrue(AutoSettings.spaceForgiveOn())
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit(); AutoSettings.refresh(prefs)
        assertNull(AutoSettings.valueFor(prefs, K)); assertFalse(AutoSettings.spaceForgiveOn())
        look(5000); assertFalse(AutoSpace.wanted, "nothing is counted while automatic is off")
        prefs.edit().putBoolean(AutoSettings.PREF_ON, true).commit(); AutoSettings.refresh(prefs)
        assertTrue(AutoSettings.spaceForgiveOn(), "what it chose acts again")
    }

    @Test fun theDecisionAndTheTallySurviveARestart() {
        turnOn()
        val before = AutoSpace.progress().toList()
        AutoSettings.save(prefs)
        AutoSettings.coldStartForTest(); AutoSpace.gate = { true }; AutoSpace.counter = { }
        assertEquals(0L, AutoSpace.progress()[0], "nothing in memory")
        assertEquals(1, AutoSettings.valueFor(prefs, K))
        assertEquals(before, AutoSpace.progress().toList())
    }

    @Test fun eraseCollectedDataForgetsIt() {
        turnOn()
        AutoSettings.forgetAll(ctx)
        assertNull(AutoSettings.valueFor(prefs, K)); assertFalse(AutoSettings.spaceForgiveOn()); assertFalse(prefs.contains(AutoSpace.PREF))
        assertEquals(0L, AutoSpace.progress()[0]); assertEquals(0, row().value)
    }

    @Test fun aRestoredBackupBringsItsOwnDecisionNotTheOldOne() {
        turnOn(); AutoSettings.save(prefs)
        val kept = prefs.getString(AutoSpace.PREF, null)!!
        prefs.edit().remove(AutoSpace.PREF).commit()
        AutoSettings.reloadAfterRestore(ctx)
        assertNull(AutoSettings.valueFor(prefs, K), "a backup without the list: back to the default")
        prefs.edit().putString(AutoSpace.PREF, kept).commit()
        AutoSettings.reloadAfterRestore(ctx)
        assertEquals(1, AutoSettings.valueFor(prefs, K))
    }

    @Test fun aCutOffListStartsAgainFromTheDefault() {
        turnOn(); AutoSettings.save(prefs)
        prefs.edit().putString(AutoSpace.PREF, prefs.getString(AutoSpace.PREF, "")!!.substringBeforeLast(',')).commit()
        AutoSettings.coldStartForTest(); AutoSpace.gate = { true }; AutoSpace.counter = { }
        assertNull(AutoSettings.valueFor(prefs, K)); assertEquals(0L, AutoSpace.progress()[0])
    }

    @Test fun nothingIsCountedWhenTheTouchGateIsClosed() {
        look(0)
        AutoSpace.gate = { false }
        feed(100, 5)
        assertEquals(0L, AutoSpace.progress()[0])
    }
}
