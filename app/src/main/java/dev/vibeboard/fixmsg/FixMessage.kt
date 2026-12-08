// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.fixmsg.AppliedChange
import dev.vibeboard.engine.fixmsg.FieldEditor
import dev.vibeboard.engine.fixmsg.FieldSnapshot
import dev.vibeboard.engine.fixmsg.FixField
import dev.vibeboard.engine.fixmsg.FixKinds
import dev.vibeboard.engine.fixmsg.FixParams
import dev.vibeboard.engine.fixmsg.FixWords
import dev.vibeboard.engine.fixmsg.MessageFixer
import dev.vibeboard.engine.fixmsg.Proposal
import dev.vibeboard.engine.fixmsg.WindowScorer
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.LlmRuntime
import dev.vibeboard.llm.ModelProfile
import dev.vibeboard.llm.ModelProfiles
import dev.vibeboard.llm.Purpose
import dev.vibeboard.llm.ScoreRequest
import dev.vibeboard.shadow.DecoderShadow
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Numbers-only counters of the "fix this message" action (docs/engine-decoder.md, "Fix this message"; the share allowlist lists them; a test compares).
 * Nothing about the text is counted: how often the key was pressed, how many words were looked at, how many changes were proposed (by kind) and applied, how often the
 * review of the applied changes was opened, how many changes were undone, and how long a run took (buckets).
 */
object FixCounters {
    val COUNTER_NAMES: List<String> = listOf(
        "fixmsg.pressed", "fixmsg.words", "fixmsg.proposed", "fixmsg.proposed.apostrophe", "fixmsg.proposed.spelling", "fixmsg.proposed.space", "fixmsg.none",
        "fixmsg.applied", "fixmsg.reviewed", "fixmsg.undone", "fixmsg.canceled", "fixmsg.stale", "fixmsg.verify_failed", "fixmsg.restore_failed",
        "fixmsg.refused.field", "fixmsg.refused.unreadable", "fixmsg.refused.too_long", "fixmsg.refused.no_model", "fixmsg.refused.not_ready", "fixmsg.untuned",
        "fixmsg.refused.no_answer",
        "fixmsg.applied.spelling", "fixmsg.applied.caps", "fixmsg.applied.punct", "fixmsg.applied.word", "fixmsg.applied.taught", "fixmsg.applied.other",
        "fixmsg.undone.spelling", "fixmsg.undone.caps", "fixmsg.undone.punct", "fixmsg.undone.word", "fixmsg.undone.taught", "fixmsg.undone.other",
        "fixmsg.ms.lt500", "fixmsg.ms.lt1000", "fixmsg.ms.lt3000", "fixmsg.ms.lt10000", "fixmsg.ms.ge10000",
    )

    /** where a count goes (tests replace it) */
    @Volatile @JvmField var sink: (String, Long) -> Unit = { n, by -> try { VbCollect.countOnly(n, by) } catch (_: Throwable) {} }

    /** the counter of applied or undone changes of one kind ([prefix] "fixmsg.applied." or "fixmsg.undone."; [FixKinds]) */
    fun countKind(prefix: String, kind: String, by: Long = 1) = count(prefix + kind, by)

    fun count(name: String, by: Long = 1) { if (by > 0) try { sink(name, by) } catch (_: Throwable) {} }

    fun msBucket(ms: Long) = when { ms < 500 -> "fixmsg.ms.lt500"; ms < 1000 -> "fixmsg.ms.lt1000"; ms < 3000 -> "fixmsg.ms.lt3000"; ms < 10000 -> "fixmsg.ms.lt10000"; else -> "fixmsg.ms.ge10000" }
}

/** The settings of the rule for the model that is installed, and whether they were measured for it. */
class FixTuning(val params: FixParams, val tuned: Boolean)

/**
 * Which setting runs with which model. The model is identified by what the app identifies models by everywhere (the SHA-256 and the size of the file, [ModelProfiles]), never
 * by its name: tt38m and distilgpt2 get the settings measured for them (docs/engine-decoder.md, "Fix this message"); any other model, and a file that is not in the table,
 * gets the cautious setting (fewer and surer fixes) and the summary says it is not tuned for the model.
 */
object FixTunings {
    fun of(profile: ModelProfile): FixTuning = when (profile.id) {
        ModelProfiles.TT38M.id -> FixTuning(FixParams.tt38m(), true)
        ModelProfiles.DISTILGPT2_Q8_0.id -> FixTuning(FixParams.distilgpt2(), true)
        else -> FixTuning(FixParams.cautious(), false)
    }
}

/** The fields the action never works in. Password fields of every kind, address, number, phone and date fields, fields without a text type, and fields that ask for no suggestions. */
object FixGuard {
    const val FIELD = "field"
    const val PASSWORD = "password"

    /** null: the action may read this field; else why not ("password": nothing at all is recorded, [FIELD]: counted as a refusal) */
    fun refusal(inputType: Int): String? {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                return PASSWORD
            if (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_URI)
                return FIELD
            if (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return FIELD
            return null
        }
        if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return PASSWORD
        return FIELD     // number, phone, date and time, no type at all
    }
}

/** The editor of the real app: the input connection. Reads the whole text when the app gives it (extracted text, surrounding text, or both sides of the cursor of a short field). */
class IcEditor(private val ic: InputConnection, private val schedule: (Long, () -> Unit) -> Unit = defaultSchedule) : FieldEditor {
    companion object {
        const val FLASH_STEP_MS = 350L
        const val FLASH_STEPS = 8
        val defaultSchedule: (Long, () -> Unit) -> Unit = { ms, r -> val h = Handler(Looper.getMainLooper()); if (ms <= 0) r() else h.postDelayed(r, ms) }
    }

    override fun read(): FieldSnapshot? {
        try {
            val req = ExtractedTextRequest().apply { hintMaxChars = 200_000; hintMaxLines = 100_000; flags = 0; token = 1 }
            val et = ic.getExtractedText(req, 0)
            val t = et?.text
            if (et != null && t != null && et.startOffset == 0 && et.partialStartOffset < 0 && et.selectionStart >= 0 && et.selectionEnd >= 0 && t.length <= 200_000)
                return FieldSnapshot(t.toString(), minOf(et.selectionStart, et.selectionEnd).coerceAtMost(t.length), maxOf(et.selectionStart, et.selectionEnd).coerceAtMost(t.length))
        } catch (_: Throwable) {}
        try {
            val n = FixField.MAX_CHARS + 1
            if (Build.VERSION.SDK_INT >= 31) {
                val st = ic.getSurroundingText(n, n, 0) ?: return null
                val t = st.text.toString()
                if (st.offset != 0 || st.selectionStart > FixField.MAX_CHARS || t.length - st.selectionEnd > FixField.MAX_CHARS) return null
                return FieldSnapshot(t, st.selectionStart, st.selectionEnd)
            }
            val before = ic.getTextBeforeCursor(n, 0) ?: return null
            val after = ic.getTextAfterCursor(n, 0) ?: return null
            val selected = ic.getSelectedText(0)?.toString() ?: ""
            if (before.length > FixField.MAX_CHARS || after.length > FixField.MAX_CHARS) return null
            return FieldSnapshot(before.toString() + selected + after.toString(), before.length, before.length + selected.length)
        } catch (_: Throwable) { return null }
    }

    override fun finishComposing() { try { ic.finishComposingText() } catch (_: Throwable) {} }
    override fun beginBatch() { try { ic.beginBatchEdit() } catch (_: Throwable) {} }
    override fun endBatch() { try { ic.endBatchEdit() } catch (_: Throwable) {} }
    override fun replace(start: Int, end: Int, text: String): Boolean = try { ic.setSelection(start, end) && ic.commitText(text, 1) } catch (_: Throwable) { false }

    private var announced = 0
    /**
     * The flash of a correction: the same call the keyboard makes for an ordinary autocorrection (InputLogic: CorrectionInfo at the start of the corrected word), which makes a
     * text field draw a highlight behind the word that fades out. A text view has ONE such highlight at a time, so the flashes of several fixes are staggered by [FLASH_STEP_MS]
     * (the first at once, at most [FLASH_STEPS] steps) and each fix is seen in turn, in the order of the text.
     */
    override fun correction(offset: Int, oldText: String, newText: String) {
        val delay = FLASH_STEP_MS * minOf(announced++, FLASH_STEPS)
        schedule(delay) { try { ic.commitCorrection(CorrectionInfo(offset, oldText, newText)) } catch (_: Throwable) {} }
    }
    override fun select(start: Int, end: Int): Boolean = try { ic.setSelection(start, end) } catch (_: Throwable) { false }
}

/**
 * "Fix this message" (docs/engine-decoder.md): the toolbar key (ToolbarKey.FIX_MESSAGE, off until the user switches it on in the toolbar settings).
 * First tap: reads the text field, finds the corrections with the whole message as context and APPLIES THEM AT ONCE (no preview), with the verify-and-restore of [FixField.apply];
 * each corrected word FLASHES (InputConnection.commitCorrection, the call of the ordinary autocorrection: a text view draws a highlight behind the word that fades out; no underline is left
 * behind), and a one-line summary above the suggestion strip names the fixes for a while, for the apps that show no flash.
 * Second tap, or a tap on the summary: the review of the applied changes; tapping a chip undoes that one change, "Undo all" all of them. The review stays available until the
 * text is changed in a way that makes the positions unsafe: before every undo the field is read again and every change to undo must still hold its text where it was put,
 * else nothing is written and a message says so. The state is memory only: it goes with a field change, with the last undo, or when the check fails; nothing is stored or logged,
 * only the counters of [FixCounters] are kept.
 */
object FixMessage {
    const val SUMMARY_MS = 10_000L
    private const val ANSWER_MS = 20_000L

    private var appContext: Context? = null
    private var icSource: () -> InputConnection? = { null }
    private var infoSource: () -> EditorInfo? = { null }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var hideScheduled = false
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "fixmsg").apply { isDaemon = true } }
    private var stripRef: WeakReference<View>? = null

    enum class State { IDLE, WORKING, APPLIED }
    @Volatile var state = State.IDLE
        private set
    private var generation = 0

    // memory only
    private var snapshot: FieldSnapshot? = null
    private var regionStart = 0
    private var startedAt = 0L
    /** the model of this run is not one the setting was measured for (its summary says so) */
    @Volatile private var untuned = false
    private var applied: List<AppliedChange> = emptyList()
    /** the kind of each applied change by id ([FixKinds]), kept for the counters of the undone ones: numbers only, no text */
    private var kinds: Map<Int, String> = emptyMap()
    private var reverted = HashSet<Int>()
    private val hideSummary = Runnable { hideScheduled = false; panel()?.takeIf { it.mode == FixMessagePanel.Mode.SUMMARY }?.let { FixPanelUi.hide(it) } }

    @JvmStatic fun init(context: Context, ic: () -> InputConnection?, info: () -> EditorInfo?) { appContext = context.applicationContext; icSource = ic; infoSource = info }

    private fun panel(): FixMessagePanel? = stripRef?.get()?.let { FixPanelUi.panelOf(it) }

    private fun forget() {
        if (hideScheduled) { hideScheduled = false; main.removeCallbacks(hideSummary) }
        generation++
        state = State.IDLE
        snapshot = null; applied = emptyList(); kinds = emptyMap(); reverted = HashSet()
    }

    /** a new field, a hidden keyboard: everything goes, panel included (main thread) */
    @JvmStatic fun fieldChanged() { forget(); stripRef?.get()?.let { FixPanelUi.remove(it) } }

    /** the toolbar key was tapped (main thread) */
    @JvmStatic fun onKey(strip: View) {
        stripRef = WeakReference(strip)
        val p = FixPanelUi.panelOf(strip)
        if (p != null) {                                                      // a panel is open: this tap closes it (the review of the applied changes stays available)
            if (state == State.WORKING) { cancel(); forget() }
            FixPanelUi.hide(p)
            return
        }
        if (state == State.APPLIED) { openReview(); return }
        forget()
        FixCounters.count("fixmsg.pressed")
        val panel = FixPanelUi.show(strip)
        val why = refusal()
        if (why != null) { panel.showMessage(why) { close() }; return }
        val ic = icSource()
        val ed = if (ic == null) null else IcEditor(ic)
        val snap = ed?.read()
        if (ed == null || snap == null) { FixCounters.count("fixmsg.refused.unreadable"); panel.showMessage(text(R_UNREADABLE)) { close() }; return }
        val reg = FixField.region(snap.text, snap.selStart, snap.selEnd)
        if (reg == null) {
            if (snap.text.isBlank()) { panel.showMessage(text(R_EMPTY)) { close() } }
            else { FixCounters.count("fixmsg.refused.too_long"); panel.showMessage(text(R_TOO_LONG)) { close() } }
            return
        }
        snapshot = snap; regionStart = reg[0]; startedAt = System.nanoTime() / 1_000_000L
        state = State.WORKING
        val gen = ++generation
        panel.showWorking { cancel(); forget(); close() }
        val text = snap.text.substring(reg[0], reg[1])
        val cut = FixField.cutEdges(snap.text, reg[0], reg[1])
        val ctx = appContext
        val sentenceStart = FixWords.startsSentenceAfter(snap.text.substring(0, reg[0])); val apos = FixWords.apostropheOf(snap.text)     // the text before a selection decides the sentence start; the whole field the apostrophe
        executor.execute { try { run(gen, ctx, text, cut[0], cut[1], sentenceStart, apos) } catch (_: Throwable) { main.post { if (gen == generation) fail(text(R_NO_ANSWER), "fixmsg.refused.no_answer") } } }
    }

    private fun refusal(): String? {
        val info = infoSource()
        val g = if (info == null) FixGuard.FIELD else FixGuard.refusal(info.inputType)
        val pw = try { Settings.getValues().mInputAttributes.mIsPasswordField } catch (_: Throwable) { false }
        if (g == FixGuard.PASSWORD || pw) return text(R_FIELD)     // not even a counter
        if (g != null) { FixCounters.count("fixmsg.refused.field"); return text(R_FIELD) }
        return null
    }

    private fun cancel() { FixCounters.count("fixmsg.canceled"); generation++ }
    private fun close() { panel()?.let { FixPanelUi.hide(it) } }

    private fun fail(message: String, counter: String) {
        FixCounters.count(counter)
        if (state == State.WORKING) state = State.IDLE
        snapshot = null
        panel()?.showMessage(message) { close() }
    }

    // ---- the run (background thread)
    private fun run(gen: Int, ctx: Context?, text: String, cutStart: Boolean, cutEnd: Boolean, startsSentence: Boolean, apostrophe: Char) {
        if (ctx == null) return
        val inst = LlmRuntime.get(ctx, ctx.prefs())
        val installed = if (LlmRuntime.modelInstalled(ctx)) inst.store.installed() else null
        if (installed == null) { main.post { if (gen == generation) fail(text(R_NO_MODEL), "fixmsg.refused.no_model") }; return }
        val tuning = FixTunings.of(installed.profile)
        untuned = !tuning.tuned
        val lex = DecoderShadow.lexiconNow()
        if (lex == null) { main.post { if (gen == generation) fail(text(R_NOT_READY), "fixmsg.refused.not_ready") }; return }
        val scorer = WindowScorer { left, strings -> score(inst.engine, left, strings, gen) }
        val r = MessageFixer.propose(text, lex, scorer, { w -> isProtected(w) }, tuning.params, { gen != generation }, { t, o -> isBlocked(t, o) }, cutStart, cutEnd, startsSentence, apostrophe)
        if (r.cancelled || gen != generation) return
        main.post { if (gen == generation) applyAll(r.proposals, r.stats.words, r.stats.scored, r.stats.unanswered) }
    }

    /** the user's blocked pairs of the review screen (never turn typed into proposed) */
    internal fun isBlocked(typed: String, proposed: String): Boolean = dev.vibeboard.typing.LearnedCorrections.isBlockedQuiet(typed, proposed)

    private fun isProtected(word: String): Boolean = try {
        dev.vibeboard.typing.LearnedCorrections.isProtected(word) || (dev.vibeboard.personal.VbPersonal.modelForUse()?.userF(word) ?: -1) >= 0
    } catch (_: Throwable) { false }

    private fun score(engine: LlmEngine, left: String, strings: List<String>, gen: Int): DoubleArray? {
        repeat(3) {
            if (gen != generation) return null
            val latch = CountDownLatch(1)
            var result: DoubleArray? = null
            var again = false
            engine.score(ScoreRequest(left, strings), Purpose.SHADOW) { o ->
                when (o) {
                    is LlmOutcome.Done -> result = DoubleArray(strings.size) { i -> o.value.score.words.getOrNull(i)?.logProb?.toDouble() ?: Double.NEGATIVE_INFINITY }
                    is LlmOutcome.Superseded -> again = true
                    else -> {}
                }
                latch.countDown()
            }
            if (!latch.await(ANSWER_MS, TimeUnit.MILLISECONDS)) return null
            if (result != null) return result
            if (!again) return null
        }
        return null
    }

    // ---- main thread: apply at once, the summary, the review, the undo
    private fun applyAll(list: List<Proposal>, words: Int, scored: Int, unanswered: Int) {
        val ms = System.nanoTime() / 1_000_000L - startedAt
        FixCounters.count("fixmsg.words", words.toLong())
        FixCounters.count(FixCounters.msBucket(ms))
        if (scored > 0 && unanswered == scored) { fail(text(R_NO_ANSWER), "fixmsg.refused.no_answer"); return }
        FixCounters.count("fixmsg.proposed", list.size.toLong())
        for (g in Proposal.GROUP_NAMES.indices) FixCounters.count("fixmsg.proposed." + Proposal.GROUP_NAMES[g], list.count { it.group == g }.toLong())
        if (untuned) FixCounters.count("fixmsg.untuned")
        if (list.isEmpty()) { FixCounters.count("fixmsg.none"); state = State.IDLE; snapshot = null; panel()?.showMessage(text(R_NONE) + (if (untuned) "\n" + text(R_NOT_TUNED) else "")) { close() }; return }
        val snap = snapshot ?: return
        val abs = list.map { it.shifted(regionStart) }
        val ic = icSource()
        if (ic == null) { fail(text(R_UNREADABLE), "fixmsg.refused.unreadable"); return }
        val ed = IcEditor(ic)
        when (FixField.apply(ed, snap, FixField.replacements(abs))) {
            FixField.Outcome.APPLIED -> {
                FixCounters.count("fixmsg.applied", abs.size.toLong())
                applied = FixField.appliedList(snap.text, abs); reverted = HashSet(); snapshot = null
                kinds = applied.associate { it.id to kindOf(snap.text, it) }
                for (k in kinds.values) FixCounters.countKind("fixmsg.applied.", k)
                state = State.APPLIED
                val shown = applied.take(3).joinToString(", ") { it.proposed } + if (applied.size > 3) ", …" else ""
                panel()?.showSummary((appContext?.resources?.getQuantityString(R.plurals.vb_fixmsg_summary, applied.size, applied.size, shown) ?: shown) + (if (untuned) "\n" + text(R_NOT_TUNED) else "")) { openReview() }
                hideScheduled = true; main.removeCallbacks(hideSummary); main.postDelayed(hideSummary, SUMMARY_MS)
            }
            FixField.Outcome.CHANGED_BEFORE -> fail(text(R_CHANGED), "fixmsg.stale")
            FixField.Outcome.UNREADABLE -> fail(text(R_UNREADABLE), "fixmsg.refused.unreadable")
            FixField.Outcome.VERIFY_FAILED_RESTORED -> fail(text(R_VERIFY_RESTORED), "fixmsg.verify_failed")
            else -> { FixCounters.count("fixmsg.restore_failed"); fail(text(R_VERIFY_NOT_RESTORED), "fixmsg.verify_failed") }
        }
    }

    /** the kind of one applied change for the counters: a word the person taught (in the personal store) or a name (a capital letter inside the message, not after a sentence end) counts as such */
    private fun kindOf(text: String, c: AppliedChange): String = FixKinds.kindOf(c.group, c.typed, c.proposed) { w ->
        val name = w.isNotEmpty() && w[0].isUpperCase() && text.substring(0, c.origStart).trimEnd().let { it.isNotEmpty() && it.last() !in ".!?\n" }
        name || (try { (dev.vibeboard.personal.VbPersonal.modelForUse()?.userF(w.lowercase()) ?: -1) >= 0 } catch (_: Throwable) { false })
    }

    /** the review of the applied changes: one chip each, a tap undoes that change (main thread) */
    private fun openReview() {
        val ctx = appContext ?: return
        val strip = stripRef?.get() ?: return
        if (hideScheduled) { hideScheduled = false; main.removeCallbacks(hideSummary) }
        FixCounters.count("fixmsg.reviewed")
        val panel = FixPanelUi.show(strip)
        val ic = icSource()
        val now = if (ic == null) null else IcEditor(ic).read()
        if (now == null) { forget(); panel.showMessage(text(R_UNREADABLE)) { close() }; return }
        val ok = FixField.matching(now, applied, reverted)
        if (ok.isEmpty()) { forget(); panel.showMessage(text(R_REVIEW_GONE)) { close() }; return }
        val rows = applied.filter { it.id !in reverted }.map { c ->
            val s = FixField.currentStart(applied, c, reverted)
            val valid = c.id in ok
            FixMessagePanel.Row(c.id, c.typed, c.proposed, valid,
                if (valid) MessageFixer.snippetBefore(now.text, s, 24) else "", if (valid) MessageFixer.snippetAfter(now.text, s + c.proposed.length, 24) else "")
        }
        panel.showReview(rows, { id -> undo(setOf(id)) }, { undo(null) }, { close() })
    }

    /** [which]: the ids to put back; null: Undo all (every change that still holds its text; a struck-through one stays) */
    private fun undo(which0: Set<Int>?) {
        val ic = icSource() ?: return
        val list = applied
        val (out, which) = if (which0 == null) FixField.undoAll(IcEditor(ic), list, reverted) else Pair(FixField.undo(IcEditor(ic), list, which0, reverted), which0)
        when (out) {
            FixField.Outcome.APPLIED -> {
                FixCounters.count("fixmsg.undone", which.size.toLong())
                for (id in which) FixCounters.countKind("fixmsg.undone.", kinds[id] ?: FixKinds.OTHER)
                reverted.addAll(which)
                if (reverted.size >= list.size) { forget(); close() } else openReview()
            }
            FixField.Outcome.CHANGED_BEFORE -> { FixCounters.count("fixmsg.stale"); panel()?.showMessage(text(R_UNDO_FAILED)) { close() } }
            FixField.Outcome.UNREADABLE -> { FixCounters.count("fixmsg.refused.unreadable"); panel()?.showMessage(text(R_UNREADABLE)) { close() } }
            FixField.Outcome.VERIFY_FAILED_RESTORED -> { FixCounters.count("fixmsg.verify_failed"); panel()?.showMessage(text(R_VERIFY_RESTORED)) { close() } }
            else -> { FixCounters.count("fixmsg.restore_failed"); FixCounters.count("fixmsg.verify_failed"); panel()?.showMessage(text(R_VERIFY_NOT_RESTORED)) { close() } }
        }
    }

    // ---- texts
    private val R_UNREADABLE = R.string.vb_fixmsg_unreadable
    private val R_EMPTY = R.string.vb_fixmsg_empty
    private val R_TOO_LONG = R.string.vb_fixmsg_too_long
    private val R_FIELD = R.string.vb_fixmsg_field
    private val R_NO_MODEL = R.string.vb_fixmsg_no_model
    private val R_NOT_TUNED = R.string.vb_fixmsg_not_tuned
    private val R_NOT_READY = R.string.vb_fixmsg_not_ready
    private val R_NO_ANSWER = R.string.vb_fixmsg_no_answer
    private val R_NONE = R.string.vb_fixmsg_none
    private val R_CHANGED = R.string.vb_fixmsg_changed
    private val R_VERIFY_RESTORED = R.string.vb_fixmsg_verify_restored
    private val R_VERIFY_NOT_RESTORED = R.string.vb_fixmsg_verify_not_restored
    private val R_UNDO_FAILED = R.string.vb_fixmsg_undo_failed
    private val R_REVIEW_GONE = R.string.vb_fixmsg_review_gone

    private fun text(id: Int): String = appContext?.getString(id) ?: ""
}
