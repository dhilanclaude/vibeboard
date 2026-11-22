// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.Test

/** What keyboards (and key tables) does one typing session in one field go through? */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class GeometrySessionTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    private val log = ArrayList<String>()
    private val tables = HashMap<String, Map<Int, List<Float>>>()

    private fun note(what: String) {
        val kb = ks.keyboard ?: run { log.add("$what: no keyboard"); return }
        val g = VbTouch.geometryFor(kb)
        if (g == null) { log.add("$what: ${kb.mId.element} (no geometry)"); return }
        val sig = g.profile.signature
        val table = g.keyTable().associate { it.code to listOf(it.cx, it.cy, it.width, it.height) }
        val first = tables.putIfAbsent(sig, table) == null
        log.add("$what: ${kb.mId.element} mode=${kb.mId.mode} ${kb.mOccupiedWidth}x${kb.mOccupiedHeight} sig=$sig keys=${table.size}${if (first) " NEW" else ""}")
    }

    @Test fun oneFieldFromStartToTypedText() {
        VbTouch.onKeyboardSet(android.view.View(latinIME))
        ks.onCreateInputView(latinIME, true)
        note("created")
        ks.reloadMainKeyboard(); note("reloaded")
        val ei = EditorInfo().also { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT; it.imeOptions = EditorInfo.IME_ACTION_SEND }
        ShadowInputMethodService.currentInputType = ei.inputType; ShadowInputMethodService.currentImeOptions = ei.imeOptions
        latinIME.mHandler.onStartInput(ei, false); note("after onStartInput")
        latinIME.mHandler.onStartInputView(ei, false); note("after onStartInputView")
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks(); note("after tasks")
        for (c in "Hello world, ok") {
            latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(c.code)); ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        }
        note("after typing")
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.SHIFT, 0, -1, -1, false)); ShadowLooper.runUiThreadTasksIncludingDelayedTasks(); note("after shift")
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.SYMBOL_ALPHA, 0, -1, -1, false)); ShadowLooper.runUiThreadTasksIncludingDelayedTasks(); note("after 123")
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.SYMBOL_ALPHA, 0, -1, -1, false)); ShadowLooper.runUiThreadTasksIncludingDelayedTasks(); note("after abc")
        latinIME.mHandler.onStartInputView(ei, true); ShadowLooper.runUiThreadTasksIncludingDelayedTasks(); note("restarting same field")
        log.forEach { println("SESS $it") }
        val sigs = tables.keys.toList()
        for (i in 1 until sigs.size) {
            val a = tables[sigs[0]]!!; val b = tables[sigs[i]]!!
            val diff = (a.keys + b.keys).filter { a[it] != b[it] }.joinToString { c -> "$c:${a[c]}->${b[c]}" }
            println("SESS table ${sigs[0]} vs ${sigs[i]} differ in: $diff")
        }
    }
}
