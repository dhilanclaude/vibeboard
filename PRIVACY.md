# Privacy

Vibeboard is an experimental, personal keyboard (see README.md). This page says what the code does, as of the version in this
repository. It is not a legal policy and not a promise about future versions. The exact data format is in
[docs/vibeboard-collect-schema.md](docs/vibeboard-collect-schema.md); if this page and the code disagree, the code is right and the
page is a bug.

## Summary

- The app has **no INTERNET permission** (none is declared in the app or `:llm` manifests). It cannot send anything over the network by itself.
- By default it **records statistics about your typing on the device**: where your taps land, how fast you type, what the suggestion
  logic did with each word, as numbers. It does not store the text you type, with one exception: the word store of "learned capitals" (below).
- Nothing leaves the device unless **you export a file by hand** and then move it somewhere yourself.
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
| Suggestion log (`vb_collect_tuning`) | The last 5,000 word boundaries: for each, the day number, word length, the candidates' scores relative to the typed word, which one won, whether it was undone or fixed later. No letters. | on |
| Timing log (`vb_collect_timing`) | The last 2,000 timings of keyboard stages (suggestion computation, keyboard start, decoder, language-model reads), with the day number. | on |
| Word decoder, shadow mode (`vb_decoder_shadow`) | Runs the experimental decoder next to the keyboard and adds numbers about what it would have done to the suggestion log. Changes nothing you see. Words are compared in memory while the event is open and are not stored. | on |
| Learned capitals (`vb_learned_capitals`) | **Words.** For every word you have typed with a capital at least once (GPU, NASA, iPhone, a name): the lower-case word and its last 12 observations (the form typed, or "~" for lower case). At most 3,000 words, least recently used dropped. A word that was only ever typed in lower case is not stored. | on |
| Personal hit regions, space-bar edge | Use the touch statistics to move key regions. They store the offset table they built (numbers) inside the same data. | on |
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
  (`res/xml/vb_backup_rules.xml`, `vb_data_extraction_rules.xml`). Only these folders are excluded. The app has `allowBackup="true"`, so data kept by
  the inherited HeliBoard code (its settings, the learned-word and user dictionaries, clipboard history and its database) follows Android's
  normal backup rules and is **not** covered by these exclusions.
- Encryption protects the files at rest from other apps and from someone reading the storage. It does not protect against code running
  inside the app, a rooted device, or a person using your unlocked phone and the export button.

## Inherited HeliBoard features

Vibeboard still contains HeliBoard's own features, and they are not changed by the statements above. Two matter for privacy:
the keyboard's normal learning (history dictionary, personal words, clipboard history), and HeliBoard's **gesture data gathering** (an
upstream research feature; text in its screens refers to HeliBoard and its project). Gesture data gathering is off by default. If you turn
it on, it stores the **words** you swipe together with the gesture traces and timestamps in the app database (not in the encrypted
Vibeboard store), and offers to save or e-mail an archive; nothing is sent unless you do that. Leave it off unless you have read its screens.

## What leaves the device

Nothing, unless you act:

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
