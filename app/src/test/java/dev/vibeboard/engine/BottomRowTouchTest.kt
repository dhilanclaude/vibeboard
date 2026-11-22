// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Real touch events (down, a few pixels of movement, up) on the keys of the bottom row and the function keys, with learned offsets in use. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class BottomRowTouchTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private var t = 900_000L

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    private val kb get() = ks.keyboard!!
    private fun key(code: Int): Key = kb.getKey(code) ?: error("no key $code in ${kb.sortedKeys.map { it.code }} element ${kb.mId.element}")

    private fun userLikeTable(): OffsetTable {
        val g = VbTouch.geometryFor(kb)!!
        val stats = StatsStore()
        val p = g.profile.pitch
        for (c in "qwertyuiopasdfghjklzxcvbnm") {
            val code = c.code; val row = g.rowOf(code); val left = g.centreX(code) < g.profile.widthPx / 2f
            val rowIndex = (row - g.rowOf('q'.code)).coerceIn(0, 2)
            val dy = (if (left) listOf(-0.14, -0.36, -0.41)[rowIndex] else listOf(0.17, -0.07, -0.19)[rowIndex]) * p
            feed(stats, g, code, ((if (left) 0.0 else -0.10) * p).toFloat(), dy.toFloat(), 40)
        }
        feed(stats, g, ','.code, -0.13f * p, 0.08f * p, 6); feed(stats, g, Keys.SYMBOLS, 0.1f * p, 0.05f * p, 3); feed(stats, g, Keys.SPACE, 0f, 0.15f * p, 12)
        feed(stats, g, Keys.ENTER, 0.1f * p, -0.08f * p, 2); feed(stats, g, Keys.SHIFT, 0.1f * p, 0.1f * p, 4); feed(stats, g, Keys.BACKSPACE, -0.1f * p, 0.05f * p, 5)
        return OffsetBuilder.build(stats, g)
    }

    private fun fuzz(seed: Long): OffsetTable {
        val r = Random(seed); val g = VbTouch.geometryFor(kb)!!
        return OffsetTable(g.profile.signature, g.keyTable().map { k ->
            val limit = 0.5f * minOf(k.width, k.height)
            KeyOffset(k.code, (r.nextFloat() * 2 - 1) * limit, (r.nextFloat() * 2 - 1) * limit, 5)
        }, emptyList())
    }

    private fun event(action: Int, x: Float, y: Float, time: Long): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.4f })
        return MotionEvent.obtain(time - 20, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    }

    /** down at (x, y), a move of (mx, my) px, up there; returns the text typed and whether the keyboard left the letters page */
    private fun touch(x: Float, y: Float, mx: Float, my: Float): Pair<String, KeyboardElement> {
        ks.reloadMainKeyboard(); ShadowInputMethodService.reset()
        ShadowInputMethodService.text = "xy"; ShadowInputMethodService.selectionStart = 2; ShadowInputMethodService.selectionEnd = 2
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2)) // not a double tap of the previous touch
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val view = ks.mainKeyboardView!!
        val px = view.paddingLeft; val py = view.paddingTop
        t += 300
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, x + px, y + py, t)); t += 20
        if (mx != 0f || my != 0f) { view.onTouchEvent(event(MotionEvent.ACTION_MOVE, x + mx / 2 + px, y + my / 2 + py, t)); t += 20; view.onTouchEvent(event(MotionEvent.ACTION_MOVE, x + mx + px, y + my + py, t)); t += 20 }
        view.onTouchEvent(event(MotionEvent.ACTION_UP, x + mx + px, y + my + py, t))
        return ShadowInputMethodService.text to ks.keyboard!!.mId.element
    }

    private val moves = listOf(0f to 0f, 3f to 0f, -3f to 0f, 0f to 3f, 0f to -3f, 4f to 4f, -4f to -4f)

    private fun check(table: OffsetTable, label: String) {
        HitEngine.install(table)
        // the keys whose own press types a character or does nothing on the page; checked over the whole stock cell of the key
        val expectations = listOf(',' to "xy,", '.' to "xy.", ' ' to "xy ")
        for ((c, text) in expectations) {
            val k = key(c.code)
            for (fx in listOf(0.15f, 0.3f, 0.5f, 0.7f, 0.85f)) for (fy in listOf(0.2f, 0.5f, 0.8f)) for ((mx, my) in moves) {
                val x = k.x + k.width * fx; val y = k.y + k.height * fy
                val (typed, page) = touch(x, y, mx, my); val switched = page != KeyboardElement.ALPHABET
                assertTrue(!switched && typed == text, "$label: '$c' pressed at ${"%.0f".format(fx * 100)}%/${"%.0f".format(fy * 100)}% of the key (+$mx,$my): typed '$typed', page switched: $switched")
            }
        }
        // 123 switches the page, and nothing else does; shift and backspace type nothing
        val sym = key(helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.SYMBOL_ALPHA)
        for (fx in listOf(0.2f, 0.5f, 0.8f)) for ((mx, my) in moves) {
            val (typed, page) = touch(sym.x + sym.width * fx, sym.y + sym.height * 0.5f, mx, my); val switched = page == KeyboardElement.SYMBOLS
            assertTrue(switched && typed == "xy", "$label: 123 pressed at ${(fx * 100).toInt()}% (+$mx,$my): typed '$typed', switched $switched")
        }
        // shift turns on the shifted letters page and types nothing
        for (fx in listOf(0.2f, 0.5f, 0.8f)) for ((mx, my) in moves) {
            val k = key(helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.SHIFT)
            val (typed, page) = touch(k.x + k.width * fx, k.y + k.height * 0.5f, mx, my)
            assertTrue(page == KeyboardElement.ALPHABET_MANUAL_SHIFTED && typed == "xy", "$label: shift pressed at ${(fx * 100).toInt()}% (+$mx,$my): typed '$typed', page $page")
        }
    }

    /** backspace on its own: the shadow input connection cannot delete twice in a row, and a slide on the key is the delete-swipe gesture */
    private fun backspace(table: OffsetTable, label: String) {
        HitEngine.install(table)
        val k = key(helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.DELETE)
        val (typed, page) = touch(k.x + k.width * 0.5f, k.y + k.height * 0.5f, 0f, 0f)
        assertTrue(typed == "x" && page == KeyboardElement.ALPHABET, "$label: backspace typed '$typed', page $page")
    }

    @Test fun commaAndTheFunctionKeysKeepTheirOwnPressesWithUserLikeOffsets() = check(userLikeTable(), "user-like")

    @Test fun andWithAnyOffsetsAtAll() { for (seed in 1L..5L) check(fuzz(seed), "fuzz $seed") }

    @Test fun backspaceWithUserLikeOffsets() = backspace(userLikeTable(), "user-like")

    @Test fun backspaceWithOtherOffsets() = backspace(fuzz(2), "fuzz 2")
}
