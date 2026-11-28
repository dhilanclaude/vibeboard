# Vibeboard

Vibeboard is an experimental Android keyboard. It is a personal project: it is built around one person's typing on one
phone, it has no releases, no store listing and no support, and it can change or break at any time. Do not rely on it as
your only keyboard.

It is a fork of [HeliBoard](https://github.com/Helium314/HeliBoard) (GPL-3.0), which in turn derives from OpenBoard and the
AOSP LatinIME keyboard. Everything that HeliBoard does, this keyboard still does; the additions are listed below. This
project is not affiliated with or endorsed by HeliBoard or its authors, and problems with Vibeboard should not be reported
to them.

## What is different from HeliBoard

- **A personal touch model.** The keyboard records, as numbers only, where your thumbs land relative to each key. From these
  statistics it builds "personal hit regions" (which key a touch belongs to follows where you actually land) and a movable
  top edge of the space bar. Both are on by default and can be switched off.
- **A noisy-channel word decoder** (`engine/`). It scores words by how well the touches fit the keys of a word and how likely the
  word is (dictionary, a small bundled n-gram, your own words). It runs in *shadow mode* by default: it logs numbers about
  what it would have done and changes nothing you see. Letting it make the autocorrection decisions is a switch
  (`vb_decoder_corrects`) that is **off by default**.
- **An optional on-device language model** (`llm/`, llama.cpp). It is not part of the app. If you import a model file it is
  used to score suggestions, and, with the decoder switch on, as a second opinion where the decoder is unsure. Without a
  model nothing changes. See "The language model" below.
- **A swipe (gesture) decoder** (`engine/.../swipe`). Designed and measured offline; the app uses it for the experimental "Swipe typing"
  setting (off by default, English only, see docs/engine-swipe.md). HeliBoard's own gesture typing still needs its closed-source library, as upstream.
- **Typing details**: learned capitals (words you keep capitalizing come out that way), word-wise held Backspace, SwiftKey-like
  layout and theme details, keyboard haptics ported from Lokey, a new launcher icon, and other small settings. Most of them
  have a switch in the settings.
- **Collection of typing statistics on the device** (see [PRIVACY.md](PRIVACY.md)). It is on by default, stays on the device,
  and leaves it only if you export a file by hand.

## What works, and how well it is known to work

- The base keyboard is HeliBoard with its settings, layouts and dictionaries.
- The touch statistics, hit regions, space-bar edge, export and erase functions are implemented and covered by unit tests; they
  have been used on one phone by the maintainer.
- The word decoder was designed and measured **offline on simulated typing** (docs/engine-decoder.md). Nothing in sections 1 to 7 of
  that document is a measurement of a phone. Its live correction path and the language-model cascade are new and have little
  real-world use; that is why they are off by default.
- The swipe decoder was evaluated offline on a public data set and on simulation (docs/engine-swipe.md), not on a device.
- There is no INTERNET permission in the app's manifests (the app cannot connect to the network). The `READ_CONTACTS` and user
  dictionary permissions are inherited from HeliBoard (suggestions of names and of your user dictionary).

## Building

You need JDK 17, the Android SDK (compile and target SDK 37, minSdk 21), the NDK versions pinned in the Gradle files
(`app`: 28.0.13004108, `llm`: 28.2.13676358) and CMake 3.31.6 from the SDK manager. Put the SDK location in `local.properties`
(`sdk.dir=...`, the file is ignored by git).

```
git clone --recurse-submodules <this repository>
# or, in an existing clone:
git submodule update --init third_party/llama.cpp

./gradlew assembleDebug          # debug build, application id dev.vibeboard.keyboard.debug
./gradlew assembleNouserlib      # release-like build without loading of user-supplied gesture libraries
./gradlew :engine:test :engine-eval:test   # the pure JVM tests of the decoder libraries
```

- The `third_party/llama.cpp` submodule is a pinned fork (https://github.com/Loina-AI/llama.cpp, see `llm/NOTICE` for the commit).
  The `:llm` module does not configure without it.
- The `:llm` native library is built for `arm64-v8a` and `x86_64` only. On 32-bit devices the app works without the language model.
- Release builds are **not signed** by this repository (there is no signing configuration, key or password in it). Sign the APK with
  your own key if you install a release-like build.
- The evaluation tools in `engine-eval/` need public data sets that are not in the repository; see docs/engine-decoder.md section 2
  and `engine-eval/tools/eval-data.sh`.

## The language model

The model file is **not bundled**, and the app has no network permission, so it never downloads anything. **Which file for which phone, the steps, what importing turns on and how to undo it: [docs/models.md](docs/models.md).** In short:

1. Open Settings > Language model. The screen lists the pinned model files (LFM2.5 350M in three quantisations, from the
   Hugging Face repository `LiquidAI/LFM2.5-350M-GGUF` at a fixed commit) and opens the download links in your **browser**.
2. Download a file there (about 210 to 380 MB) and import it with "Import model file". The app copies it into its private
   storage and checks it against the pinned size and SHA-256 hash.
3. The model is excluded from backup and device transfer. Remove it with "Delete model" on the same screen.

The model has its own license, the **LFM Open License v1.0 (Liquid AI, Inc.)**: free for personal, research and non-commercial use and for
commercial use by organizations with annual revenue below US$10 million; commercial use above that is not licensed. Read it before using
the model: https://huggingface.co/LiquidAI/LFM2.5-350M-GGUF (the app links the license text on the same screen). The license of this
repository does not extend to the model.

Another GGUF model can be imported over the first one at any time; the keyboard switches to it without a restart (what was derived from the old model is dropped
and rebuilt). The file must be a readable GGUF with a vocabulary, and the phone needs free space for it next to the old one. Two kinds of files are known by their
hash and have their correction settings fitted: the LFM2.5 350M files above and `SmolLM2-135M-Q8_0.gguf` (SmolLM2 135M, Apache-2.0, about 145 MB; the repository
`ggml-org/SmolLM2-135M-GGUF`). Any other model works with generic settings, which the screen says. Details: docs/engine-decoder.md, section "Another language model".

## License

Vibeboard as a whole is licensed under the **GNU General Public License v3.0 only** (`LICENSE`), like HeliBoard. New source files carry
`SPDX-License-Identifier: GPL-3.0-only`. Parts that come from the AOSP keyboard are Apache-2.0 (`LICENSE-Apache-2.0`); some HeliBoard
resources are CC BY-SA 4.0 (`LICENSE-CC-BY-SA-4.0`). Third-party code and data that was added for Vibeboard, with their licenses and
attributions, are listed in [NOTICE](NOTICE), `llm/NOTICE` and `app/src/main/assets/ngram-en.NOTICE.txt`.

## Credits

- [HeliBoard](https://github.com/Helium314/HeliBoard) by Helium314 and its contributors, and everything it builds on: OpenBoard, the AOSP
  keyboard (LatinIME), LineageOS, Simple Keyboard, Indic Keyboard, FlorisBoard. HeliBoard's own README is kept as
  [README-HeliBoard.md](README-HeliBoard.md).
- [Lokey](https://github.com/Ninnix/lokey) (MIT, Nicolo' D'Evangelista): the haptic effect tables and parts of the language-model scoring
  core were ported from it.
- [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT, the ggml authors) runs the language model.
- OpenAssistant oasst1 (Apache-2.0) and Anthropic hh-rlhf (MIT): the bundled word-pair counts and unknown-word list were derived from them.
- "How We Swipe" (Leiva, Kim, Cui, Bi, Oulasvirta, MobileHCI 2021, MIT): the default swipe parameters were fitted on it.

## Documents

- [PRIVACY.md](PRIVACY.md): what the keyboard records, where it is stored, what an export contains, how to turn it off and erase it.
- [NOTICE](NOTICE): third-party notices.
- [docs/vibeboard-collect-schema.md](docs/vibeboard-collect-schema.md): the exact format of the stored and exported data.
- [docs/engine-decoder.md](docs/engine-decoder.md): design, simulator, measurements and limits of the word decoder and the language-model cascade.
- [docs/engine-swipe.md](docs/engine-swipe.md): design, data and licenses of the swipe decoder library.
- [README-HeliBoard.md](README-HeliBoard.md), [CONTRIBUTING.md](CONTRIBUTING.md), [AI_USAGE.md](AI_USAGE.md): HeliBoard's documents, kept for
  reference; they describe HeliBoard, not this project (see the note at the top of each).

## Conventions

The project uses American spelling in everything it writes: the text shown in the keyboard and its settings, the documents and the comments (color, center, behavior, license, recognize, gray, neighbor, favorite, catalog, labeled, canceled, modeled, judgment, learned, while, analyze, defense, period for the sentence-ending mark). The unit test AmericanSpellingTest fails on British forms in user-visible strings. Stored keys, counter names and export field names keep the spelling they were first given, so that old data stays readable. The word list is app/src/test/resources/american_spelling_words.txt.
