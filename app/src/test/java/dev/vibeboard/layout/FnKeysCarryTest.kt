// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.engine.OffsetBuilder
import dev.vibeboard.engine.feed
import dev.vibeboard.engine.testGeometry
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Function keys": changing what a function key does keeps its CELL's learned data, as for letters (KeyLayoutCarryTest): whatever key stands in the comma cell uses the comma cell's
 * learned aim, what is recorded under the change is the store of the stock keyboard, and an edit with its undo leaves the store byte-identical.
 */
@RunWith(RobolectricTestRunner::class)
class FnKeysCarryTest {
    private val clipboard = SpecialKeys.all().first { it.id == "clipboard" }.spec
    private val swapShiftBackspace = "{\"v\":1,\"k\":{\"shift\":{\"a\":\"delete\"},\"delete\":{\"a\":\"shift\"}}}"
    private val swapCommaPeriod = "{\"v\":1,\"k\":{\"comma\":{\"a\":\"period\"},\"period\":{\"a\":\"comma\"}}}"

    @AfterTest fun clean() = FnKeys.publish(null)

    /** the keyboard after the edit: the key in cell [a] types [b]'s code and the other way round */
    private fun swapped(g: KeyGeometry, a: Int, b: Int) = g.rekeyed { when (it) { a -> b; b -> a; else -> it } }

    private fun learn(stats: StatsStore, g: KeyGeometry, typedAtCommaCell: Int, typedAtPeriodCell: Int) {
        feed(stats, g, typedAtCommaCell, 4f, -9f, 80)   // the thumb lands above the center in the comma cell
        feed(stats, g, typedAtPeriodCell, -6f, 7f, 80)  // below the center in the period cell
        feed(stats, g, 'a'.code, 3f, 2f, 60)            // a letter, never changed
    }

    private fun dump(s: StatsStore): String =
        s.cells.entries.sortedWith(compareBy({ it.key.profile }, { it.key.week }, { it.key.tier.ordinal }, { it.key.target }, { it.key.ctx.ordinal }, { it.key.speed }))
            .joinToString("\n") { (k, c) -> "${k.profile} ${k.week} ${k.tier} ${k.target} ${k.ctx} ${k.speed} " + c.v.joinToString(",") } +
            "\nkeyTables " + s.keyTables.entries.sortedBy { it.key }.joinToString(";") { (id, t) -> "$id:" + t.joinToString("|") { "${it.code},${it.cx},${it.cy}" } } +
            "\nconfusion " + s.confusion.entries.sortedBy { "${it.key}" }.joinToString(";") { "${it.key}=${it.value}" }

    @Test fun withNoEditEveryThingIsTheIdentity() {
        assertTrue(!CellMap.active("qwerty")); assertTrue(FnKeys.cells().isEmpty())
        for (c in listOf(Keys.COMMA, Keys.PERIOD, Keys.SHIFT, Keys.BACKSPACE, Keys.ENTER, Keys.SPACE, Keys.SYMBOLS)) { assertEquals(c, CellMap.toCell("qwerty", c)); assertEquals(c, CellMap.fromCell("qwerty", c)) }
    }

    @Test fun aSwapOfTwoFunctionKeysMapsEachCodeToTheOtherCell() {
        FnKeys.publish(swapShiftBackspace)
        assertTrue(CellMap.active("qwerty")); assertTrue(CellMap.active("azerty"), "function keys are the same on every layout")
        assertEquals(Keys.SHIFT, CellMap.toCell("qwerty", Keys.BACKSPACE)); assertEquals(Keys.BACKSPACE, CellMap.toCell("qwerty", Keys.SHIFT))
        assertEquals(Keys.BACKSPACE, CellMap.fromCell("qwerty", Keys.SHIFT)); assertEquals(Keys.SHIFT, CellMap.fromCell("qwerty", Keys.BACKSPACE))
        assertEquals(Keys.COMMA, CellMap.toCell("qwerty", Keys.COMMA), "the other cells are not touched")
        assertEquals('e'.code, CellMap.toCell("qwerty", 'e'.code))
    }

    @Test fun aKeyWithoutStatisticsInACellLeavesTheCellsDataWaiting() {
        FnKeys.publish("{\"v\":1,\"k\":{\"comma\":{\"a\":\"$clipboard\"}}}")
        // the clipboard key has no statistics (Keys.OTHER); the comma cell's data is read as nobody's, and comes back with the comma key
        assertEquals(Keys.OTHER, CellMap.fromCell("qwerty", Keys.COMMA))
        assertEquals(Keys.PERIOD, CellMap.fromCell("qwerty", Keys.PERIOD))
        FnKeys.publish(null)
        assertEquals(Keys.COMMA, CellMap.fromCell("qwerty", Keys.COMMA))
    }

    @Test fun aCodeThatTwoSlotsSendStaysInItsOwnCell() {
        // Enter on the period key too: the key that types Enter is at home in the Enter cell, the period cell's key also types Enter
        FnKeys.publish("{\"v\":1,\"k\":{\"period\":{\"a\":\"action\"}}}")
        assertEquals(Keys.ENTER, CellMap.toCell("qwerty", Keys.ENTER))
        assertEquals(Keys.ENTER, CellMap.fromCell("qwerty", Keys.PERIOD))
    }

    @Test fun editsThatAreNotInForceMoveNoCell() {
        // no Backspace would be left: the keyboard ignores the edit (FnKeys.apply), so no cell moves either
        FnKeys.publish("{\"v\":1,\"k\":{\"delete\":{\"a\":\"$clipboard\"},\"shift\":{\"a\":\"comma\"}}}")
        assertTrue(FnKeys.cells().isEmpty()); assertTrue(!CellMap.active("qwerty"))
    }

    @Test fun aLabelOnlyEditMovesNoCell() {
        FnKeys.publish("{\"v\":1,\"k\":{\"comma\":{\"t\":\"X\"},\"shift\":{\"t\":\"UP\"}}}")
        assertTrue(FnKeys.cells().isEmpty())
    }

    @Test fun theCommaCellKeepsItsLearnedAimWhateverKeyStandsInIt() {
        val g = testGeometry()
        val stock = StatsStore(); learn(stock, g, Keys.COMMA, Keys.PERIOD)
        val before = OffsetBuilder.build(stock, g)
        FnKeys.publish(swapCommaPeriod)
        val gs = swapped(g, Keys.COMMA, Keys.PERIOD)  // the key in the comma cell types a period now
        val after = OffsetBuilder.build(stock, gs)    // the statistics of the stock keyboard, read for the edited one
        assertNotNull(before[Keys.COMMA], "the fixture learned the comma cell")
        assertEquals(before[Keys.COMMA]!!.y, after[Keys.PERIOD]!!.y); assertEquals(before[Keys.COMMA]!!.x, after[Keys.PERIOD]!!.x)
        assertEquals(before[Keys.PERIOD]!!.y, after[Keys.COMMA]!!.y); assertEquals(before[Keys.PERIOD]!!.x, after[Keys.COMMA]!!.x)
        assertEquals(before['a'.code]!!.x, after['a'.code]!!.x)
        assertNotEquals(before[Keys.COMMA]!!.y, before[Keys.PERIOD]!!.y, "the fixture learned two different aims")
    }

    @Test fun aSwapOfShiftAndBackspaceKeepsEachCellsData() {
        val g = testGeometry()
        val stock = StatsStore()
        feed(stock, g, Keys.SHIFT, 8f, 4f, 80); feed(stock, g, Keys.BACKSPACE, -7f, -3f, 80)
        val before = OffsetBuilder.build(stock, g)
        FnKeys.publish(swapShiftBackspace)
        val after = OffsetBuilder.build(stock, swapped(g, Keys.SHIFT, Keys.BACKSPACE))
        assertEquals(before[Keys.SHIFT]?.x, after[Keys.BACKSPACE]?.x); assertEquals(before[Keys.BACKSPACE]?.x, after[Keys.SHIFT]?.x)
        assertEquals(before[Keys.SHIFT]?.y, after[Keys.BACKSPACE]?.y); assertEquals(before[Keys.BACKSPACE]?.y, after[Keys.SHIFT]?.y)
    }

    @Test fun whatIsRecordedWhileTheEditIsInForceIsTheStoreOfTheStockKeyboard() {
        val g = testGeometry()
        val stock = StatsStore(); learn(stock, g, Keys.COMMA, Keys.PERIOD)
        FnKeys.publish(swapCommaPeriod)
        val gs = swapped(g, Keys.COMMA, Keys.PERIOD)
        val remapped = StatsStore(); learn(remapped, gs, Keys.PERIOD, Keys.COMMA) // the same thumb on the same cells: the key in the comma cell types a period now
        assertEquals(dump(stock), dump(remapped))
    }

    @Test fun anEditAndItsUndoLeaveTheStoreByteIdentical() {
        val g = testGeometry()
        val s = StatsStore(); learn(s, g, Keys.COMMA, Keys.PERIOD)
        val before = dump(s)
        val rowsBefore = OffsetBuilder.build(s, g).rows().map { Triple(it.code, it.offsetX, it.offsetY) }
        FnKeys.publish(swapCommaPeriod)
        OffsetBuilder.build(s, swapped(g, Keys.COMMA, Keys.PERIOD)) // reading while edited writes nothing
        FnKeys.publish(null)
        assertEquals(before, dump(s))
        assertEquals(rowsBefore, OffsetBuilder.build(s, g).rows().map { Triple(it.code, it.offsetX, it.offsetY) })
    }

    @Test fun tapsRecordedUnderTheEditAreKeptWhenItIsUndone() {
        val g = testGeometry()
        val s = StatsStore(); learn(s, g, Keys.COMMA, Keys.PERIOD)
        FnKeys.publish(swapCommaPeriod)
        feed(s, swapped(g, Keys.COMMA, Keys.PERIOD), Keys.PERIOD, 4f, -9f, 20) // more taps in the comma cell, typed as a period
        FnKeys.publish(null)
        val plain = StatsStore(); learn(plain, g, Keys.COMMA, Keys.PERIOD); feed(plain, g, Keys.COMMA, 4f, -9f, 20)
        assertEquals(dump(plain), dump(s))
    }
}
