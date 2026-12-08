# Research recording: file format (schema 1)

A **recorded session** is one run of the typing test (Settings > Developer > Testing > Typing test) with the option "Recorded session", in the **research build** of the
keyboard only (build type `research`, version name suffixed `-research`; see docs/engine-decoder.md, "Research build"). The public build contains none of the code that makes
these files. A file is **complete**: the phrases are public test phrases, so the target, every intermediate text of the test field and the words the keyboard decided on are kept as
they are, together with every touch. It is a different class of data from the numbers-only `typing_test` member of the export; it is **never part of the normal export or the share
export** and leaves the phone only through the screen's "Share" (the share sheet; the app has no internet permission) or "Save to Downloads".

## Where and how it is stored
One file per session, `research-session-NNN.json.gz` (NNN: the typing test's session number; a repeated number gets `_2`...), in the app's no-backup storage
(`no_backup/research/`), so neither an Android backup nor a device transfer takes it. The content is one JSON object, gzip-compressed. The start screen lists the files with their sizes
and offers Share, Save to Downloads and Delete for each. "Erase" of the data screen does not delete them (they are not collected data): delete them on the typing test screen.
A sample of 3 phrases (about 45 s of typing) is about 25 KB compressed (70 KB of JSON); a 5-minute session is a few hundred KB.

## Where the recorder records (scoping)
Only while the focused field is the typing test's own recording field, and nowhere else, under any circumstances. A field qualifies only when all of these hold: it belongs to this
app (`EditorInfo.packageName`, set by the system); it carries the private IME option `dev.vibeboard.research=<token>` of the session that is armed now (the token is random, made in
memory when the session starts and forgotten when it ends); it is not a password field of any kind and not marked "no personalized learning"; and a session is armed. Tests
(`app/src/testResearch`, `ScopeTest`): a normal field, a field with another marker, another app's field that carries the marker, a password field with the right marker, an incognito
field, a field of a finished session: none records anything. The keyboard hands everything to the recorder in memory (same process); nothing goes through logs.

## Clock
All times are milliseconds on one clock, the device's uptime clock (the clock of `MotionEvent.eventTime`), written **relative to the start of the session** (`start_uptime_ms` is the
absolute start, for matching with other uptime-based logs).

## Members of the object
| member | content |
|---|---|
| `kind`, `schema`, `number`, `clock`, `start_uptime_ms` | `"vibeboard-research-session"`, 1, the session number, a note, the start in uptime ms |
| `build` | `version_name`, `version_code`, `build_type` |
| `device` | `screen_width`, `screen_height` (px), `density` |
| `key_target_mode` | the key-target mode in effect at the start (`OFF`, `PROTECTED`, `BALANCED`, `FREE`) |
| `phrase_set` | the phrase set of the typing test (`TypingTestPhrases.SET_ID`) |
| `settings` | the settings snapshot at the start: the `settings` block of the data export (docs/vibeboard-collect-schema.md, "settings") |
| `key_fields`, `candidate_fields` | the column names of `keyboards[].keys` and of the candidates of a key decision |
| `keyboards` | one entry per keyboard shown while recording (the same keyboard again is written once): `t`, `id` (the layout element), `width`, `height`, `pad_left`, `pad_top` (the view's padding: a touch's coordinates in the view minus the padding are the keyboard's coordinates), `core` (the decision function's core size in key pitches), `keys` (rows `[code, x, y, width, height]`, every key's rectangle in keyboard px), `labels` (the key labels, same order) |
| `phrases` | one entry per phrase: `index`, `phrase` (its number in the set), `target`, `t_start`, `t_end` (null if unfinished), `skipped`, `final` (the text of the field when the phrase ended), `text_events` |
| `text_event_fields`, `text_event_kinds` | `t, kind, before, after, selection_start, selection_end`; kind 0 = the text changed, 1 = only the selection moved. Every change of the test field and every cursor move, with the text before and after and the selection after it |
| `touch_fields`, `touch` | one row per pointer per event: `t, action, pointer, x, y, size, major, minor, orientation, pressure, historical`. `action` is the Android action code (0 down, 1 up, 2 move, 5 pointer down, 6 pointer up); with several fingers the pointer that changed carries the action, the others are moves; `historical` 1 marks a sample the system batched into a move event. x, y in the view's px |
| `key_decisions` | one entry per call of the live key decision (the first touch point, and again when the finger moves or lifts): `t, x, y` (keyboard px), `printed` (the key printed under the touch), `stock` (what the stock hit detection chose), `decided` (the key chosen), `mode`, `note` (why `candidates` is empty, else empty), `candidates` (the best up to 6 as `[code, total, touch, context, penalty]`; total = touch + context - penalty, in nats: touch = the learned touch term, context = what the language context adds, penalty = the reach penalty) |
| `word_decisions` | one entry per computation of the live word decision (every key of a word computes one; the last before a commit is the commit's): `t, typed, literal, output` (the decoder's choice), `cascade_status`, `cascade_output` (what was finally decided, after the model's say and the user's blocks), `model` (`asked`, `answered_in_time`, `timed_out`, `waited_ms`, `model_ms`, `strings`, `scores`: the model's strings and log-probabilities), `ranked` (up to 6 readings as `[text, score, touch_loglik, lm_logprob, literal, words]`, best first; `ranked_fields` names them) |
| `suggestions` | `[t, [words...]]` each time the suggestion strip changed |
| `picks` | `[t, word, kind]` a suggestion the person tapped |
| `backspace_fields`, `backspaces` | `t, repeat, word`: every Backspace the keyboard handled (`repeat` a key repeat, `word` a word delete) |
| `reverts` | `[t, typed, committed]` the keyboard reverted a commit (Backspace right after an autocorrection) |

## Replay check
`tools/research_replay.py SESSION.json.gz [--verbose]` (standard library only) re-runs from the recorded touches what a complete recording must reproduce: every finger-down has a key
decision and the other way round; the printed key is re-derived from the recorded key rectangles; the key decision re-run on the recorded candidates gives the decided key and each total is
the sum of its terms; the word decisions' rankings are sorted and the output is the best reading or the cascade's; the text events of each phrase chain to its final text. A sample session
recorded on an emulator passed every check (204 of 204 key decisions, 82 of 82 word decisions, 3 of 3 phrases). The key and word checks need the key-target mode on and the decoder on in
the recorded settings; with them off the recording says so (`note`, empty `candidates`) and those checks report "no data". The candidates are listed in base codes (the lower-case letter), the
decided key carries the code shown (the capital on a shifted or auto-shifted keyboard); the check treats both as the same key. A recording with no touch and no text at all (for example a
session ended with nothing typed) is reported as "REPLAY EMPTY" with exit status 3, not as a pass.
