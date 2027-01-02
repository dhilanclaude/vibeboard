// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * The input-connection calls on the path of a separator key (Space, Enter, a mark) after a word, and what the load-performance steps 2 and 3 do about them.
 * Comment only: the code is in InputLogic (handleSeparatorEvent, commitChosenWord), RichInputConnection (vbReadScope, vbCompleteCache) and is proved by
 * SpacePathReplayTest (same typed text, cursor, composing region, cache, strip, writes and learned words with the steps off and on; the read counts of every editor kind).
 *
 * Kinds: C = answered from the connection's cache (no editor round trip), R = read from the editor (the host app's UI thread answers: slow when it is busy),
 * W = write to the editor (asynchronous for the keyboard; but a read issued after a write waits until the app has processed it).
 * "text before" (getTextBeforeCursor) is C when the cursor is valid and the cache holds n characters or all the text in front of the cursor, else R (it then also
 * checks the answer against the cache, and reloads the cache, 2 more reads, when they disagree). getTextAfterCursor, getSelectedText and getTextAtCursor are always R.
 *
 * In order (handleSeparatorEvent = H, commitCurrentAutoCorrection = A, commitChosenWord = K), editor kind in brackets where it matters:
 *   before H, every key: vbRelearnCursor (R, only while the cursor is unknown and nothing composes), vbVerifyAgainstEditor (R x2-3: live selection, only for an unverified field,
 *       a resumed word or a backspace over "no text"), getCursorCapsMode (C; R only when the committed cache is empty and the cursor is not 0), beginBatchEdit (W)
 *   H  address form: text before(200) (C; R in a short cache or unknown cursor; only where the field's words are learned)
 *   H  cursor inside the composing word: finishComposingText (W) and a cache reload (R)          [rare]
 *   A  update pending (the key follows the last letter at once): getTextAtCursor = before(48, styles) + after(48) (R, R; always the editor), ngram context text before(48) (C/R)
 *   A  decision stale: the same getTextAtCursor again (R, R)                                      [rare]
 *   A  model wait (CascadeLive, at most the budget): no connection call (its context is text before: C/R)
 *   A  StrayJoin.atCommit: text before(typed + 64) (C; R in a short cache or unknown cursor), setComposingRegion (W) when a join is made
 *   K  word memory text before(typed + 3), model glue text before(900 + typed), learned capitals text before(typed + 40), learned corrections ngram + text before
 *       + text after (lazy), ngram context text before(48): all C with a complete cache, R otherwise; commitText (W); after it PrevCheck text before (C/R)
 *   A  after an autocorrection: commitCorrection (W)
 *   H  getCodePointBeforeCursor, isInsideDoubleQuote, addressBeforeCursor, textBeforeCursorLooksLikeURL, removeTrailingSpace: C (never the editor)
 *   H  vbSpacesBeforeMark: text before(4) (C/R), and before(1024) in address fields; deleteTextBeforeCursor (W)
 *   H  vbTryLetterEnd: text before(64) (C/R), second Space only; tryPerformDoubleSpacePeriod: text before(3) (C/R), then deleteTextBeforeCursor + commitText (W)
 *   H  commitCodePoint of the separator and of an automatic space (W); vbRejoinDomain text before(n + 3) (C/R) for a domain ending only
 *   after endBatchEdit: vbMarkContext: text before(8) (C/R) and text after(1) (R, whenever no word is composing: after every separator), ngram context (C/R),
 *       VbPredict key table text before(n) (C/R)
 *   posted after the event: the suggestion update: getTextAtCursor (R, R), ngram (C/R), model context text before(900) (C/R)
 *
 * Reads per separator key, from SpacePathReplayTest (before the first commit / in the event / in the messages it posts; old code, new code):
 *   healthy editor, cursor at the end, Space at once after the letter (update pending): 2 before the commit (getTextAtCursor), 3 in the event (+ text after(1)), 2 posted; the same old and new.
 *   healthy editor, slower typing (nothing pending): 0 before the commit, 1 in the event (text after(1)), 2 posted.
 *   short cache (an editor that hands out 60 characters, cursor at 300): before the commit 2.11 -> 2.00 (fast) / 0.78 -> 0.67; the text before(typed + 64) read is answered from the
 *       address read that came first.
 *   unknown cursor, editor answers: before the commit 6.00 -> 2.57 (fast) / 4.29 -> 1.43, in the event 9.43 -> 6.00 / 7.71 -> 4.86.
 *   unknown cursor, editor never answers (null): unchanged (a failed read is never kept, the next one may succeed).
 *
 * What step 2 does: inside one separator event the editor's answer to "text before" (flags 0, not null, cache unchanged by the read) is kept; a later read of the same event
 * that it can answer (same or fewer characters; a shorter answer than asked means that is all there is) is served from it when nothing was written to the editor and neither
 * the cache nor the believed cursor changed since, and when the answer passes the same consistency check against the cache that the read itself would have run (so a read that
 * would have reloaded the cache still goes to the editor and does). It is a memory for the main thread's reads of one event: the suggestion thread and later events never use it.
 * What step 3 does: commitChosenWord writes the word before word memory, the model glue, learned capitals and learned corrections run, when the cache is complete (then they are given
 * the same text before the cursor from a snapshot taken before the write, which is what the cache answered them in the old order); otherwise the old order.
 *
 * Not changed, and why: the getTextAtCursor reads of the synchronous update (the decision needs the text after the cursor; the text before it is checked against the cache by the
 * read, and a cache-served answer would skip that check: differs only for an editor whose answers disagree with the cache), the text after(1) of vbMarkContext (the mark guard's
 * counters use it; reading it later or from an earlier answer changes what is counted when the text after the cursor changes unseen), the address read (learning, in the order of
 * the recorder: VbPersonal.onAddress ends the field's pending word), vbKeyPrior and the posted update (already after the commit).
 */
internal object SpacePathReads
