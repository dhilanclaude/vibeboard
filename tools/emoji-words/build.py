#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""
Builds app/src/main/assets/emoji-words-en.txt, the words of "Emoji for what you type" (dev.vibeboard.strip.EmojiWords): one line per word or phrase, a tab and
the one emoji shown for it. Sorted by the UTF-8 bytes of the word.

  build.py SOURCES_DIR [--explain WORD ...]

SOURCES_DIR holds the files of sources.txt (downloaded by hand; the sums are checked). preferred-en.txt (next to this file) says which emoji a word with several
good ones gets, and which words get none.
"""
import hashlib, json, os, re, sys, unicodedata
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
OUT = os.path.join(ROOT, 'app/src/main/assets/emoji-words-en.txt')
VS, ZWJ = chr(0xfe0f), chr(0x200d)
MAX_WORDS = 5
MAX_CHARS = 36
MIN_SCORE = 45


def bare(e): return e.replace(VS, '')


def norm(s):
    s = unicodedata.normalize('NFC', s).lower().replace('’', "'").replace('_', ' ').replace('-', ' ')
    s = re.sub(r'[“”"().,:!?]', ' ', s)
    return re.sub(r'\s+', ' ', s).strip()


def usable(w):
    ws = w.split(' ')
    return (0 < len(ws) <= MAX_WORDS and len(w) <= MAX_CHARS and all(re.fullmatch(r"[^\W\d_]+(?:'[^\W\d_]+)*", x) for x in ws)
            and (len(ws) > 1 or len(w) >= 2) and all(ord(c) < 0x250 for c in w))


def check_sources(d):
    for line in open(os.path.join(HERE, 'sources.txt'), encoding='utf-8'):
        line = line.strip()
        if not line or line.startswith('#'): continue
        name, sha, _url = line.split()
        got = hashlib.sha256(open(os.path.join(d, name), 'rb').read()).hexdigest()
        if got != sha: sys.exit(f'{name}: sha256 {got}, expected {sha}')


def keyboard_emojis():
    """the emoji of the keyboard's own panel, in its order and with its spelling (variation selectors), without skin tones"""
    r = {}
    for cat in 'SMILEYS_AND_EMOTION PEOPLE_AND_BODY ANIMALS_AND_NATURE FOOD_AND_DRINK TRAVEL_AND_PLACES ACTIVITIES OBJECTS SYMBOLS FLAGS'.split():
        for line in open(os.path.join(ROOT, 'app/src/main/assets/emoji', cat + '.txt'), encoding='utf-8'):
            e = line.split(' ')[0].strip()
            if e: r.setdefault(bare(e), e)
    return r


def read_preferred():
    words, popular = {}, []
    for line in open(os.path.join(HERE, 'preferred-en.txt'), encoding='utf-8'):
        line = line.rstrip('\n')
        if not line.strip() or line.startswith('#'): continue
        e, rest = line.split(' ', 1)
        if e == 'popular': popular += rest.split()
        else:
            for w in rest.split(','):
                w = norm(w)
                if w in words: sys.exit(f'preferred-en.txt: "{w}" twice')
                words[w] = e
    return words, popular


def build(d):
    emojis = keyboard_emojis()
    order = {e: i for i, e in enumerate(emojis)}
    preferred, popular = read_preferred()
    pop = {bare(e): i for i, e in enumerate(popular)}
    score = {}   # word -> emoji -> {reason: points}

    def add(word, e, points, why):
        e = bare(e); word = norm(word)
        if e not in emojis or not usable(word): return
        r = score.setdefault(word, {}).setdefault(e, {})
        r[why] = max(r.get(why, 0), points)

    names = {}
    for f in ('cldr_en.xml', 'cldr_en_derived.xml'):
        for a in ET.parse(os.path.join(d, f)).getroot().iter('annotation'):
            e, text = a.get('cp'), a.text or ''
            if a.get('type') == 'tts':
                t = text[6:] if text.startswith('flag: ') else text
                names[bare(e)] = norm(t)
                add(t, e, 100, 'name')
            else:
                for k in text.split('|'): add(k, e, 20, 'keyword')
    for g in json.load(open(os.path.join(d, 'gemoji.json'), encoding='utf-8')):
        flag = g['category'] == 'Flags'
        if not flag: add(g['description'], g['emoji'], 60, 'name2')
        for a in g['aliases']:
            if not (flag and len(a) <= 3): add(a, g['emoji'], 70, 'alias')
        for t in g['tags']: add(t, g['emoji'], 30, 'tag')
    for e, ks in json.load(open(os.path.join(d, 'emojilib.json'), encoding='utf-8')).items():
        for i, k in enumerate(ks):
            if bare(e) in emojis and ord(bare(e)[0]) in range(0x1f1e6, 0x1f200) and len(k) <= 3: continue
            add(k, e, 50 if i == 0 else max(12, 26 - 2 * i), 'lib')
    # the last word of a short name is what the thing is ("red heart", "dog face"): a little
    for e, n in names.items():
        ws = n.split(' ')
        if 2 <= len(ws) <= 3:
            for w in ws: add(w, e, 10, 'part')

    def total(word, e):
        t = sum(score[word][e].values())
        if e in pop: t += 12 - 8 * pop[e] / max(1, len(pop))
        if len(score[word][e].keys() & {'keyword', 'tag', 'lib'}) >= 2:
            t += 30 / len(score[word])                         # two lists agree: a word that only a few emoji share says more
        n = names.get(e, '')
        if ZWJ in e: t -= 15                              # a sequence (a gender, a family, a job): the plain emoji first
        if n.startswith(('man ', 'woman ', 'men ', 'women ')): t -= 10
        return t

    out = {}
    for w in sorted(score):
        best = max(score[w], key=lambda e: (total(w, e), -order[e]))
        # a word that only single keyword lists know for many emoji says little
        if total(w, best) >= MIN_SCORE: out[w] = best
    for w, e in preferred.items():
        if e == 'none': out.pop(w, None)
        else:
            if bare(e) not in emojis: sys.exit(f'preferred-en.txt: {e} is not in the panel')
            if not usable(w): sys.exit(f'preferred-en.txt: "{w}" cannot be typed as a word')
            out[w] = bare(e)
    return {w: emojis[e] for w, e in out.items()}, score, total


def main():
    d = sys.argv[1]
    check_sources(d)
    out, score, total = build(d)
    if '--explain' in sys.argv:
        for w in sys.argv[sys.argv.index('--explain') + 1:]:
            w = norm(w)
            top = sorted(score.get(w, {}), key=lambda e: -total(w, e))[:5]
            print(w, out.get(w), [(e, round(total(w, e)), score[w][e]) for e in top])
        return
    with open(OUT, 'w', encoding='utf-8', newline='\n') as f:
        for w in sorted(out, key=lambda x: x.encode('utf-8')): f.write(f'{w}\t{out[w]}\n')
    print(len(out), 'words,', len(set(out.values())), 'emoji,', os.path.getsize(OUT), 'bytes')


main()
