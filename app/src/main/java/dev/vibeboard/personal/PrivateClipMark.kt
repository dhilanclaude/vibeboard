// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

/**
 * A clip that was first seen while a private field (password, no personalized learning, incognito) was in use is never recorded later. When the keyboard starts
 * (a restart of its process, or the incognito switch turned off) it reads the clip that is already on the clipboard, and no field is in view then; without a mark
 * that clip would be recorded in the clipboard history. What is kept is only the clip's time stamp (the number Android gives a clip when it is copied): no text
 * and no hash of the text, so there is nothing to guess a copied secret from. A new copy has a new stamp and is judged by its own field as before.
 */
object PrivateClipMark {
    const val PREF = "vb_clip_private_stamp"

    /** the stamp to keep when a clip with [stamp] was seen while the field did not allow recording ([mayRecord] false); null: nothing to keep (a clip without a stamp leaves no mark) */
    @JvmStatic fun toKeep(mayRecord: Boolean, stamp: Long): Long? = if (!mayRecord && stamp > 0L) stamp else null

    /**
     * Whether the clip with [stamp] may be recorded when it is read: [kept] is the stamp kept by [toKeep] (0: none); [atStart]: it is read at the start of the keyboard, not
     * because a copy was seen. The clip with the kept stamp never is. Where the system gives clips no stamp (Android 7 and older) a clip read at the start is not recorded,
     * because its field cannot be told; a copy that is seen is judged by its field.
     */
    @JvmStatic fun mayRecord(stamp: Long, kept: Long, atStart: Boolean): Boolean = if (stamp > 0L) stamp != kept else !atStart
}
