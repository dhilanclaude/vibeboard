// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

/**
 * The paste chip of the suggestion strip (setting `vb_strip_paste`, Text correction, last row, default on; docs/engine-decoder.md, section "Paste in the
 * suggestion strip").
 *
 * HeliBoard offers a recent clip as a chip that replaces the WHOLE strip, at a moment of its own choosing (every time the strip is "neutral") and for a fixed
 * 3 minutes. Vibeboard's strip is rarely neutral in an empty field: the sentence-start predictions arrive a moment after the field opens and replace the chip
 * (they do not go through HeliBoard's check), completions replace it after the first letter. With the setting on HeliBoard's chip is never built (so there is
 * never more than one paste affordance) and this one takes the RIGHT slot of the strip, the third suggestion's, while the other two slots keep their suggestions.
 * When there is no other suggestion to show, the chip is the whole strip: one wide button.
 *
 * There is no timer. The chip's life is a function of events on the clip ([PasteOffer]): a copy creates an offer; the offer is shown whenever a text field is
 * open and nothing has been typed in it since the field opened (or since the copy); it ends when the clip is pasted (by the chip or by any paste of the keyboard),
 * when a character is typed while the chip is visible (the user chose not to paste; the clip is not offered again), when the chip is swiped or long-pressed
 * away, or when a newer copy replaces the clip. A clip that the app marked as sensitive shows the paste icon and dots, never any of its text. The ordinary offer
 * is made in every field it was made in before the keep setting existed (HeliBoard's own chip, with the setting off, also in password fields, masked).
 *
 * "Keep the paste suggestion until used or dismissed" (`vb_strip_paste_keep`, off by default): typing no longer ends or hides the offer; it ends only when the clip
 * is pasted, dismissed (the close button of the wide chip, a swipe or a long press), replaced by a newer copy, or older than the chosen timeout
 * (`vb_strip_paste_keep_hours`, 0 = none). It never applies to a clip that Android marks as sensitive, nor to a clip whose sensitivity cannot be known (before
 * Android 7), nor in a password, incognito or no-learning field: those keep the rule above.
 */
object PasteStrip {
    const val PREF = "vb_strip_paste"
    const val DEFAULT = true

    /** "Keep the paste suggestion until used or dismissed" */
    const val PREF_KEEP = "vb_strip_paste_keep"
    const val DEFAULT_KEEP = false

    /** the optional timeout of the kept suggestion, in hours; 0 = until used or dismissed */
    const val PREF_KEEP_HOURS = "vb_strip_paste_keep_hours"
    const val DEFAULT_KEEP_HOURS = 0

    /** the choices of [PREF_KEEP_HOURS]: no timeout, 1 hour, 6 hours, 1 day, 1 week */
    val KEEP_HOURS_CHOICES: List<Int> = listOf(0, 1, 6, 24, 168)

    /** a clip time stamp below this (a missing one, 1) is not a time: a clip with such a stamp never times out */
    private const val MIN_REAL_STAMP = 1_000_000_000_000L

    /** the timestamp of the last clip whose offer ended (a number, no text): a restart of the keyboard does not bring an ended offer back */
    const val PREF_ENDED = "vb_strip_paste_ended"

    /** characters of a clip's text shown at most (the view ellipsizes further to the slot's width) */
    const val PREVIEW_CHARS = 40

    const val SENSITIVE_PREVIEW = "••••"

    /** the one offer of the keyboard process */
    val offer = PasteOffer()

    /**
     * Whether the keep setting applies to this clip: the setting is on and Android says (and only if it says) that the clip is not sensitive.
     * [sensitive] is `ClipboardManagerCompat.getClipSensitivity`: true = marked sensitive, false = not, null = cannot be told (before Android 7).
     */
    fun keeps(keepOn: Boolean, sensitive: Boolean?, fieldAllowed: Boolean = true): Boolean = keepOn && sensitive == false && fieldAllowed

    /** where the chip goes in a strip: the whole bar, the third suggestion's slot (the first two keep theirs) or the right third beside one suggestion */
    enum class Place { WHOLE_BAR, THIRD_SLOT, RIGHT_THIRD }

    /**
     * The place of the chip in the strip as laid out: [children] views (5 = three suggestion slots with their dividers, 1 = one suggestion over the whole bar, anything
     * else: no suggestions), [firstBlank] and [secondBlank]: the first and second suggestion slots hold no text. With nothing else to show the chip is one wide button.
     */
    fun place(children: Int, firstBlank: Boolean, secondBlank: Boolean): Place = when (children) {
        5 -> if (firstBlank && secondBlank) Place.WHOLE_BAR else Place.THIRD_SLOT
        1 -> if (firstBlank) Place.WHOLE_BAR else Place.RIGHT_THIRD
        else -> Place.WHOLE_BAR
    }

    /** a kept clip older than [hours] (0 = never) at [nowMillis], for a clip copied at [stampMillis] */
    fun expired(keeping: Boolean, hours: Int, stampMillis: Long, nowMillis: Long): Boolean =
        keeping && hours > 0 && stampMillis >= MIN_REAL_STAMP && nowMillis - stampMillis > hours * 3_600_000L

    /** whether the long-lived offer (keep) may be used in this field: not in a password, incognito or no-learning field. The ordinary offer is not limited by this. */
    fun fieldAllowed(password: Boolean, incognito: Boolean, noLearning: Boolean): Boolean = !password && !incognito && !noLearning

    /**
     * What the rule looks at besides the offer: [offerVisible] is [PasteOffer.visible]; [clipTextBlank] (only for a text clip), [numberField] and [clipIsNumber] keep
     * text out of number fields like HeliBoard's chip; [composing] and [hasSelection] hide it while a word is being typed or text is selected.
     */
    class Inputs(
        val on: Boolean,
        val passwordField: Boolean,
        val offerVisible: Boolean,
        val clipHasText: Boolean,
        val clipHasImage: Boolean,
        val clipTextBlank: Boolean,
        val numberField: Boolean,
        val clipIsNumber: Boolean,
        val composing: Boolean,
        val hasSelection: Boolean,
        val expired: Boolean = false,
    )

    fun show(i: Inputs): Boolean {
        if (!i.on || i.passwordField || i.expired || !i.offerVisible || i.composing || i.hasSelection) return false
        return if (i.clipHasText) !i.clipTextBlank && !(i.numberField && !i.clipIsNumber)
        else i.clipHasImage && !i.numberField
    }

    /** the chip's label: whitespace runs collapsed, cut at [PREVIEW_CHARS] with an ellipsis; dots for a sensitive clip */
    fun preview(text: CharSequence, sensitive: Boolean): String {
        if (sensitive) return SENSITIVE_PREVIEW
        val t = text.toString().trim().replace(Regex("\\s+"), " ")
        if (t.length <= PREVIEW_CHARS) return t
        var end = PREVIEW_CHARS
        if (Character.isHighSurrogate(t[end - 1])) end--
        return t.substring(0, end).trimEnd() + "…"
    }
}

/**
 * The life of one clip's offer, by events only. A clip is identified by its timestamp ([sync]); [endedStamp] is the clip whose offer ended last (persisted by the
 * caller, so a restart of the keyboard does not resurrect it).
 */
class PasteOffer(var endedStamp: Long = 0L) {
    var stamp = 0L; private set
    var live = false; private set
    var typedSince = false; private set

    /** shown now (in a field that qualifies): the offer is live and nothing was typed since the field opened or since the copy; with [keep] typing does not hide it */
    fun visible(keep: Boolean = false) = live && (keep || !typedSince)

    /** the clip now on the clipboard: a different clip than the offer's is a new copy (a newer copy replaces the offer; one that was never offered gets one) */
    fun sync(clipStamp: Long) {
        if (clipStamp == stamp) return
        stamp = clipStamp
        live = clipStamp != endedStamp
        typedSince = false
    }

    /** a text field opened (or restarted): typing starts counting from here */
    fun onFieldStart() { typedSince = false }

    /** a character was typed; with the chip visible that is the user's choice not to paste: the offer ends (unless the clip is [keep]ed) */
    fun onTyped(chipVisible: Boolean, keep: Boolean = false) {
        if (chipVisible && visible(keep) && !keep) end()
        typedSince = true
    }

    /** the clip was pasted, by the chip or by any other paste of the keyboard */
    fun onPasted() = end()

    /** swiped, long-pressed or closed away */
    fun onDismissed() = end()

    /** the kept clip is older than the chosen timeout */
    fun onExpired() = end()

    private fun end() {
        if (!live) return
        live = false
        endedStamp = stamp
    }
}
