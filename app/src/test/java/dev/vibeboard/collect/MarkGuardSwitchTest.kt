// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.engine.AtRest
import dev.vibeboard.engine.HitEngine
import dev.vibeboard.engine.KeyLabels
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.KeyViz
import dev.vibeboard.engine.MarkContext
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.MarkGuard
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Guard against stray periods" (docs/engine-decoder.md section 199): the switch is off by default and changes nothing while off; with it on a period in an unlikely place needs a clearer tap; the
 * counters (`markshadow.*`, `markslip.*`) say what it would do and what the person did next; nothing from a private field; the names are on the share allowlist. Synthetic text only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class MarkGuardSwitchTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); MarkShadow.resetForTest(); MarkContext.resetForTest()
        Keep.lateMs = 0L
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "balanced") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.BALANCED); KeyPriors.touchTail = false; KeyPriors.punctByTouch = true; KeyPriors.markGuard = false
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        MarkShadow.resetForTest(); MarkContext.resetForTest(); Keep.setPrivate(false)
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.touchTail = KeyPriors.DEFAULT_TOUCH_TAIL
        KeyPriors.punctByTouch = KeyPriors.DEFAULT_PUNCT_TOUCH; KeyPriors.markGuard = KeyPriors.DEFAULT_MARK_GUARD
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private val touch get() = TouchModel.simple(kg, 0.24, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
    private val comma = Keys.COMMA; private val period = Keys.PERIOD; private val space = Keys.SPACE
    private val bare: KeyPrior by lazy { AtRest.prior(AtRest.AFTER_WORD) }
    private fun snap() = KeyPriors.Snapshot(KeyPriors.currentState(), sig, bare, touch, kg)
    private fun StatsStore.n(name: String) = counter(3, name)

    private fun points(step: Int): List<IntArray> {
        val out = ArrayList<IntArray>()
        for (k in kb.sortedKeys) {
            if (!(k.code in 'a'.code..'z'.code || k.code == 32 || k.code == ','.code || k.code == '.'.code)) continue
            var y = k.y + step / 2
            while (y < k.y + k.height) { var x = k.x + step / 2; while (x < k.x + k.width) { out += intArrayOf(x, y, k.code); x += step }; y += step }
        }
        return out
    }

    private fun tapAt(x: Int, y: Int, code: Int, printed: Int, s: KeyPriors.Snapshot?, downMs: Long) =
        Tap(code, x.toFloat(), y.toFloat(), downMs, VbTouch.geometryFor(kb)!!).also {
            it.priorSnap = s; it.priorState = if (s == null) KeyPriors.NOT_READY else KeyPriors.READY_SAME; it.stockCode = printed
        }
    private fun key(code: Int, downMs: Long) = Tap(code, 0f, 0f, downMs, VbTouch.geometryFor(kb)!!)

    /** a point printed on the period and the key the snapshot decides there with no guard */
    private fun periodPoints(s: KeyPriors.Snapshot): List<IntArray> {
        val f = s.field(KeyPriors.mode, false)
        return points(4).filter { f.decide(it[0].toDouble(), it[1].toDouble(), it[2]) == period }
    }

    @Test fun `off by default and in the defaults table`() {
        assertFalse(KeyPriors.DEFAULT_MARK_GUARD); assertFalse(KeyPriors.DEFAULT_MARK_BACKSPACE)
        assertEquals(false, VbSettingDefaults.all()["vb_mark_guard"]); assertEquals(false, VbSettingDefaults.all()["vb_mark_backspace"])
    }

    @Test fun `the place after the cursor as the input logic reads it`() {
        MarkContext.set("hello ", null, false, true)
        assertEquals(MarkGuard.Ctx.SPACE, MarkContext.place.ctx); assertEquals(MarkGuard.SPACE_NATS, MarkContext.periodMargin())
        MarkContext.set("hello ", null, true, true)
        assertEquals(MarkGuard.Ctx.OTHER, MarkContext.place.ctx); assertEquals(0.0, MarkContext.periodMargin())
        MarkContext.set("one, two..", null, false, true)
        assertEquals(MarkGuard.Ctx.MARK, MarkContext.place.ctx); assertEquals(2, MarkContext.place.run); assertEquals(0.0, MarkContext.periodMargin(), "the third period of an ellipsis")
        MarkContext.set("one,", null, false, true)
        assertEquals(MarkGuard.MARK_NATS, MarkContext.periodMargin())
        MarkContext.set("wor", "ds", false, true)
        assertEquals(MarkGuard.Ctx.MID, MarkContext.place.ctx); assertEquals(MarkGuard.MID_NATS, MarkContext.periodMargin())
        MarkContext.set("3", null, false, true)
        assertEquals(MarkGuard.Ctx.DIGIT, MarkContext.place.ctx); assertEquals(0.0, MarkContext.periodMargin(), "decimals")
        MarkContext.set("hello ", null, false, false)   // a password, web-address or e-mail field
        assertEquals(0.0, MarkContext.periodMargin()); assertEquals(0.0, MarkContext.commaMargin())
        MarkContext.set("hello", null, false, true)
        assertEquals(MarkGuard.Ctx.LETTER, MarkContext.place.ctx); assertEquals(0.0, MarkContext.periodMargin())
    }

    @Test fun `the learned margin is read from the counters and only grows`() {
        MarkContext.load(emptyMap()); assertEquals(0.0, MarkContext.periodLearned)
        MarkContext.load(mapOf("markslip.period.taps" to 100L, "markslip.period.slip" to 30L, "markslip.comma.taps" to 100L, "markslip.comma.slip" to 1L))
        assertTrue(MarkContext.periodLearned > 0.3, "${MarkContext.periodLearned}"); assertEquals(0.0, MarkContext.commaLearned)
        MarkContext.set("hello", null, false, true)
        assertEquals(MarkContext.periodLearned, MarkContext.periodMargin(), "after a letter the learned part alone")
    }

    @Test fun `with the switch off the decision is what it was whatever the place`() {
        val s = snap(); val f = s.field(KeyPriors.mode, false)
        val geo = VbTouch.geometryFor(kb)!!
        MarkContext.set("hello ", null, false, true)
        for (p in points(5)) {
            val base = f.decide(p[0].toDouble(), p[1].toDouble(), p[2])
            val k = KeyPriors.decide(s, kb, p[0], p[1], kb.sortedKeys.first { it.code == p[2] }, kb.sortedKeys.first { it.code == p[2] })
            assertEquals(base, k.code, "off: ${p[0]},${p[1]}")
        }
        assertTrue(geo.hasKey(period))
    }

    @Test fun `with the switch on a period after a space you typed loses touches near its border, and nobody else gains`() {
        val s = snap(); val f = s.field(KeyPriors.mode, false)
        KeyPriors.markGuard = true
        MarkContext.set("hello ", null, false, true)
        var lost = 0
        for (p in points(3)) {
            val stock = kb.sortedKeys.first { it.code == p[2] }
            val base = f.decide(p[0].toDouble(), p[1].toDouble(), p[2])
            val got = KeyPriors.decide(s, kb, p[0], p[1], stock, stock).code
            if (base == got) continue
            assertEquals(period, base, "only touches the period had change: ${p[0]},${p[1]}")
            lost++
        }
        assertTrue(lost > 0, "the margin moves the border")
        // after a letter nothing changes (no learned margin)
        MarkContext.set("hello", null, false, true)
        for (p in points(5)) { val stock = kb.sortedKeys.first { it.code == p[2] }; assertEquals(f.decide(p[0].toDouble(), p[1].toDouble(), p[2]), KeyPriors.decide(s, kb, p[0], p[1], stock, stock).code) }
    }

    @Test fun `a period kept, then one deleted and replaced by a space, with what each caused`() {
        val store = StatsStore(); val s = snap()
        val pp = periodPoints(s)
        assertTrue(pp.isNotEmpty())
        MarkContext.set("hello ", null, false, true)
        val p = pp.first()
        // 1. a period tap in the place "space", kept for three presses
        MarkShadow.onTap(tapAt(p[0], p[1], period, p[2], s, 1000L), store, 3)
        MarkShadow.effects(autoSpace = true, capitalNext = true, autocorrected = false)
        for ((i, c) in listOf('a'.code, 'b'.code, 'c'.code).withIndex()) MarkShadow.onTap(key(c, 1200L + 200 * i), store, 3)
        val pre = "markshadow.off."
        assertEquals(1L, store.n(pre + "tap.period.space")); assertEquals(1L, store.n(pre + "next.period.kept"))
        assertEquals(1L, store.n("markslip.period.taps")); assertEquals(0L, store.n("markslip.period.slip"))
        assertTrue(store.counterSums(pre + "dist.period.").isNotEmpty())
        assertTrue(store.n(pre + "would.period") <= 1L)
        // 2. another one, deleted at once and a space typed: a slip, with its causes
        MarkShadow.onTap(tapAt(p[0], p[1], period, p[2], s, 3000L), store, 3)
        MarkShadow.effects(autoSpace = true, capitalNext = true, autocorrected = true)
        MarkShadow.onTap(key(Keys.BACKSPACE, 3300L), store, 3)
        MarkShadow.onTap(key(Keys.SPACE, 3600L), store, 3)
        assertEquals(1L, store.n(pre + "next.period.back_space")); assertEquals(1L, store.n("markslip.period.slip")); assertEquals(2L, store.n("markslip.period.taps"))
        for (c in listOf("autospace", "caps", "autocorrect")) assertEquals(1L, store.n(pre + "cause.period.$c"), c)
        // 3. deleted and nothing typed next: counted as deleted, not as a slip
        MarkShadow.onTap(tapAt(p[0], p[1], period, p[2], s, 5000L), store, 3)
        MarkShadow.onTap(key(Keys.BACKSPACE, 5300L), store, 3)
        MarkShadow.onTap(key('x'.code, 12000L), store, 3)   // later than the window allows
        assertEquals(1L, store.n(pre + "next.period.back_none")); assertEquals(1L, store.n("markslip.period.slip"))
        assertTrue(store.counterSums("markshadow.on.").isEmpty(), "the switch is off: nothing under on")
    }

    @Test fun `a comma is counted too and a tap that is no mark is not`() {
        val store = StatsStore(); val s = snap()
        MarkContext.set("hello", null, false, true)
        val c = points(5).first { it[2] == comma }
        MarkShadow.onTap(tapAt(c[0], c[1], comma, c[2], s, 1000L), store, 3)
        MarkShadow.onTap(tapAt(c[0], c[1], 'm'.code, 'm'.code, s, 1500L), store, 3)
        assertEquals(1L, store.n("markshadow.off.tap.comma.letter")); assertEquals(0L, store.n("markshadow.off.tap.period.letter"))
    }

    @Test fun `nothing is counted from a private field or in a field the guard does not act in`() {
        val store = StatsStore(); val s = snap(); val p = periodPoints(s).first()
        MarkContext.set("hello ", null, false, false)
        MarkShadow.onTap(tapAt(p[0], p[1], period, p[2], s, 1000L), store, 3)
        assertTrue(store.counterSums("markshadow.").isEmpty() && store.counterSums("markslip.").isEmpty())
        MarkContext.set("hello ", null, false, true)
        Keep.setPrivate(true)
        MarkShadow.onTap(tapAt(p[0], p[1], period, p[2], s, 2000L), store, 3)
        for (c in listOf('a'.code, 'b'.code, 'c'.code)) MarkShadow.onTap(key(c, 2200L), store, 3)
        assertTrue(store.counterSums("markshadow.").isEmpty() && store.counterSums("markslip.").isEmpty(), "${store.counterSums("mark")}")
    }

    @Test fun `the nearest border and its distance`() {
        val g = VbTouch.geometryFor(kb)!!
        val cell = g.cell(period)!!
        val top = MarkShadow.edgeOf(g, period, cell[0], cell[1] - cell[3] / 2 + 3f)!!
        assertEquals(MarkGuard.EDGE_LETTER, top.first); assertTrue(top.second in 0.0..0.2, "${top.second}")
        val left = MarkShadow.edgeOf(g, period, cell[0] - cell[2] / 2 + 3f, cell[1])!!
        assertEquals(MarkGuard.EDGE_BAR, left.first)
        val out = MarkShadow.edgeOf(g, period, cell[0], cell[1] - cell[3] / 2 - g.profile.pitch * 0.5f)!!
        assertEquals(MarkGuard.EDGE_LETTER, out.first); assertTrue(out.second < -0.3, "${out.second}")
    }

    @Test fun `every name is on the share allowlist`() {
        val names = ArrayList<String>()
        for (st in listOf("off", "on")) for (m in MarkShadow.MARKS) {
            for (c in MarkGuard.CLASSES) names += "markshadow.$st.tap.$m.${c.id}"
            for (e in MarkShadow.EDGES) for (b in MarkShadow.BUCKETS) names += "markshadow.$st.dist.$m.$e.$b"
            for (o in MarkShadow.OUTCOMES) names += "markshadow.$st.next.$m.$o"
            for (c in MarkShadow.CAUSES) names += "markshadow.$st.cause.$m.$c"
            names += "markshadow.$st.would.$m"; for (k in MarkShadow.KEYS) names += "markshadow.$st.would.$m.alt.$k"
            for (v in listOf("right", "wrong", "neither")) names += "markshadow.$st.would.$m.$v"
        }
        for (m in MarkShadow.MARKS) { names += "markslip.$m.taps"; names += "markslip.$m.slip" }
        val bad = names.filter { !ShareAllowlist.counterAllowed(it) }
        assertTrue(bad.isEmpty(), "not on the allowlist: ${bad.take(5)}")
        assertFalse(ShareAllowlist.counterAllowed("markshadow.off.tap.period.letters"))
    }
}
