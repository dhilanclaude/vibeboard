// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.VbCollect
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo

/**
 * Completions while typing (setting vb_completions): the word the user is most likely heading for is offered in the right slot of the strip (docs/engine-decoder.md, section "Completions").
 * The center slot (index 1: what Space will insert) and everything the commit reads are never changed; only indexes 2 and 3 of the suggestion
 * list are used ([place]). The words come from [dev.vibeboard.shadow.LiveDecoder.complete]. Counters are numbers only (`complete.shown`, `complete.taken`,
 * `complete.saved_letters`, `complete.taken_long`), and nothing is computed or counted where the machinery is off (private fields).
 */
object VbComplete {
    /** layout: false = one slot (the right one; the left keeps what it showed: the simulation of public text saved the most keystrokes with it and lost no correction); true = two completions when no correction is pending */
    const val TWO_SLOTS = false

    /** the switch, copied from the preferences when they are read (VbCollect.readConfig) */
    @Volatile @JvmField var on = false

    /** how many completions are asked for */
    const val ASKED = 8
    private const val LONG = 8

    private val placed = LinkedHashSet<String>()      // lower case: the completions of the strip computed last (guarded by itself)
    private val shownFor = HashSet<String>()          // lower case: completions already counted as shown for the composing word (suggestion thread)
    private var lastTyped = ""

    private fun make(word: String, i: Int) = SuggestedWordInfo(word, "", SuggestedWordInfo.MAX_SCORE - 1 - i, SuggestedWordInfo.KIND_COMPLETION,
        Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    /**
     * Puts [words] (best first) into the slots of [list] and returns the ones placed. Only indexes 2 and 3 are written; indexes 0 and 1 never change.
     * No correction pending: [twoSlots] gives words[0] to index 2 and words[1] to index 3, else index 2 stays and words[0] goes to index 3. A correction pending
     * (index 2 is the typed string): it stays and words[0] goes to index 3. Entries equal (ignoring case) to a placed word are removed elsewhere (index 2 on); a word
     * equal to the typed string (index 0) or the center word (index 1) is never placed. A decoder alternative at index 3 that is in [guard] (lower case words: its share is at least CompletionRank.ALT_GUARD) keeps the slot: nothing is placed. A slot beyond the end of the list is left alone (the list grows by at most
     * one entry at its end, never with a gap): no completion rather than an invalid list.
     */
    fun place(list: MutableList<SuggestedWordInfo>, words: List<String>, twoSlots: Boolean, correctionPending: Boolean, guard: Set<String> = emptySet()): List<String> {
        if (list.size < 2) return emptyList()
        if (!twoSlots && list.size > 3 && list[3].word.lowercase() in guard) return emptyList()   // the decoder's own alternative in the right slot has a real chance of being the word meant: it stays
        val typed = list[0].word; val center = list[1].word
        val two = twoSlots && !correctionPending
        val ws = ArrayList<String>(2)
        for (w in words) {
            if (w.isEmpty() || w.equals(typed, ignoreCase = true) || w.equals(center, ignoreCase = true) || ws.any { it.equals(w, ignoreCase = true) }) continue
            if (!two && list.size > 2 && w.equals(list[2].word, ignoreCase = true)) continue   // one slot: the left word stays where it is, the completion is the next best
            ws.add(w)
            if (ws.size == (if (two) 2 else 1)) break
        }
        if (ws.isEmpty()) return emptyList()
        for (i in list.lastIndex downTo 2) if (ws.any { it.equals(list[i].word, ignoreCase = true) }) list.removeAt(i)
        val slots = if (two) intArrayOf(2, 3) else if (list.size <= 2) intArrayOf(2) else intArrayOf(3)   // one slot: the right one; with nothing at the left yet, the first free place
        val done = ArrayList<String>(2)
        for ((n, idx) in slots.withIndex()) {
            if (n >= ws.size) break
            val info = make(ws[n], n)
            if (idx < list.size) list[idx] = info else if (idx == list.size) list.add(info) else break
            done.add(ws[n])
        }
        return done
    }

    /** [place] with the layout flag, remembering what was placed and counting `complete.shown` (once per composing word and distinct completion) */
    fun offer(list: MutableList<SuggestedWordInfo>, typed: String, words: List<String>, correctionPending: Boolean, guard: Set<String> = emptySet()) {
        val done = place(list, words, TWO_SLOTS, correctionPending, guard)
        synchronized(placed) { placed.clear(); done.forEach { placed.add(it.lowercase()) } }
        val t = typed.lowercase()
        if (!(t.startsWith(lastTyped) || lastTyped.startsWith(t))) shownFor.clear()
        lastTyped = t
        for (w in done) if (w.length > typed.length && shownFor.add(w.lowercase())) VbCollect.countOnly("complete.shown")   // a word of the same length is a near word, not a completion
    }

    /** a word of the strip was picked while [typed] was composing: counts it when it is a completion that was placed */
    @JvmStatic fun onPick(typed: String, picked: String) {
        if (!isPlaced(typed, picked)) return
        VbCollect.countOnly("complete.taken")
        VbCollect.countOnly("complete.saved_letters", (picked.length - typed.length).toLong())
        if (picked.length >= LONG) VbCollect.countOnly("complete.taken_long")
    }

    /** whether [picked] is a completion of [typed] that the latest strip offered (it need not begin with what was typed: a slip in the first letters is allowed) (such a pick is no correction: nothing is learned from it as one) */
    @JvmStatic fun isPlaced(typed: String, picked: String): Boolean =
        typed.length >= 2 && picked.length > typed.length && synchronized(placed) { picked.lowercase() in placed }

    /**
     * Middle completion (setting vb_complete_space, off by default): the switch, copied from the preferences when they are read (VbCollect.readConfig), and the word
     * that took the middle slot in the latest strip (lower case; null: none). Space commits the middle word like an autocorrection; the correction tracker asks
     * [isMiddle] so that such a word is treated as a completion (nothing is learned from it as a correction).
     */
    @Volatile @JvmField var middleOn = false
    @Volatile private var middleWord: String? = null

    /** the latest strip's middle completion ([word]) or none (null) */
    fun noteMiddle(word: String?) { middleWord = word?.lowercase() }

    /** whether [committed] is the middle completion of the latest strip for the typed string [typed] */
    @JvmStatic fun isMiddle(typed: String, committed: String): Boolean {
        val m = middleWord ?: return false
        return middleOn && committed.lowercase() == m && committed.length > typed.length && committed.startsWith(typed, ignoreCase = true)
    }

    fun resetForTest() { synchronized(placed) { placed.clear() }; shownFor.clear(); lastTyped = ""; on = false; middleOn = false; middleWord = null }
}
