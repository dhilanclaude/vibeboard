// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import android.content.SharedPreferences
import dev.vibeboard.auto.AutoRules.ChooserState
import dev.vibeboard.collect.BuildMark
import dev.vibeboard.collect.Cpu
import dev.vibeboard.llm.LlmAuto
import dev.vibeboard.llm.LlmPrefs
import dev.vibeboard.llm.LlmRuntime
import dev.vibeboard.llm.ThreadCpu
import helium314.keyboard.latin.utils.prefs

/**
 * "Let the keyboard choose" (docs/engine-decoder.md, "Automatic settings"): which technical settings the keyboard picks for this phone, from this phone's own measurements.
 *
 * THE UPGRADE RULE (a project decision, 2026-12-04): the switch is on by default, for new installs and existing ones alike, BUT a setting the person already set by hand stays manual. A stored
 * preference IS the person's choice ([AutoRules.isManual]); only a setting with no stored value can be automatic. The automatic value is never written to that preference: it lives in
 * this object's own numbers ([STATE_PREF]), and the setting's reader asks [valueFor] only when nothing is stored. So a manual change takes the setting out of automatic by itself (it
 * writes the preference), and "back to automatic" is removing the stored value ([backToAutomatic]).
 *
 * Phase A (device-measured): the model wait (from the answers' lag after the Space), the model's thread arrangement (preset and waiting vs spinning, by a crossover over typing
 * sessions), the shadow scoring rate (from the share of answers in time). Every change is decided and applied only at the start of a field (never in the middle of a word), logged in
 * numbers, and follows the rules of [AutoRules] (two confirmations apart, cooldown, safety fallbacks).
 *
 * Stored: one preference [STATE_PREF], a list of integers (counts, the chosen values, a log of at most [LOG_MAX] changes), nothing else, about 0.7 KB.
 */
object AutoSettings {
    const val PREF_ON = "vb_auto_settings"
    const val DEFAULT_ON = true
    const val STATE_PREF = "vb_auto_state"
    const val LOG_MAX = 12

    const val K_WAIT = "vb_llm_wait_ms"
    const val K_PRESET = "vb_llm_thread_preset"
    const val K_SPIN = "vb_llm_threads_wait"
    const val K_SAMPLE = "vb_shadow_sample_every"
    /** the settings Phase A may choose, in the order of the numbers in the log (index = the key id) */
    /** phase B (typing-based): the learned decision weights (one-way switch-on) and the spelling channel (two-way, both from shadow comparisons on the person's own words) */
    const val K_LEARN = "vb_learned_weights"
    const val K_SPELL = "vb_spelling_channel"
    /** "Key targets over function keys": the switch only; the choice of which function keys (all or narrow) stays the person's */
    const val K_FN = "vb_function_key_targets"
    /** phase C: settings compared in shadow with the same rule ([Duel]); only the ones built so far are active */
    const val K_PUNCT = "vb_punct_model"
    const val K_SPLIT = "vb_eager_split"
    const val K_REPAIR = "vb_repair_missing_spaces"
    const val K_STRAY = "vb_repair_stray_spaces"
    const val K_NUMROW = "vb_number_row_by_touch"
    /** the forgiving space bar: chosen from the share of space taps it saves (dev.vibeboard.auto.AutoSpace), not by a duel; its numbers are stored in their own preference ([AutoSpace.PREF]) */
    const val K_FORGIVE = "vb_space_forgiving"
    /** label only: the context weight learns by itself (dev.vibeboard.engine.learn.GammaEstimator); nothing is chosen here */
    const val K_GAMMA = "vb_learn_gamma"
    /**
     * One setting decided by a duel: the two states are compared on the person's own typing (the shadow decides each case with the other state while the real one acts) and scored against what they finally kept.
     * The one mechanism of the spelling channel, the function-key targets, the comma and period model, the run-together split, the two space repairs and the number row: [c] its chooser, [min] the labeled
     * cases needed, [lower] the lower bound a switch needs ([AutoRulesB.proposeDuel]), [curOn] the live state. The tally [cur]/[alt] (and [same], the spelling channel's words where both decided alike) restarts
     * whenever the live state changes under it ([under], 1 on, 0 off, -1 none).
     * [eager]: the comparison window follows the stored value at every look (the spelling channel and the function keys; the others at each evaluation); [mirror] hears every change of the window.
     */
    class Duel(val key: String, val c: Int, val default: Boolean, val min: Long, val lower: Double, val hasSame: Boolean = false, val eager: Boolean = false, private val mirror: ((Boolean) -> Unit)? = null, val curOn: () -> Boolean) {
        var cur = 0L; var alt = 0L; var same = 0L; var under = -1
        @Volatile var wanted = false
            set(v) { field = v; mirror?.invoke(v) }
        fun clearTally() { cur = 0; alt = 0; same = 0 }
        fun forget() { clearTally(); under = -1 }
        /** the live state is [curOn]: a tally counted under the other state starts again; true when it did */
        fun countUnder(curOn: Boolean): Boolean { val u = if (curOn) 1 else 0; if (under == u) return false; clearTally(); under = u; return true }
        /** one labeled case: [result] 0 both states decided alike (only where [hasSame]), 1 the state in effect matched what the person kept, 2 the other did, 3 neither */
        fun count(result: Int) { when (result) { 0 -> if (hasSame) same++; 1 -> cur++; 2 -> alt++ } }
        /** the tally as the stored numbers (the stored layout is older than this class: cur, alt, [same], under) and the exact inverse */
        fun writeTally(out: MutableList<Long>) { out += cur; out += alt; if (hasSame) out += same; out += under.toLong() }
        fun readTally(next: () -> Long) { cur = next(); alt = next(); if (hasSame) same = next(); under = next().toInt() }
    }
    private val SPELL = Duel(K_SPELL, C_SPELL, dev.vibeboard.shadow.LiveDecoder.DEFAULT_SPELLING_CHANNEL, AutoRulesB.SPELL_MIN, AutoRulesB.SPELL_LOWER, hasSame = true, eager = true) { dev.vibeboard.shadow.LiveDecoder.spellingChannel }
    private val FN = Duel(K_FN, C_FN, dev.vibeboard.engine.FnKeys.DEFAULT, AutoRulesB.FN_MIN, AutoRulesB.FN_LOWER, eager = true, mirror = { dev.vibeboard.engine.FnKeys.shadowWanted = it }) { dev.vibeboard.engine.FnKeys.on }
    private val DUELS = listOf(
        Duel(K_PUNCT, C_PUNCT, dev.vibeboard.engine.KeyPriors.DEFAULT_PUNCT_MODEL, 60L, 0.6) { dev.vibeboard.engine.KeyPriors.punctModel },
        Duel(K_SPLIT, C_SPLIT, dev.vibeboard.shadow.LiveDecoder.DEFAULT_EAGER_SPLIT, 60L, 0.6) { dev.vibeboard.shadow.LiveDecoder.eagerSplit },
        // the two space repairs act on their own and the person can restore what they did: the cases are the repairs made, the restored ones count for the other state (off); one way, off only when clearly harmful
        Duel(K_REPAIR, C_REPAIR, dev.vibeboard.shadow.SpaceRepair.DEFAULT, 60L, 0.6) { dev.vibeboard.shadow.SpaceRepair.enabled },
        Duel(K_STRAY, C_STRAY, dev.vibeboard.shadow.StrayJoin.DEFAULT, 60L, 0.6) { dev.vibeboard.shadow.StrayJoin.enabled },
        Duel(K_NUMROW, C_NUMROW, dev.vibeboard.engine.KeyPriors.DEFAULT_NUMBER_ROW_TOUCH, 60L, 0.6) { dev.vibeboard.engine.KeyPriors.numberRowByTouch },
    )
    /** every duel in the order they are looked at (and logged): the spelling channel, the five of phase C, the function keys */
    private val ALL = listOf(SPELL) + DUELS + listOf(FN)
    private fun duelOf(key: String): Duel? = ALL.firstOrNull { it.key == key }
    private fun duelOfChooser(c: Int): Duel? = ALL.firstOrNull { it.c == c }
    val KEYS = listOf(K_WAIT, K_PRESET, K_SPIN, K_SAMPLE, K_LEARN, K_SPELL, K_FN) + DUELS.map { it.key } + listOf(K_FORGIVE)

    /**
     * Settings that are NEVER automatic, whatever a later phase adds (project decisions, 2026-12-04): the key target mode, and the touch tail (it stays at its default, off, and is in no comparison window and has no
     * "Automatic" label). A test keeps [KEYS] and every chooser away from them.
     */
    val NEVER_AUTOMATIC: Set<String> = setOf("vb_key_targets", "vb_touch_tail", "vb_swipe_typing")   // swipe typing stays the person's choice (on by default for fresh installs since generation 14)

    const val C_WAIT = 0
    const val C_ARM = 1
    const val C_SAMPLE = 2
    const val C_LEARN = 3
    const val C_SPELL = 4
    const val C_FN = 5
    const val C_PUNCT = 6
    const val C_SPLIT = 7
    const val C_REPAIR = 8
    const val C_STRAY = 9
    const val C_NUMROW = 10
    const val C_FORGIVE = 11
    private const val NBASE = 3          // the choosers of phase A: their numbers come first in the stored list; phase B's follow at its end
    private const val NCHOOSERS = 12
    private val NLAG = AutoRules.LAG_BOUNDS.size + 1
    private val NANS = AutoRules.ANS_BOUNDS.size + 1

    @Volatile @JvmField var on: Boolean = DEFAULT_ON

    // ---- the persisted numbers (see [encode]); all guarded by this object's lock
    private var deviceHash = 0L
    private var modelMark = 0L
    private val states = Array(NCHOOSERS) { ChooserState() }
    private val evidence = LongArray(NCHOOSERS) { -1L }     // the number the last decision rested on (a percent x 10, or an answer time in ms): for the plain sentence
    private var totalWords = 0L
    private var lastEvalWords = -1L
    private val lag = IntArray(NLAG); private var never = 0; private var asked = 0; private var inTime = 0
    private var tourActive = false; private var tourRound = 0; private var tourArm = 0
    private val tour = Array(AutoRules.ARMS.size) { ArmAcc() }
    private val log = ArrayList<LongArray>()
    private var loaded = false
    // phase B: the learned-weights check's numbers (the duels keep their own tallies)
    private var learnedSeen = 0L      // differing words seen by the learned-weights check at its last look (memory only)
    private var learnedEvents = 0L    // the learner's judged words at that look (memory only)
    private var lastBEval = -1L
    // the safety fallbacks: the in-time share of the asked decisions since the last choice of the wait or the arrangement (a running window), the share before that choice (x 1000), and the word count until which choosing is paused after a crash
    private var safeAsked = 0; private var safeInTime = 0; private var safeBefore = 1000L
    private var pausedUntil = -1L
    /** options during which the keyboard crashed or hit an ANR, never tried again: (chooser * 100000 + value) of each, numbers only; cleared when the device or the model changes (see [resetDevice]) */
    private val banned = ArrayList<Long>()

    private class ArmAcc { var words = 0L; var asked = 0; var inTime = 0; var cpuUs = 0L; var bad = false; val hist = IntArray(NANS); fun clear() { words = 0; asked = 0; inTime = 0; cpuUs = 0; bad = false; hist.fill(0) } }

    // ---- not persisted
    private var lastWordsSeen = -1L; private var lastCpuNs = -1L
    private var slotWords = 0L
    private var dirtyWords = 0L

    // ------------------------------------------------------------------ reading (the setting's reader asks here when nothing is stored)

    /** the automatic value of [key] for a reader whose [prefs] hold no value for it; null: use the default (switch off, nothing decided, or the person's own value stored) */
    @JvmStatic @Synchronized fun valueFor(prefs: SharedPreferences, key: String): Int? {
        if (!on || !enabled(prefs) || prefs.contains(key)) return null   // (the stored switch too: before the first field of a process `on` still holds its default)
        ensureLoaded(prefs)
        return when (key) {
            K_WAIT -> states[C_WAIT].takeIf { it.phase == AutoRules.DECIDED }?.value
            K_SAMPLE -> states[C_SAMPLE].takeIf { it.phase == AutoRules.DECIDED }?.value
            K_LEARN -> states[C_LEARN].takeIf { it.phase == AutoRules.DECIDED }?.value
            K_FORGIVE -> states[C_FORGIVE].takeIf { it.phase == AutoRules.DECIDED }?.value
            else -> duelOf(key)?.let { d -> states[d.c].takeIf { it.phase == AutoRules.DECIDED }?.value }   // (the preset and the waiting flag are read through [LlmAuto] by the llm layer)
        }
    }

    /** whether the person set [key] (a stored value): the manual state */
    @JvmStatic fun isManual(prefs: SharedPreferences, key: String): Boolean = AutoRules.isManual(prefs.contains(key))

    /** the master switch as stored (default on) */
    @JvmStatic fun enabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_ON, DEFAULT_ON)

    /** the switch was changed (or the app started): follow it; with it off every automatic value stops acting */
    @JvmStatic @Synchronized fun refresh(prefs: SharedPreferences) {
        val e = enabled(prefs)
        on = e
        if (!e) {
            if (LlmAuto.preset != -1 || LlmAuto.wait != -1) engineStale = true   // the running engine still has the automatic arrangement: put the standard back (see [fieldStarted], [refresh] with a context)
            LlmAuto.preset = -1; LlmAuto.wait = -1
        } else { ensureLoaded(prefs); applyArm(prefs) }
        mirrorSpace()
    }

    /** the engine was told an automatic arrangement that is no longer in effect (the switch went off) and has not been told the standard yet */
    private var engineStale = false

    /** [refresh], and when the switch went off, the running engine gets the standard thread arrangement back at once */
    @JvmStatic @Synchronized fun refresh(context: Context, prefs: SharedPreferences) {
        refresh(prefs)
        if (!on && engineStale) { engineStale = false; applyEngine(context, prefs) }
    }

    // ------------------------------------------------------------------ evidence (called from the typing path: cheap, no allocation beyond a few ints)

    /** one word the model was asked about, from the decision record: [answerMs]/[commitMs] from the request (null: never answered), [inTime] the existing in-time flag */
    @JvmStatic @Synchronized fun onAsked(inTimeFlag: Boolean, answerMs: Float?, commitMs: Float?) {
        if (!on) return
        asked++
        if (inTimeFlag) inTime++
        safeAsked++; if (inTimeFlag) safeInTime++
        if (safeAsked >= 2 * AutoRules.SAFETY_MIN_ASKED) { safeAsked /= 2; safeInTime /= 2 }   // a running window of 200 to 400 decisions
        if (answerMs == null || commitMs == null) never++ else lag[AutoRules.lagBucket(answerMs - commitMs)]++
        if (tourActive) {
            val a = tour[tourArm]
            a.asked++; if (inTimeFlag) a.inTime++
            a.hist[if (answerMs == null) NANS - 1 else AutoRules.ansBucket(answerMs)]++
        }
    }

    // ------------------------------------------------------------------ field start: evaluate, rotate, apply (never in the middle of a word)

    /** called when a field starts (before the person types in it): the only place a decision is made or applied */
    @JvmStatic @Synchronized fun fieldStarted(context: Context) {
        val prefs = context.prefs()
        adoptLegacyState(context, prefs)
        if (legacyFailed) return
        refresh(prefs)
        if (!on) { if (engineStale) { engineStale = false; applyEngine(context, prefs) }; return }
        if (lastWordsSeen < 0) lastWordsSeen = 0   // the word count of a process starts at 0: the words of the first field are counted too
        val pr = probeFor(context) ?: return   // the measurements are read off the main thread; the first field of a process only asks for them
        val w = Cpu.wordsNow(); val cpu = pr.cpuNs
        val dWords = if (lastWordsSeen < 0 || w < lastWordsSeen) 0L else w - lastWordsSeen
        val dCpu = if (lastCpuNs < 0 || cpu < lastCpuNs) 0L else cpu - lastCpuNs
        lastWordsSeen = w; lastCpuNs = cpu
        totalWords += dWords; dirtyWords += dWords; slotWords += dWords
        var changed = false
        if (tourActive) { val a = tour[tourArm]; a.words += dWords; a.cpuUs += dCpu / 1000 }
        changed = changed or checkMarkers(context, prefs)
        if (totalWords < pausedUntil) changed = holdForPause(context, prefs) or changed   // after a crash: no decision, no tournament, no comparison until the pause ends
        else {
            changed = changed or checkSafety(context, prefs)
            changed = changed or evaluateWait(prefs)
            changed = changed or runTournament(context, prefs, pr.installed)
            changed = changed or evaluateTyping(prefs)
        }
        if (changed || dirtyWords >= 25) { save(prefs); dirtyWords = 0 }
        mirrorSpace()
    }

    private fun checkMarkers(context: Context, prefs: SharedPreferences): Boolean {
        val dev = android.os.Build.FINGERPRINT.hashCode().toLong()
        val mark = LlmRuntime.modelMarker
        var ch = false
        if (deviceHash != dev) { if (deviceHash != 0L) resetDevice(); deviceHash = dev; ch = true }   // a restored backup or a system update: measure again
        if (mark != 0L && modelMark != mark) { if (modelMark != 0L) resetDevice(); modelMark = mark; ch = true }   // no model (0) keeps the last real one: a delete and then another model is a change of model
        return ch
    }

    private fun resetDevice() {
        states[C_WAIT] = ChooserState(); states[C_ARM] = ChooserState(); states[C_SAMPLE] = ChooserState()
        lag.fill(0); never = 0; asked = 0; inTime = 0; tourActive = false; tourRound = 0; tourArm = 0; tour.forEach { it.clear() }
        safeAsked = 0; safeInTime = 0; safeBefore = 1000L
        banned.clear()   // another phone or another model: what crashed before says nothing about it
        LlmAuto.preset = -1; LlmAuto.wait = -1
    }

    // ------------------------------------------------------------------ where the list is stored

    /**
     * The list was stored in the credential-encrypted preferences file until 0.3.2-rc16, while every reader (the switch, the manual check, [valueFor], the export) uses the device-protected one
     * ([prefs], the file of all other settings). A new process read the (empty) device-protected file first and started from zero, and the next save overwrote the old list, so nothing
     * survived a restart of the keyboard process. Everything now uses [prefs]; this adopts the last list the old code saved (once per process, only while the right file has none).
     */
    private fun legacyPrefs(context: Context): SharedPreferences = context.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)
    private var legacyChecked = false

    private fun adoptLegacyState(context: Context, prefs: SharedPreferences) {
        if (legacyChecked) return
        try {
            if (prefs.contains(STATE_PREF)) { legacyChecked = true; return }
            val old = legacyPrefs(context)
            legacyChecked = true   // only once the old file could be opened: before the first unlock it cannot, and the next field start tries again
            legacyFailed = false
            val text = old.getString(STATE_PREF, null) ?: return
            if (old === prefs) return
            prefs.edit().putString(STATE_PREF, text).apply()
            old.edit().remove(STATE_PREF).apply()
            clearState(); totalWords = 0; lastEvalWords = -1; lastBEval = -1; dirtyWords = 0; deviceHash = 0L; modelMark = 0L
            loaded = false   // read again from the right file (a process that has not started a field yet may have loaded an empty list)
        } catch (_: Throwable) { legacyFailed = !legacyChecked }
    }

    /** the old file could not be opened yet (the phone is locked): nothing is saved and no field is evaluated until it can, or the new list would take the old one's place */
    private var legacyFailed = false

    /** after an erase or a restore the old copy must not come back */
    private fun dropLegacyState(context: Context, prefs: SharedPreferences) {
        legacyChecked = true
        try { val old = legacyPrefs(context); if (old !== prefs) old.edit().remove(STATE_PREF).apply() } catch (_: Throwable) {}
    }

    // ------------------------------------------------------------------ the safety fallbacks (act at once, not after the rest)

    /** the shipped default of chooser [c] as the number it decides (the wait in ms, the arrangement id, the rate, 1/0 for a switch) */
    private fun baseOf(c: Int): Int = when (c) {
        C_WAIT -> dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS
        C_ARM -> AutoRules.ARMS[0].id
        C_SAMPLE -> AutoRules.SAMPLE_DEFAULT
        C_LEARN -> 0
        C_FORGIVE -> 0
        else -> duelOfChooser(c)!!.let { if (it.default) 1 else 0 }
    }

    /** the index of chooser [c] in the log (and in the export's rows) */
    private fun logIndexOf(c: Int): Int = when (c) { C_WAIT -> 0; C_ARM -> 1; C_SAMPLE -> 3; C_LEARN -> 4; C_SPELL -> 5; C_FN -> 6; else -> c + 1 }

    /** a choice of the wait or the arrangement was made: the window of the safety check starts, and the share before the choice is remembered (1000: not known) */
    private fun safetyWindowRestarts() {
        safeBefore = if (asked >= AutoRules.SAFETY_MIN_ASKED) inTime * 1000L / asked else 1000L
        safeAsked = 0; safeInTime = 0
    }

    // ---- options that went with a crash are remembered and never tried again
    private const val BANNED_MAX = 32
    private fun banCode(c: Int, v: Int): Long = c * 100_000L + v
    private fun isBanned(c: Int, v: Int): Boolean = banned.contains(banCode(c, v))
    /** remembers [v] of chooser [c] (never the standard, which is what everything falls back to) */
    private fun ban(c: Int, v: Int) {
        if (v == baseOf(c) || isBanned(c, v) || banned.size >= BANNED_MAX) return
        banned += banCode(c, v)
    }
    /** a proposal for chooser [c] that names a remembered option is no proposal */
    private fun allowed(c: Int, p: Int?): Int? = if (p != null && isBanned(c, p)) null else p
    @Synchronized internal fun bannedForTest(c: Int, v: Int): Boolean = isBanned(c, v)
    @Synchronized internal fun bannedCountForTest(): Int = banned.size
    @Synchronized internal fun clearBansForTest() { banned.clear() }

    /** puts the standard back at once for chooser [c] if it holds a choice (a value other than the default), logs it as numbers; true when it changed. Only the chooser's own state: a value the person stored is never touched. */
    private fun revertToStandard(c: Int, reason: Int): Boolean {
        val base = baseOf(c); val st = states[c]
        if (st.phase != AutoRules.DECIDED || st.value == base) return false
        val old = st.value
        states[c] = AutoRules.decide(st, AutoRules.Evidence(base, urgent = true), base, totalWords).state   // decided at the standard, resting like after any change
        addLog(logIndexOf(c), old, base, reason)
        if (c == C_ARM) addLog(2, old and 1, base and 1, reason)
        return true
    }

    /**
     * The model answers too late under a choice of the wait or of the thread arrangement that acts now (nothing stored by the person for it): the standard is put back at once
     * ([AutoRules.safetyBreach]), the window starts again, and the usual rest applies before it may choose again.
     */
    private fun checkSafety(context: Context, prefs: SharedPreferences): Boolean {
        val waitActs = !prefs.contains(K_WAIT) && states[C_WAIT].phase == AutoRules.DECIDED && states[C_WAIT].value != baseOf(C_WAIT)
        val armActs = !tourActive && !prefs.contains(K_PRESET) && !prefs.contains(K_SPIN) && states[C_ARM].phase == AutoRules.DECIDED && states[C_ARM].value != baseOf(C_ARM)
        if (!(waitActs || armActs) || !AutoRules.safetyBreach(safeAsked, safeInTime, safeBefore)) return false
        if (waitActs) revertToStandard(C_WAIT, AutoRules.Reason.SAFETY)
        if (armActs) { revertToStandard(C_ARM, AutoRules.Reason.SAFETY); applyArm(prefs); applyEngine(context, prefs) }
        safeAsked = 0; safeInTime = 0
        return true
    }

    /** the pause after a crash: nothing is decided, a tournament in progress is dropped, and the comparison windows stay shut (they would only collect what nothing may use) */
    private fun holdForPause(context: Context, prefs: SharedPreferences): Boolean {
        var ch = false
        if (tourActive) { tourActive = false; tourArm = 0; tourRound = 0; tour.forEach { it.clear() }; ch = true; applyArm(prefs); applyEngine(context, prefs) }
        for (d in ALL) d.wanted = false
        AutoSpace.wanted = false
        return ch
    }

    /**
     * The health counters say the last process ended in a crash or an ANR (crash_java, crash_native, anr; read once at the start of a process): every choice made in the last
     * [AutoRules.CRASH_LOOKBACK_WORDS] typed words goes back to the standard (logged, reason [AutoRules.Reason.CRASH]) and all choosing pauses for [AutoRules.CRASH_PAUSE_WORDS] words.
     * Values the person stored are not touched (only the chooser's own numbers change). With data collection off the health counters are not kept, so this never fires.
     */
    @JvmStatic @Synchronized fun onCrash(context: Context) {
        val prefs = context.prefs()
        adoptLegacyState(context, prefs)   // before the first field start: the old list must be adopted before anything is saved into the settings file
        if (legacyFailed) return
        ensureLoaded(prefs)
        if (!on) return
        // the option that was in effect when it happened is remembered and never chosen or measured again: the arm of a tournament in progress, and every choice made in the look-back window (before it is put back)
        if (tourActive) ban(C_ARM, AutoRules.ARMS[tourArm.coerceIn(0, AutoRules.ARMS.size - 1)].id)
        for (c in 0 until NCHOOSERS) if (AutoRules.recentChange(states[c], baseOf(c), totalWords)) { ban(c, states[c].value); revertToStandard(c, AutoRules.Reason.CRASH) }
        pausedUntil = totalWords + AutoRules.CRASH_PAUSE_WORDS
        safeAsked = 0; safeInTime = 0
        if (tourActive) { tourActive = false; tourArm = 0; tourRound = 0; tour.forEach { it.clear() } }
        applyArm(prefs)
        try { applyEngine(context, prefs) } catch (_: Throwable) {}
        AutoSpace.wanted = false
        mirrorSpace()
        save(prefs)
    }

    /** whether choosing is paused after a crash (typed words) */
    @JvmStatic @Synchronized fun pausedNow(): Boolean = totalWords < pausedUntil

    private fun evaluateWait(prefs: SharedPreferences): Boolean {
        if (asked < AutoRules.WAIT_MIN_ASKED || !AutoRules.due(lastEvalWords, totalWords)) return false
        lastEvalWords = totalWords
        var ch = false
        // the model wait and the shadow rate decide on the same window of asked decisions, then the window starts again
        if (!prefs.contains(K_WAIT)) {
            val p = AutoRules.proposeWait(lag, never, states[C_WAIT].effective(dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS))   // one step from the wait in effect
            val o =AutoRules.decide(states[C_WAIT], AutoRules.Evidence(allowed(C_WAIT, p)), dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS, totalWords)
            val old = states[C_WAIT].effective(dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS)
            states[C_WAIT] = o.state
            // the percent x 10 of the window that was in time at the shortest candidate: the number the sentence quotes
            evidence[C_WAIT] = (inTime * 1000L / maxOf(1, asked))
            if (o.changedTo != null) { addLog(0, old, o.changedTo, o.reason); safetyWindowRestarts(); ch = true }
            if (o.reason == AutoRules.Reason.KEEP_STANDARD) ch = true
        }
        if (!prefs.contains(K_SAMPLE)) {
            val p = AutoRules.proposeSample(inTime, asked, states[C_SAMPLE].effective(AutoRules.SAMPLE_DEFAULT))   // with a dead band around the wait in effect
            val old = states[C_SAMPLE].effective(AutoRules.SAMPLE_DEFAULT)
            val o = AutoRules.decide(states[C_SAMPLE], AutoRules.Evidence(allowed(C_SAMPLE, p)), AutoRules.SAMPLE_DEFAULT, totalWords)
            states[C_SAMPLE] = o.state
            evidence[C_SAMPLE] = (inTime * 1000L / maxOf(1, asked))
            if (o.changedTo != null) { addLog(3, old, o.changedTo, o.reason); ch = true }
            if (o.reason == AutoRules.Reason.KEEP_STANDARD) ch = true
        }
        AutoRules.halve(lag); never /= 2; asked /= 2; inTime /= 2   // a running pool: half stays, a look is never a fresh start
        return true   // the pool changed: save
    }

    // ------------------------------------------------------------------ phase B: the typing-based settings

    /** whether the decoder's shadow should also decide each word with the other setting of the spelling channel now (a bounded window: only while that chooser has not decided) */
    @JvmStatic fun spellWanted(): Boolean = on && SPELL.wanted

    /** whether the touch statistics should also decide the presses on function keys with the other setting now (a bounded window: only while that chooser has not decided) */
    @JvmStatic fun fnWanted(): Boolean = on && FN.wanted

    /** one labeled press: [result] 1 the setting in effect was right, 2 the other one was (see [onDuel]); counted only while the chooser is looking */
    @JvmStatic @Synchronized fun onFnPress(curOn: Boolean, result: Int) = count(FN, curOn, result)

    /** the learned weights' counts for the model in use: (words ended as the learned weights would have decided, words ended as the standard ones would), or null when there is nothing to read */
    /** tests: the counts the learned-weights check reads, instead of the learner's */
    @Volatile @JvmField internal var learnedCountsOverride: (() -> Pair<Long, Long>?)? = null

    private fun learnedCounts(): Pair<Long, Long>? = learnedCountsOverride?.invoke() ?: probe?.learned

    /** what the model's threads used, whether a model is installed, the learned-weights counts: read off the main thread, at most every [PROBE_TTL_MS] ([probeFor]) */
    internal class Probe(val cpuNs: Long, val installed: Boolean, val learned: Pair<Long, Long>?)

    const val PROBE_TTL_MS = 30_000L
    @Volatile private var probe: Probe? = null
    @Volatile private var probeRequestedAt = -1L
    /** tests: the clock (ms), the place the reading runs, and the reading itself */
    @Volatile internal var probeClockMs: () -> Long = { System.nanoTime() / 1_000_000L }
    @Volatile internal var probeRunner: (Runnable) -> Unit = { r -> dev.vibeboard.collect.VbCollect.background(r) }
    @Volatile internal var probeReader: (Context) -> Probe = { c ->
        Probe(ThreadCpu.modelNanos(), try { LlmRuntime.modelInstalled(c) } catch (_: Throwable) { false }, readLearned())
    }

    /** the cached measurements (null until the first reading is in); a reading is asked for when the last request is [PROBE_TTL_MS] old. Never blocks: the /proc scan, the model files and the learner's lock are touched on the runner only. */
    internal fun probeFor(context: Context): Probe? {
        val now = probeClockMs()
        val at = probeRequestedAt
        if (at < 0 || now - at >= PROBE_TTL_MS) {
            probeRequestedAt = now
            val app = context.applicationContext ?: context
            try { probeRunner(Runnable { try { probe = probeReader(app) } catch (_: Throwable) {} }) } catch (_: Throwable) {}
        }
        return probe
    }

    private fun readLearned(): Pair<Long, Long>? = try {
        if (dev.vibeboard.llm.MixWeights.isCustom()) null   // the person's own weights win over the learned ones; nothing to choose
        else {
            val key = dev.vibeboard.collect.VbLearner.keyOf(dev.vibeboard.llm.ModelProfiles.active)
            dev.vibeboard.collect.VbLearner.model.withWords { m -> m[key]?.let { learnedEvents = it.events; it.changedLearned to it.changedDefault } }
        }
    } catch (_: Throwable) { null }

    /** tests: one look of the typing-based choosers at [words] typed words */
    @Synchronized internal fun evaluateTypingForTest(prefs: SharedPreferences, words: Long): Boolean { ensureLoaded(prefs); totalWords = words; return evaluateTyping(prefs) }
    @Synchronized internal fun spellTally(): LongArray = longArrayOf(SPELL.cur, SPELL.alt, SPELL.same)
    @Synchronized internal fun fnTally(): LongArray = longArrayOf(FN.cur, FN.alt)

    /** the state a switch shows: what is in effect (the person's stored value, else the automatic one, else [default]); the stored default of the row stays the literal */
    @JvmStatic fun shownFlag(prefs: SharedPreferences, key: String, default: Boolean): Boolean = prefs.getBoolean(key, valueFor(prefs, key)?.let { it == 1 } ?: default)

    /** the typing-based choosers, looked at most every [AutoRules.EVAL_EVERY_WORDS] words and only at the start of a field */
    private fun evaluateTyping(prefs: SharedPreferences): Boolean {
        for (d in ALL) if (d.eager) d.wanted = on && !prefs.contains(d.key) && states[d.c].phase == AutoRules.LEARNING
        AutoSpace.wanted = on && !prefs.contains(K_FORGIVE)   // the forgiving space bar counts while the keyboard chooses it (also after it decided: it may go off again)
        if (lastBEval >= 0 && totalWords >= lastBEval && totalWords - lastBEval < AutoRules.EVAL_EVERY_WORDS) return false
        lastBEval = totalWords
        var ch = false
        // learned decision weights: one way (on), never back by this chooser (the learner's own monitor falls back to the standard weights when they do worse)
        if (!prefs.contains(K_LEARN)) {
            val st = states[C_LEARN]
            if (!(st.phase == AutoRules.DECIDED && st.value == 1)) {
                val c = learnedCounts()
                if (c != null) {
                    learnedSeen = c.first + c.second
                    val old = st.effective(0)
                    val o = AutoRules.decide(st, AutoRules.Evidence(allowed(C_LEARN, AutoRulesB.proposeLearned(c.first, c.second))), 0, totalWords)
                    states[C_LEARN] = o.state
                    evidence[C_LEARN] = if (learnedSeen > 0) c.first * 1000 / learnedSeen else -1L
                    if (o.changedTo != null) addLog(4, old, o.changedTo, o.reason)
                    ch = true
                }
            }
        }
        // the duels: the spelling channel (the decoder's shadow decides each word with both settings), the comma and period model, split, the space repairs, the number row, the function-key targets
        for (d in ALL) ch = evaluateDuel(prefs, d) or ch
        ch = evaluateSpace(prefs) or ch
        return ch
    }

    // ------------------------------------------------------------------ the forgiving space bar (AutoSpace)

    @Volatile private var spaceOnMirror = false
    /** the value the keyboard chose for the forgiving space bar acts: the switch is on and the chooser decided "on" (a value the person stored is read by the caller first: SpaceForgive.effective) */
    private fun mirrorSpace() { val s = states[C_FORGIVE]; spaceOnMirror = on && s.phase == AutoRules.DECIDED && s.value == 1 }
    /** whether the keyboard chose the forgiving space bar (read on the touch path: a volatile, no lock) */
    @JvmStatic fun spaceForgiveOn(): Boolean = spaceOnMirror

    /**
     * One look at the forgiving space bar: the share of space taps it saves, from the running tally (a window of 2,000 to 4,000 space taps), through [AutoSpace.propose] and [AutoRules.decide] (two looks 500 words apart,
     * the rest after a change, the crash ban). Nothing happens while the setting is the person's own.
     */
    private fun evaluateSpace(prefs: SharedPreferences): Boolean {
        if (prefs.contains(K_FORGIVE)) return false
        val st = states[C_FORGIVE]
        val old = st.effective(0)
        val snap = AutoSpace.snapshot()
        val p = allowed(C_FORGIVE, AutoSpace.propose(snap.taps, snap.needed(), old == 1))
        val o = AutoRules.decide(st, AutoRules.Evidence(p), 0, totalWords)
        states[C_FORGIVE] = o.state
        evidence[C_FORGIVE] = if (snap.taps > 0) snap.needed() * 100_000L / snap.taps else -1L   // saved touches per 100,000 space taps
        if (o.changedTo != null) addLog(logIndexOf(C_FORGIVE), old, o.changedTo, o.reason)
        AutoSpace.afterLook()
        mirrorSpace()
        return true
    }

    private const val DUEL_RETEST_WORDS = 40_000L

    /** one look at one duel: the tally restarts when the live state changed, a decision made long ago is measured again, a chooser still learning decides (or keeps counting), and the window stays open only while it learns */
    private fun evaluateDuel(prefs: SharedPreferences, d: Duel): Boolean {
        if (prefs.contains(d.key)) { d.wanted = false; return false }
        val curOn = d.curOn()
        var ch = d.countUnder(curOn)
        var st = states[d.c]
        if (st.phase == AutoRules.DECIDED && totalWords - st.sinceWords >= DUEL_RETEST_WORDS) { st = ChooserState(); states[d.c] = st; d.clearTally(); ch = true }   // measure again after a long time
        if (st.phase == AutoRules.LEARNING) {
            val base = if (d.default) 1 else 0
            val old = st.effective(base)
            // the other state went with a crash once: it is not proposed again, the comparison ends keeping the state in effect
            val proposal = AutoRulesB.proposeDuel(curOn, d.cur, d.alt, d.min, d.lower)?.let { if (isBanned(d.c, it)) (if (curOn) 1 else 0) else it }
            val o = AutoRules.decide(st, AutoRules.Evidence(proposal), base, totalWords)
            states[d.c] = o.state
            val n = d.cur + d.alt
            evidence[d.c] = if (n > 0) d.alt * 1000 / n else -1L
            if (o.changedTo != null) addLog(logIndexOf(d.c), old, o.changedTo, o.reason)
            ch = true
        }
        d.wanted = on && states[d.c].phase == AutoRules.LEARNING
        return ch
    }

    /** whether the comparison of [key] is looking now (a measure that costs work asks this: the shadow runs only while the chooser has not decided) */
    @JvmStatic fun duelWanted(key: String): Boolean = on && (duelOf(key)?.wanted == true)

    /** how many labeled cases the duel of [key] has and how many it needs: (seen, needed) */
    @JvmStatic @Synchronized fun duelProgress(key: String): IntArray = duelOf(key)?.let { intArrayOf((it.cur + it.alt).toInt(), it.min.toInt()) } ?: intArrayOf(0, 0)

    /**
     * A repair the keyboard made ([key] a repair setting that acts on its own, [K_REPAIR] or [K_STRAY]): counted as a case the setting in effect got right until the person restores it
     * ([onDuelRestored]), which moves it to the other state's side. Only while the setting is on and the chooser is looking.
     */
    @JvmStatic @Synchronized fun onDuelCase(key: String) {
        val d = duelOf(key) ?: return
        if (!on || !d.wanted || !d.curOn()) return
        d.countUnder(true)
        d.cur++
    }

    /** the person restored what the repair of [key] did: the case counts for the other state (the repair was wrong) */
    @JvmStatic @Synchronized fun onDuelRestored(key: String) {
        val d = duelOf(key) ?: return
        if (!on || !d.wanted || !d.curOn()) return
        d.countUnder(true)
        if (d.cur > 0) d.cur--
        d.alt++
    }

    /** one labeled case of the duel of [key]: [result] 1 the setting in effect matched what the person kept, 2 the other state did (3 neither: not counted); counted only while the chooser is looking */
    @JvmStatic @Synchronized fun onDuel(key: String, curOn: Boolean, result: Int) { duelOf(key)?.let { count(it, curOn, result) } }

    private fun count(d: Duel, curOn: Boolean, result: Int) {
        if (!on || !d.wanted) return
        d.countUnder(curOn)
        d.count(result)
    }

    /**
     * One word the decoder decided with the setting of the spelling channel in effect ([curOn]) and, in shadow, with the other one: [result] 0 both decided alike, 1 only the setting in effect
     * matched the final word, 2 only the other one did, 3 neither. Counted only while the chooser is looking ([spellWanted]).
     */
    @JvmStatic @Synchronized fun onSpellWord(curOn: Boolean, result: Int) = count(SPELL, curOn, result)

    /** the thread arrangement: a crossover over typing sessions ([AutoRules.ARMS]), only while a model is installed and neither the preset nor the waiting flag is the person's */
    private fun runTournament(context: Context, prefs: SharedPreferences, modelInstalled: Boolean): Boolean {
        val eligible = !prefs.contains(K_PRESET) && !prefs.contains(K_SPIN) && modelInstalled
        if (!eligible) {
            if (tourActive) { tourActive = false; tourArm = 0; tourRound = 0; tour.forEach { it.clear() } }
            if (LlmAuto.preset != -1 || LlmAuto.wait != -1) { LlmAuto.preset = -1; LlmAuto.wait = -1; applyEngine(context, prefs) }
            return false
        }
        val st = states[C_ARM]
        if (!tourActive) {
            val retest = st.phase == AutoRules.DECIDED && totalWords - st.sinceWords >= RETEST_WORDS
            // a learning state that has had a tournament without a decision rests (its sinceWords is then the word count at the end); 0 is a state that never had one
            val fresh = st.phase == AutoRules.LEARNING && totalWords >= START_WORDS && (st.sinceWords <= 0L || totalWords - st.sinceWords >= TOURNAMENT_REST_WORDS)
            if (!(retest || fresh)) { applyArm(prefs); return false }
            tourActive = true; tourRound = 0; tourArm = 0; tour.forEach { it.clear() }; slotWords = 0
            applyEngineArm(context, prefs, AutoRules.ARMS[0])
            return true
        }
        // after a restart of the process the persisted tournament goes on, but the arrangement in effect is the standard one: put the arm being measured in effect, or its numbers would be the standard's
        AutoRules.ARMS[tourArm].let { arm -> if (LlmAuto.preset != arm.preset || LlmAuto.wait != (if (arm.wait) 1 else 0)) applyEngineArm(context, prefs, arm) }
        // safety: an arm that makes the model late is dropped at once
        val a = tour[tourArm]
        var advance = slotWords >= AutoRules.ARM_WORDS
        if (a.asked >= AutoRules.ARM_MIN_ASKED && a.inTime.toDouble() / a.asked < AutoRules.ARM_SAFETY_SHARE && tourArm > 0) { a.bad = true; advance = true }
        if (!advance) return false
        slotWords = 0
        tourArm++
        while (tourArm < AutoRules.ARMS.size && isBanned(C_ARM, AutoRules.ARMS[tourArm].id)) tourArm++   // an arm that went with a crash is not measured again
        if (tourArm >= AutoRules.ARMS.size) { tourArm = 0; tourRound++ }
        if (tourRound >= AutoRules.ARM_ROUNDS) {
            tourActive = false; tourRound = 0; tourArm = 0
            val stats = tour.map { t ->
                if (t.bad || isBanned(C_ARM, AutoRules.ARMS[tour.indexOf(t)].id)) AutoRules.ArmStats(AutoRules.ARM_WORDS * AutoRules.ARM_ROUNDS, AutoRules.ARM_MIN_ASKED * AutoRules.ARM_ROUNDS, 0, Long.MAX_VALUE / 4, IntArray(NANS).also { h -> h[NANS - 1] = 1 })
                else AutoRules.ArmStats(t.words, t.asked, t.inTime, t.cpuUs, t.hist.copyOf())
            }
            val p = allowed(C_ARM, AutoRules.proposeArm(stats))
            val base = AutoRules.ARMS[0].id
            val old = st.effective(base)
            val o = AutoRules.decide(st, AutoRules.Evidence(p), base, totalWords)
            // no decision (an arm with too few asked decisions): the chooser rests like after a decision, or the next field start would begin another tournament at once
            states[C_ARM] = if (p == null) o.state.copy(sinceWords = totalWords) else o.state
            evidence[C_ARM] = stats.getOrNull(0)?.let { AutoRules.p90(it.hist).toLong() } ?: -1L
            if (o.changedTo != null) { addLog(1, old, o.changedTo, o.reason) ; addLog(2, if (old and 1 == 1) 1 else 0, if (o.changedTo and 1 == 1) 1 else 0, o.reason); safetyWindowRestarts() }
            tour.forEach { it.clear() }
            applyArm(prefs); applyEngine(context, prefs)
            return true
        }
        applyEngineArm(context, prefs, AutoRules.ARMS[tourArm])
        return true
    }

    private fun applyEngineArm(context: Context, prefs: SharedPreferences, arm: AutoRules.Arm) { LlmAuto.preset = arm.preset; LlmAuto.wait = if (arm.wait) 1 else 0; applyEngine(context, prefs) }

    /** the decided arrangement acts through the llm layer's resolver (in effect at the next model load and through [applyEngine]) */
    private fun applyArm(prefs: SharedPreferences) {
        if (tourActive) return
        val st = states[C_ARM]
        // the decided arrangement acts only while neither the preset nor the waiting flag is the person's (the same rule as the tournament's)
        if (on && st.phase == AutoRules.DECIDED && !prefs.contains(K_PRESET) && !prefs.contains(K_SPIN)) {
            val id = st.value; LlmAuto.preset = id / 2; LlmAuto.wait = id % 2
        } else { LlmAuto.preset = -1; LlmAuto.wait = -1 }
    }

    private fun applyEngine(context: Context, prefs: SharedPreferences) {
        try { LlmRuntime.get(context, prefs).engine.setThreadSetup(LlmPrefs.threadSetup(prefs)) } catch (_: Throwable) {}
    }

    private const val START_WORDS = 150L
    private const val RETEST_WORDS = 30_000L
    private const val TOURNAMENT_REST_WORDS = 10_000L   // the rest after a tournament that gave no proposal (same size as the pause after a crash)

    // ------------------------------------------------------------------ back to automatic, and turning it off

    /** the keys the person may have taken out of automatic that [backToAutomatic] returns */
    @JvmStatic fun manualKeys(prefs: SharedPreferences): List<String> = KEYS.filter { prefs.contains(it) }

    /** removes the person's stored values of the settings Phase A controls, so that they are automatic again */
    @JvmStatic @Synchronized fun backToAutomatic(context: Context, prefs: SharedPreferences) {
        prefs.edit().apply { KEYS.forEach { remove(it) } }.apply()
        applyArm(prefs); applyEngine(context, prefs)
    }

    /**
     * "Back to automatic" for ONE setting, where the setting is (its own row on the model screen, or the list on the automatic screen): removes the person's stored value, exactly what Revert in "Your changes" does.
     * No other setting is touched. True when a stored value was removed.
     */
    @JvmStatic @Synchronized fun backToAutomatic(context: Context, prefs: SharedPreferences, key: String): Boolean {
        if (key !in KEYS || !prefs.contains(key)) return false
        prefs.edit().remove(key).apply()
        applyArm(prefs); applyEngine(context, prefs)
        return true
    }

    /** turning the switch off with "keep what it chose": the values in effect become the person's own (stored) settings */
    @JvmStatic @Synchronized fun keepChosenAsManual(context: Context, prefs: SharedPreferences) {
        val e = prefs.edit()
        valueFor(prefs, K_WAIT)?.let { e.putInt(K_WAIT, it) }
        valueFor(prefs, K_SAMPLE)?.let { e.putString(K_SAMPLE, it.toString()) }
        valueFor(prefs, K_LEARN)?.let { e.putBoolean(K_LEARN, it == 1) }
        valueFor(prefs, K_FORGIVE)?.let { e.putBoolean(K_FORGIVE, it == 1) }
        for (d in ALL) valueFor(prefs, d.key)?.let { e.putBoolean(d.key, it == 1) }
        // (not while a tournament runs: then LlmAuto holds the arm being tried, which the keyboard did not choose)
        if (!tourActive && LlmAuto.preset >= 0 && !prefs.contains(K_PRESET)) e.putInt(K_PRESET, LlmAuto.preset)
        if (!tourActive && LlmAuto.wait >= 0 && !prefs.contains(K_SPIN)) e.putBoolean(K_SPIN, LlmAuto.wait == 1)
        e.apply()
    }

    // ------------------------------------------------------------------ what the screen and the export show

    /** the default of a setting that [rows] lists, as its number (1 on, 0 off): what acts when nothing was decided */
    private fun defaultValueOf(key: String): Int = when (key) {
        K_WAIT -> dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS
        K_PRESET -> AutoRules.ARMS[0].preset
        K_SPIN -> if (AutoRules.ARMS[0].wait) 1 else 0
        K_SAMPLE -> AutoRules.SAMPLE_DEFAULT
        K_LEARN -> 0
        else -> if (duelOf(key)?.default == true) 1 else 0
    }

    /**
     * The settings the keyboard chose that are not at their default: automatic rows (switch on, nothing stored) whose value in effect differs from the default. Reads only. The thread arrangement
     * is left out while a tournament runs (it holds the arm being tried, not a choice).
     */
    @JvmStatic @Synchronized fun chosenRows(prefs: SharedPreferences): List<RowInfo> =
        rows(prefs).filter { it.state == 0 && it.value != defaultValueOf(it.key) && !(tourActive && (it.key == K_PRESET || it.key == K_SPIN)) }

    /** "Keep as my setting" for ONE chosen setting: stores the value in effect as the person's own (the same type a manual change writes), which takes it out of automatic. False: it is not a chosen setting now. */
    @JvmStatic @Synchronized fun keepOne(context: Context, prefs: SharedPreferences, key: String): Boolean {
        val r = chosenRows(prefs).firstOrNull { it.key == key } ?: return false
        val e = prefs.edit()
        when (key) {
            K_WAIT, K_PRESET -> e.putInt(key, r.value)
            K_SAMPLE -> e.putString(key, r.value.toString())
            else -> e.putBoolean(key, r.value == 1)
        }
        e.apply()
        applyArm(prefs); applyEngine(context, prefs)
        return true
    }

    /** one row of the screen: [state] 0 automatic, 1 manual, 2 switch off; [reason] 0 learning, 1 standard kept, 2 changed; [evidence] the number behind it (percent x 10 or ms), -1 none */
    class RowInfo(val key: String, val state: Int, val value: Int, val phase: Int, val changes: Int, val evidence: Long, val sinceWords: Long)

    @JvmStatic @Synchronized fun rows(prefs: SharedPreferences): List<RowInfo> {
        ensureLoaded(prefs)
        fun mode(k: String) = if (!enabled(prefs)) 2 else if (prefs.contains(k)) 1 else 0
        val arm = states[C_ARM]
        // the value IN EFFECT of an automatic setting: with the switch off the default (nothing the keyboard chose acts), else the decided one
        val auto = enabled(prefs)
        fun eff(c: Int, base: Int) = if (auto) states[c].effective(base) else base
        val std = AutoRules.ARMS[0]
        // the thread arrangement acts through [LlmAuto] (the arm being tried while a tournament runs, the decided one otherwise, the standard one when a partner setting is the person's)
        val armPreset = if (auto && LlmAuto.preset >= 0) LlmAuto.preset else std.preset
        val armSpin = if (auto && LlmAuto.wait >= 0) LlmAuto.wait else (if (std.wait) 1 else 0)
        // a setting the person set shows the value they set (the value in effect), an automatic one the value in effect
        val wait = if (prefs.contains(K_WAIT)) dev.vibeboard.typing.VbTypingSettings.llmWaitMs(prefs) else eff(C_WAIT, dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS)
        val preset = if (prefs.contains(K_PRESET)) LlmPrefs.threadPreset(prefs) else armPreset
        val spin = if (prefs.contains(K_SPIN)) (if (LlmPrefs.wait(prefs)) 1 else 0) else armSpin
        val sample = (if (prefs.contains(K_SAMPLE)) try { prefs.getString(K_SAMPLE, null)?.toIntOrNull() } catch (_: Throwable) { null } else null) ?: eff(C_SAMPLE, AutoRules.SAMPLE_DEFAULT)
        fun row(k: String, c: Int, value: Int) = RowInfo(k, mode(k), value, states[c].phase, states[c].changes, evidence[c], states[c].sinceWords)
        fun flag(k: String, c: Int, default: Boolean) = row(k, c, if (prefs.contains(k)) (if (prefs.getBoolean(k, false)) 1 else 0) else eff(c, if (default) 1 else 0))
        return listOf(
            row(K_WAIT, C_WAIT, wait),
            RowInfo(K_PRESET, mode(K_PRESET), preset, arm.phase, arm.changes, evidence[C_ARM], arm.sinceWords),
            RowInfo(K_SPIN, mode(K_SPIN), spin, arm.phase, arm.changes, evidence[C_ARM], arm.sinceWords),
            row(K_SAMPLE, C_SAMPLE, sample),
            flag(K_LEARN, C_LEARN, false),
        ) + DUELS.map { flag(it.key, it.c, it.default) } + listOf(FN, SPELL).map { flag(it.key, it.c, it.default) } + listOf(flag(K_FORGIVE, C_FORGIVE, false))
    }

    /** how far along the evidence is, for the "still learning" line: asked decisions in the window and the tournament's arm */
    @JvmStatic @Synchronized fun progress(): Triple<Int, Int, Boolean> = Triple(asked, AutoRules.WAIT_MIN_ASKED, tourActive)
    /** how many words the typing-based choosers have counted and how many they need: (learned weights seen, needed, spelling words seen, needed) */
    @JvmStatic @Synchronized fun typingProgress(): IntArray = intArrayOf(learnedSeen.toInt(), AutoRulesB.LEARNED_MIN.toInt(), (SPELL.cur + SPELL.alt).toInt(), AutoRulesB.SPELL_MIN.toInt(), (FN.cur + FN.alt).toInt(), AutoRulesB.FN_MIN.toInt(), learnedEvents.toInt())
    @JvmStatic @Synchronized fun tourPosition(): Pair<Int, Int> = (tourRound * AutoRules.ARMS.size + tourArm) to (AutoRules.ARM_ROUNDS * AutoRules.ARMS.size)

    /** the log, newest last: (key index, old, new, reason, word index) */
    @JvmStatic @Synchronized fun changes(): List<LongArray> = log.map { it.copyOf() }

    private fun addLog(keyIdx: Int, old: Int, new: Int, reason: Int) {
        log.add(longArrayOf(keyIdx.toLong(), old.toLong(), new.toLong(), reason.toLong(), totalWords))
        while (log.size > LOG_MAX) log.removeAt(0)
    }

    /** the export member `auto` (schema 54): numbers only */
    @JvmStatic @Synchronized fun exportJson(prefs: SharedPreferences): String {
        ensureLoaded(prefs)
        val sb = StringBuilder()
        sb.append("{\"v\":1,\"on\":").append(if (enabled(prefs)) 1 else 0).append(",\"rule\":").append(AutoRules.RULE_VERSION).append(",\"words\":").append(totalWords)
        sb.append(",\"fields\":[\"key\",\"mode\",\"phase\",\"value\",\"since_words\",\"changes\",\"evidence\"],\"rows\":[")
        val r = rows(prefs)
        r.forEachIndexed { i, x -> if (i > 0) sb.append(','); sb.append("[\"").append(x.key).append("\",").append(x.state).append(',').append(x.phase).append(',').append(x.value).append(',').append(x.sinceWords).append(',').append(x.changes).append(',').append(x.evidence).append(']') }
        sb.append("],\"log_fields\":[\"key\",\"old\",\"new\",\"reason\",\"words\"],\"log\":[")
        log.forEachIndexed { i, e -> if (i > 0) sb.append(','); sb.append('[').append(e.joinToString(",")).append(']') }
        sb.append("],\"tour\":{\"active\":").append(if (tourActive) 1 else 0).append(",\"round\":").append(tourRound).append(",\"arm\":").append(tourArm).append('}')
        sb.append('}')
        return sb.toString()
    }

    // ------------------------------------------------------------------ persistence: one list of integers

    @Volatile private var lastPrefs: SharedPreferences? = null

    /** the export member, or null before the preferences were ever seen in this process (the keyboard has not started a field yet) */
    @JvmStatic fun exportJsonOrNull(): String? = lastPrefs?.let { exportJson(it) }

    private fun ensureLoaded(prefs: SharedPreferences) {
        lastPrefs = prefs
        if (loaded) return
        loaded = true
        try { decode(prefs.getString(STATE_PREF, null)) } catch (_: Throwable) { clearState(); deviceHash = 0L; modelMark = 0L; totalWords = 0L; lastEvalWords = -1L /* unreadable: start again from the defaults, not from half of a list */ }
        try { AutoSpace.decode(prefs.getString(AutoSpace.PREF, null)) { st, ev -> states[C_FORGIVE] = st; evidence[C_FORGIVE] = ev } } catch (_: Throwable) { AutoSpace.clear(); states[C_FORGIVE] = ChooserState(); evidence[C_FORGIVE] = -1L }
        on = enabled(prefs)   // the stored switch counts from the first read of a process, not only from its first field
        applyArm(prefs)       // a decided arrangement acts (and shows) before the first field of this process
    }

    /** every number derived from typing and every decision back to the start (the device and model marks, the switch and the word clock stay) */
    private fun clearState() {
        for (c in 0 until NCHOOSERS) { states[c] = ChooserState(); evidence[c] = -1L }
        lag.fill(0); never = 0; asked = 0; inTime = 0; tourActive = false; tourRound = 0; tourArm = 0; tour.forEach { it.clear() }; log.clear()
        slotWords = 0; safeAsked = 0; safeInTime = 0; safeBefore = 1000L; pausedUntil = -1L
        learnedSeen = 0; learnedEvents = 0; banned.clear()
        for (d in ALL) d.forget()
        AutoSpace.clear(); mirrorSpace()
    }

    /**
     * "Erase collected data": what the choosers counted comes from the person's typing, so it goes too: the tallies, the decisions (every automatic setting is back at its default and learns again),
     * the log and the stored list. Values the person set by hand are not touched.
     */
    @JvmStatic @Synchronized fun forgetAll(context: Context) {
        val prefs = context.prefs()
        loaded = true; lastPrefs = prefs
        dropLegacyState(context, prefs)
        clearState(); totalWords = 0; lastEvalWords = -1; lastBEval = -1; dirtyWords = 0
        LlmAuto.preset = -1; LlmAuto.wait = -1
        prefs.edit().remove(STATE_PREF).remove(AutoSpace.PREF).apply()
        applyEngine(context, prefs)
    }

    /** the preferences were replaced by a restored backup: read the stored list again (the one in memory is the old one and would overwrite it at the next save) */
    @JvmStatic @Synchronized fun reloadAfterRestore(context: Context) {
        val prefs = context.prefs()
        dropLegacyState(context, prefs)
        clearState(); totalWords = 0; lastEvalWords = -1; lastBEval = -1; dirtyWords = 0; deviceHash = 0L; modelMark = 0L
        LlmAuto.preset = -1; LlmAuto.wait = -1
        loaded = false
        refresh(prefs)
        applyEngine(context, prefs)
    }

    /** a stored value of a controlled setting was removed somewhere else (Revert in "Your changes"): the thread arrangement follows at once */
    @JvmStatic @Synchronized fun manualRemoved(context: Context, prefs: SharedPreferences) { applyArm(prefs); applyEngine(context, prefs) }

    @Synchronized fun save(prefs: SharedPreferences) { if (legacyFailed) return; try { prefs.edit().putString(STATE_PREF, encode()).putString(AutoSpace.PREF, AutoSpace.encode(states[C_FORGIVE], evidence[C_FORGIVE])).apply() } catch (_: Throwable) {} }

    internal fun encode(): String {
        val n = ArrayList<Long>()
        n += 1L; n += AutoRules.RULE_VERSION.toLong(); n += deviceHash; n += modelMark; n += totalWords; n += lastEvalWords
        for (c in 0 until NBASE) states[c].write(n, evidence[c])
        for (x in lag) n += x.toLong(); n += never.toLong(); n += asked.toLong(); n += inTime.toLong()
        n += (if (tourActive) 1L else 0L); n += tourRound.toLong(); n += tourArm.toLong()
        for (a in tour) { n += a.words; n += a.asked.toLong(); n += a.inTime.toLong(); n += a.cpuUs; n += (if (a.bad) 1L else 0L); for (h in a.hist) n += h.toLong() }
        n += log.size.toLong(); for (e in log) for (x in e) n += x
        // phase B at the end (an older list simply stops before it)
        for (c in NBASE until C_PUNCT) states[c].write(n, evidence[c])
        SPELL.writeTally(n); FN.writeTally(n)   // (their states are the ones just written; the five of phase C carry theirs with their tally)
        // phase C: the duels' choosers and tallies
        for (d in DUELS) { states[d.c].write(n, evidence[d.c]); d.writeTally(n) }
        // the safety fallbacks (an older list stops before them)
        n += safeAsked.toLong(); n += safeInTime.toLong(); n += safeBefore; n += pausedUntil
        // the options remembered after a crash (an older list stops before them, an older build ignores them)
        if (banned.isNotEmpty()) { n += banned.size.toLong(); n.addAll(banned) }   // nothing is written when none: the list stays as it was
        return n.joinToString(",")
    }

    internal fun decode(text: String?) {
        if (text.isNullOrBlank()) return
        val v = text.split(',').map { it.trim().toLong() }
        var i = 0
        fun nx(): Long = v[i++]
        if (nx() != 1L) return
        val rule = nx().toInt(); if (rule != AutoRules.RULE_VERSION) return   // another rule set: start again
        deviceHash = nx(); modelMark = nx(); totalWords = nx(); lastEvalWords = nx()
        for (c in 0 until NBASE) states[c] = ChooserState.read(::nx) { evidence[c] = it }
        for (k in lag.indices) lag[k] = nx().toInt(); never = nx().toInt(); asked = nx().toInt(); inTime = nx().toInt()
        tourActive = nx() == 1L; tourRound = nx().toInt().coerceIn(0, AutoRules.ARM_ROUNDS - 1); tourArm = nx().toInt().coerceIn(0, AutoRules.ARMS.size - 1)
        for (a in tour) { a.words = nx(); a.asked = nx().toInt(); a.inTime = nx().toInt(); a.cpuUs = nx(); a.bad = nx() == 1L; for (k in a.hist.indices) a.hist[k] = nx().toInt() }
        val ln = nx().toInt(); log.clear(); for (k in 0 until ln.coerceAtMost(LOG_MAX)) log.add(LongArray(5) { nx() })
        if (i + 9 * (C_PUNCT - NBASE) + 4 + 3 <= v.size) {
            for (c in NBASE until C_PUNCT) states[c] = ChooserState.read(::nx) { evidence[c] = it }
            SPELL.readTally(::nx); FN.readTally(::nx)
            if (i + 12 * DUELS.size <= v.size) {
                for (d in DUELS) { states[d.c] = ChooserState.read(::nx) { evidence[d.c] = it }; d.readTally(::nx) }
                if (i + 4 <= v.size) { safeAsked = nx().toInt(); safeInTime = nx().toInt(); safeBefore = nx(); pausedUntil = nx() }
                if (i + 1 <= v.size) { val nb = nx().toInt(); banned.clear(); if (nb in 0..BANNED_MAX && i + nb <= v.size) repeat(nb) { banned += nx() } }
            }
        }
    }

    /** for the tests: forget everything */
    /** tests: a new process (nothing in memory, the stored list not read yet) */
    @Synchronized internal fun coldStartForTest() { resetForTest(); loaded = false }

    @Synchronized fun resetForTest() {
        loaded = true; legacyChecked = false; legacyFailed = false; on = DEFAULT_ON; deviceHash = 0; modelMark = 0; totalWords = 0; lastEvalWords = -1
        for (c in 0 until NCHOOSERS) { states[c] = ChooserState(); evidence[c] = -1 }
        lag.fill(0); never = 0; asked = 0; inTime = 0; tourActive = false; tourRound = 0; tourArm = 0; tour.forEach { it.clear() }; log.clear()
        probe = null; probeRequestedAt = -1L
        lastWordsSeen = -1; lastCpuNs = -1; slotWords = 0; dirtyWords = 0; safeAsked = 0; safeInTime = 0; safeBefore = 1000L; pausedUntil = -1L
        learnedSeen = 0; lastBEval = -1; banned.clear()
        for (d in ALL) { d.forget(); d.wanted = false; states[d.c] = ChooserState(); evidence[d.c] = -1L }
        AutoSpace.clear(); AutoSpace.wanted = false; spaceOnMirror = false
        dev.vibeboard.engine.FnKeys.shadowWanted = false
        LlmAuto.preset = -1; LlmAuto.wait = -1
    }
}
