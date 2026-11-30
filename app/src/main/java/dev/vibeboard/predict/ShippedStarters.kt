// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import android.content.Context

/**
 * The starter words of an empty field, shipped with the app (assets/starters-en.txt: the bundled n-gram's most frequent sentence starts, one lower-case word per line, best first, made
 * from assets/ngram-en.bin by the same call the strip uses, `AssetFollowers.top` at the sentence start; a unit test keeps the file equal to what the n-gram gives).
 *
 * Why: the starters of the first field after the keyboard process started used to wait for the phone lexicon (built from the dictionary, many seconds on a fresh install) and then for
 * the n-gram tables made over it, about 25 seconds on the emulator. They need none of that to show the n-gram's best sentence starts: this list is read from a 300-byte asset on the
 * first request. The real ranking (the personal store, the user's history) takes over as soon as its tables are there, exactly as before; this only fills the slots the keyboard's own strip
 * leaves empty until then. English only (the n-gram is English only).
 */
object ShippedStarters {
    const val ASSET = "starters-en.txt"
    /** how many words the file holds */
    const val COUNT = 24
    @Volatile private var cached: List<String>? = null

    /** one word per line, lower case, '#' starts a comment; blank lines and words with anything but letters and apostrophes are skipped */
    fun parse(lines: Sequence<String>): List<String> =
        lines.map { it.substringBefore('#').trim() }.filter { w -> w.isNotEmpty() && w.all { it.isLetter() || it == '\'' } }.toList()

    /** the shipped starters (best first), read once; empty when the asset is missing (then nothing is shown that was not before) */
    @JvmStatic fun words(context: Context?): List<String> {
        cached?.let { return it }
        val ctx = context ?: return emptyList()
        val w = try { ctx.assets.open(ASSET).bufferedReader().useLines { parse(it) } } catch (_: Throwable) { emptyList() }
        cached = w
        return w
    }

    /** tests */
    @JvmStatic fun resetForTest() { cached = null }
}
