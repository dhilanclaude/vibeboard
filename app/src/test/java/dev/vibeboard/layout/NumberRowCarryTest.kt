// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.engine.OffsetBuilder
import dev.vibeboard.engine.feed
import dev.vibeboard.engine.testGeometry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The number row: a changed digit KEEPS ITS CELL'S learned data (the same rule as for letters, [KeyLayoutCarryTest]): two digits that swap keep each cell's learned center, what is
 * recorded under the change is the store of the stock number row, and an edit with its undo leaves the store byte-identical.
 */
class NumberRowCarryTest {
    private val one = '1'.code
    private val two = '2'.code
    private val swapJson = "{\"v\":1,\"l\":{\"page:number_row\":{\"1\":\"2\",\"2\":\"1\"}}}"

    @AfterTest fun clean() = KeyOverrides.publish(null)

    private fun swapped(g: KeyGeometry) = g.rekeyed { when (it) { one -> two; two -> one; else -> it } }

    private fun learn(stats: StatsStore, g: KeyGeometry, typedAtOneCell: Int, typedAtTwoCell: Int) {
        feed(stats, g, typedAtOneCell, 12f, 8f, 80)
        feed(stats, g, typedAtTwoCell, -9f, 5f, 80)
        feed(stats, g, 'a'.code, 3f, 2f, 60)
    }

    private fun dump(s: StatsStore): String =
        s.cells.entries.sortedWith(compareBy({ it.key.profile }, { it.key.week }, { it.key.tier.ordinal }, { it.key.target }, { it.key.ctx.ordinal }, { it.key.speed }))
            .joinToString("\n") { (k, c) -> "${k.profile} ${k.week} ${k.tier} ${k.target} ${k.ctx} ${k.speed} " + c.v.joinToString(",") } +
            "\nkeyTables " + s.keyTables.entries.sortedBy { it.key }.joinToString(";") { (id, t) -> "$id:" + t.joinToString("|") { "${it.code},${it.cx},${it.cy}" } }

    @Test fun twoSwappedDigitsKeepEachCellsLearnedCenter() {
        val g = testGeometry()
        val stock = StatsStore(); learn(stock, g, one, two)
        val before = OffsetBuilder.build(stock, g)
        KeyOverrides.publish(swapJson)
        val after = OffsetBuilder.build(stock, swapped(g)) // the statistics of the stock number row, the keyboard with 1 and 2 swapped
        assertEquals(before[one]!!.x, after[two]!!.x); assertEquals(before[one]!!.y, after[two]!!.y)
        assertEquals(before[two]!!.x, after[one]!!.x); assertEquals(before[two]!!.y, after[one]!!.y)
        assertEquals(before['a'.code]!!.x, after['a'.code]!!.x)
        assertNotEquals(before[one]!!.x, before[two]!!.x, "the fixture learned two different centers")
    }

    @Test fun whatIsRecordedWhileTheDigitsAreSwappedIsTheStoreOfTheStockRow() {
        val g = testGeometry()
        val stock = StatsStore(); learn(stock, g, one, two)
        KeyOverrides.publish(swapJson)
        val remapped = StatsStore(); learn(remapped, swapped(g), two, one) // the same thumb on the same cells
        assertEquals(dump(stock), dump(remapped))
    }

    @Test fun anEditAndItsUndoLeaveTheStoreByteIdentical() {
        val g = testGeometry()
        val s = StatsStore(); learn(s, g, one, two)
        val before = dump(s)
        val rows = OffsetBuilder.build(s, g).rows().map { Triple(it.code, it.offsetX, it.offsetY) }
        KeyOverrides.publish(swapJson)
        OffsetBuilder.build(s, swapped(g)) // reading while changed writes nothing
        KeyOverrides.publish(null)
        assertEquals(before, dump(s))
        assertEquals(rows, OffsetBuilder.build(s, g).rows().map { Triple(it.code, it.offsetX, it.offsetY) })
    }

    @Test fun aDigitThatBecomesAnotherCharacterNeverTakesALettersCell() {
        // 1 -> q: the number row key types q, a code the statistics know as the letter q's: its cell must not claim q (the letter q keeps its own cell), and the cell of 1 waits
        KeyOverrides.publish("{\"v\":1,\"l\":{\"page:number_row\":{\"1\":\"q\"}}}")
        assertEquals('q'.code, CellMap.toCell("qwerty", 'q'.code))
        assertEquals(Keys.OTHER, CellMap.fromCell("qwerty", one))
        assertEquals(two, CellMap.toCell("qwerty", two))
    }

    @Test fun withNoChangeEverythingIsTheIdentity() {
        assertTrue(!CellMap.active("qwerty"))
        for (c in "1234567890") { assertEquals(c.code, CellMap.toCell("qwerty", c.code)); assertEquals(c.code, CellMap.fromCell("qwerty", c.code)) }
    }
}
