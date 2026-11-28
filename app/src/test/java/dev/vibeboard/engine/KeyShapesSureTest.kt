// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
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
import kotlin.test.assertTrue

/**
 * The key shapes in a state with a prior sure of one letter (the state of the reports: one region drawn over a, s, d and z in Protected): every letter
 * that keeps taps at its center has its own region in the map the shapes are traced from, and the drawn lines separate it from the sure letter's region.
 * Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyShapesSureTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard(); ShadowInputMethodService.reset(); VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }
    @AfterTest fun after() { ContextWeight.setCustom(null); KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyPriors.mode = TapMode.PROTECTED; KeyViz.resetForTest(); HitEngine.reset() }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private fun sure(code: Int, p: Double) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) p else (1 - p) / KeyPrior.CODES.size }, 0.0, 1)

    @Test fun everyKeptCenterHasItsRegionAndALineAroundIt() {
        val problems = ArrayList<String>(); var states = 0
        for (mode in listOf(TapMode.PROTECTED, TapMode.BALANCED)) for (g in listOf<Double?>(null, 1.2)) for (c in "sevh") for (narrow in listOf(true, false)) for (p in listOf(0.99, 0.9999)) {
            KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyPriors.setMode(mode); ContextWeight.setCustom(g)
            val touch = if (narrow) TouchModel.simple(kg, 0.15, tailWeight = 0.04, tailScale = 3.0, slip = 0.015) else TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
            KeyPriors.setTouchForTest(sig, touch)
            val snap = KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure(c.code, p), touch, kg)
            KeyPriors.publishForTest(snap)
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            val hit = HitEngine.keyHitFor(kb)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val exact = KeyViz.labels(kb, d.getTouchX(0), d.getTouchY(0), hit, snap, w, h)
            val fast = KeyViz.borders(kb, d.getTouchX(0), d.getTouchY(0), hit, snap, w, h)
            val keys = KeyViz.keysOf(kb); val sureIdx = keys.indexOfFirst { it.code == c.code } + 1
            states++
            for ((i, k) in keys.withIndex()) {
                if (k.code !in 'a'.code..'z'.code || k.code == c.code) continue
                val cx = k.x + k.width / 2; val cy = k.y + k.height / 2
                d.vbRefresh(); val tapped = d.detectHitKey(cx, cy)?.code
                val inMap = exact.grid[cy * w + cx]
                val pairs = fast.lines.count { (it.a == i + 1 && it.b == sureIdx) || (it.b == i + 1 && it.a == sureIdx) }
                val touchN = (0 until w * h).count { q -> exact.grid[q] == i + 1 && ((q % w + 1 < w && exact.grid[q + 1] == sureIdx) || (q + w < w * h && exact.grid[q + w] == sureIdx)) }
                val touches = touchN >= 6
                val tag = "$mode gamma ${g ?: "default"} sure '$c' $p narrow $narrow: '${k.code.toChar()}'"
                if (tapped == k.code && inMap != i + 1) problems += "$tag: a tap at its center gives it, the map has label $inMap there"
                if (touches && pairs == 0) problems += "$tag: its region meets '$c' along $touchN px in the exact map, no line between them"
                if (tapped != k.code) problems += "$tag: a tap at its center gives '${tapped?.toChar()}'"
            }
        }
        println("KEYSHAPESSURE $states states, ${problems.size} problems" + problems.take(30).joinToString("") { "\n  $it" })
        assertTrue(problems.isEmpty(), problems.take(15).joinToString("\n"))
    }

    @Test fun theShapesAreRedrawnWhenTheRuleChangesUnderTheSamePrior() {
        // a picture made in Free was kept after a switch to Protected (or a new context weight) while the prior stayed the same: the reuse check now includes the rule
        KeyPriors.setMode(TapMode.FREE); val free = KeyViz.ruleKey()
        KeyPriors.setMode(TapMode.PROTECTED); val prot = KeyViz.ruleKey()
        ContextWeight.setCustom(1.3); val custom = KeyViz.ruleKey()
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED); val held = KeyViz.ruleKey(); KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        assertTrue(setOf(free, prot, custom, held).size == 4, "$free $prot $custom $held")
    }

    @Test fun coveredKeysAreTheOnesWhoseMiddleAnotherKeyHas() {
        // Free with a sure prior at gamma 1.2 covers neighbors (their labels are dimmed); Balanced covers none; no prior covers none
        val touch = TouchModel.simple(kg, 0.22, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setTouchForTest(sig, touch); ContextWeight.setCustom(1.2)
        val snap = KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure('s'.code, 0.9999), touch, kg)
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        KeyPriors.setMode(TapMode.FREE)
        val free = KeyLabels.coveredOf(kb, snap.field(TapMode.FREE), d.getTouchX(0), d.getTouchY(0))
        val bal = KeyLabels.coveredOf(kb, snap.field(TapMode.BALANCED), d.getTouchX(0), d.getTouchY(0))
        println("KEYSHAPESSURE covered with a sure s at gamma 1.2: Free ${free.map { it.toChar() }}, Balanced ${bal.map { it.toChar() }}")
        assertTrue(free.isNotEmpty() && 's'.code !in free); assertTrue(bal.isEmpty())
    }
}
