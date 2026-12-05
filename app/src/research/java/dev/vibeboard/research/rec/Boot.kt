// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.SettingsBlock
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import dev.vibeboard.research.ResearchHook
import dev.vibeboard.shadow.CascadeLive
import helium314.keyboard.keyboard.KeyboardView
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.utils.prefs
import java.lang.ref.WeakReference
import java.security.SecureRandom

/** the research build only (app/src/research): installs the recorder; called by reflection from [ResearchHook.boot] */
object Boot {
    /** the mark that the APK check looks for: present in the research APK, absent from the public one */
    const val SENTINEL = "VB_RESEARCH_RECORDER_V1"

    @JvmStatic fun boot(context: Context) {
        if (ResearchHook.recorder == null) ResearchHook.recorder = ResearchRecorder(context.applicationContext)
    }

    /** the installed recorder (the test screen of the research build arms it) */
    fun recorder(): ResearchRecorder? = ResearchHook.recorder as? ResearchRecorder
}

/**
 * The recorder. It does nothing until the typing test arms a recorded session ([arm]); then it records only in the field that carries that session's marker
 * ([Scope]): [recording] is true exactly while such a field has the focus. What the keyboard hands over goes into the armed [RecordedSession], in memory.
 */
class ResearchRecorder(private val context: Context) : ResearchHook.Recorder {
    @Volatile private var token: String? = null
    @Volatile override var recording: Boolean = false; private set
    @Volatile var session: RecordedSession? = null; private set
    private var lastView: WeakReference<View>? = null
    private var lastSuggestions: List<String> = emptyList()
    private var lastKeyboardSig = ""

    override val ui: ResearchHook.Ui by lazy { ResearchUi(this, context) }

    override fun toString(): String = Boot.SENTINEL

    private fun now() = SystemClock.uptimeMillis()

    /** a recorded session starts: a fresh random token, which the test field must carry as its marker, and an empty session with its header; returns the token */
    @Synchronized fun arm(number: Int, phraseSet: Int = 0): String {
        val b = ByteArray(9); SecureRandom().nextBytes(b)
        val t = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val s = RecordedSession(number, now())
        s.buildName = BuildConfig.VERSION_NAME; s.buildCode = BuildConfig.VERSION_CODE; s.buildType = BuildConfig.BUILD_TYPE
        val dm = context.resources.displayMetrics
        s.screenW = dm.widthPixels; s.screenH = dm.heightPixels; s.density = dm.density
        s.phraseSet = phraseSet
        try { s.keyTargetMode = KeyPriors.modeFrom(context.prefs()).name } catch (_: Throwable) {}
        try { s.settingsJson = SettingsBlock.renderFor(context.prefs()) } catch (_: Throwable) {}
        session = s; token = t; recording = false; lastKeyboardSig = ""
        return t
    }

    /** the session ends: the token is forgotten and nothing records any more; returns the session (null when none was armed) */
    @Synchronized fun disarm(): RecordedSession? { val s = session; session = null; token = null; recording = false; return s }

    val armed: Boolean get() = token != null

    override fun onStartInput(info: EditorInfo?, callingPackage: String?) {
        val ok = info != null && Scope.allows(info.packageName, context.packageName, info.privateImeOptions, info.inputType, info.imeOptions, token) && session != null
        recording = ok
        if (ok) lastView?.get()?.let { addKeyboard(it) }
    }

    override fun onFinishInput() { recording = false }

    // ---- the touch side (all of it behind `recording`, which the keyboard checks first and these check again)

    override fun onKeyboard(view: View) {
        lastView = WeakReference(view)
        if (recording) addKeyboard(view)
    }

    private fun addKeyboard(view: View) {
        val s = session ?: return
        val kb = (view as? KeyboardView)?.keyboard ?: return
        val keys = ArrayList<DoubleArray>(); val labels = ArrayList<String>()
        for (k in kb.sortedKeys) {
            if (k.isSpacer) continue
            keys.add(doubleArrayOf(k.code.toDouble(), k.x.toDouble(), k.y.toDouble(), k.width.toDouble(), k.height.toDouble()))
            labels.add(k.label ?: "")
        }
        val pad = VbTouch.viewPadding()
        val core = try { TapFieldParams.of(KeyPriors.mode, 0.5)?.core ?: 0.0 } catch (_: Throwable) { 0.0 }
        val sig = "${kb.mId.element.name}|${kb.mOccupiedWidth}|${kb.mOccupiedHeight}|${pad[0]},${pad[1]}|" + keys.joinToString(";") { it.contentToString() }.hashCode()
        if (sig == lastKeyboardSig) return   // the same keyboard again (the view is set again and again): written once
        lastKeyboardSig = sig
        s.sync { s.keyboards.add(RecordedSession.Keyboard(now(), kb.mId.element.name, kb.mOccupiedWidth, kb.mOccupiedHeight, pad[0], pad[1], keys, labels, core)) }
    }

    override fun onMotion(event: MotionEvent) {
        val s = session?.takeIf { recording } ?: return
        val rows = ArrayList<DoubleArray>()
        val actionIndex = event.actionIndex
        val masked = event.actionMasked
        for (h in 0 until event.historySize) for (p in 0 until event.pointerCount)
            rows.add(doubleArrayOf(event.getHistoricalEventTime(h).toDouble(), MotionEvent.ACTION_MOVE.toDouble(), event.getPointerId(p).toDouble(), event.getHistoricalX(p, h).toDouble(), event.getHistoricalY(p, h).toDouble(),
                event.getHistoricalSize(p, h).toDouble(), event.getHistoricalTouchMajor(p, h).toDouble(), event.getHistoricalTouchMinor(p, h).toDouble(), event.getHistoricalOrientation(p, h).toDouble(), event.getHistoricalPressure(p, h).toDouble(), 1.0))
        for (p in 0 until event.pointerCount) {
            val action = if (masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP) { if (p == actionIndex) masked else MotionEvent.ACTION_MOVE } else masked
            rows.add(doubleArrayOf(event.eventTime.toDouble(), action.toDouble(), event.getPointerId(p).toDouble(), event.getX(p).toDouble(), event.getY(p).toDouble(),
                event.getSize(p).toDouble(), event.getTouchMajor(p).toDouble(), event.getTouchMinor(p).toDouble(), event.getOrientation(p).toDouble(), event.getPressure(p).toDouble(), 0.0))
        }
        s.sync { s.touch.addAll(rows) }
    }

    override fun onKeyDecision(field: TapField?, x: Int, y: Int, printedCode: Int, stockCode: Int, decidedCode: Int) {
        val s = session?.takeIf { recording } ?: return
        var note = ""
        val cands = try { if (field == null) { note = "no decision function for this touch"; emptyList() } else field.explain(x.toDouble(), y.toDouble(), VbTouch.mapKey(printedCode), 6).also { if (it.isEmpty()) note = "the printed key is not a candidate" } } catch (t: Throwable) { note = "error " + t.javaClass.simpleName; emptyList() }
        val mode = try { KeyPriors.mode.name } catch (_: Throwable) { "" }
        s.sync { s.keyDecisions.add(RecordedSession.KeyDecision(now(), x, y, printedCode, stockCode, decidedCode, mode, cands, note)) }
    }

    override fun onWordDecision(typed: String, result: DecodeResult, status: Int, output: String?, ticket: CascadeLive.Ticket?) {
        val s = session?.takeIf { recording } ?: return
        val ranked = result.ranked.take(6).map { RecordedSession.Ranked(it.text, it.score, it.touchLogLik, it.lmLogProb, it.isLiteral, it.words) }
        val d = RecordedSession.WordDecision(now(), typed, result.literal, result.output, ranked, status, output,
            ticket?.submitted == true, ticket?.lm != null && ticket.timedOut.not(), ticket?.timedOut == true, (ticket?.waitedMs ?: -1f).toDouble(), ticket?.modelMs ?: 0.0,
            ticket?.strings ?: emptyList(), ticket?.lm?.toList() ?: emptyList())
        s.sync { s.wordDecisions.add(d) }
    }

    override fun onSuggestions(words: SuggestedWords) {
        val s = session?.takeIf { recording } ?: return
        val l = (0 until words.size).map { words.getWord(it) }
        if (l == lastSuggestions) return
        lastSuggestions = l
        s.sync { s.suggestions.add(now() to l) }
    }

    override fun onSuggestionPicked(info: SuggestedWordInfo) {
        val s = session?.takeIf { recording } ?: return
        s.sync { s.picks.add(Triple(now(), info.word, info.kind)) }
    }

    override fun onBackspace(repeat: Boolean, word: Boolean) {
        val s = session?.takeIf { recording } ?: return
        s.sync { s.backspaces.add(doubleArrayOf(now().toDouble(), if (repeat) 1.0 else 0.0, if (word) 1.0 else 0.0)) }
    }

    override fun onRevert(typed: String, committed: String) {
        val s = session?.takeIf { recording } ?: return
        s.sync { s.reverts.add(Triple(now(), typed, committed)) }
    }

    // ---- the text side (the test screen reports it; only while a session is armed)

    fun phraseStart(index: Int, phraseId: Int, target: String) { val s = session ?: return; s.sync { s.phrases.add(RecordedSession.Phrase(index, phraseId, target, now())) } }

    /** every change of the test field: [kind] 0 text changed, 1 selection only; the text before and after, the selection after */
    fun textEvent(kind: Int, before: String, after: String, selStart: Int, selEnd: Int) {
        val s = session ?: return
        s.sync { s.current?.text?.add(RecordedSession.TextEvent(now(), kind, before, after, selStart, selEnd)) }
    }

    fun phraseEnd(finalText: String, skipped: Boolean) { val s = session ?: return; s.sync { s.current?.let { it.tEnd = now(); it.finalText = finalText; it.skipped = skipped } } }
}
