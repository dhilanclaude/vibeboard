// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.settings.oldDefaults
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Context-aware key targets on the real keyboard and its real key detector, with a fake prior (synthetic numbers). */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyPriorsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init {
        ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyPriors.enabled = true
        latinIME.prefs().edit { oldDefaults(); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }   // written for the defaults before generation 1
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true   // startField read the (absent) preference: the default, off
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT }

    private val kb: Keyboard get() = ks.keyboard!!
    private fun key(c: Char): Key = kb.getKey(c.code)!!
    private fun detector(): KeyDetector = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
    private fun geometry() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    private fun weighted(code: Int, p: Double): KeyPrior {
        // the engine's flat component with weight 1 - p, and p on the one code: what KeyPrior.mix gives for a single next letter
        val flat = KeyPrior.flat(KeyPriorParams())
        val probs = DoubleArray(KeyPrior.CODES.size) { i -> (1 - p) * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) p else 0.0 }
        return KeyPrior(probs, 1 - p, 1)
    }

    private fun snapshot(prior: KeyPrior, state: Long = KeyPriors.currentState()): KeyPriors.Snapshot {
        val kg = geometry()
        return KeyPriors.Snapshot(state, VbTouch.geometryFor(kb)!!.profile.signature, prior, TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0), kg)
    }

    /** a point just inside r's cell, next to e */
    private fun border(): Pair<Int, Int> { val r = key('r'); return Pair(r.hitBox.left + 2, r.hitBox.centerY()) }

    @Test fun aBorderTapGoesToTheLikelyKey() {
        val d = detector()
        val (x, y) = border()
        assertSame(key('r'), d.detectStockHitKey(x, y))
        KeyPriors.publishForTest(snapshot(weighted('e'.code, 0.95)))
        d.vbRefresh()
        assertSame(key('e'), d.detectHitKey(x, y))
        assertSame(key('e'), d.detectHitKey(x + 1, y), "a small move keeps the decision of the touch")
        // the same tap with a prior for r stays r
        KeyPriors.publishForTest(snapshot(weighted('r'.code, 0.95)))
        d.vbRefresh()
        assertSame(key('r'), d.detectHitKey(x, y))
        KeyPriors.oldRule = false
    }

    @Test fun aCentreTapNeverFlips() {
        val d = detector()
        KeyPriors.publishForTest(snapshot(weighted('e'.code, 0.999)))
        val r = key('r')
        for (dx in listOf(-r.width / 5, 0, r.width / 5)) for (dy in listOf(-r.height / 5, 0, r.height / 5)) {
            d.vbRefresh()
            assertSame(r, d.detectHitKey(r.hitBox.centerX() + dx, r.hitBox.centerY() + dy))
        }
    }

    @Test fun aStaleSnapshotIsIgnored() {
        val d = detector()
        val (x, y) = border()
        KeyPriors.publishForTest(snapshot(weighted('e'.code, 0.95)))
        KeyPriors.invalidate()                          // the composing state moved on: the snapshot was for the state before
        d.vbRefresh()
        assertSame(key('r'), d.detectHitKey(x, y))
        KeyPriors.oldRule = false
    }

    @Test fun onlyTheSnapshotOfTheCurrentStateIsUsed() {
        val d = detector()                              // sets the shown keyboard: the prior at a word start uses its geometry
        val (x, y) = border()
        var answer: KeyPrior? = weighted('e'.code, 0.95)
        KeyPriors.runner = { it.run() }
        KeyPriors.compute = { r -> answer?.let { snapshot(it, r.stateId) } }
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        assertEquals(KeyPriors.currentState(), KeyPriors.latest()!!.stateId)
        d.vbRefresh()
        assertSame(key('e'), d.detectHitKey(x, y))
        answer = null                                   // the next state's prior is not ready (yet)
        KeyPriors.stateChanged("", arrayOf("have"))
        d.vbRefresh()
        assertSame(key('r'), d.detectHitKey(x, y), "the earlier snapshot belongs to an earlier state")
    }

    @Test fun aSecondFingerGetsNoPrior() {
        val d = detector()
        val (x, y) = border()
        KeyPriors.publishForTest(snapshot(weighted('e'.code, 0.95)))
        d.vbRefresh()
        d.vbOtherFinger()
        assertSame(key('r'), d.detectHitKey(x, y))
        KeyPriors.oldRule = false
    }

    @Test fun withThePreferenceOffTheDetectionIsTodaysExactly() {
        HitEngine.install(HitEngineTestTables.table(kb, 'f' to (20f to 0f), 'g' to (-20f to 10f)))
        KeyPriors.publishForTest(snapshot(weighted('e'.code, 0.95)))
        KeyPriors.enabled = false
        val d = detector(); d.vbRefresh()
        val hit = HitEngine.keyHitFor(kb)!!
        for (y in -4 until kb.mOccupiedHeight + 4 step 3) for (x in -4 until kb.mOccupiedWidth + 4 step 3) {
            val stock = d.detectStockHitKey(x, y) ?: continue
            d.vbRefresh()
            assertSame(hit.detect(x, y, stock), d.detectHitKey(x, y), "($x,$y)")
        }
    }

    @Test fun incognitoGivesNoPrior() {
        val d = detector()
        val (x, y) = border()
        KeyPriors.publishForTest(snapshot(weighted('e'.code, 0.95)))
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        VbCollect.refreshConfig(latinIME)
        assertTrue(!KeyPriors.wanted())
        d.vbRefresh()
        assertSame(key('r'), d.detectHitKey(x, y))
        KeyPriors.oldRule = false
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.refreshConfig(latinIME)
    }

    @Test fun anExceptionInThePriorMeansTheDecisionWithoutIt() {
        val d = detector()
        val (x, y) = border()
        // a touch model without keys throws inside the guard (the rule before the single decision function: the function itself does not read the touch model's keys)
        KeyPriors.oldRule = true
        val kg = geometry()
        val broken = weighted('e'.code, 0.95)
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), VbTouch.geometryFor(kb)!!.profile.signature, broken,
            TouchModel(kg, emptyList(), 0.0, 3.0, 0.002), kg))
        d.vbRefresh()
        assertSame(key('r'), d.detectHitKey(x, y))
        KeyPriors.oldRule = false
    }
}

/** the offsets tables of HitEngineTest, shared */
object HitEngineTestTables {
    fun table(kb: Keyboard, vararg moved: Pair<Char, Pair<Float, Float>>): OffsetTable {
        val m = moved.associate { it.first.code to it.second }
        val g = VbTouch.geometryFor(kb)!!
        return OffsetTable(g.profile.signature, g.keyTable().map { k -> KeyOffset(k.code, m[k.code]?.first ?: 0f, m[k.code]?.second ?: 0f, 0) }, emptyList())
    }
}
