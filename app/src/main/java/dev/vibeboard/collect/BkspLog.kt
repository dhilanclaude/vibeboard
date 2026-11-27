// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/**
 * One row of numbers per qualifying Backspace tap inside a committed word (export schema 43, `touch.bksp_log`; docs/engine-decoder.md, section "A Backspace
 * tap read as a missed letter"; docs/vibeboard-collect-schema.md). Numbers only, the privacy class of the tap sample's per-tap rows: key codes of the deleted
 * letter and of the letter typed after the Backspace, offsets in hundredths of the letter pitch, times in ms. No text.
 */
object BkspLog {
    val FIELDS = listOf(
        /** day number and build (versionCode) */
        "day", "build",
        /** the keyboard profile of the taps */
        "profile",
        /** where the deleted letter stood in the word (0 = first) and the letters of the committed word as typed */
        "pos", "letters",
        /** the key code the deleted tap typed, and the key code of the first tap after the Backspace (-1: the word ended there) */
        "deleted", "next",
        /** the Backspace tap's offset from Backspace's center, and the deleted tap's from the center of the key it typed (hundredths of the pitch; -9999 unknown) */
        "bk_dx_100", "bk_dy_100", "del_dx_100", "del_dy_100",
        /** ms from the deleted tap's touch-down to the Backspace's, from the Backspace's to the next tap's (-1: none), and the Backspace's own duration (-1: unknown) */
        "gap_before_ms", "gap_after_ms", "duration_ms",
        /** what the word's decision did with the readings (the word's qualifying taps given and searched; -1 when the decoder did not decide the word) */
        "considered", "in_reach",
        /** the best reading's lead over the typed string in quarter nats (-9999: none), whether it won the decision, whether the setting was on */
        "lead_4", "wins", "live",
        /** how the word ended: 0 kept, 1 changed by hand to the reading's word, 2 changed by hand to another, 3 restored to the typed string, -1 not known */
        "outcome",
    )
    const val MAX_ROWS = 500
    val OUTCOME = FIELDS.indexOf("outcome")
    const val UNKNOWN = -9999

    private fun off(v: Float, c: Float, pitch: Float): Int = if (v.isNaN() || c.isNaN() || pitch <= 0f) UNKNOWN else Math.round((v - c) / pitch * 100f)

    fun row(day: Int, build: Int, profile: Int, cand: BkspCand, letters: Int, next: Tap?, note: BkspNote?): IntArray {
        val d = cand.deleted; val b = cand.bksp; val g = b.geometry; val pitch = g.profile.pitch
        val lead = note?.lead?.takeIf { note.hyp != null && it.isFinite() }?.let { Math.round((it * 4).coerceIn(-4000.0, 4000.0)).toInt() } ?: UNKNOWN
        return intArrayOf(day, build, profile, cand.pos, letters, d.code, next?.code ?: -1,
            off(b.x, g.centreX(Keys.BACKSPACE), pitch), off(b.y, g.centreY(Keys.BACKSPACE), pitch),
            off(d.x, d.geometry.centreX(d.code), pitch), off(d.y, d.geometry.centreY(d.code), pitch),
            (b.downMs - d.downMs).toInt(), next?.let { (it.downMs - b.downMs).toInt() } ?: -1, if (b.upMs > b.downMs) (b.upMs - b.downMs).toInt() else -1,
            note?.considered ?: -1, note?.inReach ?: -1, lead, if (note?.wins == true) 1 else 0, if (note?.live == true) 1 else 0, -1)
    }
}
