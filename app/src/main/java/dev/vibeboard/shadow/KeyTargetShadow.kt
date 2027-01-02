// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.KeyTargetHook
import dev.vibeboard.collect.KeyTargetJob
import dev.vibeboard.collect.KeyTargetTally
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.ModelKeyPriors
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.PriorRule
import dev.vibeboard.engine.decode.SubtreeMass
import dev.vibeboard.engine.decode.TapMode
import kotlin.math.floor

/**
 * The key-target shadow (numbers only, see [KeyTargetTally]): what context-aware key targets (setting vb_key_priors) would have done to the taps of a
 * labeled word, or with the setting on, what the plain targets would have done.
 *
 * Setting off: when the word is final the collector hands over its taps and labels ([evaluate], main thread, constant work); the decoder's thread then
 * computes the prior of every tap of the word as the setting would have had it when the tap was made (the taps before it in the word, the previous words
 * Suggest noted for it, the live decoder's lexicon, n-gram, touch model and user words, [KeyPriors.PARAMS]) in one search over the word's taps
 * ([Decoder.keyPriorsOfPrefixes]), applies [PriorRule] with [KeyPriors.RULE] at each tap, and counts. It has its own decoder: nothing the live
 * decision, the key prior or the shadow decoder hold is touched, and nothing runs on the path that handles a key. Its time is the timing stage
 * `key_shadow` (n = taps of the word); a rebuild of its decoder is `key_shadow_build`.
 *
 * Setting on: the touch remembered the static rule's key where the prior changed it, so the counts are made at once from the taps (no computation).
 */
object KeyTargetShadow : KeyTargetHook {
    /** tests: the thread of the latest computation, and how many words were computed */
    @Volatile @JvmField var lastRunThread: Thread? = null
    @Volatile @JvmField var computed = 0L

    /** the previous words of the word, as Suggest noted them for the shadow decoder (a reference; the switch on needs nothing) */
    override fun capture(typed: String): Any? = if (KeyPriors.enabled) null else LiveDecoder.shadowNoteFor(typed)

    override fun evaluate(job: KeyTargetJob) {
        if (dev.vibeboard.collect.Quiet.on) return   // measuring only
        DriftShadow.offer(job)   // what a running shift of the learned centers would have done (counters drift.*, reads only; docs/engine-decoder.md section 229)
        if (job.taps.any { it.priorState != KeyPriors.NOT_IN_PLAY }) {
            // the prior was in play for this word: the other rule is the static one, which every touch remembered
            val static = KeyTargetTally.staticCodes(job)
            KeyTargetTally.count(job, static, KeyTargetTally.MODE_ON)
            KeyTargetTally.countPositions(job, static)   // schema 48: by tap position and key group (kpos.*)
            // the third rule, the model-mixed prior: decided after the word on the decoder's thread from the snapshot each touch used
            if (ModelKeyPriors.shadowWanted()) post(Runnable { dev.vibeboard.collect.Cpu.measure(dev.vibeboard.collect.Cpu.Stage.KEY_SHADOW) { modelShadow(job, static) } })
            // the modes of "Key targets" side by side on these taps (each touch kept its snapshot)
            if (dev.vibeboard.collect.VbCollect.collecting()) post(Runnable { dev.vibeboard.collect.Cpu.measure(dev.vibeboard.collect.Cpu.Stage.KEY_SHADOW) { modeShadow(job, static) } })
            return
        }
        if (KeyPriors.enabled || !DecoderShadow.enabled) return
        post(Runnable { dev.vibeboard.collect.Cpu.measure(dev.vibeboard.collect.Cpu.Stage.KEY_SHADOW) { compute(job) } })
    }

    // ---- the queue of this shadow's jobs: bounded (each job holds a word's taps and prior snapshots; a stalled decoder thread must not let them pile up)
    const val QUEUE_MAX = 64
    const val C_QUEUE_DROPPED = "keytarget.queue_dropped"
    /** tests: jobs dropped because the queue was full */
    @Volatile @JvmField var queueDropped = 0L
    private val queue = java.util.ArrayDeque<Runnable>()
    /** runners handed to the shared decoder executor and not yet started (at most [QUEUE_MAX]: at least as many as jobs queued) */
    private val posted = java.util.concurrent.atomic.AtomicInteger()

    /** tests: jobs waiting */
    internal fun queued(): Int = synchronized(queue) { queue.size }

    /**
     * Queues [job] for the decoder thread, which is shared with other jobs (they are not bounded here): with [QUEUE_MAX] jobs already waiting the OLDEST one is dropped
     * and counted. The executor only gets a runner that takes the oldest job waiting when it comes to run.
     */
    internal fun post(job: Runnable) {
        var dropped = false
        synchronized(queue) {
            if (queue.size >= QUEUE_MAX) { queue.pollFirst(); dropped = true }
            queue.addLast(job)
        }
        if (dropped) { queueDropped++; try { dev.vibeboard.collect.VbCollect.countOnly(C_QUEUE_DROPPED) } catch (_: Throwable) {} }
        if (posted.get() < QUEUE_MAX) {
            posted.incrementAndGet()
            DecoderShadow.executor.execute { posted.decrementAndGet(); runOne() }
        }
    }

    private fun runOne() {
        val job = synchronized(queue) { queue.pollFirst() } ?: return
        try { job.run() } catch (_: Throwable) {}
    }

    // ---- decoder thread only
    private var decoder: Decoder? = null
    private var decoderLex: Lexicon? = null
    private var decoderTouch: ShadowTouchModel? = null
    private var decoderAsset: NgramAsset? = null
    private var mass: SubtreeMass? = null
    private var candsOf: KeyboardGeometry? = null
    private var cands = IntArray(0)

    private fun compute(job: KeyTargetJob) {
        try {
            lastRunThread = Thread.currentThread()
            val taps = job.taps
            val g = taps[0].geometry
            if (taps.any { it.geometry.profile != g.profile }) { job.count(KeyTargetTally.NO_STATE, 1); return }
            val st = DecoderShadow.shadowState(g) ?: run { job.count(KeyTargetTally.NO_STATE, 1); return }
            val d = decoderFor(st)
            val t0 = System.nanoTime()
            val note = job.captured as? LiveDecoder.ShadowNote
            if (note == null) job.count(KeyTargetTally.NO_NOTE, 1)
            // as the key prior asks: the previous words only with the n-gram, the user words of the keyboard's dictionaries
            val context = if (st.asset != null && note?.ngram != null) LiveDecoder.contextFrom(note.ngram.extractPrevWordsContextArray()) else emptyList()
            d.userWords = note?.user?.let { try { DecoderShadow.userWords(st.lexicon, it) } catch (_: Throwable) { null } }
            val xs = DoubleArray(taps.size) { taps[it].x.toDouble() }; val ys = DoubleArray(taps.size) { taps[it].y.toDouble() }
            val literal = buildString { for (t in taps) appendCodePoint(t.code) }
            val priors = d.keyPriorsOfPrefixes(xs, ys, context, mass!!, KeyPriors.PARAMS, literal)
            val kg = st.touch.model.geometry
            val c = candsFor(kg)
            val b = IntArray(job.labels.size) { k ->
                val s = job.states[k]
                if (s < 0 || s >= priors.size) Tap.NO_CODE else decide(job.labels[k].tap, priors[s], st, kg, c)
            }
            Timing.record("key_shadow", (System.nanoTime() - t0) / 1e6f, taps.size)
            computed++
            KeyTargetTally.count(job, b, KeyTargetTally.MODE_OFF)
        } catch (_: Throwable) {
            Timing.record("key_shadow_failed", 0f, 1)
            try { job.count(KeyTargetTally.FAILED, 1) } catch (_: Throwable) {}
        }
    }

    /**
     * The model-mixed key-target shadow of a word typed with key targets in play (counters only): `keymodel.words` and `keymodel.taps` (words and taps
     * while a model was loaded), `keymodel.taps_model` (taps whose touch had the model's letter table), per word `keymodel.words_all|words_some|words_none`
     * (every, some, no tap had it) and `keymodel.first_model` (the word's first tap had it: the table was in time for the word start); then
     * [KeyTargetTally.count] in mode [KeyTargetTally.MODE_MIX] (or MIXON) with b = the rule not in effect, decided with each touch's own snapshot by the
     * same function the key detector uses ([PriorRule.decide] with [KeyPriors.Snapshot.modelOther]). Timing `key_shadow_model` (n = taps).
     */
    private fun modelShadow(job: KeyTargetJob, static: IntArray) {
        try {
            val t0 = System.nanoTime()
            val taps = job.taps
            var withModel = 0; var mode: String? = null
            for (t in taps) {
                if (t.fromFunction) continue   // these rules know nothing of the function keys
                val s = t.priorSnap as? KeyPriors.Snapshot ?: continue
                if (s.model == null) continue
                withModel++
                if (mode == null) mode = if (s.modelLive) KeyTargetTally.MODE_MIXON else KeyTargetTally.MODE_MIX
            }
            job.count("keymodel.words", 1); job.count("keymodel.taps", taps.size.toLong())
            if (withModel > 0) job.count("keymodel.taps_model", withModel.toLong())
            job.count(when { withModel == 0 -> "keymodel.words_none"; withModel == taps.size -> "keymodel.words_all"; else -> "keymodel.words_some" }, 1)
            if ((taps.firstOrNull()?.priorSnap as? KeyPriors.Snapshot)?.model != null) job.count("keymodel.first_model", 1)
            // schema 28: the same per build (versionCode), so that "the model's table is in the prior" can be read per build of a mixed export
            val bk = "keymodel.b" + dev.vibeboard.collect.BuildMark.versionCode + "."
            job.count(bk + "words", 1); job.count(bk + "taps", taps.size.toLong())
            if (withModel > 0) job.count(bk + "taps_model", withModel.toLong())
            if (withModel == taps.size) job.count(bk + "words_all", 1)
            if ((taps.firstOrNull()?.priorSnap as? KeyPriors.Snapshot)?.model != null) job.count(bk + "first_model", 1)
            if (mode == null) return
            var check = 0L
            // the shadow rule also lets the comma and period keys move (never live): their prior is the word end's share for them, competing with the
            // space bar's ends and the letters above under the same cap, core and reach; taps where either key is one of them count in zone "punct"
            val punct = BooleanArray(job.labels.size)
            val b = IntArray(job.labels.size) { k ->
                val t = job.labels[k].tap
                val s = t.priorSnap as? KeyPriors.Snapshot
                val other = s?.modelOther()
                if (job.states[k] < 0 || s == null || other == null || k >= static.size) Tap.NO_CODE
                else {
                    val withPunct = withPunct(other)
                    val plain = if (s.model === s.ngram) decideWith(t, other, static[k], other.cands) else -1
                    if (plain >= 0 && plain != t.code) check++
                    decideWith(t, other, static[k], withPunct).also { bk ->
                        punct[k] = isPunct(bk) || isPunct(t.code) || isPunct(t.stockCode) || isPunct(job.labels[k].target)
                    }
                }
            }
            if (check > 0) job.count("keyshadow.mix.check_differ", check)
            KeyTargetTally.count(job, b, mode, punct)
            Timing.record("key_shadow_model", (System.nanoTime() - t0) / 1e6f, taps.size)
        } catch (_: Throwable) {
            Timing.record("key_shadow_model_failed", 0f, 1)
        }
    }

    /**
     * The modes of "Key targets" compared on real taps (counters only; docs/engine-decoder.md "One decision function"): for every labeled tap whose touch
     * had a prior, the key each mode would have given it with that touch's own snapshot: `keyshadow.vs_off` (the static rule), `vs_old` (the rule before
     * the single decision function: [PriorRule] over the static key), `vs_protected` and `vs_free` (the decision function), each counted by
     * [KeyTargetTally.count] against the key the live mode assigned (zone `punct` where the comma or period key is any of the keys involved); per word
     * `keyshadow.live_MODE.words` names the live mode. The mode that is live has `differ` 0 by construction (a built-in check). Timing `key_shadow_modes`.
     */
    private fun modeShadow(job: KeyTargetJob, static: IntArray) {
        try {
            val t0 = System.nanoTime()
            val n = job.labels.size
            val off = IntArray(n) { Tap.NO_CODE }; val old = IntArray(n) { Tap.NO_CODE }
            val pro = IntArray(n) { Tap.NO_CODE }; val fre = IntArray(n) { Tap.NO_CODE }
            val punct = BooleanArray(n)
            var any = false
            for (k in 0 until n) {
                val t = job.labels[k].tap
                if (t.fromFunction) continue   // these rules know nothing of the function keys
                val s = t.priorSnap as? KeyPriors.Snapshot ?: continue
                if (job.states[k] < 0 || k >= static.size) continue
                any = true
                val x = floor(t.x.toDouble()); val y = floor(t.y.toDouble())
                val pc = if (t.stockCode != Tap.NO_CODE) t.stockCode else s.geometry.printedKey(x, y).code
                off[k] = static[k]
                old[k] = decideWith(t, s, static[k], s.cands)
                pro[k] = s.field(TapMode.PROTECTED).decide(x, y, pc)
                fre[k] = s.field(TapMode.FREE).decide(x, y, pc)
                punct[k] = isPunct(off[k]) || isPunct(old[k]) || isPunct(pro[k]) || isPunct(fre[k]) || isPunct(t.code) || isPunct(pc) || isPunct(job.labels[k].target)
            }
            if (!any) return
            job.count("keyshadow.live_${if (KeyPriors.oldRule) "old" else KeyPriors.mode.pref}.words", 1)
            KeyTargetTally.count(job, off, "vs_off", punct)
            KeyTargetTally.count(job, old, "vs_old", punct)
            KeyTargetTally.count(job, pro, "vs_protected", punct)
            KeyTargetTally.count(job, fre, "vs_free", punct)
            Timing.record("key_shadow_modes", (System.nanoTime() - t0) / 1e6f, n)
        } catch (_: Throwable) {
            Timing.record("key_shadow_modes_failed", 0f, 1)
        }
    }

    /** tests: the modes' shadow of [job] on the calling thread */
    fun modeShadowForTest(job: KeyTargetJob, static: IntArray) = modeShadow(job, static)

    /** tests: the model-mixed shadow of [job] on the calling thread */
    fun modelShadowForTest(job: KeyTargetJob, static: IntArray) = modelShadow(job, static)

    /** The key of tap [t] under the prior of [s] (its touch model and geometry) among [cands], [static] the static rule's key: as [KeyPriors.decide] decides a touch. */
    private fun decideWith(t: Tap, s: KeyPriors.Snapshot, static: Int, cands: IntArray): Int {
        val x = floor(t.x.toDouble()); val y = floor(t.y.toDouble())
        val printed = if (t.stockCode != Tap.NO_CODE) (s.geometry.byCode[t.stockCode] ?: return t.code) else s.geometry.printedKey(x, y)
        return PriorRule.decide(x, y, static, printed, s.prior, s.touch, cands, KeyPriors.RULE)
    }

    private val PUNCT = intArrayOf(','.code, '.'.code)
    private fun isPunct(c: Int) = c == ','.code || c == '.'.code
    /** the snapshot's candidates plus the comma and period keys that the layout has and the touch model scores (shadow rule only) */
    private var punctOf: IntArray? = null
    private var punctFor: IntArray? = null
    private fun withPunct(s: KeyPriors.Snapshot): IntArray {
        if (punctFor === s.cands) return punctOf!!
        val extra = PUNCT.filter { c -> c !in s.cands && s.geometry.byCode.containsKey(c) && s.touch.covers(c) }
        val out = s.cands + extra
        punctFor = s.cands; punctOf = out
        return out
    }

    /** The key the prior rule gives the tap [t], as [KeyPriors.decide] does on the key detector: the integer touch point, the printed (stock) key under it, the static key. */
    private fun decide(t: Tap, prior: KeyPrior, st: LiveState, kg: KeyboardGeometry, cands: IntArray): Int {
        val x = floor(t.x.toDouble()); val y = floor(t.y.toDouble())
        val printed = if (t.stockCode != Tap.NO_CODE) (kg.byCode[t.stockCode] ?: return t.code) else kg.printedKey(x, y)
        return PriorRule.decide(x, y, t.code, printed, prior, st.touch.model, cands, KeyPriors.RULE)
    }

    private fun candsFor(kg: KeyboardGeometry): IntArray {
        if (candsOf !== kg) { cands = kg.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray(); candsOf = kg }
        return cands
    }

    private fun decoderFor(st: LiveState): Decoder {
        var d = decoder
        if (d == null || decoderLex !== st.lexicon || decoderTouch !== st.touch || decoderAsset !== st.asset || d.params.channel !== LiveDecoder.channelNow()) {
            val t0 = System.nanoTime()
            d = LiveDecoder.newDecoder(st.lexicon, st.chars, st.touch, st.asset)
            mass = SubtreeMass.of(d.lm, st.lexicon, st.chars)
            decoder = d; decoderLex = st.lexicon; decoderTouch = st.touch; decoderAsset = st.asset
            Timing.record("key_shadow_build", (System.nanoTime() - t0) / 1e6f, 1)
        }
        return d
    }

    /** Lets go of the decoder (tests, and with the lexicon reset). Decoder thread, or when nothing runs. */
    fun reset() { decoder = null; decoderLex = null; decoderTouch = null; decoderAsset = null; mass = null; candsOf = null; cands = IntArray(0) }
}
