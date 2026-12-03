"""bigvocab-list.py (engine-eval/tools/bigvocab-list.py in the repository): makes the word list of assets/bigvocab-en.bin, the second vocabulary of the run-together rule.
usage: bigvocab-list.py LEXICON_TSV TITLES_OR_COUNTS... OUT
  LEXICON_TSV : word TAB count, most frequent first (the evaluation lexicon, docs section 2); its COMMON words (unigram log probability >= -12.5, about the 20,000 most frequent) are the halves a
                joined string may be made of;
  inputs      : text files with one word per line (lower-case a-z and apostrophe) or "word TAB count" lines (counts: kept at 3 or more);
  OUT         : the words (3 to 24 letters) that are a joined pair of two common words (2 letters or more each): the only strings the rule can ever ask the vocabulary about.
The inputs of the shipped asset are named in assets/bigvocab-en.NOTICE.txt. Then: EvalMain bloom in=OUT out=app/src/main/assets/bigvocab-en.bin."""
import math, sys

lex, out = sys.argv[1], sys.argv[-1]
rows = []; total = 0.0
for i, line in enumerate(open(lex)):
    if i >= 150000:
        break
    w, c = line.split("\t")[:2]; c = float(c); rows.append((w, c)); total += c
common = {w for w, c in rows if math.log(0.98 * c / total) >= -12.5 and w.isalpha()}
def joined(w):
    return any(w[:k] in common and w[k:] in common for k in range(2, len(w) - 1))
keep = set()
for path in sys.argv[2:-1]:
    for line in open(path):
        f = line.rstrip("\n").split("\t")
        w = f[0].strip().lower()
        if len(f) > 1 and float(f[1]) < 3:
            continue
        if 3 <= len(w) <= 24 and all(ch.isalpha() and ch < "\u0080" or ch == "'" for ch in w) and joined(w):
            keep.add(w)
open(out, "w").write("\n".join(sorted(keep)) + "\n")
print(len(keep), "words")
