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
import dev.vibeboard.shadow.DualModel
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
            val t = PredictIndexStore.tables() ?: run { dev.vibeboard.shadow.DecoderShadow.wantNgramForPredictions(); return null }
            return PersonalTable(store, params, t.lm, t.lexicon, t.followers)
        }
        override fun shippedStarters(): List<String>? {
            if (personalParams(withModel = false) == null) return null   // the personal predictions are switched off: no starters either (as before)
            if (helium314.keyboard.latin.settings.Settings.getValues()?.mLocale?.language != "en") return null   // the n-gram, and so the list, is English only
            return ShippedStarters.words(app)
        }
        override fun startTable(): PersonalTable? {
            val params = personalParams(withModel = false) ?: return null
            val t = PredictIndexStore.tables() ?: run { dev.vibeboard.shadow.DecoderShadow.wantNgramForPredictions(); return null }
            return PersonalTable(dev.vibeboard.personal.VbPersonal.modelForUse(), params, t.lm, t.lexicon, t.followers)
        }
        override fun display(word: String, capitalize: Boolean) = PredictIndexStore.display(word, capitalize)
        override fun runPersonal(job: Runnable) { personalWorker.execute(job) }
        override fun released() { StripHold.release() }
        override fun whenPersonalMayBeBack(state: dev.vibeboard.engine.predict.PersonalState, tries: Int, r: Runnable): Boolean = when (state) {
            // a write to the store is a few milliseconds, a compaction more: ask again soon
            dev.vibeboard.engine.predict.PersonalState.BUSY -> { main.postDelayed(r, 50L * (tries + 1)); true }
            // not read yet: when the read ends (or after a while, the read may take longer than the strip is worth waiting); a read that already ended without a store: a retry is started, nothing to wait for
            dev.vibeboard.engine.predict.PersonalState.LOADING -> dev.vibeboard.personal.VbPersonal.waitForLoad(r).also { if (it) main.postDelayed(r, 400L * (tries + 1)) }
            else -> false
        }
        /** the shadow comparison of the previous message: one request in vb_shadow_sample_every, by a coin that knows nothing of the text */
        override fun shadowSampled(): Boolean = try { shadowDraw(prefs) } catch (_: Throwable) { false }
        override fun dualRequest(text: String) { try { if (DualModel.on()) DualPredict.onRequest(text, engine(), shadowDraw(prefs)) } catch (_: Throwable) {} }
        override fun submitLow(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) {
            val e = engine() ?: return done(LlmOutcome.NoModel)
            e.predictLow(text, 50, gather, done)
        }
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) {
            val e = engine() ?: return done(LlmOutcome.NoModel)
            // the model-mixed key targets keep this decode's next-token distribution for the next word (dev.vibeboard.engine.ModelKeyPriors)
            try { dev.vibeboard.engine.ModelKeyPriors.requested(e, text) } catch (_: Throwable) {}
            e.predict(text, 50, gather, done)
        }
        override fun submitKeyTable(text: String) {
            val e = engine() ?: return
            val armed = try { dev.vibeboard.engine.ModelKeyPriors.requested(e, text) } catch (_: Throwable) { false }
            if (armed) e.predict(text, 1, { emptyList() }) { }   // only the boundary distribution is used (ModelKeyPriors.boundary); the outcome is dropped
        }
    }

    private val sink = object : PredictSink {
        override fun attachPred(eventId: Long, pred: PredEvent) = eventId != 0L && VbCollect.attachPred(eventId, pred)
        override fun attachCtx(eventId: Long, ctx: ModelCtx) = eventId != 0L && VbCollect.attachCtx(eventId, ctx)
        override fun tapPred(slot: Int) = VbCollect.tapPred(slot)
        override fun count(metric: String) { VbCollect.countArm(metric) }
        override fun startsShown(source: Int) { StartTiming.shown(source) }
        override fun countPrev(name: String) { VbCollect.countOnly("prevmsg." + name) }
        // the personal ranking is timed only while data is collected (numbers only, as for "suggest")
        override fun timing(stage: String, ms: Float, n: Int) { if (stage != PredictController.STAGE_PERSONAL || VbCollect.collecting()) Timing.record(stage, ms, n) }
        override fun inspectOn() = dev.vibeboard.inspect.SuggestInspector.enabled
        override fun inspect(stage: String, outcome: String, ms: Float, ranked: List<dev.vibeboard.engine.predict.Ranked>?, table: List<dev.vibeboard.engine.predict.TableRanked>?, arranged: List<String?>?) {
            dev.vibeboard.inspect.SuggestInspector.stage(dev.vibeboard.inspect.SuggestInspector.StageResult(stage, outcome, ms, ranked, table, arranged))
        }
    }

    /** tests: the field class the collect package would report */
    @Volatile @JvmField var fieldClassForTest: (() -> Int)? = null
    @Volatile private var testController: PredictController? = null
    /** hidden test switch (written with adb on an emulator, whose model is too slow for the 250 ms limit): pref vb_predict_max_age_ms, default [PredictController.MAX_AGE_MS] */
    private val realController by lazy { PredictController(env, sink, try { prefs?.getString("vb_predict_max_age_ms", null)?.toLongOrNull()?.coerceIn(50L, 60_000L) } catch (_: Throwable) { null } ?: PredictController.MAX_AGE_MS) }
    private val controller: PredictController get() = testController ?: realController
    @JvmStatic fun setControllerForTest(c: PredictController?) { testController = c }

    private fun engine(): LlmEngine? { val a = app ?: return null; return try { LlmRuntime.get(a, prefs).engine } catch (_: Throwable) { null } }

    // ---- the previous message as the model's context (in memory only; see MessageMemory)

    /** the previous message(s) of the current field (memory only) */
    @JvmField val messages = MessageMemory()
    /** the context the screen-off receiver is registered on (one per application object) */
    @Volatile private var screenReceiverOn: Context? = null
    /** tests: the uptime clock of the message memory, the lock state */
    @Volatile @JvmField var nowForTest: (() -> Long)? = null
    @Volatile @JvmField var lockedForTest: Boolean? = null
    private fun now(): Long = nowForTest?.invoke() ?: android.os.SystemClock.uptimeMillis()

    private fun prevMessageOn(): Boolean = prefs?.getBoolean(VbTypingSettings.PREF_PREV_MESSAGE_CONTEXT, VbTypingSettings.DEFAULT_PREV_MESSAGE_CONTEXT) == true

    /** the switch is on (the hooks skip all work, including reading the editor, when it is off) */
    @JvmStatic fun prevMessageWanted(): Boolean = try { prevMessageOn() } catch (_: Throwable) { false }

    /** The switch changed (settings screen): off drops what is kept. */
    @JvmStatic fun prevMessagePrefChanged() { try { messages.clear() } catch (_: Throwable) {} }

    private fun locked(): Boolean = lockedForTest ?: try {
        (app?.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isKeyguardLocked ?: false
    } catch (_: Throwable) { false }

    /**
     * The field may hold the previous message as context: not private by any of the keyboard's rules (password, no-learning, incognito, e-mail address, URL,
     * the app's own fields, the device locked; the field class the logs use must be the normal one), and the field takes suggestions.
     */
    private fun memoryAllowed(sv: SettingsValues?): Boolean {
        if (sv == null || !prevMessageOn() || locked() || !dev.vibeboard.collect.Keep.wordsFor(sv)) return false   // Keep.wordsFor: the one gate of per-field word learning (incognito, no-learning and the user's incognito switch refuse unless the class's "learn words here" switch is on)
        if (!sv.needsToLookupSuggestions()) return false
        val ia = sv.mInputAttributes
        if (ia.mIsPasswordField) return false
        if (ia.mTargetApplicationPackageName == app?.packageName) return false
        if (ia.mInputType and android.text.InputType.TYPE_MASK_CLASS == android.text.InputType.TYPE_CLASS_TEXT) {
            val v = ia.mInputType and android.text.InputType.TYPE_MASK_VARIATION
            if (v == android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || v == android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
                || v == android.text.InputType.TYPE_TEXT_VARIATION_URI || v == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                || v == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) return false
        }
        return true
    }

    /** the field's class is one whose messages are remembered: an ordinary field, or a private one with the machinery (no-learning, incognito) whose "learn words here" switch is on */
    private fun fieldNormal(): Boolean {
        val id = fieldClassForTest?.invoke() ?: VbCollect.fieldClassId()
        return id == FieldClass.NORMAL.id || ((id == FieldClass.NO_LEARNING.id || id == FieldClass.INCOGNITO.id) && dev.vibeboard.collect.Keep.isPrivate() && dev.vibeboard.collect.Keep.allowedWords())
    }

    /**
     * A field starts (InputLogic.startInput, before the keyboard's own state is reset): [pkg], [fieldId] and [inputType] name the field; [selStart]/[selEnd]
     * its initial selection; [textAfter] the text after the cursor if the editor told (null: unknown); [oldText] the text the keyboard held before the start,
     * read from its cache only. The same field starting again empty after it held text is a send (some apps restart the field instead of emptying it).
     */
    @JvmStatic fun onFieldStart(sv: SettingsValues?, pkg: String?, fieldId: Int, inputType: Int, selStart: Int, selEnd: Int, textAfter: CharSequence?, oldText: CharSequence?) {
        try {
            shadowReset()
            if (!memoryAllowed(sv)) { messages.startField(null); return }
            val key = "$pkg|$fieldId|$inputType"
            if (key == messages.currentField && selStart <= 0 && selEnd <= 0 && textAfter.isNullOrEmpty() && !oldText.isNullOrEmpty()) messages.sent(key, oldText, now())
            else messages.startField(key)
        } catch (_: Throwable) {
        }
    }

    /**
     * The editor moved the cursor to the start of the field and nothing follows it (InputLogic.onUpdateSelection, a change the keyboard did not make):
     * the app emptied the field. [oldText] is the text the keyboard held before (its cache only).
     */
    @JvmStatic fun onFieldEmptied(sv: SettingsValues?, oldText: CharSequence?) {
        try {
            shadowReset()
            if (!memoryAllowed(sv) || !fieldNormal()) { messages.clear(); return }
            messages.sent(messages.currentField, oldText, now())
        } catch (_: Throwable) {
        }
    }

    /** The folded last word of the previous message when the current field is at its start and one is kept (for the store's message-start counts). */
    @JvmStatic fun previousMessageLastWord(): String? = try {
        messages.last(messages.currentField, now())?.let { dev.vibeboard.engine.personal.Boundary.at(it + "\n", false)?.before }
    } catch (_: Throwable) { null }

    /** From LatinIME.onCreate. Stores the context; the message memory is dropped whenever the screen turns off. */
    @JvmStatic fun init(context: Context) {
        try { app = context.applicationContext; prefs = context.applicationContext.prefs() } catch (_: Throwable) {}
        try {
            val ac = context.applicationContext
            if (screenReceiverOn !== ac) {
                val r = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context?, i: android.content.Intent?) { messages.clear() } }
                androidx.core.content.ContextCompat.registerReceiver(ac, r, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF),
                    androidx.core.content.ContextCompat.RECEIVER_EXPORTED)   // a protected system broadcast: only the system sends it, and it can only drop the memory
                screenReceiverOn = ac
            }
        } catch (_: Throwable) {}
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
    @JvmStatic fun onTouch(action: Int, pointerCount: Int) {
        try { controller.onTouch(action, pointerCount) } catch (_: Throwable) {}
        if (action == PredictController.ACTION_DOWN) StripHold.release()   // a finger acts on the strip it sees: a waiting picture is drawn now
    }

    /**
     * How long the keyboard's own next-word strip may wait for the model's answer ([StripHold]): the controller's estimate while the predictions are
     * on and the model is loaded, else 0.
     */
    @JvmStatic fun holdMs(): Long = try {
        val e = if (enabled()) engine() else null
        if (e != null && e.state == LlmEngine.State.Ready) controller.holdMs() else 0L
    } catch (_: Throwable) { 0L }

    /** The text or the field changed under a pending request (a key, a pick, a cursor move). */
    @JvmStatic fun invalidate() { try { controller.invalidate() } catch (_: Throwable) {} }

    /** the hidden switch of the previous-message shadow comparison (adb on an emulator): off by default since generation 1 of DefaultGenerations (it only measures) */
    const val PREF_PREVMSG_SHADOW = "vb_prevmsg_shadow"
    const val DEFAULT_PREVMSG_SHADOW = false

    /**
     * Whether this request is drawn for the shadow comparison of the previous message (which asks the model twice more, at the lowest priority): never with the switch
     * [PREF_PREVMSG_SHADOW] off, whatever the sampling rate; else one in vb_shadow_sample_every, by a coin that knows nothing of the text. A switch that is not a boolean counts as off.
     * [random] draws below its argument (tests).
     */
    @JvmStatic @JvmOverloads fun shadowDraw(p: SharedPreferences?, random: (Int) -> Int = { java.util.concurrent.ThreadLocalRandom.current().nextInt(it) }): Boolean {
        val on = try { p?.getBoolean(PREF_PREVMSG_SHADOW, DEFAULT_PREVMSG_SHADOW) ?: DEFAULT_PREVMSG_SHADOW } catch (_: ClassCastException) { false }
        if (!on) return false
        val every = (p?.getString(dev.vibeboard.glue.LlmGlueCore.PREF_SHADOW_SAMPLE_EVERY, null)?.toIntOrNull() ?: p?.let { dev.vibeboard.auto.AutoSettings.valueFor(it, dev.vibeboard.glue.LlmGlueCore.PREF_SHADOW_SAMPLE_EVERY) } ?: dev.vibeboard.glue.LlmGlueCore.DEFAULT_SHADOW_SAMPLE_EVERY).coerceIn(1, dev.vibeboard.glue.LlmGlueCore.MAX_SAMPLE_EVERY)
        return every <= 1 || random(every) == 0
    }

    /**
     * A word was re-opened by a cursor move (main thread, InputLogic): the key targets' letter table of the model for it, from the text before the word, as for the first
     * word of a field (docs section 58): a table is otherwise made only inside a next-word prediction, which a re-opened word does not ask for. [wordChars]: the letters of
     * the word before the cursor (they are not part of the context). Nothing reaches the strip; the outcome is dropped.
     */
    @JvmStatic fun keyTableAfterResume(sv: SettingsValues, source: TextSource, wordChars: Int) = keyTableNow(sv, source, wordChars, "pred.key_table_resume")

    /**
     * A word was committed (a Space, a punctuation mark, a line break, a pick: main thread, InputLogic, right after the key prior of the new word start was asked for): the
     * model's letter table of the word that follows is asked for at once. It used to come only from the next-word prediction of the suggestion strip, which HeliBoard posts with
     * a delay of 100 ms and which a letter typed sooner makes moot, so that a word whose first letter followed the Space quickly never had a table.
     */
    @JvmStatic fun keyTableAtWordStart(sv: SettingsValues, source: TextSource) = keyTableNow(sv, source, 0, "pred.key_table_start")

    /** hidden preference (no setting, not in the search): false = no request at the touch-down of Space or a mark (docs section 82); default true */
    const val PREF_TABLE_SPECULATE = "vb_table_speculate"
    /** the hook of the input logic for [specAtDown] (set by InputLogic; one per keyboard service) */
    fun interface SpecHook { fun down(code: Int) }
    @Volatile @JvmField var specHook: SpecHook? = null

    /**
     * A finger went down on the key [code] (main thread, VbTouch): on Space or a mark that ends a sentence or a clause the input logic asks for the model's letter table of the
     * word that follows, before the key is released and commits ([keyTableSpeculate]). A speculation that no commit has taken up by now is dropped first.
     */
    @JvmStatic fun specAtDown(code: Int) {
        try {
            dev.vibeboard.engine.ModelKeyPriors.expireSpeculation()
            if (code == 32 || code == '.'.code || code == ','.code || code == ';'.code || code == ':'.code || code == '!'.code || code == '?'.code) specHook?.down(code)
        } catch (_: Throwable) {
        }
    }

    /**
     * Space or a mark is going down with [typed] being composed and [word] what the commit would leave in its place (the strip's automatic correction, else the typed word): the
     * table for the text before the cursor as it will be after the commit ([word] and [sep], the key's character) is asked for now, about the press time (40 to 100 ms) before the
     * commit asks for it; [dev.vibeboard.engine.ModelKeyPriors.adoptSpeculation] takes it over at the commit when the text is the same, drops it when it is not (docs section 82).
     */
    @JvmStatic fun keyTableSpeculate(sv: SettingsValues, source: TextSource, typed: String, word: String, sep: String) {
        try {
            if (!enabled() || !sv.needsToLookupSuggestions() || !dev.vibeboard.engine.ModelKeyPriors.wanted() || !env.modelReady()) return
            if (prefs?.getBoolean(PREF_TABLE_SPECULATE, true) == false) return   // hidden switch (adb): measure with and without
            val fieldClass = fieldClassForTest?.invoke() ?: VbCollect.fieldClassId()
            if (FieldClass.values().firstOrNull { it.id == fieldClass }?.machinery != true) return
            val t0 = System.nanoTime()
            val text = LlmGlueCoreText.readAfter(source, typed, word + sep) ?: return
            val e = engine() ?: return
            dev.vibeboard.engine.ModelKeyPriors.speculate(e, text)
            Timing.recordHist("key_spec_main", (System.nanoTime() - t0) / 1e6f, 1)   // the main thread's share (reading the text, the request)
        } catch (_: Throwable) {
        }
    }

    private fun keyTableNow(sv: SettingsValues, source: TextSource, wordChars: Int, counter: String) {
        try {
            if (!enabled() || !sv.needsToLookupSuggestions() || !dev.vibeboard.engine.ModelKeyPriors.wanted() || !env.modelReady()) return
            val fieldClass = fieldClassForTest?.invoke() ?: VbCollect.fieldClassId()
            if (FieldClass.values().firstOrNull { it.id == fieldClass }?.machinery != true) return
            val text = LlmGlueCoreText.readBefore(source, wordChars) ?: return
            // a speculative request made at the touch-down of the key that committed (docs section 82) for this very text is this commit's request: nothing is asked again
            if (wordChars == 0 && text.isNotEmpty() && dev.vibeboard.engine.ModelKeyPriors.adoptSpeculation(text)) { VbCollect.countArm("pred.key_table_spec"); return }
            if (text.isEmpty() || dev.vibeboard.engine.ModelKeyPriors.alreadyAsked(text)) return   // nothing to read, or this very text is being read already
            val e = engine() ?: return
            val slot = dev.vibeboard.engine.KeyPriors.slot()
            if (dev.vibeboard.engine.ModelKeyPriors.requested(e, text, counter.substringAfterLast("_"))) { VbCollect.countArm(counter); e.predictTable(text) { o -> dev.vibeboard.engine.ModelKeyPriors.answered(slot, o is dev.vibeboard.llm.LlmOutcome.Done) } }   // the outcome is dropped: only the boundary tap uses it
        } catch (_: Throwable) {
        }
    }


    /**
     * HeliBoard's predictions [shown] are on the strip (main thread, called from InputLogic.performUpdateSuggestionStripSync). [source] reads the text before the cursor from
     * the connection's cache; [capitalize]: the keyboard capitalizes now (a sentence start); [stillCurrent] is true while nothing was
     * typed since; [show] puts words on the strip.
     */
    @JvmStatic @JvmOverloads fun onStripShown(sv: SettingsValues, shown: SuggestedWords, capitalize: Boolean, source: TextSource, facilitator: DictionaryFacilitator?,
                                stillCurrent: CurrentCheck, show: StripSetter, atFieldStart: Boolean = false, held: Boolean = false) {
        var requested = false
        try {
            // HeliBoard shows its neutral strip instead of an empty prediction list (no sentence starts in its dictionary): at a sentence, line or field
            // start an empty neutral strip counts as an empty prediction strip, so that the table, the store and the model can fill it
            val startEmpty = !shown.isPrediction && (shown.isEmpty() || shown is helium314.keyboard.latin.suggestions.PunctuationSuggestions) // the neutral strip: nothing, or the punctuation list
            if (!shown.isPrediction && !startEmpty) return
            val modelOn = enabled()
            if (!modelOn && personalParams(withModel = false) == null) return
            if (!sv.needsToLookupSuggestions()) return
            val fieldClass = fieldClassForTest?.invoke() ?: VbCollect.fieldClassId()
            // private fields (incognito, no-learning, no suggestions asked for, the incognito switch) as an ordinary field: shown, nothing kept
            // (the log and the counters refuse there, dev.vibeboard.collect.Keep); password, e-mail, address, the app's own fields: nothing
            if (FieldClass.values().firstOrNull { it.id == fieldClass }?.machinery != true) return
            val blocked: ((String) -> Boolean)? = if (sv.mBlockPotentiallyOffensive && facilitator != null) { w -> facilitator.vbIsPossiblyOffensive(w) } else null
            user = facilitator?.let { FacilitatorUserDict(it, sv.mBlockPotentiallyOffensive) }
            val text = LlmGlueCoreText.read(source) ?: return
            val whole = text.length < LlmGlueCore.READ_CHARS
            if (startEmpty) { if (dev.vibeboard.engine.personal.Boundary.at(text, whole) != null) sink.count("pred.start_from_neutral") } // a boundary or not: the neutral strip is filled in both (dev.vibeboard.strip.NeverEmpty)
            val strip = if (startEmpty) SuggestedWords(ArrayList(), null, null, false, false, false, helium314.keyboard.latin.InputStyle.BEGINNING_OF_SENTENCE_PREDICTION,
                shown.sequenceNumber) else shown
            // the previous message(s) of this field while a new message is typed (the whole field is read), only with the model and the switch on
            val prefix = if (modelOn && whole && memoryAllowed(sv) && fieldNormal()) messages.prefix(messages.currentField, now()) { m -> LlmGlueCoreText.form(m) } else ""
            requested = controller.onStripShown(StripRequest(strip, text, capitalize, blocked, { stillCurrent.current() }, { w -> show.set(w) }, VbCollect.currentEventId(), whole, prefix, messageId = messages.epoch, neutral = startEmpty || shown.isEmpty(), held = held), modelOn && !atFieldStart) // at a field start the model is never asked (no word before the cursor): not even loaded for it (modelReady preloads)
        } catch (_: Throwable) {
        } finally {
            if (!requested) StripHold.release()   // no model request: a waiting picture of the keyboard's own is drawn now
        }
    }

    /** The user committed the word [word] (InputLogic, after the commit): the previous-message shadow comparison counts it (numbers only). */
    @JvmStatic fun onWordCommitted(word: String) { try { controller.shadow.onCommitted(word) } catch (_: Throwable) {}; try { DualPredict.onCommitted(word) } catch (_: Throwable) {} }

    /** A field change, a cursor move or a send: a pending shadow sample is void. */
    @JvmStatic fun shadowReset() { try { controller.shadow.reset() } catch (_: Throwable) {} }

    /** A strip entry was tapped ([shown] = what the keyboard holds as the strip's words). */
    @JvmStatic fun onPick(shown: SuggestedWords?, picked: SuggestedWordInfo) { try { controller.onPick(shown, picked) } catch (_: Throwable) {} }

    /** The text the model reads: the last [LlmGlueCore.READ_CHARS] characters before the cursor with the keyboard's capital rules (Truecase), as for the shadow scoring. */
    private object LlmGlueCoreText {
        fun read(source: TextSource): String? {
            val raw = try { source.textBeforeCursor(LlmGlueCore.READ_CHARS)?.toString() } catch (_: Throwable) { null } ?: return null
            val p = prefs
            return Truecase.apply(raw, raw.length < LlmGlueCore.READ_CHARS, p?.getBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, VbTypingSettings.DEFAULT_LEARNED_CAPITALS) ?: false)
        }
        /** the text before the cursor without the last [dropChars] characters (the letters of a re-opened word), in the form the model reads; null if it cannot be read */
        fun readBefore(source: TextSource, dropChars: Int): String? {
            val raw = try { source.textBeforeCursor(LlmGlueCore.READ_CHARS)?.toString() } catch (_: Throwable) { null } ?: return null
            if (dropChars < 0 || raw.length < dropChars) return null
            return Truecase.apply(raw.substring(0, raw.length - dropChars), raw.length < LlmGlueCore.READ_CHARS, prefs?.getBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, VbTypingSettings.DEFAULT_LEARNED_CAPITALS) ?: false)
        }
        /**
         * The text before the cursor as the model will read it after the composing word [typed] (the last characters of the text before the cursor) has been replaced by [append]
         * (the word that will be committed and the separator): the same form as [read] gives at the commit; null if the text does not end with [typed] or cannot be read.
         */
        fun readAfter(source: TextSource, typed: String, append: String): String? {
            val raw = try { source.textBeforeCursor(LlmGlueCore.READ_CHARS + 64)?.toString() } catch (_: Throwable) { null } ?: return null
            if (typed.isEmpty() || !raw.endsWith(typed)) return null
            val whole = raw.substring(0, raw.length - typed.length) + append
            val complete = whole.length < LlmGlueCore.READ_CHARS && raw.length < LlmGlueCore.READ_CHARS + 64
            return Truecase.apply(if (whole.length > LlmGlueCore.READ_CHARS) whole.substring(whole.length - LlmGlueCore.READ_CHARS) else whole, complete,
                prefs?.getBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, VbTypingSettings.DEFAULT_LEARNED_CAPITALS) ?: false)
        }
        /** a whole earlier message in the form the model reads */
        fun form(message: String): String =
            Truecase.apply(message, true, prefs?.getBoolean(VbTypingSettings.PREF_LEARNED_CAPITALS, VbTypingSettings.DEFAULT_LEARNED_CAPITALS) ?: false)
    }
}
