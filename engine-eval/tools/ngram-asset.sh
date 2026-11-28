#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-only
# Builds app/src/main/assets/ngram-en.bin (the bundled background n-gram of the word decoder). Run from the repository root after
# `./gradlew :engine-eval:installDist`. Needs curl, Python 3 and a JDK (JAVA_HOME or java on PATH) and about 12 GB of memory (JAVA_OPTS to change).
# Downloads the two corpora into $NGRAM_DATA (default build/ngram-data, never committed), cleans them (clean_corpus.py: filters, split by source
# document), counts and writes the asset. Sources and licences: ngram-en.NOTICE.txt and docs/engine-decoder.md sections 11 and 11.1.
# Usage: engine-eval/tools/ngram-asset.sh [VOCAB=30000 [MINBI=2 [MINTRI=3]]]  (the vocabulary size, the least count of a pair and of a triple that is kept)
set -euo pipefail
D=${NGRAM_DATA:-build/ngram-data}; mkdir -p "$D/raw/oasst" "$D/raw/hh" "$D/clean"
HF=https://huggingface.co/datasets
# OpenAssistant oasst1 (Apache-2.0) and the helpful-base part of Anthropic hh-rlhf (MIT); harmless-base is not used
[ -f "$D/raw/oasst/trees.jsonl.gz" ] || curl -sfL "$HF/OpenAssistant/oasst1/resolve/main/2023-04-12_oasst_ready.trees.jsonl.gz" -o "$D/raw/oasst/trees.jsonl.gz"
for f in train test; do
  out="$D/raw/hh/helpful-base-$f.jsonl.gz"
  [ -f "$out" ] || curl -sfL "$HF/Anthropic/hh-rlhf/resolve/main/helpful-base/$f.jsonl.gz" -o "$out"
done
python3 -I "$(dirname "$0")/clean_corpus.py" "$D/raw" "$D/clean" oasst,hh      # train / dev / test sentence files, split by source document
JAVA=${JAVA_HOME:+$JAVA_HOME/bin/}java
"$JAVA" ${JAVA_OPTS:--Xmx12g} -cp "engine-eval/build/install/engine-eval/lib/*" dev.vibeboard.engine.decode.EvalMainKt buildasset \
  corpus="$D/clean/train.txt" out=app/src/main/assets/ngram-en.bin order=3 vocab=${1:-30000} minbi=${2:-2} mintri=${3:-3}
