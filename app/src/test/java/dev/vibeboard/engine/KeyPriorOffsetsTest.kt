// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The decision function's learned offsets reach every snapshot a touch can use: the one computed for its state, and the one published from a prior
 * computed ahead or kept (a new snapshot object made from an earlier one) with the table that is installed at that moment, however old the kept prior
 * is (synthetic numbers only).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyPriorOffsetsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val g = TestKb.geometry
    private val sig = g.profile.signature
    private val kg = ShadowTouch.keyboardGeometry(g)
    private val touch = TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0)
    private val jobs = ArrayDeque<Runnable>()
    private val taps = ArrayList<Tap>()
    private var typed = ""
    private val words = arrayListOf("we")

    private fun table(dy: Float) = OffsetTable(sig, kg.keys.map { KeyOffset(it.code, 0f, if (Character.isLetter(it.code)) dy else 0f, 50) }, emptyList())

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset(); VbCollect.data()!!.clear()
        KeyPriors.resetForTest(); LiveDecoder.reset(); HitEngine.reset(); HitEngine.enabled = true
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true; KeyPriors.setMode(TapMode.FREE)
        KeyPriors.setShownForTest(g)
        KeyPriors.runner = { jobs.addLast(it) }
        KeyPriors.tapsOf = { t -> if (t.length == taps.size) ArrayList(taps) else null }
        // what the live computation does with the table: the offsets of the table installed when it runs
        KeyPriors.compute = { r ->
            val n = KeyPrior.CODES.size
            KeyPriors.Snapshot(r.stateId, sig, KeyPrior(DoubleArray(n) { 1.0 / n }, 1.0, r.taps.size), touch, kg, ahead = r.ahead, offsets = HitEngine.tableFor(sig))
        }
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; HitEngine.reset() }

    private fun runJobs() { while (jobs.isNotEmpty()) jobs.removeFirst().run() }
    private fun commit() = KeyPriors.stateChanged(typed, words.toTypedArray())
    private fun dyOf(s: KeyPriors.Snapshot, c: Char): Double {
        val k = kg.byCode[c.code]!!; return s.field(TapMode.FREE).centreOf(c.code)!![1] - k.cy
    }

    @Test fun aPriorPublishedFromOneComputedAheadKeepsTheOffsets() {
        HitEngine.install(table(7f))
        commit(); runJobs()
        assertNotNull(KeyPriors.latest()!!.offsets, "the snapshot computed for its own state")
        val t = TestKb.tap('c'.code, 0L)
        KeyPriors.touchDown(0, 'c'.code, t.x, t.y, t.downMs); runJobs()            // computed ahead for the state after c
        KeyPriors.touchUp(0); typed = "c"; taps.add(t); commit()
        val s = KeyPriors.latest()!!
        assertTrue(s.ahead, "published from the computation ahead")
        assertSame(HitEngine.tableFor(sig), s.offsets)
        assertEquals(7.0, dyOf(s, 'q'), 0.01, "the decision function's centre of q is the learned one")
    }

    @Test fun aKeptPriorTakesTheTableThatIsInstalledNow() {
        HitEngine.install(table(7f))
        commit(); runJobs()
        val t = TestKb.tap('c'.code, 0L)
        KeyPriors.touchDown(0, 'c'.code, t.x, t.y, t.downMs); runJobs()
        HitEngine.install(table(-5f))                                               // the regions were rebuilt while the prior was kept
        KeyPriors.touchUp(0); typed = "c"; taps.add(t); commit()
        val s = KeyPriors.latest()!!
        assertSame(HitEngine.tableFor(sig), s.offsets)
        assertEquals(-5.0, dyOf(s, 'q'), 0.01)
        HitEngine.enabled = false                                                   // regions off: no offsets in a snapshot made later from the kept one
        typed = ""; taps.clear(); commit(); runJobs()
        assertNull(KeyPriors.latest()!!.offsets)
    }
}
