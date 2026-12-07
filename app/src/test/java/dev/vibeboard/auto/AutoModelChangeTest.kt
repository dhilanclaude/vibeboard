// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import dev.vibeboard.collect.Cpu
import dev.vibeboard.llm.LlmRuntime
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** what the automatic settings keep when the model is deleted and another one is imported. */
@RunWith(RobolectricTestRunner::class)
class AutoModelChangeTest {
    private lateinit var ctx: Context
    private var savedMarker = 0L

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.prefs().edit().clear().commit()
        savedMarker = marker
        Cpu.resetForTest()
        AutoSettings.coldStartForTest()
        AutoSettings.probeRunner = { it.run() }
        AutoSettings.probeReader = { AutoSettings.Probe(0L, true, null) }
    }

    @After fun tearDown() { marker = savedMarker;AutoSettings.resetForTest() }

    private var marker: Long
        get() = markerField().getLong(holder())
        set(v) { markerField().setLong(holder(), v) }
    private fun markerField() = LlmRuntime::class.java.getDeclaredField("modelMarker").also { it.isAccessible = true }
    private fun holder(): Any? = if (java.lang.reflect.Modifier.isStatic(markerField().modifiers)) null else LlmRuntime

    private var clock = 0L
    private fun field() { clock += 100_000; AutoSettings.probeClockMs = { clock }; AutoSettings.fieldStarted(ctx) }

    /** puts a decided wait value into the list, as a finished measurement would */
    private fun decideWait() {
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val arr = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        arr[AutoSettings.C_WAIT] = AutoRules.ChooserState(phase = AutoRules.DECIDED, value = 150)
    }

    @Test fun controlSwappingDirectlyToAnotherModelMeasuresAgain() {
        marker = 0x11111111L
        field()
        decideWait()
        assertNotNull(AutoSettings.valueFor(ctx.prefs(), AutoSettings.K_WAIT), "the decided value is in force for model A")
        marker = 0x22222222L
        field()
        assertNull(AutoSettings.valueFor(ctx.prefs(), AutoSettings.K_WAIT), "another model: measured again")
    }

    @Test fun deletingTheModelAndImportingAnotherOneMeasuresAgain() {
        marker = 0x11111111L
        field()
        decideWait()
        marker = 0L        // the model was deleted
        field()
        marker = 0x22222222L   // another one was imported
        field()
        assertNull(AutoSettings.valueFor(ctx.prefs(), AutoSettings.K_WAIT), "the wait measured on model A must not carry over to model B after a delete in between")
    }
}
