// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.engine.AtRest
import dev.vibeboard.engine.HitEngine
import dev.vibeboard.engine.KeyLabels
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.KeyViz
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.PunctuationPrior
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shadow counters of the comma and period odds ([PunctShadow], docs/engine-decoder.md section 135): what the rule would decide against what was decided, the kinds of disagreement, the window after
 * the committed key and its Backspace, one test per group of counters, nothing from a private field, the names on the share allowlist. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class PunctShadowTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); PunctShadow.resetForTest()
        Keep.lateMs = 0L   // the app refuses timing entries for 2 s after a private field ended; these tests count at once (they used to rely on another class leaving this at 0)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "balanced") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.BALANCED); KeyPriors.touchTail = false; KeyPriors.punctByTouch = true; KeyPriors.punctModel = false
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        PunctShadow.resetForTest(); Keep.setPrivate(false)
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.touchTail = KeyPriors.DEFAULT_TOUCH_TAIL; KeyPriors.punctModel = KeyPriors.DEFAULT_PUNCT_MODEL
        KeyPriors.punctByTouch = KeyPriors.DEFAULT_PUNCT_TOUCH
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private val touch get() = TouchModel.simple(kg, 0.24, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
    private val comma = Keys.COMMA; private val period = Keys.PERIOD; private val space = Keys.SPACE

    /** the model's word-end odds the tests use: sure of a comma */
    private val sureComma = doubleArrayOf(0.93, 0.001, 0.06)
    private val bare: KeyPrior by lazy { AtRest.prior(AtRest.AFTER_WORD) }
    private fun marks(p: KeyPrior) = doubleArrayOf(p.prob(','.code), p.prob('.'.code), p.prob(' '.code))

    /** the snapshot of a state after a word with the switch off (the prior without the odds) */
    private fun offSnap() = KeyPriors.Snapshot(KeyPriors.currentState(), sig, bare, touch, kg)
    /** the snapshot with the switch on: the prior with the odds put in, the odds and the bare values noted */
    private fun onSnap(odds: DoubleArray = sureComma) = KeyPriors.Snapshot(KeyPriors.currentState(), sig, PunctuationPrior.applyWordEnd(bare, odds), touch, kg, endOdds = odds, endBare = marks(bare))

    /** grid points over the keyboard's keys (letters, space, comma, period) with their printed key */
    private fun points(step: Int): List<IntArray> {
        val out = ArrayList<IntArray>()
        for (k in kb.sortedKeys) {
            if (!(k.code in 'a'.code..'z'.code || k.code == 32 || k.code == ','.code || k.code == '.'.code)) continue
            var y = k.y + step / 2
            while (y < k.y + k.height) { var x = k.x + step / 2; while (x < k.x + k.width) { out += intArrayOf(x, y, k.code); x += step }; y += step }
        }
        return out
    }

    /** a touch at (x, y) decided as [code], printed on [printed]; [snap] its snapshot and, with the switch off, [odds] the ones there at the decision */
    private fun tapAt(x: Int, y: Int, code: Int, printed: Int, snap: KeyPriors.Snapshot?, odds: DoubleArray?, downMs: Long = 0L) =
        Tap(code, x.toFloat(), y.toFloat(), downMs, VbTouch.geometryFor(kb)!!).also {
            it.priorSnap = snap; it.priorState = if (snap == null) KeyPriors.NOT_READY else KeyPriors.READY_SAME; it.stockCode = printed; it.punctEnd = odds
        }

    private fun key(code: Int, downMs: Long) = Tap(code, 0f, 0f, downMs, VbTouch.geometryFor(kb)!!)

    /** what the rule would decide at a point with the odds [odds] against what the snapshot decides: points where they differ, by the pair (rule, base) */
    private fun disagreements(odds: DoubleArray = sureComma): Map<Pair<Int, Int>, List<IntArray>> {
        val snap = offSnap(); val f = snap.field(KeyPriors.mode, false)
        val out = HashMap<Pair<Int, Int>, MutableList<IntArray>>()
        for (p in points(6)) {
            val base = f.decide(p[0].toDouble(), p[1].toDouble(), p[2])
            val job = job(snap, p, base, odds, false)
            val rule = PunctShadow.evaluate(job) ?: continue
            if (rule != base) out.getOrPut(rule to base) { ArrayList() } += p
        }
        return out
    }

    private fun job(snap: KeyPriors.Snapshot, p: IntArray, committed: Int, odds: DoubleArray, live: Boolean) =
        PunctShadow.Job(snap, null, p[0].toDouble(), p[1].toDouble(), p[2], committed, odds, live, KeyPriors.fieldParams(KeyPriors.mode, false), PunctShadow.Watch(committed, 0L, live, Keep.ticket(), StatsStore(), 0, 0))

    private fun StatsStore.n(name: String) = counter(3, name)

    private fun newField(inputType: Int) {
        ShadowInputMethodService.currentInputType = inputType
        ShadowInputMethodService.text = ""
        ShadowInputMethodService.selectionStart = 0; ShadowInputMethodService.selectionEnd = 0
        ShadowInputMethodService.composingStart = -1; ShadowInputMethodService.composingEnd = -1
        val ei = EditorInfo(); ei.inputType = inputType
        latinIME.mHandler.onStartInput(ei, false); latinIME.mHandler.onStartInputView(ei, false)
        ShadowLooper.idleMainLooper()
    }

    // ---- the kinds

    @Test fun everyKindOfDisagreementIsNamed() {
        val k = PunctShadow::kindOf
        assertNull(k(space, space)); assertNull(k('e'.code, 'e'.code))
        assertEquals("mark_for_space", k(comma, space)); assertEquals("mark_for_space", k(period, space))
        assertEquals("space_for_mark", k(space, comma)); assertEquals("space_for_mark", k(space, period))
        assertEquals("comma_for_period", k(comma, period)); assertEquals("period_for_comma", k(period, comma))
        assertEquals("mark_for_other", k(comma, 'm'.code)); assertEquals("mark_for_other", k(space, 'v'.code))
        assertEquals("other_for_mark", k('m'.code, comma)); assertEquals("other_for_mark", k('n'.code, space))
        assertEquals("other", k('a'.code, 's'.code))
        assertEquals(PunctShadow.KINDS.toSet(), listOf(k(comma, space), k(space, comma), k(comma, period), k(period, comma), k(comma, 'm'.code), k('m'.code, comma), k('a'.code, 's'.code)).toSet())
    }

    // ---- the window

    @Test fun aBackspaceRightAfterUndoesTheKeyAndOneAfterTypingDoesNotUnlessItDeletesTheKey() {
        fun run(vararg codes: Int): Int { val w = PunctShadow.Watch(comma, 0L, false, 0, StatsStore(), 0, 0); var t = 100L; for (c in codes) { PunctShadow.advance(w, c, t); t += 100 }; return w.outcome }
        assertEquals(PunctShadow.UNDONE, run(Keys.BACKSPACE))
        assertEquals(PunctShadow.UNDONE, run('a'.code, Keys.BACKSPACE, Keys.BACKSPACE))
        assertEquals(PunctShadow.KEPT, run('a'.code, Keys.BACKSPACE, 'b'.code))         // the Backspace deleted the letter
        assertEquals(PunctShadow.KEPT, run('a'.code, 'b'.code, Keys.BACKSPACE))
        assertEquals(PunctShadow.KEPT, run('a'.code, 'b'.code, 'c'.code, Keys.BACKSPACE)) // the fourth press is outside the window
        assertEquals(PunctShadow.OPEN, run('a'.code, 'b'.code))
        assertEquals(PunctShadow.UNDONE, run(Keys.SHIFT, Keys.BACKSPACE))                 // a shift types nothing and is no press of the window
        assertEquals(PunctShadow.KEPT, run(space, Keys.ENTER, 'c'.code))
    }

    @Test fun aPauseEndsTheWindow() {
        val w = PunctShadow.Watch(comma, 1000L, false, 0, StatsStore(), 0, 0)
        PunctShadow.advance(w, Keys.BACKSPACE, 1000L + PunctShadow.EXPIRE_MS + 1)
        assertEquals(PunctShadow.EXPIRED, w.outcome)
    }

    // ---- the counters, with the switch off

    @Test fun offTheRuleIsTheShadowAndTheCountersFollowDecisionAndWindow() {
        PunctShadow.inlineForTest = true
        val store = StatsStore(); val snap = offSnap()
        val dis = disagreements()
        println("PUNCTSHADOW disagreement pairs with a sure comma: " + dis.entries.joinToString { "${it.key.first.toChar()}/${it.key.second.toChar()}:${it.value.size}" })
        assertTrue(dis.isNotEmpty(), "a sure comma must change some decisions")
        // 1. a disagreement: the rule says another key than the keyboard decided
        val (pair, pts) = dis.entries.first().let { it.key to it.value }
        val p = pts[0]; val committed = pair.second
        val kind = PunctShadow.kindOf(pair.first, pair.second)!!
        PunctShadow.onTap(tapAt(p[0], p[1], committed, p[2], snap, sureComma, 1000L), store, 3)
        val pre = "punct_shadow.off."
        assertEquals(1L, store.n(pre + "evaluated")); assertEquals(1L, store.n(pre + "dis")); assertEquals(1L, store.n(pre + "dis.$kind"))
        assertEquals(0L, store.n(pre + "agree")); assertEquals(0L, store.n(pre + "dis.$kind.resolved"))
        if (committed == comma || committed == period || committed == space) assertEquals(1L, store.n(pre + "taps." + Keys.name(committed)))
        // the person undoes it at once
        PunctShadow.onTap(key(Keys.BACKSPACE, 1300L), store, 3)
        assertEquals(1L, store.n(pre + "dis.$kind.resolved")); assertEquals(1L, store.n(pre + "dis.$kind.undone"))
        // 2. a second one that is kept: three more presses, no Backspace
        PunctShadow.onTap(tapAt(p[0], p[1], committed, p[2], snap, sureComma, 2000L), store, 3)
        for ((i, c) in listOf('a'.code, 'b'.code, 'c'.code).withIndex()) PunctShadow.onTap(key(c, 2200L + 200 * i), store, 3)
        assertEquals(2L, store.n(pre + "dis.$kind.resolved")); assertEquals(1L, store.n(pre + "dis.$kind.undone"))
        assertEquals(2L, store.n(pre + "dis"))
        // 3. an agreement on a comma (the base decided the comma too): counted apart, with its own window, by the committed key
        val f = snap.field(KeyPriors.mode, false)
        val q = points(6).first { f.decide(it[0].toDouble(), it[1].toDouble(), it[2]) == comma && PunctShadow.evaluate(job(snap, it, comma, sureComma, false)) == comma }
        PunctShadow.onTap(tapAt(q[0], q[1], comma, q[2], snap, sureComma, 3000L), store, 3)
        assertEquals(1L, store.n(pre + "agree")); assertEquals(1L, store.n(pre + "taps.comma"))
        PunctShadow.onTap(key(Keys.BACKSPACE, 3300L), store, 3)
        assertEquals(1L, store.n(pre + "agree.comma.resolved")); assertEquals(1L, store.n(pre + "agree.comma.undone"))
        assertEquals(3L, store.n(pre + "evaluated"))
        // nothing under the other state's names
        assertTrue(store.counterSums("punct_shadow.on.").isEmpty())
    }

    @Test fun aTapWithoutOddsIsCountedAsASpaceCommaOrPeriodAndAsNoOdds() {
        PunctShadow.inlineForTest = true
        val store = StatsStore()
        PunctShadow.onTap(tapAt(10, 10, space, space, offSnap(), null), store, 3)   // a snapshot, but no answer
        PunctShadow.onTap(tapAt(10, 10, period, period, null, null), store, 3)      // no snapshot at all
        PunctShadow.onTap(tapAt(10, 10, 'e'.code, 'e'.code, offSnap(), null), store, 3)   // a letter: nothing
        val pre = "punct_shadow.off."
        assertEquals(1L, store.n(pre + "taps.space")); assertEquals(1L, store.n(pre + "taps.period")); assertEquals(0L, store.n(pre + "taps.comma"))
        assertEquals(2L, store.n(pre + "no_odds")); assertEquals(0L, store.n(pre + "evaluated"))
        // the state label of a tap with no odds is the switch
        KeyPriors.punctModel = true
        PunctShadow.onTap(tapAt(10, 10, comma, comma, null, null), store, 3)
        assertEquals(1L, store.n("punct_shadow.on.taps.comma")); assertEquals(1L, store.n("punct_shadow.on.no_odds"))
    }

    @Test fun anAgreementOnALetterIsEvaluatedButHasNoWindow() {
        PunctShadow.inlineForTest = true
        val store = StatsStore(); val snap = offSnap(); val f = snap.field(KeyPriors.mode, false)
        // a letter printed within a key of the comma or the period, decided a letter by both
        val g = VbTouch.geometryFor(kb)!!
        val q = points(6).first { p -> p[2] in 'a'.code..'z'.code && f.decide(p[0].toDouble(), p[1].toDouble(), p[2]) == p[2] && PunctShadow.evaluate(job(snap, p, p[2], sureComma, false)) == p[2] &&
            (g.distanceInPitches(comma, p[0].toFloat(), p[1].toFloat()) <= PunctShadow.NEAR || g.distanceInPitches(period, p[0].toFloat(), p[1].toFloat()) <= PunctShadow.NEAR) }
        PunctShadow.onTap(tapAt(q[0], q[1], q[2], q[2], snap, sureComma, 1000L), store, 3)
        repeat(3) { PunctShadow.onTap(key('x'.code, 1100L + 100 * it), store, 3) }
        assertEquals(1L, store.n("punct_shadow.off.evaluated")); assertEquals(1L, store.n("punct_shadow.off.agree"))
        assertTrue(store.counterSums("punct_shadow.off.agree.").isEmpty(), "an agreement on a letter is not followed: ${store.counterSums("punct_shadow.")}")
        // a letter far from the marks is not evaluated at all
        val far = points(6).first { p -> p[2] == 'q'.code }
        PunctShadow.onTap(tapAt(far[0], far[1], 'q'.code, 'q'.code, snap, sureComma, 5000L), store, 3)
        assertEquals(1L, store.n("punct_shadow.off.evaluated"))
    }

    @Test fun anExpiredWindowAndAFailedShadowAreCounted() {
        PunctShadow.inlineForTest = true
        val store = StatsStore(); val snap = offSnap()
        val dis = disagreements(); val (pair, pts) = dis.entries.first().let { it.key to it.value }; val p = pts[0]
        PunctShadow.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 1000L), store, 3)
        PunctShadow.onTap(key('a'.code, 1000L + PunctShadow.EXPIRE_MS + 500), store, 3)
        assertEquals(1L, store.n("punct_shadow.off.expired")); assertTrue(store.counterSums("punct_shadow.off.dis.").filterKeys { it.endsWith(".resolved") }.isEmpty())
        // odds that give the three keys no mass: the prior stays, the rule cannot be computed
        PunctShadow.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, doubleArrayOf(0.0, 0.0, 0.0), 9000L), store, 3)
        assertEquals(1L, store.n("punct_shadow.off.failed")); assertEquals(1L, store.n("punct_shadow.off.evaluated") - 0L)
    }

    @Test fun aFullQueueDropsTheTouchAndCountsIt() {
        PunctShadow.inlineForTest = false; PunctShadow.holdWorkerForTest = true
        val store = StatsStore(); val snap = offSnap()
        val (pair, pts) = disagreements().entries.first().let { it.key to it.value }; val p = pts[0]
        repeat(PunctShadow.QUEUE + 5) { PunctShadow.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 1000L + it * 10), store, 3) }
        assertEquals(5L, store.n("punct_shadow.off.dropped"))
        PunctShadow.holdWorkerForTest = false
        val t0 = System.currentTimeMillis()
        while (store.n("punct_shadow.off.evaluated") < PunctShadow.QUEUE && System.currentTimeMillis() - t0 < 20_000) Thread.sleep(20)
        assertEquals(PunctShadow.QUEUE.toLong(), store.n("punct_shadow.off.evaluated"))
    }

    // ---- the counters, with the switch on

    @Test fun onTheRuleDecidedAndTheShadowIsTheDecisionWithoutIt() {
        KeyPriors.punctModel = true
        PunctShadow.inlineForTest = true
        val store = StatsStore(); val snap = onSnap(); val f = snap.field(KeyPriors.mode, false)
        // the live decision (the rule) against the base (without the odds), at the points where they differ
        val offF = offSnap().field(KeyPriors.mode, false)
        val pt = points(6).first { f.decide(it[0].toDouble(), it[1].toDouble(), it[2]) != offF.decide(it[0].toDouble(), it[1].toDouble(), it[2]) }
        val committed = f.decide(pt[0].toDouble(), pt[1].toDouble(), pt[2])
        PunctShadow.onTap(tapAt(pt[0], pt[1], committed, pt[2], snap, null, 1000L), store, 3)
        val base = offF.decide(pt[0].toDouble(), pt[1].toDouble(), pt[2])
        val kind = PunctShadow.kindOf(committed, base)!!   // the rule is what was committed
        val pre = "punct_shadow.on."
        assertEquals(1L, store.n(pre + "evaluated")); assertEquals(1L, store.n(pre + "dis")); assertEquals(1L, store.n(pre + "dis.$kind"))
        PunctShadow.onTap(key(Keys.BACKSPACE, 1200L), store, 3)
        assertEquals(1L, store.n(pre + "dis.$kind.undone")); assertEquals(1L, store.n(pre + "dis.$kind.resolved"))
        assertTrue(store.counterSums("punct_shadow.off.").isEmpty(), "the switch is on: nothing under off")
        // a snapshot that carries no bare values (a kept state) leaves the touch out: failed
        val noBare = KeyPriors.Snapshot(KeyPriors.currentState(), sig, PunctuationPrior.applyWordEnd(bare, sureComma), touch, kg, endOdds = sureComma, endBare = null)
        PunctShadow.onTap(tapAt(pt[0], pt[1], committed, pt[2], noBare, null, 3000L), store, 3)
        assertEquals(1L, store.n(pre + "failed"))
    }

    @Test fun theShadowWithTheSwitchOffReplaysTheDecisionTheSwitchOnMakes() {
        // the rule's key from the OFF shadow equals the live decision with the switch on, at every grid point and several odds: the counters of the two states measure the same rule
        val offS = offSnap(); var n = 0; var moved = 0
        for (odds in listOf(sureComma, doubleArrayOf(0.001, 0.93, 0.06), doubleArrayOf(0.3, 0.1, 0.55), doubleArrayOf(0.02, 0.02, 0.96))) {
            val onS = onSnap(odds)
            KeyPriors.punctModel = true; val onF = onS.field(KeyPriors.mode, false)
            KeyPriors.punctModel = false; val offF = offS.field(KeyPriors.mode, false)
            for (p in points(5)) {
                val live = onF.decide(p[0].toDouble(), p[1].toDouble(), p[2])
                val base = offF.decide(p[0].toDouble(), p[1].toDouble(), p[2])
                val rule = PunctShadow.evaluate(job(offS, p, base, odds, false))
                val bareKey = PunctShadow.evaluate(job(onS, p, live, odds, true))
                n++
                assertEquals(live, rule, "shadow (switch off) against live (switch on) at ${p[0]},${p[1]} odds ${odds.toList()}")
                assertEquals(base, bareKey, "the decision without the rule, replayed with the switch on, at ${p[0]},${p[1]}")
                if (live != base) moved++
            }
        }
        println("PUNCTSHADOW replay: $n decisions, the rule moved $moved, 0 differ between the two states")
        assertTrue(moved > 0)
    }

    // ---- private fields, the allowlist

    @Test fun nothingIsCountedFromAPrivateField() {
        PunctShadow.inlineForTest = true
        val store = StatsStore(); val snap = offSnap()
        val (pair, pts) = disagreements().entries.first().let { it.key to it.value }; val p = pts[0]
        // the gate: a tap that reaches the shadow in a private field counts nothing
        Keep.setPrivate(true)
        PunctShadow.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 1000L), store, 3)
        PunctShadow.onTap(tapAt(10, 10, space, space, null, null, 1500L), store, 3)
        assertTrue(store.counterSums("punct_shadow.").isEmpty(), "${store.counterSums("punct_shadow.")}")
        Keep.setPrivate(false)
        // a window that began outside and ends after a private field started (and ended) is not counted: its ticket is void
        PunctShadow.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 3000L), store, 3)
        val before = store.counterSums("punct_shadow.")
        assertTrue(before.isNotEmpty())
        Keep.setPrivate(true); Keep.setPrivate(false)
        PunctShadow.onTap(key(Keys.BACKSPACE, 3200L), store, 3)
        assertEquals(before, store.counterSums("punct_shadow."), "the end of a window from before the private field is not counted")
    }

    @Test fun aPasswordFieldAndAnIncognitoFieldNeverReachTheStore() {
        // through the collector: the taps of such a field are followed in memory, nothing is counted
        PunctShadow.inlineForTest = true
        val snap = offSnap()
        val (pair, pts) = disagreements().entries.first().let { it.key to it.value }; val p = pts[0]
        val stats = VbCollect.data()!!.stats
        newField(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        VbCollect.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 1000L))
        VbCollect.onTap(key(Keys.BACKSPACE, 1200L))
        VbCollect.drainForTest()
        assertTrue(Keep.isPrivate(), "the password field is private")
        assertTrue(stats.counterSums("punct_shadow.").isEmpty(), "password field: ${stats.counterSums("punct_shadow.")}")
        // the user's own incognito switch
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        newField(android.text.InputType.TYPE_CLASS_TEXT)
        assertTrue(Keep.isPrivate(), "incognito is private")
        VbCollect.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 3000L))
        VbCollect.onTap(key(Keys.BACKSPACE, 3200L))
        VbCollect.drainForTest()
        assertTrue(stats.counterSums("punct_shadow.").isEmpty(), "incognito: ${stats.counterSums("punct_shadow.")}")
        // an ordinary field counts
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        newField(android.text.InputType.TYPE_CLASS_TEXT)
        assertFalse(Keep.isPrivate())
        VbCollect.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 5000L))
        VbCollect.onTap(key(Keys.BACKSPACE, 5200L))
        VbCollect.drainForTest()
        assertTrue(stats.counterSums("punct_shadow.").isNotEmpty(), "an ordinary field must count")
    }

    @Test fun everyCounterNameIsOnTheShareAllowlistAndNothingElseIs() {
        val names = ArrayList<String>()
        for (st in listOf("off", "on")) {
            val p = "punct_shadow.$st."
            for (k in PunctShadow.KEYS) { names += p + "taps." + k; names += p + "agree.$k.resolved"; names += p + "agree.$k.undone" }
            for (w in listOf("no_odds", "evaluated", "agree", "dis", "expired", "dropped", "failed")) names += p + w
            for (k in PunctShadow.KINDS) { names += p + "dis.$k"; names += p + "dis.$k.resolved"; names += p + "dis.$k.undone" }
        }
        for (n in names) assertTrue(ShareAllowlist.counterAllowed(n), n)
        println("PUNCTSHADOW ${names.size} counter names, all on the share allowlist")
        for (bad in listOf("punct_shadow.off.text", "punct_shadow.on.dis.mark_for_comma", "punct_shadow.maybe.dis", "punct_shadow.off.taps.letter", "punct_shadow.off.agree.e.resolved", "punct_shadow.off.dis.other.resolved.x", "punct_shadow."))
            assertFalse(ShareAllowlist.counterAllowed(bad), bad)
    }

    @Test fun theCountersReachTheStoreThroughTheCollectorAndPassTheAllowlist() {
        PunctShadow.inlineForTest = true
        val snap = offSnap()
        val (pair, pts) = disagreements().entries.first().let { it.key to it.value }; val p = pts[0]
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        VbCollect.onTap(tapAt(p[0], p[1], pair.second, p[2], snap, sureComma, 1000L))
        VbCollect.onTap(key(Keys.BACKSPACE, 1200L))
        VbCollect.drainForTest()
        val sums = VbCollect.data()!!.stats.counterSums("punct_shadow.")
        assertTrue(sums.keys.any { it.startsWith("punct_shadow.off.dis.") && it.endsWith(".undone") }, sums.toString())
        assertNotNull(sums["punct_shadow.off.evaluated"])
        for (n in sums.keys) assertTrue(ShareAllowlist.counterAllowed(n), n)
    }
}
