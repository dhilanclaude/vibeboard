// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.collect.CollectData
import dev.vibeboard.collect.TimingLog
import dev.vibeboard.collect.TuningLog
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.Cov2
import dev.vibeboard.engine.decode.KeyParams
import dev.vibeboard.engine.decode.TapMode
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
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Use my key centers in address fields": in a web-address field, on a layout that has no data of its own (the address layout's bottom row differs, so its
 * signature does), a tap gets the no-context function of the ordinary layout with the same letters (learned centers, the two widths, the space bar's edge); nothing
 * is recorded; Off and the switch keep the printed keys; password fields stay as they are. Synthetic numbers only: the ordinary layout is played by a second
 * signature with the same geometry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyUrlFieldTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val ordinary = "ordinary-layout"

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        drainBackground()   // the key-offset rebuild that the keyboard load starts runs on the collection thread and writes the statistics when it is done
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest()
        KeyPriors.urlField = false
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); remove(KeyPriors.URL_PREF) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }

    @AfterTest fun after() { FnKeys.resetForTest(); KeyPriors.urlField = false; KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset() }

    private fun drainBackground() { val l = java.util.concurrent.CountDownLatch(1); VbCollect.background { l.countDown() }; assertTrue(l.await(20, java.util.concurrent.TimeUnit.SECONDS), "the collection thread is idle") }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    private fun touch(): TouchModel = TouchModel(kg, kg.keys.map { KeyParams(it.code, 0.0, 0.0, Cov2(0.22 * 0.22, 0.0, 0.286 * 0.286), 50.0) }, 0.04, 3.0, 0.002)

    /** learned offsets up to 3 px and a space edge of 6 px, under the ordinary layout's signature */
    private fun table(rnd: Random) = OffsetTable(ordinary, kg.keys.map {
        val al = Character.isLetterOrDigit(it.code)
        KeyOffset(it.code, if (al) (rnd.nextInt(7) - 3).toFloat() else 0f, if (al) (rnd.nextInt(7) - 3).toFloat() else 0f, 50, if (Character.isLetter(it.code)) 6f else 0f)
    }, emptyList())

    /** the address layout is played by the current keyboard, which has no data of its own; the ordinary layout (same letters) is known under another signature */
    private fun setUp(mode: TapMode = TapMode.PROTECTED) {
        HitEngine.install(table(Random(5)))
        KeyPriors.setTouchForTest(sig, null)
        KeyPriors.setTouchForTest(ordinary, touch())
        KeyPriors.setMode(mode)
    }

    private fun static(x: Int, y: Int): Key? = KeyDetector.stockKeyAt(kb, x, y)

    @Test fun inAnAddressFieldATapGetsTheNoContextFunctionOfTheOrdinaryLayout() {
        setUp()
        assertNull(KeyPriors.aliasFor(kb), "not an address field: no alias")
        KeyPriors.urlField = true
        val al = assertNotNull(KeyPriors.aliasFor(kb))
        assertTrue(('a'.code..'z'.code).all { it in al.same }, "all 26 letters share their cell")
        val z = assertNotNull(KeyPriors.zeroField(ordinary))
        var n = 0; var changed = 0
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) {
            val st = static(x, y) ?: continue
            val a = KeyPriors.decideAlias(al, kb, x, y, st, st)
            n++
            if (a !== st) changed++
            val pc = VbTouch.mapKey(st.code)
            if (pc in al.same) assertEquals(KeyPriors.decideZero(z, kb, x, y, st, st, null).code, a.code, "pixel $x,$y: the same function with the context term zero")
            else assertTrue(a === st, "a key the ordinary layout does not have keeps its own taps")
        }
        assertTrue(changed > 0, "the learned centers move some touches ($changed of $n)")
    }

    @Test fun offAndTheSwitchLeaveThePrintedKeysAndOtherFieldsAreNotAddressFields() {
        setUp(TapMode.OFF); KeyPriors.urlField = true
        assertNull(KeyPriors.aliasFor(kb), "Off keeps the hit regions")
        setUp(TapMode.FREE); KeyPriors.urlField = true
        assertNotNull(KeyPriors.aliasFor(kb), "Free works too")
        // the field start sets the flag from the field's class and the switch
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }, Settings.getValues())
        assertTrue(KeyPriors.urlField, "an address field, switch on (default)")
        latinIME.prefs().edit { putBoolean(KeyPriors.URL_PREF, false) }
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }, Settings.getValues())
        assertFalse(KeyPriors.urlField, "switch off")
        latinIME.prefs().edit { putBoolean(KeyPriors.URL_PREF, true) }
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }, Settings.getValues())
        assertFalse(KeyPriors.urlField, "a password field stays as it is")
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        assertFalse(KeyPriors.urlField, "an ordinary field")
    }

    @Test fun nothingIsRecordedInAnAddressField() {
        setUp()
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }, Settings.getValues())
        assertTrue(KeyPriors.urlField)
        val data = VbCollect.data()!!
        drainBackground()
        fun stats() = CollectCodec.toText(CollectData(data.stats, TimingLog { 20779L }, TuningLog { 20779L }), mapOf("app_version" to "t"))
        val before = stats()
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        var n = 0
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) { d.vbRefresh(); d.detectHitKey(x, y); n++ }
        assertTrue(n > 100)
        assertEquals(before, stats(), "no tap, count or statistic was added by $n decisions")
        assertFalse(VbCollect.machinery(), "the machinery stays off there")
    }

    // ---- "Key targets over function keys" in an address field: the function keys lose their edges as in an ordinary field without context

    private fun isFn(k: Key) = FnKeys.kindOf(k.code) != null

    @Test fun withFunctionKeyTargetsTheFunctionKeysOfAnAddressFieldLoseTheirEdgesAsWithoutContext() {
        setUp(); KeyPriors.urlField = true
        val al = assertNotNull(KeyPriors.aliasFor(kb))
        val flat = KeyPriors.urlFnField(al.field)
        assertEquals(KeyPriors.PARAMS.let { dev.vibeboard.engine.decode.KeyPrior.flat(it).prob('e'.code) }, flat.prior!!.prob('e'.code), "the flat prior")
        assertTrue(flat === KeyPriors.urlFnField(al.field), "made once per function")
        fun all(): Map<Pair<Int, Int>, Key> {
            val out = HashMap<Pair<Int, Int>, Key>()
            for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) { val st = static(x, y) ?: continue; out[x to y] = KeyPriors.decideAlias(al, kb, x, y, st, st) }
            return out
        }
        FnKeys.on = false; val off = all()
        for ((p, k) in off) { val st = static(p.first, p.second)!!; if (isFn(st)) assertTrue(k === st, "off: a function key keeps its whole key, at $p") }
        FnKeys.on = true; val on = all()
        var lost = 0
        val took = HashSet<Int>()
        for ((p, k) in on) {
            val st = static(p.first, p.second)!!
            if (!isFn(st)) { assertTrue(k === off[p], "only function keys change, at $p"); continue }
            if (k !== st) { lost++; took.add(VbTouch.mapKey(k.code)); assertTrue(VbTouch.mapKey(k.code) in al.same, "taken only by a key that sits alike on both layouts, at $p") }
        }
        assertTrue(lost > 0 && took.any { Character.isLetter(it) }, "letters take the edges of the function keys: $lost pixels, by $took")
        for (s in kb.sortedKeys) if (isFn(s) && FnKeys.plays(kb, s)) {
            val m = s.x + s.width / 2 to s.y + s.height / 2
            assertTrue(KeyPriors.decideAlias(al, kb, m.first, m.second, s, s) === s, "the middle of ${s.code} stays its own")
        }
    }

    @Test fun thePictureOfAnAddressFieldIsTheDecisionOfItsFunctionKeysAndFollowsTheSwitch() {
        setUp(); KeyPriors.urlField = true
        val al = assertNotNull(KeyPriors.aliasFor(kb))
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        for (on in listOf(false, true, false)) {
            FnKeys.on = on
            val pic = KeyViz.labels(kb, 0, 0, HitEngine.keyHitFor(kb), null, w, h)
            var differ = 0; var fnPixels = 0
            for (y in 0 until h step 2) for (x in 0 until w step 2) {
                val st = static(x, y) ?: continue
                if (!isFn(st)) continue
                fnPixels++
                if (pic.keyAt(x, y) !== KeyPriors.decideAlias(al, kb, x, y, st, st)) differ++
            }
            assertTrue(fnPixels > 0)
            assertEquals(0, differ, "with the option ${if (on) "on" else "off"} the picture of the function keys is their decision")
        }
    }
}
