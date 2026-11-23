// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.CaseUtil
import dev.vibeboard.engine.decode.DecodeResult
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/**
 * Missing-space repair (setting [PREF]; docs/engine-decoder.md, section "Missing-space repair"). A tap meant for the space bar that lands on a letter
 * (typically a bottom-row letter just above the bar) glues two words together: "hellobworld". The keyboard's own corrector rarely splits such a token.
 * With that corrector acting (the decoder switch off), this feature commits the decoder's two-word reading instead, like an autocorrection, when that
 * reading beats both the typed string and the keyboard's own choice by [MARGIN] nats of the decoder's score.
 *
 * Timing: nothing is computed on the typing path. Every input event moves the composing state on ([stateChanged], main thread, after the event); a job
 * on its own thread decodes the composing word with the live decoder ([LiveDecoder.decodeForRepair]) and publishes the result for that state. The
 * suggestions ([inSuggest], suggestion thread) and the commit ([atCommit], main thread) only read it: a result for an older state, or none yet, means
 * the keyboard's own decision stands.
 *
 * Shown and undone like an autocorrection: the two words are the middle suggestion when the result is ready before the strip is computed, the commit
 * flashes the correction, and Backspace right after the commit restores the typed string ([revertsOnBackspace]). A restore counts against the split
 * ([onRevert]): the same typed string is not split again in this session, and with "learn restored words" on the typed string becomes a word of the
 * user's dictionaries, which the decoder then keeps (a typed string the user's dictionaries know is never split). A restored word that is re-opened is
 * a resumed word, which the repair never touches.
 *
 * Never in password, incognito, no-learning, e-mail or address fields (only where taps are collected: [VbCollect.collecting]), for gestures, resumed
 * words, a cursor inside the word, digits, or where an explicit replacement (text replacement, automatic I, learned correction, whitelist) stands.
 * Numbers only leave the device: counters spacefix.* in the export, and the marker "space-split" in the debug correction log.
 */
object SpaceRepair {
    const val PREF = "vb_repair_missing_spaces"
    const val DEFAULT = true
    /** nats of the decoder's combined score (lm + alpha x touch) by which the two-word reading must beat the typed string and the keyboard's choice. In the simulation
     * (docs section "Missing-space repair") 10 keeps nearly all the recoveries of a margin of 0 with far fewer false splits. */
    const val MARGIN = 10.0
    /** a hidden space needs a letter on each side */
    const val MIN_TAPS = 3
    private const val BLOCK_MAX = 64

    const val C_PROPOSED = "spacefix.proposed"     // the strip showed a split as the autocorrection
    const val C_SPLIT = "spacefix.split"           // a split was committed
    const val C_RESTORED = "spacefix.restored"     // the user restored the typed string over a split
    const val C_NOT_READY = "spacefix.not_ready"   // at a commit, no decode for this exact word and its taps yet: nothing done
    const val C_BLOCKED = "spacefix.blocked"       // a split was not made because the user had restored this string before

    /** the setting and the decoder switch (read at every field start); the repair acts only with the switch off */
    @Volatile @JvmField var enabled = DEFAULT
    @Volatile @JvmField var decoderOn = false
    /** in play now: the setting, the keyboard's own corrector acting, a field whose taps are collected */
    @JvmStatic fun active(): Boolean = enabled && !decoderOn && VbCollect.collecting()

    class Request(val stateId: Long, val typed: String, val taps: List<Tap>, val context: List<String>, val geometry: KeyGeometry)
    /** the decode of one composing state: [typed] lower case, [taps] the snapshot it was made from, [userKnown] the typed string is a word of the user's dictionaries */
    class Ready(val stateId: Long, val typed: String, val taps: List<Tap>, val result: DecodeResult, val userKnown: Boolean)
    /** what the suggestions decided for a word: the keyboard's own choice, whether an explicit replacement stands, the split shown (cased) */
    private class Note(val stateId: Long, val typed: String, val stock: String?, val explicit: Boolean, val split: String?)

    private val state = AtomicLong()
    private val lock = Any()
    @Volatile private var ready: Ready? = null
    @Volatile private var note: Note? = null
    private val pending = AtomicReference<Request?>()
    private val executor by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "vb-space-repair").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } } }
    /** decodes a request (any thread); replaced by tests */
    @Volatile var compute: (Request) -> Ready? = ::computeLive
    /** runs a job; replaced by tests (at once, or never) */
    @Volatile var runner: (Runnable) -> Unit = { executor.execute(it) }

    /** typed strings (lower case) the user restored over a split, newest last: memory only, never stored */
    private val blocked = LinkedHashSet<String>()
    /** the last split committed: (typed string, committed two words), for Backspace and the restore */
    @Volatile private var lastSplit: Pair<String, String>? = null

    /** Something changed the text or the cursor outside the typing path (a pick, a cursor move, a field change): no result is current any more. */
    @JvmStatic fun invalidate() { synchronized(lock) { state.incrementAndGet(); ready = null } }
    /** "Erase collected data", or the end of the service: everything held is dropped. */
    @JvmStatic fun forget() { invalidate(); pending.set(null); note = null; lastSplit = null; synchronized(blocked) { blocked.clear() } }

    /**
     * Main thread, after every input event: the composing word is now [typed] (null: no word, a gesture, a resumed word or a cursor inside the word) and
     * [prevWords] the previous words as HeliBoard's NgramContext gives them. Starts the decode for the new state; never blocks.
     */
    @JvmStatic fun stateChanged(typed: CharSequence?, prevWords: Array<String>?) {
        val id = synchronized(lock) { ready = null; state.incrementAndGet() }
        try {
            if (typed == null || !active()) return
            val t = typed.toString()
            if (!eligibleString(t)) return
            val taps = VbCollect.composingTapsWhy(t).first ?: return
            if (taps.size < MIN_TAPS) return
            val g = taps[0].geometry
            if (taps.any { it.geometry.profile != g.profile }) return
            val context = if (prevWords == null) emptyList() else LiveDecoder.contextFrom(prevWords)
            pending.set(Request(id, t, taps, context, g))
            runner(Runnable { runPending() })
        } catch (_: Throwable) {}
    }

    /** letters (and apostrophes) only, at least [MIN_TAPS], not mostly capitals unless all capitals */
    fun eligibleString(t: String): Boolean {
        if (t.length < MIN_TAPS || !t.all { it.isLetter() || it == '\'' || it == '’' }) return false
        val caps = t.count { it.isUpperCase() }
        return caps <= 1 || caps == t.count { it.isLetter() }
    }

    private fun runPending() {
        val r = pending.getAndSet(null) ?: return
        if (r.stateId != state.get()) return          // a newer state exists: its own job follows
        try {
            val t0 = System.nanoTime()
            val out = compute(r) ?: return
            Timing.record("space_repair", (System.nanoTime() - t0) / 1e6f, r.taps.size)
            // checked and set under the lock that every new state takes: a state that has moved on never gets this result
            synchronized(lock) { if (r.stateId == state.get()) ready = out }
        } catch (_: Throwable) {
            Timing.record("space_repair_failed", 0f, 1)
        }
    }

    private fun computeLive(r: Request): Ready? {
        val st = DecoderShadow.liveState(r.geometry) ?: return null
        val (res, userKnown) = LiveDecoder.decodeForRepair(st, r.typed, r.taps, r.context) ?: return null
        return Ready(r.stateId, r.typed.lowercase(), r.taps, res, userKnown)
    }

    /** the result for the composing word [typed] if it is for the current state and exactly these taps */
    private fun current(typed: String): Ready? {
        val r = ready ?: return null
        if (r.stateId != state.get() || r.typed != typed.lowercase()) return null
        return if (r.taps === VbCollect.composingTapsWhy(typed).first) r else null
    }

    /**
     * The rule: the best two-word reading of [r] if its score beats that of the typed string and that of the keyboard's own choice [stock] (null or the
     * typed string: it keeps the typed string) by more than [margin]; null otherwise. A choice the decoder did not rank is stood in for by its best
     * one-word reading (the keyboard's choice is then at most that good by the decoder's measure).
     */
    fun choose(r: DecodeResult, stock: String?, margin: Double = MARGIN): String? {
        val best2 = r.ranked.firstOrNull { it.words == 2 } ?: return null
        val lit = r.ranked.firstOrNull { it.isLiteral } ?: return null
        var ref = lit.score
        val s = stock?.lowercase()?.replace('’', '\'')
        if (s != null && s != r.literal) {
            val h = r.ranked.firstOrNull { it.text == s } ?: r.ranked.firstOrNull { !it.isLiteral && it.words == 1 }
            if (h != null) ref = max(ref, h.score)
        }
        return if (best2.score - ref > margin) best2.text else null
    }

    /** [split] (lower case, two words) in the capitals of [typed] (a capital first letter, or all capitals), with the automatic I forms where they apply */
    fun cased(typed: String, split: String, autoI: Boolean): String =
        dev.vibeboard.typing.VbDecoderStrip.decoderWord(CaseUtil.apply(typed, split), autoI)

    private fun isBlocked(typed: String) = synchronized(blocked) { blocked.contains(typed.lowercase()) }

    private fun decision(typed: String, stock: String?, autoI: Boolean, count: Boolean): String? {
        val r = current(typed) ?: return null
        if (r.userKnown) return null
        val s = choose(r.result, stock) ?: return null
        if (isBlocked(typed)) { if (count) VbCollect.countOnly(C_BLOCKED); return null }
        return cased(typed, s, autoI)
    }

    /**
     * Suggest (suggestion thread), the setting on, the decoder switch off and the word one the decoder could decide: the split to show and commit for
     * [typed], or null. [stock] the keyboard's own autocorrection (null: none), [explicit] an explicit replacement stands. Reads only.
     */
    @JvmStatic fun inSuggest(typed: String, stock: String?, explicit: Boolean, autoI: Boolean): String? {
        val id = state.get()
        val split = try { if (explicit) null else decision(typed, stock, autoI, false)?.takeUnless { blockedByUser(typed, it) } } catch (_: Throwable) { null }
        note = Note(id, typed, stock, explicit, split)
        if (split != null) VbCollect.countOnly(C_PROPOSED)
        return split
    }

    /** Suggest computed the word without the repair (setting off, not eligible): the commit must not split it either. */
    @JvmStatic fun noteNone(typed: String) { note = Note(state.get(), typed, null, true, null) }

    /** the user blocked turning [typed] into these two words on the review screen, or protected [typed] (dev.vibeboard.typing.LearnedCorrections.blocks) */
    private fun blockedByUser(typed: String, split: String, count: Boolean = true): Boolean =
        if (count) dev.vibeboard.typing.LearnedCorrections.blocks(typed, split, "space") else dev.vibeboard.typing.LearnedCorrections.isBlockedQuiet(typed, split)

    /**
     * InputLogic, when the composing word [typed] is committed by a separator with autocorrection on (main thread; reads only): the two words to commit
     * instead of [autoCorrection] (what the keyboard would commit; null: the typed string), or null to leave the keyboard's decision.
     */
    @JvmStatic fun atCommit(typed: String, autoCorrection: String?, autoI: Boolean): String? {
        try {
            if (!active() || !eligibleString(typed)) return null
            val n = note?.takeIf { it.typed == typed && it.stateId == state.get() }
            if (n != null && n.explicit) return null
            val out = if (n?.split != null && n.split == autoCorrection) n.split else {
                if (current(typed) == null) {
                    if ((VbCollect.composingTapsWhy(typed).first?.size ?: 0) >= MIN_TAPS) VbCollect.countOnly(C_NOT_READY)
                    return null
                }
                decision(typed, n?.stock ?: autoCorrection, autoI, true)?.takeUnless { blockedByUser(typed, it, count = false) } ?: return null
            }
            lastSplit = Pair(typed, out)
            VbCollect.countOnly(C_SPLIT)
            VbCollect.spaceSplitCommitted()
            return out
        } catch (_: Throwable) { return null }
    }

    /** Backspace right after a commit of [typed] as [committed]: true if that commit was a split of this repair (Backspace then restores the typed string). */
    @JvmStatic fun revertsOnBackspace(typed: CharSequence?, committed: CharSequence?): Boolean {
        val l = lastSplit ?: return false
        return typed != null && committed != null && l.first == typed.toString() && l.second == committed.toString()
    }

    /** HeliBoard restored [typed] over the committed [committed]: if that was a split of this repair, it counts against it. */
    @JvmStatic fun onRevert(typed: String, committed: String) {
        val l = lastSplit ?: return
        if (l.first != typed || l.second != committed) return
        lastSplit = null
        VbCollect.countOnly(C_RESTORED)
        synchronized(blocked) {
            blocked.remove(typed.lowercase()); blocked.add(typed.lowercase())
            while (blocked.size > BLOCK_MAX) blocked.remove(blocked.first())
        }
    }

    /** tests */
    fun latest(): Ready? = ready
    fun resetForTest() {
        forget(); state.set(0); compute = ::computeLive; runner = { executor.execute(it) }; enabled = DEFAULT; decoderOn = false
    }
}
