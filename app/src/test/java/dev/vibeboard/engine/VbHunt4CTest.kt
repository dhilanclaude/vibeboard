// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.MotionEvent
import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.PointerTracker
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bug hunt 4, area C: touch handling through real MotionEvents. Synthetic only. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbHunt4CTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val text get() = ShadowInputMethodService.text

    init { org.robolectric.Shadows.shadowOf(latinIME.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT, true); ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        latinIME.prefs().edit { clear() }
    }

    @AfterTest fun after() {
        ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
    }

    private var t = 300_000L
    private fun center(code: Int): Pair<Float, Float> { val k = ks.keyboard!!.getKey(code)!!; return Pair(k.x + k.width / 2f, k.y + k.height / 2f) }
    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun single(action: Int, x: Float, y: Float) {
        t += 20
        ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(t - 20, t, action, x, y, 0))
    }

    /** a multi-pointer event: ids and coordinates in index order, the acting pointer at [actionIndex] */
    private fun multi(action: Int, actionIndex: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) {
        t += 20
        val props = Array(ids.size) { MotionEvent.PointerProperties().also { p -> p.id = ids[it]; p.toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(ids.size) { MotionEvent.PointerCoords().also { c -> c.x = xs[it]; c.y = ys[it]; c.pressure = 1f; c.size = 1f } }
        val a = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(t - 20, t, a, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0))
    }

    @Test fun diagHelperWithId0OpensTheMenu() {
        val (ex, ey) = center('e'.code)
        multi(MotionEvent.ACTION_DOWN, 0, intArrayOf(0), floatArrayOf(ex), floatArrayOf(ey))
        idle(1500)
        assertTrue(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "id0 via multi: menu open")
    }

    @Test fun diagId1TapTypes() {
        val (ex, ey) = center('e'.code)
        multi(MotionEvent.ACTION_DOWN, 0, intArrayOf(1), floatArrayOf(ex), floatArrayOf(ey))
        multi(MotionEvent.ACTION_UP, 0, intArrayOf(1), floatArrayOf(ex), floatArrayOf(ey))
        assertEquals("e", text, "id1 tap")
    }

    @Test fun diagId1HoldShowsMenu() {
        val (ex, ey) = center('e'.code)
        multi(MotionEvent.ACTION_DOWN, 0, intArrayOf(1), floatArrayOf(ex), floatArrayOf(ey))
        idle(1500)
        assertTrue(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "id1 hold: menu open; text='$text'")
    }

    /** ACTION_CANCEL while a long-press menu is open and the finger rests on its first entry must type nothing */
    @Test fun cancelWhileAMenuIsOpenTypesNothing() {
        val (x, y) = center('e'.code)
        single(MotionEvent.ACTION_DOWN, x, y)
        idle(1500)
        assertTrue(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "the menu of e is open")
        single(MotionEvent.ACTION_CANCEL, x, y)
        idle(200)
        assertEquals("", text, "a canceled touch types nothing")
        assertFalse(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "the menu is closed")
    }

    /** a canceled touch, whichever finger the system lists first, must close a menu another finger opened (no stuck menu) */
    @Test fun cancelListedByAnIgnoredFingerStillClosesTheMenu() {
        val (ax, ay) = center('a'.code)
        val (ex, ey) = center('e'.code)
        val (bx, by) = center('b'.code)
        // finger id0 on a, finger id1 on e; id0 lifts, id1 stays on e and opens its menu
        multi(MotionEvent.ACTION_DOWN, 0, intArrayOf(1), floatArrayOf(ex), floatArrayOf(ey))
        idle(1500)
        assertTrue(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "the menu of e is open (finger id1)")
        // a new finger takes id0 (the menu is open: its down is ignored)
        multi(MotionEvent.ACTION_POINTER_DOWN, 0, intArrayOf(0, 1), floatArrayOf(bx, ex), floatArrayOf(by, ey))
        // the system cancels everything; pointer index 0 is the ignored finger
        multi(MotionEvent.ACTION_CANCEL, 0, intArrayOf(0, 1), floatArrayOf(bx, ex), floatArrayOf(by, ey))
        idle(200)
        assertFalse(ks.mainKeyboardView!!.isShowingPopupKeysPanel, "the menu is still open after ACTION_CANCEL")
    }
}
