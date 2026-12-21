// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.UrlLike

/**
 * "Recognize web addresses while typing" (setting [PREF]; docs/engine-decoder.md, "URL mode"): the state of the token before the cursor that decides whether a web
 * address or an e-mail address is being typed ([UrlLike]), kept for the key decision at the next touch, for the autocorrection and for the learner.
 *
 * [update] is called on the main thread after every key the input logic has handled, with the token before the cursor (the characters after the last whitespace, the
 * composing word included; "" when none is known) and whether the field is a web-address or e-mail field whose keys move with the context. The mode is a function of that
 * text alone: typing on keeps it, Backspace into the cue or a space ends it, a field change resets it ([reset]).
 *
 * In the mode, while the setting is on ([trust]): the key decision's context weight is reduced as in an acronym ([dev.vibeboard.engine.KeyPriors.acroNow], the same flag of the same
 * pipeline: the key shapes, the moving labels and the hit regions follow it), the keyboard's own autocorrection and the word decoder leave the pieces of the address alone
 * ([inAddress]), and the pieces are not learned as words ([skipsLearning]). The setting only chooses whether these act ([trust]); the detection and its counters run either way,
 * so that the same decisions are counted in shadow while the setting is off.
 */
object UrlWord {
    const val PREF = "vb_url_mode"
    /** off: the replay found only a small gain inside web addresses (docs section "URL mode"), so the user decides */
    const val DEFAULT = false

    /** the setting (read from the preferences at the start of a field and when the screen changes it) */
    @Volatile @JvmField var trust = DEFAULT

    /** the words that start an address and are never words of the user's: not learned (with the setting on) */
    private val CUE_WORDS = setOf("http", "https", "ftp", "www")

    @Volatile private var kind = UrlLike.Kind.NONE
    private var token = ""
    private var entered = false
    private var counted = false
    private var entryKind = UrlLike.Kind.NONE
    private var domainGrew = false

    /** the token before the cursor ([token], "" when none) and whether the field is an address field with moving keys ([addressField]) */
    @JvmStatic fun update(token: String?, addressField: Boolean) {
        val t = token ?: ""
        val k = UrlLike.kindOf(t, addressField)
        val was = this.kind
        if (k != UrlLike.Kind.NONE) {
            // an entry is counted when the mode holds for a second key, or the token ends in it: "self.co" of self.column_1 is on for one key only (a flicker, no entry)
            if (!entered) { entered = true; counted = false; entryKind = k; domainGrew = false }
            else if (!counted) { counted = true; countEntry() }
            if (t.any { it == '/' || it == '?' || it == '#' }) domainGrew = true
        } else if (entered) {
            entered = false
            val grew = t.length > this.token.length && t.startsWith(this.token)
            if (t.isEmpty()) {   // a space, a line break or a cursor move: the address ended as it is in this.token
                if (!counted) countEntry()
                VbCollect.countOnly(Counters.ENDED)
                if (!UrlLike.wholeAddress(this.token)) VbCollect.countOnly(Counters.SUSPECT)
                else if (!domainGrew && was == UrlLike.Kind.DOMAIN) VbCollect.countOnly(Counters.DOMAIN_ONLY)
            } else if (!counted && grew) VbCollect.countOnly(Counters.FLICKER)   // one key in the mode, then a longer word: no address
            else { if (!counted) countEntry(); VbCollect.countOnly(Counters.LEFT) }   // a Backspace into the cue, or another token in its place
        }
        this.token = t
        this.kind = k
    }

    private fun countEntry() { counted = true; VbCollect.countOnly(Counters.ENTRIES); VbCollect.countOnly(Counters.ENTRIES + "." + Counters.kindName(entryKind)) }

    /** a field started or ended: nothing is kept of its text */
    @JvmStatic fun reset() { kind = UrlLike.Kind.NONE; token = ""; entered = false; counted = false; domainGrew = false }

    /** the kind of address the token before the cursor is now (NONE: none), whatever the setting says */
    @JvmStatic fun kindNow(): UrlLike.Kind = kind

    /** the setting is on and a web address is being typed: the key decision uses the reduced context weight ([dev.vibeboard.engine.KeyPriors.acroNow]) */
    @JvmStatic fun reduces(): Boolean = trust && kind != UrlLike.Kind.NONE

    /** the token before the cursor is a web address (the setting aside), for the autocorrection and the learner, which count what they would have left alone while the setting is off */
    @JvmStatic fun inAddress(): Boolean = kind != UrlLike.Kind.NONE

    /** a word committed now is not learned: the setting is on and the word is a piece of a web address; counted once per word as `url.skipped_learn` (`url.would_skip_learn` with the setting off) */
    @JvmStatic fun skipsLearning(word: String): Boolean {
        // the scheme and "www" are committed at the "://" or the period that tells they were one: before the cue is there, so they are known by name
        if (kind == UrlLike.Kind.NONE && word.lowercase() !in CUE_WORDS) return false
        VbCollect.countOnly(if (trust) Counters.SKIPPED_LEARN else Counters.WOULD_SKIP_LEARN)
        return trust
    }

    /** a replacement of a piece of a web address was left out ([which]: "decoder" or "autocorrect"); counted as `url.suppressed.WHICH` with the setting on, `url.would_suppress.WHICH` (shadow) with it off */
    @JvmStatic fun suppressed(which: String) {
        VbCollect.countOnly((if (trust) Counters.SUPPRESSED else Counters.WOULD) + which)
    }

    /** the first decision of a touch in a web address was made ([letter]: the key decided is a letter; [differs]: the reduced weight decided another key than the full one would have) */
    @JvmStatic fun tapped(letter: Boolean, differs: Boolean) {
        VbCollect.countOnly(Counters.TAPS)
        if (letter) VbCollect.countOnly(Counters.LETTERS)
        if (differs) VbCollect.countOnly(Counters.CHANGED + (if (trust) "on" else "off"))
    }

    /** the counters, numbers only (docs/engine-decoder.md, "URL mode"; the export lists them under touch.counters) */
    object Counters {
        /** a token became a web address: `url.entries`, and `.scheme|www|domain|path|email|field` by the cue */
        const val ENTRIES = "url.entries"
        /** an address ended at a space or line break: `url.ended`; `url.ended.suspect`: it was no whole address (only its cue was typed: a false trigger for certain); `url.ended.domain_only`: a bare "word.com" that never grew a path (where a false trigger hides in ordinary writing) */
        const val ENDED = "url.ended"
        const val SUSPECT = "url.ended.suspect"
        const val DOMAIN_ONLY = "url.ended.domain_only"
        /** the mode ended by a Backspace into its cue (or the token was replaced), after it had held for a second key */
        const val LEFT = "url.left"
        /** the mode was on for one key only and a longer word followed ("self.co" of self.column_1, "end.com" of end.comfortable): not an entry, a false trigger of one key */
        const val FLICKER = "url.flicker"
        /** touches decided in the mode (the prior in play), and those that landed on a letter key */
        const val TAPS = "url.taps"
        const val LETTERS = "url.letters"
        /** touches where the reduced weight decided another key than the full one: `url.changed.on` (setting on: the reduced key was decided) / `url.changed.off` (shadow) */
        const val CHANGED = "url.changed."
        const val SUPPRESSED = "url.suppressed."
        const val WOULD = "url.would_suppress."
        const val SKIPPED_LEARN = "url.skipped_learn"
        const val WOULD_SKIP_LEARN = "url.would_skip_learn"
        fun kindName(k: UrlLike.Kind) = when (k) {
            UrlLike.Kind.SCHEME -> "scheme"; UrlLike.Kind.WWW -> "www"; UrlLike.Kind.DOMAIN -> "domain"; UrlLike.Kind.PATH -> "path"
            UrlLike.Kind.EMAIL -> "email"; UrlLike.Kind.FIELD -> "field"; else -> "none"
        }
    }
}
