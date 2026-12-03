// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import dev.vibeboard.collect.CellKey
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TouchCell
import dev.vibeboard.collect.TypingStats
import dev.vibeboard.engine.OffsetBuilder
import dev.vibeboard.engine.feed
import dev.vibeboard.engine.testGeometry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * "Key layout": a changed letter KEEPS ITS LEARNED POSITION. The learned data is kept per cell (the letter the layout file has there, [CellMap]); a swapped pair of letters
 * keeps each cell's learned center, what is recorded while the letters are swapped is the same store as without, and a reset gives every cell its data back with nothing written.
 */
class KeyLayoutCarryTest {
    private val e = 'e'.code
    private val t = 't'.code
    private val swapJson = "{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"t\",\"t\":\"e\"}}}"

    @AfterTest fun clean() = KeyOverrides.publish(null)

    /** the keyboard with the letters of the cells e and t swapped: the key in e's cell types t, and the other way round */
    private fun swapped(g: KeyGeometry) = g.rekeyed { when (it) { e -> t; t -> e; else -> it } }

    private fun learn(stats: StatsStore, g: KeyGeometry, typedAtECell: Int, typedAtTCell: Int) {
        feed(stats, g, typedAtECell, 14f, 9f, 60)       // the thumb lands right of and below the center in e's cell
        feed(stats, g, typedAtTCell, -11f, 5f, 60)      // left of and below the center in t's cell
        feed(stats, g, 'a'.code, 3f, 2f, 60)            // a letter that is not changed
    }

    /** every cell of a store as text, in a fixed order: the comparison of two stores */
    private fun dump(s: StatsStore): String =
        s.cells.entries.sortedWith(compareBy({ it.key.profile }, { it.key.week }, { it.key.tier.ordinal }, { it.key.target }, { it.key.ctx.ordinal }, { it.key.speed }))
            .joinToString("\n") { (k, c) -> "${k.profile} ${k.week} ${k.tier} ${k.target} ${k.ctx} ${k.speed} " + c.v.joinToString(",") } +
            "\nkeyTables " + s.keyTables.entries.sortedBy { it.key }.joinToString(";") { (id, t) -> "$id:" + t.joinToString("|") { "${it.code},${it.cx},${it.cy}" } } +
            "\nconfusion " + s.confusion.entries.sortedBy { "${it.key}" }.joinToString(";") { "${it.key}=${it.value}" }

    @Test fun aSwappedPairKeepsEachCellsLearnedCenter() {
        val g = testGeometry()
        val stock = StatsStore(); learn(stock, g, e, t)
        val before = OffsetBuilder.build(stock, g)
        KeyOverrides.publish(swapJson)
        val gs = swapped(g)
        val after = OffsetBuilder.build(stock, gs)   // the statistics of the stock layout, the keyboard with e and t swapped
        // the key in e's cell now types t and has e's cell's center; the key in t's cell now types e and has t's
        assertEquals(before[e]!!.x, after[t]!!.x); assertEquals(before[e]!!.y, after[t]!!.y); assertEquals(before[e]!!.n, after[t]!!.n)
        assertEquals(before[t]!!.x, after[e]!!.x); assertEquals(before[t]!!.y, after[e]!!.y)
        assertEquals(before['a'.code]!!.x, after['a'.code]!!.x)
        assertTrue(before[e]!!.x > 1f && before[t]!!.x < -1f, "the fixture learned two different centers (${before[e]!!.x}, ${before[t]!!.x})")
        assertNotEquals(after[e]!!.x, before[e]!!.x, "the letter e did not keep the center of the OLD e key: it has the one of the cell it is on")
    }

    @Test fun whatIsRecordedWhileTheLettersAreSwappedIsTheStoreOfTheStockLayout() {
        val g = testGeometry()
        val stock = StatsStore(); learn(stock, g, e, t)
        stock.setHitOffsets(g, OffsetBuilder.build(stock, g).rows())
        KeyOverrides.publish(swapJson)
        val gs = swapped(g)
        val remapped = StatsStore(); learn(remapped, gs, t, e)   // the same thumb on the same cells: the key in e's cell types t now
        assertEquals(dump(stock), dump(remapped))
        // and the rows the store keeps for the export are by cell too
        remapped.setHitOffsets(gs, OffsetBuilder.build(remapped, gs).rows())
        assertEquals(stock.hitOffsets.values.single().map { Triple(it.code, it.offsetX, it.offsetY) }.sortedBy { it.first },
            remapped.hitOffsets.values.single().map { Triple(it.code, it.offsetX, it.offsetY) }.sortedBy { it.first })
    }

    @Test fun taps_recordedUnderTheChangeAreKeptWhenTheChangeIsUndone() {
        val g = testGeometry()
        val s = StatsStore(); learn(s, g, e, t)
        val stockBefore = dump(s)
        // the letters are swapped and more is typed; then reset: the store holds the learning of the cells, nothing was copied or deleted by the change itself
        KeyOverrides.publish(swapJson)
        val gs = swapped(g)
        feed(s, gs, t, 14f, 9f, 20)
        KeyOverrides.publish(null)
        val back = OffsetBuilder.build(s, g)
        val plain = StatsStore(); learn(plain, g, e, t); feed(plain, g, e, 14f, 9f, 20)
        assertEquals(dump(plain), dump(s))
        assertNotEquals(stockBefore, dump(s))
        assertEquals(OffsetBuilder.build(plain, g)[e]!!.x, back[e]!!.x)
    }

    @Test fun anEditAndItsUndoWithoutTypingLeaveTheStoreAndTheTableByteIdentical() {
        val g = testGeometry()
        val s = StatsStore(); learn(s, g, e, t)
        val dumpBefore = dump(s)
        val rowsBefore = OffsetBuilder.build(s, g).rows().map { Triple(it.code, it.offsetX, it.offsetY) }
        KeyOverrides.publish(swapJson)
        OffsetBuilder.build(s, swapped(g))   // reading while changed writes nothing
        KeyOverrides.publish(null)
        assertEquals(dumpBefore, dump(s))
        assertEquals(rowsBefore, OffsetBuilder.build(s, g).rows().map { Triple(it.code, it.offsetX, it.offsetY) })
    }

    @Test fun withNoChangeEverythingIsTheIdentity() {
        assertEquals(e, CellMap.toCell("qwerty", e)); assertEquals(e, CellMap.fromCell("qwerty", e))
        assertTrue(!CellMap.active("qwerty"))
        KeyOverrides.publish(swapJson)
        assertTrue(CellMap.active("qwerty")); assertTrue(!CellMap.active("azerty"))
        assertEquals(e, CellMap.toCell("qwerty", t)); assertEquals(t, CellMap.fromCell("qwerty", e))
        assertEquals('a'.code, CellMap.toCell("qwerty", 'a'.code))
        assertEquals(e, CellMap.toCell("azerty", e)) // another layout is not changed
    }

    @Test fun aLetterThatIsReplacedByAnotherOneMapsBothWays() {
        KeyOverrides.publish("{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"é\"}}}")
        assertEquals(e, CellMap.toCell("qwerty", 0xe9)); assertEquals(0xe9, CellMap.fromCell("qwerty", e))
    }

    @Test fun theTypingScreenNamesTheKeysByTheLetterTheyTypeNow() {
        val g = testGeometry()
        val s = StatsStore(); learn(s, g, e, t)
        val stock = TypingStats.compute(s)
        KeyOverrides.publish(swapJson)
        val swappedView = TypingStats.compute(s)
        assertEquals(stock.keysWithEnoughTaps, swappedView.keysWithEnoughTaps)
        assertEquals(stock.total.taps, swappedView.total.taps)
    }
}
