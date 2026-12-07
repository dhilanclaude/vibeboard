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
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * "Let the keyboard choose" kept its list in the credential-encrypted preferences file while every reader (the switch, the manual check, the automatic values, the export) used the
 * device-protected one, the file of all other settings. A new process read the empty device-protected file first and started from zero; the next save overwrote the old list. Nothing the
 * keyboard counted survived a restart of its process. These tests start a "new process" the way the keyboard does (a reader asks for an automatic value before the first field) and
 * check the list is the one in the settings file, that the switch and the manual check read that file, and that a list saved by the old code is adopted once.
 */
@RunWith(RobolectricTestRunner::class)
class AutoSettingsStorageTest {
    private lateinit var ctx: Context

    private fun legacy() = ctx.getSharedPreferences(ctx.packageName + "_preferences", Context.MODE_PRIVATE)

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        legacy().edit().clear().commit(); ctx.prefs().edit().clear().commit()
        Cpu.resetForTest()
        AutoSettings.coldStartForTest()
        AutoSettings.probeRunner = { it.run() }
        AutoSettings.probeReader = { AutoSettings.Probe(0L, false, null) }
    }

    @After fun tearDown() {
        AutoSettings.probeClockMs = { System.nanoTime() / 1_000_000L }
        AutoSettings.probeRunner = { r -> dev.vibeboard.collect.VbCollect.background(r) }
        AutoSettings.resetForTest()
        legacy().edit().clear().commit(); ctx.prefs().edit().clear().commit()
    }

    private fun typeWords(n: Int) { repeat(n) { Cpu.word() } }
    private fun words(): Int = Regex("\"words\":(\\d+)").find(AutoSettings.exportJson(ctx.prefs()))!!.groupValues[1].toInt()

    /** the first thing a new keyboard process does: a reader of an automatic setting asks for its value with the settings file */
    private fun newProcess() {
        AutoSettings.coldStartForTest(); Cpu.resetForTest()
        AutoSettings.probeRunner = { it.run() }
        AutoSettings.probeReader = { AutoSettings.Probe(0L, false, null) }
        AutoSettings.valueFor(ctx.prefs(), AutoSettings.K_SPLIT)
    }

    @Test fun theCountsSurviveARestartOfTheKeyboardProcess() {
        AutoSettings.fieldStarted(ctx)
        typeWords(60); AutoSettings.fieldStarted(ctx)
        assertEquals(60, words())
        assertNotNull(ctx.prefs().getString(AutoSettings.STATE_PREF, null), "the list is in the settings file")
        newProcess()
        assertEquals(60, words(), "the new process reads the list the last one saved")
        AutoSettings.fieldStarted(ctx); typeWords(30); AutoSettings.fieldStarted(ctx)
        assertEquals(90, words())
        newProcess()
        assertEquals(90, words())
    }

    @Test fun theSwitchIsReadFromTheSettingsFile() {
        ctx.prefs().edit().putBoolean(AutoSettings.PREF_ON, false).commit()
        AutoSettings.fieldStarted(ctx)
        assertFalse(AutoSettings.on, "turned off in the settings: the field start follows")
    }

    @Test fun aValueTheyChoseIsNotComparedAtTheFieldStart() {
        ctx.prefs().edit().putBoolean(AutoSettings.K_SPLIT, true).commit()
        AutoSettings.fieldStarted(ctx); typeWords(80); AutoSettings.fieldStarted(ctx)
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_SPLIT), "a stored value is theirs: nothing is compared for it")
    }

    @Test fun aListSavedByTheOldCodeIsAdoptedOnceAndNotBroughtBackAfterAnErase() {
        AutoSettings.fieldStarted(ctx); typeWords(500); AutoSettings.fieldStarted(ctx)
        val text = ctx.prefs().getString(AutoSettings.STATE_PREF, null)!!
        // the layout of the old code: the list in the other file, nothing in the settings file
        legacy().edit().putString(AutoSettings.STATE_PREF, text).commit(); ctx.prefs().edit().remove(AutoSettings.STATE_PREF).commit()
        newProcess()
        assertEquals(0, words(), "a reader came first and found nothing")
        AutoSettings.fieldStarted(ctx)
        assertEquals(500, words(), "the old list is adopted at the first field")
        assertNull(legacy().getString(AutoSettings.STATE_PREF, null), "and it no longer lives in the old place")
        assertNotNull(ctx.prefs().getString(AutoSettings.STATE_PREF, null))
        // an erase must not bring an old copy back
        legacy().edit().putString(AutoSettings.STATE_PREF, text).commit()
        AutoSettings.forgetAll(ctx)
        assertNull(legacy().getString(AutoSettings.STATE_PREF, null))
        newProcess(); AutoSettings.fieldStarted(ctx)
        assertEquals(0, words())
    }
}
