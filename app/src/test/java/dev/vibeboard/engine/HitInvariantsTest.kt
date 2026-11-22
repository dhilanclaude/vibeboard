// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Invariants of the personal hit regions on the real layout (1080 px wide, number row, SwiftKey bottom row): function and
 * punctuation keys are never moved and always get touches of their own stock cell; every key keeps a press and a few pixels of
 * movement; with the feature off the detection is stock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class HitInvariantsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private lateinit var kb: Keyboard

    private fun subtype(locale: String = "en_US"): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"$locale\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale(locale).setLanguageTag(locale.replace('_', '-'))
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    private fun buildKeyboard(width: Int = 1080, height: Int = 737): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo()); set("mode", KeyboardMode.TEXT); set("subtype", RichInputMethodSubtype.get(subtype()))
        set("keyboardWidth", width); set("keyboardHeight", height); set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(KeyboardElement.ALPHABET, layoutParams))
        return builder.build()
    }

    @BeforeTest fun setUp() {
        VbTouch.onKeyboardSet(View(latinIME))
        kb = buildKeyboard()
        HitEngine.reset(); HitEngine.enabled = true
    }

    private fun alignable(key: Key) = Keys.isAlignable(VbTouch.mapKey(key.code))
    private fun signature() = VbTouch.geometryFor(kb)!!.profile.signature

    /** offsets like the user's: per row and half for letters, and a handful of taps on some of the other keys */
    private fun userLikeTable(): OffsetTable {
        val g = VbTouch.geometryFor(kb)!!
        val stats = StatsStore()
        val p = g.profile.pitch
        for (c in "qwertyuiopasdfghjklzxcvbnm") {
            val code = c.code
            val row = g.rowOf(code) // 1 = qwerty ... 3 = zxcv
            val left = g.centreX(code) < g.profile.widthPx / 2f
            val dy = (if (left) listOf(-0.14, -0.36, -0.41)[row - 1] else listOf(0.17, -0.07, -0.19)[row - 1]) * p
            val dx = (if (left) 0.0 else -0.10) * p
            feed(stats, g, code, dx.toFloat(), dy.toFloat(), 40)
        }
        feed(stats, g, ','.code, -14f, 9f, 6); feed(stats, g, Keys.SYMBOLS, 12f, 6f, 3); feed(stats, g, Keys.SPACE, 0f, 16f, 12)
        feed(stats, g, Keys.ENTER, 10f, -8f, 2); feed(stats, g, Keys.SHIFT, 12f, 10f, 4); feed(stats, g, Keys.BACKSPACE, -12f, 6f, 5)
        // the period key: no taps at all
        return OffsetBuilder.build(stats, g)
    }

    private fun fuzzTable(seed: Long): OffsetTable {
        val r = Random(seed)
        val g = VbTouch.geometryFor(kb)!!
        return OffsetTable(signature(), g.keyTable().map { k ->
            val limit = 0.5f * minOf(k.width, k.height)
            // every letter also gets a random move of the space bar's edge (only the ones directly above the bar can use it)
            KeyOffset(k.code, (r.nextFloat() * 2 - 1) * limit, (r.nextFloat() * 2 - 1) * limit, 5, if (Keys.isAlignable(k.code)) r.nextFloat() * 0.3f * g.profile.pitch else 0f)
        }, emptyList())
    }

    /** like [userLikeTable], with spread letter data and Space data (as in the user's export) so that the letters above the bar get a move of the bar's edge */
    private fun spaceTable(): OffsetTable {
        val g = VbTouch.geometryFor(kb)!!
        val stats = StatsStore()
        val p = g.profile.pitch
        for (c in "qwertyuiopasdfghjklzxcvbnm") {
            val code = c.code
            val row = g.rowOf(code)
            val left = g.centreX(code) < g.profile.widthPx / 2f
            val dy = (if (left) listOf(-0.14, -0.36, -0.41)[row - 1] else listOf(0.17, -0.07, -0.19)[row - 1]) * p
            feedNormal(stats, g, code, (if (left) 0.0 else -0.10 * p).toFloat(), dy.toFloat(), 0.25f * p, 0.22f * p, 60, code.toLong())
        }
        val bar = g.keyTable().first { it.code == Keys.SPACE }
        feedNormal(stats, g, Keys.SPACE, 1.375f * p, -0.358f * p, 1.0f * p, 0.144f * p, 1700, 7, minDy = -bar.height / 2)
        return OffsetBuilder.build(stats, g, OffsetBuilder.Params(space = SpaceParams(tailK = 0.0))) // the decision itself: the tail guard is tested on its own
    }

    private fun barOf(hit: KeyHit) = hit.spaceBar!!

    private fun detector(): KeyDetector = KeyDetector().also { it.setKeyboard(kb, 0f, 0f); it.vbRefresh() }

    @Test fun theUserLikeTableMovesLettersAndNotTheOtherKeys() {
        val t = userLikeTable()
        println("INV user-like offsets: q=${t['q'.code]!!.x},${t['q'.code]!!.y} comma=${t[','.code]!!.x},${t[','.code]!!.y} 123=${t[Keys.SYMBOLS]!!.x},${t[Keys.SYMBOLS]!!.y} period=${t['.'.code]!!.x},${t['.'.code]!!.y}")
        HitEngine.install(t)
        val d = detector()
        var moved = 0
        for (y in 0 until kb.mOccupiedHeight) for (x in 0 until kb.mOccupiedWidth step 2) if (d.detectHitKey(x, y) !== d.detectStockHitKey(x, y)) moved++
        assertTrue(moved > 1000, "the engine is in use: $moved points differ")
    }

    @Test fun everyPointOfTheStockCellOfAFunctionOrPunctuationKeyRegistersThatKey() {
        val tables = listOf(userLikeTable(), spaceTable()) + (1L..6L).map { fuzzTable(it) }
        for ((n, table) in tables.withIndex()) {
            HitEngine.install(table)
            val d = detector()
            var checked = 0
            for (y in -3 until kb.mOccupiedHeight + 3) for (x in -3 until kb.mOccupiedWidth + 3) {
                val stock = d.detectStockHitKey(x, y) ?: continue
                if (alignable(stock)) continue
                checked++
                assertSame(stock, d.detectHitKey(x, y), "table $n: ($x,$y) is in the stock cell of key ${stock.code} but went to ${d.detectHitKey(x, y)?.code}")
            }
            assertTrue(checked > 10_000)
        }
    }

    @Test fun aPressAtTheCentreOfEveryRegionAndUpToSixPixelsOfMovementStaysOnThatKey() {
        for ((n, table) in (listOf(userLikeTable(), spaceTable()) + (1L..4L).map { fuzzTable(it) }).withIndex()) {
            HitEngine.install(table)
            val d = detector()
            for (key in kb.sortedKeys) {
                if (key.isSpacer) continue
                val o = table[VbTouch.mapKey(key.code)]
                // the region of a letter or digit is its cell moved by the offset, that of any other key its stock cell
                val ox = if (alignable(key) && o != null) Math.round(o.x) else 0; val oy = if (alignable(key) && o != null) Math.round(o.y) else 0
                // a point in the middle of its region: from the moved centre (stock centre if a function key's cell took that) toward the stock centre,
                // the first with room for 6 px in every direction (the region of a letter next to a function key ends at that key's stock cell)
                val sx = key.hitBox.centerX(); val sy = key.hitBox.centerY()
                val roomy = { px: Int, py: Int -> d.detectHitKey(px, py) === key && (0 until 12).all { a -> val qx = px + Math.round(6 * cos(a * Math.PI / 6)).toInt(); val qy = py + Math.round(6 * sin(a * Math.PI / 6)).toInt(); d.detectStockHitKey(qx, qy) == null || d.detectHitKey(qx, qy) === key } }
                val (cx, cy) = (10 downTo 0).map { s -> val f = s / 10.0; (sx + Math.round((ox) * f)).toInt() to (sy + Math.round(oy * f).toInt()) }.firstOrNull { (px, py) -> roomy(px, py) } ?: throw AssertionError("table $n: key ${key.code} has no point of its own with 6 px of room")
                for (r in intArrayOf(2, 4, 6)) for (a in 0 until 12) {
                    val x = cx + Math.round(r * cos(a * Math.PI / 6)).toInt(); val y = cy + Math.round(r * sin(a * Math.PI / 6)).toInt()
                    if (d.detectStockHitKey(x, y) == null) continue                       // outside the keyboard: no key at all
                    assertSame(key, d.detectHitKey(x, y), "table $n: key ${key.code}, $r px at angle ${a * 30} from the centre of its region")
                    // and the tracker's hysteresis check for a finger on this key never calls the key left: inside its own region the edge distance is 0
                    // (for a function or punctuation key the stock distance, which is 0 inside the visible key and small in the gap around it)
                    val other = kb.sortedKeys.first { it !== key && !it.isSpacer }
                    val hysteresis = d.vbSquaredDistanceToEdge(key, other, x, y)
                    if (alignable(key)) assertEquals(0, hysteresis, "hysteresis of key ${key.code} at ($x,$y)") else assertEquals(key.squaredDistanceToEdge(x, y), hysteresis)
                }
            }
        }
    }

    @Test fun theSpaceBarsTopEdgeMovesUpOnlyInTheColumnsOfTheLettersAboveIt() {
        val t = spaceTable()
        println("INV space edge shifts (px): " + "xcvbnm".map { "$it=${t[it.code]!!.spaceEdge}" })
        HitEngine.install(t)
        val d = detector()
        val hit = HitEngine.keyHitFor(kb)!!
        val bar = barOf(hit)
        assertTrue(hit.spaceColumns >= 3, "columns: ${hit.spaceColumns}")
        val pitch = VbTouch.geometryFor(kb)!!.profile.pitch
        for (c in 0 until hit.spaceColumns) {
            assertTrue(hit.spaceLeft(c) >= bar.hitBox.left && hit.spaceRight(c) <= bar.hitBox.right, "column $c is inside the bar's width")
            assertTrue(hit.spaceShift(c) in 1..Math.round(0.3f * pitch) + 1, "shift ${hit.spaceShift(c)}")
            val x = (hit.spaceLeft(c) + hit.spaceRight(c)) / 2
            val top = hit.spaceTop(c)
            assertEquals(bar.hitBox.top - hit.spaceShift(c), top)
            assertSame(bar, d.detectHitKey(x, top), "the first row of the strip is Space")
            assertSame(bar, d.detectHitKey(x, bar.hitBox.top - 1), "the last row above the stock edge is Space")
            assertTrue(d.detectHitKey(x, top - 1) !== bar, "one row above the moved edge is a letter")
            assertTrue(Keys.isAlignable(VbTouch.mapKey(d.detectHitKey(x, top - 1)!!.code)))
            assertSame(bar, d.detectHitKey(x, bar.hitBox.top), "the stock cell of the bar")
        }
        // outside the columns nothing of the bar's edge moved: no point above the stock edge and outside the bar's width goes to the bar, and none
        // of the bar's own width outside the columns changed
        val colTops = (0 until hit.spaceColumns).associate { hit.spaceLeft(it) to hit.spaceRight(it) }
        for (y in bar.hitBox.top - 40 until bar.hitBox.top) for (x in 0 until kb.mOccupiedWidth) {
            val inColumn = colTops.any { (l, r) -> x >= l && x < r } && (0 until hit.spaceColumns).any { x >= hit.spaceLeft(it) && x < hit.spaceRight(it) && y >= hit.spaceTop(it) }
            if (!inColumn) assertTrue(d.detectHitKey(x, y) !== bar, "($x,$y) is not in a column strip but went to the bar")
        }
    }

    @Test fun theHysteresisAcrossTheMovedEdgeIsMeasuredFromTheMovedEdge() {
        HitEngine.install(spaceTable())
        val d = detector()
        val hit = HitEngine.keyHitFor(kb)!!
        val bar = barOf(hit)
        val c = 0
        val x = (hit.spaceLeft(c) + hit.spaceRight(c)) / 2
        val letter = d.detectHitKey(x, hit.spaceTop(c) - 1)!!
        val shift = hit.spaceShift(c)
        // the distance is measured as for the stock edge, from the visible edge of the key the finger is on, with the boundary moved up by the shift:
        // at the moved boundary it is what it is at the stock boundary, so a finger that stays near it keeps its key, as it does at any key edge
        val stockAtEdge = bar.squaredDistanceToEdge(x, bar.hitBox.top)
        assertEquals(stockAtEdge, d.vbSquaredDistanceToEdge(bar, letter, x, hit.spaceTop(c)))
        assertEquals(letter.squaredDistanceToEdge(x, bar.hitBox.top), d.vbSquaredDistanceToEdge(letter, bar, x, hit.spaceTop(c)))
        for (dy in intArrayOf(-8, -3, 0, 5, 12)) {
            val y = hit.spaceTop(c) + dy
            assertEquals(bar.squaredDistanceToEdge(x, y + shift), d.vbSquaredDistanceToEdge(bar, letter, x, y), "bar -> letter at $dy")
            assertEquals(letter.squaredDistanceToEdge(x, y + shift), d.vbSquaredDistanceToEdge(letter, bar, x, y), "letter -> bar at $dy")
        }
        // going further from the bar through the strip never makes the bar's edge nearer
        assertTrue(d.vbSquaredDistanceToEdge(bar, letter, x, hit.spaceTop(c) - 10) > d.vbSquaredDistanceToEdge(bar, letter, x, hit.spaceTop(c) - 3))
        // outside the columns, or between other keys, the edge is the stock one (the bar's own ends)
        val farX = bar.hitBox.left - 3
        assertEquals(bar.squaredDistanceToEdge(farX, bar.hitBox.top - 2), d.vbSquaredDistanceToEdge(bar, letter, farX, bar.hitBox.top - 2))
        assertTrue(shift > 0)
    }

    @Test fun withTheSpaceSettingOffTheBarKeepsItsStockEdge() {
        HitEngine.install(spaceTable())
        HitEngine.spaceEnabled = false
        try {
            val d = detector()
            val hit = HitEngine.keyHitFor(kb)
            assertEquals(0, hit?.spaceColumns ?: 0)
            val bar = kb.sortedKeys.first { VbTouch.mapKey(it.code) == Keys.SPACE && !it.isSpacer }
            for (y in bar.hitBox.top - 40 until bar.hitBox.top) for (x in bar.hitBox.left until bar.hitBox.right) assertTrue(d.detectHitKey(x, y) !== bar)
        } finally { HitEngine.spaceEnabled = true }
    }

    @Test fun withTheFeatureOffEverythingIsStock() {
        HitEngine.install(fuzzTable(3)); HitEngine.enabled = false
        val d = detector()
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) assertSame(d.detectStockHitKey(x, y), d.detectHitKey(x, y))
    }
}
