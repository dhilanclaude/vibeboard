// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.decode.KeyDecision
import java.nio.ByteBuffer
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The learner's gamma statistics belong to one version of the key decision's touch term (KeyDecision.VERSION): another version's are dropped. */
class GammaVersionTest {
    @BeforeTest fun setUp() { VbLearner.model.clear() }
    @AfterTest fun tearDown() { VbLearner.model.clear() }

    private fun learn(): ByteArray {
        val m = VbLearner.model; val r = Random(3)
        repeat(800) { m.gamma.observe(r.nextDouble(-2.0, 2.0), r.nextDouble(-3.0, 3.0), r.nextInt(4) == 0, r.nextBoolean()) }
        assertTrue(m.gamma.taps == 800L && m.gamma.sums.nEff > 0.0)
        return m.encode()
    }

    @Test fun sameVersionIsKept() {
        val m = VbLearner.model
        val bytes = learn(); val taps = m.gamma.taps; val est = m.gamma.estimate(); val resets = m.gammaResets
        m.clear(); assertTrue(m.mergeOlder(bytes))
        assertEquals(taps, m.gamma.taps); assertEquals(est, m.gamma.estimate(), 1e-12); assertEquals(resets, m.gammaResets)
    }

    @Test fun anotherVersionIsDropped() {
        val m = VbLearner.model
        val bytes = learn(); val resets = m.gammaResets
        val other = bytes.copyOf(); ByteBuffer.wrap(other).putInt(other.size - 4, KeyDecision.VERSION + 1)
        m.clear(); assertTrue(m.mergeOlder(other))
        assertEquals(0L, m.gamma.taps); assertEquals(0.0, m.gamma.sums.nEff, 0.0); assertEquals(m.gamma.g0, m.gamma.applied, 0.0); assertEquals(resets + 1, m.gammaResets)
        // the same with an older version number
        ByteBuffer.wrap(other).putInt(other.size - 4, KeyDecision.VERSION - 1)
        m.clear(); assertTrue(m.mergeOlder(other)); assertEquals(0L, m.gamma.taps); assertEquals(resets + 2, m.gammaResets)
    }

    @Test fun aCopyWithoutAVersionIsDroppedToo() {
        val m = VbLearner.model
        val bytes = learn(); val resets = m.gammaResets
        val legacy = bytes.copyOf(bytes.size - 4)   // as written before the version existed
        m.clear(); assertTrue(m.mergeOlder(legacy))
        assertEquals(0L, m.gamma.taps); assertEquals(resets + 1, m.gammaResets)
    }

    @Test fun statisticsGatheredNowAreNotAddedToTheirOlderCopies() {
        val m = VbLearner.model
        val bytes = learn()
        val other = bytes.copyOf(); ByteBuffer.wrap(other).putInt(other.size - 4, KeyDecision.VERSION + 1)
        val taps = m.gamma.taps
        assertTrue(m.mergeOlder(other))   // while we already have statistics of this version
        assertEquals(taps, m.gamma.taps)
    }
}
