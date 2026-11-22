# SPDX-License-Identifier: GPL-3.0-only
# Builds the evaluation lexicon (word<TAB>count, most frequent first, 100,000 words) from public word lists, on the dev VM only.
# usage: build_lexicon.py RAWDIR OUTFILE
#   RAWDIR/en_full.txt   FrequencyWords en_full (OpenSubtitles 2018; code MIT, content CC-BY-SA-4.0): "word count" per line; counts are used
#   RAWDIR/count_1w.txt  Norvig count_1w.txt: only used as a junk filter (a word must be in it); none of its counts are used
# Words: a-z with at most one inner apostrophe. The corpus splits contractions ("don't" -> "don", "'t"): the contractions are rebuilt from the
# clitic totals (estimates, shared among the usual hosts in proportion to the hosts' counts). Spellings of contractions without the apostrophe are dropped
# when the apostrophe form exists (the same table as app/.../shadow/LexiconBuilder.kt), as the keyboard's lexicon does.
# The word list is for evaluation only and is never committed; see docs/engine-decoder.md section 2 for the licence.
import sys, re
raw, out = sys.argv[1], sys.argv[2]
norvig = set(l.split('\t')[0] for l in open(raw + '/count_1w.txt', encoding='utf-8'))
cnt = {}
for l in open(raw + '/en_full.txt', encoding='utf-8'):
    p = l.split()
    if len(p) != 2: continue
    w = p[0].lower().replace('’', "'")
    cnt[w] = cnt.get(w, 0) + int(p[1])
HOSTS = {
    "'t": ["don", "didn", "doesn", "isn", "aren", "wasn", "weren", "couldn", "wouldn", "shouldn", "haven", "hasn", "hadn", "ain", "mustn", "needn"],
    "'s": ["it", "that", "he", "she", "what", "there", "here", "who", "where", "how", "let", "everyone", "someone", "nobody"],
    "'m": ["i"], "'re": ["you", "we", "they", "what", "who", "there"],
    "'ve": ["i", "you", "we", "they", "could", "would", "should", "might", "must", "who"],
    "'ll": ["i", "you", "it", "we", "they", "that", "he", "she", "there", "who", "what"],
    "'d": ["i", "you", "he", "she", "we", "they", "it", "that", "who"],
}
rebuilt = {}
for cl, hosts in HOSTS.items():
    total = cnt.get(cl, 0)
    if cl == "'t":   # the n't hosts keep their own count; can't / won't / shan't take the rest of the total
        used = 0
        for h in hosts:
            rebuilt[h + cl] = cnt.get(h, 0); used += cnt.get(h, 0)
        rest = max(total - used, 0)
        for h, s in (("can", 0.65), ("won", 0.3), ("shan", 0.05)): rebuilt[h + cl] = int(rest * s)
        continue
    wsum = sum(cnt.get(h, 0) for h in hosts) or 1
    for h in hosts: rebuilt[h + cl] = int(total * cnt.get(h, 0) / wsum)
TYPOS = "im dont thats whats isnt wasnt didnt doesnt couldnt wouldnt shouldnt youre theyre ive havent arent werent hasnt hadnt theyve youve weve youll theyll wouldve couldve shouldve cant wont".split()
shape = re.compile(r"^[a-z]+('[a-z]+)?$")
ent = {}
for w, c in cnt.items():
    if not shape.match(w) or len(w) > 24 or (len(w) == 1 and w not in "ai") or "'" in w: continue
    if w not in norvig and w not in ("a", "i"): continue
    ent[w] = c
for w, c in rebuilt.items():
    if c > 0: ent[w] = max(ent.get(w, 0), c)
for t in TYPOS:
    ent.pop(t, None)
top = sorted(ent.items(), key=lambda kv: (-kv[1], len(kv[0]), kv[0]))[:100000]
with open(out, 'w') as f:
    for w, c in top: f.write('%s\t%d\n' % (w, c))
print('lexicon words', len(top), 'least frequent count', top[-1][1])
