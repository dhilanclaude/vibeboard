# Privacy

Vibeboard is an experimental, personal keyboard (see README.md). This page says what the code does, as of the version in this
repository. It is not a legal policy and not a promise about future versions. The exact data format is in
[docs/vibeboard-collect-schema.md](docs/vibeboard-collect-schema.md); if this page and the code disagree, the code is right and the
page is a bug.

## Summary

- The app has **no INTERNET permission** (none is declared in the app or `:llm` manifests). It cannot send anything over the network by itself.
- By default it **records statistics about your typing on the device**: where your taps land, how fast you type, what the suggestion
  logic did with each word, as numbers. It does not store the text you type, with one exception: the word store of "learned capitals" (below).
- Nothing leaves the device unless **you export a file by hand** and then move it somewhere yourself, **or you switch on "Include learned
  data in Android backup"** (off by default; see "Backup of learned data"), which puts a plain copy of the learned data into the app's
  Android backup, **or you make a backup file** with a passphrase and move it somewhere yourself.
- The exported file is **not anonymous and not free of information about what you wrote**: see "What an export contains and what it reveals".
- You can turn each part off and erase everything from Settings > Vibeboard data.

The text in the app's data screen says "Only numbers are stored on this device ... No typed text, no words and no touch sequences
are ever stored". That is stronger than the code: the learned-capitals store holds words, and the logs keep an order (both explained below).

## What is recorded, and when

Recording happens only while you type in an ordinary text field. **Nothing is recorded** (the words are only counted by field type, without
their text) in password fields, fields that ask for no personalised learning, incognito mode (also the keyboard's "always incognito"
setting), e-mail-address and web-address fields, the keyboard's own settings fields, and while the device is locked.

Defaults are on, except where stated. All of it is on the device; "Export logs" is the only way it is copied out.

| What | Content | Default |
|---|---|---|
| Touch statistics (`vb_collect_touch`) | Sums and counts per key: the offset of each tap from the key centre, tap timing and gaps, touch size and pressure as the screen reports them, which keys were confused, key races, counters (words typed by class, backspaces, autocorrections fired and undone, suggestion picks by slot, ...). Grouped by keyboard geometry (screen size, layout, key table) and by ISO week. | on |
| Tap sample (`vb_collect_tap_sample`) | A random sample of up to 20,000 labelled taps (and up to 4,000 space-bar taps): target key, key pressed, offset, intervals to the previous tap, touch size. In random order, no timestamps. | on |
| Suggestion log (`vb_collect_tuning`) | The last 5,000 word boundaries: for each, the day number, word length, the candidates' scores relative to the typed word, which one won, whether it was undone or fixed later. Since schema 14 also, as small buckets: how much text the model had as context (tokens and words), whether that context was warm, where the word stood in the field and sentence, and for next-word predictions which of the three shown words came from your history, the keyboard's word pairs or the model, their relative scores, how fast the model answered and which of the three you tapped. No letters. | on |
| Timing log (`vb_collect_timing`) | The last 2,000 timings of keyboard stages (suggestion computation, keyboard start, decoder, language-model reads), with the day number. | on |
| Word decoder, shadow mode (`vb_decoder_shadow`) | Runs the experimental decoder next to the keyboard and adds numbers about what it would have done to the suggestion log. Changes nothing you see. Words are compared in memory while the event is open and are not stored. | on |
| Learned capitals (`vb_learned_capitals`) | **Words.** For every word you have typed with a capital at least once (GPU, NASA, iPhone, a name): the lower-case word and its last 12 observations (the form typed, or "~" for lower case). At most 3,000 words, least recently used dropped. A word that was only ever typed in lower case is not stored. | on |
| Personal hit regions, space-bar edge | Use the touch statistics to move key regions. They store the offset table they built (numbers) inside the same data. | on |
| Context-aware key targets (`vb_key_priors`) | Near the border between two keys, the tap goes to the key that is likelier next in the word being typed, computed in memory from the decoder (dictionary, the user words it already reads, the previous two words). Nothing is stored about the words; it adds counters only (how often the prior was ready, how often it changed a key, how often such a key was deleted right after) and a timing stage. Never in password, incognito, no-learning, e-mail or URI fields. | **off** |
| Editor trace (`vb_debug_editor_trace`) | A debugging aid. The last 600 calls between the keyboard and the app's text field, in memory only: lengths, positions, flags, key codes of key events, a 16-bit fingerprint of some texts, and the **package name** of the app of each text field. Kept in RAM, cleared when switched off, written only when you export or copy it. | **off** |
| Debug overlay | Shows live numbers on screen. Nothing is stored. | off |

Other things the code does with your words, in memory only: the decoder reads your user dictionary, your keyboard history and (with the
contacts permission that HeliBoard already asks for) contact names, to know which words are yours. A short-term word memory keeps the
suggestions of recent words until the field changes or the keyboard closes. Neither is written to the statistics.

## Where it is stored

- The statistics are one file, `files/vibeboard/collect.bin`, and the learned capitals another, `files/vibeboard/caps.bin`, in the app's
  private storage (the credential-protected area, not the device-protected one). Both are encrypted with AES-256-GCM using a key in the
  Android Keystore that needs an unlocked device. If the phone has no screen lock the Keystore refuses that key, a second key without the
  unlocked-device requirement is used, and the data screen and the suggestion strip say so.
- The folder `vibeboard/` and the folder of the language model `llm/` are **excluded from cloud backup and from device transfer**
  (`res/xml/vb_backup_rules.xml`, `vb_data_extraction_rules.xml`), always, whatever the backup setting says. Only these folders are
  excluded; the one way learned data can still reach a backup is the opt-in copy described under "Backup of learned data". The app has `allowBackup="true"`, so data kept by
  the inherited HeliBoard code (its settings, the learned-word and user dictionaries, clipboard history and its database) follows Android's
  normal backup rules and is **not** covered by these exclusions.
- Encryption protects the files at rest from other apps and from someone reading the storage. It does not protect against code running
  inside the app, a rooted device, or a person using your unlocked phone and the export button.

## Backup of learned data

The encrypted files cannot be backed up as they are (their Keystore keys never leave the phone, so a copy would be unreadable on a new
phone). What the keyboard learned can be carried to a new phone in two ways, both **off until you use them**.

**1. "Include learned data in Android backup" (`vb_backup_learned`, default OFF).** While it is on, after the stores are saved (at most
once an hour) the keyboard writes a copy of the learned data to `files/vb_backup/` (`stats.vbt`, `caps.vbt`), a folder that is *not*
excluded from backup, so Android's normal backup (Google backup, phone-to-phone transfer) includes it. The copy contains:
the touch statistics (numbers per key and keyboard geometry: offsets, spreads, counters, near-edge counts, the personal swipe sums; no text, no tap sample, no logs) and the learned
capitals (**the words themselves**, with their last 12 observations). It is **a plain file, not encrypted by the keyboard**, because a
key that stays on the old phone could not open it on the new one.
  - On the phone it is protected like HeliBoard's own dictionaries are: by Android's file encryption (readable only after you unlock the
    phone once after boot, and not by other apps); it is **not** protected by the keyboard's unlocked-device Keystore key, so it is weaker
    than `collect.bin` against a rooted device or a backup tool.
  - In Google's backup it is protected the way the rest of the app's backup is: on current Android with a screen lock the backup is
    encrypted with a key derived from your lock-screen secret; **without a screen lock Google can read it**. In a phone-to-phone transfer it
    is encrypted in transit. `adb backup`, where still possible, writes it unencrypted to the computer.
  - After a restore the keyboard merges the copy into the encrypted stores under the new phone's key the first time it starts, never
    overwriting anything that is already on the phone, and deletes the copy; then it writes its own. Statistics made on a different screen
    are kept under their own keyboard profile and are used only for keys that sit at the same place on the new keyboard.
  - Switching the setting off, "Erase collected data" and "Forget learned capitals" delete the copy on the phone at once. Copies already
    uploaded to Google's backup are not under the app's control and age out under Google's rules.
**2. A backup file you make yourself** (Settings > Vibeboard data > "Make a backup file"). The same learned data (statistics without
sample and logs, learned capitals) is written through the system file picker to a place you choose, encrypted with a passphrase you type
(at least 8 characters): PBKDF2-HMAC-SHA256 with 600,000 iterations and a random 16-byte salt gives an AES-256-GCM key; random 12-byte IV;
header authenticated. The passphrase is stored nowhere and cannot be recovered. PBKDF2 is not memory-hard: a long passphrase is what
protects the file against guessing. "Restore from a backup file" adds the file's data to the phone (never overwriting; a wrong
passphrase or a damaged file changes nothing). Importing the same file twice counts its statistics twice.

## Inherited HeliBoard features

Vibeboard still contains HeliBoard's own features, and they are not changed by the statements above. One matters for privacy:
the keyboard's normal learning (history dictionary, personal words, clipboard history).

HeliBoard's **gesture data gathering** (an upstream research feature that stored swiped words with their traces in the app database and offered
to share them) is removed from this fork: it has no screens or strings, nothing can switch it on, and the database upgrade deletes its table
(see `GestureDataGatheringSettings.AVAILABLE` and `VbNoGestureDataTest`). Vibeboard's own swipe typing is a different thing and does not store traces.

## What leaves the device

Nothing, unless you act (or switch on the backup copy, see "Backup of learned data"):

- **Export logs** (Settings > Vibeboard data) writes one gzip-compressed JSON file through the system file picker, to a place you choose.
  What happens to the file afterwards is up to you.
- The editor trace can be saved to a file or copied to the clipboard. A clipboard is readable by clipboard managers and, on some Android
  versions, by other apps.
- The language-model file is downloaded by **your browser**, from a link the app opens; the app only imports the file you chose.
  The browser's connection is the browser's.

## What an export contains and what it reveals

The export is the same document that is stored on the device (docs/vibeboard-collect-schema.md), plus the app version, the export day
number, and the device description (manufacturer and model) and Android version. It contains the statistics and samples above, the
suggestion and timing logs, every keyboard geometry used (screen size in pixels, layout name, one-handed or split mode, key table), and the
offset tables of the personal hit regions. It does **not** contain: typed text, words, the learned capitals, or raw touch sequences.

It is not anonymous. In particular:

- **The suggestion and timing logs are an ordered record of word shapes** (word lengths, numbers of candidates, edit distances, relative
  scores, the day), in the order the words were typed. There is no letter of text in them, but whoever has the file can see how long the
  words were that were typed one after the other. A person who suspects a particular text can check whether its word lengths match.
- The statistics describe how you hold and use the phone: which thumb lands where, whether you type one-handed, your typing speed, your
  error and autocorrection-undo rates, which keys you confuse, how often you use backspace and swipe on the space bar. This is personal,
  can recognise you across files, and says something about the phone, the layout and the screen you use.
- Day and week numbers show on which days and in which weeks you typed, and how much.
- The device model and screen geometry can identify the phone.

Treat an export like a recording of how you type, and do not publish or share one without thinking about that.

## Turning it off and erasing

- Settings > Vibeboard data has one switch each for touch statistics, tap sample, suggestion log, timing log and the shadow decoder. Switching
  off stops new recording; **it does not delete what is already stored**. Personal hit regions need the touch statistics to improve.
- The "Learn capitals" switch (category "Vibeboard typing" in the Text correction settings) turns learned capitals off. "Forget learned capitals" on the data screen deletes the words.
- "Erase collected data" on the data screen deletes all statistics and logs and the learned capitals, on this device, and cannot be undone.
- Uninstalling the app deletes its private storage. Files you exported are yours to delete.
- To delete the language model: Settings > Language model > Delete model.

## Changes

This page describes this version of the code. When the recorded data or the export changes, the schema document and this page should be
updated together; if you find a difference, please treat it as a bug.
