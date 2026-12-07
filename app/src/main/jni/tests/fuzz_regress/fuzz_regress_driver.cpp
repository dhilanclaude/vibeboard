/*
 * Regression driver for damaged dictionary files (see run_fuzz_regress.sh).
 *
 * Every argument is a path. A file is opened as a version 2 dictionary (whole file, first half,
 * and one byte short), a directory as a version 4 dictionary (read-only, then updatable). Each
 * successfully opened dictionary goes through the read calls the keyboard makes (iteration of all
 * words, word ids, probabilities, word properties with n-grams and shortcuts, reverse lookups into
 * 48 code point stack buffers, child nodes), the updatable one also through the write calls. A
 * dictionary that is refused at open is fine; what must not happen is a crash, a sanitizer report
 * or a read or write outside of a buffer. The driver ends with a few direct checks of the small
 * fixes. Exit code 0 means all good.
 */
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include "defines.h"
#include "dictionary/header/header_policy.h"
#include "dictionary/header/header_read_write_utils.h"
#include "dictionary/interface/dictionary_structure_with_buffer_policy.h"
#include "dictionary/interface/ngram_listener.h"
#include "dictionary/property/historical_info.h"
#include "dictionary/property/ngram_context.h"
#include "dictionary/property/word_property.h"
#include "dictionary/structure/dictionary_structure_with_buffer_policy_factory.h"
#include "dictionary/utils/binary_dictionary_shortcut_iterator.h"
#include "suggest/core/dicnode/dic_node.h"
#include "suggest/core/dicnode/dic_node_utils.h"
#include "suggest/core/dicnode/dic_node_vector.h"
#include "suggest/core/layout/proximity_info_utils.h"
#include "utils/char_utils.h"
#include "utils/int_array_view.h"

using namespace latinime;

typedef DictionaryStructureWithBufferPolicy Policy;

static int gFailures = 0;

static void check(const bool condition, const char *const what) {
    if (!condition) {
        printf("CHECK FAILED: %s\n", what);
        ++gFailures;
    }
}

// What Dictionary::NgramListenerForPrediction::onVisitEntry does with a target word.
class PredictionLikeListener : public NgramListener {
 public:
    explicit PredictionLikeListener(const Policy *const policy) : mPolicy(policy) {}
    void onVisitEntry(const int ngramProbability, const int targetWordId) override {
        if (targetWordId == NOT_A_WORD_ID) {
            return;
        }
        int targetWordCodePoints[MAX_WORD_LENGTH];
        const int count = mPolicy->getCodePointsAndReturnCodePointCount(
                targetWordId, MAX_WORD_LENGTH, targetWordCodePoints);
        if (count > MAX_WORD_LENGTH) {
            printf("CHECK FAILED: code point count %d above the buffer\n", count);
            ++gFailures;
        }
        mVisited += count > 0 ? 1 : 0;
    }
    int mVisited = 0;

 private:
    const Policy *const mPolicy;
};

static void sweepChildNodes(const Policy *const policy) {
    DicNode root;
    DicNodeUtils::initAsRoot(policy, WordIdArrayView(), &root);
    std::vector<DicNode> level;
    level.push_back(root);
    for (int depth = 0; depth < 3; ++depth) {
        std::vector<DicNode> next;
        for (size_t i = 0; i < level.size() && i < 30; ++i) {
            DicNodeVector children;
            DicNodeUtils::getAllChildDicNodes(&level[i], policy, &children);
            for (size_t j = 0; j < static_cast<size_t>(children.getSizeAndLock()) && j < 30; ++j) {
                next.push_back(*children[static_cast<int>(j)]);
            }
        }
        level.swap(next);
    }
}

static void sweepWord(const Policy *const policy, const std::vector<int> &word) {
    const CodePointArrayView view(word.data(), word.size());
    const int wordId = policy->getWordId(view, false /* forceLowerCaseSearch */);
    policy->getWordId(view, true /* forceLowerCaseSearch */);
    policy->getProbabilityOfWord(WordIdArrayView(), wordId);
    policy->getWordAttributesInContext(WordIdArrayView(), wordId, nullptr /* multiBigramMap */);
    policy->getWordProperty(view);
    if (wordId == NOT_A_WORD_ID) {
        return;
    }
    const int prevWordIds[1] = {wordId};
    const WordIdArrayView prev(prevWordIds, 1);
    PredictionLikeListener listener(policy);
    policy->iterateNgramEntries(prev, &listener);
    policy->getProbabilityOfWord(prev, wordId);
    BinaryDictionaryShortcutIterator shortcuts = policy->getShortcutIterator(wordId);
    int shortcutTarget[MAX_WORD_LENGTH];
    for (int i = 0; i < 20 && shortcuts.hasNextShortcutTarget(); ++i) {
        int length = 0;
        bool isWhitelist = false;
        shortcuts.nextShortcutTarget(MAX_WORD_LENGTH, shortcutTarget, &length, &isWhitelist);
        check(length <= MAX_WORD_LENGTH, "shortcut target length");
    }
}

static std::vector<std::vector<int> > sweepRead(Policy *const policy) {
    const DictionaryHeaderStructurePolicy *const header = policy->getHeaderStructurePolicy();
    header->getFormatVersionNumber();
    header->getLocale();
    header->getMultiWordCostMultiplier();
    header->supportsBeginningOfSentence();
    policy->isCorrupted();
    policy->needsToRunGC(false);
    char property[64];
    policy->getProperty("UNIGRAM_COUNT", 13, property, sizeof(property));

    // Iterate the words like BinaryDictionary.getNextWord does, into a 48 int stack buffer.
    std::vector<std::vector<int> > words;
    int token = 0;
    for (int i = 0; i < 300; ++i) {
        int codePoints[MAX_WORD_LENGTH];
        int count = 0;
        token = policy->getNextWordAndNextToken(token, codePoints, &count);
        check(count >= 0 && count <= MAX_WORD_LENGTH, "getNextWord code point count");
        if (count > 0 && count <= MAX_WORD_LENGTH) {
            words.push_back(std::vector<int>(codePoints, codePoints + count));
        }
        if (token == 0) {
            break;
        }
    }
    for (size_t i = 0; i < words.size() && i < 100; ++i) {
        sweepWord(policy, words[i]);
    }
    // Reverse lookups of word ids that are not words. A word id of the version 2 format is a
    // position in the file, so every position is a possible id there; the version 403 ids are
    // indices of the terminal table, which the dictionary itself hands out (the version 402 ids
    // are positions too, but that format is only read, from old files).
    const int formatVersion = header->getFormatVersionNumber();
    const int idCount = formatVersion == 202 ? 1500 : (formatVersion == 403 ? 16 : 0);
    for (int wordId = -1; wordId < idCount; ++wordId) {
        int codePoints[MAX_WORD_LENGTH];
        const int count = policy->getCodePointsAndReturnCodePointCount(
                wordId, MAX_WORD_LENGTH, codePoints);
        check(count >= 0 && count <= MAX_WORD_LENGTH, "reverse lookup code point count");
        const int prevWordIds[1] = {wordId};
        PredictionLikeListener listener(policy);
        policy->iterateNgramEntries(WordIdArrayView(prevWordIds, 1), &listener);
        BinaryDictionaryShortcutIterator shortcuts = policy->getShortcutIterator(wordId);
        int shortcutTarget[MAX_WORD_LENGTH];
        for (int i = 0; i < 5 && shortcuts.hasNextShortcutTarget(); ++i) {
            int length = 0;
            bool isWhitelist = false;
            shortcuts.nextShortcutTarget(MAX_WORD_LENGTH, shortcutTarget, &length, &isWhitelist);
        }
    }
    static const char *const fixed[] = {"a", "the", "hello", "x", "zz", "it's"};
    for (const char *const w : fixed) {
        std::vector<int> word;
        for (int i = 0; w[i]; ++i) {
            word.push_back(w[i]);
        }
        sweepWord(policy, word);
    }
    sweepChildNodes(policy);
    return words;
}

static void sweepWrite(Policy *const policy, const std::vector<std::vector<int> > &words,
        const std::string &tmpDir) {
    // A word of a fuzzer finding (v4_word_without_position.dict): it is found in the trie but the
    // terminal position table has no position for it, and removing it used to read at INT_MIN.
    const int oddWord[5] = {668553, 529, 42, 258, 351971};
    policy->removeUnigramEntry(CodePointArrayView(oddWord, 5));
    sweepWord(policy, std::vector<int>(oddWord, oddWord + 5));
    for (size_t i = 0; i < words.size() && i < 50; ++i) {
        policy->removeUnigramEntry(CodePointArrayView(words[i].data(), words[i].size()));
    }
    static const char *const fixed[] = {"a", "the", "hello"};
    for (const char *const w : fixed) {
        std::vector<int> word;
        for (int i = 0; w[i]; ++i) {
            word.push_back(w[i]);
        }
        const CodePointArrayView view(word.data(), word.size());
        const NgramContext context(word.data(), word.size(), false /* isBeginningOfSentence */);
        policy->updateEntriesForWordWithNgramContext(&context, view, true /* isValidWord */,
                HistoricalInfo(100, 0, 1));
        policy->removeNgramEntry(&context, view);
        policy->removeUnigramEntry(view);
    }
    const std::string out = tmpDir + "/out.dict";
    // A garbage collection of a damaged trie must give up (false) instead of running on: its
    // limits are a step budget and about 2 seconds.
    const std::chrono::steady_clock::time_point gcStart = std::chrono::steady_clock::now();
    const bool gcDone = policy->flushWithGC(out.c_str());
    check(std::chrono::steady_clock::now() - gcStart < std::chrono::seconds(10),
            "garbage collection takes more than 10 seconds");
    if (gcDone) {
        Policy::StructurePolicyPtr reopened = DictionaryStructureWithBufferPolicyFactory
                ::newPolicyForExistingDictFile(out.c_str(), 0, 0, true /* isUpdatable */);
        if (reopened) {
            sweepRead(reopened.get());
        }
    }
}

static void removeAll(const std::string &path) {
    const std::string command = "rm -rf '" + path + "'";
    if (system(command.c_str()) != 0) {
        printf("cannot remove %s\n", path.c_str());
    }
}

static long fileSize(const std::string &path) {
    struct stat st;
    return stat(path.c_str(), &st) == 0 ? static_cast<long>(st.st_size) : -1;
}

static void runFile(const std::string &path) {
    const long size = fileSize(path);
    const long sizes[3] = {size, size / 2, size - 1};
    for (const long length : sizes) {
        Policy::StructurePolicyPtr policy = DictionaryStructureWithBufferPolicyFactory
                ::newPolicyForExistingDictFile(path.c_str(), 0, static_cast<int>(length),
                        false /* isUpdatable */);
        if (policy) {
            sweepRead(policy.get());
        }
    }
}

static void runDirectory(const std::string &path, const std::string &tmpRoot) {
    for (int updatable = 0; updatable < 2; ++updatable) {
        // A private copy: an updatable dictionary may write into its directory.
        // The files of a version 4 dictionary are named after its directory.
        std::string name = path;
        while (name.size() > 1 && name.back() == '/') {
            name.pop_back();
        }
        name = name.substr(name.find_last_of('/') + 1);
        const std::string copy = tmpRoot + "/" + name;
        removeAll(copy);
        const std::string command = "cp -r '" + path + "' '" + copy + "'";
        if (system(command.c_str()) != 0) {
            printf("cannot copy %s\n", path.c_str());
            return;
        }
        Policy::StructurePolicyPtr policy = DictionaryStructureWithBufferPolicyFactory
                ::newPolicyForExistingDictFile(copy.c_str(), 0, 0, updatable == 1);
        if (!policy) {
            continue;
        }
        const std::vector<std::vector<int> > words = sweepRead(policy.get());
        if (updatable == 1) {
            sweepWrite(policy.get(), words, tmpRoot);
        }
    }
}

// Findings of the fuzzing that are not about a file: direct checks of the fixes.
static void runDirectChecks(const std::string &tmpRoot) {
    // CharUtils::toBaseCodePoint read BASE_CHARS[c] for a negative c.
    check(CharUtils::toBaseCodePoint(-1) == -1, "toBaseCodePoint(-1)");
    check(CharUtils::toBaseCodePoint(-100000) == -100000, "toBaseCodePoint(-100000)");
    check(CharUtils::toBaseCodePoint('a') == 'a', "toBaseCodePoint('a')");
    check(CharUtils::toBaseLowerCase(-1) == -1, "toBaseLowerCase(-1)");

#ifndef FUZZ_REGRESS_BEFORE_FIX_API
    // A touch point outside of the keyboard has no proximity chars (the cell index is -1); the
    // grid is 4 columns by 3 rows of 10 by 10 pixel cells.
    check(ProximityInfoUtils::getStartIndexFromCoordinates(0, 0, 10, 10, 4, 3) == 0, "grid origin");
    check(ProximityInfoUtils::getStartIndexFromCoordinates(39, 29, 10, 10, 4, 3)
            == (2 * 4 + 3) * MAX_PROXIMITY_CHARS_SIZE, "grid last cell");
    check(ProximityInfoUtils::getStartIndexFromCoordinates(40, 0, 10, 10, 4, 3) == -1, "grid right");
    check(ProximityInfoUtils::getStartIndexFromCoordinates(0, 30, 10, 10, 4, 3) == -1, "grid below");
    check(ProximityInfoUtils::getStartIndexFromCoordinates(5000, 5000, 10, 10, 4, 3) == -1,
            "grid far away");
    check(ProximityInfoUtils::getStartIndexFromCoordinates(-1, 5, 10, 10, 4, 3) == -1, "grid left");
    check(ProximityInfoUtils::getStartIndexFromCoordinates(5, 5, 0, 10, 4, 3) == -1, "cell size 0");
#endif

    // A word with the code point 0x1F (the terminator of a code point array in the file format) or
    // with -1 cannot be stored: the file would hold fewer code points than the trie believes, and
    // a garbage collection of such a dictionary did not end. The word is refused.
    {
        DictionaryHeaderStructurePolicy::AttributeMap noAttributes;
        std::vector<int> enUs;
        HeaderReadWriteUtils::insertCharactersIntoVector("en_US", &enUs);
        Policy::StructurePolicyPtr memory = DictionaryStructureWithBufferPolicyFactory
                ::newPolicyForOnMemoryDict(403, enUs, &noAttributes);
        check(memory != nullptr, "on memory dictionary for the code point check");
        if (memory) {
            const int withTerminator[4] = {0x1F, 0x20, 0x20, 0x61};
            const int withInvalid[3] = {'a', -1, 'b'};
            const int plain[3] = {'a', 'b', 'c'};
            const NgramContext emptyContext;
            const HistoricalInfo info(0, 0, 1);
            memory->updateEntriesForWordWithNgramContext(&emptyContext,
                    CodePointArrayView(withTerminator, 4), false /* isValidWord */, info);
            check(memory->getWordId(CodePointArrayView(withTerminator, 4), false) == NOT_A_WORD_ID,
                    "a word with the code point 0x1F is not stored");
            memory->updateEntriesForWordWithNgramContext(&emptyContext,
                    CodePointArrayView(withInvalid, 3), false /* isValidWord */, info);
            check(memory->getWordId(CodePointArrayView(withInvalid, 3), false) == NOT_A_WORD_ID,
                    "a word with the code point -1 is not stored");
            memory->updateEntriesForWordWithNgramContext(&emptyContext,
                    CodePointArrayView(plain, 3), true /* isValidWord */, info);
            check(memory->getWordId(CodePointArrayView(plain, 3), false) != NOT_A_WORD_ID,
                    "an ordinary word is stored");
            char unigramCount[64] = "";
            memory->getProperty("UNIGRAM_COUNT", 13, unigramCount, sizeof(unigramCount));
            check(strcmp(unigramCount, "1") == 0, "only the ordinary word is counted");
            const std::string out = tmpRoot + "/after_refused_words.dict";
            removeAll(out);
            check(memory->flushWithGC(out.c_str()), "garbage collection after refused words");
        }
    }

    // A default NgramContext is empty and valid() reads its fields.
    const NgramContext emptyContext;
    check(!emptyContext.isValid(), "default NgramContext is not valid");
    const NgramContext copiedContext(emptyContext);
    check(!copiedContext.isValid(), "copied default NgramContext is not valid");

    // A header attribute with bytes above 0x7F (UTF-8) must be written and read back.
    DictionaryHeaderStructurePolicy::AttributeMap attributes;
    DictionaryHeaderStructurePolicy::AttributeMap::key_type key;
    DictionaryHeaderStructurePolicy::AttributeMap::mapped_type value;
    HeaderReadWriteUtils::insertCharactersIntoVector("description", &key);
    HeaderReadWriteUtils::insertCharactersIntoVector("caf\xC3\xA9 \xE2\x82\xAC", &value);
    attributes.insert(DictionaryHeaderStructurePolicy::AttributeMap::value_type(key, value));
    std::vector<int> locale;
    HeaderReadWriteUtils::insertCharactersIntoVector("en_US", &locale);
    for (const int version : {403, 402}) {
        Policy::StructurePolicyPtr memory = DictionaryStructureWithBufferPolicyFactory
                ::newPolicyForOnMemoryDict(version, locale, &attributes);
        check(memory != nullptr, "on memory dictionary");
        if (!memory) {
            continue;
        }
        const std::string dir = tmpRoot + "/attributes.dict";
        removeAll(dir);
        check(memory->flush(dir.c_str()), "flush the dictionary with non-ASCII attributes");
        Policy::StructurePolicyPtr reopened = DictionaryStructureWithBufferPolicyFactory
                ::newPolicyForExistingDictFile(dir.c_str(), 0, 0, true /* isUpdatable */);
        check(reopened != nullptr, "reopen the dictionary with non-ASCII attributes");
        if (reopened) {
            const DictionaryHeaderStructurePolicy::AttributeMap *const read =
                    reopened->getHeaderStructurePolicy()->getAttributeMap();
            const auto it = read->find(key);
            check(it != read->end() && it->second == value, "non-ASCII attribute read back");
            sweepRead(reopened.get());
        }
    }
}

int main(const int argc, const char *const argv[]) {
    char tmpTemplate[] = "/tmp/fuzz_regress_XXXXXX";
    const char *const tmp = mkdtemp(tmpTemplate);
    if (!tmp) {
        printf("cannot create a temporary directory\n");
        return 2;
    }
    const std::string tmpRoot(tmp);
    for (int i = 1; i < argc; ++i) {
        const std::string path = argv[i];
        struct stat st;
        if (stat(path.c_str(), &st) != 0) {
            printf("missing: %s\n", path.c_str());
            ++gFailures;
            continue;
        }
        if (S_ISDIR(st.st_mode)) {
            runDirectory(path, tmpRoot);
        } else {
            runFile(path);
        }
        printf("ok %s\n", path.c_str());
        fflush(stdout);
    }
    if (getenv("FUZZ_REGRESS_NO_DIRECT") == nullptr) {
        runDirectChecks(tmpRoot);
    }
    removeAll(tmpRoot);
    printf(gFailures == 0 ? "ALL OK\n" : "FAILED: %d\n", gFailures);
    return gFailures == 0 ? 0 : 1;
}
