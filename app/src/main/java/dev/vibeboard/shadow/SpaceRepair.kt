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

/**
 * Missing spaces (setting [PREF]; docs/engine-decoder.md, sections "Missing-space repair" and "One to four words in one search"). The decoder reads the taps
 * of a token as one to four words in one search: a word boundary is a tap meant for the space bar that landed on a letter ("hellobworld") or a space that was
 * never tapped ("helloworld"), and one-word and multi-word readings compete under the decoder's own decision rule. With the keyboard's own corrector acting
 * (the decoder switch off), this feature commits the decoder's decision when that decision is a multi-word reading, exactly like an autocorrection; with the
 * decoder acting, multi-word readings are simply part of its decision and this object does nothing.
 *
 * Timing: nothing is computed on the typing path. Every input event moves the composing state on ([stateChanged], main thread, after the event); a job
 * on its own thread decodes the composing word with the live decoder ([LiveDecoder.decodeForRepair]) and publishes the result for that state. The
 * suggestions ([inSuggest], suggestion thread) and the commit ([atCommit], main thread) only read it: a result for an older state, or none yet, means
 * the keyboard's own decision stands.
 *
 * Shown, committed and undone like any autocorrection: the words are the middle suggestion when the result is ready before the strip is computed, the
 * commit flashes the correction, and the typed string is restored through the strip (the word memory offers it when the user goes back to the split, see
 * dev.vibeboard.typing.WordMemory); Backspace has no special meaning. A restore protects the typed string ([onRestore]): it is not split again in this
 * session, and with "learn restored words" on it becomes a word of the user's dictionaries, which the decoder then keeps (a typed string the user's
 * dictionaries know is never split). A plausible split that the rule does not take is offered in the strip ([offerFor]).
 *
 * Never in password, e-mail or address fields (only where the machinery runs: [VbCollect.machinery]; in private fields nothing is kept), for gestures, resumed
 * words, a cursor inside the word, digits, or where an explicit replacement (text replacement, automatic I, learned correction, whitelist) stands.
 * Numbers only leave the device: counters spacefix.* in the export, the decoder element's `segment` row, and in the debug correction log the marker
 * "space-split" with the reading's word count and boundary kinds.
 *
 * Who splits is counted apart (the scorecard's "corr spacefix" counts both): with the keyboard's own autocorrection acting, this repair splits ([atCommit]:
 * spacefix.split, .split.KIND, .split_3plus, .split_omitted); with the decoder acting, its multi-word reading is part of its decision and the commit is noted
 * by [noteDecoderSplit]: spacefix.decoder_split, .decoder_split.KIND, .decoder_split_3plus. KIND is tap, omit or mixed ([kindOf]).
 */
object SpaceRepair {
    const val PREF = "vb_repair_missing_spaces"
    const val DEFAULT = true
    /** a hidden space needs a letter on each side */
    const val MIN_TAPS = 3
    /** a multi-word reading the rule does not take is offered in the strip if it is among the decoder's best this many readings */
    const val OFFER_RANK = 3
    private const val BLOCK_MAX = 64

    const val C_PROPOSED = "spacefix.proposed"     // the strip showed a split as the autocorrection
    const val C_SPLIT = "spacefix.split"           // a split was committed
    const val C_RESTORED = "spacefix.restored"     // the user restored the typed string over a split (through the strip)
    const val C_NOT_READY = "spacefix.not_ready"   // at a commit, no decode for this exact word and its taps yet: nothing done
    const val C_BLOCKED = "spacefix.blocked"       // a split was not made because the user had restored this string before
    const val C_OFFERED = "spacefix.offered"       // the strip offered a split that the rule did not take
    const val C_SPLIT3 = "spacefix.split_3plus"    // a committed split of three or more words
    const val C_SPLIT_OMIT = "spacefix.split_omitted"  // a committed split with at least one space that was never tapped
    /** by the kind of its boundaries ([kindOf]): spacefix.split.tap / .omit / .mixed (the repair), spacefix.decoder_split.* (the decoder acting), spacefix.restored.* (either) */
    const val C_SPLIT_BY = "spacefix.split."
    const val C_DECODER_SPLIT_BY = "spacefix.decoder_split."
    /** a committed split made by the acting decoder (all kinds); spacefix.split counts only the repair of the keyboard's own autocorrection */
    const val C_DECODER_SPLIT = "spacefix.decoder_split"
    const val C_DECODER_SPLIT3 = "spacefix.decoder_split_3plus"
    const val C_RESTORED_BY = "spacefix.restored."

    /** the setting and the decoder switch (read at every field start); the repair acts only with the switch off */
    @Volatile @JvmField var enabled = DEFAULT
    @Volatile @JvmField var decoderOn = false
    /** in play now: the setting, the keyboard's own corrector acting, a field where the machinery runs (also private fields, where nothing is kept) */
    @JvmStatic fun active(): Boolean = enabled && !decoderOn && VbCollect.machinery()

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
    /** the boundary kinds of recent splits by typed string (lower case), whichever corrector made them, for the restore counters: memory only, never stored */
    private val recent = LinkedHashMap<String, String>()
    /** what [blocked] and [recent] would hold for a private field: the same use inside that field, dropped when it ends ([fieldEnded]) */
    private val blockedHere = LinkedHashSet<String>()
    /** the last split committed: (typed string, committed words), for the correction kind of the commit; memory only */
    @Volatile private var lastSplit: Pair<String, String>? = null
    /** the last split the acting decoder committed (see [noteDecoderSplit]); memory only */
    @Volatile private var decoderSplit: Pair<String, String>? = null

    /** Something changed the text or the cursor outside the typing path (a pick, a cursor move, a field change): no result is current any more. */
    @JvmStatic fun invalidate() { synchronized(lock) { state.incrementAndGet(); ready = null } }
    /** "Erase collected data", or the end of the service: everything held is dropped. */
    @JvmStatic fun forget() { invalidate(); pending.set(null); note = null; lastSplit = null; decoderSplit = null; synchronized(blocked) { blocked.clear(); recent.clear() } }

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
     * The rule: the decoder's own decision for [r] if it is a reading as two or more words, null otherwise. It is the decision the decoder takes when it acts:
     * the best reading, one word or several, replaces the typed string if it beats it by the decoder's margin for the typed string's class. That reading
     * beats every one-word reading the decoder ranked, so it beats the keyboard's own choice wherever the decoder can score that choice; a choice the
     * decoder did not rank is one it found less likely than its own candidates. Null as well when the keyboard's own choice [stock] is already that
     * reading (nothing to do).
     */
    fun choose(r: DecodeResult, stock: String?): String? {
        val out = r.output.takeIf { it.contains(' ') } ?: return null
        return if (stock?.lowercase()?.replace('’', '\'') == out) null else out
    }

    /** a multi-word reading worth offering in the strip although the rule does not take it: among the decoder's [OFFER_RANK] best readings; null otherwise */
    fun offer(r: DecodeResult): String? {
        if (choose(r, null) != null) return null
        val b = r.bestMulti ?: return null
        return if (r.ranked.indexOf(b) < OFFER_RANK) b.text else null
    }

    /** [split] (lower case, two or more words) in the capitals of [typed] (a capital first letter, or all capitals), with the automatic I forms where they apply */
    fun cased(typed: String, split: String, autoI: Boolean): String =
        dev.vibeboard.typing.VbDecoderStrip.decoderWord(CaseUtil.apply(typed, split), autoI)

    private fun isBlocked(typed: String) = synchronized(blocked) { blocked.contains(typed.lowercase()) || blockedHere.contains(typed.lowercase()) }

    /** A field ended or started: what a private field remembered is gone ([dev.vibeboard.collect.Keep]). */
    @JvmStatic fun fieldEnded() { synchronized(blocked) { blockedHere.clear() }; lastSplit = null; decoderSplit = null }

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

    /** Suggest, when [inSuggest] gave no split: a plausible split to offer in the strip (cased), or null. Reads only. */
    @JvmStatic fun offerFor(typed: String, autoI: Boolean): String? = try {
        val r = current(typed)
        if (r == null || r.userKnown || isBlocked(typed)) null
        else offer(r.result)?.let { cased(typed, it, autoI) }?.also { VbCollect.countOnly(C_OFFERED) }
    } catch (_: Throwable) { null }

    /** Suggest computed the word without the repair (setting off, not eligible): the commit must not split it either. */
    @JvmStatic fun noteNone(typed: String) { note = Note(state.get(), typed, null, true, null) }

    /** the user blocked turning [typed] into these two words on the review screen, or protected [typed] (dev.vibeboard.typing.LearnedCorrections.blocks) */
    private fun blockedByUser(typed: String, split: String, count: Boolean = true): Boolean =
        if (count) dev.vibeboard.typing.LearnedCorrections.blocks(typed, split, "space") else dev.vibeboard.typing.LearnedCorrections.isBlockedQuiet(typed, split)

    /**
     * InputLogic, when the composing word [typed] is committed by a separator with autocorrection on (main thread; reads only): the words to commit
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
                val d = decision(typed, n?.stock ?: autoCorrection, autoI, true)?.takeUnless { blockedByUser(typed, it, count = false) }
                if (d == null) { noteLead(typed, n?.stock ?: autoCorrection); return null }
                d
            }
            lastSplit = Pair(typed, out)
            VbCollect.countOnly(C_SPLIT)
            try { dev.vibeboard.auto.AutoSettings.onDuelCase(dev.vibeboard.auto.AutoSettings.K_REPAIR) } catch (_: Throwable) {}   // "Let the keyboard choose": a repair made counts as right until restored
            val h = current(typed)?.result?.ranked?.firstOrNull { it.text == out.lowercase() } ?: current(typed)?.result?.bestMulti
            if (h != null) {
                if (h.words >= 3) VbCollect.countOnly(C_SPLIT3)
                if (h.bounds.contains(dev.vibeboard.engine.decode.Hypothesis.BOUNDARY_OMIT)) VbCollect.countOnly(C_SPLIT_OMIT)
                VbCollect.countOnly(C_SPLIT_BY + kindOf(h.bounds)); remember(typed, h.bounds)
            }
            VbCollect.spaceSplitCommitted(h?.words ?: out.count { it == ' ' } + 1, h?.bounds ?: "")
            return out
        } catch (_: Throwable) { return null }
    }

    /**
     * Schema 36 (numbers only): at a commit of a word with a two-word reading among the decoder's readings that was NOT split, where that reading's score stood
     * against the reading that was kept: "spacefix.lead.BLOCKER.BUCKET" with BLOCKER margin (the kept reading is the decoder's own best: the two-word reading
     * lost on score), known (a word of the user's dictionaries), stock (the keyboard's own autocorrection already is that reading) or other (restored before,
     * blocked on the review screen), and BUCKET as [StrayJoin.leadBucket] (the two-word reading's score minus the kept reading's: negative = it lost by that much).
     */
    private fun noteLead(typed: String, stock: String?) {
        try {
            val r = current(typed) ?: return
            val m = r.result.bestMulti ?: return
            val kept = r.result.ranked.firstOrNull { it.text == r.result.output.lowercase() } ?: r.result.ranked.firstOrNull() ?: return
            val why = when {
                r.userKnown -> "known"
                stock != null && stock.lowercase().replace('’', '\'') == m.text -> "stock"
                isBlocked(typed) -> "other"
                kept === m -> "other"
                else -> "margin"
            }
            VbCollect.countOnly("spacefix.lead.$why.${StrayJoin.leadBucket(m.score - kept.score)}")
        } catch (_: Throwable) {}
    }

    /** whether committing [typed] as [committed] was a split, by this repair or by the acting decoder (the commit's correction kind: the scorecard's "spacefix") */
    @JvmStatic fun isSplit(typed: CharSequence?, committed: CharSequence?): Boolean {
        if (typed == null || committed == null) return false
        val t = typed.toString(); val c = committed.toString()
        return lastSplit.let { it != null && it.first == t && it.second == c } || decoderSplit.let { it != null && it.first == t && it.second == c }
    }

    /**
     * The user restored the typed string [typed] over a split, through the strip (the word memory, dev.vibeboard.typing.WordMemory): it counts against
     * the split, and the same typed string is not split again in this session (memory only). Learning the restored word is the restore's own business.
     */
    @JvmStatic @JvmOverloads fun onRestore(typed: String, scorecard: Boolean = false) {
        lastSplit = null; decoderSplit = null
        VbCollect.countOnly(C_RESTORED)
        PersonalSpaceRate.onRestore(typed)
        if (!decoderOn) try { dev.vibeboard.auto.AutoSettings.onDuelRestored(dev.vibeboard.auto.AutoSettings.K_REPAIR) } catch (_: Throwable) {}   // (a restored split of the decoder's own reading is not this setting's)
        if (scorecard) VbCollect.countArm("restored.spacefix") // the strip path: the collector finds no word of its own to count (the split's words are not one pending word); the Backspace revert is counted there
        synchronized(blocked) { recent[typed.lowercase()] }?.let { VbCollect.countOnly(C_RESTORED_BY + kindOf(it)) }
        synchronized(blocked) {
            if (!dev.vibeboard.collect.Keep.allowed()) { blockedHere.add(typed.lowercase()); return } // a private field: blocked there only, nothing kept
            blocked.remove(typed.lowercase()); blocked.add(typed.lowercase())
            while (blocked.size > BLOCK_MAX) blocked.remove(blocked.first())
        }
    }


    /** "tap" (every boundary a space tap that landed on a letter), "omit" (every boundary a space never tapped), "mixed"; "unknown" for none */
    @JvmStatic fun kindOf(bounds: String): String = when {
        bounds.isEmpty() -> "unknown"
        bounds.all { it == dev.vibeboard.engine.decode.Hypothesis.BOUNDARY_TAP } -> "tap"
        bounds.all { it == dev.vibeboard.engine.decode.Hypothesis.BOUNDARY_OMIT } -> "omit"
        else -> "mixed"
    }

    private fun remember(typed: String, bounds: String) = synchronized(blocked) {
        if (!dev.vibeboard.collect.Keep.allowed()) return@synchronized // nothing remembered from a private field
        recent.remove(typed.lowercase()); recent[typed.lowercase()] = bounds
        while (recent.size > BLOCK_MAX) recent.remove(recent.keys.first())
    }

    /**
     * The decoder, acting, committed [typed] as the words [committed] with the boundary kinds [bounds] (VbCollect.onCommit, every committed split, whether or not a
     * tuning event exists): counted in total, by kind and for three or more words, remembered for the restore counters, and known to [isSplit] so that the
     * commit's correction kind is "spacefix" (the scorecard counts every committed split, whoever made it).
     */
    @JvmStatic fun noteDecoderSplit(typed: String, committed: String, bounds: String) {
        try {
            decoderSplit = Pair(typed, committed)
            VbCollect.countOnly(C_DECODER_SPLIT); VbCollect.countOnly(C_DECODER_SPLIT_BY + kindOf(bounds))
            if (bounds.length + 1 >= 3) VbCollect.countOnly(C_DECODER_SPLIT3)
            remember(typed, bounds)
        } catch (_: Throwable) {}
    }
    /** tests */
    fun latest(): Ready? = ready
    fun resetForTest() {
        forget(); state.set(0); compute = ::computeLive; runner = { executor.execute(it) }; enabled = DEFAULT; decoderOn = false
    }
}
