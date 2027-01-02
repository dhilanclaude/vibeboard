// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.PriorRule
import dev.vibeboard.engine.decode.PriorRuleParams
import dev.vibeboard.engine.decode.PunctuationPrior
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.PopupKeysKeyboard
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Context-aware key targets (setting [PREF], Balanced by default since generation 1): the hit decision of a tap also weighs how likely each key is next, given the taps of
 * the word so far and the previous words (docs/engine-decoder.md section 20). Invisible: the keys are drawn as always.
 *
 * Consistency: every input event moves the composing state on ([stateChanged], main thread), which gets a new id. A job on its own thread then computes
 * the prior for that state from the live decoder ([LiveDecoder.priorFor]) and publishes it as one immutable [Snapshot] carrying the id. A touch uses
 * the snapshot only if its id is the current one when the first finger goes down ([PriorTouch]); a late or missing prior, a field that is not collected
 * (password, incognito, no-learning and the rest) or any exception means the static decision (personal hit regions, space edge, stock cells) for that
 * touch. Nothing ever waits for the prior.
 *
 * Ahead of time (docs section "Key priors in time"): when a finger goes down its key is known long before it is lifted and committed, so the prior of the
 * state after that key is computed at once ([touchDown]); a state whose prior was computed ahead (or earlier: the same state recurs after a Backspace) is
 * published the moment it begins, from a few kept priors ([StateKey]: composing word, tap positions, previous words, layout; and the decoder's epoch). A
 * second finger that goes down while the first is still down (rollover) uses the prior computed ahead for the state after the first finger's key. Log-only
 * work on the decoder yields to a due prior ([yieldTo]); the job's thread runs just under the main thread.
 */
object KeyPriors {
    /** the earlier on/off switch: true means [TapMode.PROTECTED], false [TapMode.OFF] while [MODE_PREF] has not been chosen ([modeOf]) */
    const val PREF = "vb_key_priors"
    const val DEFAULT = false
    /** the setting "Key targets": off, protected or free ([TapMode.pref]) */
    const val MODE_PREF = "vb_key_targets"
    /** a fresh install: Balanced (generation 1 of DefaultGenerations; an install made before keeps Off; the user's own choice is migrated by [modeOf]) */
    val DEFAULT_MODE = TapMode.BALANCED
    /** "Move key labels": one switch per mode (on in both by default since generation 1; Balanced follows Free) */
    const val LABELS_PROTECTED_PREF = "vb_key_labels_protected"
    const val LABELS_FREE_PREF = "vb_key_labels_free"
    const val LABELS_PROTECTED_DEFAULT = true
    const val LABELS_FREE_DEFAULT = true

    /** the mode from the stored values: [chosen] the new setting if it was ever set; [legacyOn] the old switch if it was ever set */
    @JvmStatic fun modeOf(chosen: String?, legacyOn: Boolean?): TapMode =
        TapMode.of(chosen) ?: when (legacyOn) { true -> TapMode.PROTECTED; false -> TapMode.OFF; null -> DEFAULT_MODE }

    /** [modeOf] the preferences; the old switch's value is written once as the new setting and the old key removed */
    @JvmStatic fun modeFrom(p: android.content.SharedPreferences): TapMode {
        val chosen = if (p.contains(MODE_PREF)) p.getString(MODE_PREF, null) else null
        val legacy = if (p.contains(PREF)) p.getBoolean(PREF, DEFAULT) else null
        val m = modeOf(chosen, legacy)
        if (chosen == null && legacy != null) try { p.edit().putString(MODE_PREF, m.pref).remove(PREF).apply() } catch (_: Throwable) {}
        return m
    }

    /** whether labels move in [m] (the switch of that mode) */
    @JvmStatic fun labelsFrom(p: android.content.SharedPreferences, m: TapMode): Boolean = when (m) {
        TapMode.OFF -> false
        TapMode.PROTECTED -> p.getBoolean(LABELS_PROTECTED_PREF, LABELS_PROTECTED_DEFAULT)
        TapMode.FREE, TapMode.BALANCED -> p.getBoolean(LABELS_FREE_PREF, LABELS_FREE_DEFAULT)   // Balanced follows the switch of Free
    }

    /** sets the mode ([enabled] follows: on unless [TapMode.OFF]) */
    @JvmStatic fun setMode(m: TapMode) {
        if (m != TapMode.OFF) { if (mode != m) frozenZero.clear(); mode = m }
        enabled = m != TapMode.OFF
        if (m == TapMode.OFF) setPauseState(PauseState.OFF)   // nothing to pause with key targets off: the next time they are on, they start active
    }

    /** the setting "Show a button to hold the key targets still" (a button at the right end of the suggestion strip; off by default; only the button's visibility is stored) */
    const val PAUSE_KEY_PREF = "vb_key_targets_pause_button"
    const val PAUSE_KEY_DEFAULT = false

    /**
     * The strip's button that holds the key targets still, a three-state key like Shift: [PauseState.OFF] (the key targets move with the context), after one
     * tap [PauseState.ONE_SHOT] (static for the NEXT key press only: a letter, its long press, a symbol hint; [oneShotUsed] ends it when that press is
     * completed, and a different field ends it too), after a double tap within the system's double-tap timeout (the one Shift uses) [PauseState.LOCKED]
     * (static until the button is tapped again, across fields; a keyboard restart ends it: it is never stored). A tap in either of the other states returns to OFF.
     *
     * Static means: every place that would use the context prior uses none instead, exactly as in a field where there is no prior (a password field): the tap
     * decision ([PriorTouch]), the key shapes and overlay ([KeyViz]) and the moving labels ([KeyLabels]) all use the decision function without context
     * ([zeroField]: the learned centers). Turning key targets off ([setMode]) ends it.
     */
    enum class PauseState { OFF, ONE_SHOT, LOCKED }

    @Volatile var pauseState = PauseState.OFF
        private set
    /** true in ONE_SHOT and LOCKED: the context prior is not used (what the gates in this file, [PriorTouch], [KeyViz] and [KeyLabels] read) */
    val paused: Boolean get() = pauseState != PauseState.OFF
    val isStatic: Boolean get() = paused
    /** the field that was current when ONE_SHOT began, and the current one ([fieldIdentity]) */
    @Volatile private var pausedField: String? = null
    @Volatile private var fieldNow: String? = null
    /** when the tap that started ONE_SHOT happened ([clock]), for the double tap */
    @Volatile private var oneShotAtNs = 0L
    private val pauseListeners = java.util.concurrent.CopyOnWriteArraySet<Runnable>()

    /** the double-tap window, the system's (as Shift uses it: android.view.ViewConfiguration.getDoubleTapTimeout) in ms; tests set it */
    @Volatile @JvmField var doubleTapMs: () -> Long = { android.view.ViewConfiguration.getDoubleTapTimeout().toLong() }

    /** sets the state (main thread); redraws the shapes and the labels at once and tells the listeners (the strip's button) */
    @JvmStatic fun setPauseState(s: PauseState) {
        if (pauseState == s) return
        pausedField = if (s == PauseState.ONE_SHOT) fieldNow else null
        oneShotAtNs = if (s == PauseState.ONE_SHOT) clock() else 0L
        // held still means STILL: the context-free function is frozen as it is at this moment (a learned-center update, a posture change or a rebuilt touch model must not move
        // the shapes or the labels until the hold ends), and the labels are recomputed at once, for this very toggle
        val was = pauseState
        if (was == PauseState.OFF || s == PauseState.OFF) frozenZero.clear()
        pauseState = s
        if (was == PauseState.OFF) {   // the layouts in play now are frozen as they are, even those that have no centers yet (they must not get them in the middle of the hold)
            for (sig in listOfNotNull(snapshot?.signature, KeyLabels.lastSignature())) frozenZero.putIfAbsent(sig, Frozen(try { zeroLive(sig) } catch (_: Throwable) { null }))
        }
        dev.vibeboard.engine.DiagLog.d("VbKeyLabels", "hold -> $s")
        KeyViz.changed(); KeyLabels.pauseChanged()
        for (l in pauseListeners) try { l.run() } catch (_: Throwable) {}
    }

    /**
     * The strip's button was tapped (main thread), like Shift: OFF to ONE_SHOT; ONE_SHOT to LOCKED if this tap is within the double-tap timeout of the one
     * that started it, else back to OFF; LOCKED to OFF.
     */
    @JvmStatic fun tapPauseButton() {
        setPauseState(when (pauseState) {
            PauseState.OFF -> PauseState.ONE_SHOT
            PauseState.ONE_SHOT -> if ((clock() - oneShotAtNs) / 1_000_000L <= doubleTapMs()) PauseState.LOCKED else PauseState.OFF
            PauseState.LOCKED -> PauseState.OFF
        })
    }

    /** a key press that began while ONE_SHOT: the next one in line ([PointerTracker] at the touch's start); a press began now is static */
    @JvmStatic fun isOneShot() = pauseState == PauseState.ONE_SHOT

    /** the press that began in ONE_SHOT is completed (a key was released; not a modifier or a layout switch): ONE_SHOT ends, LOCKED stays (main thread) */
    @JvmStatic fun oneShotUsed() { if (pauseState == PauseState.ONE_SHOT) setPauseState(PauseState.OFF) }

    /** [l] is run whenever [pauseState] changes (any thread of the caller of [setPauseState]) */
    @JvmStatic fun addPauseListener(l: Runnable) { pauseListeners.add(l) }
    @JvmStatic fun removePauseListener(l: Runnable) { pauseListeners.remove(l) }

    /**
     * A field starts ([key] identifies it: app, field id, input type; the same field started again has the same key): a ONE_SHOT that began in another
     * field ends. LOCKED stays. Main thread.
     */
    @JvmStatic fun fieldIdentity(key: String?) {
        fieldNow = key
        if (pauseState == PauseState.ONE_SHOT && key != pausedField) setPauseState(PauseState.OFF)
    }

    /** the mode in effect when [enabled] (and the one the key-target view previews when not); never OFF */
    @Volatile @JvmField var mode = TapMode.PROTECTED
    /** tests and comparisons only: the rule before the single decision function ([PriorRule] over the static decision) */
    @Volatile @JvmField var oldRule = false
    /** the decision function's weights per mode (generic values, docs/engine-decoder.md "One decision function") */
    val FIELD_PROTECTED = TapFieldParams.protected(GAMMA_PLAIN_PROTECTED)
    val FIELD_FREE = TapFieldParams.free(GAMMA_PLAIN_FREE, restLimits = DEFAULT_FREE_REST_LIMITS)
    val FIELD_BALANCED = TapFieldParams.balanced(GAMMA_PLAIN_BALANCED)
    /**
     * "Touch term with a tail" (off by default; it was on from generation 1 to 0.3.1-rc6 and was switched off again by a correction in generation 4, docs/engine-decoder.md section 123; docs/engine-decoder.md "A touch term with a tail"): the key decision's touch term is the mixture of a narrow and
     * a wide Gaussian ([TapFieldParams.TOUCH_TAIL_WEIGHT]) instead of the single Gaussian. Either way the other term is compared tap by tap in shadow
     * (dev.vibeboard.collect.TailShadow) and has its own learned context weight (dev.vibeboard.collect.VbLearner), so switching loses nothing.
     */
    const val PREF_TOUCH_TAIL = "vb_touch_tail"
    const val DEFAULT_TOUCH_TAIL = false
    /** that switch (read at the start of a field and when the settings change it) */
    @Volatile @JvmField var touchTail = DEFAULT_TOUCH_TAIL
    /**
     * The default context weight of the touch term with the tail, per mode, and the center the learner of that term's weight shrinks toward.
     * Chosen on public typists (How We Type, Jiang et al., CHI 2020: per-typist touch models of 40 training typists; public text; 20 other typists
     * held out): the weight with the fewest wrong letter keys is 0.75 in Protected and 1.0 in Balanced and Free, and on the held-out typists these
     * starts have 0.8, 5.7 and 7.6 fewer wrong keys per 1,000 letter taps than the earlier common start of 0.5 (docs/engine-decoder.md
     * "The constants against public typists").
     */
    const val GAMMA_TAIL_PROTECTED = 0.75
    const val GAMMA_TAIL_BALANCED = 1.0
    const val GAMMA_TAIL_FREE = 1.0
    val FIELD_PROTECTED_TAIL = TapFieldParams.protected(GAMMA_TAIL_PROTECTED).withTail(true)
    val FIELD_FREE_TAIL = TapFieldParams.free(GAMMA_TAIL_FREE, restLimits = DEFAULT_FREE_REST_LIMITS).withTail(true)
    val FIELD_BALANCED_TAIL = TapFieldParams.balanced(GAMMA_TAIL_BALANCED).withTail(true)
    /**
     * The default context weight of the plain touch term (the single Gaussian; the term in effect by default since 0.3.1-rc7), per mode, and the center the learner of that
     * term's weight shrinks toward (dev.vibeboard.collect.VbLearner). The public fit (How We Type, Jiang et al., CHI 2020: per-typist touch models of 40 training typists, public
     * text, 20 other typists held out; docs/engine-decoder.md "The constants against public typists") is 0.75 in Protected, 1.0 in Balanced (cap 6) and 1.25 in Free, with
     * 0.60, 5.3 and 7.7 fewer wrong letter keys per 1,000 than the earlier common start of 0.5 ([GAMMA]). Protected keeps the fit. Balanced and Free started lower, at 0.55, in 0.3.2-dev1
     * to dev10: the largest value with which every point of the empty-field test (the center and 0.3 key left, right, up and down of every digit and of q, z, x) still gave its printed key
     * (from 0.6 the right edge of q goes to w, from 0.7 also the right edge of x to c) and with which comma and period were not cut by the bar's lead. Since 0.3.2-dev11 both start at 1.0
     * (docs section 129): comma and period are decided by touch ([TapFieldParams.punctByTouch]), and the user relaxed the empty-field test (every key's center, every digit point and every
     * comma / period point give the printed key; the four points around a letter may go to a neighbor, 6 of 104 in Balanced, bounded). Held out, 1.0 has 4.8 fewer wrong letter keys per 1,000 than 0.55
     * in the benchmark (Balanced, bundled source; 3.7 with the language model's table) and a first tap of a field wrong 38.9 against 44.7 per 1,000. Checked at rest with the shipped defaults by AtRestGuardTest.
     */
    const val GAMMA_PLAIN_PROTECTED = 0.75
    const val GAMMA_PLAIN_BALANCED = 1.0
    const val GAMMA_PLAIN_FREE = 1.0
    /** the default context weight of mode [m] with or without the tail */
    @JvmStatic fun defaultGamma(m: TapMode, tail: Boolean): Double = if (!tail) when (m) {
        TapMode.FREE -> GAMMA_PLAIN_FREE; TapMode.BALANCED -> GAMMA_PLAIN_BALANCED; else -> GAMMA_PLAIN_PROTECTED
    } else when (m) {
        TapMode.FREE -> GAMMA_TAIL_FREE; TapMode.BALANCED -> GAMMA_TAIL_BALANCED; else -> GAMMA_TAIL_PROTECTED
    }
    /**
     * Two comparison aids (Developer screen; the number row one on by default, the Free one off; docs/engine-decoder.md section 123; they may be removed later): [numberRowByTouch] off lets the digits compete under the
     * context like letters (the rule of 0.3.1-rc2), [freeRestLimits] ON gives Free Balanced's limits until the first key of a word (rc4 and rc6; off by default since rc7: in Free it could reduce a key to an island, its protected center inside a strongly expected neighbor), off lets Free act uncapped from the first tap (before rc4). Both act at once: the parameters
     * returned by [fieldParams] differ (identity), so every cache that holds a function or a picture made with them is rebuilt ([Snapshot.field] is indexed by [switchBits], [KeyViz.ruleKey] holds them).
     */
    const val PREF_NUMBER_ROW_TOUCH = "vb_number_row_by_touch"
    const val DEFAULT_NUMBER_ROW_TOUCH = TapFieldParams.DIGITS_BY_TOUCH
    /** a third comparison aid (2026-12-01, docs section "Comma and period by touch"): comma and period decided by touch like the number row; ON by default; a correction in [dev.vibeboard.settings.DefaultGenerations] (generation 5), so existing installs follow it */
    const val PREF_PUNCT_TOUCH = "vb_punct_by_touch"
    const val DEFAULT_PUNCT_TOUCH = TapFieldParams.PUNCT_BY_TOUCH
    const val PREF_FREE_REST_LIMITS = "vb_free_rest_limits"
    const val DEFAULT_FREE_REST_LIMITS = false
    @Volatile @JvmField var numberRowByTouch = DEFAULT_NUMBER_ROW_TOUCH
    @Volatile @JvmField var freeRestLimits = DEFAULT_FREE_REST_LIMITS
    @Volatile @JvmField var punctByTouch = DEFAULT_PUNCT_TOUCH
    /**
     * "Comma and period odds from the language model" (docs section 134; off by default, needs [punctByTouch]): after a word the comma, the period and the space bar take the model's own odds from
     * the answer to the question the cascade already asks at the end of the word ([ModelKeyPriors.wordEndFor]; none: the bundled odds), and a mark the model is sure of may lead the keys beside it
     * by up to [MARK_LEAD] nats ([TapFieldParams.markLead]).
     */
    const val PREF_PUNCT_MODEL = "vb_punct_model"
    const val DEFAULT_PUNCT_MODEL = false
    /** the most (nats) a mark whose model probability is above one half may lead its neighbors: its log-odds up to this (docs section 134) */
    const val MARK_LEAD = 3.0
    /** the cap (nats) of the base-rate lead inside the group {space bar, comma, period} with the switch on ([TapFieldParams.groupLead]; docs section "The base-rate rule for comma and period odds") */
    const val GROUP_LEAD = 3.0
    @Volatile @JvmField var punctModel = DEFAULT_PUNCT_MODEL
    /**
     * "Comma and period can grow when likely" (docs section "Comma and period can grow when likely"; on by default, needs [punctByTouch]; a correction in [dev.vibeboard.settings.DefaultGenerations] generation 6, so
     * existing installs follow it): comma and period may lead the keys beside them through the context by up to [TapFieldParams.MARK_ALLOWANCE] nats ([TapFieldParams.markAllowance]), whatever the odds.
     */
    const val PREF_PUNCT_CONTEXT_LEAD = "vb_punct_context_lead"
    const val DEFAULT_PUNCT_CONTEXT_LEAD = TapFieldParams.MARK_CONTEXT_LEAD
    @Volatile @JvmField var punctContextLead = DEFAULT_PUNCT_CONTEXT_LEAD
    /**
     * "Comma and period learn your aim" (docs section "Learned vertical positions for comma and period"; on by default; rule version 38): comma and period take the vertical part of the
     * landing point learned from their taps ([dev.vibeboard.engine.OffsetBuilder.MARK_Y]) as the center of their touch term. Off: their printed center, the decision of rule version 37; the learned
     * numbers stay in the statistics (the table still has them) and are used again when the switch is turned on. A new setting of an unreleased feature: no defaults generation.
     */
    const val PREF_MARK_LEARN = "vb_mark_learn"
    const val DEFAULT_MARK_LEARN = true
    /** the zero-context functions hold the marks' centers of the state they were built in: a change drops them (the per-state caches are indexed by [switchBits]) */
    @Volatile var markLearn = DEFAULT_MARK_LEARN
        set(v) { if (field != v) { field = v; zero = null; postureZero = null } }
    /**
     * "Guard against stray periods" (docs/engine-decoder.md "The mark guard"; OFF by default, no defaults generation, undecided): a period typed where the text makes one very unlikely, and a
     * mark that was often deleted at once and replaced by another key, must beat the key beside it by a margin ([dev.vibeboard.engine.decode.MarkGuard], [MarkContext]). The decision passes the margin to
     * [TapField.decide]; nothing else changes with it. Off, the counters `markshadow.*` still count what it would do.
     */
    const val PREF_MARK_GUARD = "vb_mark_guard"
    const val DEFAULT_MARK_GUARD = false
    @Volatile @JvmField var markGuard = DEFAULT_MARK_GUARD
    /**
     * "Backspace removes a period with its space" (OFF by default): one Backspace right after a period that got an automatic space removes both, as the two Backspaces it takes today do (the word is
     * resumed, the capital and the automatic space of the sentence end are gone, an autocorrection accepted at the period stays with the typed word in the strip).
     */
    const val PREF_MARK_BACKSPACE = "vb_mark_backspace"
    const val DEFAULT_MARK_BACKSPACE = false
    @Volatile @JvmField var markBackspace = DEFAULT_MARK_BACKSPACE
    /** the switches as one number (0 to 63): the index part of every cache of decision functions */
    @JvmStatic fun switchBits(): Int = (if (numberRowByTouch) 1 else 0) or (if (freeRestLimits) 2 else 0) or (if (punctByTouch) 4 else 0) or (if (punctModel && punctByTouch) 8 else 0) or (if (punctContextLead && punctByTouch) 16 else 0) or (if (markLearn) 32 else 0)
    private val switchedMemo = java.util.Collections.synchronizedMap(java.util.WeakHashMap<TapFieldParams, Array<TapFieldParams?>>())
    /**
     * [p], the parameters of mode [m], with the two comparison aids applied: the number row by touch as [numberRowByTouch] says, comma and period by touch as [punctByTouch] says, and, for Free, the limits at a word start as
     * [freeRestLimits] says. [p] itself when it already is so (the defaults: the very objects of the modes); else one object per [p] and state (the caches compare parameters by identity).
     */
    @JvmStatic fun withSwitches(p: TapFieldParams, m: TapMode): TapFieldParams {
        val row = numberRowByTouch; val rest = freeRestLimits; val punct = punctByTouch
        val wantRow = row && p.digitsByTouch; val wantRest = if (m == TapMode.FREE) rest else p.restLimits; val wantPunct = punct && p.punctByTouch
        val wantLead = if (punctModel && wantPunct) MARK_LEAD else 0.0
        val wantGroup = if (punctModel && wantPunct) GROUP_LEAD else 0.0
        val wantAllow = if (punctContextLead && wantPunct) TapFieldParams.MARK_ALLOWANCE else 0.0
        if (wantRow == p.digitsByTouch && wantRest == p.restLimits && wantPunct == p.punctByTouch && wantLead == p.markLead && wantAllow == p.markAllowance && wantGroup == p.groupLead) return p
        val bits = (if (row) 1 else 0) or (if (rest) 2 else 0) or (if (punct) 4 else 0) or (if (wantLead > 0.0) 8 else 0) or (if (wantAllow > 0.0) 16 else 0)
        val arr = switchedMemo.getOrPut(p) { arrayOfNulls(32) }
        arr[bits]?.let { return it }
        val q = p.withDigitsByTouch(wantRow).withRestLimits(wantRest).withPunctByTouch(wantPunct).withMarkLead(wantLead).withMarkAllowance(wantAllow).withGroupLead(wantGroup)
        arr[bits] = q
        return q
    }
    /** the parameters of mode [m] with the touch term in effect */
    fun fieldParams(m: TapMode): TapFieldParams = fieldParams(m, touchTail)
    /** the parameters of mode [m] with the touch term [tail] (the shadow compares the term that is not in effect) */
    fun fieldParams(m: TapMode, tail: Boolean): TapFieldParams = withSwitches(baseFieldParams(m, tail), m)
    /**
     * [fieldParams] for a word that is acronym-like ([acro], "Trust taps more in acronyms", [AcronymLike]): the same parameters with the context weight times [AcronymLike.CONTEXT_FACTOR]; every other limit (the
     * cap, the core, the number row rule, the learned centers) as before. One object per base parameters (the caches compare parameters by identity).
     */
    fun fieldParams(m: TapMode, tail: Boolean, acro: Boolean): TapFieldParams = fieldParams(m, tail).let { if (acro) scaledBy(it, contextFactor()) else it }
    /**
     * The factor of the reduced context weight now: a web address ([dev.vibeboard.typing.UrlWord], "Recognize web addresses while typing") has its own, [dev.vibeboard.engine.decode.UrlLike.CONTEXT_FACTOR]
     * (the setting aside: the shadow counters decide with it too while the setting is off), an acronym-like word [dev.vibeboard.engine.decode.AcronymLike.CONTEXT_FACTOR]. Read when a function is built, and the
     * caches keep one function per factor ([Snapshot.field], [scaledBy]).
     */
    @JvmStatic fun contextFactor(): Double =
        if (dev.vibeboard.typing.UrlWord.inAddress()) dev.vibeboard.engine.decode.UrlLike.CONTEXT_FACTOR else dev.vibeboard.engine.decode.AcronymLike.CONTEXT_FACTOR
    private val scaleMemo = java.util.WeakHashMap<TapFieldParams, HashMap<Double, TapFieldParams>>()
    private fun scaledBy(p: TapFieldParams, f: Double): TapFieldParams = synchronized(scaleMemo) { scaleMemo.getOrPut(p) { HashMap() }.getOrPut(f) { p.withGamma(p.gamma * f) } }
    @JvmStatic fun acroScaled(p: TapFieldParams): TapFieldParams = scaledBy(p, dev.vibeboard.engine.decode.AcronymLike.CONTEXT_FACTOR)
    private fun baseFieldParams(m: TapMode, tail: Boolean): TapFieldParams {
        // "Custom context weight" (off by default): the user's own gamma replaces the default and the learned one in Protected and Free (the learner keeps learning in shadow)
        ContextWeight.custom()?.let { c -> paramsOf(m, c, tail)?.let { return it } }
        // "Learn the context weight from my typing" (vb_learn_gamma, on by default since generation 1): the mode's learned value once its evidence suffices (dev.vibeboard.collect.VbLearner;
        // docs/engine-decoder.md "Learning the context weight"); the other limits of the mode stay. Each touch term has its own learned value.
        dev.vibeboard.collect.VbLearner.learnedGamma(m, tail)?.let { g -> paramsOf(m, g, tail)?.let { return it } }
        return if (tail) when (m) { TapMode.FREE -> FIELD_FREE_TAIL; TapMode.BALANCED -> FIELD_BALANCED_TAIL; else -> FIELD_PROTECTED_TAIL }
        else when (m) { TapMode.FREE -> FIELD_FREE; TapMode.BALANCED -> FIELD_BALANCED; else -> FIELD_PROTECTED }
    }
    /**
     * [TapFieldParams.of] for a custom or learned weight, made once per mode, touch term and weight: the caches of the no-context field and of the key-shape map
     * compare the params by identity, so a new object per call (the state before) made every draw rebuild them while such a weight was in effect.
     */
    private val paramsMemo = arrayOfNulls<TapFieldParams>(TapMode.values().size * 2)
    private fun paramsOf(m: TapMode, gamma: Double, tail: Boolean = false): TapFieldParams? {
        val i = m.ordinal * 2 + (if (tail) 1 else 0)
        val c = paramsMemo[i]
        if (c != null && c.gamma == gamma) return c
        val p = TapFieldParams.of(m, gamma, tail)?.let { if (m == TapMode.FREE) it.withRestLimits(DEFAULT_FREE_REST_LIMITS) else it } ?: return null
        paramsMemo[i] = p
        return p
    }
    /** the default context weight of the mode in effect (Balanced while Key targets are off) with the touch term in effect: what a person sees as the default */
    @JvmStatic fun defaultGammaNow(): Double = defaultGamma(if (mode == TapMode.OFF) DEFAULT_MODE else mode, touchTail)
    /** the context weight (gamma) the decision uses now in the mode in effect: the user's own, else the learned one while it acts, else the default */
    @JvmStatic fun gammaInEffect(): Double = fieldParams(mode).gamma
    /** where the context weight in effect comes from: "custom" (the user's number), "learned" (the learner's value, its switch on), "default" */
    @JvmStatic fun gammaSource(m: TapMode = mode): String = when {
        ContextWeight.custom() != null && m != TapMode.OFF -> "custom"
        dev.vibeboard.collect.VbLearner.learnedGamma(m, touchTail) != null -> "learned"
        else -> "default"
    }
    /** the overlay's and the inspector's words for it: " | gamma 0.50 (default)", " | gamma 0.87 (learned)", " | gamma 1.00 (custom)" */
    @JvmStatic fun gammaNote(): String = " | gamma " + String.format(java.util.Locale.ROOT, "%.2f", gammaInEffect()) + " (" + gammaSource() + ")"
    /** the operating point of the rule before the decision function ([RULE], kept for the comparison in dev.vibeboard.shadow.KeyTargetShadow; generic values chosen in the simulation, docs section 20): weight of the prior, its cap in nats, the core of a cell. [GAMMA] was also the plain touch term's common starting weight in every mode until 0.3.2 (now [GAMMA_PLAIN_PROTECTED] ...) */
    const val GAMMA = 0.5
    const val CAP_NATS = 3.0
    const val CORE = 0.5
    const val UNKNOWN_FLOOR = 0.05
    /** the prior may only choose a key whose cell is within this many letter pitches of the touch (docs section 34) */
    const val REACH = 1.0
    val RULE = PriorRuleParams(GAMMA, CAP_NATS, CORE, REACH)
    val PARAMS = KeyPriorParams(unknownFloor = UNKNOWN_FLOOR)

    /** how long the missing-space repair (its own thread) waits at most for a due key prior before taking the decoder (the log-only decode of the
     *  suggestion thread does not wait: the main thread waits for that thread) */
    const val YIELD_REPAIR_MS = 15L
    /** priors kept for states that may recur or were computed ahead */
    const val KEEP = 12
    /** computations ahead waiting at most (the oldest is dropped) */
    const val AHEAD_QUEUE = 3
    private const val THREAD = "vb-key-prior"

    /** the setting; read from the preferences at the start of a field */
    @Volatile @JvmField var enabled = DEFAULT

    /**
     * The key-target view ([KeyViz]) is on: the prior is also computed with the setting off, so that the view can show where the borders would be.
     * A touch never uses it then ([PriorTouch.begin] asks [wanted], which is the setting), and nothing is recorded for such a job.
     */
    @Volatile @JvmField var preview = false

    /**
     * Test switch (file [KNOB_FILE] in the app's files directory, readable only with root on a test device; never set by the app): `legacy=1` the
     * scheduling as it was before the priors were computed ahead (no computation ahead, no kept priors, no prior for a second finger, the thread at its old
     * priority, no yielding, nothing prepared at a field start or a cursor move); the counters and timings stay. `slow=F` / `add=MS`: every job of the
     * prior's thread takes F times as long, plus MS (the thread sleeps after computing), to see what a slower device would do.
     */
    @Volatile @JvmField var legacy = false
    @Volatile var slowFactor = 1.0; private set
    @Volatile var slowAddMs = 0L; private set
    const val KNOB_FILE = "vb_debug_prior"

    /**
     * What a touch needs: the prior ([prior], the one in effect), the touch model and geometry it is applied with, and the state it was computed for.
     * [ngram]: the n-gram's prior; [model]: the model-mixed prior ([ModelKeyPriors]) when the model's letter table of this word was there in time (it is
     * [ngram] itself where the table had nothing consistent with the typed letters), null otherwise; [modelLive]: [prior] is [model] (switch
     * [ModelKeyPriors.PREF]). [ahead]: computed before its state began (or kept from an earlier identical state). Immutable.
     */
    class Snapshot(val stateId: Long, val signature: String, val prior: KeyPrior, val touch: TouchModel, val geometry: KeyboardGeometry,
                   val ngram: KeyPrior = prior, val model: KeyPrior? = null, val modelLive: Boolean = false,
                   cands: IntArray? = null, val ahead: Boolean = false,
                   /** the personal hit regions' offsets of this layout when they are on (the learned centers of the decision function), else null */
                   val offsets: OffsetTable? = null,
                   /** with "Comma and period odds from the language model" ON: the model's word-end odds (comma, period, space) that were put into [prior] and the values of those three keys before ([endBare]); null: none were */
                   val endOdds: DoubleArray? = null, val endBare: DoubleArray? = null,
                   /** at a word start: the language model's chance that an emoji comes next (the emoji key's share, [FnKeys.decide], docs section 211); NaN: none (inside a word, no model, not yet) */
                   val emojiP: Double = Double.NaN) {
        val cands: IntArray = cands ?: geometry.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray()
        /** when it was published (System.nanoTime), for the lead of a touch over it */
        @Volatile var publishedNs = 0L
        /** the same state with [p] in effect (the key-target view draws the other rule through it; the decision function is the same) */
        fun withPrior(p: KeyPrior): Snapshot = Snapshot(stateId, signature, p, touch, geometry, ngram, model, modelLive, cands, ahead, offsets, emojiP = emojiP)
        /** the built functions per mode and touch term (index (mode x 2 + tail) x 4 + the two comparison aids) */
        private val fields = java.util.concurrent.atomic.AtomicReferenceArray<TapField?>(TapMode.values().size * 2 * 64 * 3)
        @Volatile private var postureField: PostureField? = null
        @Volatile private var postureFieldAcro: PostureField? = null
        /** the single decision function of [m] for this state with the touch term in effect (built once per mode, any thread; immutable) */
        fun field(m: TapMode): TapField = field(m, touchTail)
        /** the same with the touch term [tail] (the shadow of the term not in effect) */
        fun field(m: TapMode, tail: Boolean): TapField = field(m, tail, false)
        /** the same for a word that is acronym-like ([acro]: the context weight times [dev.vibeboard.engine.decode.AcronymLike.CONTEXT_FACTOR], [fieldParams]) */
        fun field(m: TapMode, tail: Boolean, acro: Boolean): TapField {
            // vibeboard: the posture-conditional centers (switch vb_posture_touch, on by default since generation 1; docs/engine-decoder.md "Posture"): only for a
            // one-thumb posture the detector is sure enough of; two thumbs (and the switch off) keep the function below exactly
            dev.vibeboard.collect.VbPosture.decidingTable(signature, offsets)?.let { pt ->
                val cached = if (acro) postureFieldAcro else postureField
                cached?.let { if (it.table === pt && it.mode == m && it.field.params === fieldParams(m, tail, acro)) return it.field }
                return buildField(geometry, touch, pt, prior, m, tail, acro).also { if (acro) postureFieldAcro = PostureField(pt, m, it) else postureField = PostureField(pt, m, it) }
            }
            val i = ((m.ordinal * 2 + (if (tail) 1 else 0)) * 64 + switchBits()) * 3 + (if (!acro) 0 else if (dev.vibeboard.typing.UrlWord.inAddress()) 2 else 1)   // none, reduced as in an acronym, reduced as in a web address
            fields.get(i)?.let { return it }
            val built = buildField(geometry, touch, offsets, prior, m, tail, acro)
            fields.set(i, built)
            return built
        }
        /** the function of [m] and touch term [tail] built for this state without a posture's centers, if it was built (the comparison of key-target modes replays the decision with it) */
        fun builtField(m: TapMode, tail: Boolean): TapField? = fields.get(((m.ordinal * 2 + (if (tail) 1 else 0)) * 64 + switchBits()) * 3)
        /** the rule that is not in effect among the n-gram's and the model-mixed prior: null without a model prior */
        fun modelOther(): Snapshot? = if (model == null) null else withPrior(if (modelLive) ngram else model)
    }

    /**
     * Everything a prior depends on in the typing state: the composing word (lower case), the positions of its taps, the previous words and the layout.
     * Two requests with equal keys have the same prior (with the same decoder epoch, [LiveDecoder.PriorEpoch]).
     */
    class StateKey(val typed: String, val xs: FloatArray, val ys: FloatArray, val context: List<String>, val signature: String) {
        override fun equals(other: Any?): Boolean = other is StateKey && typed == other.typed && signature == other.signature && context == other.context &&
            xs.contentEquals(other.xs) && ys.contentEquals(other.ys)
        override fun hashCode(): Int = (typed.hashCode() * 31 + context.hashCode()) * 31 + xs.size
        companion object {
            fun of(typed: String, taps: List<Tap>, context: List<String>, geometry: KeyGeometry) =
                StateKey(typed.lowercase(), FloatArray(taps.size) { taps[it].x }, FloatArray(taps.size) { taps[it].y }, context, geometry.profile.signature)
        }
    }

    /** [preview]: computed only for the key-target view (the setting is off): no timing is recorded; [slot]: the word slot ([slot]) of the state;
     *  [ahead]: computed ahead for a state that may come ([stateId] is then [AHEAD_ID]) */
    class Request(val stateId: Long, val typed: String, val taps: List<Tap>, val context: List<String>, val geometry: KeyGeometry, val preview: Boolean = false,
                  val slot: Long = -1, val ahead: Boolean = false, val downMs: Long = 0L,
                  /** the last side of a word typed with hyphens (docs section "Hyphens"): the model's letter table of the word slot does not apply to it */
                  val noModel: Boolean = false) {
        val key: StateKey by lazy { StateKey.of(typed, taps, context, geometry) }
    }
    const val AHEAD_ID = -1L

    private val state = AtomicLong()
    /**
     * The word slot: changes whenever the word being typed may follow other text than before (the previous words changed, the composing word was emptied
     * after letters, the state is unknown, a pick, a cursor move, a field change, an erase). A model letter table belongs to one slot ([ModelKeyPriors]).
     */
    private val slotCounter = AtomicLong()
    private var lastCtxKey: String? = null
    private var lastTyped = ""
    @JvmStatic fun slot(): Long = slotCounter.get()
    /** key priors are not computed but completions want the model's table: a new word slot starts (VbComplete; ModelKeyPriors.requested) */
    fun slotForCompletions() { slotCounter.incrementAndGet(); slotStartNs = clock() }
    /** when the current word slot began (System.nanoTime): the model's letter table is timed from there */
    @Volatile var slotStartNs = 0L; private set
    private val publishLock = Any()
    @Volatile private var snapshot: Snapshot? = null
    private val pending = AtomicReference<Request?>()
    private val aheadQueue = ArrayDeque<Request>()
    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, THREAD).apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } } }
    /** the geometry of the alphabet keyboard shown now (main thread), for the prior at a word start */
    @Volatile private var shownGeometry: KeyGeometry? = null

    /** computes a snapshot for a request (any thread); replaced by tests */
    @Volatile var compute: (Request) -> Snapshot? = ::computeLive
    /** runs a job; replaced by tests to run it at once */
    @Volatile var runner: (Runnable) -> Unit = { executor.execute(it) }
    /** the taps of the composing word (the collector; tests) */
    @Volatile var tapsOf: (String) -> List<Tap>? = { VbCollect.composingTaps(it) }
    /** the letter taps of a word typed with hyphens (tests replace it) */
    @Volatile var tapsPartsOf: (String) -> List<Tap>? = { VbCollect.composingTapsParts(it) }
    /** the entries of a word with characters that were not taps on the letter layer ([givenTaps]) */
    @Volatile var entriesOf: (String) -> List<Tap?>? = { VbCollect.composingEntries(it) }
    /** the clock (System.nanoTime; tests) */
    @Volatile var clock: () -> Long = { System.nanoTime() }

    @JvmStatic fun currentState(): Long = state.get()
    /** the snapshot published last (tests, debug) */
    fun latest(): Snapshot? = snapshot

    /**
     * The decision function of [m] for a state: the touch term from the user's touch model ([TapField.sharedSigmas]: one width across, one up and
     * down, the same for every key), the learned centers and the space bar's learned edge of the personal hit regions ([offsets], null when they are
     * off; with a [prior] the edge without the base rate, [KeyOffset.spaceEdgeContext]), and the context term from [prior] (null: zero, the same function without context). [tail]: the touch term with the tail (default: the one in effect).
     */
    fun buildField(geometry: KeyboardGeometry, touch: TouchModel, offsets: OffsetTable?, prior: KeyPrior?, m: TapMode, tail: Boolean = touchTail, acro: Boolean = false): TapField =
        buildFieldWith(geometry, touch, offsets, prior, fieldParams(m, tail, acro))

    /** [buildField] with the parameters [params] given (the comparison of key-target modes, dev.vibeboard.collect.ModesShadow, builds each candidate configuration so) */
    fun buildFieldWith(geometry: KeyboardGeometry, touch: TouchModel, offsets: OffsetTable?, prior: KeyPrior?, params: TapFieldParams): TapField {
        val sg = TapField.sharedSigmas(touch)
        return TapField(geometry, candidatesOf(geometry), { code ->
            if (offsets == null || !(Keys.isAlignable(code) || (markLearn && (code == Keys.COMMA || code == Keys.PERIOD)))) null else offsets[code]?.let { o -> doubleArrayOf(o.x.toDouble(), o.y.toDouble()) }   // comma and period: their vertical offset (HitOffsets MARK_Y), zero without data
        }, sg[0], prior, params, sigmaYP = sg[1],
            spaceEdge = if (offsets == null) null else { code -> (offsets[code]?.let { o -> if (prior != null) o.spaceEdgeContext else o.spaceEdge } ?: 0f).toDouble() },
            slip = touch.slip, slipDirections = touch.slipDirections)
    }

    private class Cands(val geometry: KeyboardGeometry, val codes: IntArray)
    @Volatile private var cands: Cands? = null
    /** [TapField.candidates] of [geometry], kept for the last layout (a function is built per key press; the array is only read) */
    private fun candidatesOf(geometry: KeyboardGeometry): IntArray = cands?.takeIf { it.geometry === geometry }?.codes ?: TapField.candidates(geometry).also { cands = Cands(geometry, it) }

    /** the touch model of the last prior computed for each layout (signature): the no-context decision function of that layout is built from it */
    private val touchOf = java.util.concurrent.ConcurrentHashMap<String, TouchModel>()
    private class Filled(val own: TouchModel, val src: TouchModel, val out: TouchModel)
    private val filledOf = java.util.concurrent.ConcurrentHashMap<String, Filled>()

    /**
     * An e-mail field ([dev.vibeboard.collect.FieldLearn.classHere]): the layout's own touch model [own] (empty or sparse: the printed-center default, or a few taps learned
     * there) with, for the keys it lacks data for, the parameters of the ordinary layout's model for the same cell ([AliasFill]; the e-mail layout differs from the ordinary
     * one only by the @ key). The model of another layout with the same letters and the most letter taps is the source; none known yet: the ordinary layout's model is asked
     * for ([requestPrime]) and [own] stands until it is there. Every other field class: [own] itself. Any thread; the result is kept while [own] and the source stay the same.
     */
    @JvmStatic fun filledTouch(signature: String, own: TouchModel): TouchModel {
        if (!emailFieldNow()) return own
        val src = aliasSource(signature, own.geometry)
        if (src == null) { requestPrime(signature); return own }
        filledOf[signature]?.let { if (it.own === own && it.src === src.second) return it.out }
        return AliasFill.fill(own, src.second).also { filledOf[signature] = Filled(own, src.second, it) }
    }

    private fun emailFieldNow() = dev.vibeboard.collect.FieldLearn.classHere() == dev.vibeboard.collect.FieldClass.EMAIL

    /** the signature and touch model of another layout with the same letters and the most letter taps behind them: the ordinary layout, whose shapes an e-mail field borrows */
    private fun aliasSource(signature: String, geometry: KeyboardGeometry): Pair<String, TouchModel>? =
        touchOf.entries.filter { it.key != signature && sameLetterCells(it.value.geometry, geometry) }.maxByOrNull { AliasFill.letterTaps(it.value) }?.let { it.key to it.value }

    private class FilledOffsets(val own: OffsetTable?, val src: OffsetTable, val out: OffsetTable?)
    private val filledOffs = java.util.concurrent.ConcurrentHashMap<String, FilledOffsets>()

    /** [filledTouch] for the learned centers: in an e-mail field the offsets of the keys the layout's own table lacks data for are the ordinary layout's ([AliasFill.fillOffsets]); every other class: [own] */
    private fun filledOffsets(signature: String, own: OffsetTable?): OffsetTable? {
        if (!emailFieldNow() || !HitEngine.enabled) return own
        val g = touchOf[signature]?.geometry ?: return own
        val (srcSig, srcModel) = aliasSource(signature, g) ?: return own
        val srcTable = HitEngine.tableFor(srcSig) ?: return own
        filledOffs[signature]?.let { if (it.own === own && it.src === srcTable) return it.out }
        return AliasFill.fillOffsets(signature, own, srcTable, g, srcModel.geometry).also { filledOffs[signature] = FilledOffsets(own, srcTable, it) }
    }

    private class Zero(val signature: String, val touch: TouchModel, val offsets: OffsetTable?, val mode: TapMode, val params: TapFieldParams, val field: TapField)
    @Volatile private var zero: Zero? = null

    /**
     * The decision function without context for [signature] (Protected and Free when no prior is in play for a touch: a field where the machinery
     * is off, a prior not ready yet, a second finger without one): the same function with the context term zero, so that the map never jumps
     * between two models. Null with the setting off (Off keeps the personal hit regions), with the old rule, or before any prior was computed for
     * the layout in this process (no touch model in memory yet: the hit regions then). Any thread; built once per touch model, offsets and mode.
     */
    @JvmStatic fun zeroField(signature: String): TapField? {
        if (!enabled || oldRule) return null
        if (paused) {   // held still: the function of the moment the hold began, for every layout (see setPauseState)
            frozenZero[signature]?.let { return it.field }
            val f = zeroLive(signature) ?: return null   // a layout first met during the hold with no data yet: not frozen (null is not remembered), it may get its centers
            frozenZero.putIfAbsent(signature, Frozen(f))
            return frozenZero[signature]?.field
        }
        return zeroLive(signature)
    }
    /** the function of one layout as it was when the hold began; [field] null: the layout had no centers yet, and the hold keeps it so (the taps use the hit regions, the labels stay printed) */
    private class Frozen(val field: TapField?)
    private val frozenZero = java.util.concurrent.ConcurrentHashMap<String, Frozen>()

    private fun zeroLive(signature: String): TapField? {
        dev.vibeboard.collect.VbPosture.decidingTable(signature, offsetsFor(signature))?.let { return zeroFieldWith(signature, it) } // vibeboard: posture (on by default since generation 1)
        return zeroFieldPooled(signature)
    }

    /** the field of [Snapshot.field] with a posture's centers */
    class PostureField(val table: OffsetTable, val mode: TapMode, val field: TapField)
    @Volatile private var postureZero: Zero? = null

    /** [zeroField] with other learned centers ([table]: a posture's, docs/engine-decoder.md "Posture"); null where [zeroField] would be */
    @JvmStatic fun zeroFieldWith(signature: String, table: OffsetTable): TapField? {
        if (!enabled || oldRule) return null
        val tm = filledTouch(signature, touchOf[signature] ?: return null)
        val m = mode; val p = fieldParams(m)
        postureZero?.let { if (it.signature == signature && it.touch === tm && it.offsets === table && it.mode == m && it.params === p) return it.field }
        val f = buildField(tm.geometry, tm, table, null, m)
        postureZero = Zero(signature, tm, table, m, p, f)
        return f
    }

    /** [zeroField] with the pooled centers whatever the posture (the posture shadow compares the two) */
    @JvmStatic fun zeroFieldPooled(signature: String): TapField? {
        if (!enabled || oldRule) return null
        val tm = filledTouch(signature, touchOf[signature] ?: return null)
        val off = offsetsFor(signature); val m = mode; val p = fieldParams(m)
        zero?.let { if (it.signature == signature && it.touch === tm && it.offsets === off && it.mode == m && it.params === p) return it.field }
        val f = buildField(tm.geometry, tm, off, null, m)
        zero = Zero(signature, tm, off, m, p, f)
        return f
    }

    /** [zeroField] for the layout of [keyboard] (null for a keyboard that is not an alphabet) */
    @JvmStatic fun zeroFor(keyboard: Keyboard?): TapField? = try {
        if (keyboard == null || !enabled || !classLearned || !applicable(keyboard)) null else VbTouch.geometryFor(keyboard)?.let { zeroField(it.profile.signature) }
    } catch (_: Throwable) { null }

    // ---- web-address fields (p2-warmstart): the learned centers without the machinery

    /** "Use my key centers in address fields" (default on): the tap decision in a web-address field uses the no-context function of the ordinary letters layout */
    const val URL_PREF = "vb_offsets_in_url_fields"
    const val URL_DEFAULT = true
    /** "Move keys in address fields" (default off): a field class without the machinery whose "shift keys with what you type" switch is on gets the key-target mode of ordinary fields, with context from the first letter ([urlMove]; [FieldShapes]; the stored key is the address row's old one) */
    const val URL_MOVE_PREF = "vb_move_keys_in_url_fields"
    const val URL_MOVE_DEFAULT = false
    /** "Move keys in address-bar searches" (default on, docs section 217): in an address field whose text is a search the keys move with what is typed, also when the web-address row's "Shift with typing" box is off; off gives exactly the behavior before pull request 28 */
    const val URL_SEARCH_PREF = "vb_url_search_moves"
    const val URL_SEARCH_DEFAULT = true
    @JvmStatic fun urlSearchMovesOn(p: android.content.SharedPreferences): Boolean = p.getBoolean(URL_SEARCH_PREF, URL_SEARCH_DEFAULT)
    /** the open field is a class without the machinery, its switch is on and the key targets are not off (VbCollect sets it at a field start and clears it at its end; the typed text is read in memory only) */
    @Volatile @JvmField var urlMove = false
    @JvmStatic fun urlMoveWanted(cls: dev.vibeboard.collect.FieldClass, switchOn: Boolean, modeOff: Boolean) = !cls.machinery && FieldShapes.rowOf(cls) != null && switchOn && !modeOff
    /**
     * "Searches in address bars" moves the keys (docs section 217): the open field is a web address field (the URI variation) in which a text with a space is a search
     * ([dev.vibeboard.typing.VbTypingSettings.searchModeAvailable]), the key targets are not off and "Move keys in address-bar searches" ([URL_SEARCH_PREF]) is on (off: the flag is never set and nothing here runs). While its text is a search ([urlSearching]) the keys move with what is typed, as
     * with [urlMove]; while it is a web address they do not, unless the field's own switch ([urlMove]) is on. VbCollect sets it at a field start and clears it at its end.
     */
    @Volatile @JvmField var urlSearch = false
    /** the text of the open address field contains a space, so it is a search (InputLogic sets it from the cached text before the cursor, after every key) */
    @Volatile @JvmField var urlSearching = false
    @JvmStatic fun urlSearchWanted(cls: dev.vibeboard.collect.FieldClass, searchAvailable: Boolean, modeOff: Boolean, searchMoves: Boolean = URL_SEARCH_DEFAULT) =
        cls == dev.vibeboard.collect.FieldClass.URI && searchAvailable && !modeOff && searchMoves
    /** the keys move with what is typed in this field without the machinery: its switch ([urlMove]), or an address field whose text is a search ([urlSearch]) */
    @JvmStatic fun urlMoveNow(): Boolean = urlMove || (urlSearch && urlSearching)
    /** the address field's text became a search or stopped being one: the key picture changes with it (main thread) */
    @JvmStatic fun searchingSet(on: Boolean) {
        if (urlSearching == on) return
        urlSearching = on
        if (urlSearch && !urlMove) KeyViz.changed()
    }
    /** the open field is a class without the machinery and its "use learned key shapes" switch is on (VbCollect sets it at a field start and clears it at its end; nothing else is read from the field) */
    @Volatile @JvmField var urlField = false
    /** the field is a class where the machinery runs and its "use learned key shapes" switch is off: no learned centers are drawn or decide there ([zeroFor], [KeyLabels.wanted]); true everywhere else */
    @Volatile @JvmField var classLearned = true
    /** the field is a class where the machinery runs and its "shift keys with what you type" switch is off: no prior with context there ([wanted]); true everywhere else */
    @Volatile @JvmField var classMove = true

    /** the flags of a field start ([urlField], [urlMove], [classLearned], [classMove], [urlSearch]) */
    data class FieldFlags(val urlField: Boolean, val urlMove: Boolean, val classLearned: Boolean, val classMove: Boolean, val urlSearch: Boolean = false)

    /** the flags of a field of class [cls] whose two switches are [shapes] and [shift], with the key targets off ([modeOff]) or not; [search]: a text with a space is a search there; [searchMoves]: "Move keys in address-bar searches" is on */
    @JvmStatic fun fieldFlags(cls: dev.vibeboard.collect.FieldClass, shapes: Boolean, shift: Boolean, modeOff: Boolean, search: Boolean = false, searchMoves: Boolean = URL_SEARCH_DEFAULT) = FieldFlags(
        urlField = !cls.machinery && FieldShapes.rowOf(cls) != null && shapes,
        urlMove = urlMoveWanted(cls, shift, modeOff),
        classLearned = !cls.machinery || shapes,
        classMove = !cls.machinery || shift,
        urlSearch = urlSearchWanted(cls, search, modeOff, searchMoves))

    /** the setting is on and the open field is a class without the machinery with its shapes switch on: the zero-prior regions decide there (and are drawn) */
    @JvmStatic fun urlWanted(): Boolean = enabled && urlField && !oldRule

    /**
     * Drops every in-memory cache that holds typed text or what was derived from it (a field of a class without the machinery ends or another starts; any thread, but
     * the touch-side caches are only touched from the main thread, which is where VbCollect calls it).
     */
    @JvmStatic fun dropText() {
        synchronized(publishLock) {
            val id = state.incrementAndGet(); slotCounter.incrementAndGet(); slotStartNs = clock()
            lastCtxKey = null; lastTyped = ""; snapshot = null; kept.clear(); lastRequest = null; lastAsk = null; announced = null
            noRequest = NoRequest(id, WHY_FIELD); typedNow = ""
        }
        pending.set(null); synchronized(aheadQueue) { aheadQueue.clear() }; downAhead.clear(); downSnap = null
    }

    /** whether any cache of [dropText] still holds something (tests) */
    internal fun textHeld(): Boolean = announced != null || lastCtxKey != null || lastTyped.isNotEmpty() || lastAsk != null || lastRequest != null || snapshot != null ||
        pending.get() != null || synchronized(aheadQueue) { aheadQueue.isNotEmpty() } || synchronized(publishLock) { kept.isNotEmpty() } || downAhead.isNotEmpty() || downSnap != null || !typedNow.isNullOrEmpty()

    /** builds the ordinary letters layout of the current subtype and width (set by the keyboard switcher at every keyboard load; any thread) */
    @Volatile @JvmField var ordinaryProvider: (() -> Keyboard?)? = null
    private val primedUrl = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** an address field with no ordinary layout used yet in this process: its touch model is made here, off the main thread, so that the first address field gets the learned centers too */
    private fun requestPrime(urlSig: String) {
        if (!primedUrl.add(urlSig)) return
        runner(Runnable { try {
            val kb = ordinaryProvider?.invoke() ?: return@Runnable
            if (!applicable(kb)) return@Runnable
            val g = VbTouch.geometryUncached(kb) ?: return@Runnable
            val st = DecoderShadow.liveState(g) ?: return@Runnable
            val sig = g.profile.signature
            touchOf[sig] = st.touch.model
            if (!oldRule) zeroField(sig)
            KeyViz.changed()
        } catch (_: Throwable) {} })
    }
    @JvmStatic fun ordinaryProviderSet(p: (() -> Keyboard?)?) { ordinaryProvider = p; primedUrl.clear() }

    /** the decision function without context of the ordinary letters layout whose letters sit where this (address field) layout's do, and the codes whose cell is the same on both */
    class AliasField(val urlSignature: String, val field: TapField, val same: Set<Int>)

    /**
     * The function a web-address field decides a touch on a function key with ("Key targets over function keys"): the no-context function of the field ([f], its own or the
     * ordinary layout's) with a flat prior, the context-free stand-in of an ordinary field's context. An address field has no context prior (no language model there), so its function keys kept their
     * whole printed key while an ordinary field's lose their edges to likely neighbors; with the flat prior the letters beside a function key take its edge as they do in an
     * ordinary field where the context says nothing in particular. Letters, digits and the space bar are decided as before: only a touch printed on a function key comes here.
     */
    @JvmStatic fun urlFnField(f: TapField): TapField {
        urlFn?.let { if (it.base === f) return it.field }
        val out = f.withPrior(KeyPrior.flat(PARAMS))
        urlFn = UrlFn(f, out)
        return out
    }
    private class UrlFn(val base: TapField, val field: TapField)
    @Volatile private var urlFn: UrlFn? = null
    @Volatile private var aliasMemo: AliasField? = null

    /** the 26 letters at the same place and size (within 1.5 px) and the same keyboard width */
    @JvmStatic fun sameLetterCells(a: KeyboardGeometry, b: KeyboardGeometry): Boolean {
        if (Math.abs(a.widthPx - b.widthPx) > 2.0) return false
        for (c in 'a'..'z') {
            val x = a.byCode[c.code] ?: return false; val y = b.byCode[c.code] ?: return false
            if (Math.abs(x.cx - y.cx) > 1.5 || Math.abs(x.cy - y.cy) > 1.5 || Math.abs(x.w - y.w) > 1.5 || Math.abs(x.h - y.h) > 1.5) return false
        }
        return true
    }

    private fun sameCell(a: dev.vibeboard.engine.decode.Key, b: dev.vibeboard.engine.decode.Key) =
        Math.abs(a.cx - b.cx) <= 1.5 && Math.abs(a.cy - b.cy) <= 1.5 && Math.abs(a.w - b.w) <= 1.5 && Math.abs(a.h - b.h) <= 1.5

    /**
     * For a touch in a web-address field ([urlField]) on a layout that has no data of its own (its signature differs from the ordinary layout's by the bottom row,
     * so no touch model or learned centers exist for it): the no-context function of the ordinary layout with the same letters, if one was used in this process.
     * Null: not in play (the hit regions or the printed keys decide as before). Only reads; nothing is learned, counted or stored.
     */
    @JvmStatic fun aliasFor(keyboard: Keyboard?): AliasField? = try {
        if (!urlField || keyboard == null || !enabled || oldRule || !applicable(keyboard)) null
        else VbTouch.geometryFor(keyboard)?.let { g ->
            val sig = g.profile.signature
            if (touchOf.containsKey(sig)) null
            else {
                val kg = dev.vibeboard.shadow.ShadowTouch.keyboardGeometry(g)
                val memo = aliasMemo
                val src = touchOf.entries.firstOrNull { it.key != sig && sameLetterCells(it.value.geometry, kg) }
                if (src == null) requestPrime(sig)
                val f = src?.let { zeroField(it.key) }
                if (src == null || f == null) null
                else if (memo != null && memo.urlSignature == sig && memo.field === f) memo
                else AliasField(sig, f, src.value.geometry.keys.filter { k -> kg.byCode[k.code]?.let { sameCell(it, k) } == true }.map { it.code }.toSet()).also { aliasMemo = it }
            }
        }
    } catch (_: Throwable) { null }

    /**
     * The key the address-field function gives a touch at ([x], [y]) printed on [stock] (decided by the hit regions as [static]): only between keys whose cell is the
     * same on both layouts (the letters and, when it sits in the same place, the space bar); a touch on a key the ordinary layout does not have (a slash, a ".com"
     * key) stays with the key printed there.
     */
    @JvmStatic fun decideAlias(a: AliasField, keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key): Key {
        if (FnKeys.plays(keyboard, stock)) {   // a function key: as in an ordinary field without context (only keys that sit alike on both layouts may take its edge)
            val c = FnKeys.decideWith(urlFnField(a.field), keyboard, x, y, stock)
            return if (c == TapField.KEEP || c !in a.same) stock else keyFor(keyboard, c) ?: stock
        }
        val sc = VbTouch.mapKey(static.code); val pc = VbTouch.mapKey(stock.code)
        if (pc !in a.same) return static
        val code = a.field.decide(x.toDouble(), y.toDouble(), pc, null)
        if (code !in a.same) return static
        return when (code) { pc -> stock; sc -> static; else -> keyFor(keyboard, code) ?: stock }
    }

    /** the key the no-context function [f] gives a touch at ([x], [y]) printed on [stock] ([decide] without a snapshot) */
    @JvmStatic fun decideZero(f: TapField, keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key, why: IntArray?): Key {
        if (why != null) { why[0] = -1; why[1] = -1 }
        if (urlField && FnKeys.plays(keyboard, stock)) {   // a web-address field's function key: as in an ordinary field without context ([urlFnField])
            val c = FnKeys.decideWith(urlFnField(f), keyboard, x, y, stock, why)
            return if (c == TapField.KEEP) stock else keyFor(keyboard, c) ?: stock
        }
        val sc = VbTouch.mapKey(static.code); val pc = VbTouch.mapKey(stock.code)
        val code = f.decide(x.toDouble(), y.toDouble(), pc, why)
        return when (code) { pc -> stock; sc -> static; else -> keyFor(keyboard, code) ?: stock }
    }

    /** whether priors are in play now: the setting, and a field where the machinery runs ([VbCollect.machinery]: also private fields, where nothing is kept; never password, e-mail, URI, the lock screen) */
    @JvmStatic fun wanted(): Boolean = enabled && classMove && (VbCollect.machinery() || urlMoveNow())

    /** whether the prior is computed for the next state: [wanted], or the key-target view wants to show it ([preview]); never in a field where the machinery is off */
    @JvmStatic fun computeWanted(): Boolean = (enabled || preview) && classMove && (VbCollect.machinery() || urlMoveNow())

    /** The main keyboard view shows [keyboard] (main thread). */
    @JvmStatic fun keyboardSet(keyboard: Keyboard?) {
        if (keyboard is PopupKeysKeyboard) return   // a long-press popup is no change of the main keyboard: the geometry shown stays (docs section 65)
        geometryShown(try { if (keyboard == null || !applicable(keyboard)) null else VbTouch.geometryFor(keyboard) } catch (_: Throwable) { null })
    }

    /**
     * The letters keyboard of [g] is on show now (null: another page or a popup). A state announced while it was not had no request (no geometry to ask for): the
     * prior of the word start that follows a symbol, a digit or a contraction typed on another page is asked for now, not after the first tap (main thread).
     */
    fun geometryShown(g: KeyGeometry?) {
        shownGeometry = g
        if (g == null || legacy) return
        val a = announced ?: return
        val nr = noRequest ?: return
        if (nr.id != state.get() || nr.why != WHY_NO_TAPS || a.typed == null) return
        Timing.record("key_prior_reask", 0f, 1)
        stateChanged(a.typed, a.prev, WHY_NO_TAPS, approx = true, cause = causeNow)
    }
    private class Announced(val typed: String?, val prev: Array<String>?)
    @Volatile private var announced: Announced? = null

    // ---- why a touch had no ready prior (counters prior.why.NAME, see PriorWatch)

    const val WHY_NONE = 0
    /** the job for the state was computing */
    const val WHY_RUNNING = 1
    /** the state was requested, its job had not started (the thread was idle a moment ago: it had only just been asked) */
    const val WHY_QUEUED = 2
    /** the thread was still busy with the job of a state that had already been replaced */
    const val WHY_SUPERSEDED = 3
    /** the job waited for the decoder, busy with other work (the decision, the missing-space repair, log-only decodes) */
    const val WHY_LOCK = 4
    /** the decoder (touch model, n-gram) or the lexicon was being built */
    const val WHY_REBUILD = 5
    /** the first tap in a field: nothing had been asked yet */
    const val WHY_FIELD = 6
    /** the cursor moved, or the context changed outside typing (a pick, a re-opened word): nothing had been asked yet */
    const val WHY_MOVED = 7
    /** no prior possible for the state: the composing word unknown, no taps for it, taps of several layouts */
    const val WHY_NO_TAPS = 8
    /** the job failed */
    const val WHY_FAILED = 9
    /** a second finger went down while the first was down, and no prior computed ahead was there for the state after the first finger's key */
    const val WHY_ROLLOVER = 10
    /** the prior of the state was for another layout (Shift, a switch of layout) */
    const val WHY_GEOMETRY = 11
    /** the thread was busy computing ahead for another state */
    const val WHY_BEHIND_AHEAD = 12
    private val WHY_NAMES = arrayOf("none", "running", "queued", "superseded", "lock", "rebuild", "field_start", "moved", "no_taps", "failed", "rollover",
        "geometry", "behind_ahead")
    @JvmStatic fun whyName(why: Int): String = WHY_NAMES.getOrElse(why) { "other" }

    // ---- what produced the state of a word start (counters prior.ws.cause.NAME, set by InputLogic just before the state is announced)
    const val CAUSE_OTHER = 0
    /** a plain Space after a word */
    const val CAUSE_SPACE = 1
    /** a Space that changed the word (an autocorrection) */
    const val CAUSE_SPACE_CORRECTED = 2
    /** a punctuation mark committed the word */
    const val CAUSE_PUNCT = 3
    /** Enter (a line break, a send) */
    const val CAUSE_ENTER = 4
    /** Backspace */
    const val CAUSE_BACKSPACE = 5
    /** a suggestion was picked */
    const val CAUSE_PICK = 6
    /** a field started or the keyboard was shown */
    const val CAUSE_FIELD = 7
    /** the cursor moved, or a word was re-opened */
    const val CAUSE_MOVED = 8
    private val CAUSE_NAMES = arrayOf("other", "space", "space_corrected", "punct", "enter", "backspace", "pick", "field", "moved")
    @JvmStatic fun causeName(cause: Int): String = CAUSE_NAMES.getOrElse(cause) { "other" }
    /** the cause of the next state announced by [stateChanged] (main thread; consumed by it) */
    @JvmStatic fun noteCause(cause: Int) { pendingCause = cause }
    private var pendingCause = CAUSE_OTHER
    /** the cause of the state now (main thread) */
    private var causeNow = CAUSE_OTHER

    /** the state [id] has no request, because of [why] */
    private class NoRequest(val id: Long, val why: Int)
    @Volatile private var noRequest: NoRequest? = null
    /** the job that runs now (job thread); [adoptId]: the state a computation ahead turned out to be for */
    private class Job(val r: Request) { @Volatile var adoptId = if (r.ahead) AHEAD_ID else r.stateId }
    @Volatile private var jobNow: Job? = null
    /** the last state whose job ended without a snapshot */
    @Volatile private var failedId = Long.MIN_VALUE
    /** a touch found no prior while the job of its state was due: the timing of how late it came (key_prior_late) */
    private class Missed(val id: Long, val atNs: Long)
    @Volatile private var missed: Missed? = null

    /** Something changed the text or the cursor outside the typing path (a pick, a cursor move, a field change): no snapshot is current any more. */
    @JvmStatic fun invalidate() = invalidate(WHY_MOVED)

    /** [invalidate]; [why]: the reason a touch now finds no prior ([WHY_FIELD], [WHY_MOVED]) */
    @JvmStatic fun invalidate(why: Int) {
        synchronized(publishLock) {
            val id = state.incrementAndGet(); slotCounter.incrementAndGet(); slotStartNs = clock(); lastCtxKey = null
            noRequest = NoRequest(id, why); typedNow = if (why == WHY_FIELD) "" else null
            causeNow = if (why == WHY_FIELD) CAUSE_FIELD else CAUSE_MOVED; pendingCause = CAUSE_OTHER
            if (why == WHY_FIELD) lastAsk = null
        }
        if (why == WHY_FIELD) KeyViz.fieldChanged()   // a field starts, ends or the keyboard is hidden: no picture made so far belongs to what follows
        KeyViz.changed()
    }

    /** "Erase collected data": the touch models fitted from the erased statistics are dropped, so is the snapshot that holds one (and any job in flight is stale). */
    @JvmStatic fun forget() {
        synchronized(publishLock) {
            val id = state.incrementAndGet(); slotCounter.incrementAndGet(); slotStartNs = clock(); lastCtxKey = null; snapshot = null; kept.clear()
            noRequest = NoRequest(id, WHY_MOVED); typedNow = null
        }
        touchOf.clear(); filledOf.clear(); filledOffs.clear(); zero = null; frozenZero.clear(); postureZero = null; aliasMemo = null   // (a hold keeps no function built from erased statistics) the no-context function holds a touch model fitted from the erased statistics
        pending.set(null); synchronized(aheadQueue) { aheadQueue.clear() }; ModelKeyPriors.forget(); KeyViz.changed()
    }

    /** A field starts (main thread): the test switches are read again on the prior's thread. */
    @JvmStatic fun fieldStarted(context: android.content.Context?) {
        try { knobDir = context?.filesDir } catch (_: Throwable) {}
        knobsReadNs = 0L
    }
    @Volatile private var knobDir: java.io.File? = null
    @Volatile private var knobsReadNs = 0L

    /** the composing word of the current state ("" a word start, null unknown); main thread */
    private var typedNow: String? = null
    /** why the taps of the composing word were not available for the state now ([dev.vibeboard.collect.TapsWhy], -1: they were, or no word); the test hook */
    @Volatile private var noTapsWhy = -1

    /**
     * What the test hook adds to a touch's line: the state's cause, the composing word's length and kind (start, letters, apos: it holds an apostrophe or another mark, unknown),
     * why its taps were missing, whether the snapshot of the touch held the model's table, and the table's own state ([ModelKeyPriors.hookState]). No text.
     */
    @JvmStatic fun hookExtra(snap: Snapshot?): String {
        if (dev.vibeboard.collect.Keep.isPassword()) return ""   // a password field with its shift switch on: no hook line says anything about the text
        val t = typedNow
        val kind = when {
            t == null -> "unknown"
            t.isEmpty() -> "start"
            t.any { !it.isLetterOrDigit() } -> "apos"
            else -> "letters"
        }
        val ageMs = if (slotStartNs == 0L) -1L else (clock() - slotStartNs) / 1_000_000L
        return " slot=${slot()} ctx=${lastCtxKey?.split("\u0001")?.size ?: -1} cause=${causeName(causeNow)} tlen=${t?.length ?: -1} tk=$kind nt=$noTapsWhy snapmodel=${if (snap?.model != null) "yes" else "no"} ahead=${if (snap?.ahead == true) 1 else 0}" + ModelKeyPriors.hookState(slot(), ageMs)
    }

    /**
     * Main thread, after every input event: the composing word is now [typed] ("" at a word start; null: unknown, no prior) and [prevWords] the previous
     * words as HeliBoard's NgramContext gives them. Starts the job for the new state, or publishes at once a prior computed ahead; never blocks.
     */
    @JvmStatic fun stateChanged(typed: CharSequence?, prevWords: Array<String>?) = stateChanged(typed, prevWords, WHY_NO_TAPS)

    /**
     * A field started or the cursor moved ([why] [WHY_FIELD] / [WHY_MOVED]; main thread): the prior of the first tap is asked for now rather than after
     * that tap. Not with [legacy].
     */
    @JvmStatic fun stateAfterReset(typed: CharSequence?, prevWords: Array<String>?, why: Int) {
        if (legacy || typed == null || !wanted()) return
        stateChanged(typed, prevWords, why, approx = true)
    }

    /**
     * The letters of a word whose taps are not known (a word re-opened by the resume after a cursor move, an editor that restarted the input) as if tapped at
     * the key centers of the layout shown: the next key's prior depends on the letters before it and on the previous words, so it can be asked for at once
     * for the new position. null if a character is not a letter or digit key of that layout.
     */
    /**
     * The taps of a composing word whose characters did not all come from taps on the letter layer (an apostrophe typed on the symbols page or from the period key's popup, a letter
     * or digit chosen in a long-press popup): the prior of the next key used to be refused for the rest of the word (no taps, [dev.vibeboard.collect.TapsWhy.NON_TAP]). Such a
     * character is a given character: an apostrophe has no key on the letter layer and no tap (the decoder's search treats it as free), a popup letter is taken as tapped at the center
     * of its key. Null if a character cannot be placed (a letter without a key of the layout shown) or the entries do not match the text.
     */
    fun givenTaps(typed: String, entries: List<Tap?>, shown: KeyGeometry?): List<Tap>? {
        val cps = typed.codePoints().toArray()
        if (cps.isEmpty() || cps.size != entries.size || cps.size > 40) return null
        val g = entries.firstOrNull { it != null }?.geometry ?: shown ?: return null
        val out = ArrayList<Tap>(cps.size)
        for (i in cps.indices) {
            val cp = cps[i]
            if (!Character.isLetterOrDigit(cp)) continue   // an apostrophe or another mark: no key, no tap
            val folded = Character.toLowerCase(cp)
            val e = entries[i]
            if (e != null && dev.vibeboard.collect.Keys.isAlignable(e.code) && e.code == folded) { out.add(e); continue }
            val base = baseCode(folded) ?: return null
            if (!g.hasKey(base)) return null
            out.add(Tap(base, g.centreX(base), g.centreY(base), 0L, g))
        }
        return if (out.isEmpty()) null else out
    }

    /** the letter or digit key a character belongs to: itself, or its base letter for an accented one (null: none) */
    private fun baseCode(cp: Int): Int? {
        if (cp in 'a'.code..'z'.code || cp in '0'.code..'9'.code) return cp
        val d = java.text.Normalizer.normalize(String(Character.toChars(cp)), java.text.Normalizer.Form.NFD)
        val c = d.firstOrNull() ?: return null
        return if (c in 'a'..'z' || c in '0'..'9') c.code else null
    }

    /** [givenTaps] for the composing word [t] when the collector says its taps were refused because of such characters */
    private fun givenFor(t: String): List<Tap>? {
        if ('-' in t) return null
        val e = entriesOf(t) ?: return null
        return givenTaps(t, e, shownGeometry)
    }

    /** why the collector has no taps for the composing word (dev.vibeboard.collect.TapsWhy); replaced by tests */
    @Volatile var tapsWhyOf: (String) -> Int = { VbCollect.composingTapsWhy(it).second }

    /**
     * Letters typed into a word that was re-opened by a cursor move (docs section 82): the collector keeps no taps for it (the word's letters were typed earlier, or by another app), so
     * the next key had no prior for the rest of the word, only the first tap after the move had ([stateAfterReset]). The letters of such a word are taken as tapped at the key centers
     * of the layout shown, as the state after the move already does; the same for a word the collector lost the positions of (tainted: reverted commit, pending word not found). Null for
     * every other reason a word has no taps (no taps at all, taps that do not spell the text).
     */
    private fun reopenedTaps(t: String): List<Tap>? {
        val why = try { tapsWhyOf(t) } catch (_: Throwable) { return null }
        if (why != dev.vibeboard.collect.TapsWhy.RESUMED && !(why == dev.vibeboard.collect.TapsWhy.NON_TAP && entriesOf(t) == null)) return null
        return centreTaps(t)
    }

    private fun centreTaps(word: String): List<Tap>? {
        val g = shownGeometry ?: return null
        if (word.isEmpty() || word.length > 40) return null
        val out = ArrayList<Tap>(word.length)
        for (ch in word.lowercase()) {
            if (!(ch in 'a'..'z' || ch in '0'..'9') || !g.hasKey(ch.code)) return null
            out.add(Tap(ch.code, g.centreX(ch.code), g.centreY(ch.code), 0L, g))
        }
        return out
    }

    /** whether [stateAfterReset] would do anything (InputLogic skips reading the context otherwise) */
    /** whether a digit typed in a word may be read as the letter below it: the layout shown has the QWERTY top row under its digits (dev.vibeboard.typing.DigitSlips.rowIsQwerty) */
    @JvmStatic fun digitRowFitsQwerty(): Boolean = try { dev.vibeboard.typing.DigitSlips.rowIsQwerty(shownGeometry) } catch (_: Throwable) { true }

    @JvmStatic fun aheadWanted(): Boolean = !legacy && wanted()

    private fun stateChanged(typed: CharSequence?, prevWords: Array<String>?, whyIfNone: Int, approx: Boolean = false, cause: Int = -1) {
        announced = Announced(typed?.toString(), prevWords)
        noTapsWhy = -1
        val ctxKey = prevWords?.joinToString("\u0001")
        val id: Long; val slot: Long
        synchronized(publishLock) {
            id = state.incrementAndGet()
            val t = typed?.toString()
            // the first character of a word keeps the slot of the word start before it even when the previous words read differently with the word composing (after a line break the words
            // before it count at the start and not once a letter is composing; a first character from a popup or a text input has no start state of its own): the model's table asked at
            // the word start is the table of that word (docs section 82; before, the slot changed at the first character and the table's answer was thrown away as stale)
            val firstChar = t != null && ctxKey != null && lastCtxKey != null && lastTyped.isEmpty() && t.isNotEmpty() && t.codePointCount(0, t.length) == 1
            slot = if (t == null || ctxKey == null || (ctxKey != lastCtxKey && !firstChar) || (t.isEmpty() && lastTyped.isNotEmpty())) slotCounter.incrementAndGet().also { slotStartNs = clock() } else slotCounter.get()
            lastCtxKey = if (t == null) null else ctxKey; lastTyped = t ?: ""
            noRequest = NoRequest(id, whyIfNone); typedNow = t
            causeNow = if (cause >= 0) cause else if (approx) (if (whyIfNone == WHY_FIELD) CAUSE_FIELD else CAUSE_MOVED) else pendingCause
            pendingCause = CAUSE_OTHER
        }
        try {
            if (typed == null || !computeWanted()) return
            val preview = !enabled
            var t = typed.toString()
            var context = if (prevWords == null) emptyList() else LiveDecoder.contextFrom(prevWords)
            lastAsk = Pair(t, context)
            var taps: List<Tap>
            val geometry: KeyGeometry
            // a word typed with hyphens (docs section "Hyphens"): the prior is that of its last side, after the previous words and the sides before it
            val sides = if ('-' in t) dev.vibeboard.engine.decode.Compounds.parts(t) else null
            if (sides != null) {
                val last = sides.last()
                val all = tapsPartsOf(t) ?: return
                val n = last.count { it.isLetterOrDigit() }
                if (n > all.size) return
                taps = all.subList(all.size - n, all.size)
                context = LiveDecoder.contextFrom(((prevWords ?: emptyArray()).toList() + sides.dropLast(1)).toTypedArray())
                t = last
                geometry = if (taps.isEmpty()) (shownGeometry ?: return) else taps[0].geometry
            } else if (t.isEmpty()) { taps = emptyList(); geometry = shownGeometry ?: return }
            else {
                taps = tapsOf(t) ?: (if (approx) null else givenFor(t)) ?: (if (approx || urlMoveNow()) centreTaps(t) else reopenedTaps(t)) ?: run { noTapsWhy = try { tapsWhyOf(t) } catch (_: Throwable) { -1 }; return }
                if (taps.isEmpty()) return; geometry = taps[0].geometry
            }
            if (taps.any { it.geometry.profile != geometry.profile }) return
            val req = Request(id, t, taps, context, geometry, preview, slot, noModel = sides != null)
            lastRequest = req
            noRequest = null
            checkRollover(req)
            if (!legacy && !preview && fromAhead(req)) return
            pending.set(req)
            runner(Runnable { runPending() })
        } catch (_: Throwable) {
        } finally { KeyViz.changed() }   // a no-op unless the key-target view is on
    }

    @Volatile private var lastRequest: Request? = null

    /**
     * The model's letter table of word slot [slot] arrived ([ModelKeyPriors], model worker): if the state now is still the one of the last request and of
     * that slot, its snapshot is computed again so that the next touch has the model-mixed prior (a burst: the word started before the table came).
     */
    fun modelArrived(slot: Long) {
        val r = lastRequest ?: return
        if (r.slot != slot || r.stateId != state.get()) return
        if (pending.compareAndSet(null, r)) runner(Runnable { runPending() })
    }

    /** [p] with the model's word-end odds of [r]'s typed string when the switch is on and the answer is there (never waited for), else [p] itself */
    private fun withWordEnd(p: KeyPrior, r: Request): KeyPrior {
        if (!punctModel) return p
        val o = endOddsOf(r) ?: return p
        return PunctuationPrior.applyWordEnd(p, o)
    }

    /** the model's word-end odds of [r]'s typed string if the rule could use them (comma and period by touch on, a real request, a word of two letters or more, the answer there; never waited for), whatever the switch says: the shadow counters read them with it off too */
    private fun endOddsOf(r: Request): DoubleArray? {
        if (!punctByTouch || r.ahead || r.noModel || r.slot < 0 || r.typed.length < 2) return null
        return ModelKeyPriors.wordEndFor(r.slot, r.typed)
    }

    /** the values of the comma, period and space keys of [p] (the shadow counters restore them to replay the decision without the odds) */
    private fun marksOf(p: KeyPrior) = doubleArrayOf(p.prob(','.code), p.prob('.'.code), p.prob(KeyPrior.SPACE))

    /**
     * The odds and the bare values of the snapshot made from [before] (the prior of the variant that decides) with [after] (the same with the odds put in): null while the switch is off, no odds were
     * applied, or [before] already carried some (a kept state: its bare values are lost, the shadow counters leave the touch out).
     */
    private fun endOf(before: KeyPrior, after: KeyPrior, r: Request): Pair<DoubleArray, DoubleArray>? {
        if (after === before || before.modelMarks || !after.modelMarks) return null
        val o = endOddsOf(r) ?: return null
        return o to marksOf(before)
    }

    /**
     * The model's word-end odds for the typed string [typed] of word slot [slot] arrived ([ModelKeyPriors.wordEndArrived], model worker): if the state now is the one of the last request, its snapshot is
     * computed again so that the next touch has them (an answer that comes after the touch changes nothing for that touch). With the switch off nothing is computed again: the odds changed no prior;
     * the shadow counters read them at the touch ([noteEnd]).
     */
    fun wordEndArrived(slot: Long, typed: String) {
        if (!punctModel) return
        val r = lastRequest ?: return
        if (r.slot != slot || r.stateId != state.get() || !r.typed.equals(typed, ignoreCase = true)) return
        if (pending.compareAndSet(null, r)) runner(Runnable { runPending() })
    }

    // ---- computed ahead and kept

    /** a computed prior and what it was computed with */
    private class Kept(val key: StateKey, val epoch: LiveDecoder.PriorEpoch?, val snap: Snapshot)
    /** guarded by [publishLock] */
    private val kept = ArrayDeque<Kept>()

    private fun sameEpoch(a: LiveDecoder.PriorEpoch?, b: LiveDecoder.PriorEpoch?) = if (a == null) b == null else a.same(b)

    /** the kept prior of [key] if it was computed with the decoder's latest epoch (call with [publishLock] held) */
    private fun keptFor(key: StateKey): Kept? {
        val e = LiveDecoder.priorEpoch
        for (i in kept.indices.reversed()) { val k = kept[i]; if (k.key == key) return if (sameEpoch(k.epoch, e)) k else null }
        return null
    }

    private fun keep(key: StateKey, epoch: LiveDecoder.PriorEpoch?, s: Snapshot) {
        val i = kept.indexOfFirst { it.key == key }
        if (i >= 0) kept.removeAt(i)
        kept.addLast(Kept(key, epoch, s))
        while (kept.size > KEEP) kept.removeFirst()
    }

    /** the learned offsets of the decision function for a layout: the personal hit regions' table as it is installed now (null: regions off or no table yet). A snapshot made from a kept prior takes them from here, not from the one it was made from, which may be older or from before the table existed. */
    private fun offsetsFor(signature: String): OffsetTable? = filledOffsets(signature, if (HitEngine.enabled) HitEngine.tableFor(signature) else null)

    /** the snapshot of [r] from the prior [s] computed for an equal state: [r]'s id, the model's letter table of [r]'s word slot mixed in again */
    private fun adoptFor(s: Snapshot, r: Request): Snapshot {
        val ng = withWordEnd(s.ngram, r)
        val mixed = if (r.noModel) null else try { ModelKeyPriors.mixedFor(r.slot, r.typed, s.ngram, record = false) } catch (_: Throwable) { null }
        val model = mixed?.let { withWordEnd(it, r) }
        val live = model != null && ModelKeyPriors.live
        val end = if (live) endOf(mixed!!, model!!, r) else endOf(s.ngram, ng, r)
        return Snapshot(r.stateId, s.signature, if (live) model!! else ng, s.touch, s.geometry, ng, model, live, s.cands, ahead = true, offsets = offsetsFor(s.signature), endOdds = end?.first, endBare = end?.second, emojiP = emojiOf(r))
    }

    /** Main thread: [req] begins; publishes the prior kept for an equal state, or lets a computation ahead for an equal state stand for its job. */
    private fun fromAhead(req: Request): Boolean {
        val key = req.key
        synchronized(publishLock) {
            val k = keptFor(key)
            if (k != null) {
                val s = adoptFor(k.snap, req)
                s.publishedNs = clock(); snapshot = s
                KeyViz.published()
                return true
            }
            val j = jobNow
            if (j != null && j.r.ahead && j.adoptId == AHEAD_ID && j.r.key == key) { j.adoptId = req.stateId; return true }
        }
        synchronized(aheadQueue) {
            val a = aheadQueue.firstOrNull { it.key == key }
            if (a != null) aheadQueue.remove(a)    // the request itself goes first now
        }
        return false
    }

    /** the computation ahead for each finger that is down (pointer id -> the state after its key); main thread */
    private val downAhead = HashMap<Int, Request>()
    private const val DOWN_MAX_MS = 1500L

    /** the state after the key of the latest finger other than [pointer] that is still down, or the current state */
    private fun baseFor(pointer: Int, downMs: Long): Request? {
        var best: Request? = null; var bestMs = Long.MIN_VALUE
        for ((p, r) in downAhead) {
            if (p == pointer) continue
            val t = r.downMs
            if (downMs - t in 0..DOWN_MAX_MS && t > bestMs) { best = r; bestMs = t }
        }
        if (best != null) return best
        val cur = lastRequest ?: return null
        return if (cur.stateId == state.get() && !cur.preview) cur else null
    }

    /**
     * A finger went down and its key is known ([code]; main thread, VbTouch): the prior of the state after that key is computed ahead, after the job of
     * the current state. A letter extends the composing word by this tap; Space ends the word (the first-letter prior of the next word, with the word as
     * the last previous word). Anything else: nothing.
     */
    @JvmStatic fun touchDown(pointer: Int, code: Int, x: Float, y: Float, downMs: Long) {
        if (legacy || !wanted()) return
        val base = baseFor(pointer, downMs) ?: run { downAhead.remove(pointer); return }
        val next = extend(base, code, x, y, downMs, pointer) ?: run { downAhead.remove(pointer); return }
        downAhead[pointer] = next
        synchronized(publishLock) { if (keptFor(next.key) != null) return }
        synchronized(aheadQueue) {
            if (aheadQueue.any { it.key == next.key }) return
            aheadQueue.addLast(next)
            while (aheadQueue.size > AHEAD_QUEUE) aheadQueue.removeFirst()
        }
        runner(Runnable { runPending() })
    }

    /** The finger [pointer] is lifted (main thread, before its key goes to the input logic). */
    @JvmStatic fun touchUp(pointer: Int) { downAhead.remove(pointer) }

    /** A first finger goes down (no other is down): nothing computed ahead for an earlier finger applies any more (main thread). */
    @JvmStatic fun firstFinger() { downAhead.clear() }

    /** the request of the state after [base] and the key [code] tapped at ([x], [y]); null if there is no such prior */
    private fun extend(base: Request, code: Int, x: Float, y: Float, downMs: Long, pointer: Int): Request? {
        if (code == 32) {
            if (base.typed.isEmpty()) return null
            val g = shownGeometry ?: base.geometry
            return Request(AHEAD_ID, "", emptyList(), LiveDecoder.contextFrom((base.context + base.typed).toTypedArray()), g, slot = -1, ahead = true, downMs = downMs)
        }
        // a mark that ends the word: the state after it is a word start as well (docs section 76; before, nothing was computed ahead for marks and the first tap after one found its prior still running)
        if (code == ','.code || code == ';'.code || code == ':'.code) {
            if (base.typed.isEmpty()) return null
            return Request(AHEAD_ID, "", emptyList(), LiveDecoder.contextFrom((base.context + base.typed).toTypedArray()), shownGeometry ?: base.geometry, slot = -1, ahead = true, downMs = downMs)
        }
        if (code == '.'.code || code == '!'.code || code == '?'.code) {   // a sentence ends: the next word starts a sentence
            if (base.typed.isEmpty()) return null
            return Request(AHEAD_ID, "", emptyList(), LiveDecoder.contextFrom(emptyArray()), shownGeometry ?: base.geometry, slot = -1, ahead = true, downMs = downMs)
        }
        if (code !in 'a'.code..'z'.code && code !in 'A'.code..'Z'.code) return null
        if (base.taps.isNotEmpty() && base.taps[0].geometry.profile != base.geometry.profile) return null
        val tap = Tap(VbTouch.mapKey(code), x, y, downMs, base.geometry, pointer)
        return Request(AHEAD_ID, base.typed + code.toChar(), base.taps + tap, base.context, base.geometry, slot = base.slot, ahead = true, downMs = downMs)
    }

    /** the state a second finger's prior assumed (the first finger's key typed as it went down); checked when that key is committed */
    private var rolloverAssumed: StateKey? = null

    private fun checkRollover(req: Request) {
        val a = rolloverAssumed ?: return
        rolloverAssumed = null
        if (a != req.key) Timing.record("key_prior_ahead_wrong", 0f, 1)   // the second finger's prior was for a state that did not come
    }

    // ---- the job

    private fun runPending() {
        knobs()
        val r = pending.getAndSet(null) ?: synchronized(aheadQueue) { aheadQueue.removeFirstOrNull() } ?: return
        if (!r.ahead && r.stateId != state.get()) return          // a newer state exists: its own job follows
        val job = Job(r)
        try {
            if (r.ahead || !legacy) synchronized(publishLock) {
                // computed ahead (or kept) meanwhile: no computation
                val k = keptFor(r.key)
                if (k != null) {
                    if (!r.ahead && r.stateId == state.get()) { val s = adoptFor(k.snap, r); s.publishedNs = clock(); snapshot = s; lateDone(r.stateId); KeyViz.published() }
                    return
                }
                jobNow = job
            } else jobNow = job
            val t0 = clock()
            val c0 = cpuNs()
            val s = compute(r)
            val ms = (clock() - t0) / 1e6f
            slowDown(ms)
            val cpuD = cpuNs() - c0
            dev.vibeboard.collect.Cpu.add(dev.vibeboard.collect.Cpu.Stage.KEY_PRIOR, cpuD)
            val cpu = cpuD / 1e6f
            if (!r.preview) {
                if (r.ahead) { Timing.recordHist("key_prior_ahead", ms, r.taps.size); Timing.recordHist("key_prior_ahead_cpu", cpu, r.taps.size) }
                else { Timing.record("key_prior", ms, r.taps.size); Timing.recordHist("key_prior_cpu", cpu, r.taps.size) }
            }
            if (s == null) { failedId = job.adoptId; return }
            val epoch = LiveDecoder.priorEpoch
            // checked and set under the lock that every new state takes: a state that has moved on (a commit, an erase) never gets this snapshot
            val published = synchronized(publishLock) {
                if (!legacy && !r.preview) keep(r.key, epoch, s)
                val target = job.adoptId
                if (target != AHEAD_ID && target == state.get()) {
                    val out = if (r.ahead) adoptFor(s, lastRequest?.takeIf { it.stateId == target } ?: r) else s
                    out.publishedNs = clock(); snapshot = out; true
                } else false
            }
            if (published) { lateDone(job.adoptId); KeyViz.published() }
        } catch (_: Throwable) {
            failedId = job.adoptId
            if (!r.preview) Timing.record("key_prior_failed", 0f, 1)
        } finally {
            if (jobNow === job) jobNow = null
            synchronized(idle) { idle.notifyAll() }
        }
    }

    private fun lateDone(id: Long) {
        val m = missed ?: return
        if (m.id != id) return
        missed = null
        Timing.recordHist("key_prior_late", (clock() - m.atNs) / 1e6f, 1)
    }

    private fun cpuNs(): Long = try { android.os.Debug.threadCpuTimeNanos() } catch (_: Throwable) { 0L }

    private fun slowDown(ms: Float) {
        val f = slowFactor; val add = slowAddMs
        if (f <= 1.0 && add <= 0) return
        val extra = ((f - 1.0).coerceAtLeast(0.0) * ms).toLong() + add
        if (extra > 0) try { Thread.sleep(extra) } catch (_: InterruptedException) {}
    }

    /** job thread: the test switches ([legacy], [slowFactor]) at most every 3 s, and the thread's priority */
    private fun knobs() {
        val now = clock()
        if (knobsReadNs != 0L && now - knobsReadNs < 3_000_000_000L) return
        knobsReadNs = now
        if (knobDir != null) try {
            val f = java.io.File(knobDir, KNOB_FILE)
            var leg = false; var slow = 1.0; var add = 0L
            if (f.isFile) for (line in f.readLines()) {
                val (k, v) = line.split('=', limit = 2).map { it.trim() }.let { if (it.size == 2) it[0] to it[1] else return@let null } ?: continue
                when (k) { "legacy" -> leg = v == "1"; "slow" -> slow = v.toDoubleOrNull() ?: 1.0; "add" -> add = v.toLongOrNull() ?: 0L }
            }
            legacy = leg; slowFactor = slow; slowAddMs = add
        } catch (_: Throwable) {}
        priority()
    }

    private var niceNow = Int.MIN_VALUE
    /** the prior's thread runs just under the main thread (one step less favorable); with [legacy] at its old priority (Java NORM - 1 = nice 10) */
    private fun priority() {
        if (Thread.currentThread().name != THREAD) return
        try {
            val want = if (legacy) 10 else (android.os.Process.getThreadPriority(android.os.Process.myPid()) + 1).coerceIn(-4, 1)
            if (want != niceNow) { android.os.Process.setThreadPriority(want); niceNow = want }
        } catch (_: Throwable) {}
    }

    private val idle = Object()

    /**
     * Other work on the live decoder (log-only decodes, the missing-space repair) waits here, at most [maxMs], while the prior of the current state is
     * due (requested and not yet computed): the next tap needs it sooner. Any thread but the main one; returns at once with [legacy].
     */
    @JvmStatic fun yieldTo(maxMs: Long) {
        if (legacy || !enabled) return
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return   // never the main thread
        try {
            val end = clock() + maxMs * 1_000_000L
            synchronized(idle) {
                while (due()) {
                    val left = (end - clock()) / 1_000_000L
                    if (left <= 0) break
                    idle.wait(left)
                }
            }
        } catch (_: Throwable) {}
    }

    /** the current state's prior is requested and not yet published */
    private fun due(): Boolean {
        val id = state.get()
        val p = pending.get()
        if (p != null && p.stateId == id) return true
        val j = jobNow ?: return false
        return j.adoptId == id && !j.r.preview
    }

    /** the model's chance of an emoji at [r]'s word start, for the emoji key (docs section 211): only at a word start, with the model in the key targets and the emoji key taking part; NaN otherwise */
    private fun emojiOf(r: Request): Double =
        if (r.typed.isEmpty() && !r.ahead && !r.noModel && ModelKeyPriors.live && ModelKeyPriors.emojiKeyWants()) ModelKeyPriors.emojiFor(r.slot) else Double.NaN

    private fun computeLive(r: Request): Snapshot? {
        val st = DecoderShadow.liveState(r.geometry) ?: return null
        val prior0 = LiveDecoder.priorFor(st, r.typed, r.taps, r.context, PARAMS)
        // the model-mixed prior: a lookup in the word's letter table when it is there (never waited for), timed apart from the n-gram's prior
        val model0 = if (r.ahead || r.noModel) null else ModelKeyPriors.mixedFor(r.slot, r.typed, prior0, record = !r.preview)
        // the comma and period keys' prior (the decision function's punctuation candidates): the model's marks at a word start, else the n-gram's word end
        val punct = if (r.typed.isEmpty() && !r.ahead && !r.noModel) ModelKeyPriors.punctFor(r.slot) else null
        // with "Comma and period odds from the language model": the model's word-end odds of the typed string, when its answer is there (never waited for)
        val priorB = PunctuationPrior.apply(prior0, r.typed.isEmpty(), punct)
        val prior = withWordEnd(priorB, r)
        val modelB = model0?.let { PunctuationPrior.apply(it, r.typed.isEmpty(), punct) }
        val model = modelB?.let { withWordEnd(it, r) }
        val live = model != null && ModelKeyPriors.live
        val end = if (live) endOf(modelB!!, model!!, r) else endOf(priorB, prior, r)
        val sig = r.geometry.profile.signature
        touchOf[sig] = st.touch.model
        val offsets = offsetsFor(sig)   // after touchOf: an e-mail field needs the layout's own geometry to complete the offsets
        val tmF = filledTouch(sig, st.touch.model)   // an e-mail field: the keys its own model lacks take the ordinary layout's (AliasFill)
        return Snapshot(r.stateId, sig, if (live) model!! else prior, tmF, tmF.geometry, prior, model, live, ahead = r.ahead, offsets = offsets, endOdds = end?.first, endBare = end?.second, emojiP = emojiOf(r))
            .also { if (!oldRule) { it.field(mode); zeroField(sig) } }   // the decision functions (with and without context) are built here, on the prior's thread, not at the touch
    }

    /** the alphabet keyboard, and only the normal full-width portrait one ([VbTouch.standardGeometry]): landscape, one-handed, split and floating keyboards keep their printed cells (no learned targets, shapes, labels or lit regions) */
    fun applicable(keyboard: Keyboard) = keyboard !is PopupKeysKeyboard && keyboard.mId.element.isAlphabet && VbTouch.standardGeometry(keyboard)

    /** The snapshot a touch beginning now on [keyboard] may use: current state, same geometry; null otherwise. */
    fun usable(keyboard: Keyboard): Snapshot? {
        if (paused) return null   // "Pause key resizing": no prior in play (PriorTouch does not even ask), so the decision without context
        val s = snapshot ?: return null
        if (s.stateId != state.get()) return null
        val g = VbTouch.geometryFor(keyboard) ?: return null
        return if (g.profile.signature == s.signature) s else null
    }

    /**
     * The snapshot for a second finger going down on [keyboard] while another is down (main thread): the prior computed ahead for the state after the
     * other finger's key (it is committed before this finger's key), or null. Never with [legacy].
     */
    fun usableSecond(keyboard: Keyboard): Snapshot? {
        if (legacy || paused) return null
        val g = VbTouch.geometryFor(keyboard) ?: return null
        return secondFor(g.profile.signature)
    }

    /** [usableSecond] for the layout of [signature] */
    fun secondFor(signature: String): Snapshot? {
        if (legacy) return null
        var best: Request? = null; var bestMs = Long.MIN_VALUE
        for (r in downAhead.values) { val t = r.downMs; if (t > bestMs) { best = r; bestMs = t } }
        val r = best ?: return null
        val k = synchronized(publishLock) { keptFor(r.key) } ?: return null
        if (k.snap.signature != signature) return null
        rolloverAssumed = r.key
        return Snapshot(AHEAD_ID, k.snap.signature, k.snap.prior, k.snap.touch, k.snap.geometry, k.snap.ngram, null, false, k.snap.cands, ahead = true, offsets = offsetsFor(k.snap.signature))
            .also { it.publishedNs = k.snap.publishedNs }
    }

    /** The snapshot for state [stateId] of the geometry [signature] if it is published and that state is still the current one (any thread; [KeyViz]). */
    fun snapshotFor(stateId: Long, signature: String): Snapshot? {
        if (paused) return null   // "Pause key resizing": the shapes, the overlay and the labels draw the decision without context
        val s = snapshot ?: return null
        return if (s.stateId == stateId && state.get() == stateId && s.signature == signature) s else null
    }

    /** why a first finger going down now finds no usable snapshot (main thread) */
    fun whyNotReady(): Int {
        val cur = state.get()
        val s = snapshot
        if (s != null && s.stateId == cur) return WHY_GEOMETRY
        noRequest?.let { if (it.id == cur) return it.why }
        if (failedId == cur) return if (DecoderShadow.lexiconSize == 0) WHY_REBUILD else WHY_FAILED
        val j = jobNow
        if (j != null) {
            if (j.adoptId == cur) return when (LiveDecoder.priorPhase) {
                LiveDecoder.PHASE_LOCK -> WHY_LOCK
                LiveDecoder.PHASE_REBUILD -> WHY_REBUILD
                else -> WHY_RUNNING
            }
            return if (j.r.ahead) WHY_BEHIND_AHEAD else WHY_SUPERSEDED
        }
        val p = pending.get()
        if (p == null || p.stateId != cur) return WHY_FAILED   // asked, not computing, not waiting: dropped
        return WHY_QUEUED
    }

    /** The key with the prior for a touch at ([x], [y]) (keyboard coordinates) that the static rule gives to [static] and the printed cells to [stock]. */
    fun decide(s: Snapshot, keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key): Key = decide(s, keyboard, x, y, static, stock, null)

    /**
     * [decide]; [why]: see [TapField.decide] / [PriorRule.decide] (the key-target view). With the single decision function (every mode but the old rule)
     * the static decision plays no part: the function's touch term carries the learned offsets itself; [static] is only what is returned when the
     * function keeps the key the static rule would give.
     */
    fun decide(s: Snapshot, keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key, why: IntArray?): Key = decide(s, keyboard, x, y, static, stock, why, false)

    /**
     * Whether a touch that went down now would be decided with the reduced context weight: "Trust taps more in acronyms" is on and the word typed so far is acronym-like at
     * [keyboard]'s shift state. The test [PriorTouch.begin] makes when the finger goes down ([AcroWord.kindAt]); the key-target view, the shapes and the moving labels draw with it, so that
     * the picture is the decision inside a web address too ("Recognize web addresses while typing", [dev.vibeboard.typing.UrlWord]: the same reduced weight), and inside an acronym, from the moment the word becomes acronym-like (the second Shift capital, Caps Lock, a learned all-capitals prefix) to the moment it stops.
     */
    @JvmStatic fun acroNow(keyboard: Keyboard?): Boolean =
        keyboard != null && try { applicable(keyboard) && ((dev.vibeboard.typing.AcroWord.trust && dev.vibeboard.typing.AcroWord.kindAt(keyboard) != dev.vibeboard.engine.decode.AcronymLike.Kind.NONE) || dev.vibeboard.typing.UrlWord.reduces()) } catch (_: Throwable) { false }

    /** [decide] in a word that is acronym-like ([acro]: the field with the context weight times [dev.vibeboard.engine.decode.AcronymLike.CONTEXT_FACTOR]); the old rule has no such weight */
    fun decide(s: Snapshot, keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key, why: IntArray?, acro: Boolean): Key {
        if (why != null) { why[0] = -1; why[1] = -1 }
        val sc = VbTouch.mapKey(static.code); val pc = VbTouch.mapKey(stock.code)
        if (!oldRule) {
            if (FnKeys.plays(keyboard, stock)) {   // "Key targets over function keys" (off by default): a touch printed on a function key
                val c = FnKeys.decide(s, keyboard, x, y, stock, why, acro = acro)   // in an acronym-like word the function keys use the reduced context too
                return if (c == TapField.KEEP) stock else keyFor(keyboard, c) ?: stock
            }
            val field = s.field(mode, touchTail, acro)
            val p = if (markGuard) MarkContext.place else null   // the mark guard (off by default): the margins of the period and the comma at this place
            val code = if (p != null && p.field) field.decide(x.toDouble(), y.toDouble(), pc, why, MarkContext.periodMargin(p), MarkContext.commaMargin(p)) else field.decide(x.toDouble(), y.toDouble(), pc, why)
            return when (code) { pc -> stock; sc -> static; else -> keyFor(keyboard, code) ?: stock }
        }
        val printed = s.geometry.byCode[pc] ?: return static
        val code = PriorRule.decide(x.toDouble(), y.toDouble(), sc, printed, s.prior, s.touch, s.cands, RULE, why)
        if (code == sc) return static
        return keyFor(keyboard, code) ?: static
    }

    /** the keys of one keyboard by mapped code; built once per keyboard and then only read, so [decide] may run on any thread (the key-target view) */
    private class KeyIndex(val keyboard: Keyboard, val byCode: HashMap<Int, Key>)
    @Volatile private var keyIndex: KeyIndex? = null
    private fun keyFor(keyboard: Keyboard, code: Int): Key? {
        var ix = keyIndex
        if (ix == null || ix.keyboard !== keyboard) {
            val m = HashMap<Int, Key>()
            for (k in keyboard.sortedKeys) if (!k.isSpacer) { val c = VbTouch.mapKey(k.code); if (!m.containsKey(c) || (c == 32 && k.width > m[c]!!.width)) m[c] = k }
            ix = KeyIndex(keyboard, m); keyIndex = ix
        }
        return ix.byCode[code]
    }

    // ---- what the touch did, for the collector (main thread): taken by VbTouch when the key of the touch is known

    /** 0 the prior was not in play, 1 in play but not ready (late or missing), 2 ready and the key unchanged, 3 ready and it changed the key */
    const val NOT_IN_PLAY = 0
    const val NOT_READY = 1
    const val READY_SAME = 2
    const val READY_CHANGED = 3
    private var downState = NOT_IN_PLAY
    /** the static rule's key code of the touch whose prior changed the key ([READY_CHANGED]), for the key-target shadow with the switch on */
    private var downStatic = dev.vibeboard.collect.Tap.NO_CODE
    /** the snapshot the touch's first decision used (READY_SAME, READY_CHANGED), for the model-mixed key-target shadow (Tap.priorSnap) */
    private var downSnap: Snapshot? = null
    /** the rest, packed ([takeDownInfo]) */
    private var downInfo = 0
    fun noteDown(st: Int, static: Int = dev.vibeboard.collect.Tap.NO_CODE, snap: Snapshot? = null) { downState = st; downStatic = static; downSnap = snap }
    @JvmStatic fun takeDownState(): Int { val s = downState; downState = NOT_IN_PLAY; return s }
    @JvmStatic fun takeDownStatic(): Int { val s = downStatic; downStatic = dev.vibeboard.collect.Tap.NO_CODE; return s }
    /**
     * "Trust taps more in acronyms" ([dev.vibeboard.typing.AcroWord]): what the touch's first decision did in a word that is acronym-like, packed: bits 0-1 the kind ([AcronymLike.Kind] ordinal),
     * bit 2 the reduced context weight decided the key (the setting is on), bit 3 the other rule (full context when the setting is on, reduced when it is off) would have decided another key; [downAcroAlt] that key's mapped code.
     * Taken by [dev.vibeboard.collect.VbTouch] with the rest; 0: not acronym-like.
     */
    private var downAcro = 0
    private var downAcroAlt = dev.vibeboard.collect.Tap.NO_CODE
    fun noteAcro(v: Int, alt: Int) { downAcro = v; downAcroAlt = alt }
    /**
     * The shadow counters' odds ([dev.vibeboard.collect.PunctShadow], docs section 135): with the switch off, the model's word-end odds that were there when the touch's first decision was made on [s]
     * (the answer the cascade already got; read, never asked for; null when none, or when the touch had no snapshot of the state they belong to). With the switch on the snapshot carries them ([Snapshot.endOdds]).
     * Taken by [dev.vibeboard.collect.VbTouch] with the rest. Main thread.
     */
    private var downEnd: DoubleArray? = null
    fun noteEnd(s: Snapshot) {
        downEnd = if (s.endOdds != null || punctModel || !punctByTouch || !dev.vibeboard.collect.PunctShadow.on) null else {
            val r = lastRequest
            if (r == null || r.stateId != s.stateId) null else endOddsOf(r)
        }
    }
    @JvmStatic fun takeDownEnd(): DoubleArray? { val s = downEnd; downEnd = null; return s }
    @JvmStatic fun takeDownAcro(): Int { val s = downAcro; downAcro = 0; return s }
    @JvmStatic fun takeDownAcroAlt(): Int { val s = downAcroAlt; downAcroAlt = dev.vibeboard.collect.Tap.NO_CODE; return s }
    @JvmStatic fun takeDownSnapshot(): Snapshot? { val s = downSnap; downSnap = null; return s }
    /** why (bits 0-4), second finger (5), word start (6), ahead (7), model table at a word start (8-9: 0 not wanted, 1 missing, 2 there), cause (10-13), re-opened (14), age bin of the table's request (15-18), its kind (19-20) */
    @JvmStatic fun takeDownInfo(): Int { val s = downInfo; downInfo = 0; return s }
    /** [takeDownInfo] without taking it (the test hook) */
    @JvmStatic fun peekDownInfo(): Int = downInfo
    @JvmStatic fun unpackInfo(info: Int, tap: Tap) {
        tap.priorWhy = info and 31; tap.priorSecond = info and 32 != 0; tap.priorWordStart = info and 64 != 0; tap.priorAhead = info and 128 != 0
        tap.priorModel = (info shr 8) and 3
        tap.priorCause = (info shr 10) and 15
        tap.priorResumed = info and (1 shl 14) != 0
        tap.priorAgeBin = (info shr 15) and 15; tap.priorKind = (info shr 19) and 3
    }

    /**
     * A touch began (first finger, or [second] finger during a rollover) with the prior in play; [snap] what it may use. Notes its state and why it
     * found none, and times the lead of a ready prior (key_prior_lead) or marks the touch so that a late prior is timed (key_prior_late). Main thread.
     */
    fun noteBegin(keyboard: Keyboard, snap: Snapshot?, second: Boolean) {
        noteDown(if (snap == null) NOT_READY else READY_SAME)
        val now = clock()
        var info = 0
        if (second) info = info or 32
        val wordStart = !second && typedNow?.isEmpty() ?: (noRequest?.let { it.id == state.get() && it.why == WHY_FIELD } == true)
        // the first tap in a word re-opened by a cursor move (the state came from [stateAfterReset] and has letters): counted apart, with the model's table
        val resumed = !second && !wordStart && causeNow == CAUSE_MOVED && typedNow?.isNotEmpty() == true
        if (wordStart || resumed) {
            if (wordStart) info = info or 64 else info = info or (1 shl 14)
            val model = try { if (ModelKeyPriors.shadowWanted()) (if (ModelKeyPriors.tableFor(slot()) != null) 2 else 1) else 0 } catch (_: Throwable) { 0 }
            info = info or (model shl 8) or ((causeNow and 15) shl 10)
            // the age of the table's request at this first tap and who asked (bits 15-18, 19-20): the export's histogram of the table's age (docs section 82)
            if (wordStart && model != 0) info = info or (ModelKeyPriors.firstTapAgeBin(slot(), now) shl 15) or (ModelKeyPriors.firstTapKind(slot()) shl 19)
        }
        if (snap != null) {
            if (snap.ahead) info = info or 128
            if (!second && snap.publishedNs != 0L) Timing.recordHist("key_prior_lead", (now - snap.publishedNs) / 1e6f, 1)
        } else if (second) info = info or WHY_ROLLOVER
        else {
            val why = whyNotReady()
            info = info or why
            if (why == WHY_RUNNING || why == WHY_QUEUED || why == WHY_LOCK || why == WHY_REBUILD || why == WHY_SUPERSEDED || why == WHY_BEHIND_AHEAD)
                missed = Missed(state.get(), now)
        }
        downInfo = info
    }

    /** Main-thread time of a touch event ([action] down or up, [ns]), histogram only (touch_main_down, touch_main_up), in collected fields. */
    fun touchMainTime(action: Int, ns: Long) {
        if (!VbCollect.collecting()) return
        val stage = when (action) { 0, 5 -> "touch_main_down"; 1, 6 -> "touch_main_up"; else -> return }
        Timing.recordHist(stage, ns / 1e6f, 1)
    }

    /** [touchMainTime] plus the thread CPU time of the same event ([cpu0]: the thread's CPU ns at its start, 0 = not measured): touch_main_down_cpu / touch_main_up_cpu,
     *  so wall against CPU tells a busy phone (waiting for a CPU) from slow work. Also tells the performance hint session how long an up event took (LoadPerf step 5). */
    fun touchMainTime(action: Int, ns: Long, cpu0: Long) {
        if (action == 1 || action == 6) dev.vibeboard.typing.PerfHints.reportUp(ns)
        touchMainTime(action, ns)
        if (cpu0 <= 0L || !VbCollect.collecting()) return
        val stage = when (action) { 0, 5 -> "touch_main_down_cpu"; 1, 6 -> "touch_main_up_cpu"; else -> return }
        val c = android.os.Debug.threadCpuTimeNanos() - cpu0
        if (c >= 0L) Timing.recordHist(stage, c / 1e6f, 1)
    }

    /** the composing word and previous words of the last state a prior was wanted for (tests; memory only) */
    @Volatile var lastAsk: Pair<String, List<String>>? = null

    /** tests */
    fun resetForTest() {
        oldRule = false; mode = TapMode.PROTECTED
        frozenZero.clear(); pauseState = PauseState.OFF; pausedField = null; fieldNow = null; oneShotAtNs = 0L; pauseListeners.clear(); doubleTapMs = { android.view.ViewConfiguration.getDoubleTapTimeout().toLong() }
        lastAsk = null; snapshot = null; pending.set(null); state.set(0); slotCounter.set(0); lastCtxKey = null; lastTyped = ""; downState = NOT_IN_PLAY
        downStatic = dev.vibeboard.collect.Tap.NO_CODE; downSnap = null; downInfo = 0; downAcro = 0; downAcroAlt = dev.vibeboard.collect.Tap.NO_CODE; downEnd = null; lastRequest = null; keyIndex = null; compute = ::computeLive
        runner = { executor.execute(it) }; clock = { System.nanoTime() }; tapsOf = { VbCollect.composingTaps(it) }; tapsPartsOf = { VbCollect.composingTapsParts(it) }; entriesOf = { VbCollect.composingEntries(it) }
        synchronized(publishLock) { kept.clear() }; synchronized(aheadQueue) { aheadQueue.clear() }; downAhead.clear(); rolloverAssumed = null
        noRequest = null; jobNow = null; failedId = Long.MIN_VALUE; missed = null; typedNow = null; legacy = false; slowFactor = 1.0; slowAddMs = 0L; knobDir = null
        knobsReadNs = 0L; slotStartNs = 0L
        touchOf.clear(); filledOf.clear(); filledOffs.clear(); zero = null; classLearned = true; classMove = true; urlField = false; urlMove = false; urlSearch = false; urlSearching = false
        dev.vibeboard.typing.UrlWord.reset()
    }
    fun publishForTest(s: Snapshot) { snapshot = s }
    fun setTouchForTest(signature: String, tm: TouchModel?) { if (tm == null) touchOf.remove(signature) else touchOf[signature] = tm; zero = null }
    fun hasTouchForTest(signature: String): Boolean = touchOf.containsKey(signature)
    fun setShownForTest(g: KeyGeometry?) { shownGeometry = g }
    fun setKnobsForTest(legacy: Boolean, slow: Double = 1.0, addMs: Long = 0L) { this.legacy = legacy; slowFactor = slow; slowAddMs = addMs; knobsReadNs = clock() }
}

/**
 * The key prior's part of one touch, for a key detector (main thread only); one per finger ([helium314.keyboard.keyboard.KeyDetector.vbPointer]).
 * [begin] when the first finger goes down takes the snapshot if it is current; [beginSecond] when another finger goes down while one is down takes the
 * prior computed ahead for the state after the first finger's key; [otherFinger] drops it. The first decision of a touch is kept while the finger stays
 * near where it went down, so that press, small moves and release agree.
 */
class PriorTouch {
    private var snap: KeyPriors.Snapshot? = null
    private var kept: Key? = null
    /** the keyboard changed under this finger after [kept] was decided ([relayout]): the next decision is kept in its place */
    private var relaid = false
    private var keptX = 0; private var keptY = 0
    private var first = true
    /** the kind of acronym-like word this touch is in (set when the finger goes down; [dev.vibeboard.typing.AcroWord]), NONE for an ordinary word */
    private var acro = dev.vibeboard.engine.decode.AcronymLike.Kind.NONE
    /** the kind of web address this touch is in (set when the finger goes down; [dev.vibeboard.typing.UrlWord], "Recognize web addresses while typing"), NONE outside one */
    private var url = dev.vibeboard.engine.decode.UrlLike.Kind.NONE

    val active get() = snap != null

    /** for the test hook ([TestHook]): the reason the touch found no prior ([TestHook.whyName]), and whether its first decision was logged */
    private var hookWhy = TestHook.NOT_IN_PLAY; private var hookInfo = 0; private var logged = false; private var hookExtra = ""

    fun begin(keyboard: Keyboard?) {
        kept = null; relaid = false; first = true; snap = null; logged = false; hookWhy = TestHook.NOT_IN_PLAY; hookInfo = 0; hookExtra = ""
        KeyPriors.firstFinger()
        acro = acroKind(keyboard); url = urlKind(keyboard)
        if (keyboard == null || !KeyPriors.wanted() || KeyPriors.paused || !KeyPriors.applicable(keyboard)) { KeyPriors.noteDown(KeyPriors.NOT_IN_PLAY); return }   // paused: as in a field with no prior
        snap = KeyPriors.usable(keyboard)
        KeyPriors.noteBegin(keyboard, snap, second = false)
        if (TestHook.on) { hookInfo = KeyPriors.peekDownInfo(); hookWhy = hookInfo and 31; hookExtra = KeyPriors.hookExtra(snap) }
    }

    fun beginSecond(keyboard: Keyboard?) {
        kept = null; relaid = false; first = true; snap = null; logged = false; hookWhy = TestHook.NOT_IN_PLAY; hookInfo = 0; hookExtra = ""
        acro = acroKind(keyboard); url = urlKind(keyboard)
        if (keyboard == null || !KeyPriors.wanted() || KeyPriors.paused || !KeyPriors.applicable(keyboard)) { KeyPriors.noteDown(KeyPriors.NOT_IN_PLAY); return }   // paused: as in a field with no prior
        snap = KeyPriors.usableSecond(keyboard)
        KeyPriors.noteBegin(keyboard, snap, second = true)
        if (TestHook.on) { hookInfo = KeyPriors.peekDownInfo(); hookWhy = hookInfo and 31; hookExtra = KeyPriors.hookExtra(snap) }
    }

    private fun acroKind(keyboard: Keyboard?): dev.vibeboard.engine.decode.AcronymLike.Kind =
        if (keyboard == null || !KeyPriors.applicable(keyboard)) dev.vibeboard.engine.decode.AcronymLike.Kind.NONE else try { dev.vibeboard.typing.AcroWord.kindAt(keyboard) } catch (_: Throwable) { dev.vibeboard.engine.decode.AcronymLike.Kind.NONE }

    private fun urlKind(keyboard: Keyboard?): dev.vibeboard.engine.decode.UrlLike.Kind =
        if (keyboard == null || !KeyPriors.applicable(keyboard)) dev.vibeboard.engine.decode.UrlLike.Kind.NONE else try { dev.vibeboard.typing.UrlWord.kindNow() } catch (_: Throwable) { dev.vibeboard.engine.decode.UrlLike.Kind.NONE }

    /** the first decision of a touch in a web address: counted ([dev.vibeboard.typing.UrlWord.tapped]); [other]: the key the other weight decided (null: the same or none) */
    private fun urlNote(out: Key?, other: Key?) {
        if (url == dev.vibeboard.engine.decode.UrlLike.Kind.NONE) return
        val differs = out != null && other != null && VbTouch.mapKey(out.code) != VbTouch.mapKey(other.code)
        dev.vibeboard.typing.UrlWord.tapped(out != null && out.code > 0 && Character.isLetter(out.code), differs)
    }

    /** the first decision of a touch in an acronym-like word: what it did, for the counters and the sampled row ([KeyPriors.noteAcro]); [other]: the key the other rule decided (null: the same or none) */
    private fun acroNote(out: Key?, other: Key?) {
        if (acro == dev.vibeboard.engine.decode.AcronymLike.Kind.NONE) return
        val trust = dev.vibeboard.typing.AcroWord.trust
        val differs = out != null && other != null && VbTouch.mapKey(out.code) != VbTouch.mapKey(other.code)
        KeyPriors.noteAcro(acro.ordinal or (if (trust) 4 else 0) or (if (differs) 8 else 0), if (differs) VbTouch.mapKey(other!!.code) else Tap.NO_CODE)
        dev.vibeboard.typing.AcroWord.detected(acro)
    }

    private fun hook(keyboard: Keyboard, out: Key, prior: Boolean) {
        if (logged) return
        logged = true
        TestHook.tap(keyboard, out, prior, hookWhy, hookInfo, hookExtra)
    }

    fun otherFinger() { snap = null }

    /**
     * The keyboard changed under this finger while it is down: its own press ended a one-shot or automatic Shift because another finger is down
     * (KeyboardState resets the shift when a second finger presses, as stock does), or switched the layout. The tracker then decides the key of
     * the press again on the new keyboard; the key kept from the first decision belongs to the OLD keyboard (on a shifted one its code is the capital
     * letter) and must not be returned for it, or a one-shot Shift capitalizes two overlapping letters. The next decision is made on [keyboard], in the
     * acronym state that keyboard shows, and kept in its place.
     */
    fun relayout(keyboard: Keyboard?) {
        if (kept != null) { kept = null; relaid = true }
        acro = acroKind(keyboard); url = urlKind(keyboard)
    }

    /** the decision function this touch is decided with (the snapshot's, else the one without context), for the research recordings; null when none */
    fun researchField(keyboard: Keyboard): dev.vibeboard.engine.decode.TapField? = try { snap?.field(KeyPriors.mode, KeyPriors.touchTail, false) ?: KeyPriors.zeroFor(keyboard) } catch (_: Throwable) { null }

    fun detect(keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key): Key {
        val k = kept
        if (k != null) {
            val r = keyboard.mMostCommonKeyWidth / 4
            if (Math.abs(x - keptX) <= r && Math.abs(y - keptY) <= r) return k
        }
        val s = snap
        if (s == null) {
            // no prior in play for this touch: with Protected or Free the same decision function with the context term zero (Off: null, the hit regions)
            val z = KeyPriors.zeroFor(keyboard)
            if (z == null) {
                // an address field on a layout with no data of its own: the learned centers of the ordinary layout with the same letters, no context (nothing is recorded)
                val al = KeyPriors.aliasFor(keyboard)
                val o = if (al == null) static else KeyPriors.decideAlias(al, keyboard, x, y, static, stock)
                if (first) { acroNote(null, null); urlNote(o, null) }
                if (al != null && (first || relaid)) { first = false; relaid = false; kept = o; keptX = x; keptY = y }
                if (TestHook.on) hook(keyboard, o, false)
                return o
            }
            val out = KeyPriors.decideZero(z, keyboard, x, y, static, stock, null)
            if (first) { acroNote(null, null); urlNote(out, null) }
            if (first) { first = false; kept = out; keptX = x; keptY = y } else if (relaid) { relaid = false; kept = out; keptX = x; keptY = y }
            if (TestHook.on) hook(keyboard, out, false)
            return out
        }
        // "Trust taps more in acronyms": in an acronym-like word the key is decided with the reduced context weight while the setting is on, with the full one while it is off; the other rule is decided too, for the counters
        // "Recognize web addresses while typing" reduces the same weight, with its own setting
        val acroOn = acro != dev.vibeboard.engine.decode.AcronymLike.Kind.NONE; val urlOn = url != dev.vibeboard.engine.decode.UrlLike.Kind.NONE
        val trust = (acroOn && dev.vibeboard.typing.AcroWord.trust) || (urlOn && dev.vibeboard.typing.UrlWord.trust)
        var out: Key
        var other: Key? = null
        if (acroOn || urlOn) {
            val reduced = KeyPriors.decide(s, keyboard, x, y, static, stock, null, true)
            val full = KeyPriors.decide(s, keyboard, x, y, static, stock, null, false)
            out = if (trust) reduced else full; other = if (trust) full else reduced
        } else out = KeyPriors.decide(s, keyboard, x, y, static, stock)
        if (TestHook.on) hook(keyboard, out, true)
        if (first) {
            acroNote(out, other); urlNote(out, other)
            first = false; kept = out; keptX = x; keptY = y
            if (out !== static) KeyPriors.noteDown(KeyPriors.READY_CHANGED, static.code, s) else KeyPriors.noteDown(KeyPriors.READY_SAME, snap = s)
            try { KeyPriors.noteEnd(s) } catch (_: Throwable) {}   // the shadow counters of the comma and period odds (docs section 135): the odds there now, with the switch off
            if (FnKeys.on || FnKeys.shadowWanted) try { FnKeys.noteDown(s, keyboard, x, y, stock, out, trust && (acroOn || urlOn)) } catch (_: Throwable) {}
        } else if (relaid) { relaid = false; kept = out; keptX = x; keptY = y }
        return out
    }
}
