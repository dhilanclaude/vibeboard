// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Real MotionEvents through MainKeyboardView and PointerTracker: checks raw coordinates, geometry and the frame of the offsets. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class CollectTouchTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val data get() = assertNotNull(VbCollect.data())
    private var t = 500_000L

    init {
        ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        data.clear()
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    private fun event(action: Int, x: Float, y: Float, time: Long, major: Float, minor: Float, orientation: Float, pressure: Float): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y; this.touchMajor = major; this.touchMinor = minor; this.orientation = orientation; this.pressure = pressure
        })
        return MotionEvent.obtain(time - 60, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    }

    /** Presses [code] with the finger landing [dxPx], [dyPx] from the visible key center; returns the touch point. */
    private fun press(code: Int, dxPx: Float = 0f, dyPx: Float = 0f, major: Float = 0f) {
        val key = ks.keyboard!!.getKey(code)!!
        val x = key.x + key.width / 2f + dxPx
        val y = key.y + key.height / 2f + dyPx
        t += 220
        ks.mainKeyboardView!!.onTouchEvent(event(MotionEvent.ACTION_DOWN, x, y, t, major, major * 0.8f, 0.3f, 0.45f))
        t += 60
        ks.mainKeyboardView!!.onTouchEvent(event(MotionEvent.ACTION_UP, x, y, t, major, major * 0.8f, 0.3f, 0.45f))
    }

    private fun today() = (System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())) / 86_400_000L

    private fun touchDelete(action: Int) {
        val key = ks.keyboard!!.getKey(KeyCode.DELETE)!!
        ks.mainKeyboardView!!.onTouchEvent(event(action, key.x + key.width / 2f, key.y + key.height / 2f, t, 0f, 0f, 0.3f, 0.45f))
    }

    @Test fun aBackspaceTapIsOneTapRecordAndDeletesAtTouchDown() {
        press('a'.code); press('b'.code)
        t += 220
        touchDelete(MotionEvent.ACTION_DOWN)
        assertEquals("a", ShadowInputMethodService.text) // deleted before the finger lifts
        t += 60
        touchDelete(MotionEvent.ACTION_UP)
        assertEquals("a", ShadowInputMethodService.text)
        VbCollect.keyboardHidden()
        assertEquals(1L, data.stats.counter(IsoWeek.of(today()), Counter.BACKSPACES))
    }

    @Test fun aHeldBackspaceIsNoTapRecordButCountsItsRepeats() {
        press('a'.code); press('b'.code); press('c'.code)
        t += 220
        touchDelete(MotionEvent.ACTION_DOWN)
        ShadowLooper.idleMainLooper(700, java.util.concurrent.TimeUnit.MILLISECONDS)
        t += 700
        touchDelete(MotionEvent.ACTION_UP)
        assertEquals("", ShadowInputMethodService.text)
        VbCollect.keyboardHidden()
        assertEquals(0L, data.stats.counter(IsoWeek.of(today()), Counter.BACKSPACES))
        assertTrue(data.stats.counter(IsoWeek.of(today()), Counter.KEY_REPEAT) >= 1L)
    }

    @Test fun rawFloatCoordinatesAreMeasuredFromTheCellCentreInUnitsOfThePitch() {
        val kb = ks.keyboard!!
        val pitchPx = kb.mMostCommonKeyWidth.toFloat()
        val off = 0.25f * pitchPx
        for (w in listOf("salad", "glass", "flask")) { for (c in w) press(c.code, dxPx = off, major = 0.5f * pitchPx); press(' '.code) }
        assertEquals("salad glass flask ", ShadowInputMethodService.text)
        VbCollect.keyboardHidden()
        val s = data.stats
        assertEquals(1, s.profiles.size)
        val p = s.profiles[0]
        assertTrue(abs(p.pitch - pitchPx) / pitchPx < 0.03, "pitch ${p.pitch} vs $pitchPx")
        assertEquals(kb.mOccupiedWidth, p.widthPx)
        val cells = s.cells.filter { Keys.isLetter(it.key.target) }
        assertEquals(15.0, cells.values.sumOf { it.n }) // 5 letters x 3 words, all final after the hide
        val dx = cells.values.sumOf { it.v[TouchCell.SDX] } / 15
        val dy = cells.values.sumOf { it.v[TouchCell.SDY] } / 15
        assertTrue(abs(dx - 0.25 * pitchPx / p.pitch) < 0.01, "mean dx $dx")
        // the visible key is the upper part of its cell (the vertical gap is below it): a touch on its center is half a gap above the cell center
        val expectedDy = -kb.mVerticalGap / 2.0 / p.pitch
        assertTrue(abs(dy - expectedDy) < 0.02, "mean dy $dy, expected $expectedDy")
        val f = kb.getKey('f'.code)!!.hitBox
        assertTrue(abs((f.top + f.bottom) / 2f - (kb.getKey('f'.code)!!.y + (kb.getKey('f'.code)!!.height + kb.mVerticalGap) / 2f)) <= 1f) // cell center = hit box center in an inner row
        // touch size is stored in units of P
        val major = s.hists.entries.filter { it.key.name == "major_p" }.sumOf { it.value[HistSpecs.MAJOR.bin(0.5 * pitchPx / p.pitch)] }
        assertEquals(15L, major)   // the 15 letters; the 3 space presses reported no size (zero bin)
        assertEquals(3L, s.hists.entries.filter { it.key.name == "major_p" }.sumOf { it.value[0] })
        assertEquals(18L, s.hists.entries.filter { it.key.name == "pressure" }.sumOf { it.value[HistSpecs.PRESSURE.bin(0.45)] })
        assertEquals(18L, s.hists.entries.filter { it.key.name == "orientation_rad" }.sumOf { it.value.sum() })
    }

    @Test fun tapsAreSidedByHalfOfTheKeyboardWidthAndSpaceIsASpecialKey() {
        val kb = ks.keyboard!!
        press('a'.code); press('l'.code); press(' '.code)
        VbCollect.keyboardHidden()
        val h = data.stats.hists.keys.filter { it.name == "duration_ms" }.map { it.side }.toSet()
        assertTrue(0 in h && 1 in h, "left and right taps: $h")
        assertEquals(1, data.stats.cells.keys.count { it.target == Keys.SPACE && it.tier == Tier.PLAIN })
        assertTrue(kb.getKey('a'.code)!!.x < kb.mOccupiedWidth / 2)
    }

    @Test fun theProfileCarriesTheSignatureAndTheKeyTableOfTheRealKeyboard() {
        val kb = ks.keyboard!!
        press('a'.code); press(' '.code)
        VbCollect.keyboardHidden()
        val s = data.stats
        val p = s.profiles.single()
        val table = assertNotNull(s.keyTables[0])
        assertEquals(16, p.signature.length)
        assertEquals(p.signature, GeometrySignature.of(table))
        val a = table.first { it.code == 'a'.code }; val key = kb.getKey('a'.code)!!
        assertEquals(key.x + key.width / 2f, a.cx); assertEquals(key.y + (key.height + kb.mVerticalGap) / 2f, a.cy)
        assertEquals((key.width + key.horizontalGap).toFloat(), a.width); assertEquals((key.height + kb.mVerticalGap).toFloat(), a.height)
        assertTrue(table.any { it.code == ' '.code })
        if (kb.getKey('5'.code) != null) assertTrue(table.any { it.code == '5'.code }, "the number row is in the table")
    }
}
