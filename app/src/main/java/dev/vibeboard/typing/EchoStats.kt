// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect

/**
 * How late the text field reports our own writes (timing stages, numbers only, recorded only in collected fields): the time from a write to the editor to the
 * selection update that reports it (RichInputConnection already matches each update against the writes it made, by the cursor positions: the record is made where
 * a match is found). A busy editor app shows here; the text on screen in the editor is later still.
 *   feel_echo_letter   ms from setComposingText (a letter of the word being typed) to its update
 *   feel_echo_commit   ms from commitText or commitCodePoint or replaceTextAtCursor (a word, a space, a mark) to its update
 *   counter feel.echo.none   writes that moved the cursor and whose exact update did not come within one second (an editor that merges several writes into one update
 *                            or reports none also lands here)
 * Measurement only: the matching and what the keyboard does with an update are unchanged. No allocation.
 */
object EchoStats {
    const val LETTER = 0
    const val COMMIT = 1
    const val OTHER = 2
    const val LETTER_STAGE = "feel_echo_letter"
    const val COMMIT_STAGE = "feel_echo_commit"
    const val NONE = "feel.echo.none"
    @JvmField val ALL_STAGES: Set<String> = setOf(LETTER_STAGE, COMMIT_STAGE)

    /** tests: where records and counters go instead of [Timing] and [VbCollect], and whether a field is collected from */
    @JvmField @Volatile var sink: ((String, Float, Int) -> Unit)? = null
    @JvmField @Volatile var countSink: ((String) -> Unit)? = null
    @JvmField @Volatile var collectingTest: Boolean? = null

    private fun collecting(): Boolean = collectingTest ?: try { VbCollect.collecting() } catch (_: Throwable) { false }

    /** the update that reports a write of [kind] has come [ms] after the write */
    @JvmStatic fun echo(kind: Int, ms: Long) {
        if (kind != LETTER && kind != COMMIT) return
        if (!collecting()) return
        val stage = if (kind == LETTER) LETTER_STAGE else COMMIT_STAGE
        val s = sink
        if (s != null) s(stage, ms.toFloat(), 1) else Timing.recordHist(stage, ms.toFloat(), 1)
    }

    /** a write of [kind] got no update within a second */
    @JvmStatic fun none(kind: Int) {
        if (kind != LETTER && kind != COMMIT) return
        if (!collecting()) return
        val s = countSink
        if (s != null) s(NONE) else try { VbCollect.countOnly(NONE) } catch (_: Throwable) {}
    }

    /** tests */
    @JvmStatic fun resetForTest() { sink = null; countSink = null; collectingTest = null }
}
