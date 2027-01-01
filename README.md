# Vibeboard

Vibeboard is an Android keyboard for people who want a keyboard that learns from their own typing, entirely on the phone. It is a
fork of [HeliBoard](https://github.com/Helium314/HeliBoard): everything HeliBoard does, Vibeboard still does. On top of that it
learns where your thumbs actually land, learns your words and corrections, can use a small language model that you import yourself,
and shows you what it has learned and lets you delete it.

It took its inspiration from [Lokey](https://github.com/Ninnix/lokey), an open-source AI keyboard by Nicolò D'Evangelista. This
project began as an evaluation of Lokey, and two of its starting ideas come from there: keys that adapt to the likely next letter,
and a small language model running on the phone. Some of Lokey's code is used here under its MIT license (see [Credits](#credits)).

Many of its defaults, the placement of its symbols, a number of small features and its dark theme are modeled on SwiftKey, the keyboard the maintainer used before: for example where the long-press symbols sit, word-by-word Backspace when held, the paste shortcut in the suggestion strip, and the look of the dark theme. Vibeboard is not affiliated with SwiftKey or Microsoft and contains none of its code; it imitates behavior and appearance only.

**Status: experimental.** It is a personal project with no store listing and no support; releases are occasional. It can change or
break at any time; do not rely on it as your only keyboard.

**Fully vibecoded.** Everything this project adds to HeliBoard (the code, the tests and the documents) was written by an AI coding
assistant. The maintainer directed the work in conversation, tested the builds on their own phone and made the decisions, but did
not write the code or review it line by line. The commit history shows this: the commits are authored by the assistant with a
noreply address. Read the code with that in mind.

- Package name: `dev.vibeboard.keyboard` (debug builds: `dev.vibeboard.keyboard.debug`). Android 5.0 and newer (minSdk 21).
- **No INTERNET permission.** The app cannot connect to the network. See [Privacy](#privacy).
- License: GPL-3.0-only, like HeliBoard. See [License](#license).

## See it work

<p align="center">
  <img src="docs/media/balanced.gif" width="360" alt="The keyboard in Balanced mode while 'This is vibeboard' is typed: the key regions shift a little with the likely next letter, every key keeps its middle">
  <img src="docs/media/free.gif" width="360" alt="The keyboard in Free mode while 'This is vibeboard' is typed: a likely next letter takes over much of its neighbors">
</p>

Both clips type "This is vibeboard" with the same imported language model and the same learned key centers (recorded on an emulator with
injected taps). After every letter, each key's touch region grows or shrinks with how likely that letter is to come next, and the
printed letters move to the middle of their regions. **Balanced** (the default, left) caps that pull and fades it out toward each key's
own center, so every key keeps its middle; **Free** (right) has no cap, so a nearly certain letter can take over its neighbors, whose
letters are then drawn dimmed. The thin lines are the region borders ("Show key shapes", on by default for a new installation; it can be
switched off under Settings > "Typing accuracy"). The mode is chosen under Settings > "Typing accuracy" > "Key targets".

## How it relates to HeliBoard

Vibeboard is a fork, not a replacement and not an official variant. It keeps HeliBoard's layouts, dictionaries, themes, clipboard
history, emoji and settings, and follows HeliBoard's code structure. HeliBoard's own README is kept as
[README-HeliBoard.md](README-HeliBoard.md). This project is not affiliated with or endorsed by HeliBoard or its authors, and problems
with Vibeboard should not be reported to them. HeliBoard's closed-source gesture library and its gesture data gathering are not part
of Vibeboard (see [PRIVACY.md](PRIVACY.md)).

## What it does differently

Everything below has a switch in Settings; the screen names are given in quotes. "On" and "off" are the defaults.

- **Key targets that follow your thumbs** (Settings > "Typing accuracy"). The keyboard keeps numbers about where your taps land
  relative to each key and moves the invisible hit regions to match ("Personal hit regions", on; "Space bar edge", on). Near the border
  of two keys, "Key targets" lets the likelier next letter win, within limits: Off, Protected, **Balanced (the default)** or Free (the
  setting is still labeled experimental in the app). "Long-press symbols use" chooses which
  key a long press takes its symbol from (default: the key the tap went to). "Show key shapes" draws the regions.
- **A word decoder** (`engine/`). It judges words by how well your touches fit the word's keys and how likely the word is
  (dictionary, a small built-in word-pair table, your own words). By default it runs in *shadow mode*: it only records numbers about what
  it would have done and changes nothing you see. Letting it decide autocorrections is a switch (`vb_decoder_corrects`, off).
- **Your own words** (Settings > "Your data and privacy"). The keyboard learns the words and frequent word pairs you type
  ("personal language store", on), the capitals you use ("learned capitals", on) and small corrections you make yourself ("learned
  corrections", on), and uses them for suggestions, next-word prediction and autocorrection. "What the keyboard has learned" lists
  the entries of those three stores and the words of HeliBoard's typing history (the clipboard history is on the keyboard's clipboard screen, not in that list). An e-mail address or a
  web address, and a word typed after a sign such as `@` or `#`, is listed from the first time you type it, marked "Typed once (not offered yet)", and can be forgotten there.
  You can remove listed entries one by one or everything at once.
- **An optional on-device language model** (`llm/`, llama.cpp). It is not part of the app. If you import a model file it scores
  suggestions and, with the decoder switch on, acts as a second opinion where the decoder is unsure (Settings > "Language model"). Without
  a model nothing changes. See [Language model](#language-model).
- **Swipe typing** (Settings > "Swipe typing"; on for a new install, and as you left it on an install made before; English only, experimental). Vibeboard's own decoder, measured offline on a public
  data set ([docs/engine-swipe.md](docs/engine-swipe.md)); it does not use HeliBoard's closed-source library.
- **Long-press menus** (Settings > "Preferences" > "Long-press menus"). Pick any key of your letter layout from a picture of it, see what its
  long-press menu holds, add entries (any text, also several characters), remove them, move them, choose which one is the default (typed by holding and lifting), and reset a key or the whole layout to the
  default. Your entries work like the built-in ones (slide to one and lift; a hint label if "Select hint source" uses them) and are applied on
  top of the menu HeliBoard makes, so the popup key order, the number row and the language still decide the rest. Edits belong to a layout
  (every language that uses that layout shares them), are kept across updates, are part of the app's own settings backup, and are never part of
  the statistics or the file you can share. A key you do not change is exactly as it was. "Add each key's own letter to its long-press menu"
  (Typing accuracy) only adds the letter to keys you have not changed.
- **Typing details**: word-wise Backspace when held, the details modeled on SwiftKey (see the paragraph near the top), haptic effects ported from
  [Lokey](https://github.com/Ninnix/lokey), repair of missing and stray spaces (also words typed with no spaces at all, up to eight; an optional "Forgiving space bar" that the keyboard can switch on for you when your space taps often land just under the keyboard, and an optional "Learn how often you miss a space"), an optional recognition of web addresses while typing, one setting for special keys in address fields, a
  decision inspector for debugging, a new launcher icon, and other small switches.
- **Statistics on the device** (see [Privacy](#privacy)). Numbers about your typing are collected on the device by default, stay on
  it, and leave it only if you export a file by hand, tap Share on the optional share screen, make the backup file, or leave Android backup on.

How well each part is known to work:

- The base keyboard is HeliBoard with its settings, layouts and dictionaries.
- Touch statistics, hit regions, space-bar edge, export, backup and erase functions are implemented and covered by unit tests, and have
  been used on one phone by the maintainer.
- The word decoder was designed and measured **offline on simulated typing and public typing data**
  ([docs/engine-decoder.md](docs/engine-decoder.md)). Its live correction path and the language-model cascade have little real-world use,
  which is why they are off or in shadow mode by default.
- The swipe decoder was evaluated offline and on emulators, with little use on real phones.
- Permissions (all inherited from HeliBoard except `PACKAGE_USAGE_STATS`, the last; there is no INTERNET permission): `READ_CONTACTS` (contact names in suggestions, only if you switch that on), `READ_USER_DICTIONARY` and `WRITE_USER_DICTIONARY` (your Android user dictionary in suggestions), `VIBRATE` (the key-press vibration, Settings > Preferences) and `RECEIVE_BOOT_COMPLETED` (after a restart or an update the keyboard checks whether the launcher icon should show, which matters on Android 9 and older, and ends its process if it is not the keyboard in use) and `PACKAGE_USAGE_STATS` (Usage access, which Android never grants by itself: you grant it in the system settings, and only the clipboard switch "Ignore the sensitive mark" uses it, off by default, to see which app was brought to the front last, within the past hour, when a clip marked as sensitive is copied; nothing of it is kept). The manifest also asks Android (`<queries>`) to let the keyboard see (1) other keyboard apps, for the keyboard-switching key and the picker (HeliBoard had asked for every app that has any intent filter; Vibeboard asks only for apps that offer a keyboard), and (2) the apps that have a launcher icon, used for the "Use apps" suggestion source, which is off by default and, when on, adds app names to the suggestions on the phone, and for the "Add app" choice and the installed check of the list under "Ignore the sensitive mark" (shown on the screen, kept nowhere).

## Privacy

The full statement, checked against the code, is [PRIVACY.md](PRIVACY.md). In short:

- No INTERNET permission, so the app cannot send anything over the network by itself.
- **Stored on the device** (in the app's private, encrypted storage): numbers about your taps and typing (offsets from key centers,
  timings, counters, short logs of word *shapes* without letters), and, as words, the learned capitals, your personal word store (words,
  word pairs and triples with counts, and the web and e-mail addresses you type in full), the learned corrections, and, only if you switch on a developer aid, a correction log. Nothing is
  recorded in password fields; the list of other fields where nothing is recorded is in PRIVACY.md. The one thing kept from an e-mail field is an e-mail address typed in full (setting "Learn e-mail addresses", on by default, Settings > Text correction), also one of another person's that you type in ordinary text; it is stored the first time you type it.
- **Also stored, plain and not encrypted (HeliBoard's own)**: the typing history (the words you type and the pairs you repeat, a file per language; not in password, no-learning, incognito, address and e-mail fields) and the clipboard history (**on by default**: what you copy, kept 10 minutes unless you change it, pinned clips until you delete them; nothing copied while a password, no-learning or incognito field is in use, unless you switch on "Keep clips copied in incognito fields", which lets the no-learning and incognito fields in; never a clip an app marked as sensitive unless you switch on "Ignore the sensitive mark", except from the apps you check in its list; never a password field). The typing history is in the Android backup (on by default; the switch is on the data screen) and in the settings backup file; the clipboard history is in neither. The plain copy of the learned data that the Android backup carries is refreshed at most once an hour and can lag behind by up to an hour.
- **See it**: Settings > "Your data and privacy" shows counts and, under "What the keyboard has learned", the stored entries.
- **Delete it**: the same screen has switches for each part, "Forget the last hour / day / everything I typed", "Forget learned
  capitals" and "Erase collected data". "Forget everything I typed" also clears the typing history of every language and the unpinned clipboard clips; "Erase collected data" clears them and the pinned clips too; "Forget the last hour / day" also removes the words the typing history last saw in that time (the clipboard is not touched). Backups that Android already made are not changed. Uninstalling the app deletes the private storage.
- **Crash reports** are text files in the app's private folder (version, phone model, Android version, stack trace, the keyboard's last log lines); the settings offer to ignore, delete or save them; nothing is sent. Details in PRIVACY.md.
- **Export** ("Export logs"): one gzip JSON file that you save to a place you choose. It holds statistics and word-shape logs, the
  device model and the keyboard geometry; it does **not** hold typed text, words or the personal word store. It is still not
  anonymous (it shows how you type and on what phone): do not publish one, and do not attach one to a bug report.
  Format: [docs/vibeboard-collect-schema.md](docs/vibeboard-collect-schema.md).
- **Share statistics with the developer** (optional, Settings > Your data and privacy): a small file of numbers only, made by an allowlist, with no words or text of any kind, no phone maker or model and no time finer than a week, plus a random identifier you can reset. You read the exact file on the screen first; nothing is built, sent or shared until you tap Share, and then Android's share sheet asks which app should send it (the keyboard itself still has no internet permission). The developer uses the files only in aggregate, to tune defaults, and never publishes a person's file or its rows. Format: [docs/vibeboard-collect-schema.md](docs/vibeboard-collect-schema.md), "The share export".
- **Backup**: "Include learned data in Android backup" is on by default and puts a readable copy of the learned data (including your
  words) into the Android/Google backup, never the clipboard history. Switch it off if you do not want that. The language model is not in Google's backup; a phone-to-phone transfer on Android 12 and up carries it. To move to a new phone, make the backup file under Settings > Advanced > Backup and restore: one file with the settings, the typing history and everything learned (and the language model, if you tick that box). It is not encrypted and contains your vocabulary, so keep it somewhere private. Restoring also accepts the passphrase-protected file that the pre-release 0.3.0-rc2 could make.

## Language model

The language model is optional and **not bundled**. The setup wizard asks for one as its second step (after enabling the keyboard, before switching to it; it can be skipped with "Continue without a model"). Until one is installed, a card at the top of the settings and the Language
model screen suggest one and show the file recommended for your phone (a small pure function of its memory, cores, 64-bit support and Android
version; the project's own 39 MB file `vibeboard-tt38m-v1-Q8_0.gguf` for most phones, nothing below 2 GB of memory). Which file for which phone,
the numbers behind it, where to get it and how to import it are in [docs/models.md](docs/models.md). The app never downloads anything: you get the
file with a browser and import it (system file picker), which copies it into the app's private storage and checks its SHA-256 on a background
thread. A successful import turns on the word decoder, asking the model about every word and the model-based key targets, shows you exactly what
it turned on with an undo, and never changes a switch you set yourself. After a few hundred words the keyboard checks by itself whether the model
answers in time and says so on the Language model screen if it does not. The model is not in the cloud backup (a phone-to-phone transfer on Android 12 and up carries it; the backup file carries it only if you tick the box) and can be removed on the same screen,
which returns what the import turned on.

A model has its own license, separate from this repository's license; read it before use. The models the app knows by name and their
licenses are listed in [NOTICE](NOTICE) and on that screen.

## Updates

Vibeboard is not in an app store and does not look for updates itself (it has no internet permission), so you fetch a new build yourself:

- **By hand.** Open the [Releases page](https://github.com/dhilanclaude/vibeboard/releases) of this repository, download the newest APK
  and open it. Android installs it over the old build as an ordinary update and keeps your settings and everything the keyboard learned.
  (The first time, Android asks you to allow installs from the app you opened the file with.) A build marked "pre-release"
  there is a test build; the one marked "Latest" is the newest published version. What the names mean is in [CHANGELOG.md](CHANGELOG.md).
- **With Obtainium** (an app that installs and updates apps from their GitHub releases): add this repository's address as the source and
  switch on pre-releases only if you want the test builds as well; the published versions are normal releases. The maintainer has not tried this; it is how Obtainium follows any GitHub project.
- **Why an update installs over the old build:** every build from 0.3.0-rc2 on is signed with the one Vibeboard release key (certificate
  SHA-256 `26:A7:EB:62:DD:63:0E:60:1F:C3:56:3D:0A:0B:76:78:C2:43:D7:C8:59:07:66:6A:26:5D:93:5A:71:A1:91:6B`), and Android accepts an
  update only from the same key. A build signed with another key (a debug build you made yourself, an earlier private test build) cannot be
  installed over it: uninstall first, which deletes the app's data. Make the backup file first (Settings > Advanced > Backup and restore).

## Building

Prerequisites (this is all that is needed; the versions are pinned in the Gradle files):

- JDK 21 (the app's unit tests need it: Robolectric runs SDK 36 on Java 21 only; the app and its libraries are still Java 17 bytecode)
- Android SDK with platform 37 (compile and target SDK 37), the NDK versions `28.0.13004108` (app) and `28.2.13676358` (language-model
  library) and CMake `3.31.6`, all from the SDK manager. Gradle downloads the matching build tools itself once you have accepted the SDK licenses.
- Git, for the `llama.cpp` submodule. Your SDK location goes in `local.properties` (`sdk.dir=/path/to/sdk`; the file is ignored by git),
  or in the `ANDROID_HOME` environment variable.
- Disk space and memory: the build was tested only on a machine with 64 GB of RAM; the Gradle build and the unit tests are heavy, so allow
  several GB of RAM and about 15 GB of free disk (the SDK, the Gradle caches and the build outputs).
- On Nix (Linux, x86_64), `nix develop` opens a shell with the JDK and the Android SDK at these versions (`flake.nix`; using it means accepting the Android SDK license). See "With Nix" below.

### From a bare machine (Ubuntu 24.04, no Android Studio)

This is the whole recipe, tested on a fresh Ubuntu 24.04 machine with 16 vCPUs: the clone takes under a minute, the SDK setup a minute
or two, `assembleDebug` about 3 minutes, the engine tests about 3 and the app's unit tests about 6 (all Gradle times on that machine; a laptop is slower).

```
sudo apt-get update && sudo apt-get install -y git unzip wget openjdk-21-jdk-headless

# Android command-line tools (the SDK manager). Get the current "Command line tools only" download for Linux from
# https://developer.android.com/studio#command-line-tools-only ; the file name below is the version tested here.
export ANDROID_HOME=$HOME/android
mkdir -p $ANDROID_HOME/cmdline-tools && cd $ANDROID_HOME/cmdline-tools
wget https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip commandlinetools-linux-*.zip && mv cmdline-tools latest && cd ~

yes | $ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses      # reads and accepts the SDK licenses (read them first)
$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-37.0" "ndk;28.0.13004108" "ndk;28.2.13676358" "cmake;3.31.6"
```

`ANDROID_HOME` must be set in the shell that runs Gradle (or put `sdk.dir=/home/you/android` in `local.properties`). Then build:

```
git clone --recurse-submodules https://github.com/dhilanclaude/vibeboard.git
cd vibeboard
# or, in a clone made without submodules:  git submodule update --init third_party/llama.cpp

./gradlew assembleDebug                    # debug APK, application id dev.vibeboard.keyboard.debug
./gradlew assembleNouserlib                # release-like APK (unsigned)
./gradlew :engine:test :engine-eval:test   # the pure JVM tests of the decoder libraries
./gradlew :app:testDebugUnitTest           # the app's unit tests
```

APKs are written to `app/build/outputs/apk/` (the debug one is `app/build/outputs/apk/debug/Vibeboard_VERSION-debug.apk`). If you already
have the JDK and the SDK, only the last block applies. If `sdkmanager` complains about the Java version, point `JAVA_HOME` at the JDK 21.

### With Nix

On Linux x86_64. Install Nix (https://nixos.org/download), then turn on flakes, which `nix develop` needs and which are off by default
(without this it stops with "experimental Nix feature 'nix-command' is disabled"):

```
mkdir -p ~/.config/nix && echo 'experimental-features = nix-command flakes' >> ~/.config/nix/nix.conf
git clone --recurse-submodules https://github.com/dhilanclaude/vibeboard.git
cd vibeboard
nix develop          # the first run downloads the JDK and the SDK pieces: about 3 minutes
./gradlew assembleDebug
./gradlew :engine:test :engine-eval:test :app:testDebugUnitTest
```

Run the Gradle commands inside the `nix develop` shell (or as `nix develop --command ./gradlew ...`). Nothing else needs installing:
the shell sets `JAVA_HOME` and `ANDROID_HOME` for you.

### Notes

- `third_party/llama.cpp` is a pinned fork (https://github.com/Loina-AI/llama.cpp, commit in `llm/NOTICE`). The `:llm` module does not
  configure without it.
- The language-model library is built for `arm64-v8a` and `x86_64` only; on 32-bit devices the app works without the model.
- **Release builds are not signed by this repository**: there is no signing configuration, key or password in it. A debug build is signed
  with the Android debug key; to install a release-like build, sign it with your own key (`zipalign`, then `apksigner sign`).
  Builds signed with different keys cannot update each other: uninstall first, which deletes the app's data.
- The evaluation tools in `engine-eval/` need public data sets that are not in the repository; see docs/engine-decoder.md section 2
  and `engine-eval/tools/eval-data.sh`.

## Reporting bugs and contributing

Please use the issue tracker of this repository: the templates ask for the version (Settings > About), the phone, the Android version and
how to reproduce the problem. **Do not attach exports, logs or screenshots of what you typed** unless you have read what they contain
(see [Privacy](#privacy)). Pull requests are welcome, from friends and from strangers alike: [CONTRIBUTING.md](CONTRIBUTING.md) says what
the maintainer's check expects (all unit tests pass, JDK 21) and how a pull request is merged (your commits and authorship are kept). The
project is maintained by its maintainer with AI assistance, so review takes time.

- [CHANGELOG.md](CHANGELOG.md): what changed in each published version, and what the version names (rc, dev) mean.
- [SECURITY.md](SECURITY.md): how to report a privacy or security problem without making it public.

## License

Vibeboard as a whole is licensed under the **GNU General Public License v3.0 only** ([LICENSE](LICENSE)), like HeliBoard. New source
files carry `SPDX-License-Identifier: GPL-3.0-only`. Parts that come from the AOSP keyboard are Apache-2.0
([LICENSE-Apache-2.0](LICENSE-Apache-2.0)); some HeliBoard resources are CC BY-SA 4.0
([LICENSE-CC-BY-SA-4.0](LICENSE-CC-BY-SA-4.0)). Third-party code and data, with licenses and attributions, are listed in
[NOTICE](NOTICE), `llm/NOTICE` and `app/src/main/assets/ngram-en.NOTICE.txt`; the app shows LICENSE and NOTICE under Settings > About.

## Credits

- [HeliBoard](https://github.com/Helium314/HeliBoard) by Helium314 and its contributors, and everything it builds on: OpenBoard, the
  AOSP keyboard (LatinIME), LineageOS, Simple Keyboard, Indic Keyboard, FlorisBoard.
- [Lokey](https://github.com/Ninnix/lokey) (MIT, Nicolo' D'Evangelista): haptic effect tables and parts of the language-model scoring core.
- SwiftKey (Microsoft): the model for many defaults, the symbol layout and the dark theme. No code or assets are used.
- [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT, the ggml authors) runs the language model.
- OpenAssistant oasst1 (Apache-2.0) and Anthropic hh-rlhf (MIT): the bundled word-pair counts and unknown-word list were derived from them.
- "How We Swipe" (MIT) and "How We Type" (see NOTICE): default swipe and touch parameters were fitted on them; the data is not included.

## Documents

[docs/README.md](docs/README.md) is the index. The main ones: [PRIVACY.md](PRIVACY.md), [NOTICE](NOTICE),
[docs/vibeboard-collect-schema.md](docs/vibeboard-collect-schema.md), [docs/engine-decoder.md](docs/engine-decoder.md),
[docs/engine-swipe.md](docs/engine-swipe.md).

## Conventions

American spelling in everything the project writes: text shown in the keyboard and its settings, documents and comments (color, center,
behavior, license). The unit test `AmericanSpellingTest` fails on British forms in user-visible strings. Stored keys, counter names and export
field names keep the spelling they were first given, so old data stays readable.
