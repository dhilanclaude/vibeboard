// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.KeyTargetJob
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.TapField
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow

/**
 * A running mean of where the last taps landed against the learned key centers, at several half-lives (taps): exponentially weighted, decayed once per update, shrunk
 * toward 0 with [DriftShadow.SHRINK] pseudo-taps and clamped to [DriftShadow.MAX_SHIFT] key widths per axis. In key-pitch units. Memory only: nothing here is ever stored or
 * exported, and a new process, a session start ([DriftShadow.sessionStart]) or a long pause starts it from zero. Not thread safe ([DriftShadow] keeps it on one thread).
 */
class DriftTracker(val halfLives: IntArray = DriftShadow.HALF_LIVES) {
    val size = halfLives.size
    private val decay = DoubleArray(size) { 0.5.pow(1.0 / halfLives[it]) }
    private val sx = DoubleArray(size)
    private val sy = DoubleArray(size)
    private val w = DoubleArray(size)

    fun reset() { sx.fill(0.0); sy.fill(0.0); w.fill(0.0) }
    /** the (decayed) number of updates behind the mean of half-life index [i]; 0: none yet, the shift is exactly 0 */
    fun weight(i: Int) = w[i]
    fun shiftX(i: Int) = (sx[i] / (w[i] + DriftShadow.SHRINK)).coerceIn(-DriftShadow.MAX_SHIFT, DriftShadow.MAX_SHIFT)
    fun shiftY(i: Int) = (sy[i] / (w[i] + DriftShadow.SHRINK)).coerceIn(-DriftShadow.MAX_SHIFT, DriftShadow.MAX_SHIFT)
    /** one confident tap landed ([rx], [ry]) key widths from the learned center of the key it meant */
    fun update(rx: Double, ry: Double) {
        for (i in 0 until size) { sx[i] = sx[i] * decay[i] + rx; sy[i] = sy[i] * decay[i] + ry; w[i] = w[i] * decay[i] + 1.0 }
    }
}

/**
 * What a running shift of the learned key centers would have done, measured in shadow (numbers only; the owner approved measuring it, docs/engine-decoder.md section 229):
 * nothing is shifted, no decision and no picture changes, and nothing but the weekly counters `drift.*` is kept.
 *
 * For every labeled letter tap whose touch had a key-prior snapshot (the labels of [dev.vibeboard.collect.KeyTargetJob]: the intended key is known), in tap order: BEFORE the tap
 * is learned from, for each half-life the touch point is moved by minus the running mean shift of the earlier confident taps (which is the same as moving every learned center
 * by the mean), and the decision function the keyboard uses (the snapshot's [TapField] of the live mode, the same prior) is asked again at that point: the key it gives against the
 * key it gives at the real point (wrong to right, right to wrong against the label), and the log-likelihood of the intended key under the touch model at the moved point against the
 * real one. Then, if the tap is confident (its intended key is known and it landed within [CONFIDENT_P] key widths of that key's learned center, so a slip to the neighbor does
 * not teach the mean), the means learn from it. Taps in an acronym-like word or a web address, from function keys, or made with TalkBack are left out.
 *
 * The state is per process and is reset at every session start: a new text field or a return of the keyboard ([sessionStart], from the field start), and a pause of
 * [GAP_MS] between two labeled taps. Weekly counters (`drift.*`, Full Export only, not on the share list): taps, wrong (the decision at the real point is not the intended
 * key), shift_n (taps with an earlier confident tap behind the shift), and per half-life H in [HALF_LIVES] `drift.hH.ll_milli` (sum of the log-likelihood gain, thousandths
 * of a nat), `w2r`, `r2w`, `shift_milli` (sum of the length of the shift, thousandths of a key width).
 */
object DriftShadow {
    /** half-lives in confident taps (5: what the last few taps did, 25 and 50: a grip or a posture) */
    @JvmField val HALF_LIVES = intArrayOf(5, 25, 50)
    /** pseudo-taps that pull the mean toward 0 */
    const val SHRINK = 10.0
    /** the shift never leaves +-0.3 key widths per axis */
    const val MAX_SHIFT = 0.3
    /** a tap teaches the means when it landed within this many key widths of the learned center of the key it meant */
    const val CONFIDENT_P = 0.6
    /** a longer pause between two labeled taps is a new session */
    const val GAP_MS = 5 * 60_000L

    const val C_TAPS = "drift.taps"
    const val C_WRONG = "drift.wrong"
    const val C_SHIFT_N = "drift.shift_n"
    const val LL = "ll_milli"
    const val W2R = "w2r"
    const val R2W = "r2w"
    const val SHIFT = "shift_milli"
    fun name(halfLife: Int, what: String) = "drift.h$halfLife.$what"
    /** every counter name of the shadow (15) */
    val NAMES: List<String> = listOf(C_TAPS, C_WRONG, C_SHIFT_N) + HALF_LIVES.flatMap { h -> listOf(LL, W2R, R2W, SHIFT).map { name(h, it) } }

    /** the counts of some taps */
    class Acc(n: Int = HALF_LIVES.size) {
        var taps = 0L; var wrong = 0L; var shiftN = 0L
        val ll = LongArray(n); val w2r = LongArray(n); val r2w = LongArray(n); val shiftMilli = LongArray(n)
        fun emit(count: (String, Long) -> Unit) {
            fun c(n: String, v: Long) { if (v != 0L) count(n, v) }
            c(C_TAPS, taps); c(C_WRONG, wrong); c(C_SHIFT_N, shiftN)
            for (i in HALF_LIVES.indices) { val h = HALF_LIVES[i]; c(name(h, LL), ll[i]); c(name(h, W2R), w2r[i]); c(name(h, R2W), r2w[i]); c(name(h, SHIFT), shiftMilli[i]) }
        }
    }

    // ---- the session: the main thread bumps the epoch at every field start, the decoder's thread compares it when it gets to a word
    private val epochNow = AtomicInteger()
    /** a session starts (a field starts, the keyboard comes back): the running means of the words handed over from now on begin at zero. Main thread. */
    @JvmStatic fun sessionStart() { epochNow.incrementAndGet() }
    fun epoch(): Int = epochNow.get()

    // ---- state: one thread (the decoder's) at a time; memory only
    private val tracker = DriftTracker()
    private var stateEpoch = Int.MIN_VALUE
    private var lastDownMs = Long.MIN_VALUE
    private val seen = LongArray(64)
    private var seenAt = 0
    /** tests: the state as of a new process */
    fun resetForTest() { synchronized(this) { tracker.reset(); stateEpoch = Int.MIN_VALUE; lastDownMs = Long.MIN_VALUE; seen.fill(0L); seenAt = 0; epochNow.set(0); taps = 0L } }
    /** tests: the length of the shift of half-life index [i] now (key widths) */
    fun shiftNow(i: Int) = synchronized(this) { hypot(tracker.shiftX(i), tracker.shiftY(i)) }
    /** tests: labeled taps evaluated since the process began */
    @Volatile var taps = 0L; private set

    /**
     * One tap: the shadow evaluation against the running shift, then the learning. [tx], [ty] the touch point (px), [printed] the key printed under it, [target] the key
     * it meant (a letter), [f] the decision function of the live mode from the snapshot of the tap. False: the tap cannot be judged (the function has no key center for
     * the target or no finite touch term) and nothing is counted or learned.
     */
    fun step(tr: DriftTracker, f: TapField, tx: Double, ty: Double, printed: Int, target: Int, acc: Acc): Boolean {
        val c = f.centreOf(target) ?: return false
        val pitch = f.geometry.pitch
        val x = floor(tx); val y = floor(ty)   // the keyboard decides with the integer point of the touch
        val base = f.decide(x, y, printed)
        val llBase = f.logTouch(target, x, y)
        if (!llBase.isFinite()) return false
        acc.taps++
        if (base != target) acc.wrong++
        if (tr.weight(0) > 0.0) {   // without an earlier confident tap the shift is exactly 0: nothing to evaluate, every difference is 0
            acc.shiftN++
            for (i in 0 until tr.size) {
                val sx = tr.shiftX(i); val sy = tr.shiftY(i)
                acc.shiftMilli[i] += Math.round(hypot(sx, sy) * 1000.0)
                val xs = x - sx * pitch; val ys = y - sy * pitch
                val d = f.decide(xs, ys, printed)
                val l = f.logTouch(target, xs, ys)
                if (l.isFinite()) acc.ll[i] += Math.round((l - llBase) * 1000.0)
                if (base != target && d == target) acc.w2r[i]++ else if (base == target && d != target) acc.r2w[i]++
            }
        }
        val rx = (tx - c[0]) / pitch; val ry = (ty - c[1]) / pitch
        if (hypot(rx, ry) <= CONFIDENT_P) tr.update(rx, ry)
        return true
    }

    /** the decision function the keyboard uses for the touch of [s] (the same call as [KeyPriors.decide]) */
    internal fun liveField(s: KeyPriors.Snapshot): TapField = s.field(KeyPriors.mode, KeyPriors.touchTail, false)

    /**
     * Judges and counts the labeled taps of [job] (its [epoch] taken at the field start the word belongs to). Counts through [KeyTargetJob.count]: the weekly counters.
     * Decoder thread (or the calling thread in tests); times itself as the stage `drift_shadow` (n = taps).
     */
    @JvmOverloads fun run(job: KeyTargetJob, epoch: Int, fieldOf: (KeyPriors.Snapshot) -> TapField = ::liveField) {
        val t0 = System.nanoTime()
        val acc = Acc()
        try {
            synchronized(this) {
                if (epoch != stateEpoch) { tracker.reset(); stateEpoch = epoch; lastDownMs = Long.MIN_VALUE }
                for (l in job.labels) {
                    val t = l.tap
                    val s = t.priorSnap as? KeyPriors.Snapshot ?: continue
                    if (t.fromFunction || t.assistive || (t.acroInfo and 3) != 0 || l.target !in 'a'.code..'z'.code) continue
                    if (seenBefore(t.downMs)) continue
                    if (lastDownMs != Long.MIN_VALUE && t.downMs - lastDownMs > GAP_MS) tracker.reset()
                    lastDownMs = if (lastDownMs == Long.MIN_VALUE) t.downMs else max(lastDownMs, t.downMs)
                    val f = fieldOf(s)
                    val x = floor(t.x.toDouble()); val y = floor(t.y.toDouble())
                    val printed = if (t.stockCode != Tap.NO_CODE) t.stockCode else s.geometry.printedKey(x, y).code
                    if (step(tracker, f, t.x.toDouble(), t.y.toDouble(), printed, l.target, acc)) taps++
                }
            }
            acc.emit(job.count)
        } catch (_: Throwable) {
            Timing.record("drift_shadow_failed", 0f, 1)
            return
        }
        if (acc.taps > 0) Timing.record("drift_shadow", (System.nanoTime() - t0) / 1e6f, acc.taps.toInt())
    }

    /** a tap of the last 64 judged ones (a tap can be in two labeled jobs, a retyped word and a fix of it): counted once */
    private fun seenBefore(downMs: Long): Boolean {
        if (downMs == 0L) return false
        for (v in seen) if (v == downMs) return true
        seen[seenAt] = downMs; seenAt = (seenAt + 1) % seen.size
        return false
    }

    /** The job goes to the decoder's thread, in order with the other shadows' jobs, unbounded (each is a few tens of microseconds). Main thread. */
    fun offer(job: KeyTargetJob) {
        if (job.taps.none { it.priorSnap != null }) return
        val ep = epoch()
        DecoderShadow.executor.execute { dev.vibeboard.collect.Cpu.measure(dev.vibeboard.collect.Cpu.Stage.KEY_SHADOW) { run(job, ep) } }
    }
}
