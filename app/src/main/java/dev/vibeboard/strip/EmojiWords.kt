// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import android.content.Context
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.utils.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The words that have an emoji ("Suggest emojis", [EmojiStrip]): names, aliases and descriptive words of emoji and common words of messages, each with the one
 * emoji for it and its strength, how much the word speaks for the emoji ([EmojiWeights.value]). The list is the asset [ASSET], built by tools/emoji-words (sources and licenses: NOTICE). English only. It is read once, on a thread of its
 * own, when the setting is on; until then there is no emoji.
 */
object EmojiWords {
    const val ASSET = "emoji-words-en.txt"

    /** the longest phrase of the list, in words */
    const val MAX_WORDS = 5

    class Entry(val emoji: String, val strength: Double)

    @Volatile private var table: Map<String, Entry>? = null
    /** the last words of the phrases of the list */
    @Volatile private var ends: Set<String> = emptySet()
    private val started = AtomicBoolean(false)

    /** whether the list is for the language; elsewhere the emoji come from an installed emoji dictionary */
    @JvmStatic fun covers(locale: Locale) = locale.language == "en"

    @JvmStatic fun load(context: Context) {
        if (table != null || !started.compareAndSet(false, true)) return
        val assets = context.applicationContext.assets
        Thread({
            try {
                set(assets.open(ASSET).bufferedReader().useLines { parse(it) })
            } catch (e: Throwable) {
                Log.w("EmojiWords", "emoji words not read", e)
                started.set(false)
            }
        }, "emoji-words").start()
    }

    private fun set(words: Map<String, Entry>?) { ends = words?.keys?.filter { ' ' in it }?.mapTo(HashSet()) { it.substringAfterLast(' ') } ?: emptySet(); table = words }

    /** whether a phrase of the list ends in [word] (lower case): the others need no look at the words before them */
    fun endsPhrase(word: String) = word in ends

    fun parse(lines: Sequence<String>): Map<String, Entry> {
        val m = HashMap<String, Entry>(8192)
        for (l in lines) {
            val f = l.split('\t')
            if (f.size == 3) m[f[0]] = Entry(f[1], (f[2].toIntOrNull() ?: continue) / 10.0)
        }
        return m
    }

    /** the emoji for [phrase] (a word, or words with single spaces; any case), null if there is none or the phone cannot show it */
    fun lookup(phrase: String): Entry? {
        val t = table ?: return null
        val p = phrase.lowercase(Locale.ROOT).replace('’', '\'')
        return (t[p] ?: singular(p)?.let { t[it] })?.takeUnless { SupportedEmojis.isUnsupported(it.emoji) }
    }

    /** the singular an English plural may have ("pizzas", "boxes", "cherries"); only for words the list does not have */
    private fun singular(p: String): String? = when {
        p.length < 5 || ' ' in p || !p.endsWith('s') || p.endsWith("ss") || p.endsWith("us") || p.endsWith("is") || '\'' in p -> null
        p.endsWith("ies") -> p.dropLast(3) + "y"
        p.endsWith("ches") || p.endsWith("shes") || p.endsWith("xes") || p.endsWith("sses") -> p.dropLast(2)
        else -> p.dropLast(1)
    }

    /** tests: the list as it is in the asset, or null to forget it */
    fun setForTest(words: Map<String, Entry>?) { set(words); started.set(words != null) }
}
