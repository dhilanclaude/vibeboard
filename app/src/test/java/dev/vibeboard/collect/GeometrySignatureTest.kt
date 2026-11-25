// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A profile is the actual key geometry: when any key moves or changes size, statistics start a new profile. */
class GeometrySignatureTest {
    private fun cell(code: Int, x: Float, y: Float, w: Float = 108f, h: Float = 140f) = KeyCell(code, x, y, w, h)
    private val table = listOf(cell('a'.code, 108f, 210f), cell('s'.code, 216f, 210f), cell('.'.code, 756f, 490f, 216f), cell(' '.code, 540f, 490f, 540f))

    private fun geometry(t: List<KeyCell>, layout: String = "qwerty"): KeyGeometry {
        val sig = GeometrySignature.of(t)
        return KeyGeometry(Profile.of(false, 1080, 560, 108f, 140f, layout, signature = sig), t.associate { it.code to floatArrayOf(it.cx, it.cy, it.width, it.height) })
    }

    @Test fun signatureIsStableAndIndependentOfOrder() {
        val s = GeometrySignature.of(table)
        assertEquals(16, s.length); assertTrue(s.all { it in "0123456789abcdef" })
        assertEquals(s, GeometrySignature.of(table))
        assertEquals(s, GeometrySignature.of(table.reversed()))
    }

    @Test fun anyMovedOrResizedKeyChangesIt() {
        val s = GeometrySignature.of(table)
        assertNotEquals(s, GeometrySignature.of(table.map { if (it.code == '.'.code) cell(it.code, it.cx + 54f, it.cy, it.width + 108f) else it }))   // the period key gets wider
        assertNotEquals(s, GeometrySignature.of(table.map { if (it.code == 'a'.code) cell(it.code, it.cx + 1f, it.cy) else it }))                    // one pixel
        assertNotEquals(s, GeometrySignature.of(table.map { if (it.code == 'a'.code) cell(it.code, it.cx, it.cy, h = 141f) else it }))
        assertNotEquals(s, GeometrySignature.of(table + cell('d'.code, 324f, 210f)))
        assertEquals(s, GeometrySignature.of(table.map { cell(it.code, it.cx + 0.3f, it.cy - 0.3f, it.width, it.height) })) // sub-pixel noise is not a new geometry
    }

    @Test fun theStatisticsStoreStartsANewProfileWhenTheGeometryChanges() {
        val stats = StatsStore()
        val a = geometry(table)
        val wider = geometry(table.map { if (it.code == '.'.code) cell(it.code, it.cx + 54f, it.cy, it.width + 108f) else it })
        assertEquals(0, stats.profileId(a)); assertEquals(0, stats.profileId(geometry(table)))     // same geometry: the same profile
        assertEquals(1, stats.profileId(wider))
        assertEquals(2, stats.profiles.size)
        assertEquals(table.map { it.code }.sorted(), stats.keyTables[0]!!.map { it.code }.sorted())
        assertEquals(756f, stats.keyTables[0]!!.first { it.code == '.'.code }.cx); assertEquals(810f, stats.keyTables[1]!!.first { it.code == '.'.code }.cx)
    }

    @Test fun tapsFallIntoTheCellsOfTheirOwnProfile() {
        val stats = StatsStore()
        for ((i, g) in listOf(geometry(table), geometry(table.map { if (it.code == '.'.code) cell(it.code, 810f, it.cy, 324f) else it })).withIndex()) {
            val t = Tap('.'.code, 800f, 490f, 1000L + i * 5000, g); t.upMs = t.downMs + 60
            stats.addSpecialTap(t, 202647)
        }
        val perProfile = stats.cells.entries.filter { it.key.target == '.'.code }.associate { it.key.profile to it.value }
        assertEquals(setOf(0, 1), perProfile.keys)
        // the same touch is 44 px right of the center in one profile and 10 px left of it in the other
        assertTrue(perProfile[0]!!.v[TouchCell.SDX] > 0 && perProfile[1]!!.v[TouchCell.SDX] < 0)
    }

    @Test fun mergeKeepsTheTables() {
        val a = StatsStore(); a.profileId(geometry(table))
        val b = StatsStore(); b.profileId(geometry(table.map { if (it.code == 'a'.code) cell(it.code, 100f, 210f) else it })); b.profileId(geometry(table))
        a.merge(b)
        assertEquals(2, a.profiles.size)
        assertEquals(setOf(0, 1), a.keyTables.keys)
        assertEquals(100f, a.keyTables[1]!!.first { it.code == 'a'.code }.cx)
    }
}
