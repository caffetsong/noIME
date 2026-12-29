#pragma once

#include <rime/dict/dictionary.h>
#include <rime/dict/user_dictionary.h>
#include <rime/gear/translator_commons.h>

namespace cyime::learning {

// CommitEntry and T9Processor both learn the concatenated text and code. The
// decoder can show the same entry as several words, even when it was learned
// as one. The component's commit_count can come from the system dictionary,
// so check the actual user row before removing any incidental credit.
inline bool ForgetCredits(rime::UserDictionary& user, rime::Dictionary& dict,
                          const rime::Sentence& sentence) {
    if (sentence.size() < 2) return false;
    // Only what these words were credited here goes. Where else each was typed after which characters (the places,
    // learned_context.h) stays: forgetting 妁双侧 must not take 双侧 from every other text.
    user.set_context_learning(false);
    bool forgotten = false;
    for (const auto& part : sentence.components()) {
        if (part.text.empty() || part.commit_count > 0) continue;
        std::string code = part.custom_code;
        if (code.empty()) {
            std::vector<std::string> syllables;
            if (!dict.Decode(part.code, &syllables)) continue;
            for (const auto& syllable : syllables) code += syllable + " ";
        }
        if (code.empty()) continue;
        // Query only this key. LookupWords is a prefix search, so verify both
        // fields before erasing (e.g. if 设 is absent but 设计 is present).
        rime::UserDictEntryIterator rows;
        user.LookupWords(&rows, code + '\t' + part.text, true, 1);
        const auto row = rows.Peek();
        if (row && row->custom_code == code && row->text == part.text && row->commit_count == 0)
            forgotten = user.Forget(*row) || forgotten;
    }
    return forgotten;
}

inline bool ForgetPhrase(rime::UserDictionary& user, rime::Dictionary& dict,
                         const rime::Phrase& phrase) {
    const auto* sentence = dynamic_cast<const rime::Sentence*>(&phrase);
    const auto& entry = sentence && sentence->size() == 1 ? sentence->components().front() : phrase.entry();
    if (entry.text.empty() || (entry.code.empty() && entry.custom_code.empty())) return false;
    const bool forgotten = user.Forget(entry);
    return (sentence && ForgetCredits(user, dict, *sentence)) || forgotten;
}

}  // namespace cyime::learning
