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

/**
 * "Let the keyboard choose" (docs/engine-decoder.md, "Automatic settings"): which technical settings the keyboard picks for this phone, from this phone's own measurements.
 *
 * THE UPGRADE RULE (owner's, 2026-12-04): the switch is on by default, for new installs and existing ones alike, BUT a setting the person already set by hand stays manual. A stored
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
    val KEYS = listOf(K_WAIT, K_PRESET, K_SPIN, K_SAMPLE)

    /**
     * Settings that are NEVER automatic, whatever a later phase adds (owner's decisions, 2026-12-04): the key target mode, and the touch tail (it stays at its default, off, and is in no comparison window and has no
     * "Automatic" label). A test keeps [KEYS] and every chooser away from them.
     */
    val NEVER_AUTOMATIC: Set<String> = setOf("vb_key_targets", "vb_touch_tail")

    const val C_WAIT = 0
    const val C_ARM = 1
    const val C_SAMPLE = 2
    private const val NCHOOSERS = 3
    private const val NLAG = 8           // AutoRules.LAG_BOUNDS.size + 1
    private const val NANS = 11          // AutoRules.ANS_BOUNDS.size + 1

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

    private class ArmAcc { var words = 0L; var asked = 0; var inTime = 0; var cpuUs = 0L; var bad = false; val hist = IntArray(NANS); fun clear() { words = 0; asked = 0; inTime = 0; cpuUs = 0; bad = false; hist.fill(0) } }

    // ---- not persisted
    private var lastWordsSeen = -1L; private var lastCpuNs = -1L
    private var slotWords = 0L; private var slotAsked = 0; private var slotInTime = 0
    private var dirtyWords = 0L

    // ------------------------------------------------------------------ reading (the setting's reader asks here when nothing is stored)

    /** the automatic value of [key] for a reader whose [prefs] hold no value for it; null: use the default (switch off, nothing decided, or the person's own value stored) */
    @JvmStatic @Synchronized fun valueFor(prefs: SharedPreferences, key: String): Int? {
        if (!on || prefs.contains(key)) return null
        ensureLoaded(prefs)
        return when (key) {
            K_WAIT -> states[C_WAIT].takeIf { it.phase == AutoRules.DECIDED }?.value
            K_SAMPLE -> states[C_SAMPLE].takeIf { it.phase == AutoRules.DECIDED }?.value
            else -> null   // the preset and the waiting flag are read through [LlmAuto] by the llm layer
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
        if (!e) { LlmAuto.preset = -1; LlmAuto.wait = -1 } else { ensureLoaded(prefs); applyArm(prefs) }
    }

    // ------------------------------------------------------------------ evidence (called from the typing path: cheap, no allocation beyond a few ints)

    /** one word the model was asked about, from the decision record: [answerMs]/[commitMs] from the request (null: never answered), [inTime] the existing in-time flag */
    @JvmStatic @Synchronized fun onAsked(inTimeFlag: Boolean, answerMs: Float?, commitMs: Float?) {
        if (!on) return
        asked++; slotAsked++
        if (inTimeFlag) { inTime++; slotInTime++ }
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
        val prefs = context.getSharedPreferences(context.packageName + "_preferences", Context.MODE_PRIVATE)
        refresh(prefs)
        if (!on) return
        val w = Cpu.wordsNow(); val cpu = ThreadCpu.modelNanos()
        val dWords = if (lastWordsSeen < 0 || w < lastWordsSeen) 0L else w - lastWordsSeen
        val dCpu = if (lastCpuNs < 0 || cpu < lastCpuNs) 0L else cpu - lastCpuNs
        lastWordsSeen = w; lastCpuNs = cpu
        totalWords += dWords; dirtyWords += dWords; slotWords += dWords
        var changed = false
        if (tourActive) { val a = tour[tourArm]; a.words += dWords; a.cpuUs += dCpu / 1000 }
        changed = changed or checkMarkers(context, prefs)
        changed = changed or evaluateWait(prefs)
        changed = changed or runTournament(context, prefs)
        if (changed || dirtyWords >= 25) { save(prefs); dirtyWords = 0 }
    }

    private fun checkMarkers(context: Context, prefs: SharedPreferences): Boolean {
        val dev = android.os.Build.FINGERPRINT.hashCode().toLong()
        val mark = LlmRuntime.modelMarker
        var ch = false
        if (deviceHash != dev) { if (deviceHash != 0L) resetDevice(); deviceHash = dev; ch = true }   // a restored backup or a system update: measure again
        if (modelMark != mark) { if (modelMark != 0L && mark != 0L) resetDevice(); modelMark = mark; ch = true }
        return ch
    }

    private fun resetDevice() {
        states[C_WAIT] = ChooserState(); states[C_ARM] = ChooserState(); states[C_SAMPLE] = ChooserState()
        lag.fill(0); never = 0; asked = 0; inTime = 0; tourActive = false; tourRound = 0; tourArm = 0; tour.forEach { it.clear() }
        LlmAuto.preset = -1; LlmAuto.wait = -1
    }

    private fun evaluateWait(prefs: SharedPreferences): Boolean {
        if (asked < AutoRules.WAIT_MIN_ASKED || !AutoRules.due(lastEvalWords, totalWords)) return false
        lastEvalWords = totalWords
        var ch = false
        // the model wait and the shadow rate decide on the same window of asked decisions, then the window starts again
        if (!prefs.contains(K_WAIT)) {
            val p = AutoRules.proposeWait(lag, never)
            val o =AutoRules.decide(states[C_WAIT], AutoRules.Evidence(p), dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS, totalWords)
            val old = states[C_WAIT].effective(dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS)
            states[C_WAIT] = o.state
            // the percent x 10 of the window that was in time at the shortest candidate: the number the sentence quotes
            evidence[C_WAIT] = (inTime * 1000L / maxOf(1, asked))
            if (o.changedTo != null) { addLog(0, old, o.changedTo, o.reason); ch = true }
            if (o.reason == AutoRules.Reason.KEEP_STANDARD) ch = true
        }
        if (!prefs.contains(K_SAMPLE)) {
            val p = AutoRules.proposeSample(inTime, asked)
            val old = states[C_SAMPLE].effective(AutoRules.SAMPLE_DEFAULT)
            val o = AutoRules.decide(states[C_SAMPLE], AutoRules.Evidence(p), AutoRules.SAMPLE_DEFAULT, totalWords)
            states[C_SAMPLE] = o.state
            evidence[C_SAMPLE] = (inTime * 1000L / maxOf(1, asked))
            if (o.changedTo != null) { addLog(3, old, o.changedTo, o.reason); ch = true }
            if (o.reason == AutoRules.Reason.KEEP_STANDARD) ch = true
        }
        lag.fill(0); never = 0; asked = 0; inTime = 0
        return true   // the window was consumed: save
    }

    /** the thread arrangement: a crossover over typing sessions ([AutoRules.ARMS]), only while a model is installed and neither the preset nor the waiting flag is the person's */
    private fun runTournament(context: Context, prefs: SharedPreferences): Boolean {
        val eligible = !prefs.contains(K_PRESET) && !prefs.contains(K_SPIN) && try { LlmRuntime.modelInstalled(context) } catch (_: Throwable) { false }
        if (!eligible) {
            if (tourActive) { tourActive = false; tourArm = 0; tourRound = 0; tour.forEach { it.clear() } }
            val st = states[C_ARM]
            if (LlmAuto.preset != -1 || LlmAuto.wait != -1) { LlmAuto.preset = -1; LlmAuto.wait = -1; applyEngine(context, prefs) }
            return false
        }
        val st = states[C_ARM]
        if (!tourActive) {
            val retest = st.phase == AutoRules.DECIDED && totalWords - st.sinceWords >= RETEST_WORDS
            val fresh = st.phase == AutoRules.LEARNING && totalWords >= START_WORDS
            if (!(retest || fresh)) { applyArm(prefs); return false }
            tourActive = true; tourRound = 0; tourArm = 0; tour.forEach { it.clear() }; slotWords = 0
            applyEngineArm(context, prefs, AutoRules.ARMS[0])
            return true
        }
        // safety: an arm that makes the model late is dropped at once
        val a = tour[tourArm]
        var advance = slotWords >= AutoRules.ARM_WORDS
        if (a.asked >= AutoRules.ARM_MIN_ASKED && a.inTime.toDouble() / a.asked < AutoRules.ARM_SAFETY_SHARE && tourArm > 0) { a.bad = true; advance = true }
        if (!advance) return false
        slotWords = 0
        tourArm++
        if (tourArm >= AutoRules.ARMS.size) { tourArm = 0; tourRound++ }
        if (tourRound >= AutoRules.ARM_ROUNDS) {
            tourActive = false
            val stats = tour.map { t ->
                if (t.bad) AutoRules.ArmStats(AutoRules.ARM_WORDS * AutoRules.ARM_ROUNDS, AutoRules.ARM_MIN_ASKED * AutoRules.ARM_ROUNDS, 0, Long.MAX_VALUE / 4, IntArray(NANS).also { h -> h[NANS - 1] = 1 })
                else AutoRules.ArmStats(t.words, t.asked, t.inTime, t.cpuUs, t.hist.copyOf())
            }
            val p = AutoRules.proposeArm(stats)
            val base = AutoRules.ARMS[0].id
            val old = st.effective(base)
            val o = AutoRules.decide(st, AutoRules.Evidence(p), base, totalWords)
            states[C_ARM] = o.state
            evidence[C_ARM] = stats.getOrNull(0)?.let { AutoRules.p90(it.hist).toLong() } ?: -1L
            if (o.changedTo != null) { addLog(1, old, o.changedTo, o.reason) ; addLog(2, if (old and 1 == 1) 1 else 0, if (o.changedTo and 1 == 1) 1 else 0, o.reason) }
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
        if (on && st.phase == AutoRules.DECIDED) {
            val id = st.value; LlmAuto.preset = id / 2; LlmAuto.wait = id % 2
        } else { LlmAuto.preset = -1; LlmAuto.wait = -1 }
    }

    private fun applyEngine(context: Context, prefs: SharedPreferences) {
        try { LlmRuntime.get(context, prefs).engine.setThreadSetup(LlmPrefs.threadSetup(prefs)) } catch (_: Throwable) {}
    }

    private const val START_WORDS = 150L
    private const val RETEST_WORDS = 30_000L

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
        if (LlmAuto.preset >= 0 && !prefs.contains(K_PRESET)) e.putInt(K_PRESET, LlmAuto.preset)
        if (LlmAuto.wait >= 0 && !prefs.contains(K_SPIN)) e.putBoolean(K_SPIN, LlmAuto.wait == 1)
        e.apply()
    }

    // ------------------------------------------------------------------ what the screen and the export show

    /** one row of the screen: [state] 0 automatic, 1 manual, 2 switch off; [reason] 0 learning, 1 standard kept, 2 changed; [evidence] the number behind it (percent x 10 or ms), -1 none */
    class RowInfo(val key: String, val state: Int, val value: Int, val phase: Int, val changes: Int, val evidence: Long, val sinceWords: Long)

    @JvmStatic @Synchronized fun rows(prefs: SharedPreferences): List<RowInfo> {
        ensureLoaded(prefs)
        fun mode(k: String) = if (!enabled(prefs)) 2 else if (prefs.contains(k)) 1 else 0
        val arm = states[C_ARM]
        val armId = if (arm.phase == AutoRules.DECIDED) arm.value else AutoRules.ARMS[0].id
        // a setting the person set shows the value they set (the value in effect), an automatic one the value the keyboard chose
        val wait = if (prefs.contains(K_WAIT)) dev.vibeboard.typing.VbTypingSettings.llmWaitMs(prefs) else states[C_WAIT].effective(dev.vibeboard.typing.VbTypingSettings.DEFAULT_LLM_WAIT_MS)
        val preset = if (prefs.contains(K_PRESET)) LlmPrefs.threadPreset(prefs) else armId / 2
        val spin = if (prefs.contains(K_SPIN)) (if (LlmPrefs.wait(prefs)) 1 else 0) else armId % 2
        val sample = (if (prefs.contains(K_SAMPLE)) try { prefs.getString(K_SAMPLE, null)?.toIntOrNull() } catch (_: Throwable) { null } else null) ?: states[C_SAMPLE].effective(AutoRules.SAMPLE_DEFAULT)
        return listOf(
            RowInfo(K_WAIT, mode(K_WAIT), wait, states[C_WAIT].phase, states[C_WAIT].changes, evidence[C_WAIT], states[C_WAIT].sinceWords),
            RowInfo(K_PRESET, mode(K_PRESET), preset, arm.phase, arm.changes, evidence[C_ARM], arm.sinceWords),
            RowInfo(K_SPIN, mode(K_SPIN), spin, arm.phase, arm.changes, evidence[C_ARM], arm.sinceWords),
            RowInfo(K_SAMPLE, mode(K_SAMPLE), sample, states[C_SAMPLE].phase, states[C_SAMPLE].changes, evidence[C_SAMPLE], states[C_SAMPLE].sinceWords),
        )
    }

    /** how far along the evidence is, for the "still learning" line: asked decisions in the window and the tournament's arm */
    @JvmStatic @Synchronized fun progress(): Triple<Int, Int, Boolean> = Triple(asked, AutoRules.WAIT_MIN_ASKED, tourActive)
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
        try { decode(prefs.getString(STATE_PREF, null)) } catch (_: Throwable) { /* unreadable: start again from the defaults */ }
    }

    @Synchronized fun save(prefs: SharedPreferences) { try { prefs.edit().putString(STATE_PREF, encode()).apply() } catch (_: Throwable) {} }

    internal fun encode(): String {
        val n = ArrayList<Long>()
        n += 1L; n += AutoRules.RULE_VERSION.toLong(); n += deviceHash; n += modelMark; n += totalWords; n += lastEvalWords
        for (c in 0 until NCHOOSERS) { val s = states[c]; n += s.phase.toLong(); n += s.value.toLong(); n += s.sinceWords; n += s.pending.toLong(); n += s.pendingWords; n += s.pendingCount.toLong(); n += s.ruleVersion.toLong(); n += s.changes.toLong(); n += evidence[c] }
        for (x in lag) n += x.toLong(); n += never.toLong(); n += asked.toLong(); n += inTime.toLong()
        n += (if (tourActive) 1L else 0L); n += tourRound.toLong(); n += tourArm.toLong()
        for (a in tour) { n += a.words; n += a.asked.toLong(); n += a.inTime.toLong(); n += a.cpuUs; n += (if (a.bad) 1L else 0L); for (h in a.hist) n += h.toLong() }
        n += log.size.toLong(); for (e in log) for (x in e) n += x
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
        for (c in 0 until NCHOOSERS) states[c] = ChooserState(nx().toInt(), nx().toInt(), nx(), nx().toInt(), nx(), nx().toInt(), nx().toInt(), nx().toInt()).also { evidence[c] = nx() }
        for (k in lag.indices) lag[k] = nx().toInt(); never = nx().toInt(); asked = nx().toInt(); inTime = nx().toInt()
        tourActive = nx() == 1L; tourRound = nx().toInt(); tourArm = nx().toInt()
        for (a in tour) { a.words = nx(); a.asked = nx().toInt(); a.inTime = nx().toInt(); a.cpuUs = nx(); a.bad = nx() == 1L; for (k in a.hist.indices) a.hist[k] = nx().toInt() }
        val ln = nx().toInt(); log.clear(); for (k in 0 until ln.coerceAtMost(LOG_MAX)) log.add(LongArray(5) { nx() })
    }

    /** for the tests: forget everything */
    @Synchronized fun resetForTest() {
        loaded = true; on = DEFAULT_ON; deviceHash = 0; modelMark = 0; totalWords = 0; lastEvalWords = -1
        for (c in 0 until NCHOOSERS) { states[c] = ChooserState(); evidence[c] = -1 }
        lag.fill(0); never = 0; asked = 0; inTime = 0; tourActive = false; tourRound = 0; tourArm = 0; tour.forEach { it.clear() }; log.clear()
        lastWordsSeen = -1; lastCpuNs = -1; slotWords = 0; slotAsked = 0; slotInTime = 0; dirtyWords = 0
        LlmAuto.preset = -1; LlmAuto.wait = -1
    }
}
