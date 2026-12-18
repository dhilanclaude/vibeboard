// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.edit
import dev.vibeboard.collect.TapLedger
import dev.vibeboard.typing.SpaceForgive
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Forgiving space bar (vb_space_forgiving): real touch events through MainKeyboardView and PointerTracker. With the space bar swipes off (the case where the space bar is an
 * ordinary key) a finger that goes down on the space bar and rolls out of the keyboard types nothing today; with the setting on it types the space unless it went farther
 * than 1.5 key heights. The strip under the keyboard (B) is tested through a window-like parent view that holds the input view and has room below it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowInputMethodService::class,
    ShadowLooper::class,
])
class VbSpaceForgiveTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val text get() = ShadowInputMethodService.text
    private val inputRoot: View
    private val counts = LinkedHashMap<String, Int>()

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
        inputRoot = ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        latinIME.prefs().edit {
            clear()
            putString(Settings.PREF_SPACE_HORIZONTAL_SWIPE, "NONE")
            putString(Settings.PREF_SPACE_VERTICAL_SWIPE, "NONE")
        }
        counts.clear()
        SpaceForgive.countHook = { n -> counts[n] = (counts[n] ?: 0) + 1 }
        TapLedger.resetForTest()
        TapLedger.sink = { n -> counts[n] = (counts[n] ?: 0) + 1 }
        TapLedger.allowed = { true }
        type("hello world")
        assertEquals("hello world", text)
        counts.clear()
    }

    @AfterTest fun releasePointers() {
        ks.mainKeyboardView?.onTouchEvent(MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        SpaceForgive.countHook = null
        TapLedger.resetForTest()
    }

    private var t = 100_000L
    private var downTime = 0L

    private fun setOn(on: Boolean) = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_SPACE_FORGIVING, on) }
    private fun c(name: String) = counts[name] ?: 0

    private val keyboard get() = ks.keyboard!!
    private val space: Key get() = keyboard.getKey(' '.code)!!
    private val keyHeight get() = keyboard.mMostCommonKeyHeight.toFloat()

    private fun send(action: Int, x: Float, y: Float) {
        t += 120
        if (action == MotionEvent.ACTION_DOWN) downTime = t
        ks.mainKeyboardView!!.onTouchEvent(MotionEvent.obtain(downTime, t, action, x, y, 0))
    }

    private fun type(s: String) = s.forEach { ch ->
        val key = keyboard.getKey(ch.code)!!
        send(MotionEvent.ACTION_DOWN, key.x + key.width / 2f, key.y + key.height / 2f)
        send(MotionEvent.ACTION_UP, key.x + key.width / 2f, key.y + key.height / 2f)
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    /** a touch that goes down at the center of [key] (shifted by [downDx], [downDy]), moves through [path] (offsets from the key's center) and lifts at its end */
    private fun gesture(key: Key, path: List<Pair<Float, Float>>, downDx: Float = 0f, downDy: Float = 0f) {
        val cx = key.x + key.width / 2f
        val cy = key.y + key.height / 2f
        send(MotionEvent.ACTION_DOWN, cx + downDx, cy + downDy)
        for ((dx, dy) in path) send(MotionEvent.ACTION_MOVE, cx + dx, cy + dy)
        val last = path.lastOrNull() ?: (downDx to downDy)
        send(MotionEvent.ACTION_UP, cx + last.first, cy + last.second)
        idle(50)
    }

    /** the vertical offset from the center of [key] to a point [below] px under the keyboard's bottom edge */
    private fun belowBottom(key: Key, below: Float) = keyboard.mOccupiedHeight - (key.y + key.height / 2f) + below

    /** from the center of the space bar out through its bottom edge to [below] px under the keyboard, in steps */
    private fun rollOut(below: Float): List<Pair<Float, Float>> {
        val end = belowBottom(space, below)
        return (1..6).map { 0f to end * it / 6f }
    }

    @Test fun `the setting is off by default`() {
        assertEquals(false, VbTypingSettings.DEFAULT_SPACE_FORGIVING)
        assertEquals(false, Settings.getValues().mVbTyping.spaceForgiving)
    }

    @Test fun `on, a finger that rolls off the bottom of the keyboard still types the space`() {
        setOn(true)
        assertEquals(true, Settings.getValues().mVbTyping.spaceForgiving)
        gesture(space, rollOut(keyHeight * 0.3f))
        assertEquals("hello world ", text)
        assertEquals(1, c("spaceforgive.kept"))
        assertEquals(1, c("ledger.out.char"), counts.toString())
        assertEquals(0, c("ledger.none.no_key"), counts.toString())
        assertEquals(0, c("spaceforgive.error"))
    }

    @Test fun `off (the default), the same touch types nothing`() {
        gesture(space, rollOut(keyHeight * 0.3f))
        assertEquals("hello world", text)
        assertEquals(0, c("spaceforgive.kept"))
        assertEquals(1, c("ledger.none.no_key"), counts.toString())
    }

    @Test fun `on, a finger that goes farther than one and a half key heights types nothing`() {
        setOn(true)
        gesture(space, rollOut(keyHeight * 1.6f))
        assertEquals("hello world", text)
        assertEquals(0, c("spaceforgive.kept"))
        assertEquals(1, c("ledger.none.no_key"), counts.toString())
    }

    @Test fun `on, a finger that went beyond the limit and then jumps back within it stays dropped`() {
        setOn(true)
        val far = rollOut(keyHeight * 1.6f)
        gesture(space, far + listOf(rollOut(keyHeight * 0.3f).last()))
        assertEquals("hello world", text)
        assertEquals(0, c("spaceforgive.kept"))
    }

    @Test fun `on, a plain tap types one space`() {
        setOn(true)
        gesture(space, emptyList())
        assertEquals("hello world ", text)
        assertEquals(0, c("spaceforgive.kept"))
    }

    @Test fun `on, a tap with a small slide inside the key types one space`() {
        setOn(true)
        gesture(space, listOf(6f to 0f, 14f to 2f, 20f to 3f))
        assertEquals("hello world ", text)
        assertEquals(0, c("spaceforgive.kept"), "the finger never left the key")
    }

    private fun letterOut() {
        val q = keyboard.getKey('q'.code)!!
        gesture(q, (1..6).map { 0f to (belowBottom(q, keyHeight * 0.3f) * it / 6f) })
    }

    @Test fun `off, a touch that began on a letter and moved out of the keyboard types nothing`() {
        letterOut()
        assertEquals("hello world", text)
    }

    @Test fun `on, a touch that began on a letter and moved out of the keyboard is as it was`() {
        setOn(true)
        letterOut()
        assertEquals("hello world", text, "a touch from a letter is not changed by the setting")
        assertEquals(0, c("spaceforgive.kept"))
    }

    private fun slideToComma() {
        val comma = keyboard.getKey(','.code) ?: return
        gesture(space, listOf((comma.x - space.x).toFloat() to 0f))
    }

    @Test fun `off, a touch that slides from the space bar onto another key types nothing`() {
        slideToComma()
        assertEquals("hello world", text)
    }

    @Test fun `on, a touch that slides from the space bar onto another key is as it was`() {
        setOn(true)
        slideToComma()
        assertEquals("hello world", text)
        assertEquals(0, c("spaceforgive.kept"))
    }

    // ---- B: the strip under the keyboard ------------------------------------------------------------------------------------------------------------------------------------

    /** the input view in a parent with the listener of the window's decor view and [strip] px of room below it, attached to an activity so that it is shown and has a position */
    private fun windowWith(strip: Int): FrameLayout {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        (inputRoot.parent as? android.view.ViewGroup)?.removeView(inputRoot)
        val kb = ks.keyboard!!
        val decor = FrameLayout(activity)
        decor.addView(inputRoot, FrameLayout.LayoutParams(kb.mOccupiedWidth, FrameLayout.LayoutParams.WRAP_CONTENT))
        activity.setContentView(decor, FrameLayout.LayoutParams(kb.mOccupiedWidth, kb.mOccupiedHeight + 600 + strip))
        decor.measure(View.MeasureSpec.makeMeasureSpec(kb.mOccupiedWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(kb.mOccupiedHeight + 600 + strip, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, kb.mOccupiedWidth, kb.mOccupiedHeight + 600 + strip)
        decor.setOnTouchListener(SpaceForgive.StripForwarder({ ks.mainKeyboardView }, { Settings.getValues().mVbTyping.spaceForgiving }))
        return decor
    }

    private fun dispatch(decor: View, action: Int, x: Float, y: Float): Boolean {
        t += 120
        if (action == MotionEvent.ACTION_DOWN) downTime = t
        val me = MotionEvent.obtain(downTime, t, action, x, y, 0)
        val r = decor.dispatchTouchEvent(me)
        me.recycle()
        return r
    }

    @Test fun `a strip touch is forwarded as a touch on the bottom edge and types the space`() {
        val decor = windowWith(120)
        val kv = ks.mainKeyboardView!!
        val loc = IntArray(2); kv.getLocationOnScreen(loc)
        val dl = IntArray(2); decor.getLocationOnScreen(dl)
        assertTrue(kv.height > 0 && kv.isShown, "the keyboard view has a size and is shown: ${kv.height} ${kv.isShown}")
        val spaceX = loc[0] - dl[0] + space.x + space.width / 2f
        val belowY = loc[1] - dl[1] + kv.height + keyHeight * 0.3f
        // off: nobody takes the touch
        assertEquals(false, dispatch(decor, MotionEvent.ACTION_DOWN, spaceX, belowY))
        dispatch(decor, MotionEvent.ACTION_UP, spaceX, belowY)
        idle(50)
        assertEquals("hello world", text)
        // on: the touch is forwarded, the lift types the space
        setOn(true)
        assertEquals(true, dispatch(decor, MotionEvent.ACTION_DOWN, spaceX, belowY))
        assertEquals(true, dispatch(decor, MotionEvent.ACTION_MOVE, spaceX + 3, belowY + 2))
        assertEquals(true, dispatch(decor, MotionEvent.ACTION_UP, spaceX + 3, belowY + 2))
        idle(50)
        assertEquals("hello world ", text)
        assertEquals(1, c("spaceforgive.strip"))
    }

    @Test fun `a strip touch lower than 0_6 key heights, or beside the keyboard, is not forwarded`() {
        val decor = windowWith(400)
        val kv = ks.mainKeyboardView!!
        val loc = IntArray(2); kv.getLocationOnScreen(loc)
        val dl = IntArray(2); decor.getLocationOnScreen(dl)
        setOn(true)
        val x = loc[0] - dl[0] + space.x + space.width / 2f
        val bottom = loc[1] - dl[1] + kv.height
        assertEquals(false, dispatch(decor, MotionEvent.ACTION_DOWN, x, bottom + keyHeight * 0.7f))
        dispatch(decor, MotionEvent.ACTION_UP, x, bottom + keyHeight * 0.7f)
        assertEquals(false, dispatch(decor, MotionEvent.ACTION_DOWN, loc[0] - dl[0] + kv.width + 5f, bottom + 5f))
        dispatch(decor, MotionEvent.ACTION_UP, loc[0] - dl[0] + kv.width + 5f, bottom + 5f)
        idle(50)
        assertEquals("hello world", text)
        assertEquals(0, c("spaceforgive.strip"))
    }
}
