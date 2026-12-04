// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/**
 * The tap ledger (docs/engine-decoder.md, "The tap ledger"): does every touch that reaches the keyboard view end as a character, a function key or an explained
 * nothing, and when it ends as nothing, is that the finger's doing or the app's? Numbers only: counters `ledger.*` (the share allowlist), nothing typed is kept.
 *
 * A touch is opened by [down] (a finger went down on the keyboard view), ends once ([end], from the pointer tracker when its up event has been handled, or
 * [cancelAll]) and is counted in exactly one of: `ledger.out.char` (the input logic got a character or a text), `ledger.out.func` (a function key: Backspace, Shift, a
 * layout key), `ledger.none.<reason>` (it produced nothing; [REASONS]). The reasons [SWIPE_WORD] and [SWIPE_KEY] are no loss (a swipe was the point); every other one
 * is also counted in `ledger.lost`. So `ledger.down = out.char + out.func + none.* + unclosed` and `ledger.lost = none.* - swipes`, and the view's own
 * `ledger.view.down = ledger.down + view.no_keyboard + view.popup_other_finger` (touches the view dropped before any pointer tracker saw them).
 * `ledger.first.down` / `ledger.first.lost` are the same for the first touch after a field started (the first-tap path).
 *
 * The second half: a lost touch that went down on a letter key is remembered in a small ring in memory ([LOST_RING] entries, never stored, never exported): when
 * it happened, the length of the composing word then (the index a letter missing from the word would have), the key (compared in memory with the letter a hand
 * fix inserted, then forgotten) and why. When a word is later fixed by inserting one letter, [summarize] turns the ring entries of that word's time window into four numbers
 * (how many lost touches, whether one was at that position, whether it was that letter, its reason) for the `fix` element of the word's record, and `ledger.fix.*`
 * counts how often. `ledger.words` / `ledger.words.lost_in_word` are the same window for every word: the base rate to read those against.
 */
object TapLedger {
    const val MAX_POINTERS = 16
    const val LOST_RING = 16

    // why a touch produced nothing
    const val UNEXPLAINED = 0
    const val NOISE = 1          // the up-to-down noise filter ate it (a second touch at the spot of the previous one within the noise time)
    const val DISABLED = 2       // the tracker was switched off for this touch (another key's action, a phantom release) and it was not typed
    const val LONGPRESS = 3      // a long press opened a popup (or ended as one) and the finger lifted without choosing
    const val SLIDE = 4          // the same, the popup was opened by sliding
    const val GUARD = 5          // the swipe guard held it as a long press and the lift typed nothing
    const val NO_KEY = 6         // the finger lifted over no key
    const val CANCEL = 7         // the system cancelled the touch (or the keyboard was hidden under it)
    const val SWIPE_WORD = 8     // a word swipe: no loss
    const val SWIPE_KEY = 9      // a space or Backspace swipe: no loss
    const val KEY_DISABLED = 10  // the key under the finger was disabled
    val REASONS = arrayOf("unexplained", "noise", "disabled", "longpress", "slide_popup", "guard_longpress", "no_key", "cancel", "swipe_word", "swipe_key", "key_disabled")

    fun isLoss(reason: Int) = reason != SWIPE_WORD && reason != SWIPE_KEY

    /** every counter name this object can write (the share allowlist lists them; a test compares) */
    val COUNTER_NAMES: List<String> = listOf("ledger.down", "ledger.down.second", "ledger.out.char", "ledger.out.func", "ledger.lost", "ledger.unclosed",
        "ledger.first.down", "ledger.first.lost", "ledger.view.down", "ledger.view.no_keyboard", "ledger.view.popup_other_finger",
        "ledger.words", "ledger.words.lost_in_word",
        "ledger.fix.missing", "ledger.fix.missing.lost_in_word", "ledger.fix.missing.lost_near", "ledger.fix.missing.lost_same_letter",
        "ledger.fix.other", "ledger.fix.other.lost_in_word") + REASONS.map { "ledger.none.$it" }

    private class Slot {
        var open = false
        var chars = 0
        var funcs = 0
        var second = false
        var first = false
        var hasKey = false
        var key = 0
    }

    /** one remembered lost touch on a letter key (memory only) */
    class Lost(val atMs: Long, val pos: Int, val key: Int, val reason: Int)

    private val slots = Array(MAX_POINTERS) { Slot() }
    private val ring = arrayOfNulls<Lost>(LOST_RING)
    private var ringN = 0L
    /** the pointer whose event the main thread is handling now (-1 none): what the input logic receives meanwhile belongs to it */
    @Volatile private var current = -1
    private var firstPending = false
    @Volatile private var lastBoundaryMs = 0L

    /** where a count goes (tests replace it) */
    @Volatile @JvmField var sink: (String) -> Unit = { n -> try { VbCollect.countOnly(n) } catch (_: Throwable) {} }
    @Volatile @JvmField var clock: () -> Long = { System.nanoTime() / 1_000_000L }
    /** the length of the word being composed now (the InputLogic's composer); -1 unknown */
    @Volatile @JvmField var position: () -> Int = { -1 }
    /** nothing is remembered from a private field ([Keep]) */
    @Volatile @JvmField var allowed: () -> Boolean = { Keep.allowed() }

    /** the keyboard's input logic tells how long the composing word is (Java side of [position]) */
    @JvmStatic fun setPositionSource(f: java.util.function.IntSupplier) { position = { f.asInt } }

    @JvmStatic fun nowMs(): Long = clock()
    /** the time of the last character that is not a letter (a space, a mark): a word's touches all come after it */
    @JvmStatic fun windowStartMs(): Long = lastBoundaryMs

    @JvmStatic fun resetForTest() {
        for (s in slots) { s.open = false; s.chars = 0; s.funcs = 0 }
        synchronized(this) { for (i in ring.indices) ring[i] = null; ringN = 0 }
        current = -1; firstPending = false; lastBoundaryMs = 0L
        sink = { n -> try { VbCollect.countOnly(n) } catch (_: Throwable) {} }
        clock = { System.nanoTime() / 1_000_000L }
        position = { -1 }
        allowed = { Keep.allowed() }
    }

    private fun count(n: String) { try { sink(n) } catch (_: Throwable) {} }

    /** the first touch after this starts is the first tap of a field */
    @JvmStatic fun fieldStarted() { firstPending = true }

    /** a touch reached the keyboard view (ACTION_DOWN / ACTION_POINTER_DOWN), before any tracker saw it */
    @JvmStatic fun viewDown() = count("ledger.view.down")
    @JvmStatic fun viewNoKeyboard() = count("ledger.view.no_keyboard")
    @JvmStatic fun viewPopupOtherFinger() = count("ledger.view.popup_other_finger")

    /** a pointer tracker got a finger down; [second]: another finger was already down (ACTION_POINTER_DOWN) */
    @JvmStatic fun down(pointerId: Int, second: Boolean) {
        if (pointerId !in 0 until MAX_POINTERS) return
        val s = slots[pointerId]
        if (s.open) count("ledger.unclosed")
        s.open = true; s.chars = 0; s.funcs = 0; s.second = second; s.first = firstPending; s.hasKey = false; s.key = 0
        firstPending = false
        count("ledger.down")
        if (second) count("ledger.down.second")
        if (s.first) count("ledger.first.down")
    }

    /** the key the finger went down on ([code] of the key; no call: none) */
    @JvmStatic fun downKey(pointerId: Int, code: Int) {
        if (pointerId !in 0 until MAX_POINTERS) return
        val s = slots[pointerId]
        s.hasKey = true; s.key = code
    }

    /** the main thread starts handling an event of [pointerId]; returns what to give [leave] */
    @JvmStatic fun enter(pointerId: Int): Int { val p = current; current = pointerId; return p }
    @JvmStatic fun leave(previous: Int) { current = previous }

    /** the input logic is handed a character, a function key's code or a text ([KeyboardActionListenerImpl]); [code] > 0 a character, [text] a text */
    @JvmStatic fun output(code: Int, text: Boolean) {
        val id = current
        if (id in 0 until MAX_POINTERS) {
            val s = slots[id]
            if (s.open) { if (text || code > 0) s.chars++ else s.funcs++ }
        }
        if (!text && code > 0 && !Character.isLetter(code)) lastBoundaryMs = clock()
    }

    /** which reason a touch that produced nothing gets, from what the tracker was in when its up event came */
    @JvmStatic fun reasonOf(gesture: Boolean, keySwipe: Boolean, popup: Boolean, slide: Boolean, noise: Boolean, disabled: Boolean, guard: Boolean, noKey: Boolean, keyDisabled: Boolean): Int = when {
        gesture -> SWIPE_WORD
        keySwipe -> SWIPE_KEY
        popup -> if (slide) SLIDE else LONGPRESS
        noise -> NOISE
        disabled -> DISABLED
        guard -> GUARD
        noKey -> NO_KEY
        keyDisabled -> KEY_DISABLED
        else -> UNEXPLAINED
    }

    /** the touch of [pointerId] is over; [reason] is used only when it produced nothing */
    @JvmStatic fun end(pointerId: Int, reason: Int) {
        if (pointerId !in 0 until MAX_POINTERS) return
        val s = slots[pointerId]
        if (!s.open) return
        s.open = false
        if (s.chars > 0) { count("ledger.out.char"); return }
        if (s.funcs > 0) { count("ledger.out.func"); return }
        val r = if (reason in REASONS.indices) reason else UNEXPLAINED
        count("ledger.none." + REASONS[r])
        if (!isLoss(r)) return
        count("ledger.lost")
        if (s.first) count("ledger.first.lost")
        if (s.hasKey && Character.isLetter(s.key) && try { allowed() } catch (_: Throwable) { false }) remember(Lost(clock(), try { position() } catch (_: Throwable) { -1 }, s.key, r))
    }

    /** the system cancelled everything (or the keyboard went away): every open touch ends as cancelled */
    @JvmStatic fun cancelAll() { for (i in 0 until MAX_POINTERS) end(i, CANCEL) }

    @Synchronized private fun remember(l: Lost) { ring[(ringN % LOST_RING).toInt()] = l; ringN++ }

    /** the remembered lost touches with a time in ([fromMs], [toMs]], oldest first */
    @Synchronized fun lostBetween(fromMs: Long, toMs: Long): List<Lost> {
        val out = ArrayList<Lost>()
        val n = minOf(ringN, LOST_RING.toLong()).toInt()
        val start = ringN - n
        for (k in 0 until n) { val l = ring[((start + k) % LOST_RING).toInt()] ?: continue; if (l.atMs > fromMs && l.atMs <= toMs) out.add(l) }
        return out
    }

    // ---- the word's window

    /**
     * The one letter that [typed] lacks to be [finalWord] (compared without case): its index in [typed] and the letter, or null when the final word is not the
     * typed string with exactly one letter inserted. A doubled letter has two equal readings: the first index is taken.
     */
    @JvmStatic fun missingLetter(typed: String, finalWord: String): Pair<Int, Int>? {
        val t = typed.lowercase(); val f = finalWord.lowercase()
        if (f.length != t.length + 1) return null
        var i = 0
        while (i < t.length && t[i] == f[i]) i++
        if (f.substring(i + 1) != t.substring(i)) return null
        val cp = f[i]
        return if (cp.isLetter()) Pair(i, cp.code) else null
    }

    /**
     * Numbers for the fix element from the lost touches [lost] of a word's window and the missing letter ([missing], null when the fix is not a single inserted letter):
     * `[lostIn, lostPos, lostLetter, lostReason]`. lostIn: the number of lost touches on letter keys (0..3). lostPos: -1 not a missing-letter fix, 0 no lost touch
     * had that composing length, 1 one had exactly that, 2 one was within one position of it. lostLetter: -1 not a missing-letter fix, 1 a lost touch was on that letter, 0 none.
     * lostReason: 1 + the [REASONS] index of the best match (position, then letter), else of the last lost touch; 0 none.
     */
    @JvmStatic fun summarize(lost: List<Lost>, missing: Pair<Int, Int>?): IntArray {
        val inWord = minOf(lost.size, 3)
        if (missing == null) return intArrayOf(inWord, -1, -1, lost.lastOrNull()?.reason?.plus(1) ?: 0)
        val (idx, letter) = missing
        val exact = lost.lastOrNull { it.pos == idx }
        val near = if (exact != null) null else lost.lastOrNull { it.pos >= 0 && Math.abs(it.pos - idx) == 1 }
        val same = lost.lastOrNull { Character.toLowerCase(it.key) == letter }
        val best = exact ?: near ?: same ?: lost.lastOrNull()
        return intArrayOf(inWord, if (exact != null) 1 else if (near != null) 2 else 0, if (same != null) 1 else 0, best?.reason?.plus(1) ?: 0)
    }

    /**
     * The counters of a finished word: [fixed] it was changed by hand (a fix element exists), [missing] the fix was a single inserted letter, [summary] from [summarize]
     * (null: no window was known for the word). Each word counts in `ledger.words` once; a fixed one also in `ledger.fix.missing` or `ledger.fix.other`.
     */
    @JvmStatic fun countWord(fixed: Boolean, missing: Boolean, summary: IntArray?) {
        if (summary == null) return
        count("ledger.words")
        val lostIn = summary[0] > 0
        if (lostIn) count("ledger.words.lost_in_word")
        if (!fixed) return
        if (missing) {
            count("ledger.fix.missing")
            if (lostIn) count("ledger.fix.missing.lost_in_word")
            if (summary[1] >= 1) count("ledger.fix.missing.lost_near")
            if (summary[2] == 1) count("ledger.fix.missing.lost_same_letter")
        } else {
            count("ledger.fix.other")
            if (lostIn) count("ledger.fix.other.lost_in_word")
        }
    }
}
