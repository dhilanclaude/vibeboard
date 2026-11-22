// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

class TimingEvent(val day: Long, val stage: String, val ms: Float, val n: Int)

/** Count, sums and a log-scale histogram (4 bins per octave from 0.01 ms) of one stage. */
class StageStats {
    val bins = LongArray(BINS)
    var count = 0L
    var sumMs = 0.0
    var sumN = 0L
    fun copy() = StageStats().also { c -> System.arraycopy(bins, 0, c.bins, 0, bins.size); c.count = count; c.sumMs = sumMs; c.sumN = sumN }
    companion object {
        const val BINS = 96
        const val MIN_MS = 0.01
        fun bin(ms: Double): Int = if (ms <= MIN_MS) 0 else Math.floor(4.0 * Math.log(ms / MIN_MS) / Math.log(2.0)).toInt().coerceIn(0, BINS - 1)
    }
}

/** Per-stage timing: histograms forever, plus a ring of the latest 2000 events. */
class TimingLog(private val day: () -> Long) {
    val stages = HashMap<String, StageStats>()
    val ring = Ring<TimingEvent>(RING_CAPACITY)

    @Volatile var changes = 0L; private set

    @Synchronized fun record(stage: String, ms: Float, n: Int) {
        changes++
        val s = stages.getOrPut(stage) { StageStats() }
        s.bins[StageStats.bin(ms.toDouble())]++
        s.count++; s.sumMs += ms; s.sumN += n
        ring.add(TimingEvent(day(), stage, ms, n))
    }

    /** Adds [o]; its ring events are treated as newer when [older] is false, as older otherwise. */
    @Synchronized fun merge(o: TimingLog, older: Boolean = false) {
        changes++
        if (o === this) return
        for ((k, s) in o.stages) {
            val m = stages.getOrPut(k) { StageStats() }
            for (i in s.bins.indices) m.bins[i] += s.bins[i]
            m.count += s.count; m.sumMs += s.sumMs; m.sumN += s.sumN
        }
        // events of the other log are newer than anything already in the ring
        if (older) ring.prepend(o.ring.toList()) else for (e in o.ring.toList()) ring.add(e)
    }

    @Synchronized fun clear() { stages.clear(); ring.clear() }
    @Synchronized fun isEmpty() = stages.isEmpty()

    companion object { const val RING_CAPACITY = 2000 }
}

/** Process-wide entry point: `Timing.record("stage", ms, n)`. Does nothing until a log is installed or when disabled. */
object Timing {
    @Volatile var log: TimingLog? = null
    @Volatile var enabled = true

    @JvmStatic fun record(stage: String, ms: Float, n: Int = 1) {
        if (!enabled) return
        try { log?.record(stage, ms, n) } catch (_: Throwable) {}
    }

    /** Runs [block] and records its duration under [stage]. */
    inline fun <T> measure(stage: String, n: Int = 1, block: () -> T): T {
        val t0 = System.nanoTime()
        try { return block() } finally { record(stage, (System.nanoTime() - t0) / 1e6f, n) }
    }
}

/** One suggestion candidate at a word boundary. Numbers only; the LM fields are filled in later by [TuningLog.attachLm]. */
class TuningCandidate(
    val score: Int,
    val sourceKind: Int,
    val shownSlot: Int, // -1 not shown
    val length: Int,
    val editDistance: Int,
    val sameAsTyped: Boolean,
    var lmFirstTokenLogprob: Float? = null,
    var lmWholeWordLogprob: Float? = null,
    var lmTokenCount: Int? = null,
)

object CommitKind { const val SPACE = 0; const val PUNCTUATION = 1; const val PICK = 2; const val OTHER = 3 }

/**
 * How a word boundary ended. chosenIndex: index into the candidates that was finally committed, -1 none, -2 the literal
 * typed word was committed and is not among them.
 */
data class TuningOutcome(
    val chosenIndex: Int,
    val commitKind: Int,
    val autocorrected: Boolean,
    val undone: Boolean = false,
    val fixedLater: Boolean = false,
    val stageMs: List<Pair<String, Float>> = emptyList(),
)

class TuningEvent(val day: Long, val fieldClass: Int, val typedLength: Int, val candidates: List<TuningCandidate>, val outcome: TuningOutcome)

/**
 * Ring of the last 5000 word-boundary events. An event is opened by [begin] when suggestions for a word are computed
 * and written to the ring by [finish], which the collector calls when the word has become final (so that the undone
 * and fixed-later flags are known).
 */
class TuningLog(private val day: () -> Long) {
    private class Open(val day: Long, val fieldClass: Int, val typedLength: Int, val candidates: List<TuningCandidate>) {
        val stages = ArrayList<Pair<String, Float>>()
    }

    val ring = Ring<TuningEvent>(RING_CAPACITY)
    private val open = LinkedHashMap<Long, Open>()
    private var nextId = 1L

    @Synchronized fun begin(fieldClass: Int, typedLength: Int, candidates: List<TuningCandidate>): Long {
        val id = nextId++
        open[id] = Open(day(), fieldClass, typedLength, candidates.take(MAX_CANDIDATES))
        while (open.size > MAX_OPEN) open.remove(open.keys.first())
        return id
    }

    /** Fills the LM fields of candidate [index] of an event that is still open; ignored otherwise. True if they were filled. */
    @Synchronized fun attachLm(eventId: Long, index: Int, firstTokenLogprob: Float?, wholeWordLogprob: Float?, tokenCount: Int?): Boolean {
        val c = open[eventId]?.candidates?.getOrNull(index) ?: return false
        c.lmFirstTokenLogprob = firstTokenLogprob; c.lmWholeWordLogprob = wholeWordLogprob; c.lmTokenCount = tokenCount
        return true
    }

    /** Adds the time of a stage (for example a language model call) to an event that is still open; ignored otherwise. True if added. */
    @Synchronized fun attachStage(eventId: Long, stage: String, ms: Float): Boolean {
        return open[eventId]?.stages?.add(stage to ms) ?: false
    }

    /** Whether the event is still open, that is, results can still be attached to it. */
    @Synchronized fun isOpen(eventId: Long): Boolean = open.containsKey(eventId)

    @Volatile var changes = 0L; private set

    @Synchronized fun finish(eventId: Long, outcome: TuningOutcome) {
        changes++
        val o = open.remove(eventId) ?: return
        ring.add(TuningEvent(o.day, o.fieldClass, o.typedLength, o.candidates, if (o.stages.isEmpty()) outcome else outcome.copy(stageMs = outcome.stageMs + o.stages)))
    }

    /** Drops an open event without logging it (word never became final in a collectable way). */
    @Synchronized fun discard(eventId: Long) { open.remove(eventId) }

    @Synchronized fun merge(o: TuningLog, older: Boolean = false) {
        if (o === this) return
        changes++
        if (older) ring.prepend(o.ring.toList()) else for (e in o.ring.toList()) ring.add(e)
    }
    @Synchronized fun clear() { ring.clear(); open.clear() }
    @Synchronized fun isEmpty() = ring.size() == 0

    companion object {
        const val RING_CAPACITY = 5000
        const val MAX_CANDIDATES = 10
        private const val MAX_OPEN = 64
    }
}
