// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.engine.ContextWeight
import dev.vibeboard.engine.HitEngine
import dev.vibeboard.engine.KeyLabels
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.KeyViz
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TapFieldParams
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
import java.util.Random
import kotlin.math.exp
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The comparison of key-target modes ([ModesShadow]): the background evaluation of a configuration gives exactly the key the live decision gives when
 * that configuration is the one in effect (the same taps replayed both ways, every mode and touch term, several context weights, random and sure
 * priors); the counters; nothing with the switch off; the cost per tap. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class ModesShadowTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); ModesShadow.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "protected") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        ContextWeight.setCustom(null)
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED; KeyPriors.touchTail = KeyPriors.DEFAULT_TOUCH_TAIL
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset(); ModesShadow.resetForTest()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    private fun idx(id: String) = ModesShadow.CONFIGS.indexOfFirst { it.id == id }

    /** a random prior: log-normal weights over the letters (spread [s]), a little on the rest */
    private fun randomPrior(r: Random, s: Double): KeyPrior = KeyPrior(DoubleArray(KeyPrior.CODES.size) { i ->
        val c = KeyPrior.CODES[i]; if (c in 'a'.code..'z'.code) exp(s * r.nextGaussian()) else 0.05 }.let { a -> val t = a.sum(); DoubleArray(a.size) { a[it] / t } }, 0.0, 1)
    private fun sure(code: Int) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.9999 else 0.0 }, 0.0, 1)

    /** points on a grid over the letter keys and the space bar where the printed cell (the stock key) is a candidate key of the keyboard */
    private fun points(step: Int): List<IntArray> {
        val out = ArrayList<IntArray>()
        for (k in kb.sortedKeys) {
            if (!(k.code in 'a'.code..'z'.code || k.code == 32)) continue
            var y = k.y + step / 2
            while (y < k.y + k.height) { var x = k.x + step / 2; while (x < k.x + k.width) { out += intArrayOf(x, y, k.code); x += step }; y += step }
        }
        return out
    }

    @Test fun theShadowOfEachConfigurationIsTheLiveDecisionWhenItActs() {
        val r = Random(20261129)
        val pts = points(9)
        val touch = TouchModel.simple(kg, 0.24, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        // the configurations that can be in effect (Balanced only at the cap the app uses)
        val live = ModesShadow.CONFIGS.indices.filter { val c = ModesShadow.CONFIGS[it]; c.cap.isNaN() || c.cap == TapFieldParams.BALANCED_CAP }
        var n = 0; var moved = 0; val bad = ArrayList<String>()
        for (g in listOf<Double?>(null, 1.2, 2.0)) for (pi in 0 until 6) {
            ContextWeight.setCustom(g)
            val prior = if (pi < 4) randomPrior(r, 1.0 + pi) else sure("ae"[pi - 4].code)
            KeyPriors.setTouchForTest(sig, touch)
            for (c in live) {
                val cfg = ModesShadow.CONFIGS[c]
                // live: the configuration in effect, through the key detector
                KeyPriors.resetForTest(); KeyPriors.setMode(cfg.mode); KeyPriors.touchTail = cfg.tail; KeyPriors.setTouchForTest(sig, touch)
                val snap = KeyPriors.Snapshot(KeyPriors.currentState(), sig, prior, touch, kg)
                KeyPriors.publishForTest(snap)
                val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
                val liveKeys = pts.map { p -> d.vbRefresh(); d.detectHitKey(p[0], p[1])?.code ?: Int.MIN_VALUE }
                // shadow: another configuration in effect, the same snapshot and taps
                val other = live.first { it != c && ModesShadow.CONFIGS[it].mode != cfg.mode }
                val oc = ModesShadow.CONFIGS[other]
                KeyPriors.setMode(oc.mode); KeyPriors.touchTail = oc.tail
                assertEquals(other, ModesShadow.acting())
                for ((i, p) in pts.withIndex()) {
                    val j = ModesShadow.Job(snap, null, p[0].toDouble(), p[1].toDouble(), p[2], 'e'.code, false, liveKeys[i], other, KeyPriors.fieldParams(oc.mode), 0, StatsStore(), 0)
                    val res = ModesShadow.evaluate(j)!!
                    n++
                    if (res.keys[c] != p[2]) moved++
                    if (res.keys[c] != liveKeys[i]) bad += "${cfg.id} gamma ${g ?: "default"} prior $pi at ${p[0]},${p[1]} (printed '${p[2].toChar()}'): live '${liveKeys[i].toChar()}', shadow '${res.keys[c].toChar()}'"
                }
            }
        }
        println("MODESSHADOW replay: $n taps, $moved moved off the printed key by the context, ${bad.size} differ from the live decision" + bad.take(10).joinToString("") { "\n  $it" })
        assertTrue(moved > n / 50, "the priors moved too few taps ($moved of $n) for the test to mean anything")
        assertTrue(bad.isEmpty(), "${bad.size} of $n shadow decisions differ from the live ones:\n" + bad.take(20).joinToString("\n"))
    }

    @Test fun theCapIsAParameter() {
        // Balanced at cap 5 and at cap 6 differ only in the cap; with a sure prior far beyond 6 nats some tap is decided differently
        val p5 = ModesShadow.CONFIGS[idx("balanced5_tail")]; val p6 = ModesShadow.CONFIGS[idx("balanced6_tail")]
        ContextWeight.setCustom(2.0)
        assertEquals(5.0, p5.params().capNats); assertEquals(6.0, p6.params().capNats)
        assertEquals(p5.params().gamma, p6.params().gamma); assertEquals(p5.params().taper, p6.params().taper); assertEquals(p5.params().tailWeight, p6.params().tailWeight)
        val touch = TouchModel.simple(kg, 0.24, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setMode(TapMode.FREE); KeyPriors.touchTail = false
        val snap = KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure('e'.code), touch, kg)
        var diff = 0
        for (p in points(5)) {
            val res = ModesShadow.evaluate(ModesShadow.Job(snap, null, p[0].toDouble(), p[1].toDouble(), p[2], 'e'.code, false, p[2], idx("free_gauss"), KeyPriors.fieldParams(TapMode.FREE), 0, StatsStore(), 0))!!
            if (res.keys[idx("balanced5_tail")] != res.keys[idx("balanced6_tail")]) diff++
        }
        println("MODESSHADOW cap 5 against 6, sure prior, gamma 2: $diff grid points decided differently")
        assertTrue(diff > 0)
    }

    @Test fun counters() {
        val a = idx("free_gauss"); val b5t = idx("balanced5_tail"); val pt = idx("protected_tail")
        val store = StatsStore()
        val snap = KeyPriors.Snapshot(0, sig, sure('e'.code), TouchModel.simple(kg, 0.24), kg)
        val keys = IntArray(ModesShadow.CONFIGS.size) { 'w'.code }   // everything gives w
        keys[b5t] = 'e'.code; keys[pt] = 'q'.code
        val j = ModesShadow.Job(snap, null, 0.0, 0.0, 'e'.code, 'e'.code, true, 'w'.code, a, KeyPriors.fieldParams(TapMode.FREE), 7, store, 0)
        val got = HashMap<String, Int>()
        ModesShadow.tally(j, ModesShadow.Result(keys, central = true)) { got[it] = (got[it] ?: 0) + 1 }
        val p = "modes.free_gauss."
        assertEquals(1, got[p + "taps"]); assertEquals(null, got[p + "replay_differs"])
        assertEquals(1, got[p + "balanced5_tail.differs"]); assertEquals(1, got[p + "balanced5_tail.cfg_right"]); assertEquals(null, got[p + "balanced5_tail.act_right"])
        assertEquals(1, got[p + "protected_tail.differs"]); assertEquals(null, got[p + "protected_tail.cfg_right"]); assertEquals(null, got[p + "protected_tail.act_right"])
        assertEquals(null, got[p + "free_gauss.differs"])
        // the label is the printed key, the tap central: every configuration that did not give e lost a center
        assertEquals(1, got[p + "free_gauss.center_lost"]); assertEquals(null, got[p + "balanced5_tail.center_lost"]); assertEquals(1, got[p + "protected_tail.center_lost"])
        assertEquals(1, got[p + "pair.balanced5_tail~free_gauss.differs"]); assertEquals(1, got[p + "pair.balanced5_tail~free_gauss.a_right"])
        assertEquals(1, got[p + "pair.balanced5_tail~balanced6_tail.a_right"]); assertEquals(null, got[p + "pair.free_tail~free_gauss.differs"])
        // a replay that does not give the key the touch gave is counted
        val j2 = ModesShadow.Job(snap, null, 0.0, 0.0, 'e'.code, 'w'.code, false, 'q'.code, a, KeyPriors.fieldParams(TapMode.FREE), 7, store, 0)
        val got2 = HashMap<String, Int>()
        ModesShadow.tally(j2, ModesShadow.Result(keys, central = false)) { got2[it] = (got2[it] ?: 0) + 1 }
        assertEquals(1, got2[p + "replay_differs"]); assertEquals(1, got2[p + "balanced5_tail.act_right"]); assertEquals(null, got2[p + "free_gauss.center_lost"])
    }

    private fun tapAt(x: Int, y: Int, code: Int, snap: KeyPriors.Snapshot): Tap = Tap(code, x.toFloat(), y.toFloat(), 0L, VbTouch.geometryFor(kb)!!).also {
        it.priorSnap = snap; it.priorState = KeyPriors.READY_SAME; it.stockCode = code
    }

    @Test fun offRecordsNothingAndOnRecordsThroughTheStore() {
        val touch = TouchModel.simple(kg, 0.24, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setMode(TapMode.FREE); KeyPriors.touchTail = false
        val snap = KeyPriors.Snapshot(KeyPriors.currentState(), sig, randomPrior(Random(3), 2.0), touch, kg)
        val k = kb.sortedKeys.first { it.code == 'g'.code }
        val store = StatsStore()
        ModesShadow.on = false; ModesShadow.inlineForTest = true
        ModesShadow.observe(tapAt(k.x + k.width / 2, k.y + k.height / 2, 'g'.code, snap), 'g'.code, true, store, 3)
        assertTrue(store.counterSums("modes.").isEmpty(), "switch off: ${store.counterSums("modes.")}")
        ModesShadow.on = true
        repeat(5) { ModesShadow.observe(tapAt(k.x + k.width / 2, k.y + k.height / 2, 'g'.code, snap), 'g'.code, it % 2 == 0, store, 3) }
        assertEquals(5L, store.counter(3, "modes.free_gauss.taps")); assertEquals(3L, store.counter(3, "modes.free_gauss.taps.plain"))
        // a tap without a usable prior is not evaluated
        ModesShadow.observe(tapAt(k.x, k.y, 'g'.code, snap).also { it.priorState = KeyPriors.NOT_READY }, 'g'.code, false, store, 3)
        assertEquals(5L, store.counter(3, "modes.free_gauss.taps"))
        // Off: no configuration is in effect, nothing is evaluated
        KeyPriors.setMode(TapMode.OFF)
        ModesShadow.observe(tapAt(k.x + k.width / 2, k.y + k.height / 2, 'g'.code, snap), 'g'.code, true, store, 3)
        assertEquals(5L, store.counterSums("modes.").filterKeys { it.endsWith(".taps") }.values.sum())
    }

    @Test fun eachConfigurationLearnsItsWeightInShadowAndTheExportCarriesIt() {
        val touch = TouchModel.simple(kg, 0.24, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setMode(TapMode.FREE); KeyPriors.touchTail = false
        val r = Random(11)
        val store = StatsStore()
        ModesShadow.on = true; ModesShadow.inlineForTest = true
        val letters = kb.sortedKeys.filter { it.code in 'a'.code..'z'.code }
        repeat(400) {
            val k = letters[r.nextInt(letters.size)]
            val snap = KeyPriors.Snapshot(KeyPriors.currentState(), sig, randomPrior(r, 2.0), touch, kg)
            val x = k.x + (k.width * (0.5 + 0.35 * r.nextGaussian())).toInt(); val y = k.y + (k.height * (0.5 + 0.3 * r.nextGaussian())).toInt()
            ModesShadow.observe(tapAt(x, y, k.code, snap), k.code, it % 3 != 0, store, 3, if (it % 3 != 0) 0 else 1)
        }
        val out = HashMap<String, String>()
        ModesShadow.exportMeta(out)
        println("MODESSHADOW export: " + out.entries.sortedBy { it.key }.joinToString("; ") { "${it.key}=${it.value}" })
        assertEquals("1", out["compare_modes"]); assertEquals("free_gauss", out["compare_modes_acting"])
        val blocks = out["compare_modes_learn"]!!.split(";")
        assertEquals(ModesShadow.CONFIGS.size, blocks.size)
        // every learner saw contested taps (field 7: taps)
        assertTrue(blocks.all { it.split(",")[6].toLong() > 0 }, out["compare_modes_learn"])
        assertEquals(ModesShadow.CONFIGS.size, out["compare_modes_gamma"]!!.split(",").size)
        // "Erase collected data" clears them
        ModesShadow.forget()
        val out2 = HashMap<String, String>(); ModesShadow.exportMeta(out2)
        assertTrue(out2["compare_modes_learn"]!!.split(";").all { it.split(",")[6] == "0" })
    }

    @Test fun costPerTap() {
        val r = Random(7)
        val touch = TouchModel.simple(kg, 0.24, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setMode(TapMode.FREE); KeyPriors.touchTail = false
        val pts = points(11)
        val snaps = (0 until 64).map { KeyPriors.Snapshot(it.toLong(), sig, randomPrior(r, 2.0), touch, kg).also { s -> s.field(TapMode.FREE, false) } }
        fun run(n: Int): Long {
            val t0 = System.nanoTime()
            for (i in 0 until n) {
                val p = pts[(i * 7919) % pts.size]
                ModesShadow.evaluate(ModesShadow.Job(snaps[i % snaps.size], null, p[0].toDouble(), p[1].toDouble(), p[2], p[2], false, p[2], idx("free_gauss"), KeyPriors.fieldParams(TapMode.FREE), 0, StatsStore(), 0))
            }
            return System.nanoTime() - t0
        }
        run(500)
        val n = 3000
        val scale = dev.vibeboard.testing.LoadScale.span()
        val us = run(n) / 1e3 / n
        println("MODESSHADOW cost: %.1f us per tap for %d configurations (JVM, this machine)".format(us, ModesShadow.CONFIGS.size))
        assertTrue(us < scale.bound(5000.0), "%.0f us per tap".format(us))
        // what the caller's (main) thread pays per labeled tap: the switch off (a check), and on (a copy into the queue; the evaluation runs on the thread)
        val k = kb.sortedKeys.first { it.code == 'g'.code }
        val tapsOn = (0 until 2000).map { tapAt(k.x + k.width / 2, k.y + k.height / 2, 'g'.code, snaps[it % snaps.size]) }
        val store = StatsStore()
        fun observeAll(): Double { val t0 = System.nanoTime(); for (t in tapsOn) ModesShadow.observe(t, 'g'.code, true, store, 1); return (System.nanoTime() - t0) / 1e3 / tapsOn.size }
        ModesShadow.on = false; observeAll(); val off = observeAll()
        ModesShadow.on = true; ModesShadow.inlineForTest = false
        observeAll(); ModesShadow.forget()
        val on = observeAll(); ModesShadow.forget(); ModesShadow.on = false
        println("MODESSHADOW caller's thread per labeled tap: switch off %.2f us, on %.2f us (queue copy; full queues drop and count)".format(off, on))
        dev.vibeboard.testing.LoadScale.bound(1.0).let { f -> assertTrue(off < 5.0 * f && on < 200.0 * f, "off %.2f us, on %.2f us (load factor %.2f)".format(off, on, f)) }
    }
}
