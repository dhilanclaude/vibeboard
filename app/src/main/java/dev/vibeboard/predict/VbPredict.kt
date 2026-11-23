// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import dev.vibeboard.collect.FieldClass
import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PersonalPredictParams
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.glue.LlmGlueCore
import dev.vibeboard.glue.TextSource
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.LlmPrefs
import dev.vibeboard.llm.LlmRuntime
import dev.vibeboard.llm.PredictResult
import dev.vibeboard.llm.TokenScore
import dev.vibeboard.shadow.FacilitatorUserDict
import dev.vibeboard.shadow.UserDict
import dev.vibeboard.typing.Truecase
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.DictionaryFacilitator
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords

/**
 * The keyboard's entry point of the next-word predictions (see [PredictController] for the rule that decides what the strip shows). The hooks in
 * InputLogic are one line each: [onStripShown] after HeliBoard's predictions were put on the strip, [onPick] when a suggestion is tapped, [onTouch] for
 * every touch. Every entry point swallows its exceptions: the keyboard must never suffer from the model layer.
 */
/** Java-friendly callbacks for the hook in InputLogic */
fun interface CurrentCheck { fun current(): Boolean }
fun interface StripSetter { fun set(words: SuggestedWords) }

object VbPredict {
    @Volatile private var app: Context? = null
    @Volatile private var prefs: SharedPreferences? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** the personal ranking without the model: one worker thread, so the main thread never ranks (PredictController.personalWithoutModel) */
    private val personalWorker by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "vb-personal-predict").apply { isDaemon = true } } }
    @Volatile private var user: UserDict? = null

    private val env = object : PredictEnv {
        override fun nowMs() = android.os.SystemClock.uptimeMillis()
        override fun postMain(r: Runnable) { main.post(r) }
        override fun postMainDelayed(r: Runnable, ms: Long) { main.postDelayed(r, ms) }
        override fun modelReady(): Boolean {
            val a = app ?: return false
            if (!LlmRuntime.modelInstalled(a)) return false
            val e = engine() ?: return false
            when (e.state) {
                LlmEngine.State.Ready -> return true
                // unloaded after idle time or memory pressure: load it in the background now, the next prediction has it (at most one try in 30 s)
                LlmEngine.State.Unloaded -> { val t = android.os.SystemClock.uptimeMillis(); if (t - lastPreload > 30_000L) { lastPreload = t; e.preload() } }
                else -> {}
            }
            return false
        }
        @Volatile private var lastPreload = 0L
        override fun predictor(lead: String, capitalize: Boolean): Predictor? = engine()?.let { PredictIndexStore.predictor(it, lead, capitalize, user) }
        override fun personalTable(): PersonalTable? {
            val params = personalParams(withModel = false) ?: return null
            val store = dev.vibeboard.personal.VbPersonal.modelForUse() ?: return null
            val t = PredictIndexStore.tables() ?: return null
            return PersonalTable(store, params, t.lm, t.lexicon, t.followers)
        }
        override fun display(word: String, capitalize: Boolean) = PredictIndexStore.display(word, capitalize)
        override fun runPersonal(job: Runnable) { personalWorker.execute(job) }
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) {
            val e = engine() ?: return done(LlmOutcome.NoModel)
            // the model-mixed key targets keep this decode's next-token distribution for the next word (dev.vibeboard.engine.ModelKeyPriors)
            try { dev.vibeboard.engine.ModelKeyPriors.requested(e, text) } catch (_: Throwable) {}
            e.predict(text, 50, gather, done)
        }
    }

    private val sink = object : PredictSink {
        override fun attachPred(eventId: Long, pred: PredEvent) = eventId != 0L && VbCollect.attachPred(eventId, pred)
        override fun attachCtx(eventId: Long, ctx: ModelCtx) = eventId != 0L && VbCollect.attachCtx(eventId, ctx)
        override fun tapPred(slot: Int) = VbCollect.tapPred(slot)
        override fun count(metric: String) { VbCollect.countArm(metric) }
        // the personal ranking is timed only while data is collected (numbers only, as for "suggest")
        override fun timing(stage: String, ms: Float, n: Int) { if (stage != PredictController.STAGE_PERSONAL || VbCollect.collecting()) Timing.record(stage, ms, n) }
    }

    /** tests: the field class the collect package would report */
    @Volatile @JvmField var fieldClassForTest: (() -> Int)? = null
    @Volatile private var testController: PredictController? = null
    private val realController by lazy {
        PredictController(env, sink, pauseMs = {
            if (prefs?.getBoolean(VbTypingSettings.PREF_MODEL_PREDICT_PAUSE, VbTypingSettings.DEFAULT_MODEL_PREDICT_PAUSE) == true) PredictController.PAUSE_MS else 0L })
    }
    private val controller: PredictController get() = testController ?: realController
    @JvmStatic fun setControllerForTest(c: PredictController?) { testController = c }

    private fun engine(): LlmEngine? { val a = app ?: return null; return try { LlmRuntime.get(a, prefs).engine } catch (_: Throwable) { null } }

    /** From LatinIME.onCreate. Stores the context only. */
    @JvmStatic fun init(context: Context) {
        try { app = context.applicationContext; prefs = context.applicationContext.prefs() } catch (_: Throwable) {}
    }

    /** Whether the user's switch is on (default on); it only has an effect when a model is installed and loaded. */
    private fun enabled(): Boolean = prefs?.let { LlmPrefs.predictionsEnabled(it) } == true

    /**
     * The settings of the personal next-word predictions when their switch is on (default on), else null: [withModel] for the model's pipeline, otherwise
     * for the strip without the model. The store itself is used only where [dev.vibeboard.personal.VbPersonal.modelForUse] allows it.
     */
    @JvmStatic fun personalParams(withModel: Boolean): PersonalPredictParams? {
        val p = prefs ?: return null
        if (!p.getBoolean(VbTypingSettings.PREF_PERSONAL_PREDICTIONS, VbTypingSettings.DEFAULT_PERSONAL_PREDICTIONS)) return null
        return if (withModel) PersonalPredict.WITH_MODEL else PersonalPredict.WITHOUT_MODEL
    }

    /**
     * Every touch on the keyboard view (keys and strip): [action] = MotionEvent.getActionMasked, [pointerCount]. A touch that goes down voids the request
     * that is running, and nothing replaces the strip while a finger is down.
     */
    @JvmStatic fun onTouch(action: Int, pointerCount: Int) { try { controller.onTouch(action, pointerCount) } catch (_: Throwable) {} }

    /** The text or the field changed under a pending request (a key, a pick, a cursor move). */
    @JvmStatic fun invalidate() { try { controller.invalidate() } catch (_: Throwable) {} }

    /**
     * HeliBoard's predictions [shown] are on the strip (main thread, called from InputLogic.performUpdateSuggestionStripSync). [source] reads the text before the cursor from
     * the connection's cache; [capitalize]: the keyboard capitalises now (a sentence start); [stillCurrent] is true while nothing was
     * typed since; [show] puts words on the strip.
     */
    @JvmStatic fun onStripShown(sv: SettingsValues, shown: SuggestedWords, capitalize: Boolean, source: TextSource, facilitator: DictionaryFacilitator?,
                                stillCurrent: CurrentCheck, show: StripSetter) {
        try {
            if (!shown.isPrediction) return
            val modelOn = enabled()
            if (!modelOn && personalParams(withModel = false) == null) return
            if (!sv.needsToLookupSuggestions() || sv.mIncognitoWithoutOverride || sv.mInputAttributes.mNoLearning) return
            val fieldClass = fieldClassForTest?.invoke() ?: VbCollect.fieldClassId()
            if (fieldClass != 0 && !(sv.mSuggestionsOverridden && fieldClass == FieldClass.NO_LEARNING.id)) return // overridden fields (app asked for no suggestions): shown, never logged: the collector records nothing there
            //  // password, no-learning, incognito, email, address and the app's own fields: the same exclusions as the logs
            val blocked: ((String) -> Boolean)? = if (sv.mBlockPotentiallyOffensive && facilitator != null) { w -> facilitator.vbIsPossiblyOffensive(w) } else null
            user = facilitator?.let { FacilitatorUserDict(it, sv.mBlockPotentiallyOffensive) }
            val text = LlmGlueCoreText.read(source) ?: return
            controller.onStripShown(StripRequest(shown, text, capitalize, blocked, { stillCurrent.current() }, { w -> show.set(w) }, VbCollect.currentEventId()), modelOn)
        } catch (_: Throwable) {
        }
    }

    /** A strip entry was tapped ([shown] = what the keyboard holds as the strip's words). */
    @JvmStatic fun onPick(shown: SuggestedWords?, picked: SuggestedWordInfo) { try { controller.onPick(shown, picked) } catch (_: Throwable) {} }

    /** The text the model reads: the last [LlmGlueCore.READ_CHARS] characters before the cursor with the keyboard's capital rules (Truecase), as for the shadow scoring. */
    private object LlmGlueCoreText {
        fun read(source: TextSource): String? {
            val raw = try { source.textBeforeCursor(LlmGlueCore.READ_CHARS)?.toString() } catch (_: Throwable) { null } ?: return null
            val p = prefs
            return Truecase.apply(raw, raw.length < LlmGlueCore.READ_CHARS, p?.getBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, VbTypingSettings.DEFAULT_LEARNED_CAPITALS) ?: false)
        }
    }
}
