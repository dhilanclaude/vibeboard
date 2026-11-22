// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TestKb
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The three settings of the space bar's top edge (`vb_space_edge`): off, cautious (the guard as before), bold (a narrower guard). */
class SpaceEdgeModeTest {
    private val g = testGeometry(barWidth = 6 * TestKb.P)
    private val p = TestKb.P

    /** Space taps land well above the bar's centre, none above its printed edge; letters above land per the usual spreads (a synthetic typist) */
    private fun stats(): StatsStore {
        val s = StatsStore()
        feedNormal(s, g, Keys.SPACE, 1.375f * p, -0.358f * p, 1.0f * p, 0.144f * p, 1700, 1, minDy = -TestKb.ROW_H / 2)
        for ((c, m) in mapOf('c' to -0.40f, 'v' to -0.35f, 'b' to -0.06f, 'n' to -0.17f, 'm' to -0.21f)) feedNormal(s, g, c.code, 0f, m * p, 0.25f * p, 0.24f * p, 150, c.code.toLong())
        return s
    }

    private fun table(mode: SpaceEdgeMode) = OffsetBuilder.build(stats(), g, OffsetBuilder.Params(space = mode.params()))
    private fun edges(t: OffsetTable) = "cvbnm".associate { it to t[it.code]!!.spaceEdge }

    @Test fun offIsThePrintedRectangle() {
        val t = table(SpaceEdgeMode.OFF)
        assertTrue(edges(t).values.all { it == 0f }, "no column moves: ${edges(t)}")
        assertTrue(t.rows().all { it.spaceEdge == 0f })
        // the letters' own offsets are the same as in the other modes
        val c = table(SpaceEdgeMode.CAUTIOUS)
        for (k in "cvbnm") assertEquals(c[k.code]!!.y, t[k.code]!!.y); 
    }

    @Test fun cautiousIsTheBehaviourOfBefore() {
        // the default parameters are the cautious ones, and the guard is the shipped 4.5 spreads
        assertEquals(SpaceParams.TAIL_K, 4.5)
        val shipped = OffsetBuilder.build(stats(), g)
        val cautious = table(SpaceEdgeMode.CAUTIOUS)
        for (c in "cvbnm") assertEquals(shipped[c.code]!!.spaceEdge, cautious[c.code]!!.spaceEdge, "$c")
        // with letters this wide the guard leaves next to no room (see SpaceEdgeTest)
        for (c in "cvbnm") assertTrue(cautious[c.code]!!.spaceEdge < 0.05f * p, "$c")
    }

    @Test fun boldMovesTheEdgeWhereCautiousDoesNot() {
        val cautious = edges(table(SpaceEdgeMode.CAUTIOUS)); val bold = edges(table(SpaceEdgeMode.BOLD))
        println("SPACEEDGE modes: cautious $cautious bold $bold")
        assertEquals(2.0, SpaceParams.TAIL_K_BOLD)
        for (c in "cvbnm") assertTrue(bold.getValue(c) >= cautious.getValue(c), "$c")
        // the columns that see Space taps (b, n) move clearly, and by no more than the largest shift
        for (c in "bn") assertTrue(bold.getValue(c) > 0.1f * p && cautious.getValue(c) < 0.05f * p, "$c")
        assertTrue(bold.values.all { it <= 0.30f * p + 0.5f })
    }

    @Test fun theSettingNamesRoundTripAndTheOldSwitchMapsToOff() {
        for (m in SpaceEdgeMode.entries) { assertEquals(m, SpaceEdgeMode.of(m.pref)); assertEquals(m, SpaceEdgeMode.ofIndex(m.index)) }
        assertEquals(SpaceEdgeMode.BOLD, SpaceEdgeMode.of(null)); assertEquals(SpaceEdgeMode.BOLD, SpaceEdgeMode.of("nonsense"))
        assertEquals("bold", HitEngine.SPACE_DEFAULT); assertEquals(SpaceEdgeMode.BOLD, SpaceEdgeMode.DEFAULT); assertEquals(SpaceEdgeMode.BOLD, HitEngine.spaceMode)
        assertEquals(SpaceEdgeMode.BOLD, HitEngine.spaceModeOf(null, null))
        assertEquals(SpaceEdgeMode.OFF, HitEngine.spaceModeOf(null, false))          // the earlier switch was turned off
        assertEquals(SpaceEdgeMode.BOLD, HitEngine.spaceModeOf(null, true))
        assertEquals(SpaceEdgeMode.CAUTIOUS, HitEngine.spaceModeOf("cautious", false))   // the new choice wins
        val before = HitEngine.spaceMode
        try {
            HitEngine.setSpaceMode(SpaceEdgeMode.BOLD); assertTrue(HitEngine.spaceEnabled)
            HitEngine.setSpaceMode(SpaceEdgeMode.OFF); assertTrue(!HitEngine.spaceEnabled)
        } finally { HitEngine.setSpaceMode(before) }
    }
}
