// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.Context
import dev.vibeboard.settings.DefaultGenerations
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The slider vb_llm_wait_ms (p3-modelwait, docs/engine-decoder.md section 144): range, default 80 (60 before generation 13), and the defaults generations that lets existing installs follow it. */
@RunWith(RobolectricTestRunner::class)
class ModelWaitSettingTest {
    @Test fun theKeyTheRangeAndTheDefault() {
        assertEquals("vb_llm_wait_ms", VbTypingSettings.PREF_LLM_WAIT_MS)
        assertEquals(80, VbTypingSettings.DEFAULT_LLM_WAIT_MS)
        assertEquals(60, VbTypingSettings.OLD2_LLM_WAIT_MS)
        assertEquals(40, VbTypingSettings.OLD_LLM_WAIT_MS)
        assertEquals(0, VbTypingSettings.LLM_WAIT_MS_MIN); assertEquals(150, VbTypingSettings.LLM_WAIT_MS_MAX); assertEquals(10, VbTypingSettings.LLM_WAIT_MS_STEP)
        for (v in listOf(VbTypingSettings.DEFAULT_LLM_WAIT_MS, VbTypingSettings.OLD2_LLM_WAIT_MS, VbTypingSettings.OLD_LLM_WAIT_MS))
            assertEquals(0, (v - VbTypingSettings.LLM_WAIT_MS_MIN) % VbTypingSettings.LLM_WAIT_MS_STEP, "$v is on the slider")
    }

    @Test fun readingTheSetting() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vb_wait", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs))                              // nothing stored: the default
        prefs.edit().putInt(VbTypingSettings.PREF_LLM_WAIT_MS, 0).commit()
        assertEquals(0, VbTypingSettings.llmWaitMs(prefs))                               // off, chosen on purpose
        prefs.edit().putInt(VbTypingSettings.PREF_LLM_WAIT_MS, 40).commit()
        assertEquals(40, VbTypingSettings.llmWaitMs(prefs))                              // the old budget, chosen on purpose, is kept
        prefs.edit().putInt(VbTypingSettings.PREF_LLM_WAIT_MS, 9999).commit()
        assertEquals(150, VbTypingSettings.llmWaitMs(prefs))
        prefs.edit().putInt(VbTypingSettings.PREF_LLM_WAIT_MS, -5).commit()
        assertEquals(0, VbTypingSettings.llmWaitMs(prefs))
        prefs.edit().clear().putString(VbTypingSettings.PREF_LLM_WAIT_MS, "80").commit()
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs), "a value of the wrong type is the default")
    }

    @Test fun theGenerationIsACorrectionSoExistingInstallsFollowTheNewDefault() {
        val rows = DefaultGenerations.GENERATIONS.flatMap { it.changes }.filter { it.key == VbTypingSettings.PREF_LLM_WAIT_MS }
        assertEquals(2, rows.size, "generation 8 (40 to 60) and generation 13 (60 to 80)")
        assertEquals(40, rows[0].old); assertEquals(60, rows[0].new); assertTrue(rows[0].correction)
        assertEquals(60, rows[1].old); assertEquals(80, rows[1].new); assertTrue(rows[1].correction)
        val before = DefaultGenerations.GENERATIONS.first { g -> g.changes.any { it.key == VbTypingSettings.PREF_LLM_WAIT_MS } }.id - 1
        // an install that never set it, made before generation 8: nothing is frozen, so it follows 80
        val upgrade = DefaultGenerations.plan(mapOf("vb_defaults_generation" to before), true, 0L, 100_000L)
        assertFalse(upgrade.writes.containsKey(VbTypingSettings.PREF_LLM_WAIT_MS))
        val old = DefaultGenerations.plan(mapOf("some_pref" to true), true, 0L, 100_000L)
        assertFalse(old.writes.containsKey(VbTypingSettings.PREF_LLM_WAIT_MS))
        // an install that chose 40 keeps it
        assertNull(DefaultGenerations.plan(mapOf(VbTypingSettings.PREF_LLM_WAIT_MS to 40), true, 0L, 100_000L).writes[VbTypingSettings.PREF_LLM_WAIT_MS])
        assertEquals(1, DefaultGenerations.changeCount(mapOf(VbTypingSettings.PREF_LLM_WAIT_MS to 40)), "the recommended defaults would change it")
        assertEquals(1, DefaultGenerations.changeCount(mapOf(VbTypingSettings.PREF_LLM_WAIT_MS to 60)), "60 chosen on purpose differs from the new default")
        assertEquals(0, DefaultGenerations.changeCount(mapOf(VbTypingSettings.PREF_LLM_WAIT_MS to 80)))
    }
}
