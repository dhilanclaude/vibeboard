// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Common English abbreviations after which a period and a space do NOT start a new sentence for auto-capitalization ("Main St. is", "Mr. Smith", "vs. the", "J. K. Rowling").
 * Used by {@link CapsModeUtils} for English locales only; every other language keeps the generic rule.
 *
 * The list is written by hand from plain knowledge of English usage (no outside list or data was copied), in four groups: titles and ranks, street and address words, months and
 * weekdays, and general abbreviations. Entries are lower case; the lookup ignores case. A word that is also an ordinary word that can end a sentence is left out on purpose, so the
 * keyboard keeps its capital there: "no" ("I said no. Then"), "sat", "sun", "wed", "rep", "min", "max", "in", "may", "sec" ("wait a sec."), "fig" (the fruit), "ref".
 * A single capital letter is an initial ("J. K. Rowling", "Harry S. Truman") except "I", which ends sentences ("so do I. Then").
 *
 * Known limits (a period after one of these words really can end a sentence, and the two cases cannot be told apart from the text before the cursor): "etc." at the end of a
 * sentence, a sentence that ends with a street type ("meet me on Main St.") or a month ("it was in Mar."). The default is to NOT force the capital after them: the person then
 * taps Shift once for the next word, which costs less than deleting a capital that the keyboard forced in the middle of a sentence ("etc. and so on", "St. Louis").
 */
public final class AbbreviationsEn {
    private AbbreviationsEn() {}

    private static final String[] WORDS = {
        // titles, ranks, honorifics
        "mr", "mrs", "ms", "mx", "dr", "prof", "sr", "jr", "st", "mt", "rev", "hon", "gen", "col", "capt", "lt", "sgt", "cpl", "maj", "cmdr", "adm", "gov", "sen", "pres", "supt", "messrs", "fr",
        // streets and addresses ("st" is above)
        "ave", "blvd", "rd", "ln", "ct", "hwy", "pkwy", "sq", "apt", "ste", "bldg", "pl", "cir",
        // months and weekdays that are not ordinary words
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec", "mon", "tue", "tues", "thu", "thur", "thurs", "fri",
        // general
        "etc", "vs", "cf", "ca", "approx", "esp", "al", "viz", "ibid", "est", "misc", "incl", "excl", "dept", "div", "assn", "assoc", "univ", "govt", "corp", "inc", "ltd", "co", "bros", "mfg",
        "ext", "tel", "vol", "vols", "pp", "p", "ch", "ft", "oz", "lb", "lbs",
    };
    private static final Set<String> SET = new HashSet<>(Arrays.asList(WORDS));

    /** the entries, for tests (lower case) */
    public static Set<String> entries() { return SET; }

    /**
     * Whether the letters of [cs] from [start] to [end] (exclusive) are such an abbreviation: a word of the list, case ignored, or a single capital letter other than "I".
     * The caller has checked that nothing but a period follows the word and that the locale is English.
     */
    public static boolean isAbbreviation(final CharSequence cs, final int start, final int end) {
        final int n = end - start;
        if (n <= 0 || n > 6) return false;
        if (n == 1) {
            final char c = cs.charAt(start);
            if (Character.isUpperCase(c)) return c != 'I';
        }
        return SET.contains(cs.subSequence(start, end).toString().toLowerCase(Locale.ROOT));
    }
}
