// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.Collector
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.JoinResult
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Stray spaces (docs/engine-decoder.md, section "Stray spaces", setting `vb_repair_stray_spaces`): a tap that registered as Space inside a word ("hel lo":
 * a thumb brushed the bar, or the tap meant for n landed on it) is one more noisy tap. When the word after it ends, the decoder compares the two tokens
 * before the cursor as two words (each with its own corrections) with one word over all their taps, the Space tap read as not meant or as a letter
 * ([dev.vibeboard.engine.decode.Decoder.decodeJoin]); a clear win of the one word joins them like an autocorrection, whichever corrector acts, with the
 * same restore as a split (the strip offers the two tokens as typed after Backspace re-opens the word).
 *
 * Decoded on its own thread after every input event (the same pattern as [SpaceRepair]); the commit only reads the result (not ready: nothing joined,
 * counter not_ready). Nothing is stored: a restored pair is blocked for the session (memory only), counters count.
 */
object StrayJoin {
    const val PREF = "vb_repair_stray_spaces"
    const val DEFAULT = true

    const val C_JOINED = "strayspace.joined"
    /** + "removed" (the Space tap read as not meant), "letter" (read as a letter), "other" (the joined word has other corrections too) */
    const val C_JOINED_BY = "strayspace.joined."
    const val C_RESTORED = "strayspace.restored"
    const val C_NOT_READY = "strayspace.not_ready"
    const val C_BLOCKED = "strayspace.blocked"
    /** pairs the decoder considered (a joinable previous token and a decode at the commit), joined or not */
    const val C_CHECKED = "strayspace.checked"

    @Volatile @JvmField var enabled = DEFAULT
    /** in play now: the setting and a field where the machinery runs (also private fields, where nothing is kept) */
    @JvmStatic fun active(): Boolean = enabled && VbCollect.machinery()

    class Request(val stateId: Long, val typed: String, val taps: List<Tap>, val prev: Collector.PrevWord, val context: List<String>, val geometry: KeyGeometry)
    class Ready(val stateId: Long, val typed: String, val taps: List<Tap>, val prevWord: String, val result: JoinResult)

    private val state = AtomicLong()
    private val lock = Any()
    @Volatile private var ready: Ready? = null
    /** a joinable previous token existed for the current state (so a missing result is "not ready", not "nothing to do") */
    @Volatile private var expected: String? = null
    private val pending = AtomicReference<Request?>()
    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "vb-stray-join").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } } }
    @Volatile var compute: (Request) -> Ready? = ::computeLive
    @Volatile var runner: (Runnable) -> Unit = { executor.execute(it) }

    /** pairs (lower case, "first second") the user restored over a join: memory only, never stored */
    private val blocked = LinkedHashSet<String>()
    private val blockedHere = LinkedHashSet<String>()
    /** the last join committed: (the pair as typed, the joined word), for the correction kind of the commit; memory only */
    @Volatile private var lastJoin: Pair<String, String>? = null
    private const val BLOCK_MAX = 50

    @JvmStatic fun invalidate() { synchronized(lock) { state.incrementAndGet(); ready = null; expected = null } }
    @JvmStatic fun forget() { invalidate(); pending.set(null); lastJoin = null; synchronized(blocked) { blocked.clear() } }
    @JvmStatic fun fieldEnded() { synchronized(blocked) { blockedHere.clear() } }

    /** letters and apostrophes only, not mostly capitals unless all capitals */
    fun eligibleString(t: String): Boolean {
        if (t.isEmpty() || !t.all { it.isLetter() || it == '\'' || it == '’' }) return false
        val caps = t.count { it.isUpperCase() }
        return caps <= 1 || caps == t.count { it.isLetter() }
    }

    /**
     * Main thread, after every input event: the composing word is now [typed] (null: none, a gesture, a resumed word, a cursor inside the word) and
     * [prevWords] the previous words as HeliBoard's NgramContext gives them (the newest last: the token before the Space). Never blocks.
     */
    @JvmStatic fun stateChanged(typed: CharSequence?, prevWords: Array<String>?) {
        val id = synchronized(lock) { ready = null; expected = null; state.incrementAndGet() }
        try {
            if (typed == null || !active()) return
            val t = typed.toString()
            if (!eligibleString(t)) return
            val taps = VbCollect.composingTapsWhy(t).first ?: return
            if (taps.isEmpty()) return
            val prev = VbCollect.previousForJoin() ?: return
            if (!eligibleString(prev.word) || prev.taps.size + 1 + taps.size > MAX_TAPS) return
            if (isBlocked("${prev.word} $t".lowercase())) return
            val g = taps[0].geometry
            if (taps.any { it.geometry.profile != g.profile } || prev.taps.any { it.geometry.profile != g.profile } || prev.sep.geometry.profile != g.profile) return
            // the context of the first token: the words before it (NgramContext's newest word is the first token itself)
            if (prevWords == null || prevWords.isEmpty()) return
            val ctx0 = LiveDecoder.contextFrom(prevWords)
            if (ctx0.isEmpty() || ctx0.last() != prev.word.lowercase().replace('’', '\'')) return
            val context = LiveDecoder.contextFrom(prevWords.copyOfRange(0, prevWords.size - 1))
            expected = t
            pending.set(Request(id, t, taps, prev, context, g))
            runner(Runnable { runPending() })
        } catch (_: Throwable) {}
    }

    private fun isBlocked(pair: String): Boolean = synchronized(blocked) { pair in blocked || pair in blockedHere }

    private fun runPending() {
        val r = pending.getAndSet(null) ?: return
        if (r.stateId != state.get()) return
        try {
            val t0 = System.nanoTime()
            val out = compute(r) ?: return
            Timing.record("stray_join", (System.nanoTime() - t0) / 1e6f, r.taps.size + r.prev.taps.size)
            synchronized(lock) { if (r.stateId == state.get()) ready = out }
        } catch (_: Throwable) {
            Timing.record("stray_join_failed", 0f, 1)
        }
    }

    private fun computeLive(r: Request): Ready? {
        val st = DecoderShadow.liveState(r.geometry) ?: return null
        val res = LiveDecoder.decodeJoin(st, r.prev, r.typed, r.taps, r.context) ?: return null
        return Ready(r.stateId, r.typed.lowercase(), r.taps, r.prev.word, res)
    }

    private fun current(typed: String): Ready? {
        val r = ready ?: return null
        if (r.stateId != state.get() || r.typed != typed.lowercase()) return null
        return if (r.taps === VbCollect.composingTapsWhy(typed).first) r else null
    }

    /**
     * At the commit of [typed] as [chosen] (the corrector's choice for it, already decided): the joined word to commit instead of the previous token, its
     * Space and [chosen], or null. [textBefore] is the editor's text in front of the composing word: it must end with the previous token and one Space.
     * The case of the joined word follows the previous token (a capital at a sentence start stays).
     */
    @JvmStatic fun atCommit(typed: String, chosen: String?, textBefore: CharSequence?): String? {
        try {
            if (!active()) return null
            val r = current(typed)
            if (r == null) { if (expected == typed) VbCollect.countOnly(C_NOT_READY); return null }
            val jr = r.result
            val text = jr.text ?: return null
            VbCollect.countOnly(C_CHECKED)
            if (!jr.join) return null
            if (chosen != null && chosen.contains(' ')) return null
            if (textBefore == null || !textBefore.toString().endsWith(r.prevWord + " ")) return null
            val pair = "${r.prevWord} $typed"
            if (isBlocked(pair.lowercase())) { VbCollect.countOnly(C_BLOCKED); return null }
            val out = caseLike(r.prevWord, typed, text)
            lastJoin = Pair(pair, out); lastPrefix = r.prevWord.length + 1
            VbCollect.countOnly(C_JOINED)
            VbCollect.countOnly(C_JOINED_BY + when (jr.kind) { JoinResult.REMOVED -> "removed"; JoinResult.LETTER -> "letter"; else -> "other" })
            return out
        } catch (_: Throwable) { return null }
    }

    @Volatile private var lastPrefix = 0
    /** characters in front of the composing word that the last join of [atCommit] replaces (the previous token and its Space) */
    @JvmStatic fun lastPrefixLength(): Int = lastPrefix


    /** [joined] in the case of the pair: all capitals if both tokens were, a first capital if the first token had one */
    fun caseLike(first: String, second: String, joined: String): String {
        val letters = (first + second).filter { it.isLetter() }
        if (letters.length > 1 && letters.all { it.isUpperCase() }) return joined.uppercase()
        return if (first.firstOrNull()?.isUpperCase() == true) joined.replaceFirstChar { it.uppercaseChar() } else joined
    }

    /** the commit of [chosen] for [typed] was the join of the last [atCommit] (for the correction kind of the scorecard) */
    @JvmStatic fun isJoin(typed: String, chosen: String): Boolean = lastJoin?.let { it.second == chosen && it.first.endsWith(" $typed") } == true

    /** The user restored the two tokens [pair] ("first second") over a join (the strip after Backspace re-opened the word): blocked for the session. */
    @JvmStatic fun onRestore(pair: String) {
        lastJoin = null
        VbCollect.countOnly(C_RESTORED)
        VbCollect.countArm("restored.strayspace")
        synchronized(blocked) {
            if (!dev.vibeboard.collect.Keep.allowed()) { blockedHere.add(pair.lowercase()); return }
            blocked.remove(pair.lowercase()); blocked.add(pair.lowercase())
            while (blocked.size > BLOCK_MAX) blocked.remove(blocked.first())
        }
    }

    @JvmStatic fun resetForTest() { forget(); enabled = DEFAULT; compute = ::computeLive; runner = { executor.execute(it) }; synchronized(blocked) { blockedHere.clear() } }

    private const val MAX_TAPS = 24
}
