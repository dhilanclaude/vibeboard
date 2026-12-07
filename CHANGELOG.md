# Changelog

All published versions of Vibeboard, newest first. Every one so far is a pre-release (a test build for friends, not a finished release);
see "Versioning" below. The full release notes are on the repository's Releases page.

## Versioning

Version names look like `0.3.1-rc7`. The part before the dash is the plan: `0.3.1` is the release the pre-releases lead up to. `rc` means
"release candidate": a build the maintainer thinks could be the release, offered for testing; `rc7` is the seventh of them, and a later number
replaces an earlier one. `dev` (for example `0.3.2-dev1`) means a development build between releases, which is not published as a release.
Until a version has no dash, expect bugs and changes from one build to the next. Builds are signed with one release key, so each installs over
the one before it as an ordinary update and keeps what the keyboard learned.

## Unreleased

- **Fix: a damaged learned-words file no longer hangs or crashes the keyboard.** Reading a damaged file of learned words could read outside its data, and a file whose internal links led in a circle (also possible after a word with a control character was learned) made the clean-up of the file run on without end. Both are now detected: the damaged file is dropped and a new, empty one is started, and a word with a control character that cannot be stored is not learned.
- **Fix: a hand-made model file with a malformed tensor or duplicate vocabulary entries could crash the keyboard at load; such files are now refused at import.** A tensor with a dimension of 0 or too many elements, a vocabulary that lists the same word twice, and impossible layer or expert counts in the header are refused with a reason when the file is chosen; a model installed earlier with such a header is not loaded either and no longer ends the keyboard process.
- **Fix: a damaged or hand-made dictionary file could crash the keyboard; such files are now rejected or read safely.** Opening a dictionary file whose header size was wrong, or that was cut off, and then typing in its language, could read outside the file or, with a very long word, write over the keyboard's memory. A file whose header does not fit is now refused (it shows as not usable, as for any other broken file), and a file that is cut off in the middle of a word list is read as far as it goes. Dictionaries that are intact are read exactly as before. A word that is not removable from a damaged learned-words file, a touch outside the keyboard area, and a few other rare edge cases no longer read or write outside their data either.
- **Fix: the learned capitals and corrections are read again at the next field start when the keyboard process started while the device was locked.** Before, they stayed unread (not applied) until the first change forced a load, like the learner before the previous fix.
- **Fix: the learner of the key and word decisions is read again at the next field start when the keyboard process started while the device was locked.** Before, a start behind a locked screen (an update at night, or the new process right after the first unlock) left it unread for the life of the process: learned weights were not used and nothing was learned.
- **Fix: the keyboard no longer crashes when the system starts input without an editor description.** The start of an input read the editor description before checking that there was one.
- **Fix: a restart of the same input that only turns "no personalized learning" on now closes the collection gate.** Before, the keyboard kept using the settings of the previous start, took the field for an ordinary one and collected and learned from it.
- **Fix: a suggestion you removed with the bin icon no longer comes back** as a completion, as the word the keyboard corrects to, or as a swipe result. Only the keyboard's own dictionary suggestions respected the removal before.
- **Fix: the close button of the clipboard suggestion stays whole and tappable when the copied item is an image** (with the paste chip setting off). The picture no longer pushes it out of the strip.
- Clipboard history: a clip that was copied again after the keyboard restarted no longer moves an older entry back in time (an entry you had just unpinned could be deleted at once), a copied text is no longer mistaken for a saved picture that has the same name, and a huge text (over 500,000 characters) is no longer saved to the history, where it could make the whole history unreadable. It can still be pasted from the system clipboard.
- **Fix: with a default skin tone chosen, couples and kisses (for example the couple with heart) are no longer shown in two different tones**, and an emoji the system font cannot draw in that tone is no longer missing from the emoji panel; it is shown in its neutral tone instead.
- **Fix: Backspace over an emoji written in text style (with the text variation selector) deletes the whole emoji in one press** instead of first removing an invisible character.
- **Fix: an emoji picked from the suggestion strip is no longer added to the recent emojis while incognito.**

## 0.3.2-rc18 (2026-12-07, pre-release)

Everything that changed since 0.3.2-rc7, the last published build. **0.3.2-rc8 to rc17 were drafts that were never released**: their changes are part of this section, and there is no rc8 to rc17 build to install. Development builds (`0.3.2-devN`) in between were not published.
Updating keeps your settings and everything the keyboard learned. A value you set yourself is kept in every case.
**Default that changes for existing installs: "Let the keyboard choose" is on** (a new setting; the setup also asks, with Yes preselected). The keyboard may then pick a few speed and correction settings itself, but only settings you never changed (a value stored by hand, or kept for you by an earlier update, stays as it is). It never touches the key target mode, the touch tail or the swipe start. A "Wait for the model" you never set (80 ms since rc7) may then move between 60 and 120 ms. **Only for new installs:** swipe typing is on and a swipe starts after 100 percent of a key's width; an install made before keeps what it has. Everything else that is new is off or changes nothing until you use it. (The statistics counters older than 26 weeks are folded into one older entry: no visible effect.)

- **Fix: a model job that finishes after the model was replaced no longer delivers the old model's result.** The answer is dropped as superseded instead of being applied to the new model's work.
- **Fix: a finished model answer is no longer reused for a later word of the same spelling, and a request that ended without an answer is asked again** instead of staying marked as answered.
- **Fix: a layout without the 26 letters no longer throws an error in the decoder shadow, and the comparison model's counters no longer count a discarded sample twice.**
- **Fix: health counters.** The cold start is counted once per process, the health counters are kept while a private field is open, and a damaged store is counted once per load attempt instead of repeatedly.
- **Fix: a canceled touch (the system takes the touch away) while a long-press menu is open no longer types the menu entry under the finger, and the menu closes even when the system lists the other finger first.** Before, the menu stayed open and ignored the next touches.
- **Fix: closing or recreating the keyboard in the middle of a long press no longer leaves the long-press picture of the moving letters and key shapes stuck.**
- **Fix: the moving letters of the letters page are no longer drawn on the symbols page** after a page switch (until the next key).
- **Fix: Erase collected data also drops the key targets held still (pause) and no longer lets a function built from the erased statistics decide taps.** The shared key geometry cache can no longer pair a keyboard with another keyboard geometry when two threads ask at once.
- **Fix: Fix this message no longer makes a correction you blocked on the review screen.** A blocked pair is skipped and the next best correction can still be proposed.
- **Fix: Fix this message leaves the name after Dr., Mr., Mrs., Ms., Prof., St., Jr., Sr., vs., etc., e.g. and i.e. alone.**
- **Fix: Fix this message leaves words with a capital inside (iPhone, camelCase, eBay, PDFs) alone.**
- **Fix: Fix this message no longer changes the piece of a word that a selection cuts.**
- **Fix: Automatic settings: a tournament of thread arrangements that could not decide no longer starts again at once.** It now rests for 10,000 typed words before the next one.
- **Fix: Automatic settings: the words typed in the first field after the keyboard starts are counted.**
- **Fix: Automatic settings: a crash right after the keyboard starts no longer loses the learned list.**
- **Fix: Turning Automatic off puts the standard thread arrangement back in the running keyboard at once.**
- **Fix: the Long-press menus screen no longer offers a "Function key" page for an ordinary comma or period key.** Keys that only type a comma or a period (the top row of the dvorak layout, the keys of the phone and number pages) got a "Function key: Comma/Period" page whose edits changed nothing, and their character could not be changed. The page is now offered only for the keys a function key edit really reaches; the other keys are ordinary keys. Stored edits are unchanged. No setting or default changed.

- **Fix: a hint chosen for a long-press menu no longer removes the key own-letter entry** (Add each key own letter), and no longer freezes the menu order.
- **Fix: one damaged entry in the stored long-press menus, letters or function keys no longer drops the valid ones next to it.**
- **Fix: the Reset all keys confirmation also names the changed letters it resets.**
- **Fix: a backup zip restored on the phone that made it brings the learned data back.** The learned parts in the zip were taken for the phone's own automatic copy and skipped (for example after "Erase collected data"). They are merged now, like a zip from another phone; the phone's own automatic copy is still never re-imported. Restoring the same zip again after a restart adds its numbers again (the merge adds statistics).
- **Fix: a damaged settings file in a backup zip no longer wipes your settings.** The file is read first; if it cannot be read the restore stops with an error and your current settings stay.
- **Fix: Import words.** A file with decomposed accents (e and a separate accent mark) gives the same word as the typed one, a letter with only a mark is not a word, and words with U+200C or U+200D (Persian and other scripts) or a middle dot (Catalan "col·legi") are kept instead of skipped.
- Deleting the language model and then importing a different one now starts the automatic settings measurement over; before, values measured on the old model stayed in force.
- Turning the phone while a model file is being imported no longer leaves a hidden full-size copy on the disk; a finished verified copy is installed, any other is removed.
- The second model folder (the comparison model, or the main model after the roles are swapped) is now left out of Android backup and device transfer like the first one.
- **Fix: the automatic settings' old list is not lost when the keyboard first starts before the first unlock.** The list that 0.3.2-rc15 and older kept in the other preferences file is adopted at the first field after the unlock, not given up when the first start happens on the PIN screen after a restart.
- **Fix: "Erase collected data" and "New identifier" remove the share file.** The file made for the share sheet stays in the app's cache; it holds statistics with the old identifier and is now deleted with them.
- **Fix: "Undo all" in the review of "Fix this message" works with a struck-through change.** A change you edited over is left as you wrote it, and all the others are put back (before, nothing was undone).

- **Fix: Fix message keeps the apostrophe style of your text and treats the start of a selection as the start of a sentence.** When the text around a fix uses curly apostrophes, the fix is written with curly ones too (and straight with straight). When you select part of the text, the first word of the selection is checked as the start of a sentence, as it is when the whole box is checked.

- **Fix: the statistics are no longer lost after a brief failure to decrypt them.** The optional statistics are stored encrypted. If the key could not be used for a moment (for example right after the phone starts), the keyboard fell back to its older complete copy (up to 30 minutes old) and its next save deleted the newer pieces, losing the difference. It now retries three times and, if it still cannot read them, leaves everything as it is and merges the counts in memory with the stored ones later. It falls back to the copy only when the key is gone for good.

- **Fix: a failed restore of a backup no longer deletes your learned data.** Restoring a backup file inside the app (Settings > Advanced > Backup and restore) set the old folders aside before reading the file. If the file had nothing to restore, or anything went wrong, the failure path deleted the folder that holds your user-history dictionary, your own dictionaries and your blocked words instead of putting it back, and a store that saved while the restore was running could make the rest of the old folder be thrown away as well. A failure now puts back exactly what was set aside, and an old folder wins over one made in the meantime.

- **Fix: the list of blocked words no longer loses a word when you edit it quickly.** Two quick edits of the blocked-words list (hiding a word and then another, or removing one) could lose one of them, so a word you had blocked came back after the next restart, or the edit failed with "could not replace". The edits are now done one at a time.

- **Fix: "Erase collected data" also removes leftover damaged statistics files.** When a statistics file could not be read the keyboard sets it aside (the newest two are kept); Erase left those copies on the phone. They are now removed too.

- **Fix: "Let the keyboard choose" no longer starts from zero every time the keyboard restarts.** What the keyboard counts for its automatic choices (typed words, the answer times of the model, the comparisons of settings) was saved in a different preferences file than the one it was read from, so every restart of the keyboard process lost it and nothing could ever reach the amount of evidence a choice needs. The counts now live in the settings file, the switch and the "set by you" check at a field start read that same file, and the last saved counts of the old place are taken over once. Nothing you set is changed; the choices still need the same amount of evidence, so the first ones still take a while. What was counted before this fix was never saved and cannot be recovered.

- **Fix: a lit Shift, Backspace, ?123 or Enter is one clean lit area.** With "Light up keys while pressed" on the resized area, these keys were lit with a shape that was cut at the keyboard's edge by a diagonal (a triangle at ?123 and Enter, a bump at Shift) and, until the shape was ready, with the key's ordinary pressed background under the printed rectangle as well, which doubled the light on part of the key. The region of such a key is now closed along its own cell, and a key whose region is not ready yet (or has none) is lit as its printed rectangle alone, without the pressed background. The printed-key choice is unchanged.

- **Fix: a lit function key is lit as its resized area.** With "Light up keys while pressed" on the resized area and "Key targets over function keys" on, Shift, Backspace, ?123, Enter, the language key and the like were lit as their printed rectangle, while letters were lit as the area the key targets give them. The lit area of a function key (and, when the key shapes are drawn, of the space bar, comma and period) is now its region in the same decision map as the key-shape picture, found on the first press of such a key and shown as soon as it is ready (the printed key is lit until then). With function-key targets off, or with the printed-key choice, nothing changes.

- **Fix: the pause key resizing button holds the labels still, and updates them at once.** The button has three states: one tap holds the key targets still for the next key only (the next key you press, or the next field, ends it), a double tap within the system's double-tap time locks the hold until you tap the button again (it survives text boxes, app switches and rotation, but not a restart of the keyboard and is never stored). While held, the keys sit at the centers the keyboard learned for them, without the effect of the words before. The labels now update at once when you tap the button (they used to lag by about a quarter of a second), and a held layout no longer moves when you press Shift or Caps Lock, when learned positions update, or when a picture of the key shapes was being drawn as you tapped. The hold ends if the button or the key targets are turned off.

- **Fix: key labels in web-address fields follow the keys like elsewhere.** In URL fields the moving labels were not shifted along with the learned key centers; they now are, as in other fields, and the hold above works there too.

- **Fix: in the Firefox address bar, typing after its inline completion replaces the completion.** After a tap made Firefox complete the address (a selected suffix), the next letter was appended after the completion instead of replacing it. The keyboard had resumed the word under the cursor before Firefox selected the completion and never heard about the selection; it now checks the text field once on the first key after resuming a word, and rebuilds its idea of the text if the real selection differs. It could not be reproduced on an emulator, so this is checked by tests and by the Chrome address bar, not yet by the Firefox on a phone.

- **The editor trace now also covers web-address fields when "also in private fields" is on.** The optional developer trace (Developer > Editor trace) used to leave web-address fields out entirely; with the private-fields switch on it records them too, it records no text as such: lengths, positions, flags, the key codes of key events (a key code can be a letter) and the package name of the app of the field. Outside private fields it also records short keyed fingerprints of some texts (made with a secret that exists only in memory, so they cannot be matched against guesses); in private fields, which it records only with that switch, it records no fingerprints.

- **Fix: a word you typed correctly is no longer turned into another real word by the spelling models.** A typed word that is a real word (for example "lake") could be replaced by a different real word ("like") when the spelling models judged one vowel slip more likely than the thumb's own touches; the first-draft rule only looked at the final comparison, but the spelling models also offered real-word readings of clean taps earlier. A typed word that is in the dictionary (a common enough word) is now decoded with both spelling models off, so its own letters stay unless something else, such as a missing space or your own corrections, applies; where your thumb really landed between keys still counts, and your own words are not blocked. Vowel slips are also priced by position (which vowel in which place) from a public list of real misspellings. Real misspellings such as "teh", "recieve", "seperate", "definately" and "tommorow" are still fixed. On simulated typing the spelling channel makes fewer false corrections and keeps its fixes. (Rule version 42.)

- **Fix: the Fix message status row no longer makes the keyboard jump.** While "Fix message" was checking, its status box was about twice as tall as the box that showed the result, so the keyboard and the app above it moved up and down while the fixes flashed and hid them. The three states (checking, "N fixes", "no changes") and the refusal message now share one fixed row height, with Cancel or Close on the row and the text limited to two lines. The review you open yourself stays taller.

- **New numbers-only measurement in the background: separate context weights for the first letters and the later letters of a word.** The keyboard already learns one weight that says how much the words before count against what your thumbs touched. It now also fits one weight for the first letters and one for the later letters, from the same already-labeled taps, and keeps a paired score of how often each would have been right. Nothing you see changes and every decision stays exactly the same (tests compare 10,000 decisions with the measurement on and off); it only collects numbers so it can later be judged whether two weights are better. The export gets the new numbers (`learn_gamma_split_*`; export format 56); no letters or words.

- **Fix: the main settings entry says a published model is verified.** "Language model: Model imported (not verified)" was shown for a model whose SHA-256 matches a published one (distilgpt2, tt38m), while the Language model screen said it matched. The entry only knew the catalog of the first model. Both now use one check of the file's hash and size, so a published model reads as verified in both places.
- **Fix: "The last load of the model did not finish" appears only when that is true.** It was shown grayed out ("Needs a model whose last load did not finish") the rest of the time. The row is now hidden unless the last load really did not finish; it is also no longer a result of the settings search.

- **New: "Fix message", a toolbar key that fixes the typos of the whole text box in one tap (off until you switch it on in Settings > Toolbar).** Tap it and the keyboard reads the text field, checks every word with the language model using the words before and after it, and fixes what it finds at once. Each fixed word flashes with a fading highlight, the way an autocorrected word does (in apps that show that), and a one-line summary above the keyboard names the fixes. Tap the key again, or the summary, to review them: tap a fix to undo just that one, or "Undo all". The review stays until the text is changed in a way that would make the positions unsafe; then it says so and changes nothing. It works with any language model: it is tuned for the Vibeboard tt38m and for distilgpt2, and with any other model it proposes fewer, surer fixes and says "Fix message is not tuned for this model; fewer fixes are proposed." in the summary. It never works in password, address or number fields, never touches numbers, links, names in capitals or words you taught the keyboard, and keeps nothing: the text stays in memory only while the review is available (numbers-only counters of presses, fixes and undos). The most common misspellings (recieve, wierd, definately, ...) are now fixed whenever the language model does not clearly object, and swapped "ie"/"ei" elsewhere more readily.
- **Key layout: the symbols page and the shifted symbols page can be edited too** (Settings > Preferences > Long-press menus, "Page": Letters, Symbols, More symbols). Pick a key of the page: "Change character..." gives it another one (label and output change together; a character that another key of the page has swaps the two), the long-press menu of the key can be edited as on the letters page (add, remove, move, hint, special keys), and "Reset all keys of this page" brings the page back. The edits are the same for every language and every symbols layout, they go by the key's character. The keys of the number row and the function keys of these pages (back to the letters, Enter, Backspace, space) are not changed in this step, so every page keeps its way back. Nothing is stored until you change a key; no setting or default changed.
- **Change for new installs: swipe typing is on, and a swipe starts after 100 percent of a key's width.** A fresh install now has "Swipe typing" switched on, and the swipe start distance is 100 percent (it was 75). Nothing changes for an install made before: if swipe typing was off (by default or by choice) it stays off, if it was on it stays on, and a start distance you never set stays at 75 while one you set stays as it is. The swipe start delay is unchanged. The automatic settings never touch swipe typing. "Use the recommended defaults" now also brings swipe typing and the start distance to these defaults on an existing install.

- **Key layout: the number row, the number pad, the phone pages and the number field page can be edited too** (the same "Page" chooser: Number pad, Phone, Phone symbols, Number field; the number row is on the Letters and Symbols pages). A digit of the number row can be given another character (two digits swap when one takes the other's), "Reset the number row" brings it back; the number row is the same on every page and layout, and what the keyboard learned about where you tap a digit stays with the key's place (the digits swap their learned aim too; a digit made another character leaves its place's data waiting). The keys of the number pad, the phone pages and the number page (digits, plus, minus, star, ...) can be changed and their long-press menus edited like those of the symbols page; their function keys (space, Backspace, back to the letters, Enter) are not changed, so each page keeps its way back. Nothing is stored until you change a key; no setting or default changed.

- **Function keys on the other pages too** (the same "Page" chooser: tap the page's Backspace, space bar, Enter, abc / ?123 key, shift-like key, comma or period). "Change action..." (another function key or a special key), "Text..." and "Icon..." work as on the letter pages, and "Reset all keys of this page" brings the page's function keys back. The edits are per page: the symbols page, the shifted symbols page, the number pad, the phone page, the phone symbols page and the number field page each have their own. Every page keeps a way to the other pages (the way back to the letters, or to the other phone page), an Enter key, a Backspace key and a space bar, where it has one (the number field page has no way back and is not blamed for it): an edit that would take one away is refused with the reason, and a stored set that would is ignored. The cursor pad, the emoji panel and the clipboard panel are not editable yet; adding or removing keys of a bottom row is not part of this. No setting or default changed; nothing is stored until you change a key.

- **New: "Let the keyboard choose" (Settings > Let the keyboard choose; also a step in the setup).** Speed and correction settings are hard to understand, so the keyboard can pick some of them for your phone from its own measurements, and tells you what it chose: each setting it controls reads "Automatic (currently X)" with one plain line of why. On by default, and setup asks ("Yes" is preselected). **A setting you already set by hand stays yours:** only a setting you never changed can be automatic, and changing one yourself takes it out of automatic ("Back to automatic" returns it). **What it may change:** the model wait (60 to 120 ms); how the model's threads run (the standard arrangement, the phone's fast cores only, or spinning, with their spin and wait); how often the model measures in the background; "Use learned decision weights" (only ever switched on); "Correct spelling mistakes"; "Key targets over function keys"; and four typing settings that were added last: "Comma and period odds from the language model", "Split run-together words", the repair of a missing space and of a stray space, and the number row by touch. Each of those is decided by a background comparison: the keyboard also works out what the other setting would have done and checks it against what you finally wrote. The comparisons need enough cases (at least 60 for a switch, a clear win), the repairs are switched off only when clearly harmful and measured again after 40,000 words. The scoring method, model threads and idle unloading are labeled; the context weight already learns by itself. **Rules (version 2):** the model wait changes only from pooled evidence of at least 1,500 decisions, by one step, and only for a clear gain, and it rests 2,000 words after any look; the background measuring rate has a dead band; thread arrangements are compared in a fresh tournament each time with statistical tests and must not use more than 110 percent of the processor time; the other settings are changed only on clear evidence, and "keep" is decided only on a clear loss. **Safety:** if the model's answers come late (in time less than 90 percent, and not better than before the choice), the keyboard goes back to the standard setting at once; after a crash or a freeze of the previous run the choices of the last 5,000 words are undone and choosing pauses for 10,000 words (this needs the optional statistics, which count crashes, to be on). A change is made only when a text box opens, never while you type, and every change is listed under "What changed". **It never touches** the key target mode, the touch tail, the swipe start, or anything you set by hand. Stores one short list of numbers; the export gets an `auto` member. The model-based choices need a language model (without one the rows read "Needs a language model"). A review of the first version found and fixed nine mistakes (a trial arrangement kept after a restart, Erase leaving the automatic state, a restored backup overwritten, Revert not re-applying the threads, "Keep what it chose" storing a trial value, rows not showing the value in effect, a stored switch-off acting as on until the first text box, a cut-off stored list, and the number-row comparison running in private fields).

- **New: a known-phrase typing test** (Settings > Developer > Testing > Typing test; a testing tool, not part of setup). It shows short public phrases one at a time (10, 20 or about 5 minutes), you type each into a text field with the keyboard exactly as you use it, and a result card gives words per minute, the error rate and the change against the last session; there are a progress bar, "Skip phrase" and "End session". Because the phrase is known, any difference in your final text counts as an error. Only **numbers** are saved (speed, characters and words wrong and in which class, words the keyboard changed and whether to the right word, backspaces, time, the week, the build and a fingerprint of the changed settings), never the text you type; they appear in the data export as a `typing_test` member (export format 53) and in the numbers-only share file by its own rules, and "Delete test results" or "Erase" removes them. The 145 phrases were written for this project; the well-known MacKenzie and Soukoreff set is not bundled because its published copy states no license.
- **The typing test now records the many instances where you went back to fix things** (numbers only, as before). For every phrase it counts the words that were wrong when the keyboard committed them (after its own correction, before you changed anything) next to the words wrong at the end, the words you fixed by hand afterwards (right away by backspacing into the word, or later by moving the cursor back), how many times you moved the cursor back, and which kind of Backspace you pressed: one that undid a keyboard correction, one that deleted your own typo, one that deleted whole words. The result card shows "wrong when each word was committed" beside "wrong at the end". Export format 55; older saved sessions still read.
- **Fix: the typing test now types with the keyboard as it really is.** The test field belongs to the keyboard's own app, and the keyboard leaves its own app's fields alone completely, which also switched off the word decoder and the key-target model there: a test typed in it measured the stock keyboard. The test field now gets the same machinery as an ordinary field (and, as before, nothing is kept or learned from it). Results recorded before this change were typed without the decoder and the key-target model.

- **Fix: a long press that the long-press map places on a key without a menu (such as a digit) now goes to the closest key with a menu in that map.** With "Long-press symbols use" set to learned (or printed), holding a key whose region reaches into the number row could open nothing at all (the known issue of 0.3.2-rc7). A menu that would show nothing counts as no menu. Inside the space bar's own cell nothing changes.

- **Fix: "Complete words with Space" never replaces a word you typed.** With the setting on, Space could turn a finished word into a longer one ("have you not" became "have you noticed"). Space now never inserts a completion when what you typed is itself a word the keyboard knows (the dictionary, your own words, imported words); the completion is still offered as a tap on the suggestion strip. On simulated typing the setting now saves fewer letters (about 285 per 1,000 words, was 509) and is wrong far less often (0.08 per 1,000 words, was 0.48).

- **Fix: a mark typed after a mark that added a space goes before that space also when you come back to the text.** Typing "word)" and then a comma gave "word), ", but after tapping away and back, a comma after "word) " gave "word) ,". After a word and a space it already moved the comma before the space. The same now holds after any character that gets an automatic space after it (the marks . , ; : ! ?, closing brackets, a closing double quote), followed by one space, using the same list as typing straight through. An opening bracket or quote, a mark at the start of the field or after a space, and two or more spaces are left as before. One change: a mark typed after "word. " or "word, " after coming back now also goes before the space, as when typed straight through.

- **Fixed: the key-shape picture is no longer dropped at random, and "Show in settings" cannot be lost.** The check that a traced picture of the key shapes is right also looked at the empty strip along the keyboard's edge, where nothing is drawn, so a correct picture failed it often and the last picture stayed on screen. A tap on "Show in settings" (or on a row that opens a screen) used to be a 50 ms signal that a busy phone could miss; it now waits until the screen has taken it.

- **New: "Your changes" at the top of the settings list.** A read-only list of every setting that is not at its default now, including a value an update kept from an
  earlier version. Each row shows the setting, the screen it is on, your value and the default in words; a tap on the row shows the setting on its screen, and "Revert"
  puts that one setting back to its default after a confirmation ("Revert all" does it for the whole list, with a stronger one). A reverted setting follows the recommended
  default again, now and in later versions (as "Use the recommended defaults" does). Settings of the Developer screen, counters and what the keyboard learned are not listed.
  The screen is found by the settings search ("changes", "revert", "default"). Nothing was moved or renamed.

- **Two sets of numbers that show where a missing letter went, and what a fixed word looked like to the keyboard.** Nothing you see changes. (1) A tap ledger counts what every touch on the keyboard ended as: a letter, a function key, or nothing, and for nothing why (a second finger or a very quick repeat tap treated as noise, a long press that ended without choosing, the swipe guard, a lift over no key, a cancelled touch), kept apart from swipes, which are no loss. When you later fix a word by inserting one letter, it also says whether a touch had been lost near that position and time, so it can be told whether missing letters are lost taps or missed ones. (2) The record kept about a word you fixed by hand now also holds the score gaps of the final word, the dictionary status of what you typed, how common the words are (a rank band, never the word), the time since the word was committed and the final word's own scores, so that a later fix can be tested against a different rule without new data. All numbers only, no letters or words; they appear in "Export logs" (export format 53) and in the share list of counter names; the size of an export grows by about 40 bytes per hand-fixed word plus about 40 counters.

- **Less processor time for background jobs, same results.** Joining a stray space (the keyboard trying again after a Space tap) takes about half the processor time, the word search itself (the decoder) is faster too because it continues from the previous search instead of starting over, and saving the statistics takes about two thirds less. The answers are identical (checked on more than 200,000 test results); the statistics file is about 7.5 percent larger. Measured on a test machine and the emulator, where whole-process processor time stayed within noise; the effect on a phone's battery is not known.

- **Robustness: typed words no longer reach the system log or crash reports.** Four log messages used to contain words you typed; they now hold lengths only. Also fixed: an unreadable learned-data file is set aside (kept as a `.bad` copy, the newest two) and the keyboard starts a fresh store instead of silently stopping its saves; restoring a backup and installing a model are crash-safe (the old data stays until the new is complete); stale temporary files are swept at start; less work on the main thread (a process lookup, reverting a setting, parsing imported words, the data screen's refresh, the second Space tap of a stray join); the background queue of key-target comparisons is bounded (64); and a few small crash and leak fixes (a race in the touch model, the large word list's checks, a leak of the settings screen).

- **Android's backup: clipboard history is never in it; learned data only while you allow it.** The clipboard history is never included in Android's automatic backup. Learned words, your typing history and the dictionaries built from them are included only while "Back up learned data" is on. No new data is stored.

- **The hidden test hook switches itself off after an hour.** The tool used by the project's own tests (off by default) now turns itself off one hour after it was switched on.

- **Statistics counters older than 26 weeks are folded into one "older" bucket.** The optional statistics used to keep every week forever; weeks older than 26 are now added together into a single older entry, so the file stops growing and lifetime totals stay exact. No visible effect for months.

- **More numbers-only counters:** `health.store_bad` (an unreadable data file was set aside), `strayspace.busy_dropped` and `keytarget.queue_dropped` (background work skipped instead of waiting), and the counters of the background comparisons of the typing settings above. Numbers only.

- **New numbers-only counters in the optional statistics.** How many key-shape pictures were made and how many were not (`keyviz.pictures`, `keyviz.not_made`), the background comparisons of "Let the keyboard choose" (`spell_shadow`, `fnshadow`, `auto`), and the tap ledger (`ledger`). Counts only, never letters or words; nothing is shared unless you tap Share.

## 0.3.2-rc7 (2026-12-03, pre-release)

Everything that changed since 0.3.2-rc6, the last build published before it. Development builds (`0.3.2-devN`) in between were not published.
Updating keeps your settings and everything the keyboard learned. A value you set yourself is kept in every case.
**One default changes for existing installs:** "Wait for the model" goes from 60 to 80 ms (defaults generation 13; an install that never set the slider follows it,
one that stored a value keeps it). "Split run-together words" stays on, but it now splits fewer names, brands and compounds (the large-dictionary guard below).
Everything else that is new is off or changes nothing until you use it.
**Known issue (fixed in the next build):** with learned long-press positions, a long press whose spot lands in the number row's area can still open nothing.

- **Import words** (Settings > Your data and privacy > "Import words"). Teach the keyboard a list of words once: the names in your contacts (the contacts permission is asked for at that moment only, and given back afterwards unless the contacts dictionary uses it), a text file you pick with the system file picker (no storage permission), or a list you type or paste (one word per line, or separated by commas or spaces). Every source shows a preview first: words the keyboard already knows are marked and start unticked, and you can untick any word. Imported words are treated as your own: kept as typed, offered as suggestions and never split into two words. They are private: they live in the personal language store, flagged as imported, and are left out of the backup copy, the backup file, the numbers export and the share screen. "See and remove imported words" lists them with Remove for one word and Remove all. A new phone does not get them back from a backup: import them again. No network access is added.

- **Function keys keep their place's learned aim when you change what they do.** What the keyboard learned about where you tap Shift, Backspace, comma, period, space, Enter and the symbols key belongs to the key's place, not to what the key does: if you swap two function keys (or put another one in a place), the key that stands in a place uses that place's learned aim, new taps count for the place, and putting things back gives everything back unchanged (nothing is copied or deleted). A key the keyboard keeps no statistics for (the clipboard, emoji, ...) leaves its place's data waiting. Works the same way as for letters. No setting or default changed.

- **"Wait for the model" is 80 ms by default (it was 60).** On the phone this was tested on, most model answers that missed the 60 ms wait arrived 61 to 80 ms after Space; the longer wait takes about a quarter of the misses for under a millisecond of extra delay at Space on average. An install that never set the slider follows the new default; a value you set yourself is kept. Behind the scenes the keyboard now also counts (numbers only, no text) why the model had not answered when Space came.
- **Fix: a long press that began on a key with a long-press menu never lands on a key without one.** Where the key map ("Long-press symbols use": moving, learned or printed) gives part of a letter's printed cell to a key that does nothing on a long press (a digit without a menu, the space bar set to "nothing"), the long press now goes to the closest key of that same map that has a menu. A key whose map key has a menu keeps it, and a press that began on a key without a menu is unchanged. The earlier space bar case (a long press on another key's printed cell opens that printed key's menu) stays as a special case that goes first.
- **New: "Hide dictionary words" in the list of what the keyboard has learned.** Under Your data and privacy > What the keyboard has learned, the Words (and typing history) lists have a checkbox. Ticked, the list shows only the words the keyboard's main dictionary does not know (checked the way the decoder checks, ignoring capitals): typos it may have learned, odd spellings, names and slang, so you can spot the ones you do not want and forget them. Off by default; the choice is remembered. Imported words are still left out of this list. Nothing new is stored beyond that one checkbox.

- **Split run-together words no longer splits words that are in a large word list.** The rule that splits two common words typed without a space (justate, ranover) now also asks a second, large vocabulary of about 230,000 English words and word pairs (a 275 KB asset, no text and no counts, built from the English Wikipedia text and article titles and the English Wiktionary entry titles). A joined string that list knows (upvote, dataframe, bitcoin, doordash) is no longer split, with one exception: when both parts are very common words (canbe, doyou, isthe) the split stays. On simulated typing from public text, wrongly split words fell from about 1.05 to 0.38 per 1,000, while about the same share of missed spaces is still repaired (67.1 percent, was 68.0). The list is derived from CC BY-SA 4.0 sources: attribution (Wikipedia contributors, Wiktionary contributors) is in the file `bigvocab-en.NOTICE.txt` in the app's assets and in the repository's NOTICE. No new text is stored.

- **Fix: the border between a mark and the space bar no longer has a small step.** Near the bottom of the keyboard the line between the comma (or period) and the space bar jumped sideways by a few pixels. The protection that keeps the space bar out of a mark's printed cell ended at the cell's learned, shifted edge; it now runs to the bottom of the keyboard, so the border is smooth (at most 2 px between neighboring rows, checked by a test).

- **Faster model answers, and a fix for the prediction index.** The language model's scoring is vectorized (a decision from 0.48 to 0.11 ms, a prediction from 3.5 to 0.85 ms in the benchmark, about 4 percent less processor time per word, the same scores to 8e-6). The next-word index build keeps its earlier scheduling (one control task of 8,000 words at a time): a change to it that was tried in development builds stopped next-word suggestions from appearing and was reverted before this build, so the build is not faster or slower here than release candidate 6.

- **Cheaper key-shape drawing and labels that jump.** The picture of the key shapes skips candidates that cannot win (the same decisions as before, checked on 240,000 test points): the trace takes about half the time, and on the emulator typing used about 17 percent less processor time per 100 words. Key labels now jump to their new place instead of gliding through intermediate frames (the label step takes about 59 percent less time).

- **New numbers-only counters in the optional statistics.** Four processor-time stages (key shapes, drawing, stray-tap joining, index build) and `cascade_miss_<state>`, which counts the state of the model worker when a decision timed out (the model had not answered when Space came). Numbers only: counts and milliseconds, no text. Nothing is shared unless you tap Share.

## 0.3.2-rc6 (2026-12-03, pre-release)

Everything that changed since 0.3.2-rc5, the last published build. Development builds (`0.3.2-devN`) in between were not published.
Updating keeps your settings and everything the keyboard learned. A value you set yourself is kept in every case. Two things are on after the
update without a choice from you: **"Split run-together words"** (a new setting, on; it follows the new default for every install that never set it)
and **"Comma and period learn your aim"** (a new setting, on; the comma and period keys use the height your thumb lands at, learned from taps already seen).
Both can be switched off. Everything else that is new is off or changes nothing until you use it.

- **A new text field shows the key shapes at once.** The picture a field starts in (an empty field at a sentence start, or a field without context such as a password field) is kept per state: the next field in the same state draws the kept lines immediately instead of waiting for a new trace. A kept picture is used only when everything it depends on is the same (mode and settings, the learned touch model, the keyboard and its size, the acronym state); an update of the touch model, a settings change or a size change makes a new one.
- **New setting, on by default: "Split run-together words"** (Settings > Text correction). When you type two common words with no space between them (justate, ranover) and the result is not a word and not one of your own words, the keyboard now splits it on less evidence than before (it used to split only when the typed string was also very unlikely as letters). On simulated typing from public text, about two thirds of never-tapped spaces are repaired instead of about three fifths, and about 0.5 more correct words per 1,000 are split wrongly: names, brands, compounds and jargon that happen to be made of two common words. Backspace right after a split brings back what you typed, the word you restore is learned, and the same string is not split again. Existing installs that never set the switch follow the new default (on); one that stored a value keeps it. Two counters of numbers only were added to the optional statistics (how often a space was missed and not repaired); no new text is stored.

- **Function keys: change what Shift, Backspace, ?123, language, emoji, comma, period, space and Enter do and show** (Settings > Preferences > Long-press menus; tap the key in the picture). "Change action..." lists the other function keys and the special keys of "Add special key..." (swap Shift and Backspace, put Enter on the period key, make the comma key open the clipboard), "Text..." gives the key a text of up to six characters and "Icon..." an icon of the keyboard. The key keeps its place, its width (the width settings follow the place) and its look. The keyboard always keeps a way to the symbols page, an Enter key, a Backspace key and a space bar: a change that would take one away is refused with the reason, and a stored set that would break one (after a setting changed under it) is ignored as a whole. It applies to the letter pages of every layout; the symbols page is not changed, so the way back is always there. A text or icon on Shift does not follow the Shift state. "Reset all function keys" brings everything back. No default changed; nothing is stored until you change a key.

- **Setting "Comma and period learn your aim"** (Settings > Typing accuracy, beside "Comma and period can grow when likely"; on by default). Turns the height learning of the next entry on or off. Off: the two keys keep their printed centers, as before; what was learned is kept (not deleted) and is used again when you turn it back on.

- **Fix: the paste suggestion's close button is never cut off.** With "Keep the paste suggestion until used or dismissed" on and a crowded suggestion strip (two suggestions and pinned toolbar keys), the suggestion shrank so far that its close button was cut off and it could not be dismissed. The close button now stays whole wherever the suggestion sits; the text gives way first, then the clipboard icon, down to the close button alone. It works the same with a large font and in right-to-left languages. When the clipboard suggestion is the only one, it still takes the whole bar.

- **Fix: a long press on a key's printed cell that the key targets gave to the space bar is that key's long press.** Where the moving (or learned) key targets give the space bar part of another key's printed cell, a long press there did nothing with the space bar's long press set to "nothing". It now opens the printed key's long-press menu. Long presses inside the space bar's own printed cell are unchanged, and "Long-press symbols use" (moving, learned, printed) works as before for every other key.

- **Fix: a lit key has no lighter rectangle in the middle.** With "Light up keys while pressed" covering the resized area (the default choice), the key's ordinary pressed background was drawn under the lit shape, a lighter rectangle in its middle. The lit shape is now the whole picture of the held key. With the printed-key choice nothing changes.

- **Comma and period learn how high your thumb lands.** Thumbs land on these two keys a little above their middle, so the letter above them took touches meant for them. The keyboard now learns that height from the taps it has already seen on the two keys (the same numbers it kept before; nothing new is stored) and decides the touches between these keys and the letters above accordingly. On typists whose thumbs land high in the bottom row, about 15 fewer wrong commas and periods per 1,000 taps on them; letters, digits and the space bar are not worse. Only the height is learned, not the sideways position (that one cost the space bar its taps). No setting: with nothing learned yet, and after "Erase", the keys keep their printed centers. Backspace and Shift were studied too: a learned center and width for them did not change how often they are pressed by accident, so they stay as they are.

- **Long-press menus: more special keys, and the list says which ones cannot work.** "Add special key..." now also offers the Symbols page (?123), the Letters page (abc), Enter and Space,
  next to Emoji, Backspace, Language switch, the clipboard, the cursor pad, the number pad and the others it had. Each was tried on a device as the only entry of a menu on a letter key. Shift,
  Caps lock and the ?123/abc switch key cannot work from a menu (they act while the key is held and when it is let go, and a menu entry gets one tap), so the dialog lists them, grayed, under
  "Cannot be a menu entry" with the reason, together with the two keys that only exist on the clipboard view. No setting changed and no default changed.

- **Less battery after the keyboard learns a word.** With a language model installed, every update of the next-word index used to re-read the whole dictionary (about 150,000 words, several seconds of work each time). It now processes only your own words and words whose shown form changed. The suggestions are the same as before.

- **Fix: the two hint settings on the Long-press menus screen no longer vanish before the keyboard has been used.** "Show functional hints" and "Show hints on number row" moved to that screen in 0.3.2-rc5, but the screen left them out whenever it could not read the keyboard's layouts yet (settings opened before the keyboard ever ran). They are now always listed. No setting or default changed.

- **New setting, off by default: "Complete words with Space"** (Settings > Text correction). With it on, when the keyboard is quite sure which longer word you are typing, that word appears in the middle of the suggestion strip and Space inserts it, so you can stop partway through a long word and press Space. It happens only when the completion is far likelier than what you typed (as a word) and every other candidate, never while a correction is pending, and Backspace right after undoes it like an autocorrection (when "Backspace reverts autocorrect" is on). In a test on public text with simulated typing, it saved about 380 letters per 1,000 words and was wrong about once in 1,300 words; nothing of that came from your own typing. With the setting off nothing changes. No new stored data.

- **Fix: "Complete words with Space" never replaces a word you typed.** If what you typed is itself a word (in the main dictionary, your own words or an imported dictionary), Space now types it, however likely the longer word is ("have you not" stayed "not", it had become "noticed"). A prefix that is no word still completes. Off by default; nothing changes when it is off.

## 0.3.2-rc5 (2026-12-03, pre-release)

Everything that changed since 0.3.2-rc4, the last published build. Development builds (`0.3.2-devN`) in between were not published.
Updating keeps your settings and everything the keyboard learned. One default changes for existing installs (those that never set the
value): the space bar swipe vibration is 40 percent of the strength it had (it was 100). A value you set yourself is kept in every case.

- **Fix: the keyboard comes up when you tap the address bar while a field of the page has focus.** In a browser, with the keyboard up for a text field of the page, a tap on the
  address bar could leave the keyboard hidden: Android hid it as the field changed, and the keyboard was still reading the new field when that hid it. The keyboard no longer reads the
  field before its window is shown; it does that right after. The first letter of a field is still capitalized (the reload after the read sets the Shift state again). No setting or default changed.

- **Key layout: change the letter of a key** (Settings > Preferences > Long-press menus, key page, "Character on this key"). Pick a key of the letter layout and give it
  another letter: what it shows and what it types change together (the shifted form is the capital of the new letter), and a letter that another key already has swaps
  with it. A letter that ends up on no key is asked about first. What the keyboard learned about where you tap stays with the key's place: the new letter starts with your
  aim, and "Reset character" gives the old letter back with everything it had learned. Letters only for now; "Reset all keys of this layout" resets the letters too.
- **Long-press menus: special keys, hints on comma and period, hint settings on that screen, the Enter key.** "Add entry" has a button "Add special key..." that lists the
  functional keys the popup syntax supports (settings, clipboard, emoji, voice, undo, redo, copy, paste, select all, cursor keys, one-handed mode, language switch, tab, ...),
  each with its icon and name, and adds the one you tap exactly as the built-in menus have it. Fix: a hint chosen for the comma or the period key was not drawn (the layout
  turns their hint off, and only the "..." of "Show functional hints" showed); a chosen hint now shows on them like on letters. "Show functional hints" and "Show hints on number
  row" moved from Preferences to the Long-press menus screen. The Enter key can carry a menu too (the keys that switch the layout when pressed cannot).
- **The lit key with "Resized area" has rounded corners, and sits where the key is.** The lit shape is the key's target area as the key shapes enclose it, its outward corners rounded to about the radius of a key (shortened
  where the area is thin, never outside the area). Before, the shape was shifted up: it was cut like a key background, which also takes the whole vertical gap between key rows off its bottom edge.

- **Comma and period odds from the language model, a better rule** (Settings > Typing accuracy, still off by default). The space bar's lead over a comma or a period is now how much likelier the keyboard finds each key than it usually is, not the bar's raw share, so the comma and the period win the taps that land on the bar's side of them more often (about 6 in 1,000 comma and period taps fewer wrong on the benchmark; letters and the space bar are not affected). Nothing changes while the switch is off.
- Smaller battery use while chatting: the keyboard now writes what it has learned in fewer rounds. A round takes every store that has unsaved changes instead of each store keeping its own clock, and after the keyboard hides, only changes that are at least a minute old (or ten or more waiting) are written early; a short message is saved with the next ones. Nothing waits longer than before: whatever you type is on disk within about two minutes, and it is still written at once when Android is about to stop the keyboard.
- **Space bar swipe vibration (a slider, softer by default)** (Settings > Advanced, under "Space bar swipe distance"). How strong the tick is while you slide along the space bar to move the cursor, as a share
  of the vibration strength you chose for key presses: 0 turns it off, the default is 40 percent (it was 100). On a phone that can vary the strength (amplitude control or haptic primitives) the tick is really
  softer; a phone without that plays a shorter or fixed tick at the lower settings; with the classic vibration style the tick cannot be softened, only turned off. Installs that never set it follow the new default.
- **"Popup on keypress" now sits next to "Light up keys while pressed"** (Settings > Appearance; it was in Preferences). Same setting, same default.
- **Fix: a long press on the space bar now follows "Long-press symbols use" like every other key.** At the end of a word the key targets give the space bar a large share of the bottom row, so a long press aimed at m, n, b, v, c, x or z could land where a tap is a space, and the letter menu never opened (the space bar was never asked). With "Printed keys" a long press on the printed letter now opens that letter menu even where a tap would be a space; with "Learned key positions, without context" it uses the letter at that spot without the language-model context; with "The moving keys" (the default, unchanged) it still goes by the key a tap gets there. The space bar picker long press (Settings > Advanced) and keys with their own menus follow the same rule. No setting or default changed.
- **Fix: the lit key with "Resized area" is now exactly the key's area as the key shapes show it.** It was a smaller, shifted and rounded shape (made like a key background, eroded by the gap between keys), with a notch at some corners.
  It is now the region enclosed by the same lines the key shapes draw. Also, with "Light up keys while pressed" on, the popup on every tap ("Popup on keypress" in Settings > Preferences) is off unless you set it yourself, so that it does not cover the lit key; long-press menus still open.
- **Fix: the border lines no longer vanish for a moment.** The drawn lines (key shapes, the key-target overlay) were cleared whenever a field started or ended, whenever a picture was given up on after three mixed traces (the jagged-border guard), and whenever the shapes could not be made; until the next picture was ready the keyboard drew none. The picture on screen now stays until a complete new one replaces it in one step (double buffering); it is cleared only where the feature is off. A mixed picture is still never shown.

- New read-only screen "Your typing" (Settings, Your data and privacy): wrong letters per 1,000 taps and hand fixes per 100 words by week as a small chart, words, taps and characters per week, the keys you miss most with the key you hit instead, the share of fast taps, and backspaces, autocorrections (and how many you undid) and suggestion picks per 100 words. It only reads numbers the keyboard already keeps: nothing new is stored, nothing typed is shown, and it says "Not enough typing yet" where there is too little to go on.

## 0.3.2-rc4 (2026-12-02, pre-release)

Everything that changed since 0.3.2-rc3, the last published build. Development builds (`0.3.2-devN`) in between were not published.
Updating keeps your settings and everything the keyboard learned. Defaults that change for existing installs (those that never set the
value): comma and period can grow when likely (on), space bar swipe about 2.2 times as sensitive, model wait 60 ms, Suggest emojis off, swipe start
distance 75 percent of a key. A value you set yourself is kept in every case.

- **Health counters: how often the keyboard itself failed, numbers only.** New counters in the optional statistics (the export and the share file),
  shown with the rest in "View the file" before anything is shared: starts of the keyboard's process, crashes (Java and native), out of memory,
  "not responding", and the model's load guard (an unfinished load found at start, a load refused, a wait before loading, a load refused for lack of
  memory). No message, no stack text, no device data, nothing from a field. Counted only while collection is on; "Erase collected data" erases them.
- **Swipe start distance now starts at 75 percent of a key** (Settings > Swipe typing; it was 50). A finger that rolls a little while it presses a key is less often taken for the start of a
  swipe. Installs that never moved the slider follow the new default (a value you set is kept; set 50 for the old behavior).
- **A comma or period in the middle of text gets its space at once.** Fix. At the end of a message the space after . , ; : ! ? came right away, but with a letter or digit
  right after the cursor it came only when the next character was typed. Now it is the same: "word," typed before "there" gives "word, there" at once. Still no space when
  a space, a closing bracket or quote or another mark follows, in URL, email, password and number fields, and with the autospace setting off.

- **Fix: key borders and shape lines drawn twice and jagged.** Seen a few times: two sets of border lines on top of each other, one of them full of saw-tooth spikes, until the next key was
  typed. A picture is traced from the key decision while you type, and a Shift or Caps Lock press (or a setting) that arrived during the few milliseconds of the tracing mixed the old and
  the new decision in one picture, which was then kept. Now such a picture is detected, never shown, and made again from the state as it is. The number of times it happens is counted
  (numbers only, in the data export) to see how often it really does. No setting or default changed.
- **Emoji suggestions that compete for the right slot, and English emoji search without a download** (Settings > Text correction > "Suggest emojis", now OFF by default, also for installs that never set it; an install that chose a value keeps it). When on, an emoji that fits the word you type, or are likely to type, can take the third suggestion; tapping it replaces the word or adds the emoji after a space. Emoji search (the panel's search key, ":" search) and emoji descriptions work in English with the built-in list, without a download, and are not tied to that switch (pull request #12 by dmanam).
- **Wait for the model (a slider) and a wait that is never skipped** (Settings > Language model). Pressing Space waits for the model's answer when it has not arrived yet, up to
  the slider's number of milliseconds (0 to 150 in steps of 10, default 60; 0 never waits; grayed until a model is imported). Before, the wait was a hidden 40 ms that the keyboard
  often cut short or skipped, so the model's judgment missed the word more often than needed; now the wait is always the whole budget and ends the moment the answer arrives,
  so the pause at the space is a few milliseconds on average. Keys you press during the pause are kept, in order. Installs that never set it follow the new default (a value you set is kept).

- **Holding Backspace now erases a contraction in one word step.** Fix. With "Hold Backspace deletes words" on, "don't" went as "t", then "'", then "don"
  (three erases). The press still takes the last letter, and the first word step takes the rest, "don'", with its apostrophe (the straight and the typographic
  one). A closing quote ("'hi'") and a hyphen ("well-known") keep their own steps; a single tap is unchanged.
- **Space bar swipe distance (a slider) and a faster cursor swipe by default** (Settings > Advanced, under "Space bar swipe sensitivity"). How far a horizontal slide on the
  space bar goes per cursor step: 2 to 20 dp in steps of 0.5 dp. It was a fixed 10 dp; the default is now 4.5 dp, about 2.2 times as sensitive, and installs that never set
  the slider follow it (a value you set is kept; set 10 dp for the old feel). Only the Move cursor action uses it: the language switch swipe keeps its own distance setting.
- **Show the space bar's background** (Settings > Appearance, on by default, so nothing changes). Off: the space bar has no key background and no border, only its label
  and hints, in every theme, with and without key borders.
- **Light up keys while pressed** (Settings > Appearance, off by default). The key you hold is also lit as a translucent highlight, for as long as the finger is on it: the key the keyboard
  decided for the touch, two lit keys with two fingers. "Lit key shape" chooses "Resized area" (the key's current target area, the shape the key borders use for moving keys; the printed
  key where the key targets are off) or "Printed key" (the rounded printed rectangle). On a long press the highlight switches to the key whose menu opened, in the shape that chose it, and
  stays on it while the finger is in the menu. Not drawn on the space bar while its background is hidden. It only draws: no key decision or statistic changes.

- **Fix: "show in settings" (a long press on a search result) now lands on its row for every setting.** Before, a number of results opened the wrong page or a page that
  did not have the row (rows that a switch above them hides, rows that only exist with a model or on some phones, rows that were not jump targets). Now the screens'
  own lists of rows decide where a result opens, a row that a switch turns off is shown grayed with what it needs instead of being left out, and a unit test jumps to every
  result on the real screens in several states of the switches. No setting or default changed.

- **Paste suggestion: one wide button when it is alone, and an option to keep it** (Settings > Text correction). When the paste button is the only thing the strip has to show, it now takes the whole
  width of the bar instead of one slot. New setting "Keep the paste suggestion until used or dismissed" (off by default): the button then stays while you type, until you paste it, dismiss it
  (an x on the button when it is alone in the bar; a swipe or a long press on it works too), copy something newer, or its time runs out (a slider from 2 to 60 minutes, 15 by default; a button on screen stays until the keyboard closes and is not shown the next time it opens). It never
  applies to a copy that the app marked as sensitive (a password manager's, for example). In password, incognito and no-learning fields the paste button works as before and is never kept.
- **Setup: the line about Android's backup is now complete.** The first screen of the setup said the backup carries "a plain copy of what it learned"; by default it also carries your settings, your typing
  history and your clipboard history. The line now says so and says what the switch "Include learned data in Android backup" turns off (all of it but the settings and your own layouts).
- **Choose the hint shown on each key** (Settings > Preferences > Long-press menus). For a key you pick on that screen, "Hint shown on the key" is Default (what
  "Select hint source" gives, as before), None, or one entry of the key's own menu; to show another character, add it to the menu first. The choice is part of the
  key's long-press menu edit (kept by the settings backup, cleared by "Reset to default"), falls back to Default if that entry leaves the menu, and is not drawn while
  key hints are off. The picture of the layout on that screen shows each key's hint.
- **Comma and period grow when the text makes them likely** (key targets screen, "Comma and period can grow when likely", on by default, also for
  installs that never set it). After a finished word or at the end of a sentence, a comma or a period may take a little of the letter or key beside
  it, so a tap that lands just next to it still counts for the mark; before, only the neighbors could gain on them. On public typing data, per 1,000
  comma and period taps, about 28 fewer wrong ones with a loosely aimed mark and 6 fewer with a tightly aimed one, with no change for letters, the
  space bar or digits. Off: the rule of the build before.
- **"Which function keys" under "Key targets over function keys": a narrow choice.** New option (Settings > Typing accuracy, grayed while the switch above it is off; default "All (as before)", so nothing changes unless you choose it). "Only ?123, Enter and emoji" lets a tap near the edge of those three keys go to the letter, space bar, comma or period beside them, and leaves Shift, Backspace and the language key their whole keys. Builds on the "Key targets over function keys" option from pull request #5 by dmanam.
- **With "Backspace reverts autocorrect" off, typing after Backspace goes on from the corrected word.** Fix. Backspace then only removes the Space: "teh" became "the ",
  Backspace, and a dash (or an apostrophe or a letter) gave "teh-" instead of "the-" ("the-", "thes", "hellos" after "helo" became "hello" now). With the setting on, which is
  the default, Backspace right after an autocorrection undoes it ("wrold" became "world", Backspace gives "wrold") and what you type next continues from the typed word.
  Tapping the typed word in the suggestion strip still restores it.
- **Posture shares on the data screen: one thumb with the side not known is shown as that.** Fix. Taps typed with one thumb whose side the keyboard could not
  tell (a phone that sends no touch ellipse, or before the side is learned) were counted and shown as "right". They are now a share of their own,
  "one thumb, side unknown", in the Detected line and in the export (a new counter, numbers only). Which keys are hit, and what the keyboard
  learns, is unchanged.
- **After you calibrate the posture, the keyboard stops learning the thumbs from taps whose side it could not tell.** Change. Taps with one thumb whose side was
  unknown went half into the right thumb's and half into the left thumb's learned key centers, and stayed there after the calibration. Once both
  calibration rounds (right thumb and left thumb) exist, new such taps no longer enter those centers, and what they added fades (half in about 10,000
  taps). What you had learned before is split by how many of your one-thumb taps had an unknown side. Before you calibrate nothing changes; the export holds the
  split as two more rows of the same numbers (export version 51).
- **Shift at the end of a word capitalizes its suggestions, also for a word you go back to and for a swiped word** (Settings > Text correction >
  "Shift capitalizes suggestions", on by default). Shift once: capitalized; caps lock: all capitals; Shift off: as before. For a word just typed this
  worked already; a word gone back to kept its old suggestions, and after a swipe Shift took them away. It also works with the cursor inside a word
  you go back to: a pick replaces the whole word. Off: Shift is only for the next letter (pull request #10 by dmanam).
- **Erasing the collected data also drops a touch model that is still being made.** Fix. A model asked for just before "Erase collected data" could be
  stored just after it and decide, fitted from the erased taps, for a few minutes. It is now thrown away.  (pull request #11 by dmanam)

## 0.3.2-rc3 (2026-12-01, pre-release)

Everything that changed since 0.3.1-rc7, the last published build. Development builds (`0.3.2-devN`) in between were not published.
This replaces the unpublished 0.3.2-rc2. Updating keeps your settings and everything the keyboard learned.

- **Clipboard history: a clip copied in a private field stays out.** Fix. A clip copied in a password, no-personalized-learning or incognito field was
  not recorded at the time, but was recorded when the keyboard process started again and read the clip still on the clipboard. The keyboard now keeps
  the time stamp Android gave that clip (one number, no text, no hash) and skips that clip at the next start. Other clips are recorded as before.
- **Addresses and sign words typed once are listed.** Fix. An e-mail address or a word typed after a sign is stored the first time you type it, but
  was listed in Settings > Your data and privacy > What the keyboard has learned only from the second time. Now it is listed from the first,
  marked "Typed once (not offered yet)", and Forget removes it, also from the plain backup copy. When it is offered is unchanged (from the second time).
- **Setup wizard, language model step: the result is shown.** Fix. After you imported a model file (or tapped Keep), the "Imported and verified"
  line and the Continue button were below the bottom edge of a small screen and the page looked unchanged. The step now scrolls to them when the
  result appears (also when the import failed).
- **Setup wizard, key targets step: neither choice is preselected.** The step "How should the keys adapt to you?" (Balanced or Free) now opens with both
  cards unselected, and Continue becomes available only after you pick one. Leaving setup without a choice changes nothing: the keyboard stays on
  Balanced, the default, as before.
- **Choosing Free also shows the pause key resizing button.** When the key targets become Free, in Settings > Typing accuracy or in the setup step,
  the button at the right end of the suggestion strip that holds the keys still (diagonal arrows) is switched on, unless you have set that switch
  yourself before: a button you turned off stays off, and one you turned on stays on. Switching to another mode leaves the button as it is.
- **Setup wizard: a line about learning on the first screen of steps.** Before you enable the keyboard, the setup says what Vibeboard records about how you type,
  that it stays on the phone unless you export or share it (and that Android's backup carries a plain copy of what it learned by default, which you can switch off),
  that nothing is recorded in password fields, and where to see, switch off or erase it all (Settings > Your data and privacy).
- **llama.cpp submodule now points at a mirror.** Build. `third_party/llama.cpp` is fetched from https://github.com/dhilanclaude/llama.cpp, a
  mirror of the fork it used before, at the same pinned commit, so a clean clone no longer depends on a third party's repository staying
  online. No change to the keyboard itself. If you already have a clone, run `git submodule sync --recursive` after pulling.

- **Long-press menus** (Settings > Preferences). Choose what the long-press menu of any key of your letter layout holds: pick the key from a
  picture of the layout, add entries (any text, also several characters), remove or reorder them, and reset one key or the whole layout. A key
  you do not change is exactly as it was. Edits belong to the layout, survive updates and are included in the settings backup; they are never
  part of the statistics or the shared file.
- **Comma and period odds from the language model** (Settings > Typing accuracy, off by default, needs a language model and "Comma and period decided by touch"). After a word the comma, the period and the space bar take their odds from the model's own answer for that word (read from the question the keyboard already asks it, no extra model call), and a comma or period the model is sure of can win a tap that lands just beside it. Late or missing answers change nothing. On the project's benchmark it takes 0.6 to 0.8 off 1,000 comma and period taps wrong, so it stays off.

- **Learn e-mail addresses** (Settings > Text correction, on by default; pull request #6 by dmanam). An e-mail address typed in full is kept
  as one entry, stored the first time you type it and offered whole from the second time, also in e-mail fields. Not in password, incognito,
  no-learning or no-suggestion fields, and not when pasted. Listed in Settings > Your data and privacy under Addresses (from the first time you type it, marked "Typed once (not offered yet)"), where each can be
  forgotten; "Forget everything I typed" and "Erase collected data" remove them at any time. They are not part of the optional exports. A word that
  ends in a dot, underscore, percent sign, plus or minus is now held one commit longer before it is learned, so that an address is not
  learned in pieces.
- **Swipe start distance** (Settings > Swipe typing, default half a key, so nothing changes until you move it) says how far a finger must
  travel before a press counts as a swipe; the swipe start allowance is now a slider. A search result for that setting opens the right screen,
  and every setting a search can find now shows on its screen (the ones that depend on another switch are grayed with a line saying which).
- **Saves survive the keyboard being stopped**: what the keyboard learns reaches the phone's storage within about two minutes of typing (20
  seconds after the keyboard is hidden), small files are written atomically, and nothing waits for the disk when the keyboard shuts down.
- **The emoji and clipboard panel keeps clear of the navigation bar** when first opened (pull request #9 by dmanam).
- More reliable tests (pull requests #7 and #8 by dmanam, and our own fixes for the same flaky tests); the unit tests of the decoder run on every
  core and take about 3 minutes instead of 30.

- **Fixed: one tap on Shift capitalized two letters typed quickly with two thumbs.** When the second letter's finger went down before
  the first was lifted, both letters came out as capitals ("THe") with key targets on (Protected, Balanced or Free; Off was not affected).
  Now only the first letter is a capital, as in stock HeliBoard. Caps Lock, Shift held while typing, the Shift double tap and the automatic
  capital at a sentence start work as before.
- **Comma and period are decided by touch** (the switch "Comma and period decided by touch" is on the
  Developer screen, on by default). After a word the keyboard's guess strongly favors the space bar, and at a higher context weight that
  made taps on the inner part of the comma and the period come out as a space. Like the number row, the two keys now go to the touch, with the
  guess allowed only a small nudge, so a tap on the comma is a comma. The plain touch term's starting context weight is now 1.0 in Balanced and
  Free (Protected stays 0.75); in the public-typist benchmark that is 4.8 to 6 fewer wrong letters per 1,000 taps than 0.55, the starting value of the unpublished development builds before it (the last published build, 0.3.1-rc7, started at 0.5).
- **The space bar no longer takes taps on the comma and the period.** Inside the comma's and the period's own keys the space bar can never
  win a tap, whatever the keyboard's guess; only the letters above them can still take part of a key. In the public-typist benchmark that
  takes the comma and period from 78 to 51 wrong taps per 1,000 (50 for the touch alone) and changes nothing for letters, digits or the first tap.
- **Share statistics with the developer (optional).** Settings > Your data and privacy > "Share statistics with the developer" makes a small
  file of numbers only (how taps land on the keys, how often corrections act, which switches are on; no text of any kind, no device model),
  shows you exactly what it holds, and only if you tap Share hands it to Android's share sheet. Nothing is sent by the keyboard, which still
  has no internet permission.
- **Trust taps more in acronyms** (Settings > Typing accuracy, on by default). In a word that looks like an acronym or initialism (Caps Lock on,
  two or more capitals typed with Shift, or the start of an acronym you have typed before) the keyboard leans less on its guess of the next
  letter and the word correction leaves the word alone, so "the LLM and the GPU" stays as typed.
  The key-shape picture and the moving labels follow it: they are drawn with the same reduced weight from the moment the word becomes acronym-like until it stops.
- **Setup asks how the keys should adapt** (Balanced, the default, or Free), with a picture of each, after the language model step and before the switch to the keyboard. Skipping the step keeps Balanced; the choice can be changed later in Settings > Typing accuracy > Key targets.
- **Swipe typing learns on a par with taps** (pull request #3 by dmanam; swipe typing is off by default): swiped words use your own words and the pairs you correct, learned corrections and capitals now cover swiped words, and the mixture weights for swipes are learned (only with Use learned decision weights). Stored: pairs of swiped words, the swipe learner numbers, capital forms from Shift swipes, one extra use for some words kept after a deleted swipe, and five more numbers per swipe-log row of the optional export; all saved like the other learned data.
- **Key targets over function keys** (Settings > Typing accuracy, off by default; pull request #5 by dmanam): with it on, a tap near the edge of Shift, 123, the language key, Emoji, Backspace or Enter may go to the letter, space bar, comma or period beside it, when the likely next key says so. Off, nothing changes and nothing is counted. In an acronym-like word the function keys use the same reduced context as the letters.
- The language model's answer for the word you are typing comes before the model's key table for the next word.
- **Counters for the comma and period odds, also while the switch is off.** Numbers only, in the optional statistics (Your data and privacy) and the shared
  file: at each comma, period or space tap where the language model's odds were there, what the rule of "Comma and period odds from the language model"
  would have decided against what was decided, and whether a Backspace deleted that key within the next three key presses, so that the rule can be judged on real
  typing before it is ever switched on. Nothing from a password, incognito or no-learning field; no text. The switch stays off and no default changed.
- More tests before a release: the keyboard at rest with the shipped settings and every combination of changed defaults are checked, so that
  the distorted key areas of 0.3.1-rc2 cannot return unnoticed. No default setting changed.
- For people who build the project: JDK 21 is documented as the requirement (the unit tests need it); a Nix development shell (`flake.nix`);
  a test no longer writes to the home folder; the inherited HeliBoard contribution guide was replaced by this repository's CONTRIBUTING.md; issue
  and pull request templates, SECURITY.md and this changelog. Thanks to dmanam for pull requests #1, #2 and #4.
- For contributors: a test (`SettingKeyStabilityTest`) now fails if a setting key that an earlier published build stored is renamed or removed, because that would silently drop a user's choice on an update; `tools/published-setting-keys.sh` extends the list of published keys when a release is published.
- For contributors: an architecture map (docs/ARCHITECTURE.md), build steps from a bare Ubuntu machine and with Nix in README.md and CONTRIBUTING.md, and a private way to report a vulnerability in SECURITY.md. No change to the keyboard.

## 0.3.1-rc7 (2026-11-30, pre-release)

- Fixes a serious problem of 0.3.1-rc2: on a new install, in an empty text field, the number keys shrank to small patches and the letters
  likely to start a message (t, i, w) reached up between them, so taps on the lower part of a number key could type the letter below.
  The experimental wide touch model ("Touch term with a tail", Settings > Developer) is off again by default, and the number row is now
  decided by where the tap lands in every key-target mode.
- No forced capital after an abbreviation: "Main St. is" stays as typed (titles, street words, month and weekday abbreviations, "etc.", "vs.",
  initials; English only).
- The first text field shows suggestions at once after the keyboard starts, from a small list of common sentence starters that ships with the app.
- The optional second ("comparison") language model runs at the lowest priority so it cannot slow the main one.
- The sliding-off-a-key long-press menu has a slider, "How far the finger must slide"; the period key's menu has "?" and "!" in English fields.
- A text box on a web page in Firefox is an ordinary field again.
- New switch "Move keys in address fields" (Settings > Typing accuracy), off by default.
- With key borders, key targets and key shapes all on, key borders follow the key areas.
- The optional data export counts, as numbers only, how often key areas change at the first tap of a field and later; nothing typed is stored.

## 0.3.1-rc2 (2026-11-30, pre-release)

- The README shows the keyboard in action in two short clips.
- "Add each key's own letter to its long-press menu" now works at once, without a restart.
- "Show key shapes" is on for new installs and moved to Settings > Typing accuracy, next to Key targets.
- One backup instead of two: Settings > Advanced > Backup and restore makes a single file with settings, typing history, clipboard history and
  everything learned. It is not encrypted; keep it private. The old password-protected files can still be restored.
- A word typed after the automatic space that follows a period (the "com" of "example.com") is no longer learned as a sentence start.
- Auto-capitalization has two new options: capitalize the first word of a message, and after a line break (both on, as before).
- New option "Correct the word when Enter is pressed" (on, as before).
- On Android 15 and later, key vibration follows the phone's vibration switches.
- Better starting accuracy for the key areas before the keyboard has learned your own values, tuned on typing from other people.
- Per-posture key centers wait until both one-thumb calibration rounds are done.

## 0.3.0-rc2 (2026-11-29, pre-release)

The first published build (it follows an earlier candidate that was not published).

- Web and e-mail addresses typed in ordinary text keep their small letters ("www.site.com" stays as typed).
- Nothing typed in an address or e-mail field is learned as a word any more.
- New installs: the emoji key is on and the keyboard follows the phone's light or dark theme.
- The model file picker opens in Downloads; the setup screen offers the language model before it asks to switch keyboards, and shows a picture
  of the keyboard; "Continue without a model" is a clear choice.
- Settings search understands more everyday words.
- The first text field after start-up gets its next-word suggestions.
- Swipe typing (off by default, experimental) picks the right word first slightly more often.
- In the default key-target mode (Balanced) the keyboard leans a little more on the word you are likely typing.
- "Forget everything I typed" and "Erase collected data" also clear the typing history and the clipboard history.
- Sturdier start-up: if one start-up task fails or is slow, the keyboard still starts.
