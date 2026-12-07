// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.vibeboard.collect.Cpu
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * the one-time adoption of the list that rc15 and older kept in the credential-encrypted file. A keyboard process that starts before the first unlock (the PIN
 * screen after a reboot) cannot open that file (IllegalStateException); the adoption is marked as done before it is tried, so the process never tries again and the old list is lost
 * for good once the new file gets its own list.
 */
@RunWith(RobolectricTestRunner::class)
class AutoLegacyAdoptLockedTest {
    private lateinit var ctx: Context

    private class Locked(base: Context) : ContextWrapper(base) {
        var locked = true
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            if (locked) throw IllegalStateException("SharedPreferences in credential encrypted storage are not available until after user is unlocked")
            return super.getSharedPreferences(name, mode)
        }
    }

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

    private fun words(): Int = Regex("\"words\":(\\d+)").find(AutoSettings.exportJson(ctx.prefs()))!!.groupValues[1].toInt()

    @Test fun anAdoptionTriedBeforeTheFirstUnlockIsTriedAgainAfterIt() {
        AutoSettings.fieldStarted(ctx); repeat(500) { Cpu.word() }; AutoSettings.fieldStarted(ctx)
        val text = ctx.prefs().getString(AutoSettings.STATE_PREF, null)!!
        legacy().edit().putString(AutoSettings.STATE_PREF, text).commit(); ctx.prefs().edit().remove(AutoSettings.STATE_PREF).commit()
        AutoSettings.coldStartForTest(); Cpu.resetForTest()
        AutoSettings.probeRunner = { it.run() }
        AutoSettings.probeReader = { AutoSettings.Probe(0L, false, null) }
        val c = Locked(ctx)
        AutoSettings.fieldStarted(c)          // the PIN screen: the old file cannot be opened yet
        c.locked = false
        AutoSettings.fieldStarted(c)          // the first field after the unlock
        assertEquals(500, words(), "the old list is adopted at the first field after the unlock")
    }
}
