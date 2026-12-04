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
    /** a decode on the main thread found the decoder's lock held by the worker: the join attempt was dropped instead of waiting */
    const val C_BUSY_DROPPED = "strayspace.busy_dropped"
    /** a second Space right after a token's Space: checked with a result, the token's Space tap made its last letter, that restored from the strip */
    const val C_END_CHECKED = "strayspace.end_checked"
    const val C_END_JOINED = "strayspace.end_joined"
    const val C_END_RESTORED = "strayspace.end_restored"
    /** the word-end reading was not ready at the second Space and was decoded there */
    const val C_END_INLINE = "strayspace.end_inline"
    /** the Space tap of the request was older than the token's last letter (not its Space), or changed before the second Space (decoded again) */
    const val C_END_SEP_STALE = "strayspace.end_sep_stale"
    const val C_END_SEP_CHANGED = "strayspace.end_sep_changed"
    /** + neg, 0_5, 5_10, 10up: the word-end reading's lead at the second Space (nats), whatever was decided */
    const val C_END_LEAD = "strayspace.end_lead."
    /** pairs the decoder considered (a joinable previous token and a decode at the commit), joined or not */
    const val C_CHECKED = "strayspace.checked"
    /**
     * Schema 36: where the one-word reading's lead (nats over the two-word reading) stood for every pair or word end that was decoded, by what decided it:
     * "strayspace.lead.VARIANT.BLOCKER.FIRST.BUCKET". VARIANT: mid (a Space tap inside a word, two tokens) or end (a second Space after a token's Space);
     * BLOCKER: joined, margin (a reading, its lead at or under the margin), noreading (no one-word reading found), other (a reading that passed but the
     * commit refused it: a Space inside the chosen word, the text in front is not the token and a Space, blocked by a restore); FIRST: t (the first token
     * was committed as typed) or c (it was corrected, so its committed word is not its taps' letters); BUCKET: see [leadBucket]. Numbers only.
     */
    const val C_LEAD = "strayspace.lead."

    /** the lead in nats as a bucket name: none (no reading), m20 (below -20), m10, m5, m2, m0 (-2 to 0), p2 (0 to 2), p5, p10 (5 to 10), p10up */
    fun leadBucket(lead: Double): String = when {
        lead.isNaN() || lead == Double.NEGATIVE_INFINITY -> "none"
        lead < -20 -> "m20"; lead < -10 -> "m10"; lead < -5 -> "m5"; lead < -2 -> "m2"; lead < 0 -> "m0"
        lead < 2 -> "p2"; lead < 5 -> "p5"; lead < 10 -> "p10"; else -> "p10up"
    }

    /** one pair or word end decoded and decided: [variant] mid|end, [blocker] joined|margin|noreading|other, [corrected] the first token was committed as another word */
    private fun noteLead(variant: String, blocker: String, lead: Double, corrected: Boolean) {
        VbCollect.countOnly("$C_LEAD$variant.$blocker.${if (corrected) "c" else "t"}.${leadBucket(lead)}")
    }

    /** the first token was committed as another word than the letters of its taps */
    private fun firstCorrected(prev: Collector.PrevWord): Boolean {
        val letters = String(CharArray(prev.taps.size) { Character.toLowerCase(prev.taps[it].code.toChar()) })
        return prev.word.lowercase().replace('’', '\'') != letters
    }

    @Volatile @JvmField var enabled = DEFAULT
    /** in play now: the setting and a field where the machinery runs (also private fields, where nothing is kept) */
    @JvmStatic fun active(): Boolean = enabled && VbCollect.machinery()

    class Request(val stateId: Long, val typed: String, val taps: List<Tap>, val prev: Collector.PrevWord, val context: List<String>, val geometry: KeyGeometry)
    class Ready(val stateId: Long, val typed: String, val taps: List<Tap>, val prevWord: String, val result: JoinResult, val prevSep: Tap? = null,
                /** the first token was committed as another word than its taps spell (computed with the request, numbers only) */ val corrected: Boolean = false)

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
    /** the join reading computed for the composing word [typed] (read by the decision inspector; null: none yet) */
    @JvmStatic fun readyFor(typed: String): JoinResult? = synchronized(lock) { ready?.takeIf { it.typed == typed }?.result }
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
            if (!active()) return
            if (typed == null || typed.isEmpty()) { endState(id, prevWords); return }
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

    /** no composing word: if the last token was ended by a Space tap, its reading with that tap as its last letter, for a second Space ([atSecondSpace]) */
    private fun endState(id: Long, prevWords: Array<String>?) {
        val prev = VbCollect.previousForJoin() ?: return
        if (prev.sep.downMs < prev.taps.last().downMs) { VbCollect.countOnly(C_END_SEP_STALE); return }   // not the Space that ended this token
        if (!eligibleString(prev.word) || prev.taps.size + 1 > MAX_TAPS || isBlocked("${prev.word}  ".lowercase())) return
        val g = prev.sep.geometry
        if (prev.taps.any { it.geometry.profile != g.profile }) return
        if (prevWords == null || prevWords.isEmpty()) return
        val ctx0 = LiveDecoder.contextFrom(prevWords)
        if (ctx0.isEmpty() || ctx0.last() != prev.word.lowercase().replace('\u2019', '\'')) return
        val context = LiveDecoder.contextFrom(prevWords.copyOfRange(0, prevWords.size - 1))
        expected = ""
        val req = Request(id, "", emptyList(), prev, context, g)
        lastEndRequest = req
        pending.set(req)
        runner(Runnable { runPending() })
    }

    /** the newest word-end request: computed at the second Space itself if its result is not there yet (a fast second Space) */
    @Volatile private var lastEndRequest: Request? = null

    /**
     * A Space typed right after the Space that ended the previous token, before the double-space period acts: the word with that first Space tap as its
     * last letter if it wins by [LiveDecoder.END_MARGIN] (cased like the token), else null. [textBefore]: the editor's text before the cursor, which must
     * end with the token and exactly one Space. The caller replaces the token and its Space with the word and one Space ([lastPrefixLength] characters).
     */
    @JvmStatic fun atSecondSpace(textBefore: CharSequence?): String? {
        try {
            if (!active() || textBefore == null) return null
            var r = ready
            if (r == null || r.stateId != state.get() || r.typed.isNotEmpty()) {
                // not there yet (the second Space came fast, or the decoder was busy): decoded here, once, on the main thread (a few ms; if the decoder is busy the attempt is dropped, [C_BUSY_DROPPED])
                val q = lastEndRequest
                if (expected != "" || q == null || q.stateId != state.get()) return null
                VbCollect.countOnly(C_END_INLINE)
                r = compute(q) ?: return null
            }
            // the token and the Space tap that ended it as the collector has them now: a tap linked after the request makes the result stale
            val now = VbCollect.previousForJoin()
            if (now != null && r.typed.isEmpty() && (now.sep !== r.prevSep || now.word != r.prevWord)) {
                val q = lastEndRequest
                VbCollect.countOnly(C_END_SEP_CHANGED)
                if (q != null && now.sep.downMs >= now.taps.last().downMs) r = compute(Request(q.stateId, "", emptyList(), now, q.context, now.sep.geometry)) ?: return null
            }
            val jr = r.result
            val text = jr.text
            if (text == null) { noteLead("end", "noreading", Double.NEGATIVE_INFINITY, r.corrected); return null }
            VbCollect.countOnly(C_END_LEAD + when { jr.lead < 0 -> "neg"; jr.lead < 5 -> "0_5"; jr.lead < 10 -> "5_10"; else -> "10up" })
            val tb = textBefore.toString()
            if (!tb.endsWith(r.prevWord + " ") || tb.endsWith("  ")
                || (tb.length > r.prevWord.length + 1 && !tb[tb.length - r.prevWord.length - 2].isWhitespace())) { noteLead("end", "other", jr.lead, r.corrected); return null }
            VbCollect.countOnly(C_END_CHECKED)
            if (!jr.join) { noteLead("end", "margin", jr.lead, r.corrected); return null }
            if (isBlocked("${r.prevWord}  ".lowercase())) { VbCollect.countOnly(C_BLOCKED); noteLead("end", "other", jr.lead, r.corrected); return null }
            noteLead("end", "joined", jr.lead, r.corrected)
            val out = caseLike(r.prevWord, "", text)
            lastJoin = Pair("${r.prevWord}  ", out); lastPrefix = r.prevWord.length + 1; lastEnd = Pair(r.prevWord, out)
            VbCollect.countOnly(C_END_JOINED)
            try { dev.vibeboard.auto.AutoSettings.onDuelCase(dev.vibeboard.auto.AutoSettings.K_STRAY) } catch (_: Throwable) {}
            VbCollect.countArm("corr.strayspace")
            return out
        } catch (_: Throwable) { return null }
    }

    /** the last word made by [atSecondSpace]: (the token as it was, the word) */
    @Volatile private var lastEnd: Pair<String, String>? = null

    /** The user restored the token [typed] over a word made at a second Space (the strip after Backspace re-opened it): blocked for the session. */
    @JvmStatic fun onEndRestore(typed: String) {
        lastEnd = null
        VbCollect.countOnly(C_END_RESTORED)
        try { dev.vibeboard.auto.AutoSettings.onDuelRestored(dev.vibeboard.auto.AutoSettings.K_STRAY) } catch (_: Throwable) {}
        VbCollect.countArm("restored.strayspace")
        synchronized(blocked) {
            val k = "$typed  ".lowercase()
            if (!dev.vibeboard.collect.Keep.allowed()) { blockedHere.add(k); return }
            blocked.remove(k); blocked.add(k)
            while (blocked.size > BLOCK_MAX) blocked.remove(blocked.first())
        }
    }

    private fun isBlocked(pair: String): Boolean = synchronized(blocked) { pair in blocked || pair in blockedHere }

    private fun runPending() {
        val r = pending.getAndSet(null) ?: return
        if (r.stateId != state.get()) return
        val cpu0 = dev.vibeboard.collect.Cpu.begin()
        try {
            val t0 = System.nanoTime()
            val got = try { compute(r) } finally { dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.STRAY_JOIN, cpu0) }
            val out = got ?: return
            Timing.record("stray_join", (System.nanoTime() - t0) / 1e6f, r.taps.size + r.prev.taps.size)
            synchronized(lock) { if (r.stateId == state.get()) ready = out }
        } catch (_: Throwable) {
            Timing.record("stray_join_failed", 0f, 1)
        }
    }

    private fun computeLive(r: Request): Ready? {
        val st = DecoderShadow.liveState(r.geometry) ?: return null
        if (r.typed.isEmpty()) return LiveDecoder.decodeLetterEnd(st, r.prev, r.context)?.let { Ready(r.stateId, "", r.taps, r.prev.word, it, r.prev.sep, firstCorrected(r.prev)) }
        val res = LiveDecoder.decodeJoin(st, r.prev, r.typed, r.taps, r.context) ?: return null
        return Ready(r.stateId, r.typed.lowercase(), r.taps, r.prev.word, res, null, firstCorrected(r.prev))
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
            val text = jr.text
            if (text == null) { noteLead("mid", "noreading", Double.NEGATIVE_INFINITY, r.corrected); return null }
            VbCollect.countOnly(C_CHECKED)
            if (!jr.join) { noteLead("mid", "margin", jr.lead, r.corrected); return null }
            if (chosen != null && chosen.contains(' ')) { noteLead("mid", "other", jr.lead, r.corrected); return null }
            if (textBefore == null || !textBefore.toString().endsWith(r.prevWord + " ")) { noteLead("mid", "other", jr.lead, r.corrected); return null }
            val pair = "${r.prevWord} $typed"
            if (isBlocked(pair.lowercase())) { VbCollect.countOnly(C_BLOCKED); noteLead("mid", "other", jr.lead, r.corrected); return null }
            noteLead("mid", "joined", jr.lead, r.corrected)
            val out = caseLike(r.prevWord, typed, text)
            lastJoin = Pair(pair, out); lastPrefix = r.prevWord.length + 1
            VbCollect.countOnly(C_JOINED)
            try { dev.vibeboard.auto.AutoSettings.onDuelCase(dev.vibeboard.auto.AutoSettings.K_STRAY) } catch (_: Throwable) {}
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
        try { dev.vibeboard.auto.AutoSettings.onDuelRestored(dev.vibeboard.auto.AutoSettings.K_STRAY) } catch (_: Throwable) {}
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
