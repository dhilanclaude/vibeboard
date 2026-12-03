// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.Purpose
import dev.vibeboard.llm.ScoreRequest
import dev.vibeboard.llm.PredictResult
import dev.vibeboard.llm.TokenScore
import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.predict.PredictController
import dev.vibeboard.predict.PredictEnv
import dev.vibeboard.predict.PredictIndexStore
import dev.vibeboard.predict.PredictSink
import dev.vibeboard.predict.StripRequest
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.LearnedCorrections
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * FEATURES ALIVE: "is each core feature still doing anything at all?", at the gate, in unit-test time, before any emulator runs.
 *
 * Why: on 2026-12-03 a change to the model worker (dev85) made the prediction index build starve on a busy worker, so no next-word prediction was ever served; every
 * unit test stayed green (each tested a part), and only acceptance step 17 noticed, after several merges. These tests run a short, realistic session through the real
 * pipeline (the keyboard's InputLogic with taps, the decoder with the bundled n-gram, the personal store, the collection and its export; the model worker with a fake
 * backend that stays busy) and assert that every core feature produced its output at least once. They test "it works at all", not how well: a failure here names the
 * feature that is dead ("FEATURE DEAD: ..."), and the fix is in that feature, not in this test.
 *
 * Rules for this class (see the protocol, "Carrying a branch"): it must stay green on every branch; a change that legitimately moves one of these outputs updates the
 * assertion in the same commit and says so. Deterministic: taps and clocks are synthetic, nothing sleeps on the wall clock (a wait is for an event, with a limit that
 * is reached only when the feature is dead), the shared state is put back by TestState before every test. The key-shape half is FeaturesAlivePictureTest (needs the real keyboard).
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
class FeaturesAliveTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "i" to 80000L, "is" to 60000L, "it" to 50000L, "to" to 90000L,
        "so" to 40000L, "just" to 30000L, "ate" to 20000L, "tomorrow" to 9000L, "see" to 20000L, "you" to 60000L, "soon" to 9000L, "won't" to 5000L, "want" to 9000L, "a" to 80000L)

    private fun asset(): NgramAsset = File("src/main/assets/ngram-en.bin").inputStream().use { NgramAsset.read(it) }

    @BeforeTest fun sessionOn() {
        FakeDictionary.valid["the"] = 5000
        FakeDictionary.typing["wont"] = listOf(word("wont", 2_000_000), word("won't", 1_000_000), word("want", 900_000))
        FakeDictionary.valid["wont"] = 100; FakeDictionary.valid["won't"] = 100
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
            putBoolean(VbTypingSettings.PREF_COMPLETIONS, true)
            putBoolean(VbTypingSettings.PREF_EAGER_SPLIT, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        DecoderShadow.installNgramForTest(asset())
        LearnedCorrections.model.clear(); LearnedCorrections.nowHourForTest = 1000L
        VbPersonal.lockedForTest = false; VbPersonal.inlineForTest = true; VbPersonal.init(latinIME)
        VbCollect.data()?.clear()
        setText("")                                                     // the switches are read when a field starts
    }

    @AfterTest fun sessionOff() {
        LearnedCorrections.nowHourForTest = null
        VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest()
        DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); PredictIndexStore.reset()
    }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    private fun typeTaps(word: String) = word.forEach { tapKey(it) }

    // ---- the typing session: decoder, autocorrection, completion, run-together split, learned stores, export

    @Test fun aShortTypingSessionTouchesEveryCoreFeature() {
        val dead = ArrayList<String>()
        /** every check is independent: a dead feature is listed, and the others are still looked at */
        fun alive(feature: String, check: () -> String?) {
            try { check()?.let { dead += "$feature: $it" } } catch (e: Throwable) { dead += "$feature: threw ${e.javaClass.simpleName} ${e.message?.take(160)}" }
        }
        val decisions0 = LiveDecoder.decisions

        // 1. clean words, typed with taps: the decoder decides each one and keeps it
        typeTaps("hello world"); type(" ")
        alive("decoder decisions") { if (LiveDecoder.decisions - decisions0 >= 2) null else "decisions went from $decisions0 to ${LiveDecoder.decisions}; text '$text'" }
        alive("clean words are kept") { if (text == "hello world ") null else "text '$text'" }

        // 2. autocorrection where it must: "cat" with the a tapped on the s key (a neighboring-key slip the stock corrector leaves alone)
        tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t')
        val willCorrect = suggestedWords.willAutoCorrect
        type(" ")
        alive("autocorrection") { if (text.endsWith("cat ") && willCorrect) null else "text '$text', willAutoCorrect=$willCorrect" }

        // 3. a completion is offered for a long word typed only in part
        typeTaps("tomo")
        val offered = strip
        alive("completion offered") { if ("tomorrow" in offered.drop(2).take(2)) null else "strip $offered" }
        repeat(4) { backspace() }

        // 4. the run-together split on "justate"
        typeTaps("justate"); type(" ")
        alive("run-together split") { if (text.endsWith("just ate ")) null else "text '$text'" }

        // 5. learned stores: the personal store keeps typed words (written to its file), a picked correction teaches the corrections store
        setText("")                                                     // the field ends: the pending word is kept
        type("see you soon "); setText("")
        alive("personal store (memory)") { if (VbPersonal.model.countOf("see") > 0.5 && VbPersonal.model.countOf("soon", "you") > 0.5) null else "see=${VbPersonal.model.countOf("see")}" }
        // (the encrypted file itself needs the device's key store, which a unit test does not have: the store's own numbers, which the export carries, stand for "written")
        alive("personal store (entries)") { val e = VbPersonal.storeStats()?.get("entries") ?: 0; if (e >= 3) null else "entries $e" }
        type("so wont")
        val wont = strip.drop(1).firstOrNull { it.equals("won't", ignoreCase = true) }
        if (wont != null) pick(wont)
        setText("")
        alive("learned corrections") { if (LearnedCorrections.pairCount() >= 1) null else "pairs ${LearnedCorrections.pairCount()}, won't offered=${wont != null}" }

        // 6. the export builder: the members the analysis reads
        VbCollect.keyboardHidden()
        alive("export builder") {
            val bytes = ByteArrayOutputStream()
            if (!VbCollect.export(bytes, mapOf("app_version" to "alive"))) return@alive "VbCollect.export wrote nothing"
            val text = GZIPInputStream(bytes.toByteArray().inputStream()).readBytes().toString(Charsets.UTF_8)
            val root = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
            val missing = listOf("schema", "kind", "keys", "profiles", "touch", "tuning", "timing", "battery").filter { it !in root.keys }
            if (missing.isNotEmpty()) return@alive "members missing: $missing (has ${root.keys})"
            val touch = root["touch"].toString()
            if (touch.length < 200) return@alive "touch member is empty: ${touch.take(100)}"
            if (!text.contains("learned_corrections_pairs") || !text.contains("personal_store_")) return@alive "learned-store numbers missing from the export header"
            if (text.contains("hello") || text.contains("tomorrow")) return@alive "typed text found in the export"
            null
        }

        assertTrue(dead.isEmpty(), "FEATURES DEAD:\n  " + dead.joinToString("\n  "))
    }

    // ---- next-word predictions served from the index while the model worker stays busy (the dev85 failure)

    private class Env(val engine: LlmEngine, val posted: ConcurrentLinkedQueue<Runnable>, val postedSignal: () -> Unit) : PredictEnv {
        override fun nowMs() = 1000L
        override fun postMain(r: Runnable) { posted.add(r); postedSignal() }
        override fun modelReady() = engine.state == LlmEngine.State.Ready
        override fun predictor(lead: String, capitalize: Boolean) = PredictIndexStore.predictor(engine, lead, capitalize, null)
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { engine.predict(text, 50, gather, done) }
    }

    private class Sink : PredictSink {
        val preds = ConcurrentLinkedQueue<PredEvent>()
        override fun attachPred(eventId: Long, pred: PredEvent): Boolean { preds.add(pred); return true }
        override fun attachCtx(eventId: Long, ctx: ModelCtx): Boolean = true
        override fun tapPred(slot: Int): Boolean = true
        override fun timing(stage: String, ms: Float, n: Int) {}
    }

    private fun info(w: String) = SuggestedWordInfo(w, "", 100, SuggestedWordInfo.KIND_PREDICTION, Dictionary.PhonyDictionary("null"), SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
    private fun emptyStrip() = SuggestedWords(ArrayList(), null, null, false, false, false, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)

    /**
     * The worker is kept busy the way a slow model and fast typing keep it: a decision request is always waiting (each answered one asks the next). The index build is a chain
     * of background tasks behind such jobs; a worker that never lets one go first never builds the index and no prediction is ever served. The worker's background clock is
     * moved by hand (150 ms at every reading), so "a task has waited 100 ms" needs no real waiting. When the index stands, one strip request is asked and must be answered from it.
     */
    @Test fun aBusyModelWorkerStillBuildsThePredictionIndexAndPredictionsAreServed() {
        val lex = Lexicon.of("fine" to 900L, "good" to 800L, "great" to 700L, "bad" to 100L, "the" to 5000L, "and" to 4000L, "so" to 3000L, "very" to 2000L)
        DecoderShadow.installLexiconForTest(lex)
        DecoderShadow.installNgramForTest(asset())
        val file = File.createTempFile("alive", ".gguf").apply { writeText("GGUF"); deleteOnExit() }
        val backend = FakeBackend().apply {
            firstTokenOf = { w -> if (w == "fine" || w == "good" || w == "great") 11 else 12 }   // the model's first token of each word
            topTokenList = listOf(TokenScore(11, -0.5f))                                           // what the fake model expects next: the words that start with token 11
        }
        val clock = AtomicLong(0)
        val engine = LlmEngine(backend, "", LlmEngine.Settings(threads = 1), nanoClock = { clock.addAndGet(150_000_000L) })
        engine.setModel(file.path, pinned = true)
        val stop = AtomicBoolean(false)
        val built = CountDownLatch(1)
        val posted = ConcurrentLinkedQueue<Runnable>()
        val answered = CountDownLatch(1)
        try {
            // the busy worker: each answered decision asks the next; each answer also asks for the index, as every strip refresh does
            fun decision() {
                engine.score(ScoreRequest("so far we ", listOf("a", "b")), Purpose.DECISION) { _ ->
                    if (PredictIndexStore.predictor(engine, " ", false, null) != null) built.countDown()
                    if (!stop.get()) decision()
                }
            }
            decision()
            assertTrue(built.await(30, TimeUnit.SECONDS), "FEATURE DEAD: the prediction index was never built while the model worker stayed busy (background control tasks starved)")
            stop.set(true)

            val sink = Sink()
            val env = Env(engine, posted) { answered.countDown() }
            val controller = PredictController(env, sink)
            var shown: SuggestedWords? = null
            // the model may still be answering its last decision: the request is retried by the strip's own refresh in the keyboard; here it is asked until it is taken
            val taken = controller.onStripShown(StripRequest(emptyStrip(), "That was ", false, null, { true }, { shown = it }, 77L))
            assertTrue(taken, "FEATURE DEAD: the strip request was not taken although the index stands")
            assertTrue(answered.await(30, TimeUnit.SECONDS), "FEATURE DEAD: the model never answered the prediction request")
            for (r in posted.toList()) r.run()
            val slots = PredictController.slotWords(assertNotNull(shown, "FEATURE DEAD: no next-word prediction reached the strip"))
            assertTrue(slots.any { it in setOf("fine", "good", "great") }, "FEATURE DEAD: the strip shows $slots, not words of the model's tokens")
            assertTrue(sink.preds.isNotEmpty() && sink.preds.last().slots.any { it != null && it.source == 2 }, "FEATURE DEAD: no prediction event from the model's tokens")
        } finally {
            stop.set(true); engine.shutdown(); file.delete()
        }
    }
}
