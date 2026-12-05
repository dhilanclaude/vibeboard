// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.fixmsg.AppliedChange
import dev.vibeboard.engine.fixmsg.FieldEditor
import dev.vibeboard.engine.fixmsg.FieldSnapshot
import dev.vibeboard.engine.fixmsg.FixField
import dev.vibeboard.engine.fixmsg.FixParams
import dev.vibeboard.engine.fixmsg.MessageFixer
import dev.vibeboard.engine.fixmsg.Proposal
import dev.vibeboard.engine.fixmsg.WindowScorer
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.LlmRuntime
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
 * Nothing about the text is counted: how often the key was pressed, how many words were looked at, how many changes were proposed (by kind), applied, turned off
 * in the preview, undone, and how long a run took (buckets).
 */
object FixCounters {
    val COUNTER_NAMES: List<String> = listOf(
        "fixmsg.pressed", "fixmsg.words", "fixmsg.proposed", "fixmsg.proposed.apostrophe", "fixmsg.proposed.spelling", "fixmsg.proposed.space", "fixmsg.none",
        "fixmsg.applied", "fixmsg.rejected", "fixmsg.undone", "fixmsg.canceled", "fixmsg.stale", "fixmsg.verify_failed", "fixmsg.restore_failed",
        "fixmsg.refused.field", "fixmsg.refused.unreadable", "fixmsg.refused.too_long", "fixmsg.refused.no_model", "fixmsg.refused.wrong_model", "fixmsg.refused.not_ready",
        "fixmsg.refused.no_answer",
        "fixmsg.ms.lt500", "fixmsg.ms.lt1000", "fixmsg.ms.lt3000", "fixmsg.ms.lt10000", "fixmsg.ms.ge10000",
    )

    /** where a count goes (tests replace it) */
    @Volatile @JvmField var sink: (String, Long) -> Unit = { n, by -> try { VbCollect.countOnly(n, by) } catch (_: Throwable) {} }

    fun count(name: String, by: Long = 1) { if (by > 0) try { sink(name, by) } catch (_: Throwable) {} }

    fun msBucket(ms: Long) = when { ms < 500 -> "fixmsg.ms.lt500"; ms < 1000 -> "fixmsg.ms.lt1000"; ms < 3000 -> "fixmsg.ms.lt3000"; ms < 10000 -> "fixmsg.ms.lt10000"; else -> "fixmsg.ms.ge10000" }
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
class IcEditor(private val ic: InputConnection) : FieldEditor {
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
    override fun select(start: Int, end: Int): Boolean = try { ic.setSelection(start, end) } catch (_: Throwable) { false }
}

/**
 * "Fix this message" (docs/engine-decoder.md): the toolbar key (ToolbarKey.FIX_MESSAGE, off until the user switches it on in the toolbar settings) reads the text field, proposes
 * corrections with the whole message as context, and shows them in a panel above the suggestion strip; nothing is changed before Apply. The state is memory only:
 * the text, the proposals and the applied changes live in this object until Cancel, a field change, the end of the Undo time or the next press, and are never stored or logged;
 * only the counters of [FixCounters] are kept.
 */
object FixMessage {
    const val UNDO_MS = 10_000L
    private const val ANSWER_MS = 20_000L

    private var appContext: Context? = null
    private var icSource: () -> InputConnection? = { null }
    private var infoSource: () -> EditorInfo? = { null }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var expireScheduled = false
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "fixmsg").apply { isDaemon = true } }
    private var stripRef: WeakReference<View>? = null

    enum class State { IDLE, WORKING, PREVIEW, APPLIED }
    @Volatile var state = State.IDLE
        private set
    private var generation = 0

    // memory only
    private var snapshot: FieldSnapshot? = null
    private var regionStart = 0
    private var proposals: List<Proposal> = emptyList()
    private var rejected = BooleanArray(0)
    private var startedAt = 0L
    private var applied: List<AppliedChange> = emptyList()
    private var afterSnapshot: FieldSnapshot? = null
    private val expire = Runnable { expireScheduled = false; forget(); panel()?.let { FixPanelUi.hide(it) } }

    @JvmStatic fun init(context: Context, ic: () -> InputConnection?, info: () -> EditorInfo?) { appContext = context.applicationContext; icSource = ic; infoSource = info }

    private fun panel(): FixMessagePanel? = stripRef?.get()?.let { FixPanelUi.panelOf(it) }

    private fun forget() {
        if (expireScheduled) { expireScheduled = false; main.removeCallbacks(expire) }
        generation++
        state = State.IDLE
        snapshot = null; proposals = emptyList(); rejected = BooleanArray(0); applied = emptyList(); afterSnapshot = null
    }

    /** a new field, a hidden keyboard: everything goes, panel included (main thread) */
    @JvmStatic fun fieldChanged() { forget(); stripRef?.get()?.let { FixPanelUi.remove(it) } }

    /** the toolbar key was tapped (main thread) */
    @JvmStatic fun onKey(strip: View) {
        stripRef = WeakReference(strip)
        val p = FixPanelUi.panelOf(strip)
        if (p != null) { if (state == State.WORKING) cancel(); forget(); FixPanelUi.hide(p); return }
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
        panel.showWorking { cancel(); close() }
        val text = snap.text.substring(reg[0], reg[1])
        val ctx = appContext
        executor.execute { try { run(gen, ctx, text) } catch (_: Throwable) { main.post { if (gen == generation) fail(text(R_NO_ANSWER), "fixmsg.refused.no_answer") } } }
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
    private fun close() { forget(); panel()?.let { FixPanelUi.hide(it) } }

    private fun fail(message: String, counter: String) {
        FixCounters.count(counter)
        state = State.IDLE
        panel()?.showMessage(message) { close() }
    }

    // ---- the run (background thread)
    private fun run(gen: Int, ctx: Context?, text: String) {
        if (ctx == null) return
        val inst = LlmRuntime.get(ctx, ctx.prefs())
        val installed = if (LlmRuntime.modelInstalled(ctx)) inst.store.installed() else null
        if (installed == null) { main.post { if (gen == generation) fail(text(R_NO_MODEL), "fixmsg.refused.no_model") }; return }
        if (installed.profile != ModelProfiles.TT38M) { main.post { if (gen == generation) fail(text(R_WRONG_MODEL), "fixmsg.refused.wrong_model") }; return }
        val lex = DecoderShadow.lexiconNow()
        if (lex == null) { main.post { if (gen == generation) fail(text(R_NOT_READY), "fixmsg.refused.not_ready") }; return }
        val scorer = WindowScorer { left, strings -> score(inst.engine, left, strings, gen) }
        val r = MessageFixer.propose(text, lex, scorer, { w -> isProtected(w) }, FixParams(), { gen != generation })
        if (r.cancelled || gen != generation) return
        main.post { if (gen == generation) showPreview(r.proposals, r.stats.words, r.stats.scored, r.stats.unanswered) }
    }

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

    // ---- main thread: preview, apply, undo
    private fun showPreview(list: List<Proposal>, words: Int, scored: Int, unanswered: Int) {
        val ms = System.nanoTime() / 1_000_000L - startedAt
        FixCounters.count("fixmsg.words", words.toLong())
        FixCounters.count(FixCounters.msBucket(ms))
        if (scored > 0 && unanswered == scored) { fail(text(R_NO_ANSWER), "fixmsg.refused.no_answer"); return }
        proposals = list; rejected = BooleanArray(list.size)
        FixCounters.count("fixmsg.proposed", list.size.toLong())
        for (g in Proposal.GROUP_NAMES.indices) FixCounters.count("fixmsg.proposed." + Proposal.GROUP_NAMES[g], list.count { it.group == g }.toLong())
        if (list.isEmpty()) { FixCounters.count("fixmsg.none"); state = State.IDLE; panel()?.showMessage(text(R_NONE)) { close() }; return }
        state = State.PREVIEW
        panel()?.showPreview(list, rejected, { i -> rejected[i] = !rejected[i] }, { apply() }, { cancel(); close() })
    }

    private fun apply() {
        val snap = snapshot ?: return
        val keep = proposals.indices.filter { !rejected[it] }
        val rejectedN = proposals.size - keep.size
        if (keep.isEmpty()) { FixCounters.count("fixmsg.rejected", rejectedN.toLong()); close(); return }
        val abs = keep.map { proposals[it].shifted(regionStart) }
        val ic = icSource()
        if (ic == null) { fail(text(R_UNREADABLE), "fixmsg.refused.unreadable"); return }
        val ed = IcEditor(ic)
        when (FixField.apply(ed, snap, FixField.replacements(abs))) {
            FixField.Outcome.APPLIED -> {
                FixCounters.count("fixmsg.applied", abs.size.toLong()); FixCounters.count("fixmsg.rejected", rejectedN.toLong())
                applied = FixField.appliedList(snap.text, abs)
                afterSnapshot = ed.read()
                state = State.APPLIED
                panel()?.showApplied(abs.size, { undo() }, { close() })
                expireScheduled = true; main.removeCallbacks(expire); main.postDelayed(expire, UNDO_MS)
            }
            FixField.Outcome.CHANGED_BEFORE -> fail(text(R_CHANGED), "fixmsg.stale")
            FixField.Outcome.UNREADABLE -> fail(text(R_UNREADABLE), "fixmsg.refused.unreadable")
            FixField.Outcome.VERIFY_FAILED_RESTORED -> fail(text(R_VERIFY_RESTORED), "fixmsg.verify_failed")
            else -> { FixCounters.count("fixmsg.restore_failed"); fail(text(R_VERIFY_NOT_RESTORED), "fixmsg.verify_failed") }
        }
    }

    private fun undo() {
        val after = afterSnapshot ?: return
        val list = applied
        val ic = icSource() ?: return
        if (expireScheduled) { expireScheduled = false; main.removeCallbacks(expire) }
        val out = FixField.undo(IcEditor(ic), after, list, list.map { it.id }.toSet())
        if (out == FixField.Outcome.APPLIED) { FixCounters.count("fixmsg.undone", list.size.toLong()); close() }
        else { state = State.IDLE; panel()?.showMessage(text(R_UNDO_FAILED)) { close() } }
    }

    // ---- texts
    private val R_UNREADABLE = R.string.vb_fixmsg_unreadable
    private val R_EMPTY = R.string.vb_fixmsg_empty
    private val R_TOO_LONG = R.string.vb_fixmsg_too_long
    private val R_FIELD = R.string.vb_fixmsg_field
    private val R_NO_MODEL = R.string.vb_fixmsg_no_model
    private val R_WRONG_MODEL = R.string.vb_fixmsg_wrong_model
    private val R_NOT_READY = R.string.vb_fixmsg_not_ready
    private val R_NO_ANSWER = R.string.vb_fixmsg_no_answer
    private val R_NONE = R.string.vb_fixmsg_none
    private val R_CHANGED = R.string.vb_fixmsg_changed
    private val R_VERIFY_RESTORED = R.string.vb_fixmsg_verify_restored
    private val R_VERIFY_NOT_RESTORED = R.string.vb_fixmsg_verify_not_restored
    private val R_UNDO_FAILED = R.string.vb_fixmsg_undo_failed

    private fun text(id: Int): String = appContext?.getString(id) ?: ""
}
