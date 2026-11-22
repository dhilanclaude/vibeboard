# Swipe (gesture) typing decoder: design, prototype and measurements

Phase-2 prototype of swipe typing for the keyboard, built offline as a pure-JVM library before anything is wired into the app. HeliBoard's own
gesture typing needs a closed-source library; this project does not use it. Everything here builds on the tap decoder of
[engine-decoder.md](engine-decoder.md) (lexicon trie, language models, keyboard geometry, evaluation conventions).

| What | Where |
|---|---|
| Library (no Android classes) | `engine/src/main/kotlin/dev/vibeboard/engine/swipe/`: `SwipeTrace.kt` (input, resampling), `SwipeParams.kt`, `SwipeLikelihood.kt` (paths, alignment, likelihood), `SwipeDecoder.kt` (search, rescoring, ranking), `SwipeFit.kt` (fitting to kept swipes) |
| Unit tests | `engine/src/test/.../swipe/SwipeDecoderTest.kt`, `engine-eval/src/test/.../swipe/SwipeSimTest.kt` |
| Simulator, baseline, evaluation runner | `engine-eval/src/main/kotlin/dev/vibeboard/engine/swipe/`: `SwipeSim.kt`, `SwipeBaseline.kt`, `SwipeEval.kt` |

Run (on a build machine; data directories as in section 2):

```
./gradlew :engine:test :engine-eval:test
./gradlew :engine-eval:installDist
CP='engine-eval/build/install/engine-eval/lib/*'; M=dev.vibeboard.engine.swipe.SwipeEvalKt
java -cp "$CP" $M hwsfit out=pop.txt                                   # population fit on the "fit" users of How-We-Swipe
java -cp "$CP" $M hws split=test params=pop.txt lms=uni,asset alphas=0.5 glide=0.1 threads=30 > hws.res
java -cp "$CP" $M sim split=test words=20000 params=pop.txt lms=uni,asset alphas=0.5 glide=0.1 noise=1.0 threads=30 > sim.res
java -cp "$CP" $M hwsadapt params=pop.txt ks=5,10,20,40,80 threads=30 > adapt.res
java -cp "$CP" $M speed params=pop.txt beams=200,400,600 userwords=5000          # one thread
java -cp "$CP" $M merge sim.res                                        # table
```

Keys: `lexicon=TSV` (default `~/data/phone/lexicon.tsv`), `data=DIR` (simulation text), `hws=DIR` (unzipped swipe logs), `asset=PATH` (n-gram asset,
default the app's `ngram-en.bin`), `lms=uni,asset,real` (the real model needs `-Dvb.llm.lib=... -Dvb.llm.model=...` as in the tap decoder),
`alphas`, `beams`, `glide=lambda,...` (baseline), `noise`, `set.NAME=VALUE` for any parameter of `SwipeParams`.

PLACEHOLDER-BODY
