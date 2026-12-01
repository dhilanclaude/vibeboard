// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.DecisionBreakdown
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.inspect.DecisionInspector
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The decision inspector (setting vb_decision_inspector; docs/engine-decoder.md, section "The decision inspector") through the real Suggest and InputLogic:
 * off = identical decisions and no work; on = the breakdown reproduces what the decoder decided; the evaluate mode never reaches the editor; private and password
 * fields; everything dropped at a field change and when the setting is turned off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbInspectorTest : VbInputHarness() {
    private var t = 100_000L
    private val normal = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "from" to 30000L, "form" to 6000L,
        "that" to 40000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "i'm" to 40000L, "don't" to 40000L, "its" to 30000L, "it's" to 20000L,
        "because" to 40000L, "friend" to 9000L, "their" to 40000L, "to" to 90000L, "on" to 40000L, "said" to 20000L, "i" to 80000L, "we" to 50000L, "have" to 40000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000; FakeDictionary.valid["hello"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
            putBoolean(DecisionInspector.PREF, false)
        }
        DecisionInspector.resetForTest()
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        field(normal)
    }

    @AfterTest fun tearDown() {
        DecisionInspector.resetForTest()
        latinIME.prefs().edit { putBoolean(DecisionInspector.PREF, false); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        ShadowInputMethodService.currentImeOptions = 0
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset()
    }

    private fun field(inputType: Int, imeOptions: Int = 0) {
        ShadowInputMethodService.currentImeOptions = imeOptions
        ShadowInputMethodService.currentInputType = inputType
        setText("")
    }

    private fun setting(on: Boolean) { latinIME.prefs().edit { putBoolean(DecisionInspector.PREF, on) }; setText("") }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP)); key(ch.code) }
    private fun typeTaps(s: String) = s.forEach { if (it == ' ') { t += 180; VbCollect.onTap(TestKb.tap(' '.code, t)); key(' '.code) } else tapKey(it) }
    private fun slippedCat() { tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t') }

    private fun typeSome(rnd: Random, n: Int) {
        val words = lexicon.words
        repeat(n) {
            val w = words[rnd.nextInt(words.size)].replace("'", "")
            for (c in w) tapKey(c, (rnd.nextGaussian() * 0.4).toFloat(), (rnd.nextGaussian() * 0.4).toFloat())
            t += 180; VbCollect.onTap(TestKb.tap(' '.code, t)); key(' '.code)
        }
    }

    // ---- off: identical decisions, no work

    @Test fun offIsIdenticalAndDoesNoWork() {
        val run = { on: Boolean ->
            setting(on)
            typeSome(Random(7), 60); slippedCat(); type(" ")
            text
        }
        val off = run(false)
        assertEquals(0L, DecisionInspector.work, "with the setting off no hook did anything")
        assertEquals(0, DecisionInspector.heldCount(), "and nothing is held")
        val on = run(true)
        assertTrue(DecisionInspector.work > 0 && DecisionInspector.heldCount() > 0, "with it on the decisions are kept")
        assertEquals(off, on, "the text is identical with the setting off and on")
    }

    @Test fun theKeptWordsAreAtMostTenAndTheOldestGoFirst() {
        setting(true)
        typeSome(Random(3), 25)
        val s = DecisionInspector.snaps()
        assertTrue(s.size <= DecisionInspector.HISTORY + 1, "ten decided words and the one being typed: ${s.size}")
        assertTrue(s.count { it.committed } >= DecisionInspector.HISTORY)
    }

    @Test fun theHookCostsLessThanTheDecisionItself() {
        // the cost of one decision (a decode) against the cost of keeping its objects: per call, on a warmed-up JVM
        slippedCat()
        val n = 150
        fun perCall(): Double { val t0 = System.nanoTime(); repeat(n) { LiveDecoder.decide("cst", emptyList(), null) }; return (System.nanoTime() - t0) / 1e6 / n }
        repeat(3) { perCall() }
        DecisionInspector.apply(false)
        val off = (0 until 5).map { perCall() }.sorted()[2]
        DecisionInspector.apply(true)
        val on = (0 until 5).map { perCall() }.sorted()[2]
        println("inspector timing: decide() with the setting off ${"%.3f".format(off)} ms, on ${"%.3f".format(on)} ms per call")
        dev.vibeboard.TestTiming.bound(on - off < 0.25, "keeping the decision costs well under a quarter of a millisecond: off $off on $on")
        assertTrue(DecisionInspector.heldCount() > 0)
    }

    // ---- on: the breakdown reproduces the decision

    @Test fun theBreakdownOfACorrectedWordIsTheDecodersDecision() {
        setting(true)
        slippedCat()
        val s = DecisionInspector.snaps().last()
        assertEquals("cst", s.typed); assertFalse(s.committed)
        val b = assertNotNull(DecisionInspector.breakdownOf(s))
        assertEquals("cst", b.literal!!.text)
        assertEquals("cat", b.output); assertEquals(LiveDecoder.outputFor("cst"), b.output)
        assertTrue(b.replace && b.lead > b.need)
        for (r in b.rows) assertEquals(r.total, r.touchW + r.ngramW + r.userW, 1e-9)
        assertTrue(DecisionInspector.sentenceOf(s).startsWith("Replaced: \"cat\" led by "), DecisionInspector.sentenceOf(s))
        assertTrue(DecisionInspector.weightsLine(s).startsWith("weights: the decoder's own rule"), DecisionInspector.weightsLine(s))
        type(" ")
        val h = DecisionInspector.snaps().last()
        assertTrue(h.committed && h.finalOut == "cat", "the committed word keeps what was committed: ${h.finalOut}")
        assertEquals("cat ", text)
    }

    @Test fun aKeptWordSaysHowFarTheBestAlternativeWas() {
        setting(true)
        typeTaps("form")
        val s = DecisionInspector.snaps().last()
        val b = DecisionInspector.breakdownOf(s)!!
        assertEquals("form", b.output); assertFalse(b.replace)
        assertTrue(DecisionInspector.sentenceOf(s).startsWith("Kept as typed: the best other reading"), DecisionInspector.sentenceOf(s))
        assertTrue(b.shown().first().isLiteral)
        assertTrue(b.shown().drop(1).size <= 5)
    }

    @Test fun aRandomSampleOfWordsIsReproducedByTheBreakdown() {
        setting(true)
        var checked = 0; var replaced = 0
        val rnd = Random(11)
        repeat(20) {
        typeSome(rnd, 11)
        for (s in DecisionInspector.snaps().filter { it.committed }) {
            val b = DecisionInspector.breakdownOf(s) ?: continue
            val live = s.finalOut ?: continue
            // the decision's own output for this typed string, as committed
            assertEquals(live.lowercase(), b.output!!.lowercase(), "the breakdown of \"${s.typed}\" reproduces the decision")
            for (r in b.rows) assertEquals(r.total, r.touchW + r.ngramW + r.userW, 1e-9)
            checked++; if (b.replace) replaced++
        }
        }
        assertTrue(checked >= 150, "enough words were kept: $checked")
        println("inspector sample: $checked decisions reproduced, $replaced of them replacements")
    }

    // ---- evaluate a word

    @Test fun keysTypedIntoTheInspectorNeverReachTheEditor() {
        setting(true)
        typeTaps("cat ")
        val before = text
        DecisionInspector.shownTarget = { DecisionInspector.snaps().lastOrNull() }
        DecisionInspector.setEvaluating(true)
        tapKey('c'); tapKey('a'); tapKey('r'); tapKey('x'); backspace()
        assertEquals(before, text, "nothing reached the editor")
        assertEquals("car", DecisionInspector.evalText(), "the keys and Backspace went to the buffer")
        latinIME.onTextInput("popup text"); assertEquals(before, text)
        latinIME.onStartBatchInput(); latinIME.onEndBatchInput(null); assertEquals(before, text)
        key(' '.code)
        assertEquals(before, text, "Space finishes the word in the buffer, not in the editor")
        val s = DecisionInspector.snaps().last()
        val end = System.currentTimeMillis() + 5000
        while (synchronized(s.evals) { s.evals.firstOrNull()?.eval } == null && System.currentTimeMillis() < end) Thread.sleep(10)
        val e = synchronized(s.evals) { s.evals.first() }
        assertEquals("car", e.text); assertNotNull(e.eval, "the decoder's numbers came")
        // leaving the mode restores normal typing
        DecisionInspector.setEvaluating(false)
        assertFalse(DecisionInspector.evalActive)
        type("x")
        assertEquals(before + "x", text)
    }

    @Test fun anEvaluatedWordIsScoredAgainstTheSameTapsAndSaysWhyItWasNotACandidate() {
        setting(true)
        slippedCat()
        val s = DecisionInspector.snaps().last()
        val b = DecisionInspector.breakdownOf(s)!!
        DecisionInspector.evaluate(s, "cat")          // a candidate: its own numbers
        DecisionInspector.evaluate(s, "cqt")          // not in any dictionary
        DecisionInspector.evaluate(s, "zzzzzzzzzzzz") // cannot be aligned
        val end = System.currentTimeMillis() + 8000
        while (synchronized(s.evals) { s.evals.any { it.eval == null } } && System.currentTimeMillis() < end) Thread.sleep(10)
        val rows = synchronized(s.evals) { s.evals.toList() }
        val cat = rows.first { it.text == "cat" }; val cqt = rows.first { it.text == "cqt" }; val zz = rows.first { it.text == "zzzzzzzzzzzz" }
        assertNotNull(cat.known, "cat was one of the decoder's readings")
        assertEquals(b.rows.first { it.text == "cat" }.total, DecisionInspector.evalTotal(b, cat), 1e-12)
        assertTrue(cqt.why!!.contains("not in any dictionary"), cqt.why)
        assertNotNull(cqt.eval!!.touch, "its taps align to it")
        assertEquals(null, zz.eval!!.touch); assertTrue(zz.why!!.contains("edits"), zz.why)
        assertNotNull(DecisionInspector.rankText(b, cat), "without a model the decoder's own scale ranks it at once")
    }

    // ---- fields and the setting

    @Test fun aFieldChangeDropsEverythingAndLeavesTheEvaluateMode() {
        setting(true)
        slippedCat(); type(" "); typeTaps("hello ")
        DecisionInspector.setEvaluating(true)
        assertTrue(DecisionInspector.heldCount() > 0)
        setText("")   // a new field
        assertEquals(0, DecisionInspector.heldCount(), "nothing of the last field stays")
        assertFalse(DecisionInspector.evalActive, "the keyboard types into the new field")
        assertTrue(DecisionInspector.on, "the setting itself stays")
    }

    @Test fun turningTheSettingOffDropsEverything() {
        setting(true)
        slippedCat(); type(" ")
        DecisionInspector.setEvaluating(true)
        setting(false)
        assertEquals(0, DecisionInspector.heldCount()); assertFalse(DecisionInspector.evalActive); assertFalse(DecisionInspector.on)
        val w = DecisionInspector.work
        slippedCat(); type(" ")
        assertEquals(w, DecisionInspector.work, "and nothing more is done")
    }

    @Test fun aPrivateFieldBehavesLikeAnyOtherAndKeepsNothingBeyondIt() {
        setting(true)
        for (incognito in listOf(false, true)) {
            latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, incognito) }
            field(normal, if (incognito) 0 else EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            assertTrue(VbCollect.machinery()); assertTrue(DecisionInspector.available())
            slippedCat()
            val s = DecisionInspector.snaps().last()
            assertEquals("cat", DecisionInspector.breakdownOf(s)!!.output, "the same arithmetic in a private field")
            type(" ")
            assertEquals("cat ", text)
            assertTrue(DecisionInspector.heldCount() > 0)
            setText("")
            assertEquals(0, DecisionInspector.heldCount(), "dropped with the field (incognito $incognito)")
        }
    }

    @Test fun passwordAndOtherFieldsWithoutMachineryHoldNothingAndAreNotAvailable() {
        setting(true)
        val off = listOf(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        for (type in off) {
            field(type)
            assertFalse(VbCollect.machinery()); assertFalse(DecisionInspector.available(), "not available here")
            slippedCat(); type(" ")
            assertEquals(0, DecisionInspector.heldCount(), "nothing of a password field is held")
        }
    }

    @Test fun theInspectorKeyIsInNoListTheUserEdits() {
        assertFalse(helium314.keyboard.latin.utils.defaultToolbarPref.contains("INSPECTOR"))
        assertFalse(helium314.keyboard.latin.utils.defaultPinnedToolbarPref.contains("INSPECTOR"))
        assertFalse(helium314.keyboard.latin.utils.defaultClipboardToolbarPref.contains("INSPECTOR"))
    }

    @Test fun theNumbersAreFormattedForReading() {
        assertEquals("about 40 to 1", DecisionBreakdown.odds(Math.log(40.0)))
    }

    @Test fun theModelColumnSaysWhyTheModelWasNotInPlayAndTheLiveWordFollowsTheModel() {
        var loaded = false; var loading = false
        val sink = object : dev.vibeboard.glue.GlueSink {
            override fun attachLm(eventId: Long, candidateIndex: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?) = false
            override fun attachStage(eventId: Long, stage: String, ms: Float) = false
            override fun timing(stage: String, ms: Float, n: Int) {}
            override fun overlay(line: String) {}
        }
        val core = dev.vibeboard.glue.LlmGlueCore({ true }, { 0L }, { error("no scorer in this test") }, sink, nowMs = { 1_000L }, modelReady = { loaded }, modelLoading = { loading })
        dev.vibeboard.glue.LlmGlue.setCoreForTest(core)
        try {
            setting(true)
            // a field's start wakes the model on the collection's thread (if a word was typed before, in an earlier test too): that has run, and is forgotten
            val woken = java.util.concurrent.CountDownLatch(1)
            VbCollect.background { woken.countDown() }
            assertTrue(woken.await(5, java.util.concurrent.TimeUnit.SECONDS))
            core.clearSeen()
            slippedCat()
            val s = DecisionInspector.snaps().last()
            assertEquals(dev.vibeboard.glue.ModelWhy.NOT_LOADED, s.modelWhy, "installed, not loaded: not just no model")
            fun states() = assertNotNull(DecisionInspector.breakdownOf(s)).rows.map { it.modelState }.toSet()
            assertEquals(setOf(DecisionInspector.stateOfWhy(s.modelWhy)), states())
            core.wake()
            assertEquals(setOf(dev.vibeboard.engine.decode.DecisionBreakdown.ModelState.LOADING), states(), "woken and on its way")
            core.clearSeen()
            assertEquals(setOf(dev.vibeboard.engine.decode.DecisionBreakdown.ModelState.NOT_LOADED), states())
            loading = true
            assertEquals(setOf(dev.vibeboard.engine.decode.DecisionBreakdown.ModelState.LOADING), states(), "the live word follows the model")
            loaded = true; loading = false
            assertEquals(setOf(dev.vibeboard.engine.decode.DecisionBreakdown.ModelState.COLD), states())
            core.markWarm()
            assertEquals(setOf(dev.vibeboard.engine.decode.DecisionBreakdown.ModelState.NOT_ASKED), states(), "ready now: it will be asked at the next key")
            loaded = false; core.markCold()
            type(" ")
            val h = DecisionInspector.snaps().last()
            assertTrue(h.committed)
            assertTrue(h.whyNow() == h.modelWhy && h.modelWhy != dev.vibeboard.glue.ModelWhy.READY, "a decided word keeps the state of its moment")
            assertEquals(setOf(DecisionInspector.stateOfWhy(h.modelWhy)), assertNotNull(DecisionInspector.breakdownOf(h)).rows.map { it.modelState }.toSet())
        } finally { dev.vibeboard.glue.LlmGlue.setCoreForTest(null) }
    }
}
