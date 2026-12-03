# Architecture map

A map for people who want to change something, not a design log: the design log is [engine-decoder.md](engine-decoder.md), and every
section there says what to read next. This page says where things are, in the order a keystroke meets them. Paths are relative to the
repository root; `app/src/main/java` is written `app/` below. Class names are in code font so that you can search for them.

## 1. Package map

Four Gradle modules (`settings.gradle`):

| Module | What is in it |
|---|---|
| `app` | The keyboard. HeliBoard's code under `app/src/main/java/helium314/keyboard/` (keyboard view, `KeyDetector`, `PointerTracker`, `InputLogic`, `Suggest`, settings), Vibeboard's code under `app/src/main/java/dev/vibeboard/`. Vibeboard's changes inside HeliBoard's files are one-line hooks marked `// vibeboard`. |
| `engine` | Pure Kotlin, no Android: the decoder, key decision, personal store model, swipe decoder (`engine/src/main/kotlin/dev/vibeboard/engine/{decode,learn,personal,predict,swipe}`). Tested on the JVM (`:engine:test`). |
| `engine-eval` | Offline simulators and evaluation harnesses over the engine (`engine-eval/src/main/kotlin/dev/vibeboard/`): `Simulator`, `Cascade`, the `*Eval` classes. Not part of the app. |
| `llm` | The optional on-device language model: `LlmEngine`, `ModelStore`, `ModelMemory`, `ModelCatalog` (`llm/src/main/java/dev/vibeboard/llm/`), with `third_party/llama.cpp` as native backend. |

Packages of `dev.vibeboard` in `app`:

| Package | Role |
|---|---|
| `engine` | Where a touch becomes a key: `HitEngine` (with `HitGuard`), `HitTable`, `KeyHit`, `HitOffsets`, `SpaceEdge`, `KeyPriors` (with `PriorTouch`), `ModelKeyPriors`, `KeyViz`. |
| `shadow` | The word decoder as the app runs it: `LiveDecoder`, `CascadeLive`, `DecoderShadow`, `ShadowTouch`, `LexiconBuilder`, `SpaceRepair`, `HandleCorrect`, `PrevCheck`, `DualModel`. |
| `typing` | Typing features: `VbTyping`, `LearnedCorrections`, `CorrectionTracker`, `LearnedCapitals`, `Handles`, `AddressRule`, `VbSpaceSwipe`, `VbComplete`. |
| `predict` | Next-word predictions: `VbPredict`, `PredictController`, `MessageMemory`. |
| `personal` | The personal language store: `VbPersonal`, `LearnedEntries`, `InheritedData`. |
| `swipe` | Swipe typing: `SwipeTyping`, `GestureGuard`, `SwipeModel`, `SwipeFitStore`. |
| `collect` | Everything that is counted, stored, exported or shared: `VbCollect`, `VbTouch`, `Stats`, `Export`, `SecureStore`, `SaveHub`, `Keep`, `ShareExport`, `ShareAllowlist`, `SettingsBlock`. |
| `settings` | Vibeboard's settings screens and the defaults machinery: `DefaultGenerations`, `DefaultsMigration`, `MergedRows`, `VbSearch`. |
| `llm`, `glue` | The app side of the language model: `LlmSetup`, `ModelImport`, `LlmGlue`. |
| `feedback`, `layout`, `strip`, `start`, `startup`, `inspect` | Haptics, layout edits, strip helpers, start-of-message suggestions, start-up jobs, and the decision inspector (a debug view). |

## 2. The life of a tap

From finger down to a letter in the text field. Nothing on this path waits for the decoder: a late result means the plain rule for that touch.

1. **Touch down.** `PointerTracker` (HeliBoard) receives the event and calls `VbTouch.down` (collects the tap as numbers; `VbTouch` also
   calls `KeyPriors.touchDown`, so the next state's prior is computed while the finger is still down).
2. **Which key.** `PointerTracker` asks `KeyDetector.detectHitKey`. For a new touch, `KeyDetector.vbRefresh` has already taken the
   current tables for the whole touch (press, move and release agree). The decision has three steps, all in functions that `KeyViz` calls too
   (`KeyDetector.vbDecideAt`), so the debug overlay shows exactly what a tap gets:
   1. the stock cell (`detectStockHitKey`, HeliBoard);
   2. the personal hit regions: `HitGuard.detect` over a `KeyHit` and `HitTable`, with offsets from `HitOffsets` (`OffsetBuilder`) and the
      space bar's learned edge (`SpaceEdge`). Function and punctuation keys are never moved. `HitEngine` builds the tables off the main thread;
      until one exists the stock cell stands;
   3. the context-aware key targets: `HitGuard.prior` hands the touch to a per-finger `PriorTouch`, which calls `KeyPriors.decide`. That weighs how
      likely each key is next, given the taps of the word so far and the previous words, with the shapes of `TapField` (module `engine`, file
      `engine/src/main/kotlin/dev/vibeboard/engine/decode/TapField.kt`, modes Off, Protected, Balanced, Free: `TapMode`). The prior itself comes from
      `LiveDecoder.priorFor`, computed on its own thread after every input event and published as an immutable `KeyPriors.Snapshot`; `PriorTouch`
      uses it only if its id is still current when the finger went down. A function key, a field that is not collected, a second finger or any
      exception means the decision of step 2. `ModelKeyPriors` mixes the language model's next-letter table into the prior at word boundaries.
3. **Press, move, release.** `KeyDetector.vbSquaredDistanceToEdge` gives the hysteresis for moving from one key to another with the same regions.
   `GestureGuard` (`swipe`) decides whether a touch has become a swipe.
4. **Release to code.** `PointerTracker.detectAndSendKey` reports the key to `VbTouch.keyUp` (the tap, with its offset from the key center, is
   counted in `StatsStore`) and sends the code to `InputLogic.onCodeInput` (`app/src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java`). The letter is appended to the composing
   word (`WordComposer`) and the suggestions are recomputed: the next section.

## 3. The life of a word

1. **Suggestions.** After each tap `InputLogic` asks `Suggest` (`app/src/main/java/helium314/keyboard/latin/suggestions/Suggest.kt`) for suggested words. It calls
   `LiveDecoder.decide` (or `decideCompound` for a word with sides), which runs the `Decoder` (module `engine`: a search over the taps against the
   `Lexicon` trie, scored by the touch model `TouchModel` fed by `ShadowTouch`, a `LanguageModel` (a bundled background n-gram, `NgramAsset`,
   plus the user's words, `UserWords`, and the personal store), moves and spelling models). The result is keep the typed string or replace it;
   `Suggest` puts it on the strip and uses it as the autocorrection. `LiveDecoder.RULE_VERSION` names the decision rule: it goes up by one when the rule changes.
2. **The cascade.** Where the decoder is unsure, or in general when the model has scored in time, the on-device model rescores a few
   hypotheses as whole words (`CascadeRule` in `engine`, the live part `CascadeLive`, requests through `LlmGlue` into `LlmEngine`). Nothing waits
   for the model longer than a small budget (`AdaptiveWait`): when it is late the decoder's own decision stands. `DualModel` runs a second model in
   shadow only.
3. **Repairs.** `SpaceRepair` (missing spaces), `HandleCorrect` (known handles), `PrevCheck` and `PrevWordRule` (a real word typed for another real
   word, checked once the next word is there), `VbTyping`.
4. **Commit.** A space, a pick from the strip or punctuation commits the word through `InputLogic`. `VbCollect` aligns the word with its taps
   (`Aligner`, `Labeller`) and counts what happened. `VbPersonal` gives the kept word to the personal store (`PersonalModel`).
5. **Corrections by the user.** `CorrectionTracker` follows committed words for a short while; a small edit the user makes by hand becomes a
   pair in `LearnedCorrections` (rules in `CorrectionRules`, file `app/src/main/java/dev/vibeboard/typing/CorrectionModel.kt`). The learned weights (`VbLearner`) and
   `LearnedCapitals` follow the same way. Next-word predictions are `VbPredict` and `PredictController`.

## 4. The data stores, and what is never stored

- **`SecureStore`** (`collect`): the one encrypted file format (AES-256-GCM, key in the Android Keystore via `KeystoreCipher`; a locked
  device is "try later", a lost key is "never readable again"). Statistics, learner weights, the personal store, learned capitals and corrections
  are payloads of it.
- **`SaveHub`** (`collect`): the one writer. A changed store is written after a typing pause, after a number of changes, or after the keyboard
  was hidden for a while, all in one round; the final write (`SaveCoordinator.flushAll`) is for the moments the process can be stopped.
- **`Keep`** (`collect`): the gate for everything that is kept. Nothing is kept from a private field (no personalization asked, incognito,
  the user's own switch, password and address fields, a locked device). Every store calls `Keep.allowed` at its write entry points.
- **`Export`** (the optional data export: the schema number is `CollectCodec.SCHEMA` in `Export.kt`, the format is in [vibeboard-collect-schema.md](vibeboard-collect-schema.md)),
  **`ShareExport`** and **`ShareAllowlist`** (the share file: an allowlist of counter and timing-stage names; a name that is not on it is
  dropped, however harmless it looks), **`SettingsBlock`** (preferences in effect: switches, numbers and closed choices only; any other string is
  left out and only its key name is listed).
- **Never stored or exported:** the text of what you typed, except in the four places [PRIVACY.md](../PRIVACY.md) names (learned capitals,
  personal store, learned corrections, and the correction log, a debug aid that is off by default); anything from a private field; raw touch
  sequences; timestamps finer than a day number; absolute model scores; keys, passwords, tokens; device identifiers. The app has no INTERNET
  permission. PRIVACY.md is the exact list; if it and the code disagree, fix the code or the page in the same change.

## 5. Settings, counters and export fields: where to register what

**A new setting.** A preference key is never renamed or removed (other installs and branches read it), so choose the name once.

| Step | File | Test that tells you when you forgot |
|---|---|---|
| Declare the key and its default constant in the feature's own object (for example `VbTypingSettings`) | `app/src/main/java/dev/vibeboard/typing/VbTypingSettings.kt` or the feature's file | |
| List the default | `app/src/main/java/dev/vibeboard/collect/VbSettingDefaults.kt` (`VbSettingDefaults.all`) | `VbDefaultsTest`, `SettingsBlockCoverageTest` |
| Show it in the export's settings block (a string setting with a closed set of values goes into `SettingsBlock.CHOICES`) | `app/src/main/java/dev/vibeboard/collect/SettingsBlock.kt` | `SettingsBlockCoverageTest`, `SettingsBlockTest` |
| Show it on a screen (it is then searchable, and "show in settings" lands on it, with nothing else to register: see "Settings search" below) | the list of rows of the screen: `xxxItems` in the screen's file (HeliBoard's screens and Swipe typing), or `VbSearch.entries` for one of Vibeboard's hand-built screens | `SettingsScreensTest`, `SettingsJumpTest`, `VbSearchTest` |
| Two preferences shown as one row | `app/src/main/java/dev/vibeboard/settings/MergedRows.kt` | `VbDefaultsTest` |
| Key stability: the key and its stored form must stay readable | published list `app/src/test/resources/setting_keys_published.tsv` (extended after a release with `tools/published-setting-keys.sh add LABEL REF`); a deliberate migration is a row in `app/src/test/resources/setting_key_migrations.tsv` | `SettingKeyStabilityTest` |

**Changing the default of an existing setting.** Add a `Generation` to `DefaultGenerations` (next id, a date, one `Change` per key with the old
value as a literal and the new value). `DefaultsMigration` freezes the old value for installs that already exist (a correction row is followed
by them instead). Then update the expected row of `VbDefaultsTest`, and record it for `AtRestGuardTest` and `DefaultsInteractionTest` as they
tell you. A new or moved constant of the key decision needs an entry in [constants-provenance.md](constants-provenance.md).

**A new counter.** Counters are named strings counted with `StatsStore.count` (names in `Counter` in `Stats.kt`, or a constant of your feature);
no schema bump. They appear in the export automatically. They are in the share file only if the name is on `ShareAllowlist` (a counter name must
never be built from typed text, a package or a field). Say what the counter is in [vibeboard-collect-schema.md](vibeboard-collect-schema.md). `ShareExportTest` shows what the
allowlist lets through.

**A new export field.** Edit `Export.kt`, raise `CollectCodec.SCHEMA` by one, document the field in `docs/vibeboard-collect-schema.md`, and update `ExportTest`
(and `ShareExportTest` if the field might reach the share file: it must not unless it is on the allowlist on purpose).

**A new file that stores something.** It must call `Keep.allowed` at its write entry points, and be named in `KeepGateTest`. New stored data
needs the maintainer's approval first and an update of PRIVACY.md.

**A changed decision rule.** Raise `LiveDecoder.RULE_VERSION` and add a numbered section to `engine-decoder.md`.

## 6. The tests a contributor will meet

`:app:testDebugUnitTest`, `:engine:test` and `:engine-eval:test` all run, and one failing test stops the merge ([CONTRIBUTING.md](../CONTRIBUTING.md)).
The ones that guard a rule rather than one feature (test files are under `app/src/test/java/dev/vibeboard/` unless noted):

| Test | Guards |
|---|---|
| `AtRestGuardTest`, `DefaultsInteractionTest` (`engine/`) | The keyboard at rest with the shipped settings and with every combination of changed defaults; constants of the key decision. Never loosen a bound. |
| `VbDefaultsTest`, `DefaultGenerationsTest`, `SettingKeyStabilityTest`, `SettingsBlockCoverageTest` (`settings/`) | Defaults, their changes, key stability, settings listed for the export. |
| `KeepGateTest`, `ShareExportTest`, `SettingsBlockTest`, `SecureStoreTest`, `SaveHubTest` (`collect/`) | The gate for private fields, the allowlist, the store format and its writer. |
| `PrivateDataGuardTest` | Sources and documents contain no machine names, personal paths or device names. |
| `OfflineTest` | No network access in the code. |
| `AmericanSpellingTest` | American spelling in user-visible strings; the word list is `app/src/test/resources/american_spelling_words.txt`. |
| `VbSearchTest` | Every row of Vibeboard's screens is searchable. |
| `SettingsJumpTest` (abstract; run as `SettingsJumpAsInstalledTest`, `SettingsJumpAllOnTest`, `SettingsJumpAllOffTest`, one state each, so that they run in parallel) | Every result of the settings search jumps to its row and the row lights up, on the real navigation graph, in three states of the switches. |
| `SettingsScreensTest` | A row has one home, every row a screen lists is a setting and every setting is on a screen, lists never leave a row out, a grayed row names what it needs. |

**Settings search (how "show in settings" finds the row).** The screens' own lists of rows (`SettingsScreens`, `helium314.keyboard.settings.SettingsRows.kt`) are the only
place that says which screen shows a setting: the screen draws exactly that list (`SettingsScreens.itemsOf`), and `SettingsContainer` derives the route of every
search result from the same lists. There is no table of routes and no override. A row that a parent setting turns off is still in its list: `rowIf` shows it grayed with a
"Needs ..." line, so a jump finds it; `rowOnlyIf` is for a row that the device or build does not have, which is not searchable. A key on two screens, a listed key without
a setting, a setting on no screen and a screen with a list of its own all fail `SettingsScreensTest`. One part is not derived: Vibeboard's hand-built screens (Typing accuracy,
Your data and privacy, Developer, Language model, ...) draw their rows in code, so their `VbSearch.entries` name the screen by hand; `SettingsJumpTest` composes those
screens and fails for an entry whose row is not on its screen, in every state. A hand-built row must use `Preference`, `SwitchPreference` and the like (or `jumpModifier`) to be a jump target.

If a guard test fails, its message says which entry is missing and what to write; read it before changing the test.
