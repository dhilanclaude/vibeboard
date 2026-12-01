# emoji-words

Builds `app/src/main/assets/emoji-words-en.txt`, the words of "Emoji for what you type" (`dev.vibeboard.strip.EmojiWords`): a word or phrase, a tab, the one emoji
shown for it.

1. Download the files of `sources.txt` (pinned revisions) into a folder, under the names given there. `build.py` checks their sums.
2. `python3 tools/emoji-words/build.py FOLDER` writes the asset; `--explain WORD ...` shows how the emoji of a word was chosen instead.

The emoji of a word is the one with the most points: its name in CLDR, its gemoji name and alias, its emojilib name, then the keywords of the three lists (two lists that
agree on a word that few emoji share count more). Only emoji of the keyboard's own panel are used, without skin tones. `preferred-en.txt` decides by hand where several
emoji are as good or where people mean another one, and names the words that get none (function words, words that mostly mean something else).
Sources and licenses: NOTICE, item 9.
