# Word decoder prototype (phase 2): design, simulator and measurements

Branch `p2-decoder`, Gradle module `:engine` (package `dev.vibeboard.engine.decode`, pure JVM, no Android classes; the app does not
depend on it). Everything here was measured offline on a dev VM against simulated typing. Nothing in this document is a measurement
of the phone, and the simulated typist is the user's measured touch statistics plus assumptions that are listed below.

Contents: 1 what exists and how to rerun it; 2 data; 3 the model and every judgement call; 4 the simulator; 5 results; 6 limits of
simulation and what the phone should log; 7 unfinished.

## 1. What exists

| Part | File (engine/src/main/kotlin/dev/vibeboard/engine/decode) |
|---|---|
| Key geometry (the user's layout, or any export profile's key table) | `Geometry.kt` |
| Touch model: fit from per-key sums, hand-made, density, sampling | `TouchModel.kt`, `ExportReader.kt` |
| Held-out validation of the touch model on the real tap sample | `TouchValidation.kt` |
| Lexicon trie, character model, unigram and n-gram language models | `Lexicon.kt`, `LanguageModel.kt` |
| Adapter to the on-device model (host build of `libvb_llm.so`) | `RealLm.kt`, `../llm/HostNativeLlm.kt` |
| Beam decoder | `Decoder.kt` |
| Baselines: literal key, personal hit regions, plain edit-distance corrector | `Baselines.kt` |
| Typing simulator | `Simulator.kt` |
| Evaluation runner and metrics | `Eval.kt`, `EvalMain.kt` |

Unit tests: `engine/src/test` (27 tests: geometry, fit recovering known offsets, density integrating to one, sampling, export parsing,
the hand-made decoder cases below, language models, plain corrector, simulator and scoring). Run `./gradlew :engine:test`.

Rerun (all on the dev VM; the export is read from the path in `VB_EXPORT`, never copied; data directory from section 2):

```
./gradlew :engine:installDist
CP='engine/build/install/engine/lib/*'
java -cp "$CP" dev.vibeboard.engine.decode.EvalMainKt touchval          # touch-model validation (section 5.1)
java -cp "$CP" dev.vibeboard.engine.decode.EvalMainKt selfcheck         # simulator calibration (5.1)
java -cp "$CP" dev.vibeboard.engine.decode.EvalMainKt run data=$DATA split=test words=5000 seed=1001 systems=SYSFILE > shard1.res
java -cp "$CP" dev.vibeboard.engine.decode.EvalMainKt merge --csv shard*.res   # adds shards up, prints the table
```

`SYSFILE` has one system per line: `label kind key=value ...` with kind `literal`, `hit`, `plain1`, `plain2` or `dec` (keys: `lm=uni|ngram|real`,
`alpha`, `margin`, `beam`, `prune`, `edits`, `topk`, `tk`, `moves`, `touch=personal|half|group|printed|printedL`, `tscale`, `hidden`, `hsprior`, `pot`,
`ooctx`); global keys `tail=W,S`, `spread`, `unk`, `charw`, `ool`, `lexicon`. The real model needs
`-Dvb.llm.lib=<libvb_llm.so> -Dvb.llm.model=<gguf>`. Shards with different `seed=` are independent and run in parallel (one JVM each).
The seeds used for tuning (dev text) and for the final table (test text) are disjoint. On the maintainer's setup the wrappers are
`scripts/vbdec`, `scripts/vbdec-bg`, `scripts/vbdec-sweep` (not in this repository).

RESULTS_PLACEHOLDER
