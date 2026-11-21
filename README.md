# Vibeboard

A personal Android keyboard that decides every tap, correction and swipe with one probabilistic engine: an
on-device language model multiplied by a touch model learned from the user's own typing. Layout and behaviour
follow SwiftKey.

Status: phase 0 (HeliBoard rebranded; no engine changes yet).

## Origins and licences

- Based on [HeliBoard](https://github.com/Helium314/HeliBoard) (GPL-3.0), itself derived from OpenBoard and the
  AOSP LatinIME keyboard. The `upstream` branch tracks HeliBoard's `main`; its README is kept as
  `README-HeliBoard.md`. This project is therefore GPL-3.0 as a whole (see `LICENSE`).
- The on-device model layer will be adapted from [Lokey](https://github.com/Ninnix/lokey) (MIT) and uses
  [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT). Their notices are kept with the imported code.
- The Java/Kotlin namespace stays `helium314.keyboard` to keep upstream merges simple; the application id is
  `dev.vibeboard.keyboard`.

## Building

Release builds use the `nouserlib` variant (no loading of user-supplied gesture libraries):
`./gradlew assembleNouserlib`, then sign the APK. JDK 17, Android SDK 37, NDK 28.0.13004108.
