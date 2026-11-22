# SPDX-License-Identifier: GPL-3.0-only
# For the end-to-end runs: "lower<TAB>Cased" per evaluation sentence (the lines of a test.txt made by clean_corpus.py, with the capitalisation of the source).
# usage: lmexp_cased.py RAWDIR TESTFILE OUTFILE SOURCES   (SOURCES: oasst,hh or goemo)
import sys, re, gzip, json, csv, glob, hashlib
RAW, TEST, OUT, SOURCES = sys.argv[1], sys.argv[2], sys.argv[3], set(sys.argv[4].split(','))
csv.field_size_limit(10**9)
URL = re.compile(r'https?://\S+|www\.\S+|\b\S+@\S+\.\S+'); FENCE = re.compile(r'```.*?(```|$)', re.S); MDLINK = re.compile(r'\[([^\]]*)\]\([^)]*\)')
SPLIT = re.compile(r'[.?!\n\r]+')
SEPS = str.maketrans({'-': ' ', '–': ' ', '—': ' ', '/': ' ', '_': ' ', '…': '.'})
KEEPNON = str.maketrans({'’': "'", '‘': "'", 'ʼ': "'", '`': "'", '“': ' ', '”': ' '})
CLEAN = re.compile(r"[^A-Za-z' ]"); WORD = re.compile(r"^[A-Za-z]+('[A-Za-z]+)?$")
want = set(l.rstrip('\n') for l in open(TEST)); res = {}
def feed(text):
    t = text.translate(KEEPNON); t = FENCE.sub('\n', t); t = MDLINK.sub(r'\1', t); t = URL.sub(' ', t); t = t.translate(SEPS)
    for s in SPLIT.split(t):
        if not s.strip() or re.search(r'[0-9]', s) or re.search(r'[^\x00-\x7f]', s): continue
        ws = [w.strip("'") for w in CLEAN.sub('', s).split()]; ws = [w for w in ws if w]
        if not 3 <= len(ws) <= 30 or not all(WORD.match(w) for w in ws): continue
        low = ' '.join(ws).lower()
        if low in want and low not in res: res[low] = ' '.join(ws)
if 'oasst' in SOURCES:
    def walk(m):
        if m.get('lang') == 'en' and m.get('text'): feed(m['text'])
        for r in m.get('replies', []) or []: walk(r)
    for fn in glob.glob(RAW + '/oasst/*.jsonl.gz'):
        with gzip.open(fn, 'rt', encoding='utf-8') as f:
            for line in f: walk(json.loads(line)['prompt'])
if 'hh' in SOURCES:
    for fn in sorted(glob.glob(RAW + '/hh/helpful-base*.jsonl.gz')):
        with gzip.open(fn, 'rt', encoding='utf-8') as f:
            for line in f:
                parts = re.split(r'\n\n(Human|Assistant): ', json.loads(line)['chosen'])
                for i in range(1, len(parts) - 1, 2):
                    if parts[i] == 'Human': feed(parts[i + 1])
if 'goemo' in SOURCES:
    for fn in sorted(glob.glob(RAW + '/goemo/goemotions_*.csv')):
        with open(fn, encoding='utf-8', newline='') as f:
            for row in csv.DictReader(f): feed(row['text'])
open(OUT, 'w').write(''.join(k + '\t' + v + '\n' for k, v in res.items()))
print('sentences of', TEST, len(want), 'with source capitalisation', len(res))
