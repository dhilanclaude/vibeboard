// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Timing of every call the keyboard makes on the editor's input connection (the round trips to the app that owns the text field), as timing stages
 * (histograms, numbers only, recorded only in collected fields like the other timing stages; see [dev.vibeboard.collect.Timing.recordHist]).
 * The calls are timed by [TimedInputConnection]; this object holds the stage names, the per-event account and the recording.
 *
 * Stages, one record per call (ms = wall time of the call on the calling thread):
 *   ic_get_before, ic_get_after, ic_get_extracted, ic_get_selected  reads of the text around the cursor and of the selection
 *   ic_commit (commitText), ic_composing (setComposingText, setComposingRegion, finishComposingText), ic_delete (deleteSurroundingText),
 *   ic_key (sendKeyEvent), ic_select (setSelection), ic_batch (beginBatchEdit, endBatchEdit), ic_other (everything else, for example the editor's own caps mode)
 *   ic_cached_before, ic_cached_caps  reads the keyboard answered from its own cache (ms = 0, one record per read): they never reach the editor
 * Per separator event (space, marks; [begin] and [end] around InputLogic.handleSeparatorEvent):
 *   space_ic / punct_ic        n = editor round trips made during the event (reads that went to the editor and writes), ms = wall time spent in them
 *   space_ic_reads / punct_ic_reads   n = the read round trips among them, ms = their wall time
 *   space_ic_cached / punct_ic_cached  n = reads served from the keyboard's cache during the event (ms = 0)
 * A record exists for every event, also one with no round trip (n = 0), so the histogram count is the number of events.
 *
 * Overhead per call: two System.nanoTime calls, two atomic adds while an event runs, and one histogram update when a field is collected from; no allocation.
 */
object IcStats {
    const val GET_BEFORE = 0
    const val GET_AFTER = 1
    const val GET_EXTRACTED = 2
    const val GET_SELECTED = 3
    const val COMMIT = 4
    const val COMPOSING = 5
    const val DELETE = 6
    const val KEY = 7
    const val SELECT = 8
    const val BATCH = 9
    const val OTHER = 10

    /** every stage this file records (all of them are on the share allowlist, see ShareAllowlist.STAGES) */
    @JvmField val STAGE_NAMES = arrayOf(
        "ic_get_before", "ic_get_after", "ic_get_extracted", "ic_get_selected", "ic_commit", "ic_composing", "ic_delete", "ic_key", "ic_select", "ic_batch", "ic_other")
    const val CACHED_BEFORE = "ic_cached_before"
    const val CACHED_CAPS = "ic_cached_caps"
    val EVENT_STAGES = listOf("space_ic", "space_ic_reads", "space_ic_cached", "punct_ic", "punct_ic_reads", "punct_ic_cached")
    @JvmField val ALL_STAGES: Set<String> = (STAGE_NAMES.toList() + CACHED_BEFORE + CACHED_CAPS + EVENT_STAGES).toSet()

    /** tests: where records go instead of [Timing] (stage, ms, n), and whether a field is collected from */
    @JvmField @Volatile var sink: ((String, Float, Int) -> Unit)? = null
    @JvmField @Volatile var collectingTest: Boolean? = null

    private fun collecting(): Boolean = collectingTest ?: try { VbCollect.collecting() } catch (_: Throwable) { false }

    private fun emit(stage: String, ms: Float, n: Int) {
        val s = sink
        if (s != null) s(stage, ms, n) else Timing.recordHist(stage, ms, n)
    }

    // ---- the account of the event in progress ([begin] .. [end]); any thread may add to it, for example the suggest thread that the main thread waits for ----
    @Volatile private var inEvent = false
    private val trips = AtomicInteger()
    private val tripNs = AtomicLong()
    private val reads = AtomicInteger()
    private val readNs = AtomicLong()
    private val cached = AtomicInteger()

    /** a separator event starts (main thread) */
    @JvmStatic fun begin() {
        trips.set(0); tripNs.set(0); reads.set(0); readNs.set(0); cached.set(0)
        inEvent = true
    }

    /** the event ended: [space] true for a space, false for a mark (or any other separator). Records the three numbers. */
    @JvmStatic fun end(space: Boolean) {
        if (!inEvent) return
        inEvent = false
        if (!collecting()) return
        val n = trips.get(); val ms = tripNs.get() / 1e6f; val rn = reads.get(); val rms = readNs.get() / 1e6f; val c = cached.get()
        if (space) { emit("space_ic", ms, n); emit("space_ic_reads", rms, rn); emit("space_ic_cached", 0f, c) }
        else { emit("punct_ic", ms, n); emit("punct_ic_reads", rms, rn); emit("punct_ic_cached", 0f, c) }
    }

    /** one editor call of kind [kind] (a stage index above) that started at [startNs] (System.nanoTime) has returned; [read]: it asks the editor for data */
    @JvmStatic fun done(kind: Int, startNs: Long, read: Boolean) {
        val ns = System.nanoTime() - startNs
        if (inEvent) {
            trips.incrementAndGet(); tripNs.addAndGet(ns)
            if (read) { reads.incrementAndGet(); readNs.addAndGet(ns) }
        }
        if (collecting()) emit(STAGE_NAMES[kind], ns / 1e6f, 1)
    }

    /** RichInputConnection answered a read of the text before the cursor from its own cache */
    @JvmStatic fun cachedBefore() {
        if (inEvent) cached.incrementAndGet()
        if (collecting()) emit(CACHED_BEFORE, 0f, 1)
    }

    /** RichInputConnection.getCursorCapsMode (always answered from the cache: it never calls the editor's caps mode; a reload of the cache shows as reads) */
    @JvmStatic fun cachedCaps() {
        if (inEvent) cached.incrementAndGet()
        if (collecting()) emit(CACHED_CAPS, 0f, 1)
    }

    /** tests */
    @JvmStatic fun resetForTest() { inEvent = false; trips.set(0); tripNs.set(0); reads.set(0); readNs.set(0); cached.set(0); sink = null; collectingTest = null }
    @JvmStatic fun tripsForTest(): Int = trips.get()
    @JvmStatic fun readsForTest(): Int = reads.get()
}
