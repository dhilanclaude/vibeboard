#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-only
# Reproduces the swipe failure table and the ranking fit of docs/engine-swipe.md, section 10, on the public How-We-Swipe traces (data never committed).
# Usage: engine-eval/tools/swipe-replay.sh REPO OUT [MODEL.gguf HOST_LIB.so] [HWT_TYPING_LOG_DIR]
#   REPO: the repository checkout, after ./gradlew :engine-eval:installDist; OUT: a new directory for the dumps and tables.
#   Data as in section 2: ~/data/hws/swipelogs/swipelogs (the unzipped logs), ~/data/hws/metadata.tsv, ~/data/phone/lexicon.tsv.
#   MODEL + HOST_LIB (the host build of the model library, as in engine-decoder.md): the dumps also carry the model's scores (one JVM per
#   shard with one model thread each). HWT_TYPING_LOG_DIR: How We Type's Typing_log directory, for the tap timing of the false-start estimate.
set -e
REPO=${1:?repository}; OUT=${2:?output directory}; MODEL=${3:-}; LIB=${4:-}; HWT=${5:-}
CP="$REPO/engine-eval/build/install/engine-eval/lib/*"; M=dev.vibeboard.engine.swipe.SwipeEvalKt
K="set.beam=400 asset=$REPO/app/src/main/assets/ngram-en.bin"
N=$(nproc); mkdir -p "$OUT"
# the decoder before section 10: the population's maximum-likelihood values, alpha 0.5, no speed term, no stray points, no second pass
cat > "$OUT/before.txt" <<'P'
muX=0.02
muY=0.13
sbX=0.12
sbY=0.16
sX=0.32
sY=0.29
sStart=0.34
endShift=0.28
sAlong=0.46
sPerp=0.33
trans=0.18,0.76,0.03,0.03
alpha=0.5
speedExp=0.0
tailEps=0.0
retryBeam=0
P
dump() {   # dump NAME [keys]: hwsclass of the test and dev users (and the model's scores when given)
  local name=$1; shift; mkdir -p "$OUT/$name"
  for s in test dev; do
    if [ -n "$MODEL" ]; then
      for i in $(seq 0 $((N - 1))); do
        java -Xmx3g -Dvb.llm.lib="$LIB" -Dvb.llm.model="$MODEL" -Dvb.llm.threads=1 -cp "$CP" $M hwsclass split=$s shard=$i/$N $K out="$OUT/$name/$s-$i.tsv" "$@" > "$OUT/$name/log-$s-$i.txt" 2>&1 &
      done
      wait; cat "$OUT/$name/$s"-*.tsv > "$OUT/$name/$s.tsv"; rm -f "$OUT/$name/$s"-*.tsv
    else
      java -Xmx40g -cp "$CP" $M hwsclass split=$s model=0 threads=$N $K out="$OUT/$name/$s.tsv" "$@" > "$OUT/$name/log-$s.txt" 2>&1
    fi
  done
}
dump before params="$OUT/before.txt"
dump after
# the failure table of the decoder before (held-out test users), then both systems side by side with paired differences (95% intervals over users)
java -Xmx20g -cp "$CP" $M classtab dir="$OUT/before" splits=test alpha=0.5 > "$OUT/table-before.txt"
java -Xmx20g -cp "$CP" $M classtab dir="$OUT/after" splits=test alpha=0.75 > "$OUT/table-after.txt"
java -Xmx20g -cp "$CP" $M classtab root="$OUT" compare=before,after splits=dev,test alpha=0.5 alpha2=0.75 > "$OUT/compare.txt"
[ -n "$MODEL" ] && java -Xmx20g -cp "$CP" $M classtab root="$OUT" compare=before,after csys=ngram+model splits=test alpha=0.5 alpha2=0.75 \
  wn=0.4 wm=1.0 wn2=0.3 wm2=1.2 > "$OUT/compare-model.txt"
# the ranking fit itself (fit users; about 5 minutes on 30 threads), starting from the parameters before
java -Xmx40g -cp "$CP" $M shapefit params="$OUT/before.txt" threads=$N $K out="$OUT/shapefit-params.txt" > "$OUT/shapefit.txt"
# taps against the gesture-start rule
java -Xmx20g -cp "$CP" $M tapreplay $K ${HWT:+hwt=$HWT} > "$OUT/tapreplay.txt"
echo "tables in $OUT: table-before.txt, table-after.txt, compare*.txt, shapefit.txt, tapreplay.txt"
