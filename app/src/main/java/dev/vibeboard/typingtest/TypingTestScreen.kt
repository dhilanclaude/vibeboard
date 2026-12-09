// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.vibeboard.research.ResearchHook
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/** everything of a typing test session that is on screen (Compose state, so that the screen follows it) and must survive a turn of the phone */
internal class TypingTestState {
    var phase by mutableIntStateOf(0)
    var length by mutableIntStateOf(2)
    var run by mutableStateOf<TypingTestRun?>(null)
    var stored by mutableStateOf(TypingTestStore.Data())
    var result by mutableStateOf<TypingTestRun.Result?>(null)
    var recMarker by mutableStateOf<String?>(null)
    var recNote by mutableStateOf<String?>(null)
    /** the text of the field of phrase number [fieldFor] (kept in memory only while the screen is open, as the field itself is) */
    var fieldText = ""
    var fieldFor = -1
}

/** the one session of the screen that is open; dropped when the screen is left (not when the phone is turned: the activity is made again, the session goes on) */
internal object TypingTestHolder {
    @JvmField var state: TypingTestState? = null

    fun isChangingConfigurations(ctx: Context): Boolean {
        var c: Context? = ctx
        while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c.isChangingConfigurations; c = c.baseContext }
        return false
    }
}

/** the text field of the test: an ordinary field whose input connection reports what the keyboard does to the [TypingTestTracker] (nothing is read from it except at "Next") */
internal class TestEditText(ctx: Context) : EditText(ctx) {
    @JvmField var tracker: TypingTestTracker? = null
    @JvmField var onDone: (() -> Unit)? = null
    /** every change of the text (kept by the screen so that a turn of the phone does not lose what was typed in the phrase) */
    @JvmField var onText: ((String) -> Unit)? = null
    /** the recorded session's text side (research build only; null otherwise): every change of this field and every cursor move, with the text before and after */
    @JvmField var onTextEvent: ((kind: Int, before: String, after: String, selStart: Int, selEnd: Int) -> Unit)? = null
    private var lastText = ""
    private var lastSel = -1 to -1
    private var depth = 0

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        val now = text?.toString().orEmpty()
        if (now != lastText) onTextEvent?.invoke(0, lastText, now, selectionStart, selectionEnd)
        lastText = now; lastSel = selectionStart to selectionEnd
        onText?.invoke(now)
    }

    /** puts back the text of a phrase after the field was made again (nothing is reported to the tracker or the recorder: no handler is set yet) */
    fun restore(t: String) { setText(t); setSelection(t.length); lastText = t; lastSel = t.length to t.length }

    init {
        setRawInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        imeOptions = EditorInfo.IME_ACTION_DONE
        setHorizontallyScrolling(false)
        maxLines = 3
        textSize = 20f
    }

    override fun onEditorAction(actionCode: Int) {
        if (actionCode == EditorInfo.IME_ACTION_DONE) onDone?.invoke() else super.onEditorAction(actionCode)
    }

    /** tells the tracker where the cursor is (at the end of the text, or in earlier text: then in which word) */
    private fun sync() {
        val t = tracker ?: return
        val e = text ?: return
        val pos = selectionEnd.coerceIn(0, e.length)
        var w = 0
        for (i in 0 until pos) if (e[i] == ' ') w++
        t.onCursor(pos, e.length, w)
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        sync()
        val now = text?.toString().orEmpty()
        if (onTextEvent != null && now == lastText && (selStart to selEnd) != lastSel) { lastSel = selStart to selEnd; onTextEvent?.invoke(1, now, now, selStart, selEnd) }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean { sync(); tracker?.onSetComposing(text.toString()); return super.setComposingText(text, newCursorPosition) }
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean { sync(); tracker?.onCommit(text.toString()); return super.commitText(text, newCursorPosition) }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                val gone = if (beforeLength > 1) super.getTextBeforeCursor(beforeLength, 0)?.toString().orEmpty() else ""
                sync(); tracker?.onDelete(beforeLength, gone)
                return super.deleteSurroundingText(beforeLength, afterLength)
            }
            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean { sync(); tracker?.onDelete(beforeLength, ""); return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DEL) { sync(); tracker?.onKeyBackspace() }
                return super.sendKeyEvent(event)
            }
            override fun setComposingRegion(start: Int, end: Int): Boolean { sync(); tracker?.onSetComposingRegion(start, end); return super.setComposingRegion(start, end) }
            override fun setSelection(start: Int, end: Int): Boolean { val r = super.setSelection(start, end); sync(); return r }
            override fun beginBatchEdit(): Boolean { depth++; return super.beginBatchEdit() }
            override fun endBatchEdit(): Boolean { if (depth > 0 && --depth == 0) tracker?.onBatchEnd(); return super.endBatchEdit() }
        }
    }
}

private const val PHRASES_SHORT = 10
private const val PHRASES_LONG = 20
private const val PHRASES_TIMED = 60

private fun f1(tenths: Int) = String.format(Locale.ROOT, "%.1f", tenths / 10.0)
private fun pct(thousandths: Int) = String.format(Locale.ROOT, "%.1f", thousandths / 10.0)
private fun signed(v: Int, scale: Double) = String.format(Locale.ROOT, "%+.1f", v / scale)

@Composable
fun TypingTestScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    // the session lives in [TypingTestHolder], not in this composition: turning the phone recreates the activity, and a session of minutes must go on
    val st = remember { TypingTestHolder.state ?: TypingTestState().also { TypingTestHolder.state = it } }
    var phase by st::phase            // 0 start, 1 typing, 2 result
    var length by st::length          // 0: 10 phrases, 1: 20 phrases, 2: about 5 minutes
    var run by st::run
    var stored by st::stored
    var result by st::result
    var tick by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    var field by remember { mutableStateOf<TestEditText?>(null) }
    LaunchedEffect(phase) {
        if (phase == 0) stored = withContext(Dispatchers.IO) { TypingTestStore.load(ctx) }
        while (phase == 1) { delay(500); tick++ }
    }
    val researchUi = ResearchHook.recorder?.ui      // null in the public build
    var recMarker by st::recMarker   // the marker of the recorded session in progress (research build only)
    var recNote by st::recNote
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            val turning = TypingTestHolder.isChangingConfigurations(ctx)
            if (!turning) TypingTestHolder.state = null   // left the screen: the session is over (nothing is stored for a session that was not finished, as before)
            if (recMarker != null) {   // leaving the screen ends a recorded session too (what was recorded is saved); a turn of the phone ends the recording, the test goes on without it
                recMarker = null
                if (turning) recNote = researchUi?.turnedNote
                Thread { researchUi?.end() }.start()
            }
        }
    }
    // time away from the screen (another app, the notification shade, the screen off) is not typing time: the run is told when the screen is resumed / has window focus
    val lifeOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val hostView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(lifeOwner, hostView) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) st.run?.setResumed(false)
            else if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) st.run?.setResumed(true)
        }
        val focus = android.view.ViewTreeObserver.OnWindowFocusChangeListener { f -> st.run?.setFocused(f) }
        lifeOwner.lifecycle.addObserver(obs)
        hostView.viewTreeObserver.addOnWindowFocusChangeListener(focus)
        onDispose { lifeOwner.lifecycle.removeObserver(obs); hostView.viewTreeObserver.removeOnWindowFocusChangeListener(focus) }
    }
    fun endPhrase(text: String, skipped: Boolean) { if (recMarker != null) researchUi?.phraseEnd(text, skipped) }
    fun finish(r: TypingTestRun) {
        val prev = stored.last()
        val res = r.result(prev)
        result = res; phase = 2
        if (recMarker != null) { recMarker = null; recNote = null; Thread { recNote = researchUi?.end() }.start() }
        val data = stored
        if (res.done > 0) Thread { data.add(res.session, res.rows); TypingTestStore.save(ctx, data) }.start()   // a session of only skips says nothing
    }
    fun advance(r: TypingTestRun) { tick++; if (r.isOver) finish(r) }

    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_tt_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(innerPadding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (phase) {
                    0 -> {
                        Text(stringResource(R.string.vb_tt_intro), style = MaterialTheme.typography.bodyMedium)
                        for ((i, label) in listOf(R.string.vb_tt_len_10, R.string.vb_tt_len_20, R.string.vb_tt_len_time).withIndex()) {
                            Row(Modifier.selectable(selected = length == i, onClick = { length = i }, role = Role.RadioButton), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = length == i, onClick = null)
                                Text(stringResource(label))
                            }
                        }
                        researchUi?.StartPanel()   // the recorded-session option and its files: the research build only
                        Button(onClick = {
                            val n = stored.nextNumber()
                            val meta = TypingTestMeta.of(ctx)
                            recMarker = if (researchUi != null && researchUi.chosen) researchUi.begin(n, TypingTestPhrases.SET_ID) else null
                            recNote = null; st.fieldText = ""
                            val lp = when (length) { 0 -> PHRASES_SHORT; 1 -> PHRASES_LONG; else -> PHRASES_TIMED }
                            run = TypingTestRun(n, lp, if (length == 2) 5 else 0, meta) { System.currentTimeMillis() }.also { it.start() }
                            phase = 1
                        }) { Text(stringResource(R.string.vb_tt_start)) }
                        researchUi?.StartFiles()   // the recorded files (newest few, "show all"), below Start so that it is always in sight: the research build only
                        if (stored.sessions.isNotEmpty()) {
                            Text(stringResource(R.string.vb_tt_recent), style = MaterialTheme.typography.titleSmall)
                            for (s in stored.sessions.takeLast(5).reversed())
                                Text(stringResource(R.string.vb_tt_recent_row, s[0], s[12], f1(s[TypingTestStore.S_WPM]), pct(s[TypingTestStore.S_CER])), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.vb_tt_delete)) }
                        }
                        Text(stringResource(R.string.vb_tt_privacy), style = MaterialTheme.typography.bodySmall)
                    }
                    1 -> {
                        val r = run!!
                        if (tick < 0) Text("")   // read so that the time redraws
                        val left = if (r.limitMinutes > 0) maxOf(0L, r.limitMinutes * 60_000L - r.elapsedMs()) / 1000 else -1L
                        LinearProgressIndicator(progress = { r.progress() }, modifier = Modifier.fillMaxWidth())
                        Text(
                            if (left >= 0) stringResource(R.string.vb_tt_progress_time, r.finished + 1, String.format(Locale.ROOT, "%d:%02d", left / 60, left % 60))
                            else stringResource(R.string.vb_tt_progress, r.finished + 1, r.planned),
                            style = MaterialTheme.typography.bodySmall)
                        Card(Modifier.fillMaxWidth()) { Text(r.target, Modifier.padding(16.dp), style = MaterialTheme.typography.headlineSmall) }
                        androidx.compose.runtime.key(r.finished) {
                            AndroidView(modifier = Modifier.fillMaxWidth(), factory = { c ->
                                TestEditText(c).also { e ->
                                    e.setTextColor(textColor)
                                    if (st.fieldText.isNotEmpty() && st.fieldFor == r.finished) {   // the phone was turned in the middle of this phrase: the text typed so far comes back
                                        e.restore(st.fieldText); r.tracker().onFieldRestarted()
                                    } else st.fieldText = ""
                                    e.onText = { t -> st.fieldText = t; st.fieldFor = r.finished }
                                    e.tracker = r.tracker()
                                    e.privateImeOptions = TypingTestMarker.options()   // the field gets the decoder and key-target machinery, nothing is kept (TypingTestMarker)
                                    e.onDone = { val t = e.text.toString(); endPhrase(t, false); r.next(t); advance(r) }
                                    if (recMarker != null && researchUi != null) {
                                        e.privateImeOptions = TypingTestMarker.options(recMarker)
                                        researchUi.phraseStart(r.finished, r.currentPhraseId, r.target)
                                        e.onTextEvent = { k, b, a, s, t -> researchUi.textEvent(k, b, a, s, t) }
                                    }
                                    field = e
                                    e.post { e.requestFocus(); (c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(e, 0) }
                                }
                            })
                        }
                        Text(stringResource(R.string.vb_tt_hint), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { val t = field?.text?.toString().orEmpty(); endPhrase(t, false); r.next(t); advance(r) }) { Text(stringResource(R.string.vb_tt_next)) }
                            OutlinedButton(onClick = { endPhrase(field?.text?.toString().orEmpty(), true); r.skip(); advance(r) }) { Text(stringResource(R.string.vb_tt_skip)) }
                            TextButton(onClick = { endPhrase(field?.text?.toString().orEmpty(), true); r.end(); finish(r) }) { Text(stringResource(R.string.vb_tt_end)) }
                        }
                    }
                    else -> {
                        val res = result!!
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(stringResource(R.string.vb_tt_result_title, res.session[0]), style = MaterialTheme.typography.titleMedium)
                                if (res.done == 0) Text(stringResource(R.string.vb_tt_result_none))
                                else {
                                    Text(stringResource(R.string.vb_tt_result_wpm, f1(res.wpm10)), style = MaterialTheme.typography.headlineSmall)
                                    Text(stringResource(R.string.vb_tt_result_cer, pct(res.cer1000), res.wordsWrong, res.done, pct(res.commitCer1000), res.commitWordsWrong))
                                    Text(stringResource(R.string.vb_tt_result_hand, res.handFixed, res.fixedViaCursor, res.bksRevert, res.bksTypo, res.bksWord))
                                    Text(stringResource(R.string.vb_tt_result_keys, res.corrections, res.session[TypingTestStore.S_SUMS + 13], res.session[TypingTestStore.S_SUMS + 14], res.backspaces))
                                    val dw = res.wpmChange10; val dc = res.cerChange1000
                                    if (dw != null && dc != null) Text(stringResource(R.string.vb_tt_result_vs, signed(dw, 10.0), signed(dc, 10.0)), style = MaterialTheme.typography.bodySmall)
                                    else Text(stringResource(R.string.vb_tt_result_first), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        recNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Text(stringResource(R.string.vb_tt_privacy), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { phase = 0 }) { Text(stringResource(R.string.vb_tt_again)) }
                            OutlinedButton(onClick = onClickBack) { Text(stringResource(R.string.vb_tt_done)) }
                        }
                    }
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        text = { Text(stringResource(R.string.vb_tt_delete_confirm)) },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false
            Thread { TypingTestStore.erase(ctx) }.start()
            stored = TypingTestStore.Data()
            Toast.makeText(ctx, R.string.vb_tt_deleted, Toast.LENGTH_SHORT).show()
        }) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
    )
}
