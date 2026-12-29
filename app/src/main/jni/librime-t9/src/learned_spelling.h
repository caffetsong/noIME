#pragma once
// CyIME: when a learned phrase keeps the user dictionary's priority over a dictionary phrase of the same length
// (ScriptTranslation::PrepareCandidate, RimeDictionary.patch). Header only, no Rime types, so the rule is unit tested
// in t9_test (test/learned_spelling_test.cc) and the native P0 gate runs it.
//
// 2026-12-14, nine keys 9474 after 一说 and 医生 had been picked once: both came before 意思 and 一起. 9474 spells
// yi qi / yi si in full; 一说 and 医生 are reached only as yi + sh (the initial of shuo/sheng). A learned phrase the
// keys reach only through an abbreviated syllable or a completion is not what was typed: it gives way to a
// dictionary phrase the same keys spell in full, and keeps its learned place among the phrases read the same
// partial way. Earlier fixes each closed one path (a learned correction, doubled letters, reversed finals on 12-07:
// 92462 显存 样本 线程); this rule covers every path that does not spell the learned word out, on every layout.
#include <cstddef>

namespace cyime {

// A phrase spells `length` keys in full when it is not a completion and every key is credited to a fully spelled
// syllable (Rime's quality_len: a normal spelling adds its length; abbreviation, fuzzy spelling and completion add none).
inline bool SpeltInFull(bool predictive, double quality_len, size_t length) {
  return !predictive && quality_len + 1e-6 >= static_cast<double>(length);
}

// Whether the learned phrase gives way to the dictionary phrase (both read the same `length` keys).
inline bool LearnedPhraseYields(bool learned_predictive, double learned_quality_len,
                                bool word_predictive, double word_quality_len, size_t length) {
  return !SpeltInFull(learned_predictive, learned_quality_len, length) &&
         SpeltInFull(word_predictive, word_quality_len, length);
}

}  // namespace cyime
