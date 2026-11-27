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
 *
 * There is no timer. The chip's life is a function of events on the clip ([PasteOffer]): a copy creates an offer; the offer is shown whenever a text field is
 * open and nothing has been typed in it since the field opened (or since the copy); it ends when the clip is pasted (by the chip or by any paste of the keyboard),
 * when a character is typed while the chip is visible (the user chose not to paste; the clip is not offered again), when the chip is swiped or long-pressed
 * away, or when a newer copy replaces the clip. Never in a password field; a clip that the app marked as sensitive shows the paste icon and dots, never any of
 * its text.
 */
object PasteStrip {
    const val PREF = "vb_strip_paste"
    const val DEFAULT = true

    /** the timestamp of the last clip whose offer ended (a number, no text): a restart of the keyboard does not bring an ended offer back */
    const val PREF_ENDED = "vb_strip_paste_ended"

    /** characters of a clip's text shown at most (the view ellipsizes further to the slot's width) */
    const val PREVIEW_CHARS = 40

    const val SENSITIVE_PREVIEW = "••••"

    /** the one offer of the keyboard process */
    val offer = PasteOffer()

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
    )

    fun show(i: Inputs): Boolean {
        if (!i.on || i.passwordField || !i.offerVisible || i.composing || i.hasSelection) return false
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

    /** shown now (in a field that qualifies): the offer is live and nothing was typed since the field opened or since the copy */
    fun visible() = live && !typedSince

    /** the clip now on the clipboard: a different clip than the offer's is a new copy (a newer copy replaces the offer; one that was never offered gets one) */
    fun sync(clipStamp: Long) {
        if (clipStamp == stamp) return
        stamp = clipStamp
        live = clipStamp != endedStamp
        typedSince = false
    }

    /** a text field opened (or restarted): typing starts counting from here */
    fun onFieldStart() { typedSince = false }

    /** a character was typed; with the chip visible that is the user's choice not to paste: the offer ends */
    fun onTyped(chipVisible: Boolean) {
        if (chipVisible && visible()) end()
        typedSince = true
    }

    /** the clip was pasted, by the chip or by any other paste of the keyboard */
    fun onPasted() = end()

    /** swiped or long-pressed away */
    fun onDismissed() = end()

    private fun end() {
        if (!live) return
        live = false
        endedStamp = stamp
    }
}
