// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.view.KeyEvent
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper

/**
 * The editor's input connection with every call timed ([IcStats]: stages ic_*, and the per-event account of round trips). Forwards every call and
 * returns exactly what the editor returns; an exception of the editor passes through (the time is still recorded). No allocation per call.
 * One wrapper is made for each connection the system hands over ([wrap] keeps the last one), so the keyboard's many lookups of the connection cost nothing.
 * [dev.vibeboard.typing.EditorTrace.wrap] puts the debug trace (when on) around it, so the trace sees the same calls.
 */
class TimedInputConnection private constructor(target: InputConnection) : InputConnectionWrapper(target, false) {

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
        val t = System.nanoTime()
        try { return super.getTextBeforeCursor(n, flags) } finally { IcStats.done(IcStats.GET_BEFORE, t, true) }
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? {
        val t = System.nanoTime()
        try { return super.getTextAfterCursor(n, flags) } finally { IcStats.done(IcStats.GET_AFTER, t, true) }
    }

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
        val t = System.nanoTime()
        try { return super.getExtractedText(request, flags) } finally { IcStats.done(IcStats.GET_EXTRACTED, t, true) }
    }

    override fun getSelectedText(flags: Int): CharSequence? {
        val t = System.nanoTime()
        try { return super.getSelectedText(flags) } finally { IcStats.done(IcStats.GET_SELECTED, t, true) }
    }

    /** the editor's own caps mode (the keyboard's RichInputConnection.getCursorCapsMode does not call it: it is answered from the cache, see [IcStats.cachedCaps]) */
    override fun getCursorCapsMode(reqModes: Int): Int {
        val t = System.nanoTime()
        try { return super.getCursorCapsMode(reqModes) } finally { IcStats.done(IcStats.OTHER, t, true) }
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        val t = System.nanoTime()
        try { return super.commitText(text, newCursorPosition) } finally { IcStats.done(IcStats.COMMIT, t, false) }
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        val t = System.nanoTime()
        try { return super.setComposingText(text, newCursorPosition) } finally { IcStats.done(IcStats.COMPOSING, t, false) }
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        val t = System.nanoTime()
        try { return super.setComposingRegion(start, end) } finally { IcStats.done(IcStats.COMPOSING, t, false) }
    }

    override fun finishComposingText(): Boolean {
        val t = System.nanoTime()
        try { return super.finishComposingText() } finally { IcStats.done(IcStats.COMPOSING, t, false) }
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        val t = System.nanoTime()
        try { return super.deleteSurroundingText(beforeLength, afterLength) } finally { IcStats.done(IcStats.DELETE, t, false) }
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        val t = System.nanoTime()
        try { return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) } finally { IcStats.done(IcStats.DELETE, t, false) }
    }

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        val t = System.nanoTime()
        try { return super.sendKeyEvent(event) } finally { IcStats.done(IcStats.KEY, t, false) }
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        val t = System.nanoTime()
        try { return super.setSelection(start, end) } finally { IcStats.done(IcStats.SELECT, t, false) }
    }

    override fun beginBatchEdit(): Boolean {
        val t = System.nanoTime()
        try { return super.beginBatchEdit() } finally { IcStats.done(IcStats.BATCH, t, false) }
    }

    override fun endBatchEdit(): Boolean {
        val t = System.nanoTime()
        try { return super.endBatchEdit() } finally { IcStats.done(IcStats.BATCH, t, false) }
    }

    override fun commitCompletion(text: android.view.inputmethod.CompletionInfo?): Boolean {
        val t = System.nanoTime()
        try { return super.commitCompletion(text) } finally { IcStats.done(IcStats.OTHER, t, false) }
    }

    override fun performEditorAction(editorAction: Int): Boolean {
        val t = System.nanoTime()
        try { return super.performEditorAction(editorAction) } finally { IcStats.done(IcStats.OTHER, t, false) }
    }

    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
        val t = System.nanoTime()
        try { return super.requestCursorUpdates(cursorUpdateMode) } finally { IcStats.done(IcStats.OTHER, t, false) }
    }

    companion object {
        private class Holder(val target: InputConnection, val wrapper: TimedInputConnection)
        @Volatile private var last: Holder? = null

        /** the timed connection for [ic] (null stays null; an already timed one is returned as it is); the same object for the same [ic] */
        @JvmStatic fun wrap(ic: InputConnection?): InputConnection? {
            if (ic == null || ic is TimedInputConnection) return ic
            val h = last
            if (h != null && h.target === ic) return h.wrapper
            val w = TimedInputConnection(ic)
            last = Holder(ic, w)
            return w
        }
    }
}
