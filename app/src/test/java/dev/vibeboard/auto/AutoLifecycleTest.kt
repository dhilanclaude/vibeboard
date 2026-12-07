// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import dev.vibeboard.collect.Cpu
import dev.vibeboard.llm.LlmAuto
import dev.vibeboard.llm.LlmRuntime
import dev.vibeboard.llm.ThreadSetup
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

/** Lifecycle of the automatic settings: word count, crash adoption, switch off. */
@RunWith(RobolectricTestRunner::class)
class AutoLifecycleTest {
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

    /** in the app the probe is read on a background thread (VbCollect.background), so the first field start of a process finds none and returns */
    @Test fun theWordsTypedInTheFirstFieldOfAProcessAreCounted() {
        val pending = ArrayList<Runnable>()
        AutoSettings.probeRunner = { pending.add(it) }
        AutoSettings.fieldStarted(ctx)          // asks for the probe, finds none, returns
        typeWords(60)
        pending.forEach { it.run() }            // the reading arrives
        AutoSettings.fieldStarted(ctx)          // the second field: the 60 words were typed in this process
        assertEquals(60, words(), "words typed since the process started")
    }

    /** the crash check (VbCollect.scheduleLoad, 4 s after start) runs before any field start and saves a list into the settings file, so the old list is never adopted */
    @Test fun aCrashFlagBeforeTheFirstFieldDoesNotLoseTheOldList() {
        AutoSettings.fieldStarted(ctx); typeWords(500); AutoSettings.fieldStarted(ctx)
        val text = ctx.prefs().getString(AutoSettings.STATE_PREF, null)!!
        legacy().edit().putString(AutoSettings.STATE_PREF, text).commit(); ctx.prefs().edit().remove(AutoSettings.STATE_PREF).commit()
        AutoSettings.coldStartForTest(); Cpu.resetForTest()
        AutoSettings.probeRunner = { it.run() }
        AutoSettings.probeReader = { AutoSettings.Probe(0L, false, null) }
        AutoSettings.valueFor(ctx.prefs(), AutoSettings.K_SPLIT)   // readConfig at init
        AutoSettings.onCrash(ctx)                                    // the last process crashed
        AutoSettings.fieldStarted(ctx)
        assertEquals(500, words(), "the old list adopted at the first field")
    }

    private fun waitFor(ms: Long = 3000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(20) }
        return cond()
    }

    /** turning the switch off: "with it off every automatic value stops acting" (refresh) */
    @Test fun turningTheSwitchOffPutsTheStandardThreadArrangementBackInTheRunningEngine() {
        val prefs = ctx.prefs()
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val st = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        st[AutoSettings.C_ARM] = AutoRules.ChooserState(AutoRules.DECIDED, AutoRules.ARMS[1].id, 100, changes = 1)
        AutoSettings.refresh(prefs)
        assertEquals(AutoRules.ARMS[1].preset, LlmAuto.preset)
        AutoSettings.manualRemoved(ctx, prefs)   // applyEngine: control run, the decided arrangement reaches the engine
        val engine = LlmRuntime.get(ctx, prefs).engine
        val reached = waitFor { ThreadSetup.presetIndex(engine.threadSetup()) == AutoRules.ARMS[1].preset }
        assertEquals(true, reached, "control: the decided arrangement is in the engine")
        // the Automatic screen: switch off (Use the standard), as AutoSettingsScreen does
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit()
        AutoSettings.refresh(prefs)
        AutoSettings.fieldStarted(ctx)
        assertEquals(-1, LlmAuto.preset)
        val back = waitFor { ThreadSetup.presetIndex(engine.threadSetup()) == 0 }
        assertEquals(true, back, "the running engine still has preset " + ThreadSetup.presetIndex(engine.threadSetup()))
    }
}
