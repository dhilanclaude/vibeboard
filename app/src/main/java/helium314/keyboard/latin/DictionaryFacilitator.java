/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import helium314.keyboard.keyboard.Keyboard;
import helium314.keyboard.latin.common.ComposedData;
import helium314.keyboard.latin.dictionary.Dictionary;
import helium314.keyboard.latin.dictionary.DictionaryStats;
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion;
import helium314.keyboard.latin.suggestions.SuggestionResults;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Interface that facilitates interaction with different kinds of dictionaries. Provides APIs to
 * instantiate and select the correct dictionaries (based on language and settings), update entries
 * and fetch suggestions. Currently AndroidSpellCheckerService and LatinIME both use
 * DictionaryFacilitator as a client for interacting with dictionaries.
 */
public interface DictionaryFacilitator {

    String[] ALL_DICTIONARY_TYPES = new String[] {
            Dictionary.TYPE_MAIN,
            Dictionary.TYPE_CONTACTS,
            Dictionary.TYPE_APPS,
            Dictionary.TYPE_USER_HISTORY,
            Dictionary.TYPE_USER};

    String[] DYNAMIC_DICTIONARY_TYPES = new String[] {
            Dictionary.TYPE_CONTACTS,
            Dictionary.TYPE_APPS,
            Dictionary.TYPE_USER_HISTORY,
            Dictionary.TYPE_USER};

    /**
     * Returns whether this facilitator is exactly for this locale.
     *
     * @param locale the locale to test against
     */
    boolean isForLocale(final Locale locale);

    interface DictionaryInitializationListener {
        void onUpdateMainDictionaryAvailability(boolean isMainDictionaryAvailable);
    }

    /**
     * Called every time {@link LatinIME} starts on a new text field.
     * <p>
     * WARNING: The service methods that call start/finish are very spammy.
     */
    void onStartInput();

    /**
     * Called every time the {@link LatinIME} finishes with the current text field.
     * May be followed by {@link #onStartInput} again in another text field,
     * or it may be done for a while.
     * <p>
     * WARNING: The service methods that call start/finish are very spammy.
     */
    void onFinishInput();

    /** whether a dictionary is set */
    boolean isActive();

    /** the locale provided in resetDictionaries */
    @NonNull Locale getMainLocale();

    /** the most "trusted" locale, differs from getMainLocale only if multilingual typing is used */
    @NonNull Locale getCurrentLocale();

    boolean usesSameSettings(
            @NonNull final List<Locale> locales,
            final boolean contacts,
            final boolean apps,
            final boolean personalization
    );

    /** switches to newLocale, gets secondary locales from current settings, and sets secondary dictionaries */
    void resetDictionaries(
            final Context context,
            final Locale newLocale,
            final boolean useContactsDict,
            final boolean useAppsDict,
            final boolean usePersonalizedDicts,
            final boolean forceReloadMainDictionary,
            final String dictNamePrefix,
            @Nullable final DictionaryInitializationListener listener);

    /** removes the word from all editable dictionaries, and adds it to a blacklist in case it's in a read-only dictionary */
    void removeWord(String word);

    void closeDictionaries();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    boolean hasAtLeastOneInitializedMainDictionary();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    boolean hasAtLeastOneUninitializedMainDictionary();

    /** main dictionaries are loaded asynchronously after resetDictionaries */
    void waitForLoadingMainDictionaries(final long timeout, final TimeUnit unit)
            throws InterruptedException;

    /** adds the word to user history dictionary, calls adjustConfindences, and might add it to personal dictionary if the setting is enabled */
    void addToUserHistory(final String suggestion, final boolean wasAutoCapitalized,
            @NonNull final NgramContext ngramContext, final long timeStampInSeconds,
            final boolean blockPotentiallyOffensive);

    /**
     * Like [addToUserHistory] for a word the user has just restored by rejecting an autocorrection: the word counts as valid at once instead of at its second use
     * (the history dictionary stores a word that no other dictionary has as "not a word" until it has been added a second time) and is not held back for the
     * unlearn period. The same gating as for every addition applies. The default is the plain addition.
     */
    default void learnRestoredWord(final String word, final boolean wasAutoCapitalized,
            @NonNull final NgramContext ngramContext, final long timeStampInSeconds,
            final boolean blockPotentiallyOffensive) {
        addToUserHistory(word, wasAutoCapitalized, ngramContext, timeStampInSeconds, blockPotentiallyOffensive);
    }

    /**
     * vibeboard: the user deleted [word], which [learnRestoredWord] had just learned (Backspace into it before anything else was typed): the history entry
     * the restore made is removed again. A word the history already had before the restore keeps its entry (the native dictionary cannot take one use back).
     */
    default void takeBackRestoredWord(final String word) { }

    /** adjust confidences for multilingual typing */
    void adjustConfidences(final String word, final boolean wasAutoCapitalized);

    /** a string with all used locales and their current confidences, null if multilingual typing is not used */
    @Nullable String localesAndConfidences();

    /** completely removes the word from user history (currently not if event is a backspace event) */
    void unlearnFromUserHistory(String word, @NonNull NgramContext ngramContext, long timeStampInSeconds, UnlearnEvent event);

    @NonNull SuggestionResults getSuggestionResults(ComposedData composedData,
            NgramContext ngramContext, @NonNull Keyboard keyboard,
            SettingsValuesForSuggestion settingsValuesForSuggestion, int sessionId,
            InputStyle inputStyle);

    boolean isValidSpellingWord(final String word);

    boolean isValidSuggestionWord(final String word);

    /** vibeboard: how frequent the word is in the dictionaries (-1 if it is in none), for choosing between corrections */
    default int getFrequency(final String word) { return isValidSpellingWord(word) ? 1 : -1; }

    /** vibeboard: whether [word] is a word of the main dictionary in exactly this spelling (the acronym-plural rule of the learned capitals) */
    default boolean isMainDictionaryWord(final String word) { return isValidSpellingWord(word); }

    /** vibeboard: whether the user removed [word] from the strip (it is blacklisted, in any case): the word decoder reads its own lexicon, so it asks */
    default boolean isBlockedWord(final String word) { return false; }

    /** vibeboard: receives the words of the user's own dictionaries (see [#forEachUserWord]) */
    interface UserWordSink { void word(String word, int frequency); }

    /**
     * vibeboard: stored frequency (1..255) of the word in the dictionaries that learn from the user or that the user filled (personal, history, contacts, apps),
     * -1 if it is in none of them, was removed (blacklisted), or is possibly offensive while [blockOffensive]. The typed form, the lower case form and the
     * capitalized form are tried. History entries show up only once the word has been used twice. Cheap (a lookup per dictionary): for the main thread.
     */
    default int getUserFrequency(final String word, final boolean blockOffensive) { return -1; }

    /**
     * vibeboard: every word the personal, history and contacts dictionaries (of the enabled languages, as HeliBoard has them open) show, with its stored
     * frequency; removed words and, while [blockOffensive], possibly offensive ones are left out. Reads the open dictionaries, read-only: a background
     * thread only. Does nothing for dictionaries that are off.
     */
    default void forEachUserWord(final boolean blockOffensive, final UserWordSink sink) {}

    /** vibeboard: the main dictionary marks the word as possibly offensive (it keeps such words with probability 0, see forEachUserWord); false if unknown */
    default boolean vbIsPossiblyOffensive(final String word) { return false; }

    void clearUserHistoryDictionary(final Context context);

    @NonNull List<DictionaryStats> getDictionaryStats(final Context context);

    enum UnlearnEvent { BACKSPACE, REJECTION, REVERT }
}
