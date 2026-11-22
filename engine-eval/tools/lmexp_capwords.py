# SPDX-License-Identifier: GPL-3.0-only
# Words that a dictionary would list with a capital: lower-case words that appear capitalised in the middle of a sentence at least MIN times
# (and at least half of their mid-sentence uses) in the TRAINING documents (split 0) of oasst / hh / goemo (never the evaluation documents).
# usage: lmexp_capwords.py RAWDIR OUTFILE [MIN]
import sys, re, gzip, json, csv, hashlib, glob, collections
RAW, OUT = sys.argv[1], sys.argv[2]; MIN = int(sys.argv[3]) if len(sys.argv) > 3 else 3
SALT = "decdata-v1|"; csv.field_size_limit(10**9)
def split_of(doc):
    h = int.from_bytes(hashlib.sha256((SALT + doc).encode()).digest()[:8], 'big') % 1000
    return 0 if h < 900 else (1 if h < 950 else 2)
WORD = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*")
cap = collections.Counter(); tot = collections.Counter()
def feed(t):
    t = t.replace('’', "'")
    for m in WORD.finditer(t):
        w = m.group(0)
        if w.isupper() and len(w) > 1: continue
        j = m.start() - 1
        while j >= 0 and t[j] in ' "\'(“”': j -= 1
        if j < 0 or t[j] in '.!?\n': continue
        lw = w.lower(); tot[lw] += 1
        if w[0].isupper(): cap[lw] += 1
def oasst():
    def walk(m, tid):
        if m.get('lang') == 'en' and not m.get('deleted') and m.get('text') and split_of('oasst:' + tid) == 0: feed(m['text'])
        for r in m.get('replies', []) or []: walk(r, tid)
    for fn in glob.glob(RAW + '/oasst/*.jsonl.gz'):
        with gzip.open(fn, 'rt', encoding='utf-8') as f:
            for line in f:
                o = json.loads(line); walk(o['prompt'], o['message_tree_id'])
def hh():
    for fn in sorted(glob.glob(RAW + '/hh/helpful-base*.jsonl.gz')):
        with gzip.open(fn, 'rt', encoding='utf-8') as f:
            for line in f:
                parts = re.split(r'\n\n(Human|Assistant): ', json.loads(line)['chosen'])
                hum = [parts[i + 1] for i in range(1, len(parts) - 1, 2) if parts[i] == 'Human']
                if hum and split_of('hh:' + hashlib.sha1(hum[0].encode()).hexdigest()) == 0:
                    for t in hum: feed(t)
def goemo():
    seen = set()
    for fn in sorted(glob.glob(RAW + '/goemo/goemotions_*.csv')):
        with open(fn, encoding='utf-8', newline='') as f:
            for row in csv.DictReader(f):
                if row['id'] in seen: continue
                seen.add(row['id'])
                if split_of('goemo:' + row['id']) == 0: feed(row['text'])
oasst(); hh(); goemo()
ws = sorted(w for w in cap if cap[w] >= MIN and len(w) >= 2 and cap[w] >= 0.5 * tot[w])
open(OUT, 'w').write('\n'.join(ws) + '\n')
print('words with a capital form (>= %d mid-sentence capitalised uses): %d; of all mid-sentence capitalised tokens they cover %.1f%%' % (MIN, len(ws), 100.0 * sum(cap[w] for w in ws) / sum(cap.values())))
