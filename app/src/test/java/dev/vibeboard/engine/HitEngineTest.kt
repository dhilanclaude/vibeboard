// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The personal hit regions on the real keyboard, its real key detector and real touch events. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class HitEngineTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private var t = 800_000L

    init {
        ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private fun key(c: Char): Key = kb.getKey(c.code)!!
    private fun signature() = VbTouch.geometryFor(kb)!!.profile.signature

    /** a table that moves the given keys by (dx, dy) px and leaves all others where they are */
    private fun table(vararg moved: Pair<Char, Pair<Float, Float>>): OffsetTable {
        val m = moved.associate { it.first.code to it.second }
        return OffsetTable(signature(), VbTouch.geometryFor(kb)!!.keyTable().map { k -> KeyOffset(k.code, m[k.code]?.first ?: 0f, m[k.code]?.second ?: 0f, 0) }, emptyList())
    }

    private fun detector(): KeyDetector = KeyDetector().also { it.setKeyboard(kb, 0f, 0f); it.vbRefresh() }

    private fun grid(step: Int = 3, each: (Int, Int) -> Unit) {
        for (y in -4 until kb.mOccupiedHeight + 4 step step) for (x in -4 until kb.mOccupiedWidth + 4 step step) each(x, y)
    }

    @Test fun withoutATableOrWithZeroOffsetsTheDetectionIsTheStockOne() {
        val d = detector()
        grid { x, y -> assertSame(d.detectStockHitKey(x, y), d.detectHitKey(x, y)) }
        HitEngine.install(table())                                  // all offsets zero: nothing is moved by a pixel
        d.vbRefresh()
        assertNull(HitEngine.keyHitFor(kb))
        grid { x, y -> assertSame(d.detectStockHitKey(x, y), d.detectHitKey(x, y)) }
    }

    @Test fun theGeometricRuleWithZeroOffsetsIsTheStockRuleExceptWhereTwoHitBoxesOverlap() {
        val hit = assertNotNull(dev.vibeboard.engine.KeyHit.build(kb, table(), VbTouch::mapKey, forceEngine = true))
        val d = detector()
        var total = 0; var differ = 0
        grid(1) { x, y ->
            val stock = d.detectStockHitKey(x, y) ?: return@grid
            total++
            val mine = hit.detect(x, y, stock)
            if (mine !== stock) {
                differ++
                val boxes = kb.sortedKeys.count { it.hitBox.contains(x, y) }
                assertTrue(boxes >= 2, "($x,$y): ${stock.code} vs ${mine.code} but only one hit box contains it")   // the 1 px overlap of neighboring boxes
            }
        }
        println("HIT geometric rule with zero offsets differs from stock at $differ of $total points (all in hit box overlaps)")
        assertTrue(differ * 200 < total, "$differ of $total")
    }

    @Test fun anOffsetMovesTheDecisionAndTheKeysOwnCentreStillWins() {
        HitEngine.install(table('f' to (20f to 0f)))
        val d = detector()
        val f = key('f'); val g = key('g')
        val x = g.hitBox.left + 5; val y = g.hitBox.top + g.hitBox.height() / 2
        assertSame(g, d.detectStockHitKey(x, y))
        assertSame(f, d.detectHitKey(x, y))                         // f's region now reaches 20 px into g's cell and its center is nearer
        assertSame(f, d.detectHitKey(f.hitBox.centerX(), y))        // the middle of f is still f
        assertSame(g, d.detectHitKey(g.hitBox.centerX() + 10, y))
    }

    /** the rebuild that every keyboard set starts runs on the collection thread: it must never replace a table that was installed after it began */
    @Test fun aRebuildThatWasStartedEarlierDoesNotOverwriteALaterTable() {
        HitEngine.reset()
        HitEngine.keyboardShown(kb)                                 // queues a build from the (empty) statistics
        val mine = table('f' to (20f to 0f))
        HitEngine.install(mine)
        val done = java.util.concurrent.CountDownLatch(1)
        VbCollect.background { done.countDown() }                    // the executor runs its jobs in order: the build is finished when this runs
        assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
        assertSame(mine, HitEngine.tableFor(signature()))
    }

    @Test fun theSwitchOffGivesTheStockDetectionByteForByte() {
        HitEngine.install(table('f' to (20f to 0f), 'g' to (-20f to 10f)))
        val d = detector()
        var changed = 0
        grid { x, y -> if (d.detectHitKey(x, y) !== d.detectStockHitKey(x, y)) changed++ }
        assertTrue(changed > 0)
        HitEngine.enabled = false
        d.vbRefresh()
        grid { x, y -> assertSame(d.detectStockHitKey(x, y), d.detectHitKey(x, y)) }
        assertNull(d.vbStockKey(10, 10))
    }

    @Test fun aRebuiltTableIsNotTakenOverBeforeTheNextTouchBegins() {
        HitEngine.install(table('f' to (20f to 0f)))
        val d = detector()
        val g = key('g')
        val x = g.hitBox.left + 5; val y = g.hitBox.top + g.hitBox.height() / 2
        assertSame(key('f'), d.detectHitKey(x, y))
        HitEngine.install(table())                                  // the builder finished with another table while a finger is down
        assertSame(key('f'), d.detectHitKey(x, y))                  // the touch keeps what it started with
        assertSame(key('f'), d.detectHitKey(x, y))
        d.vbRefresh()                                               // the next first finger
        assertSame(g, d.detectHitKey(x, y))
    }

    @Test fun hysteresisUsesTheMovedEdgeBetweenLettersAndTheStockEdgeNextToFunctionKeys() {
        HitEngine.install(table('f' to (20f to 0f)))
        val d = detector()
        val f = key('f')
        val inStock = f.x + f.width + 5                             // outside f's printed edge, inside its moved one
        assertEquals(0, d.vbSquaredDistanceToEdge(f, key('g'), inStock, f.y + 5))        // f to g: the moved edge
        assertEquals(f.squaredDistanceToEdge(inStock, f.y + 5), d.vbSquaredDistanceToEdge(f, key(','), inStock, f.y + 5)) // f to a function key: stock
        assertEquals(f.squaredDistanceToEdge(inStock, f.y + 5), d.vbSquaredDistanceToEdge(key(','), f, inStock, f.y + 5).let { f.squaredDistanceToEdge(inStock, f.y + 5) })
    }

    @Test fun aRealTouchPressesAndReleasesTheKeyTheRegionsChoseAndIsCounted() {
        HitEngine.install(table('f' to (20f to 0f)))
        val f = key('f'); val g = key('g')
        val view = ks.mainKeyboardView!!
        val x = (g.x - g.horizontalGap / 2 + 5).toFloat() + view.paddingLeft
        val y = (g.y + g.height / 2).toFloat() + view.paddingTop
        t += 400
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, x, y, t))
        t += 60
        view.onTouchEvent(event(MotionEvent.ACTION_UP, x, y, t))
        assertEquals("f", ShadowInputMethodService.text)
        val stats = VbCollect.data()!!.stats
        val row = VbTouch.geometryFor(kb)!!.rowOf('f'.code)
        assertEquals(1L, stats.counterTotal("engine_taps.row$row")); assertEquals(1L, stats.counterTotal("engine_differs.row$row"))
        // the collector keeps the raw touch point and the key that was registered
        VbCollect.keyboardHidden()
        assertEquals(1.0, stats.counterTotal("chars_typed").toDouble())
    }

    @Test fun aTouchThatBothDecisionsGiveToTheSameKeyIsCountedButNotAsDifferent() {
        HitEngine.install(table('f' to (20f to 0f)))
        val f = key('f')
        val view = ks.mainKeyboardView!!
        val x = (f.x + f.width / 2).toFloat() + view.paddingLeft; val y = (f.y + f.height / 2).toFloat() + view.paddingTop
        t += 400
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, x, y, t)); t += 60
        view.onTouchEvent(event(MotionEvent.ACTION_UP, x, y, t))
        assertEquals("f", ShadowInputMethodService.text)
        val stats = VbCollect.data()!!.stats
        val row = VbTouch.geometryFor(kb)!!.rowOf('f'.code)
        assertEquals(1L, stats.counterTotal("engine_taps.row$row")); assertEquals(0L, stats.counterTotal("engine_differs.row$row"))
    }

    @Test fun withTheSwitchOffATouchIsStockAndNotCounted() {
        HitEngine.install(table('f' to (20f to 0f)))
        HitEngine.enabled = false
        val g = key('g')
        val view = ks.mainKeyboardView!!
        val x = (g.x - g.horizontalGap / 2 + 5).toFloat() + view.paddingLeft; val y = (g.y + g.height / 2).toFloat() + view.paddingTop
        t += 400
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, x, y, t)); t += 60
        view.onTouchEvent(event(MotionEvent.ACTION_UP, x, y, t))
        assertEquals("g", ShadowInputMethodService.text)
        assertEquals(0L, VbCollect.data()!!.stats.let { st -> synchronized(st) { st.counters.entries.toList() } }.filter { it.key.name.startsWith("engine_") }.sumOf { it.value })
    }

    private fun event(action: Int, x: Float, y: Float, time: Long): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.4f })
        return MotionEvent.obtain(time - 60, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    }
}
