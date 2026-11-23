// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.PriorRule
import dev.vibeboard.engine.decode.PriorRuleParams
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.PopupKeysKeyboard
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Context-aware key targets (setting [PREF], off by default): the hit decision of a tap also weighs how likely each key is next, given the taps of
 * the word so far and the previous words (docs/engine-decoder.md section 20). Invisible: the keys are drawn as always.
 *
 * Consistency: every input event moves the composing state on ([stateChanged], main thread), which gets a new id. A job on its own thread then computes
 * the prior for that state from the live decoder ([LiveDecoder.priorFor]) and publishes it as one immutable [Snapshot] carrying the id. A touch uses
 * the snapshot only if its id is the current one when the first finger goes down ([PriorTouch]); a late or missing prior, a second finger, a field that
 * is not collected (password, incognito, no-learning and the rest) or any exception means the static decision (personal hit regions, space edge, stock
 * cells) for that touch. Nothing ever waits for the prior.
 */
object KeyPriors {
    const val PREF = "vb_key_priors"
    const val DEFAULT = false
    /** the operating point (generic values chosen in the simulation, docs section 20): weight of the prior, its cap in nats, the core of a cell */
    const val GAMMA = 0.5
    const val CAP_NATS = 3.0
    const val CORE = 0.5
    const val UNKNOWN_FLOOR = 0.05
    /** the prior may only choose a key whose cell is within this many letter pitches of the touch (docs section 34) */
    const val REACH = 1.0
    val RULE = PriorRuleParams(GAMMA, CAP_NATS, CORE, REACH)
    val PARAMS = KeyPriorParams(unknownFloor = UNKNOWN_FLOOR)

    /** the setting; read from the preferences at the start of a field */
    @Volatile @JvmField var enabled = DEFAULT

    /**
     * The key-target view ([KeyViz]) is on: the prior is also computed with the setting off, so that the view can show where the borders would be.
     * A touch never uses it then ([PriorTouch.begin] asks [wanted], which is the setting), and nothing is recorded for such a job.
     */
    @Volatile @JvmField var preview = false

    /**
     * What a touch needs: the prior ([prior], the one in effect), the touch model and geometry it is applied with, and the state it was computed for.
     * [ngram]: the n-gram's prior; [model]: the model-mixed prior ([ModelKeyPriors]) when the model's letter table of this word was there in time (it is
     * [ngram] itself where the table had nothing consistent with the typed letters), null otherwise; [modelLive]: [prior] is [model] (switch
     * [ModelKeyPriors.PREF]). Immutable.
     */
    class Snapshot(val stateId: Long, val signature: String, val prior: KeyPrior, val touch: TouchModel, val geometry: KeyboardGeometry,
                   val ngram: KeyPrior = prior, val model: KeyPrior? = null, val modelLive: Boolean = false,
                   cands: IntArray? = null) {
        val cands: IntArray = cands ?: geometry.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray()
        /** the same state with [p] in effect (the key-target view draws the other rule through it; the decision function is the same) */
        fun withPrior(p: KeyPrior): Snapshot = Snapshot(stateId, signature, p, touch, geometry, ngram, model, modelLive, cands)
        /** the rule that is not in effect among the n-gram's and the model-mixed prior: null without a model prior */
        fun modelOther(): Snapshot? = if (model == null) null else withPrior(if (modelLive) ngram else model)
    }

    /** [preview]: computed only for the key-target view (the setting is off): no timing is recorded; [slot]: the word slot ([slot]) of the state */
    class Request(val stateId: Long, val typed: String, val taps: List<Tap>, val context: List<String>, val geometry: KeyGeometry, val preview: Boolean = false,
                  val slot: Long = -1)

    private val state = AtomicLong()
    /**
     * The word slot: changes whenever the word being typed may follow other text than before (the previous words changed, the composing word was emptied
     * after letters, the state is unknown, a pick, a cursor move, a field change, an erase). A model letter table belongs to one slot ([ModelKeyPriors]).
     */
    private val slotCounter = AtomicLong()
    private var lastCtxKey: String? = null
    private var lastTyped = ""
    @JvmStatic fun slot(): Long = slotCounter.get()
    private val publishLock = Any()
    @Volatile private var snapshot: Snapshot? = null
    private val pending = AtomicReference<Request?>()
    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "vb-key-prior").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } } }
    /** the geometry of the alphabet keyboard shown now (main thread), for the prior at a word start */
    @Volatile private var shownGeometry: KeyGeometry? = null

    /** computes a snapshot for a request (any thread); replaced by tests */
    @Volatile var compute: (Request) -> Snapshot? = ::computeLive
    /** runs a job; replaced by tests to run it at once */
    @Volatile var runner: (Runnable) -> Unit = { executor.execute(it) }

    @JvmStatic fun currentState(): Long = state.get()
    /** the snapshot published last (tests, debug) */
    fun latest(): Snapshot? = snapshot

    /** whether priors are in play now: the setting, and a field where the machinery runs ([VbCollect.machinery]: also private fields, where nothing is kept; never password, e-mail, URI, the lock screen) */
    @JvmStatic fun wanted(): Boolean = enabled && VbCollect.machinery()

    /** whether the prior is computed for the next state: [wanted], or the key-target view wants to show it ([preview]); never in a field where the machinery is off */
    @JvmStatic fun computeWanted(): Boolean = (enabled || preview) && VbCollect.machinery()

    /** The main keyboard view shows [keyboard] (main thread). */
    @JvmStatic fun keyboardSet(keyboard: Keyboard?) {
        try { shownGeometry = if (keyboard == null || !applicable(keyboard)) null else VbTouch.geometryFor(keyboard) } catch (_: Throwable) { shownGeometry = null }
    }

    /** Something changed the text or the cursor outside the typing path (a pick, a cursor move, a field change): no snapshot is current any more. */
    @JvmStatic fun invalidate() { synchronized(publishLock) { state.incrementAndGet(); slotCounter.incrementAndGet(); lastCtxKey = null }; KeyViz.changed() }

    /** "Erase collected data": the touch models fitted from the erased statistics are dropped, so is the snapshot that holds one (and any job in flight is stale). */
    @JvmStatic fun forget() {
        synchronized(publishLock) { state.incrementAndGet(); slotCounter.incrementAndGet(); lastCtxKey = null; snapshot = null }; pending.set(null); ModelKeyPriors.forget(); KeyViz.changed()
    }

    /**
     * Main thread, after every input event: the composing word is now [typed] ("" at a word start; null: unknown, no prior) and [prevWords] the previous
     * words as HeliBoard's NgramContext gives them. Starts the job for the new state; never blocks.
     */
    @JvmStatic fun stateChanged(typed: CharSequence?, prevWords: Array<String>?) {
        val ctxKey = prevWords?.joinToString("\u0001")
        val id: Long; val slot: Long
        synchronized(publishLock) {
            id = state.incrementAndGet()
            val t = typed?.toString()
            slot = if (t == null || ctxKey == null || ctxKey != lastCtxKey || (t.isEmpty() && lastTyped.isNotEmpty())) slotCounter.incrementAndGet() else slotCounter.get()
            lastCtxKey = if (t == null) null else ctxKey; lastTyped = t ?: ""
        }
        try {
            if (typed == null || !computeWanted()) return
            val preview = !enabled
            val t = typed.toString()
            val context = if (prevWords == null) emptyList() else LiveDecoder.contextFrom(prevWords)
            lastAsk = Pair(t, context)
            val taps: List<Tap>
            val geometry: KeyGeometry
            if (t.isEmpty()) { taps = emptyList(); geometry = shownGeometry ?: return }
            else { taps = VbCollect.composingTaps(t) ?: return; if (taps.isEmpty()) return; geometry = taps[0].geometry }
            if (taps.any { it.geometry.profile != geometry.profile }) return
            val req = Request(id, t, taps, context, geometry, preview, slot)
            lastRequest = req
            pending.set(req)
            runner(Runnable { runPending() })
        } catch (_: Throwable) {
        } finally { KeyViz.changed() }   // a no-op unless the key-target view is on
    }

    @Volatile private var lastRequest: Request? = null

    /**
     * The model's letter table of word slot [slot] arrived ([ModelKeyPriors], model worker): if the state now is still the one of the last request and of
     * that slot, its snapshot is computed again so that the next touch has the model-mixed prior (a burst: the word started before the table came).
     */
    fun modelArrived(slot: Long) {
        val r = lastRequest ?: return
        if (r.slot != slot || r.stateId != state.get()) return
        if (pending.compareAndSet(null, r)) runner(Runnable { runPending() })
    }

    private fun runPending() {
        val r = pending.getAndSet(null) ?: return
        if (r.stateId != state.get()) return          // a newer state exists: its own job follows
        try {
            val t0 = System.nanoTime()
            val s = compute(r) ?: return
            if (!r.preview) Timing.record("key_prior", (System.nanoTime() - t0) / 1e6f, r.taps.size)
            // checked and set under the lock that every new state takes: a state that has moved on (a commit, an erase) never gets this snapshot
            val published = synchronized(publishLock) { if (r.stateId == state.get()) { snapshot = s; true } else false }
            if (published) KeyViz.published()
        } catch (_: Throwable) {
            if (!r.preview) Timing.record("key_prior_failed", 0f, 1)
        }
    }

    private fun computeLive(r: Request): Snapshot? {
        val st = DecoderShadow.liveState(r.geometry) ?: return null
        val prior = LiveDecoder.priorFor(st, r.typed, r.taps, r.context, PARAMS)
        // the model-mixed prior: a lookup in the word's letter table when it is there (never waited for), timed apart from the n-gram's prior
        val model = ModelKeyPriors.mixedFor(r.slot, r.typed, prior, record = !r.preview)
        val live = model != null && ModelKeyPriors.live
        return Snapshot(r.stateId, r.geometry.profile.signature, if (live) model!! else prior, st.touch.model, st.touch.model.geometry, prior, model, live)
    }

    fun applicable(keyboard: Keyboard) = keyboard !is PopupKeysKeyboard && keyboard.mId.element.isAlphabet

    /** The snapshot a touch beginning now on [keyboard] may use: current state, same geometry; null otherwise. */
    fun usable(keyboard: Keyboard): Snapshot? {
        val s = snapshot ?: return null
        if (s.stateId != state.get()) return null
        val g = VbTouch.geometryFor(keyboard) ?: return null
        return if (g.profile.signature == s.signature) s else null
    }

    /** The snapshot for state [stateId] of the geometry [signature] if it is published and that state is still the current one (any thread; [KeyViz]). */
    fun snapshotFor(stateId: Long, signature: String): Snapshot? {
        val s = snapshot ?: return null
        return if (s.stateId == stateId && state.get() == stateId && s.signature == signature) s else null
    }

    /** The key with the prior for a touch at ([x], [y]) (keyboard coordinates) that the static rule gives to [static] and the printed cells to [stock]. */
    fun decide(s: Snapshot, keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key): Key = decide(s, keyboard, x, y, static, stock, null)

    /** [decide]; [why]: see [PriorRule.decide] (the key-target view) */
    fun decide(s: Snapshot, keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key, why: IntArray?): Key {
        if (why != null) { why[0] = -1; why[1] = -1 }
        val sc = VbTouch.mapKey(static.code); val pc = VbTouch.mapKey(stock.code)
        val printed = s.geometry.byCode[pc] ?: return static
        val code = PriorRule.decide(x.toDouble(), y.toDouble(), sc, printed, s.prior, s.touch, s.cands, RULE, why)
        if (code == sc) return static
        return keyFor(keyboard, code) ?: static
    }

    /** the keys of one keyboard by mapped code; built once per keyboard and then only read, so [decide] may run on any thread (the key-target view) */
    private class KeyIndex(val keyboard: Keyboard, val byCode: HashMap<Int, Key>)
    @Volatile private var keyIndex: KeyIndex? = null
    private fun keyFor(keyboard: Keyboard, code: Int): Key? {
        var ix = keyIndex
        if (ix == null || ix.keyboard !== keyboard) {
            val m = HashMap<Int, Key>()
            for (k in keyboard.sortedKeys) if (!k.isSpacer) { val c = VbTouch.mapKey(k.code); if (!m.containsKey(c) || (c == 32 && k.width > m[c]!!.width)) m[c] = k }
            ix = KeyIndex(keyboard, m); keyIndex = ix
        }
        return ix.byCode[code]
    }

    // ---- what the touch did, for the collector (main thread): taken by VbTouch when the key of the touch is known

    /** 0 the prior was not in play, 1 in play but not ready (late or missing), 2 ready and the key unchanged, 3 ready and it changed the key */
    const val NOT_IN_PLAY = 0
    const val NOT_READY = 1
    const val READY_SAME = 2
    const val READY_CHANGED = 3
    private var downState = NOT_IN_PLAY
    /** the static rule's key code of the touch whose prior changed the key ([READY_CHANGED]), for the key-target shadow with the switch on */
    private var downStatic = dev.vibeboard.collect.Tap.NO_CODE
    /** the snapshot the touch's first decision used (READY_SAME, READY_CHANGED), for the model-mixed key-target shadow (Tap.priorSnap) */
    private var downSnap: Snapshot? = null
    fun noteDown(st: Int, static: Int = dev.vibeboard.collect.Tap.NO_CODE, snap: Snapshot? = null) { downState = st; downStatic = static; downSnap = snap }
    @JvmStatic fun takeDownState(): Int { val s = downState; downState = NOT_IN_PLAY; return s }
    @JvmStatic fun takeDownStatic(): Int { val s = downStatic; downStatic = dev.vibeboard.collect.Tap.NO_CODE; return s }
    @JvmStatic fun takeDownSnapshot(): Snapshot? { val s = downSnap; downSnap = null; return s }

    /** the composing word and previous words of the last state a prior was wanted for (tests; memory only) */
    @Volatile var lastAsk: Pair<String, List<String>>? = null

    /** tests */
    fun resetForTest() {
        lastAsk = null; snapshot = null; pending.set(null); state.set(0); slotCounter.set(0); lastCtxKey = null; lastTyped = ""; downState = NOT_IN_PLAY
        downStatic = dev.vibeboard.collect.Tap.NO_CODE; downSnap = null; lastRequest = null; keyIndex = null; compute = ::computeLive; runner = { executor.execute(it) }
    }
    fun publishForTest(s: Snapshot) { snapshot = s }
}

/**
 * The key prior's part of one touch, for a key detector (main thread only). [begin] when the first finger goes down takes the snapshot if it is current;
 * [otherFinger] when another finger goes down drops it (the state the snapshot was made for is about to change). The first decision of a touch is kept
 * while the finger stays near where it went down, so that press, small moves and release agree.
 */
class PriorTouch {
    private var snap: KeyPriors.Snapshot? = null
    private var kept: Key? = null
    private var keptX = 0; private var keptY = 0
    private var first = true

    val active get() = snap != null

    fun begin(keyboard: Keyboard?) {
        kept = null; first = true; snap = null
        if (keyboard == null || !KeyPriors.wanted() || !KeyPriors.applicable(keyboard)) { KeyPriors.noteDown(KeyPriors.NOT_IN_PLAY); return }
        snap = KeyPriors.usable(keyboard)
        KeyPriors.noteDown(if (snap == null) KeyPriors.NOT_READY else KeyPriors.READY_SAME)
    }

    fun otherFinger() { snap = null }

    fun detect(keyboard: Keyboard, x: Int, y: Int, static: Key, stock: Key): Key {
        val k = kept
        if (k != null) {
            val r = keyboard.mMostCommonKeyWidth / 4
            if (Math.abs(x - keptX) <= r && Math.abs(y - keptY) <= r) return k
        }
        val s = snap ?: return static
        val out = KeyPriors.decide(s, keyboard, x, y, static, stock)
        if (first) {
            first = false; kept = out; keptX = x; keptY = y
            if (out !== static) KeyPriors.noteDown(KeyPriors.READY_CHANGED, static.code, s) else KeyPriors.noteDown(KeyPriors.READY_SAME, snap = s)
        }
        return out
    }
}
