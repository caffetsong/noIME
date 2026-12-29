// The candidates that read all the keys, after the first one, in the order of how likely each is (2026-12-20,
// 待办 A138: 「孤立的 打不出来 弗里德是什么鬼东西…点了忘记之后排第三了」).
//
// Behind the first candidate the menu listed every dictionary word that reads all the keys, the words read through
// a corrected key among them (a correction costs its word ln 100 of dictionary weight, so they were sorted, but any
// of them stood before everything else), and one sentence. Another way to read the keys as typed was not offered
// unless the dictionary had it as one word. So 14 keys gave 鼓励的 | 记录的 估计得 孤寂的 for gulide (the three
// behind are a neighbouring key away) and 孤立的 nowhere; 26 keys gave 馈线柜 second for jiudianhui, three keys off.
// Forgetting one of them only brought up the next.
//
// Three lists stand behind the first candidate, each in the order it has today:
//   typed words       dictionary words the keys spell as typed, and every word the user picked before
//   typed sentences   the other sentences the keys spell as typed (t9/menu_sentences, t9/menu_sentence_chars; the
//                     ones added by these options only within t9/menu_sentence_margin of the first in the decoder's
//                     own score, so 您不慢已 is not offered under 您不满意)
//   corrected         words and sentences read through a corrected key
// Each candidate has one number, ln P(text) under the word model minus kSlip for every corrected syllable (kSlip is
// ln 100, the credibility Rime's own corrector gives a correction, so nothing new is weighed). The lists are merged
// by taking, each time, the list whose next candidate is the most likely. Typed words and corrected candidates are
// not reordered within their lists, so what the dictionaries and the user's own choices decided among words stays;
// typed sentences, which two makers produce, are put in the order of the number first. A corrected candidate more
// than `margin` less likely than the first candidate (ln 1000) is not likely enough to stand before the words of the
// first letters: it follows everything read ahead. What the keys spell as typed always stays: a long sentence's
// other reading is easily a thousand times less likely than the first and is still the one the user may want
// (measured: with the margin on typed sentences too, 5 of 273 long 14-key sentences lost the wanted sentence from
// the second place to the 26th or further).
//
// Measured (cloud host engine without the sentence model, 4,193 phrases of 1,000 held-out hotel reviews typed a
// phrase at a time after their text, and the same phrases with one key replaced by a measured neighbour; score = 1,
// 1/2, 1/4, 1/8 for the first four places; the first candidate of a phrase typed right is never changed):
//   14 keys  typed right 80.45 -> 81.59 (target in the first four 3,557 -> 3,669)   one key off 30.87 -> 31.52
//   26 keys  typed right 87.36 -> 88.29 (target in the first four 3,805 -> 3,874)   one key off 51.51 -> 51.91
// The rule was chosen on score dumps of the same phrases before it was built: putting the corrected candidates
// behind the typed ones outright took one key off from 31.8 to 23 on 14 keys; a slip cost of 7 or 9.2 (the margins
// a correction needs to lead) took it to 28.7 / 25.7 for +0.1 typed right; no margin gave the same scores and left
// the unlikely corrections in front of the words.
//
// Header only, no Rime types: unit tested in t9_test (test/menu_likelihood_test.cc).
#ifndef CYIME_MENU_LIKELIHOOD_H_
#define CYIME_MENU_LIKELIHOOD_H_

#include <algorithm>
#include <cstddef>
#include <vector>

namespace cyime {

enum class MenuKind { kTypedWord, kTypedSentence, kCorrected };

struct MenuAlternative {
  MenuKind kind;
  // ln P(text) under the word model, less kSlip for each corrected syllable.
  double likelihood;
};

// What a corrected syllable costs (ln 100; Rime's kCorrectionCredibility).
constexpr double kSlip = 4.605170185988091;
// A corrected candidate this much less likely than the first candidate (ln 1000) goes behind.
constexpr double kMenuMargin = 6.907755278982137;

// The order of `items` (the candidates that read all the keys, behind the first, as they stand): the first `*kept`
// indices are the ones that stay, merged; the rest follow in the order they stood.
// `lead`: the first candidate's likelihood. `lead_corrected`: it is read through a correction; then the first
// candidate that reads the keys as typed comes right behind it whatever it scores (what was typed is never further
// than the second place), and the others are merged after it.
inline std::vector<size_t> MergeByLikelihood(const std::vector<MenuAlternative>& items, double lead,
                                             bool lead_corrected, double margin, size_t* kept) {
  std::vector<size_t> order, lists[3], late;
  order.reserve(items.size());
  size_t typed = items.size();
  if (lead_corrected) {
    for (size_t i = 0; i < items.size() && typed == items.size(); ++i)
      if (items[i].kind != MenuKind::kCorrected) typed = i;
    if (typed != items.size()) order.push_back(typed);
  }
  for (size_t i = 0; i < items.size(); ++i) {
    if (i == typed) continue;
    const auto& item = items[i];
    const bool stays = item.kind != MenuKind::kCorrected || !(item.likelihood < lead - margin);
    (stays ? lists[static_cast<size_t>(item.kind)] : late).push_back(i);
  }
  // Typed sentences come from two makers (the sentences that lost to the first, and the first one with its last
  // character read another way), so they have no order of their own: the likeliest first. Typed words and corrected
  // candidates keep the order the dictionaries gave them.
  auto& sentences = lists[static_cast<size_t>(MenuKind::kTypedSentence)];
  std::stable_sort(sentences.begin(), sentences.end(),
                   [&](size_t a, size_t b) { return items[a].likelihood > items[b].likelihood; });
  size_t at[3] = {0, 0, 0};
  for (;;) {
    int best = -1;
    for (int list = 0; list < 3; ++list) {
      if (at[list] >= lists[list].size()) continue;
      if (best < 0 || items[lists[list][at[list]]].likelihood > items[lists[best][at[best]]].likelihood) best = list;
    }
    if (best < 0) break;
    order.push_back(lists[best][at[best]++]);
  }
  if (kept) *kept = order.size();
  order.insert(order.end(), late.begin(), late.end());
  return order;
}

// t9/menu_sentence_chars: how many more typed sentences the menu lists behind a first sentence of `length`
// characters. The candidate bar that is not expanded must not fill with whole sentences (2026-12-15, 「我不想在没展开
// 的时候让整个屏幕全被整句占满，我还是希望选一些词的」): with 9, a sentence of two characters has three more, of three
// two, of four one, and five characters or more none, as before. 0: no limit.
inline int MoreSentences(int chars, int length) {
  if (chars <= 0) return 1 << 20;
  if (length <= 0) return 0;
  const int more = chars / length - 1;
  return more > 0 ? more : 0;
}

}  // namespace cyime

#endif  // CYIME_MENU_LIKELIHOOD_H_
