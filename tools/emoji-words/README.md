# emoji-words

Builds `app/src/main/assets/emoji-words-en.txt`, the words of "Suggest emojis" (`dev.vibeboard.strip.EmojiWords`): a word or phrase, a tab, the one emoji
for it, a tab and its strength in tenths. And `app/src/main/assets/emoji-search-en.txt`, the built-in English emoji dictionary (`dev.vibeboard.strip.EmojiSearch`:
emoji search, ":" search, descriptions): `=EMOJI<TAB>NAME` lines, then each search term with its emoji and scores, best first.

1. Download the files of `sources.txt` (pinned revisions) into a folder, under the names given there. `build.py` checks their sums.
2. `python3 tools/emoji-words/build.py FOLDER` writes both assets; `--explain WORD ...` shows how the emoji of a word was chosen instead.

The emoji of a word is the one with the most points: its name in CLDR, its gemoji name and alias, its emojilib name, then the keywords of the three lists (two lists that
agree on a word that few emoji share count more). Only emoji of the keyboard's own panel are used, without skin tones. `preferred-en.txt` decides by hand where several
emoji are as good or where people mean another one, and names the words that get none (function words, words that mostly mean something else).

The strength says how much the word speaks for the emoji: how well it fits (by hand, name, alias, keyword; `weak` lines of `preferred-en.txt`: less), how much the emoji is used
(the `popular` lines), and how rare the word is in the keyboard's English dictionary ("time" is written for many reasons, "pizza" for one). One more is twice the weight; words
below 1 are left out. The scale is a judgment, not a fit (docs/engine-decoder.md, section 143).
Sources and licenses: NOTICE, item 9.
