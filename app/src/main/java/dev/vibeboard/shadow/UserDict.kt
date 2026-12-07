// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import helium314.keyboard.latin.DictionaryFacilitator

/**
 * What the live decision asks of the keyboard's dictionaries that learn from the user (history, personal, contacts, apps). HeliBoard keeps and gates
 * them (nothing is learned or read here that it does not already learn or read); the decoder only looks, and stores nothing of its own beyond a small
 * trie of the words it was handed, which is rebuilt from these dictionaries and never written to disk or logged.
 */
interface UserDict {
    /** stored frequency (1..255) of the word as the user typed it, -1 if no user dictionary knows it (see [DictionaryFacilitator.getUserFrequency]); the main thread may ask */
    fun frequency(word: String): Int
    /** every word of the personal, history and contacts dictionaries with its frequency; a background thread only */
    fun forEach(sink: (String, Int) -> Unit)
    /** whether the user removed the word from the strip (blacklisted): the decoder's lexicon still has it, so its words are checked */
    fun blocked(word: String): Boolean = false
}

/** The facilitator's user dictionaries; [blockOffensive] is HeliBoard's own "block possibly offensive words" setting. */
class FacilitatorUserDict(private val facilitator: DictionaryFacilitator, private val blockOffensive: Boolean) : UserDict {
    override fun frequency(word: String): Int = facilitator.getUserFrequency(word, blockOffensive)
    override fun forEach(sink: (String, Int) -> Unit) = facilitator.forEachUserWord(blockOffensive) { w, f -> sink(w, f) }
    override fun blocked(word: String): Boolean = try { facilitator.isBlockedWord(word) } catch (_: Throwable) { false }
}
