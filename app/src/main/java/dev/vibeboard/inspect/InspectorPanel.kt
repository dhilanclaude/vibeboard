// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.inspect

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.method.ScrollingMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import dev.vibeboard.engine.decode.DecisionBreakdown
import dev.vibeboard.engine.decode.DecisionBreakdown.ModelState
import dev.vibeboard.engine.decode.DecisionBreakdown.nats
import dev.vibeboard.inspect.DecisionInspector.EvalRow
import dev.vibeboard.inspect.DecisionInspector.Snap
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.common.ColorType

/**
 * The decision inspector's panel (docs/engine-decoder.md, section "The decision inspector"): above the suggestion strip, scrollable, for the word decided most
 * recently (live for the word being typed). Drawn only while it is open; it holds nothing the [DecisionInspector] does not hold.
 */
class InspectorPanel(context: Context) : LinearLayout(context) {
    private val fg: Int = Settings.getValues().mColors.get(ColorType.KEY_TEXT)
    private val bg: Int = Settings.getValues().mColors.get(ColorType.STRIP_BACKGROUND) or -0x1000000
    private var index = -1          // -1: follow the newest decision
    private val title = text(13f, bold = true)
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val modeBar = text(13f, bold = true)
    private val evalBtn: TextView
    private var refreshPosted = false
    /** 0: the Decision page (the typed word's scoring), 1: the Suggestions page (the strip at the cursor, [SuggestInspector]) */
    private var page = 0
    private val tabDecision: TextView
    private val tabSuggest: TextView
    private val prevBtn: TextView
    private val nextBtn: TextView

    init {
        orientation = VERTICAL
        setBackgroundColor(bg)
        tag = TAG
        val h = (resources.displayMetrics.heightPixels * 0.42f).toInt().coerceAtMost(dp(380))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, h)
        // top bar: previous, which word, next, evaluate, close
        val bar = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        prevBtn = button("◀ prev") { step(-1) }
        bar.addView(prevBtn)
        title.layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        title.gravity = Gravity.CENTER
        bar.addView(title)
        nextBtn = button("next ▶") { step(+1) }
        bar.addView(nextBtn)
        evalBtn = button("evaluate a word") { DecisionInspector.setEvaluating(!DecisionInspector.evalActive); refresh() }
        bar.addView(evalBtn)
        bar.addView(button("✕") { InspectorUi.hide(this) })
        addView(bar)
        // the two pages: the typed word's decision, the suggestions of the strip at the cursor
        val tabs = LinearLayout(context).apply { orientation = HORIZONTAL }
        tabDecision = button("Decision") { page = 0; refresh() }.apply { layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f) }
        tabSuggest = button("Suggestions") { page = 1; DecisionInspector.setEvaluating(false); refresh() }.apply { layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f) }
        tabs.addView(tabDecision); tabs.addView(tabSuggest)
        addView(tabs)
        modeBar.setBackgroundColor(Color.parseColor("#E65100")); modeBar.setTextColor(Color.WHITE); modeBar.visibility = GONE
        modeBar.setPadding(dp(8), dp(4), dp(8), dp(4))
        addView(modeBar)
        val sv = ScrollView(context)
        sv.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        sv.addView(body)
        addView(sv)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        DecisionInspector.shownTarget = { shown() }
        DecisionInspector.changed = Runnable { if (!refreshPosted) { refreshPosted = true; post { refreshPosted = false; refresh() } } }
        SuggestInspector.changed = DecisionInspector.changed
        refresh()
    }

    override fun onDetachedFromWindow() {
        DecisionInspector.changed = null
        SuggestInspector.changed = null
        DecisionInspector.shownTarget = null
        DecisionInspector.setEvaluating(false)
        super.onDetachedFromWindow()
    }

    /** the decision the panel shows now (the newest unless the user stepped back) */
    fun shown(): Snap? {
        val l = DecisionInspector.snaps()
        if (l.isEmpty()) return null
        return if (index < 0 || index >= l.size - 1) l.last() else l[index]
    }

    private fun step(d: Int) {
        val l = DecisionInspector.snaps()
        if (l.isEmpty()) return
        val cur = if (index < 0 || index >= l.size - 1) l.size - 1 else index
        val n = (cur + d).coerceIn(0, l.size - 1)
        index = if (n >= l.size - 1) -1 else n
        refresh()
    }

    fun refresh() {
        body.removeAllViews()
        tabDecision.setBackgroundColor(if (page == 0) 0x55808080 else 0x22808080); tabSuggest.setBackgroundColor(if (page == 1) 0x55808080 else 0x22808080)
        for (b in listOf(prevBtn, nextBtn, evalBtn)) b.visibility = if (page == 0) VISIBLE else GONE
        if (page == 1) { suggestPage(); return }
        evalBtn.text = if (DecisionInspector.evalActive) "stop evaluating" else "evaluate a word"
        if (!DecisionInspector.available()) {
            title.text = "Decision inspector"
            body.addView(note("Not available here: the keyboard's machinery is off in this field (password, e-mail, address and similar fields, the lock screen, this keyboard's own screens)."))
            modeBar.visibility = GONE
            return
        }
        if (DecisionInspector.evalActive) {
            modeBar.visibility = VISIBLE
            val t = DecisionInspector.evalText()
            modeBar.text = "KEYBOARD TYPES INTO THE INSPECTOR, not into the app.   ${if (t.isEmpty()) "type a word" else t}▂   (space or Enter evaluates)"
        } else modeBar.visibility = GONE
        val snaps = DecisionInspector.snaps()
        val s = shown()
        if (s == null) {
            title.text = "Decision inspector"
            body.addView(note("No word decided yet in this field. Type a word and a space; the numbers of the decision appear here. (Kept in memory only, dropped when the field changes.)"))
            return
        }
        val pos = snaps.indexOf(s) + 1
        title.text = "word $pos of ${snaps.size}: \"${s.typed}\"" + (if (!s.committed) "  (being typed)" else "")
        body.addView(note(DecisionInspector.sentenceOf(s), bold = true))
        body.addView(note(DecisionInspector.keyGammaLine(), small = true))
        val b = DecisionInspector.breakdownOf(s)
        if (b == null) { addMeta(s, null); return }
        body.addView(note(DecisionInspector.weightsLine(s), small = true))
        addMeta(s, b)
        val lit = b.literal
        val best = b.best
        if (lit != null && best != null && !lit.total.isNaN() && !best.total.isNaN()) {
            val d = best.total - lit.total
            val fav = if (d >= 0) best.text else lit.text
            body.addView(note("typed \"${lit.text}\" against best other reading \"${best.text}\": ${DecisionBreakdown.odds(d)} for \"$fav\" (${nats(d, true)} nats for \"${best.text}\")", small = true))
        }
        val ev = synchronized(s.evals) { s.evals.toList() }
        for (e in ev) body.addView(evalNotes(s, b, e))   // the evaluated words first: they are what the user just asked for
        if (ev.isEmpty() && DecisionInspector.evalActive) body.addView(note("Type a word on the keyboard; it is scored against the same taps and context as this decision.", small = true))
        body.addView(table(s, b))
        val j = DecisionInspector.joinOf(s)
        if (j != null && j.text != null) body.addView(note("Stray-space join with the word before: \"${j.text}\" (${when (j.kind) { 'x' -> "the Space tap was not meant"; 'l' -> "the Space tap was a letter"; 's' -> "split"; else -> "with other corrections" }}) scored ${nats(j.score)} against ${nats(j.pairScore)} as two words, lead ${nats(j.lead)}; it joins above a lead of ${nats(dev.vibeboard.shadow.LiveDecoder.JOIN_MARGIN)}.", small = true))
    }

    /**
     * The Suggestions page: the pictures of the strip since the last key (stage, ms after the key, the words by slot), what each stage of the model's
     * pipeline did with its answer, then the candidates: the words on the strip first, then the best others, each with the numbers of the sources that
     * proposed it, the combined score and rank of the stage that decided, and why a better-ranked word is not shown. Live data of the current position only.
     */
    private fun suggestPage() {
        title.text = "Suggestions at the cursor"
        modeBar.visibility = GONE
        if (!DecisionInspector.available()) {
            body.addView(note("Not available here: the keyboard's machinery is off in this field (password, e-mail, address and similar fields, the lock screen, this keyboard's own screens)."))
            return
        }
        val pics = SuggestInspector.pictures()
        if (pics.isEmpty()) {
            body.addView(note("No strip since the last key. Type a word and a space: every picture the strip shows for the next word appears here, with the candidates behind it. (Kept in memory only, replaced at the next key.)"))
            return
        }
        body.addView(note("Strip pictures since the last key", bold = true))
        for (p in pics) body.addView(note(SuggestInspector.pictureLine(p), small = true).apply { typeface = Typeface.MONOSPACE })
        val preds = pics.filter { it.stage != "typing" }
        if (preds.size > 1 && preds.first().words.map { it?.lowercase() } != preds.last().words.map { it?.lowercase() })
            body.addView(note("The strip was redrawn: the ${preds.last().stage} picture at ${preds.last().ms} ms replaced the ${preds.first().stage} picture at ${preds.first().ms} ms.", small = true))
        for (s in SuggestInspector.stages()) body.addView(note(SuggestInspector.stageLine(s), small = true))
        val rows = SuggestInspector.rows()
        if (rows.isEmpty()) return
        body.addView(note("Candidates (score: the combined score of the stage that decided, higher is better; with your words' share it is ln P of the mixture)", bold = true))
        for (r in rows) {
            val where = if (r.slot >= 0) "shown ${SuggestInspector.slotName(r.slot)}" else "not shown"
            body.addView(note("${if (r.rank > 0) "#${r.rank}" else "·"}  ${r.word}   [$where]   score ${SuggestInspector.scoreText(r.score)}", bold = r.slot >= 0))
            val src = if (r.sources.isEmpty()) "no numbers held for this word" else r.sources.joinToString("  ·  ")
            body.addView(note(src + (r.why?.let { "\nwhy not shown: $it" } ?: ""), small = true).apply { setPadding(dp(20), 0, dp(8), dp(4)) })
        }
    }

    private fun addMeta(s: Snap, b: DecisionBreakdown.Breakdown?) {
        val who = if (s.corrector == DecisionInspector.DECODER) "the word decoder decided this word" else "HeliBoard's own corrector acted on this word (the decoder only looked)"
        val model = when {
            b == null -> ""
            else -> {
                val t = s.ticket
                when {
                    b.rule.mixture -> "; model's answer was in time" + (if (t != null && t.modelMs > 0) " (${Math.round(t.modelMs)} ms)" else "")
                    t != null && t.lm != null -> "; model's answer was late" + lateText(t)
                    t != null && !t.finished -> "; model asked, no answer yet"
                    !s.modelReady && s.whyNow() != dev.vibeboard.glue.ModelWhy.READY -> "; " + dev.vibeboard.glue.ModelWhy.text(s.whyNow())
                    else -> "; model not asked about this word"
                }
            }
        }
        body.addView(note("$who; rule version ${s.ruleVersion}$model.", small = true))
        bkspNote(s)?.let { body.addView(note(it, small = true)) }
    }

    /** the readings with a Backspace tap as the missed letter (docs section "A Backspace tap read as a missed letter"): what they did, one line; null when none qualified */
    private fun bkspNote(s: Snap): String? {
        val b = s.r?.bksp ?: return null
        val live = s.params?.bkspLive == true
        val best = b.best?.text
        return "Backspace taps inside the word that may be a missed letter: ${b.considered} (${b.inReach} within reach); " + (if (best == null) "no reading found" else
            "best reading \"$best\", ${nats(b.lead, true)} against the typed string; " + (if (b.wins) (if (live) "it won" else "it would win (shadow: setting off)") else if (live) "it did not win" else "it would not win (shadow: setting off)"))
    }

    /** ln(p / (1 - p)) of the missed-letter prior, divided by alpha as it enters the touch term, times alpha as the table shows it: ln(p / (1 - p)) */
    private val BKSP_PRIOR = Math.log(dev.vibeboard.shadow.LiveDecoder.P_BKSP_LETTER / (1 - dev.vibeboard.shadow.LiveDecoder.P_BKSP_LETTER))

    private fun lateText(t: dev.vibeboard.shadow.CascadeLive.Ticket): String {
        val c = t.committedAt; val a = t.answeredAt
        return if (c != 0L && a != 0L) ", ${Math.round((a - c) / 1e6)} ms after the word ended" else ""
    }

    private fun table(s: Snap, b: DecisionBreakdown.Breakdown): View {
        val ru = b.rule
        val t = TableLayout(context)
        t.setPadding(dp(4), dp(4), dp(4), dp(4))
        val hdr = listOf("reading", "touch" + (if (ru.mixture) "" else "\n×" + wt(ru.touchW)), (if (s.ngram) "n-gram" else "unigram") + "\nraw", "\n×" + wt(ru.ngramW), "model\nraw", "\n×" + wt(ru.modelW),
            "own words\nraw", "\n×" + wt(ru.userW), "needs", "total", "lead")
        t.addView(row(hdr.map { cell(it, bold = true, align = Gravity.CENTER) }))
        for (r in b.shown()) {
            val isBest = b.replace && r.text == b.best?.text && !r.isLiteral
            val label = when {
                r.isLiteral -> "typed  ${r.text}"
                isBest -> "→ ${r.text}"
                else -> r.text
            } + (if (r.words > 1) when { r.bounds.isEmpty() -> ""; else -> "  (" + r.bounds.map { if (it == 't') "tap = space" else "space omitted" }.joinToString(", ") + ")" } else "") +
                (if (r.bksp) "  (a Backspace tap read as the missed letter: prior ${nats(BKSP_PRIOR)} in the touch term)" else "") +
                (if (r.isLiteral) "" else s.edits[r.text]?.takeIf { it.isNotEmpty() }?.let { "  (" + it.joinToString(", ") { e -> e.describe() } + ")" } ?: "")
            val cells = ArrayList<TextView>()
            cells += cell(label, bold = r.isLiteral || isBest, align = Gravity.START, minDp = 110)
            cells += cell(nats(if (ru.mixture) r.touch else r.touchW))
            cells += cell(nats(r.ngram)); cells += cell(nats(r.ngramW))
            cells += modelCells(r)
            if (r.user == 0.0) { cells += cell("none"); cells += cell("-") } else { cells += cell(nats(r.user)); cells += cell(nats(r.userW)) }
            cells += cell(if (r.isLiteral) "-" else r.needText.ifEmpty { nats(r.need) }, minDp = 70)
            cells += cell(if (r.total.isNaN()) "n/a" else nats(r.total), bold = true)
            cells += cell(if (r.isLiteral) "-" else nats(r.lead, true), bold = true)
            val tr = row(cells)
            if (isBest) tr.setBackgroundColor(0x3300A050) else if (r.isLiteral) tr.setBackgroundColor(0x220080FF)
            t.addView(tr)
            if (r.isLiteral) for (e in synchronized(s.evals) { s.evals.toList() }) t.addView(evalRow(s, b, e))   // the evaluated rows right under the typed one
        }
        val hs = HorizontalScrollView(context)
        hs.addView(t)
        return hs
    }

    private val NOT_IN_PLAY = setOf(ModelState.OFF, ModelState.NOT_LOADED, ModelState.LOADING, ModelState.COLD, ModelState.UNUSABLE)
    /** the model column when the model was not in play: the reason, short */
    private fun noModelWord(s: ModelState): String = when (s) {
        ModelState.OFF -> "model off"
        ModelState.NOT_LOADED -> "model not loaded"
        ModelState.LOADING -> "model loading"
        ModelState.COLD -> "model: context not ready"
        ModelState.UNUSABLE -> "model not usable"
        else -> "no model"
    }

    private fun modelCells(r: DecisionBreakdown.Row): List<TextView> {
        val ms = if (r.modelMs.isNaN() || r.modelMs <= 0) "" else "\n${Math.round(r.modelMs)} ms"
        return when (r.modelState) {
            ModelState.USED -> listOf(cell(nats(r.model) + ms), cell(nats(r.modelWeighted)))
            ModelState.NOT_ASKED -> listOf(cell("not asked"), cell("-"))
            ModelState.LATE -> listOf(cell(if (r.model.isNaN()) "late" else "late\n(${nats(r.model)}$ms)"), cell("not used"))
            ModelState.NO_MODEL -> listOf(cell("no model"), cell("-"))
            ModelState.UNSCORED -> listOf(cell("model could not score"), cell("-"))
            ModelState.PENDING -> listOf(cell("asked, no answer yet"), cell("-"))
            ModelState.OFF, ModelState.NOT_LOADED, ModelState.LOADING, ModelState.COLD, ModelState.UNUSABLE -> listOf(cell(noModelWord(r.modelState)), cell("-"))
        }
    }

    private fun evalRow(s: Snap, b: DecisionBreakdown.Breakdown, e: EvalRow): TableRow {
        val ev = e.eval
        val cells = ArrayList<TextView>()
        cells += cell("▸ ${e.text}", bold = true, align = Gravity.START, minDp = 110)
        if (ev == null) { cells += cell("working..."); while (cells.size < 11) cells += cell("") }
        else {
            val k = e.known
            val touch = k?.touchLogLik ?: ev.touch
            cells += cell(if (touch == null) "no alignment" else nats(touch))
            cells += cell(nats(if (k != null) k.lmBase else ev.lmBase)); cells += cell(nats(b.rule.ngramW * (if (k != null) k.lmBase else ev.lmBase)))
            val m = e.model
            when (e.modelState) {
                ModelState.USED -> { cells += cell(nats(m) + (if (e.modelMs > 0) "\n${Math.round(e.modelMs)} ms" else "")); cells += cell(if (b.rule.mixture) nats(b.rule.modelW * m) else "not used") }
                ModelState.PENDING -> { cells += cell("asking..."); cells += cell("-") }
                ModelState.NO_MODEL -> { cells += cell("no model"); cells += cell("-") }
                ModelState.OFF, ModelState.NOT_LOADED, ModelState.LOADING, ModelState.COLD, ModelState.UNUSABLE -> { cells += cell(noModelWord(e.modelState)); cells += cell("-") }
                else -> { cells += cell("model could not score"); cells += cell("-") }
            }
            val u = if (k != null) k.lmLogProb - k.lmBase else ev.lmLogProb - ev.lmBase
            if (u == 0.0) { cells += cell("none"); cells += cell("-") } else { cells += cell(nats(u)); cells += cell(nats(b.rule.userW * u)) }
            cells += cell("-")
            val total = DecisionInspector.evalTotal(b, e)
            cells += cell(if (total.isNaN()) "n/a" else nats(total), bold = true)
            val lit = b.literal
            cells += cell(if (total.isNaN() || lit == null || lit.total.isNaN()) "n/a" else nats(total - lit.total, true), bold = true)
        }
        val tr = row(cells)
        tr.setBackgroundColor(0x33FF9800)
        return tr
    }

    private fun evalNotes(s: Snap, b: DecisionBreakdown.Breakdown, e: EvalRow): View {
        val ev = e.eval ?: return note("\"${e.text}\": working...", small = true)
        val sb = StringBuilder("\"${e.text}\": ")
        if (e.known != null) sb.append("it was one of the decoder's readings. ")
        if (ev.touch == null) sb.append("touch term: no alignment (${ev.touchWhy}). ")
        else if (e.known == null) sb.append("touch term from aligning the same taps to it (${if (ev.words > 1) "boundaries: " + ev.bounds.map { if (it == 't') "tap read as space" else "space omitted" }.joinToString(", ") + "; " else ""}insertions, omissions and swaps allowed up to the decoder's limit). ")
        if (!ev.inLexicon && e.known == null) sb.append("Not in the dictionary: its language-model score is the unknown-word share. ")
        DecisionInspector.rankText(b, e)?.let { sb.append("$it. ") } ?: run { if (e.modelState == ModelState.PENDING && b.rule.mixture) sb.append("Rank after the model answers. ") }
        e.why?.let { sb.append("Not among the readings: $it. ") }
        if (e.modelState == ModelState.NO_MODEL || e.modelState in NOT_IN_PLAY) sb.append("No model to ask. ")
        if (s.ticket?.context == null && e.modelState != ModelState.NO_MODEL && e.modelState !in NOT_IN_PLAY) sb.append("The model read the previous words only (the text before the word was not read for this decision). ")
        return note(sb.toString().trim(), small = true)
    }

    // ---- small view helpers

    private fun wt(v: Double) = java.lang.String.format(java.util.Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(sp: Float, bold: Boolean = false): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(fg); if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun note(s: String, bold: Boolean = false, small: Boolean = false): TextView = text(if (small) 12f else 13.5f, bold).apply {
        this.text = s; setPadding(dp(8), dp(3), dp(8), dp(3))
    }

    private fun button(label: String, onClick: () -> Unit): TextView = text(12.5f, bold = true).apply {
        text = label; gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8)); setOnClickListener { onClick() }
        setBackgroundColor(0x22808080)
        (layoutParams ?: LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)).let { layoutParams = it }
    }

    private fun cell(s: String, bold: Boolean = false, align: Int = Gravity.END, minDp: Int = 52): TextView = text(11.5f, bold).apply {
        text = s; gravity = align or Gravity.CENTER_VERTICAL; typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
        setPadding(dp(5), dp(3), dp(5), dp(3)); minWidth = dp(minDp)
    }

    private fun row(cells: List<TextView>): TableRow = TableRow(context).apply { for (c in cells) addView(c) }

    companion object { const val TAG = "vb_inspector_panel" }
}

/** Puts the panel above the suggestion strip (the first child of the keyboard frame: the strip and the keys keep their places below it) and takes it away. */
object InspectorUi {
    private fun frameOf(strip: View): ViewGroup? = (strip.parent?.parent as? ViewGroup)

    @JvmStatic fun panelOf(strip: View): InspectorPanel? = frameOf(strip)?.findViewWithTag<View>(InspectorPanel.TAG) as? InspectorPanel

    /** the inspector key was tapped: open the panel, or close it if it is open */
    @JvmStatic fun toggle(strip: View) {
        val frame = frameOf(strip) as? LinearLayout ?: return
        val p = panelOf(strip)
        if (p != null) { hide(p); return }
        frame.addView(InspectorPanel(strip.context), 0)
    }

    @JvmStatic fun hide(p: InspectorPanel) { DecisionInspector.setEvaluating(false); (p.parent as? ViewGroup)?.removeView(p) }

    /** the height of the open panel in [root] (the input view): it is content, so the touchable region and the visible top start above it */
    @JvmStatic fun heightOf(root: View): Int = (root.findViewWithTag<View>(InspectorPanel.TAG))?.let { if (it.isShown) it.height else 0 } ?: 0

    @JvmStatic fun remove(strip: View) { panelOf(strip)?.let { hide(it) } }
}
