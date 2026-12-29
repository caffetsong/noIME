// How well what is left of the keys reads after a word that takes the first of them: for the order of the words offered
// for part of the input (candidate_policy.cc, OrderPieces).
//
// Rime lists those words longest first. On nine keys nearly any stretch of digits spells some word, so for 要依我说
// (92696… read as yaoyiwoshuo) the menu went 万一 早已 演绎 燕子 丸子 惋惜 …, and 要, the word to pick when the sentence is
// not the one meant, stood 74th, though 万一 and 丸子 leave keys behind that spell next to nothing. A word's own weight plus
// the best that dictionary words make of the keys after it (Viterbi from the end, no language model) puts both on one scale.
#ifndef CYIME_REST_OF_KEYS_H_
#define CYIME_REST_OF_KEYS_H_

#include <algorithm>
#include <cmath>
#include <deque>
#include <limits>
#include <map>
#include <string>
#include <utility>
#include <vector>

#include <rime/dict/vocabulary.h>

namespace cyime {

// ln units, for a word of one character: the dictionary counts it wherever it stands, inside words too. And for every further
// character of a word offered: it saves a pick. Between 0.5 and 2 either makes next to no difference (spoken sentences,
// tune half); with neither the characters crowd the right words of two out of the first five.
constexpr double kAloneCost = 1.0;
constexpr double kFurtherCharacter = 1.0;

// Best word weight by first and last key: ln of its frequency, as the dictionary weighs it, the user's picks added.
using WordSpans = std::map<int, std::map<int, double>>;

template <class Graph>
void AddWordSpans(const Graph& graph, WordSpans* spans) {
  for (const auto& start : graph)
    for (const auto& end : start.second)
      for (const auto& entry : end.second) {
        if (!entry || !std::isfinite(entry->weight)) continue;
        const double weight = entry->weight - (entry->code.size() == 1 ? kAloneCost : 0.0);
        const auto at = (*spans)[start.first].emplace(end.first, weight).first;
        at->second = std::max(at->second, weight);
      }
}

// rest[p]: ln of the likeliest words for the keys from p to the end, 0 at the end. Keys no word reaches the end from (the
// last syllable is still being typed) cost kPerKey each; a sentence takes about half of that.
inline std::vector<double> RestOfKeys(const WordSpans& spans, size_t total) {
  constexpr double kPerKey = 6.0;
  std::vector<double> rest(total + 1, 0.0);
  for (size_t p = total; p-- > 0;) {
    rest[p] = -kPerKey * static_cast<double>(total - p);
    const auto row = spans.find(static_cast<int>(p));
    if (row == spans.end()) continue;
    for (const auto& end : row->second)
      if (end.first > static_cast<int>(p) && static_cast<size_t>(end.first) <= total)
        rest[p] = std::max(rest[p], end.second + rest[static_cast<size_t>(end.first)]);
  }
  return rest;
}

// How a word of `characters` that leaves the keys from `end` on is placed among the others.
inline double PieceScore(double weight, size_t characters, double rest) {
  return weight + rest + (characters == 1 ? -kAloneCost : kFurtherCharacter * static_cast<double>(characters - 1));
}

// The last few inputs' (the engine runs under one lock). The decoders write, the candidate policy reads: the menu is often
// made from a cached decode, which builds no words.
class RestOfKeysNotes {
 public:
  static RestOfKeysNotes& Shared() { static RestOfKeysNotes notes; return notes; }
  // A candidate policy is made (Open) or let go (Close), with whether it reads the notes (t9/pieces_by_rest). Short-lived
  // sessions (the word lookup page, sentence edits, glide previews) make their own beside the keyboard's: a count, so
  // one of another scheme no longer switches the notes off for the keyboard until it is rebuilt, and the notes are
  // cleared only when a scheme of other keys starts to read them (the same keys spell the same words in it).
  void Open(bool wanted, const std::string& schema) {
    if (!wanted) return;
    ++wanted_;
    if (schema != schema_) { notes_.clear(); schema_ = schema; }
  }
  void Close(bool wanted) { if (wanted && wanted_ > 0) --wanted_; }
  bool wanted() const { return wanted_ > 0; }
  void Put(const std::string& keys, std::vector<double> rest) {
    for (auto it = notes_.begin(); it != notes_.end(); ++it)
      if (it->first == keys) { notes_.erase(it); break; }
    notes_.emplace_front(keys, std::move(rest));
    if (notes_.size() > 128) notes_.pop_back();
  }
  const std::vector<double>* Find(const std::string& keys) const {
    for (const auto& note : notes_) if (note.first == keys) return &note.second;
    return nullptr;
  }

 private:
  int wanted_ = 0;
  std::string schema_;
  std::deque<std::pair<std::string, std::vector<double>>> notes_;
};

}  // namespace cyime

#endif  // CYIME_REST_OF_KEYS_H_
