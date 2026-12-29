#pragma once
// CyIME (2026-12-22, group chat: zhuangb gave 装B before 装备 and 小鹤 jpj gave J盘 before 姐姐 解决 结局, however often the
// Chinese words had been picked): where a word of letters and characters (B站, 装B) stands among the Chinese words the
// same keys reach only through an initial.
//
// Until now "spelt in full" came before "read through an initial" whatever either weighed: the mixed-word table has the
// quality of a word typed in full, and double pinyin moved the mixed word past every such reading. A last syllable
// typed by its initial is how most people type a common word, so 装B (seen 7 times in the public corpora) kept 装备
// (311984 in the dictionary) out of the first place for good, and picking 装备 could not change it: the picks raise a
// weight nobody compared.
//
// Now the two are weighed on the dictionary's scale. Being spelt in full is worth kSpeltOutWorth times the word's own
// frequency, no more. The mixed words people know pass (their best rival, its initial's penalty included, weighs up to
// 9 times as much: C盘 against 裁判 8.8, Q币 / 铅笔 6.4, B超 / 彼此 5.5, B站 / 霸占 0.3); the rare ones do not (B区 / 不去 14,
// M码 / 妈妈 16, 装B / 装备 176, J盘 / 姐姐 570000). Picks count on both sides as everywhere (learned_evidence.h, 1.): the
// Chinese word's are in its weight already, one of the mixed word is worth 1 / code_prior of all these keys can be.
//
// Header only, no Rime types: unit tested in test/mixed_word_rank_test.cc.
#include <algorithm>
#include <cmath>

namespace cyime {

constexpr double kSpeltOutWorth = 10.0;
// A mixed word stays within reach: it goes behind at most this many words that were never picked.
constexpr int kMixedWordBehind = 4;

// ln of what the mixed word is worth. `weight`: ln P of the word (cyime_english_weights.txt); `choices`: what the picks
// of it left (DictEntry::choices); `guesses_sum`: summed P of the Chinese words these keys reach through an initial,
// before any pick.
inline double MixedWordWorth(double weight, double choices, double guesses_sum, double code_prior) {
  const double picked = choices > 0 && code_prior > 0 ? choices * std::max(0.0, guesses_sum) / code_prior : 0.0;
  return std::log(kSpeltOutWorth * std::exp(weight) + picked);
}

}  // namespace cyime
