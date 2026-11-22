# SPDX-License-Identifier: GPL-3.0-only
# Cleans dialogue and message corpora into one sentence per line (lower case, a-z and apostrophes), split by source document 90/5/5.
# usage: clean_corpus.py RAWDIR OUTDIR SOURCES   (SOURCES: comma list of oasst, hh, sgd, multiwoz, goemo)
# RAWDIR/oasst/*.jsonl.gz  RAWDIR/hh/*.jsonl.gz  RAWDIR/sgd/**/dialogues_*.json  RAWDIR/multiwoz/**/MultiWOZ_2.2/**/dialogues_*.json  RAWDIR/goemo/*.csv
# What is taken: oasst1 English messages that are not deleted, not synthetic, not rejected in review (review_result false), with no crowd label
# spam / toxicity / hate_speech / violence / sexual_content / not_appropriate >= 0.5 and no detoxify score >= 0.5; hh-rlhf helpful-base only, human
# turns of the chosen transcript (harmless-base, the red-team data, is never used); Schema-Guided Dialogue and MultiWOZ 2.2 user turns.
# goemo (GoEmotions, Reddit comments) is for held-out EVALUATION text only: it must never be part of a shipped asset.
import sys, os, re, gzip, json, csv, hashlib, glob
RAW, OUT, SOURCES = sys.argv[1], sys.argv[2], set(sys.argv[3].split(','))
SALT = "decdata-v1|"
csv.field_size_limit(10**9)
URL = re.compile(r'https?://\S+|www\.\S+|\b\S+@\S+\.\S+')
FENCE = re.compile(r'```.*?(```|$)', re.S)
MDLINK = re.compile(r'\[([^\]]*)\]\([^)]*\)')
SPLIT = re.compile(r'[.?!\n\r]+')
SEPS = str.maketrans({'-': ' ', '–': ' ', '—': ' ', '/': ' ', '_': ' ', '…': '.'})
KEEPNON = str.maketrans({'’': "'", '‘': "'", 'ʼ': "'", '`': "'", '“': ' ', '”': ' '})
CLEAN = re.compile(r"[^a-z' ]")
WORD = re.compile(r"^[a-z]+('[a-z]+)?$")
BAD_LABELS = ('spam', 'toxicity', 'hate_speech', 'violence', 'sexual_content', 'not_appropriate')
BAD_DETOXIFY = ('toxicity', 'severe_toxicity', 'obscene', 'identity_attack', 'insult', 'threat', 'sexual_explicit')
THRESHOLD = 0.5
def sentences(text):
    t = text.lower().translate(KEEPNON)
    t = FENCE.sub('\n', t); t = MDLINK.sub(r'\1', t); t = URL.sub(' ', t)
    t = t.translate(SEPS)
    for s in SPLIT.split(t):
        if not s.strip() or re.search(r'[0-9]', s) or re.search(r'[^\x00-\x7f]', s): continue
        ws = [w.strip("'") for w in CLEAN.sub('', s).split()]
        ws = [w for w in ws if w]
        if not 3 <= len(ws) <= 30 or not all(WORD.match(w) for w in ws): continue
        yield ' '.join(ws)
def split_of(doc):
    h = int.from_bytes(hashlib.sha256((SALT + doc).encode()).digest()[:8], 'big') % 1000
    return 0 if h < 900 else (1 if h < 950 else 2)
def oasst_ok(m):
    if m.get('lang') != 'en' or m.get('deleted') or m.get('synthetic') or m.get('review_result') is False or not m.get('text'): return False
    if any((m.get('labels') or {}).get(k, {}).get('value', 0) >= THRESHOLD for k in BAD_LABELS): return False
    if any((m.get('detoxify') or {}).get(k, 0) >= THRESHOLD for k in BAD_DETOXIFY): return False
    return True
def docs():
    if 'oasst' in SOURCES:
        def walk(m, tid):
            if oasst_ok(m): yield 'oasst', 'oasst:' + tid, m['text']
            for r in m.get('replies', []) or []: yield from walk(r, tid)
        for fn in glob.glob(RAW + '/oasst/*.jsonl.gz'):
            with gzip.open(fn, 'rt', encoding='utf-8') as f:
                for line in f:
                    o = json.loads(line); yield from walk(o['prompt'], o['message_tree_id'])
    if 'hh' in SOURCES:
        for fn in sorted(glob.glob(RAW + '/hh/helpful-base*.jsonl.gz')):
            with gzip.open(fn, 'rt', encoding='utf-8') as f:
                for line in f:
                    parts = re.split(r'\n\n(Human|Assistant): ', json.loads(line)['chosen'])
                    hum = [parts[i + 1] for i in range(1, len(parts) - 1, 2) if parts[i] == 'Human']
                    if hum:
                        did = 'hh:' + hashlib.sha1(hum[0].encode()).hexdigest()
                        for t in hum: yield 'hh', did, t
    for name, pattern in (('sgd', '/sgd/**/dialogues_*.json'), ('multiwoz', '/multiwoz/**/MultiWOZ_2.2/**/dialogues_*.json')):
        if name in SOURCES:
            for fn in sorted(glob.glob(RAW + pattern, recursive=True)):
                for d in json.load(open(fn, encoding='utf-8')):
                    for t in d['turns']:
                        if t.get('speaker') == 'USER': yield name, name + ':' + d['dialogue_id'], t['utterance']
    if 'goemo' in SOURCES:
        seen = set()
        for fn in sorted(glob.glob(RAW + '/goemo/goemotions_*.csv')):
            with open(fn, encoding='utf-8', newline='') as f:
                for row in csv.DictReader(f):
                    if row['id'] in seen: continue
                    seen.add(row['id']); yield 'goemo', 'goemo:' + row['id'], row['text']
os.makedirs(OUT, exist_ok=True)
outs = [open(f'{OUT}/{n}.txt', 'w') for n in ('train', 'dev', 'test')]
seen = set(); stat = {}
for src, did, text in docs():
    k = split_of(did)
    for s in sentences(text):
        st = stat.setdefault((src, k), [0, 0]); 
        if s in seen: continue
        seen.add(s); outs[k].write(s + '\n'); st[0] += 1; st[1] += len(s.split())
for o in outs: o.close()
for key in sorted(stat): print(key, 'sentences=%d tokens=%d' % tuple(stat[key]))
