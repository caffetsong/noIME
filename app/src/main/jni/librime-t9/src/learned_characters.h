// The user's own characters after characters, read from the places of learned_context.h (2026-12-24).
//
// After a pause two models choose the sentence: the word model, which LearnedContext::Bonus tells what the user typed
// after the same characters, and the sentence model, which weighs twice as much and knew nothing of the user. So a word
// the user types every day still lost to the word a stranger would mean there. Here the sentence model's score gets the
// user's share as well: ln of how much likelier each character is after the ones before it, by what was typed, than a
// character is anywhere (kAnyCharacter).
//
//   q0 = kAnyCharacter;  q_n = (n(c_n..c_1, c) + K_n * q_(n-1)) / (n(c_n..c_1) + K_n), n = 1, 2, 3 characters before
//   gain(text) = sum over its characters of max(0, ln q_3 - ln q0)
//
// Characters, not words: the two models cut the same text differently, and what was typed as one phrase counts for
// the words in it. As everywhere in learned_context.h a text gains by what was typed and never loses by it.
//
// Nothing new is stored: the counts are made from the places (one character before: the places of one; two and three:
// the places of two), so what is taken back or typed in incognito is as absent here as there. A word forgotten is gone
// from the places; a longer word that holds it (景点门票 for 景点) was typed too and still speaks for its characters.
//
// Header only, no Rime types: unit tested in t9_test (test/learned_characters_test.cc).
#ifndef CYIME_LEARNED_CHARACTERS_H_
#define CYIME_LEARNED_CHARACTERS_H_

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

#include "utf8_safe.h"

namespace cyime {

class LearnedCharacters {
 public:
  // How likely any character is anywhere, and what the estimate with one character less is worth, in choices.
  static constexpr double kAnyCharacter = 0.02;
  static constexpr double kWorth[3] = {10.0, 5.0, 2.0};

  void Clear() { rows_.clear(); }
  bool empty() const { return rows_.empty(); }
  size_t size() const { return rows_.size(); }

  // One place: `key` as LearnedContext::Key makes it ("1" or "2", then the characters, "^" for none), `word` typed
  // there `amount` times. Finish() after the last one.
  void Add(const std::string& key, const std::string& word, double amount) {
    if (key.size() < 2 || (key[0] != '1' && key[0] != '2') || !(amount > 0)) return;
    const size_t level = static_cast<size_t>(key[0] - '0');
    std::vector<uint32_t> text;
    for (auto p = key.begin() + 1; p != key.end();) text.push_back(SafeNext(p, key.end()));
    if (text.size() != level) return;
    for (auto p = word.begin(); p != word.end();) {
      const uint32_t c = SafeNext(p, word.end());
      if (!IsHan(c)) {  // the text starts anew
        text.assign(level, kStart);
        continue;
      }
      text.push_back(c);
      Count(text, level, amount);
      // Three characters: only where they are known, not where the place's two end the record.
      if (level == 2 && text.size() > 3) Count(text, 3, amount);
    }
  }
  void Finish() {
    std::sort(rows_.begin(), rows_.end(), [](const Row& a, const Row& b) {
      return a.before != b.before ? a.before < b.before : a.next < b.next;
    });
    size_t kept = 0;
    for (size_t i = 0; i < rows_.size(); ++i) {
      if (kept && rows_[kept - 1].before == rows_[i].before && rows_[kept - 1].next == rows_[i].next)
        rows_[kept - 1].amount += rows_[i].amount;
      else
        rows_[kept++] = rows_[i];
    }
    rows_.resize(kept);
    rows_.shrink_to_fit();
  }

  // `before`: the text before, as learned_context.h knows it (`unknown`: not known from here back). 0: nothing typed.
  double Gain(const std::string& before, const std::string& text, char unknown) const {
    if (rows_.empty()) return 0.0;
    std::vector<uint32_t> all(3, kStart);
    for (auto p = before.begin(); p != before.end();) {
      if (*p == unknown) {
        all.assign(3, kUnknown);
        ++p;
        continue;
      }
      const uint32_t c = SafeNext(p, before.end());
      if (IsHan(c)) all.push_back(c);
      else all.assign(3, kStart);
    }
    all.erase(all.begin(), all.end() - 3);
    double gain = 0;
    for (auto p = text.begin(); p != text.end();) {
      const uint32_t c = SafeNext(p, text.end());
      if (!IsHan(c)) {
        all.insert(all.end(), 3, kStart);
        continue;
      }
      double share = kAnyCharacter;
      for (size_t n = 1; n <= 3; ++n) {
        const uint64_t key = Before(all, n);
        if (!key) break;  // not known
        double here = 0, total = 0;
        for (auto row = std::lower_bound(rows_.begin(), rows_.end(), key,
                                         [](const Row& a, uint64_t b) { return a.before < b; });
             row != rows_.end() && row->before == key; ++row) {
          total += row->amount;
          if (row->next == c) here = row->amount;
        }
        if (total > 0) share = (here + kWorth[n - 1] * share) / (total + kWorth[n - 1]);
      }
      if (share > kAnyCharacter) gain += std::log(share / kAnyCharacter);
      all.push_back(c);
    }
    return gain;
  }

 private:
  struct Row {
    uint64_t before;  // up to three characters, 21 bits each, the nearest lowest
    uint32_t next;
    float amount;
  };
  static constexpr uint32_t kStart = '^', kUnknown = 0;

  static bool IsHan(uint32_t c) {
    return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF) || (c >= 0x20000 && c <= 0x323AF);
  }
  // The last `n` characters of `text` as one number; 0: one of them is not known.
  static uint64_t Before(const std::vector<uint32_t>& text, size_t n) {
    uint64_t key = 0;
    for (size_t i = text.size() - n; i < text.size(); ++i) {
      if (text[i] == kUnknown) return 0;
      key = (key << 21) | text[i];
    }
    return key;
  }
  // The last character of `text` came after the `n` before it.
  void Count(const std::vector<uint32_t>& text, size_t n, double amount) {
    uint64_t key = 0;
    for (size_t i = text.size() - 1 - n; i + 1 < text.size(); ++i) key = (key << 21) | text[i];
    rows_.push_back({key, text.back(), static_cast<float>(amount)});
  }

  std::vector<Row> rows_;
};

}  // namespace cyime

#endif  // CYIME_LEARNED_CHARACTERS_H_
