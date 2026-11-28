#!/bin/bash
# SPDX-License-Identifier: GPL-3.0-only
# Builds the data of the evaluation tools on the dev VM (never committed; sources and licenses: docs/engine-decoder.md sections 2 and 11.1). Usage: eval-data.sh REPO
# Result: ~/data/decoder (lexicon.tsv of subtitle word counts, train/dev/test.txt, pairs.txt), ~/data/casual (casual held-out text from GoEmotions, evaluation only),
# ~/data/phone-{sim,casual}-{old,new} (the lexicon the phone builds from its bundled dictionary, before and after the rules of section 14, with the same texts).
set -e
REPO=${1:?path of the repository checkout}; R=$HOME/data/raw; D=$HOME/data/decoder; C=$HOME/data/casual
mkdir -p $R/oasst $R/hh $R/goemo $D $C; cd $R
c() { [ -s "$2" ] || curl -sSL --fail -m 600 -o "$2" "$1"; }
c https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_full.txt en_full.txt
c https://norvig.com/ngrams/count_1w.txt count_1w.txt
c https://huggingface.co/datasets/OpenAssistant/oasst1/resolve/main/2023-04-12_oasst_all.trees.jsonl.gz oasst/oasst_all.trees.jsonl.gz
c https://huggingface.co/datasets/Anthropic/hh-rlhf/resolve/main/helpful-base/train.jsonl.gz hh/helpful-base-train.jsonl.gz
for i in 1 2 3; do c https://storage.googleapis.com/gresearch/goemotions/data/full_dataset/goemotions_$i.csv goemo/goemotions_$i.csv; done
c "https://en.wikipedia.org/wiki/Wikipedia:Lists_of_common_misspellings/For_machines?action=raw" misspellings.txt
python3 $REPO/engine-eval/tools/build_lexicon.py $R $D/lexicon.tsv
python3 $REPO/engine-eval/tools/clean_corpus.py $R $D oasst,hh | tee $D/SOURCES.txt
python3 $REPO/engine-eval/tools/clean_corpus.py $R $C/goemo goemo | tee $C/SOURCES.txt
cp $D/lexicon.tsv $C/lexicon.tsv; ln -sf $D/train.txt $C/train.txt
cat $C/goemo/dev.txt $C/goemo/test.txt > $C/test.txt; cp $C/test.txt $C/dev.txt
grep -- '->' $R/misspellings.txt | sed 's/^[*# ]*//' > $D/pairs.txt
# the phone's lexicon: dump of the bundled dictionary, then `EvalMain phonelex` with the old and the new rules
python3 -I $REPO/engine-eval/tools/dict_dump.py $REPO/app/src/main/assets/dicts/main_en-US.dict > $HOME/data/dict_en_us.tsv
CP="$REPO/engine-eval/build/install/engine-eval/lib/*"
for r in old new; do
  java -cp "$CP" dev.vibeboard.engine.decode.EvalMainKt phonelex dict=$HOME/data/dict_en_us.tsv out=$HOME/data/phone-sim-$r rules=$r
  for k in sim casual; do
    S=$D; [ $k = casual ] && S=$C; P=$HOME/data/phone-$k-$r; mkdir -p $P
    for f in train.txt dev.txt test.txt; do ln -sf $(readlink -f $S/$f) $P/$f; done
  done
  cp $HOME/data/phone-sim-$r/lexicon.tsv $HOME/data/phone-casual-$r/lexicon.tsv
done
