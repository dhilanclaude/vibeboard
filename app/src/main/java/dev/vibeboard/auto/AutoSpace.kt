// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import dev.vibeboard.auto.AutoRules.ChooserState
import kotlin.math.max

/**
 * The Forgiving space bar (`vb_space_forgiving`) chosen by the keyboard ("Let the keyboard choose", docs/engine-decoder.md, "Automatic settings"). The evidence is counted in shadow, numbers only, whatever the setting is:
 * the touches the forgiving mode saves (or would save) and the space taps they are a share of.
 *
 *  - a SPACE TAP is a touch that went down on the space bar ([keyDown]);
 *  - a SAVED TOUCH is a tap ([dev.vibeboard.typing.SpaceTap]) that the forgiving mode turns into a space: one that went down on the space bar and rolled off the bottom of the keyboard ([rescued], strip = false), or
 *    one that went down in the strip under the keyboard under the space bar and reached the keyboard window at all ([rescued], strip = true; the keyboard view never sees these, so they are not space taps until now).
 *    Touches that fail the tap test (a swipe up, a long rest, a second finger) are counted apart ([rejected]) and never enter the share.
 *  - what came next: the next key pressed within [NEXT_MS] after a saved touch is a letter or digit (the person went on typing: a space was really missing, [Tally.glue]), the space bar (the person tapped again: the space was
 *    not missing for long, [Tally.retry]: it does not count as a missing space, because the forgiving mode would have made the second tap a double space), or something else ([Tally.other]).
 *  - the landing histogram: where space taps went down, in key heights from the center of the bar, in [BINS] bins ([bin]); the last bin is the edge of the keyboard.
 *
 * THE RULE ([propose]): evidence is the share of space taps that were missing spaces: (saved touches - retried ones) / space taps, over a running window of 2,000 to 4,000 space taps.
 *  - ON when there are at least [MIN_TAPS] space taps and [MIN_EVENTS] such touches, the share is at least [ON_SHARE] (0.3 %) and the lower end of its 95 % interval is at least [ON_LOWER] (0.1 %);
 *  - OFF again (or "keep it off" when it never was on) only when the evidence is clearly low: at least [OFF_MIN_TAPS] space taps and the UPPER end of the interval under [OFF_UPPER] (0.15 %).
 *  Between the two a setting stays where it is. AutoRules.decide adds the two looks 500 words apart, the rest of 2,000 words after a change and the crash ban.
 *
 * Counters (weekly, numbers only, only while the chooser looks): `spaceauto.taps`, `.roll`, `.strip`, `.strip_seen` (any touch that reached the window in the strip band), `.rejected_roll`, `.rejected_strip`,
 * `.next_glue`, `.next_retry`, `.next_other`, `.next_late`, `.hist.0` .. `.hist.7`. Stored for the chooser: one list of integers, [PREF].
 */
object AutoSpace {
    const val PREF = "vb_auto_space"
    const val PREFIX = "spaceauto."
    const val BINS = 8
    /** upper edges of the first seven bins (key heights below the center of the bar; the eighth bin is everything from the last edge down to the keyboard's edge) */
    val EDGES = doubleArrayOf(-0.45, -0.30, -0.15, 0.0, 0.15, 0.30, 0.45)

    // ---- the rule
    const val MIN_TAPS = 500L
    const val MIN_EVENTS = 6L
    const val ON_SHARE = 0.003
    const val ON_LOWER = 0.001
    const val OFF_MIN_TAPS = 2000L
    const val OFF_UPPER = 0.0015
    /** the window is halved when it holds this many space taps (a running window of 2,000 to 4,000) */
    const val WINDOW_MAX = 4000L
    /** the next key within this long after a saved touch says whether a space was missing */
    const val NEXT_MS = 5000L

    /** the running tallies: every number a count of touches */
    class Tally {
        var taps = 0L; var roll = 0L; var strip = 0L; var stripSeen = 0L; var rejRoll = 0L; var rejStrip = 0L
        var glue = 0L; var retry = 0L; var other = 0L; var late = 0L
        val hist = LongArray(BINS)
        /** saved touches that were missing spaces: not those followed by a tap on the space bar */
        fun needed(): Long = max(0L, roll + strip - retry)
        fun halve() { taps /= 2; roll /= 2; strip /= 2; stripSeen /= 2; rejRoll /= 2; rejStrip /= 2; glue /= 2; retry /= 2; other /= 2; late /= 2; for (i in hist.indices) hist[i] /= 2 }
        fun clear() { taps = 0; roll = 0; strip = 0; stripSeen = 0; rejRoll = 0; rejStrip = 0; glue = 0; retry = 0; other = 0; late = 0; hist.fill(0) }
        fun copy(): Tally = Tally().also { it.taps = taps; it.roll = roll; it.strip = strip; it.stripSeen = stripSeen; it.rejRoll = rejRoll; it.rejStrip = rejStrip; it.glue = glue; it.retry = retry; it.other = other; it.late = late; hist.copyInto(it.hist) }
        fun write(out: MutableList<Long>) { out += taps; out += roll; out += strip; out += stripSeen; out += rejRoll; out += rejStrip; out += glue; out += retry; out += other; out += late; for (h in hist) out += h }
        fun read(next: () -> Long) { taps = next(); roll = next(); strip = next(); stripSeen = next(); rejRoll = next(); rejStrip = next(); glue = next(); retry = next(); other = next(); late = next(); for (i in hist.indices) hist[i] = next() }
        companion object { const val SIZE = 10 + BINS }
    }

    /** the bin of a landing [dyKh] key heights below the center of the space bar (negative: above it) */
    @JvmStatic fun bin(dyKh: Double): Int { for (i in EDGES.indices) if (dyKh < EDGES[i]) return i; return BINS - 1 }

    /**
     * What the evidence says: 1 (on), 0 (off, or keep it off), null (no clear answer yet). [taps] space taps and [needed] saved touches that were missing spaces; [curOn] the setting in effect.
     */
    @JvmStatic fun propose(taps: Long, needed: Long, curOn: Boolean): Int? {
        if (taps < MIN_TAPS) return null
        val low = AutoRulesB.wilsonUpper(needed, taps) < OFF_UPPER && taps >= OFF_MIN_TAPS
        if (low) return 0
        val share = needed.toDouble() / taps
        val clearlyHigh = needed >= MIN_EVENTS && share >= ON_SHARE && AutoRulesB.wilsonLower(needed, taps) >= ON_LOWER
        if (clearlyHigh) return 1
        return if (curOn) 1 else null   // on and not clearly low: stays on
    }

    // ---------------------------------------------------------------- the live tally (touch path: cheap, no allocation)

    private val t = Tally()
    private var pendingMs = -1L
    private var lastDownMs = -1L; private var lastDownCode = 0
    /** the chooser is looking: the switch is on and the setting is not the person's own (set at every field start by AutoSettings) */
    @Volatile @JvmField var wanted = false
    /** whether a touch may be counted now (collection on, not a private field); replaced by tests */
    @Volatile @JvmField internal var gate: () -> Boolean = { try { dev.vibeboard.collect.VbCollect.collectingTaps() && dev.vibeboard.collect.Keep.allowed() } catch (_: Throwable) { false } }
    /** the weekly counter; replaced by tests */
    @Volatile @JvmField internal var counter: (String) -> Unit = { try { dev.vibeboard.collect.VbCollect.countOnly(it) } catch (_: Throwable) {} }

    /** whether the keyboard counts a touch now: the chooser is looking, collection is on and the field is not private */
    @JvmStatic fun counting(): Boolean = wanted && gate()
    private fun live(): Boolean = counting()

    /** every key that goes down on the main keyboard (not a touch handed on from the strip): [code]; for the space bar also where it landed: [y] and [centerY] of the bar in px, [keyHeight] in px */
    @JvmStatic @Synchronized fun keyDown(code: Int, y: Int, centerY: Int, keyHeight: Int, eventMs: Long) {
        if (!live()) return
        lastDownMs = eventMs; lastDownCode = code
        if (pendingMs >= 0) nextKey(code, eventMs)
        if (code == 32 && keyHeight > 0) {
            t.taps++
            val b = bin((y - centerY).toDouble() / keyHeight)
            t.hist[b]++
            counter(PREFIX + "taps"); counter(PREFIX + "hist." + b)
        }
    }

    /** a touch reached the keyboard window in the strip under the keyboard (any x inside the keyboard's width): how many touches there are to see at all */
    @JvmStatic @Synchronized fun stripSeen() { if (!live()) return; t.stripSeen++; counter(PREFIX + "strip_seen") }

    /**
     * A saved touch: a tap that the forgiving mode turns into a space. [strip]: it went down in the strip under the space bar (so it is also a space tap now); else it rolled off the bottom of the bar.
     * [downMs] when it went down, [liftMs] when it lifted (both event times).
     */
    @JvmStatic @Synchronized fun rescued(strip: Boolean, downMs: Long, liftMs: Long) {
        if (!live()) return
        if (strip) { t.strip++; t.taps++; counter(PREFIX + "strip") } else { t.roll++; counter(PREFIX + "roll") }
        if (lastDownMs > downMs && liftMs - lastDownMs <= NEXT_MS) { nextKey(lastDownCode, lastDownMs); return }   // another finger had already gone down: that was the next key
        pendingMs = liftMs
    }

    /** a touch that looked like a missed space but failed the tap test (a gesture, a long rest, a second finger): counted apart */
    @JvmStatic @Synchronized fun rejected(strip: Boolean) {
        if (!live()) return
        if (strip) { t.rejStrip++; counter(PREFIX + "rejected_strip") } else { t.rejRoll++; counter(PREFIX + "rejected_roll") }
    }

    private fun nextKey(code: Int, ms: Long) {
        val late = ms - pendingMs > NEXT_MS
        pendingMs = -1
        if (late) { t.late++; counter(PREFIX + "next_late"); return }
        when {
            code == 32 -> { t.retry++; counter(PREFIX + "next_retry") }
            code > 0 && Character.isLetterOrDigit(code) -> { t.glue++; counter(PREFIX + "next_glue") }
            else -> { t.other++; counter(PREFIX + "next_other") }
        }
    }

    // ---------------------------------------------------------------- for AutoSettings

    @JvmStatic @Synchronized fun snapshot(): Tally = t.copy()
    /** after a look: a window that holds [WINDOW_MAX] space taps is halved */
    @JvmStatic @Synchronized fun afterLook() { if (t.taps >= WINDOW_MAX) t.halve() }
    @JvmStatic @Synchronized fun clear() { t.clear(); pendingMs = -1; lastDownMs = -1; lastDownCode = 0 }

    /** the chooser's state and the tally as the stored list (the format number, the rule version, the nine numbers of the state, the evidence, the tally) */
    @JvmStatic @Synchronized fun encode(state: ChooserState, evidence: Long): String {
        val n = ArrayList<Long>(); n += 1L; n += AutoRules.RULE_VERSION.toLong()
        state.write(n, evidence); t.write(n)
        return n.joinToString(",")
    }

    /** reads the list; false (nothing changed) when it is empty, of another version or cut off */
    @JvmStatic @Synchronized fun decode(text: String?, onState: (ChooserState, Long) -> Unit): Boolean {
        if (text.isNullOrBlank()) return false
        return try {
            val v = text.split(',').map { it.trim().toLong() }
            if (v.size != 2 + 9 + Tally.SIZE || v[0] != 1L || v[1] != AutoRules.RULE_VERSION.toLong()) return false
            var i = 2
            var ev = -1L
            val st = ChooserState.read({ v[i++] }) { ev = it }
            t.read { v[i++] }
            onState(st, ev)
            true
        } catch (_: Throwable) { t.clear(); false }
    }

    /** the numbers the screen shows: (space taps, saved touches that were missing spaces, space taps needed before the rule looks) */
    @JvmStatic @Synchronized fun progress(): LongArray = longArrayOf(t.taps, t.needed(), MIN_TAPS)
}
