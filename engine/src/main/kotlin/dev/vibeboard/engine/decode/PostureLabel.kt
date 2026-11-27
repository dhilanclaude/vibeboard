// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * The text of the "Show detected posture" badge for a posterior over (two thumbs, right thumb, left thumb): the most probable posture and its
 * probability in percent. Two thumbs when it is at least as likely as one thumb (right and left together); else the side when one side reaches
 * [PostureDetector.DECIDE_MIN] (the same threshold the decision uses); else "1 thumb (side?)" with the one-thumb probability. A trailing "*" marks that
 * the posture's own key centers are deciding taps: [live] (the switch) and a one-thumb side past the threshold, or one thumb with the side unknown at
 * [PostureDetector.ONE_MIN] (the mixture of both one-thumb models).
 */
object PostureLabel {
    fun text(post: DoubleArray, live: Boolean): String {
        if (post.size < 3) return ""
        val one = post[1] + post[2]
        if (post[0] >= one) return "2 thumbs " + pct(post[0])
        val side = if (post[1] >= post[2]) 1 else 2
        return if (post[side] >= PostureDetector.DECIDE_MIN) (if (side == 1) "right " else "left ") + pct(post[side]) + (if (live) " *" else "")
        else "1 thumb (side?) " + pct(one) + (if (live && one >= PostureDetector.ONE_MIN) " *" else "")
    }
    private fun pct(p: Double) = Math.round(p.coerceIn(0.0, 1.0) * 100).toString() + "%"
}
