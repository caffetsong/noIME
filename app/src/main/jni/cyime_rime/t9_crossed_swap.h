#ifndef CYIME_T9_CROSSED_SWAP_H_
#define CYIME_T9_CROSSED_SWAP_H_

#include <cctype>
#include <set>
#include <utility>
#include <rime/algo/syllabifier.h>
#include <rime/dict/prism.h>
#include <rime/dict/vocabulary.h>

namespace rime {

// Two neighbouring keys in the wrong order where one syllable ends and the next begins (2026-12-26): wmof for wo mf (我们)
// in double pinyin, 9429668 for 9426 968 (先走) on nine keys. No syllable reads the pair, so two edges stand for it, meeting
// between the two keys: a syllable that ends in the second of them, and one that begins with the first. Half of all
// neighbouring keys in double pinyin lie that way, a third on nine keys. The first edge costs `cost`, the other nothing:
// that is how they are told apart (Half). Beside them the graph has the syllables typed in full, so that a word may reach
// over the pair.
enum class Half { kNone, kEnds, kBegins };
inline Half T9HalfOf(const EdgeProperties& edge) {
  return !edge.cyime_edit ? Half::kNone : edge.cyime_touch_cost > 0 ? Half::kEnds : Half::kBegins;
}

// As Syllabifier::Transpose.
inline void T9IndexSpellings(SyllableGraph* graph) {
  graph->indices.clear();
  for (const auto& from : graph->edges)
    for (auto to = from.second.rbegin(); to != from.second.rend(); ++to)
      for (const auto& spelling : to->second) graph->indices[from.first][spelling.first].push_back(&spelling.second);
}

// The syllables of `from` that the keys spell in full, without a correction.
inline void T9TypedGraph(const SyllableGraph& from, SyllableGraph* graph) {
  graph->input_length = from.input_length;
  graph->interpreted_length = from.interpreted_length;
  for (const auto& start : from.edges)
    for (const auto& to : start.second)
      for (const auto& spelling : to.second)
        if (!spelling.second.is_correction && spelling.second.type <= kFuzzySpelling)
          graph->edges[start.first][to.first].insert(spelling);
  T9IndexSpellings(graph);
}

inline bool T9CrossedGraph(const string& input, const SyllableGraph& typed, Prism* prism, double cost, SyllableGraph* graph) {
  constexpr size_t kLongest = 6;  // keys of a syllable: zhuang
  if (!prism || !(cost > 0)) return false;
  T9TypedGraph(typed, graph);
  const auto is_key = [&](size_t at) { return std::isalnum(static_cast<unsigned char>(input[at])) != 0; };
  bool any = false;
  const auto add = [&](const string& keys, size_t from, size_t to, double paid) {
    int value = -1;
    if (!prism->GetValue(keys, &value)) return;
    for (auto accessor = prism->QuerySpelling(value); !accessor.exhausted(); accessor.Next()) {
      EdgeProperties props(accessor.properties());
      if (props.is_correction || props.type > kFuzzySpelling) continue;
      props.is_correction = true;
      props.cyime_edit = true;
      props.cyime_touch_cost = paid;
      props.credibility = -paid;
      props.end_pos = to;
      any |= graph->edges[from][to].emplace(accessor.syllable_id(), props).second;
    }
  };
  const size_t total = input.size();
  for (size_t first = 1; first + 1 < total; ++first) {
    if (input[first] == input[first + 1] || !is_key(first) || !is_key(first + 1)) continue;
    const size_t middle = first + 1;
    for (size_t from = first; from-- > 0 && first - from < kLongest && is_key(from);)
      add(input.substr(from, first - from) + input[middle], from, middle, cost);
    string keys(1, input[first]);
    for (size_t at = middle + 1; at <= total && keys.size() <= kLongest; ++at) {
      add(keys, middle, at, 0);
      if (at == total || !is_key(at)) break;
      keys += input[at];
    }
  }
  T9IndexSpellings(graph);
  graph->cyime_edits = true;
  graph->cyime_word_correction_most = -1;
  graph->cyime_corrected_word_min_syllables = 1;
  graph->cyime_max_word_corrections = 2;
  return any;
}

// How `code` reads such a pair over [start, target) of T9CrossedGraph: 1 whole, 2 its last syllable ends in the first key
// of one, 3 its first begins with the second of one; 0: none, more than one, or half of one elsewhere.
inline int T9CrossedPart(const SyllableGraph& graph, const Code& code, size_t start, size_t target) {
  // state: 0 none so far, 1 read whole, 2 the first half just read, 3 began with the second half
  set<std::pair<size_t, int>> reached{{start, 0}};
  for (size_t depth = 0; depth < code.size() && !reached.empty(); ++depth) {
    set<std::pair<size_t, int>> next;
    for (const auto& at : reached) {
      const auto from = graph.edges.find(at.first);
      if (from == graph.edges.end()) continue;
      for (const auto& to : from->second) {
        const auto spelling = to.second.find(code[depth]);
        if (to.first > target || spelling == to.second.end()) continue;
        const Half half = T9HalfOf(spelling->second);
        const int state = half == Half::kEnds ? (at.second == 0 ? 2 : -1)
                          : half == Half::kBegins ? (at.second == 2 ? 1 : at.second == 0 && depth == 0 ? 3 : -1)
                          : at.second == 2 ? -1 : at.second;
        if (state >= 0) next.emplace(to.first, state);
      }
    }
    reached.swap(next);
  }
  for (const int part : {1, 2, 3})
    if (reached.count({target, part})) return part;
  return 0;
}

}  // namespace rime

#endif  // CYIME_T9_CROSSED_SWAP_H_
