// Nine-key joint decoder (t9/joint_decoder): dictionary and user words of every span in one beam,
// scored by the word n-gram model (or dictionary weight + grammar without it). Formerly
// cmake/T9JointDecoder.inc, compiled inside Rime's script translator.
#include "t9_joint_decoder.h"
#include "rest_of_keys.h"

#include <algorithm>
#include <iterator>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <deque>
#include <fstream>
#include <sstream>
#include <limits>
#include <memory>
#include <mutex>
#include <tuple>
#include <unordered_map>
#include <unordered_set>

#include <boost/algorithm/string/join.hpp>
#include <boost/algorithm/string/predicate.hpp>
#include <gram_db.h>
#include <gram_encoding.h>
#include <learned_context.h>
#include <learned_evidence.h>
#include <number_before.h>
#include <rime/dict/dictionary.h>
#include <rime/dict/prism.h>
#include <rime/dict/user_dictionary.h>
#include <rime/gear/grammar.h>
#include <rime/gear/poet.h>
#include <rime/gear/script_translator.h>
#include <rime/gear/translator_commons.h>
#include <sentence_dump.h>
#include <t9_candidate_pool.h>
#include <t9_decode_cache.h>
#include <t9_lookup_trace.h>
#include <t9_ngram_model.h>
#include <sentence_context.h>
#include <t9_sentence_scorer.h>
#include <t9_suppression.h>
#include <utf8.h>
#include <utf8_safe.h>

#include "t9_crossed_swap.h"
#include "t9_script_options.h"
#include "t9_sentence_rescore.h"
#include "t9_unlisted.h"

namespace rime {

// System graphs and versioned, detached decoded results have separate caches.
namespace {
struct T9Line {
  an<T9Line> previous;
  an<DictEntry> entry;
  size_t end = 0;
  double score = 0;
  double prior = -1;
  double matched_length = 0;
  string text;
  Code code;
  int32_t lm_id = ::T9NgramModel::kUnseen;    // last model word, history of the next word
  int32_t lm_prev = ::T9NgramModel::kUnseen;  // the model word before it
  // Some word of the line was read through a correction (九键打字时纠错).
  bool corrected = false;
  // One of those corrections has nothing but the key's place for it: no touch point, or the finger came down well inside
  // the key it typed. Without one (every correction a tap near the border) the sentence model may weigh the line too.
  int edited = 0;  // how many of `edits` it reads (T9DecodeJoint)
  bool halfway = false;  // its last syllable ends in the first of two swapped keys: the next has to begin with the other
  bool crossed = false;  // its last word reads such a pair (T9CrossedGraph)
  bool unsupported_slip = false;
  double slip_cost = 0;  // of its corrections, and how many words they are in (host comparisons: sentence_dump.h)
  int slips = 0;
  // What the words of the line gained by the place they stand at (LearnedContext::Bonus), part of score.
  double placed = 0;
  // What the user's picks added to score in all (learned_evidence.h, learned_context.h): score less this is what the
  // same words come to for someone who has picked nothing.
  double picked = 0;
  // t9/search_lines: ln P of the text by the sentence model, and what a line is ranked by beside its score while the two
  // models look for the sentence together: that, weighed; before it is known, that of the line it extends and for the
  // new word what the word model says of it.
  double neural = 0, ahead = 0;
  bool searched = false;  // one of the sentences found that way
  bool shorthand = false;  // a word of it is typed by its initials (T9ShorthandSentences)
  double paid = 0;  // what those words cost it, part of score
};

// The same observed pairs supply post-commit predictions. During typing,
// require two real, fully spelled edges. Match every newly decoded end so
// that incremental and cold decodes agree when another word follows.
struct DomainPair {
  string left, right, digits;
  double log_floor;
};

constexpr size_t kDomainSuffix = 6;
using DomainPairIndex = std::unordered_map<string, vector<DomainPair>>;

// Read once per file and kept. A file that could not be opened (the first key came before the
// data was in place) is tried again a few seconds later, instead of leaving the table empty for
// the rest of the process.
static std::shared_ptr<const DomainPairIndex> LoadDomainPairs() {
  static std::mutex mutex;
  static string loaded_path;
  static std::shared_ptr<const DomainPairIndex> loaded;
  static std::chrono::steady_clock::time_point retry_at;
  const string path = T9ScriptOptions::T9DeployedPath("cyime_word_pairs.tsv");
  const auto now = std::chrono::steady_clock::now();
  std::lock_guard<std::mutex> lock(mutex);
  if (path == loaded_path && (loaded || now < retry_at)) return loaded;
  loaded_path = path;
  loaded = nullptr;
  std::ifstream file(path);
  if (!file) {
    retry_at = now + std::chrono::seconds(5);
    return nullptr;
  }
  auto rows = std::make_shared<DomainPairIndex>();
  string line;
  while (std::getline(file, line)) {
    if (line.empty() || line.front() == '#') continue;
    std::istringstream row(line);
    DomainPair pair;
    int joint, observations;
    if (!(row >> pair.left >> pair.right >> joint >> observations >> pair.digits) ||
        joint < 2 || joint > observations || pair.digits.size() < kDomainSuffix ||
        pair.digits.find_first_not_of("23456789") != string::npos) continue;
    // Reserve only 1% for domain evidence, shrink small samples towards
    // zero and never reduce a stronger general-language estimate.
    pair.log_floor = std::log(0.01 * joint / (observations + 8.0));
    (*rows)[pair.digits.substr(pair.digits.size() - kDomainSuffix)].push_back(std::move(pair));
  }
  loaded = std::move(rows);
  return loaded;
}

static const vector<DomainPair>* DomainPairsEndingAt(const DomainPairIndex& index, const string& input, size_t end) {
  if (end < kDomainSuffix || end > input.size()) return nullptr;
  const auto it = index.find(input.substr(end - kDomainSuffix, kDomainSuffix));
  return it == index.end() ? nullptr : &it->second;
}

// With evidence (learned_evidence.h) the words of a span are tried in the order of their dictionary weights, and a
// learned word's weight there is the one it has among the words of its own letters (DictEntry::weight), which its
// picks raise far more than they raise its score in a line (the word model's own score plus `share` of the bonus).
// A learned word then came early, took a place among the first lines and gave it up to words that came later:
// with a seed user dictionary of 3,000 words each key built 0.4% more lines than without learning at all, for the
// same lines kept. Put each learned word where its score in a line puts it: its weight in a sentence less the part
// of the bonus the lines do not add. Only learned words move; the list is otherwise in T9EntryBefore order.
static void T9OrderLearnedForLines(DictEntryList& list, double share) {
  if (std::none_of(list.begin(), list.end(), [](const an<DictEntry>& entry) { return entry->evidence > 0; })) return;
  auto weight = [&](const an<DictEntry>& entry) {
    return entry->evidence > 0 ? entry->sentence_weight - (1 - share) * entry->evidence_bonus : entry->weight;
  };
  auto before = [&](const an<DictEntry>& a, const an<DictEntry>& b) {
    if (a->IsPredictiveMatch() != b->IsPredictiveMatch()) return !a->IsPredictiveMatch();
    if (a->quality_len != b->quality_len) return a->quality_len > b->quality_len;
    return weight(a) > weight(b);
  };
  DictEntryList learned, others;
  for (auto& entry : list) (entry->evidence > 0 ? learned : others).push_back(std::move(entry));
  std::stable_sort(learned.begin(), learned.end(), before);
  list.clear();
  std::merge(others.begin(), others.end(), learned.begin(), learned.end(), std::back_inserter(list), before);
}

// Only revisit close, fully typed long sentences. Never feed this decision
// back into the beam: the next digit may resolve an earlier ambiguity.
// learned_as_words: with evidence (learned_evidence.h) a learned word is the dictionary's word with its picks added and
// is reviewed like one; without, a line through a learned word is left alone.
static void T9ReviewLongSentence(vector<std::pair<double, an<T9Line>>>& final, size_t total, bool learned_as_words) {
  if (final.size() < 2 || final[0].second->code.size() < 8) return;
  const double gap = final[0].first - final[1].first;
  if (gap < 0 || gap > 1.0) return;
  const auto& first = *final[0].second;
  const auto& second = *final[1].second;
  auto eligible = [&](const T9Line& line) {
    if (line.corrected || line.matched_length + 1e-9 < total || line.code.size() != first.code.size() ||
        line.text.size() != 3 * first.code.size()) return false;
    for (auto p = &line; p && p->entry; p = p->previous.get())
      if ((!learned_as_words && p->entry->commit_count > 0) || p->entry->IsPredictiveMatch()) return false;
    // Compare aligned BMP Han characters only. Keep mixed and extended text unchanged.
    for (size_t i = 0; i < line.text.size(); i += 3) {
      const auto lead = static_cast<unsigned char>(line.text[i]);
      if (lead < 0xe4 || lead > 0xe9 || (lead == 0xe4 && static_cast<unsigned char>(line.text[i + 1]) < 0xb8))
        return false;
    }
    return true;
  };
  if (first.text != second.text && eligible(first) && eligible(second)) {
    // A sparse trigram can over-promote a rare standalone character
    // after another single. Only temper a boost above e^4 relative to
    // the dictionary prior. Both scores are already on the finished path.
    auto rare_tail = [](const T9Line& line) {
      if (line.lm_id == ::T9NgramModel::kUnseen || line.entry->code.size() != 1 ||
          !line.previous || !line.previous->entry || line.previous->entry->code.size() != 1 ||
          !std::isfinite(line.entry->weight) || line.entry->weight >= -8.0) return 0.0;
      const double boost = line.score - line.previous->score - line.entry->weight;
      return std::clamp((boost - 4.0) * 0.5, 0.0, 1.0);
    };
    double support = 0;
    // Minimum expected character error over the four most likely paths,
    // with log scores scaled by 0.5. Only the two visible sentences
    // may trade places. Shared positions cancel out of the difference.
    for (size_t k = 2; k < std::min<size_t>(4, final.size()); ++k) {
      const auto& other = *final[k].second;
      const double delta = final[0].first - final[k].first;
      if (delta > 6 || other.text == first.text || other.text == second.text || !eligible(other)) continue;
      int advantage = 0;
      for (size_t i = 0; i < first.text.size(); i += 3) {
        advantage += other.text.compare(i, 3, second.text, i, 3) == 0;
        advantage -= other.text.compare(i, 3, first.text, i, 3) == 0;
      }
      support += advantage * std::exp(-0.5 * delta);
    }
    if (support > 0) {
      const double cost = 1 - std::exp(-0.5 * gap);
      for (size_t i = 0; i < first.text.size(); i += 3)
        if (first.text.compare(i, 3, second.text, i, 3) != 0) support -= cost;
    }
    if (std::max(0.0, support) + rare_tail(first) - rare_tail(second) > gap) {
      final[1].first = final[0].first + 1e-6;
      std::swap(final[0], final[1]);
    }
  }
}

// The fewest syllables of `code` (from `depth`) over the graph from pos to target that the keys spell only as the
// initial of a 模糊音 spelling, or -1 when the code does not read there. Such a spelling is an abbreviation whose
// credibility is below an abbreviation's own: a key read as an initial and that initial then read as another one (3
// as f and f as h, so 我今天发烧了额 came out 我今天发烧了好 with all groups on, 2026-11-29). A fuzzy syllable typed in
// full (si for shi) is not counted: that is what the person turned the group on for.
// A spelling read as the initial of a 模糊音 syllable: an abbreviation that cost more than an abbreviation's own
// ln 0.5 (a correction's ln 0.01 on top for a corrected one).
static bool T9FuzzyInitialSpelling(const SpellingProperties& props) {
  const double own_cost = -0.6931471805599453 + (props.is_correction ? -4.605170185988091 : 0.0);
  return props.type == kAbbreviation && props.credibility < own_cost - 1e-6;
}

static int T9FuzzyInitials(const SyllableGraph& graph, const Code& code, size_t depth, size_t pos, size_t target) {
  if (depth == code.size()) return pos == target ? 0 : -1;
  const auto from = graph.edges.find(pos);
  if (from == graph.edges.end()) return -1;
  int best = -1;
  for (const auto& to : from->second) {
    if (to.first > target) continue;
    const auto spelling = to.second.find(code[depth]);
    if (spelling == to.second.end()) continue;
    const int own = T9FuzzyInitialSpelling(spelling->second) ? 1 : 0;
    const int rest = T9FuzzyInitials(graph, code, depth + 1, to.first, target);
    if (rest >= 0 && (best < 0 || own + rest < best)) best = own + rest;
    if (best == 0) break;
  }
  return best;
}

// Whether `code` reads [pos, target) through syllables none of which is a correction (a word longer than the input
// reads its rest by prediction). ScriptSyllabifier::IsCorrection takes the first path it finds and counts an edge it
// cannot find as typed: 希望 over 84926 (8 for 9, then wang completed) passed as typed and beat 体验, typed exactly.
static bool T9ReadsUncorrected(const SyllableGraph& graph, const Code& code, size_t depth, size_t pos, size_t target) {
  if (depth == code.size() || pos == target) return pos == target;
  const auto from = graph.edges.find(pos);
  if (from == graph.edges.end()) return false;
  for (const auto& to : from->second) {
    if (to.first > target) continue;
    const auto spelling = to.second.find(code[depth]);
    if (spelling == to.second.end() || spelling->second.is_correction) continue;
    if (T9ReadsUncorrected(graph, code, depth + 1, to.first, target)) return true;
  }
  return false;
}

// Whether the keys spell every syllable of `code` but the last in full, and leave no more for that one than the start of
// a syllable takes.
static bool T9SpeltButLast(const SyllableGraph& graph, const Code& code, size_t target) {
  constexpr size_t kLongestStart = 5;  // zhuan of zhuang
  std::set<size_t> reached{0};
  for (size_t depth = 0; depth + 1 < code.size() && !reached.empty(); ++depth) {
    std::set<size_t> next;
    for (const size_t from : reached) {
      const auto row = graph.edges.find(from);
      if (row == graph.edges.end()) continue;
      for (const auto& to : row->second) {
        const auto spelling = to.second.find(code[depth]);
        if (to.first < target && spelling != to.second.end() && spelling->second.type == kNormalSpelling &&
            !spelling->second.is_correction) next.insert(to.first);
      }
    }
    reached.swap(next);
  }
  return !reached.empty() && target - *reached.rbegin() <= kLongestStart;
}

// What reading `code` over [pos, target) costs: the least, over its paths, of the corrected syllables' costs, ln 100 for
// one without a touch point; infinity when it does not read there.
// Worked out place by place: a key held down reads in very many ways, and trying them one by one doubles with each key.
static double T9CorrectionCost(const SyllableGraph& graph, const Code& code, size_t start, size_t target) {
  constexpr double kFixedCost = 4.605170185988091;
  map<size_t, double> reached{{start, 0.0}};
  double best = std::numeric_limits<double>::infinity();
  for (size_t depth = 0; depth < code.size() && !reached.empty(); ++depth) {
    map<size_t, double> next;
    for (const auto& at : reached) {
      const auto from = graph.edges.find(at.first);
      if (from == graph.edges.end()) continue;
      for (const auto& to : from->second) {
        if (to.first > target) continue;
        const auto spelling = to.second.find(code[depth]);
        if (spelling == to.second.end()) continue;
        const auto& edge = spelling->second;
        const double cost = at.second + (!edge.is_correction ? 0.0 : edge.cyime_touch_cost >= 0 ? edge.cyime_touch_cost
                                                                                                : kFixedCost);
        const auto known = next.emplace(to.first, cost);
        if (!known.second && cost < known.first->second) known.first->second = cost;
      }
    }
    // The rest of a word longer than the input is read by prediction.
    const auto end = next.find(target);
    if (end != next.end()) best = std::min(best, end->second);
    reached.swap(next);
  }
  return best;
}

// How many syllables of `code` over [start, target) are read through a key left out, one too many or two in the wrong
// order (EdgeProperties::cyime_edit), by the way with the fewest; -1: it does not read there.
static int T9Edits(const SyllableGraph& graph, const Code& code, size_t start, size_t target) {
  map<size_t, int> reached{{start, 0}};
  for (size_t depth = 0; depth < code.size() && !reached.empty(); ++depth) {
    map<size_t, int> next;
    for (const auto& at : reached) {
      const auto from = graph.edges.find(at.first);
      if (from == graph.edges.end()) continue;
      for (const auto& to : from->second) {
        const auto spelling = to.second.find(code[depth]);
        if (to.first > target || spelling == to.second.end()) continue;
        const int count = at.second + (spelling->second.cyime_edit ? 1 : 0);
        const auto known = next.emplace(to.first, count);
        if (!known.second) known.first->second = std::min(known.first->second, count);
      }
    }
    reached.swap(next);
  }
  const auto end = reached.find(target);
  return end == reached.end() ? -1 : end->second;
}

// Adds to `graph` the edges `code` reads the keys from `begin` to `target` over in `from`, by the way that costs least.
static void T9AddReading(const SyllableGraph& from, const Code& code, size_t begin, size_t target, SyllableGraph* graph) {
  struct Step { double cost; size_t before; const EdgeProperties* edge; };
  vector<map<size_t, Step>> steps(code.size() + 1);
  steps[0][begin] = {0, begin, nullptr};
  for (size_t depth = 0; depth < code.size(); ++depth)
    for (const auto& at : steps[depth]) {
      const auto row = from.edges.find(at.first);
      if (row == from.edges.end()) continue;
      for (const auto& to : row->second) {
        const auto spelling = to.second.find(code[depth]);
        if (to.first > target || spelling == to.second.end()) continue;
        const auto& edge = spelling->second;
        const double cost = at.second.cost + (edge.is_correction ? std::max(0.0, edge.cyime_touch_cost) : 0.0);
        const auto known = steps[depth + 1].find(to.first);
        if (known == steps[depth + 1].end() || cost < known->second.cost) steps[depth + 1][to.first] = {cost, at.first, &edge};
      }
    }
  size_t place = target;
  for (size_t depth = code.size(); depth > 0; --depth) {
    const auto at = steps[depth].find(place);
    if (at == steps[depth].end()) return;
    const size_t start = at->second.before;
    const auto added = graph->edges[start][place].emplace(code[depth - 1], *at->second.edge);
    if (added.second) graph->indices[start][code[depth - 1]].push_back(&added.first->second);
    place = start;
  }
}

static double T9WholeTextPrior(GramDb* db, const string& text) {
  // No UTF-8 code point takes more than four bytes. Avoid walking every long
  // hypothesis in the beam just to find that the gram key cannot hold it.
  if (!db || text.size() > 4 * grammar::kMaxEncodedUnicode ||
      cyime::SafeDistance(text.begin(), text.end()) > grammar::kMaxEncodedUnicode) return -1;
  T9_WORK_COUNT(whole_text_priors); T9_WORK_COUNT(gram_lookups);
  const auto encoded = grammar::encode(text);
  GramDb::Match matches[GramDb::kMaxResults];
  const auto size = db->Lookup("", encoded, matches);
  for (int i = 0; i < size; ++i)
    if (matches[i].length == encoded.size()) return matches[i].value;
  return -1;
}


// wanted(end): false leaves that end's bucket unread (its entries are never built). allowed(end, entry): false passes the
// entry over without taking a place of the budget (a word whose characters cannot have the tones typed, T9ScriptQuery).
template <class QueryResult, class Wanted, class Allowed>
static void T9Collect(map<int, DictEntryList>& destination,
                      const an<QueryResult>& result, size_t budget, Wanted wanted, Allowed allowed) {
  if (!result) return;
  for (auto& end : *result) {
    if (!wanted(end.first)) continue;
    auto& entries = destination[end.first];
    // Bound each source independently, before the source-neutral merge.
    // (Passed over at most 16 times as many as are taken: a syllable has some hundred characters.)
    for (size_t n = 0, passed = 0; n < budget && passed < 16 * budget && !end.second.exhausted();) {
      const auto entry = end.second.Peek();
      if (allowed(end.first, *entry)) {
        entries.push_back(entry);
        ++n;
      } else {
        ++passed;
      }
      end.second.Next();
    }
  }
}
template <class QueryResult>
static void T9Collect(map<int, DictEntryList>& destination,
                      const an<QueryResult>& result, size_t budget) {
  T9Collect(destination, result, budget, [](int) { return true; }, [](int, const DictEntry&) { return true; });
}
}  // namespace

// displaced: the model's first sentence when a learned word took its place (t9/ngram_user_input_weight). Only one
// sentence is shown before the dictionary words, which list every learned word of the spelling first, so it is shown
// right behind (9464 after picking 鹰: 行 fell from first to ninth, behind 英 银行 信号 星 赢 影 音高).
struct T9Path {
  Sentence sentence;
  double prior;
  double coverage;
  bool displaced = false;
  bool kv_eligible = false;
  // Read through a tap near the border of two keys (cyime_touch_border). Such paths stand after all others in the
  // list and are weighed against the sentence that leads without them, never among the others.
  bool border = false;
  // Not kv_eligible only because a key of it is not spelt out (请 as 上坡 for 74464 with a 7 pressed for 4): weighed
  // against the sentences read through a tap near a border, which often spell all of the keys.
  bool cut_short = false;
  // The same, and what is not spelt out is the last syllable only, which is likely still being typed (这家酒店 with the n
  // to come): it gives way no sooner than a sentence that is spelt out.
  bool still_typing = false;
  double end = 0;  // ln P(the sentence ends here), only for sentence_dump.h
  // The first sentence, where the user's choices after the same characters keep it first (learned_context.h, Leads):
  // the sentence model orders the others and leaves it.
  bool pinned = false;
  bool searched = false;  // T9Line::searched
  bool learned_whole = false;  // the user has typed a word or sentence that reads all these keys
  double choices = 0;  // the user's choices of this whole text on these keys (learned_evidence.h, 5.)
};
struct T9JointFrame {
  EdgeMap edges;
  size_t total = 0, bytes = 0;
  WordGraph merged;
  map<int, size_t> system_reach, user_reach, omitted_end;
  map<size_t, vector<an<T9Line>>> states;
  // Learned user-dictionary words from the first key on, by end (t9/ngram_user_input_weight).
  map<int, DictEntryList> learned_whole;
  cyime::WordSpans spans;  // of every word, those `merged` no longer holds too (rest_of_keys.h)
};
struct T9JointCache {
  T9DecodeCache<vector<T9Path>> results;
  deque<T9JointFrame> frames;
  size_t frame_bytes = 0;
  uint32_t dict_checksum = 0, schema_checksum = 0;
  uint64_t user_revision = 0, user_tick = 0;
  const UserDictionary* user_dict = nullptr;
  string preceding;
  hash_set<string> blacklist;
  using Options = std::tuple<size_t, size_t, size_t, size_t, size_t,
                            double, double, double, string, bool, bool, bool,
                            const void*, double, bool, double, bool, double, double, double,
                            double, double, double, int, int, bool, bool>;
  Options options;
};

namespace {
size_t T9EntryBytes(const DictEntry& entry) {
  return sizeof(DictEntry) + entry.text.capacity() + entry.comment.capacity() +
         entry.preedit.capacity() + entry.custom_code.capacity() +
         entry.code.capacity() * sizeof(SyllableId);
}
size_t T9SentenceBytes(const Sentence& sentence) {
  // Outer Sentence storage is counted by the vector. Count each component
  // object once; double-counting its slab evicts short rollback prefixes early.
  size_t bytes = T9EntryBytes(sentence.entry()) + 32 +
                 sentence.word_lengths().capacity() * sizeof(size_t) +
                 (sentence.components().capacity() - sentence.components().size()) * sizeof(DictEntry);
  for (const auto& entry : sentence.components()) bytes += T9EntryBytes(entry);
  return bytes;
}
}  // namespace

// Tail pass (t9/tail_completion_weight): words looked at for each start, and lines extended from each start.
constexpr size_t kTailWordsPerStart = 4;
constexpr size_t kTailLinesPerStart = 8;
// A completed word from the first key needs this many syllables: 一段时间 for yi duan shi jia. 2026-11-25 two (was
// three, so 时间 never came for 史嘉): 54684 jin ti showed 近体 and 546842 吉姆哈 while 今天 was being typed, 94432
// 直达 for 知道; chat replay: 27 typing states turn to the word being typed, no first choice after the last key
// changes, +0.004% lookups. 常用词被冷门词压住 (他：「这个必须进107修好」).
constexpr size_t kTailFirstWordSyllables = 2;

namespace {
thread_local T9Searched searched;
}  // namespace
const T9Searched& T9SearchedSentences() { return searched; }

namespace {
// Not the engine thread's own: the keys and the pause after them may come from two threads, one after the other.
std::mutex unlisted_mutex;
std::shared_ptr<const T9Unlisted> unlisted;
struct { string input, before, text; } listed_too;
thread_local int pieces_wanted = 0;
thread_local bool making_pieces = false;
// T9ShorthandSentences: words may be typed by their initials, at this cost each.
struct Shorthand { double word, tail, rival; };
thread_local const Shorthand* shorthand = nullptr;
constexpr size_t kShorthandKeys = 5;
// Words looked at for a stretch of keys, and how many of those typed in full and by initials are tried. Half
// as many as at first: the lookup no longer brings the words half in full, half initials (SyllableGraph::cyime_unmixed_words),
// which had taken most of the places. 4700 sentences with initials, `tune` half, nine keys 1510 -> 1532 right, 14 keys
// 2322 -> 2331. A beam of 32 lost 因为, 正在, 朋友 on nine keys (1522), 24 words 1503.
#if defined(CYIME_T9_WORK_COUNTERS)
// Host comparisons: CYIME_SHORT_LOOKED, CYIME_SHORT_BEAM, CYIME_SHORT_FULL, CYIME_SHORT_WORDS.
size_t ShorthandMost(const char* name, size_t usual) {
  const char* v = std::getenv(name);
  return v && *v ? static_cast<size_t>(std::max(1, std::atoi(v))) : usual;
}
const size_t kShorthandLooked = ShorthandMost("CYIME_SHORT_LOOKED", 32), kShorthandBeam = ShorthandMost("CYIME_SHORT_BEAM", 96),
             kFullWords = ShorthandMost("CYIME_SHORT_FULL", 12), kShorthandWords = ShorthandMost("CYIME_SHORT_WORDS", 16);
#else
constexpr size_t kShorthandLooked = 32, kShorthandBeam = 96, kFullWords = 12, kShorthandWords = 16;
#endif

// How the keys from `at` to `to` spell `code`: 0 not at all, 1 in full, 2 every syllable by its initial, 3 in full but for
// the last syllable, its initial alone. A word half in full, half initials, is not how people type.
int HowTyped(const SyllableGraph& graph, const Code& code, size_t at, size_t to) {
  const std::function<bool(size_t, size_t, int)> reads = [&](size_t depth, size_t from, int how) {
    if (depth == code.size()) return from == to;
    const auto row = graph.edges.find(from);
    if (row == graph.edges.end()) return false;
    const bool initial = how == 2 || (how == 3 && depth + 1 == code.size());
    for (const auto& end : row->second) {
      if (end.first > to) break;
      const auto spelling = end.second.find(code[depth]);
      if (spelling == end.second.end() || spelling->second.is_correction || spelling->second.type > kAbbreviation ||
          (spelling->second.type == kAbbreviation) != initial) continue;
      if (reads(depth + 1, end.first, how)) return true;
    }
    return false;
  };
  for (int how = 1; how <= 3; ++how) if (reads(0, at, how)) return how;
  return 0;
}
constexpr size_t kUnlisted = 12, kPieceCharacters = 3;

// T9Unlisted::describe. As ScriptTranslation::Peek, whose syllabifier is declared in Rime's own file alone.
std::function<void(const an<Sentence>&)> Describe(const T9ScriptQuery& q) {
  return [translator = q.translator, input = q.input, start = q.start](const an<Sentence>& sentence) {
    if (sentence->preedit().empty()) {
      string keys;
      const auto spans = sentence->spans();
      for (size_t at = sentence->start(); at < sentence->end();) {
        const size_t next = spans.NextStop(at);
        if (next <= at) return;
        if (!keys.empty() && translator->delimiters().find(keys.back()) == string::npos) keys += translator->delimiters().at(0);
        keys += input.substr(at - start, next - at);
        at = next;
      }
      sentence->set_preedit(translator->FormatPreedit(keys));
    }
    if (sentence->comment().empty() && static_cast<int>(sentence->code().size()) <= translator->spelling_hints()) {
      const string spelling = translator->Spell(sentence->code());
      if (!spelling.empty() && (translator->always_show_comments() || spelling != sentence->preedit())) sentence->set_comment(spelling);
    }
  };
}

string ListedToo(const string& input, const string& before) {
  std::lock_guard<std::mutex> lock(unlisted_mutex);
  return listed_too.input == input && listed_too.before == before ? listed_too.text : string();
}
}  // namespace

std::shared_ptr<const T9Unlisted> T9UnlistedSentences() {
  std::lock_guard<std::mutex> lock(unlisted_mutex);
  return unlisted;
}

void T9ForgetUnlisted() {
  std::lock_guard<std::mutex> lock(unlisted_mutex);
  unlisted.reset();
}

void T9ListSentence(const string& input, const string& before, const string& text) {
  std::lock_guard<std::mutex> lock(unlisted_mutex);
  listed_too.input = text.empty() ? string() : input;
  listed_too.before = text.empty() ? string() : before;
  listed_too.text = text;
}

T9PiecesWanted::T9PiecesWanted() { ++pieces_wanted; }
T9PiecesWanted::~T9PiecesWanted() { --pieces_wanted; }

void T9PieceSentences(const T9ScriptQuery& q, const T9ScriptOptions& o, bool (*is_numeric_input)(const string&),
                      Dictionary* dict, UserDictionary* user_dict, deque<an<Sentence>>* sentences) {
  if (is_numeric_input(q.input) || q.syllables.interpreted_length != q.input.size()) return;
  const string chosen = ListedToo(q.input, o.t9_left_context_);
  if (chosen.empty() && !pieces_wanted) return;
  deque<an<Sentence>> made;
  // Without the search by both models after a pause (t9/search_lines): that is for whole sentences.
  making_pieces = true;
  T9DecodeJoint(q, o, is_numeric_input, dict, user_dict, &made);
  making_pieces = false;
  auto rest = std::make_shared<T9Unlisted>();
  rest->input = q.input;
  rest->before = o.t9_left_context_;
  rest->describe = Describe(q);
  for (const auto& sentence : made) {
    const size_t characters = sentence->code().size();
    if (characters < 2 || characters > kPieceCharacters || sentence->end() != q.start + q.input.size() ||
        !sentence->spelt_in_full()) continue;
    const auto same = [&](const an<Sentence>& listed) { return listed->text() == sentence->text(); };
    if (std::any_of(sentences->begin(), sentences->end(), same)) continue;
    if (sentence->text() == chosen) sentences->push_back(sentence);
    else if (rest->sentences.size() < kUnlisted) rest->sentences.push_back(sentence);
  }
  std::lock_guard<std::mutex> lock(unlisted_mutex);
  unlisted = std::move(rest);
}

void T9ShorthandSentences(const T9ScriptQuery& q, T9ScriptOptions& o, bool (*is_numeric_input)(const string&),
                          Dictionary* dict, UserDictionary* user_dict, T9Shorthand* made_ready) {
  // Not left out where the keys as typed read well: by the average of the sentence 14 keys lost 162 of 2331 sentences
  // with initials in them, and by its worst word nine keys 60 of 2999 (2026-12-25).
  const T9Searched before = searched;
  deque<an<Sentence>> made;
  {
    // An initial begins many more words than a syllable: more of them are looked at. Put back however this ends.
    struct Scope {
      T9ScriptOptions& o;
      const Shorthand cost;
      const size_t source, pool, beam, whole, shown, more_keys;
      const double tail, margin;
      explicit Scope(T9ScriptOptions& options)
          : o(options), cost{o.t9_shorthand_word_, o.t9_shorthand_tail_, o.t9_shorthand_rival_},
            source(o.t9_source_budget_), pool(o.t9_pool_budget_), beam(o.t9_dictionary_beam_),
            whole(o.t9_whole_input_phrases_), shown(o.t9_display_sentences_),
            more_keys(o.t9_more_sentences_min_keys_), tail(o.t9_tail_completion_weight_),
            margin(o.t9_display_sentence_margin_) {
        o.t9_source_budget_ = o.t9_pool_budget_ = kShorthandLooked;
        o.t9_dictionary_beam_ = std::max<size_t>(beam, kShorthandBeam);
        o.t9_whole_input_phrases_ = o.t9_display_sentences_ = 0;
        o.t9_tail_completion_weight_ = 0;
        // Every sentence found is compared by both models afterwards: none cut by the menu's limits, which the word
        // model alone decides here (2026-12-26 review: 5 to 8 nine keys left one, longer input lost those behind).
        o.t9_more_sentences_min_keys_ = 0;
        o.t9_display_sentence_margin_ = 0;
        shorthand = &cost;
      }
      ~Scope() {
        shorthand = nullptr;
        o.t9_source_budget_ = source;
        o.t9_pool_budget_ = pool;
        o.t9_dictionary_beam_ = beam;
        o.t9_whole_input_phrases_ = whole;
        o.t9_display_sentences_ = shown;
        o.t9_tail_completion_weight_ = tail;
        o.t9_more_sentences_min_keys_ = more_keys;
        o.t9_display_sentence_margin_ = margin;
      }
    } scope(o);
    T9DecodeJoint(q, o, is_numeric_input, dict, user_dict, &made);
  }
  auto found = std::move(searched);
  searched = before;
  for (const auto& sentence : made) {
    if (sentence->end() != q.start + q.input.size()) continue;
    const auto paid = found.paid.find(sentence->text());
    if (paid == found.paid.end()) continue;
    made_ready->sentences.push_back(sentence);
    made_ready->costs.push_back(paid->second);
    if (std::find(found.sentences.begin(), found.sentences.end(), sentence->text()) != found.sentences.end())
      made_ready->searched.push_back(sentence->text());
  }
}

void T9JoinSearched(const T9Shorthand& made) {
  searched.sentences.insert(searched.sentences.end(), made.searched.begin(), made.searched.end());
}

void T9PreferShorthand(const T9ScriptQuery& q, const T9ScriptOptions& o, T9Shorthand* made,
                       deque<an<Sentence>>* sentences) {
  if (made->sentences.empty() || sentences->empty() || !T9UsesKvScorer(o.t9_sentence_model_)) return;
  const an<Sentence> lead = sentences->front();
  // What the user chose for these keys stays first.
  if (searched.held || (lead->components().size() == 1 && lead->components().front().commit_count > 0)) return;
  const auto put_first = [&] {
    if (!made->first) return;
    auto first = New<Sentence>(*made->first);
    const double side = made->second ? -1.0 : 1.0;
    first->set_weight(lead->weight() + side * 1e-3);
    first->set_quality(lead->quality() + side * 1e-6);
    sentences->erase(std::remove_if(sentences->begin(), sentences->end(),
                                    [&](const an<Sentence>& s) { return s->text() == first->text(); }), sentences->end());
    sentences->insert(sentences->begin() + (made->second && !sentences->empty() ? 1 : 0), first);
  };
  // Made again outside the pause (the look-up of slips, a deleted candidate): as the pause left it.
  if (!T9InPause() || made->lead == lead->text()) { put_first(); return; }
  const auto weight = searched.weights.find(lead->text());
  if (weight == searched.weights.end()) return;
  const auto characters = [](const an<Sentence>& s) { return cyime::SafeDistance(s->text().begin(), s->text().end()); };
  // Common words by their initials are not looked for in more (MakeShorthand): one more pass over the input takes long.
  if (characters(lead) > 36) return;
  vector<an<Sentence>> read{lead};
  vector<string> texts{lead->text()};
  for (const auto& sentence : made->sentences) {
    if (texts.size() > 16) break;
    if (characters(sentence) < 4 || characters(sentence) > 36 ||
        std::find(texts.begin(), texts.end(), sentence->text()) != texts.end()) continue;
    read.push_back(sentence);
    texts.push_back(sentence->text());
  }
  if (texts.size() < 2) return;
  const string preceding = q.translator->GetPrecedingText(q.start);
  const string given = o.t9_sentence_use_context_ ? (!o.t9_left_context_.empty() ? o.t9_left_context_ : preceding) : string();
  const string context = cyime::GoesOnAfterHan(given) ? cyime::HanRightBefore(given) : given;
  vector<double> neural;
  if (!T9ScoreSentencesSync(o.t9_sentence_model_, context, texts, &neural) || neural.size() != texts.size() ||
      !std::isfinite(neural[0])) return;
  const cyime::LearnedContext* learned = q.translator->learned_context();
  if (learned && learned->empty()) learned = nullptr;
  T9AddLearnedCharacters(learned, learned ? q.translator->LearnedBefore(q.start) : string(), texts, &neural);
  size_t winner = 0;
  vector<double> gains(texts.size(), std::numeric_limits<double>::quiet_NaN());
  gains[0] = o.t9_sentence_margin_;
  double best = gains[0];
  for (size_t j = 1; j < texts.size(); ++j) {
    if (!std::isfinite(neural[j]) || !T9KeepsLearnedNames(*lead, *read[j], o.t9_ngram_.get())) continue;
    gains[j] = read[j]->weight() - weight->second + o.t9_sentence_weight_ * (neural[j] - neural[0]);
    if (gains[j] > best) { best = gains[j]; winner = j; }
  }
  vector<char> kept(texts.size(), 0);
  if (T9SecondWanted(o.t9_sentence_model_))
    T9KeepLearnedFromSecond(learned, texts, winner,
                            [&](size_t j) -> const vector<DictEntry>& { return read[j]->components(); }, &gains, &kept,
                            T9TextRemovedAt(context), !(o.t9_learned_evidence_prior_ > 0));
  winner = T9ChooseWithSecond(o.t9_sentence_model_, context, texts, gains, kept, winner);
  made->lead = lead->text();
  made->first = winner ? read[winner] : nullptr;
  // The last key is a word by itself as typed (哦 on 6, 啊 on 2) and all that differs is what
  // else it could begin (呢, 吗, 吧): as typed first, the other one next.
  const auto stem = [](const string& text) {
    size_t at = text.size();
    while (at > 0 && (static_cast<unsigned char>(text[--at]) & 0xC0) == 0x80) {}
    return text.substr(0, at);
  };
  made->second = false;
  if (winner && !lead->word_lengths().empty() && stem(texts[winner]) == stem(texts[0])) {
    const size_t to = q.input.size(), from = to - std::min(to, lead->word_lengths().back());
    made->second = HowTyped(q.syllables, lead->components().back().code, from, to) == 1;
  }
  put_first();
}

bool T9HasTouchCosts(const SyllableGraph& graph) {
  // An edit no point speaks for costs ln 100 exactly (NearSearchCorrector); the keyboard's costs come in tenths.
  constexpr double kEditCost = 4.605170185988091;
  for (const auto& from : graph.edges)
    for (const auto& to : from.second)
      for (const auto& spelling : to.second)
        if (spelling.second.is_correction && spelling.second.cyime_touch_cost >= 0 &&
            std::abs(spelling.second.cyime_touch_cost - kEditCost) > 1e-3)
          return true;
  return false;
}

// Nine keys with syllables chosen on the left rail: their letters, then the keys left (qing'426789 for 742 6789 with
// "qing" chosen), or all of it letters (every syllable chosen, or every letter flicked).
static bool ReadsOnFromLetters(const string& input) {
  const size_t rest = input.find_first_not_of("abcdefghijklmnopqrstuvwxyz' ");
  return !input.empty() && (rest == string::npos || input.find_first_not_of("23456789' ", rest) == string::npos);
}

bool T9DecodeJoint(const T9ScriptQuery& q, const T9ScriptOptions& o, bool (*is_numeric_input)(const string&),
                   Dictionary* dict, UserDictionary* user_dict, deque<an<Sentence>>* sentences,
                   deque<an<Sentence>>* slip_sentences) {
  const size_t total = q.syllables.interpreted_length;
  searched.sentences.clear();
  searched.paid.clear();
  searched.beside = static_cast<size_t>(std::max(1, o.t9_search_beside_));
  if (!total) return false;
  T9_WORK_COUNT(joint_decodes);
  const auto& input = q.input;
  // Until 2026-12-25 a syllable chosen on the rail made the input one of letters here: no sentence model, no search by
  // both models, no text before the cursor. Of 1200 sentences typed right, the first choice was the sentence at 923
  // before the first syllable was chosen (the right one) and at 644 after.
  const bool nine_keys = is_numeric_input(input) || (o.t9_joint_ && ReadsOnFromLetters(input));
  // Keys whose taps were read after a pause (T9InputController): letters flicked one by one go to Rime past it, and are
  // letters, not taps.
  const bool pause_weighs = is_numeric_input(input) || (nine_keys && !o.t9_rail_choice_.empty());
  // Whose sentences are weighed after a pause: those flicked letters too, since 2026-12-26 by ImeSessionController
  // (of 600 sentences flicked, the first choice was the sentence at 421 before, 519 when weighed).
  const bool pause_scores = nine_keys;
  // Learned words weigh as the dictionary's word with their picks added (learned_evidence.h).
  const bool evidence = o.t9_learned_evidence_prior_ > 0 && user_dict && user_dict->evidence_prior() > 0;
  // Nine keys with evidence: a pick of a word that reads all the keys counts among everything the keys were decoded
  // as (LearnedKeysScore), in place of the rules below that read the user dictionary's own weights.
  const bool evidence_of_keys = evidence && o.t9_learned_code_prior_ > 0;
  // The sentences built for the letter layouts after a pause (t9/model_sentences): see where lines of one text meet.
  const bool cuts_as_new = evidence && !o.t9_joint_;
  // What the user typed after the same characters (learned_context.h, t9/learned_context; nine keys 2026-12-21,
  // 待办 A128). The text before a word is the app's text before the composition, with the words picked so far, and
  // the line the word extends. Decoded lines are kept from key to key: a commit moves the user dictionary's tick and
  // the app's text before the composition, both part of what the kept lines are valid for.
  const cyime::LearnedContext* learned_context = q.translator ? q.translator->learned_context() : nullptr;
  if (learned_context && learned_context->empty()) learned_context = nullptr;
  const string learned_before = learned_context ? q.translator->LearnedBefore(q.start) : string();
  const bool single_t9_key = input.size() == 1 &&
                             input.front() >= '2' && input.front() <= '9';
  // A first key is still ambiguous between several initials and a complete
  // vowel. Soften only the extra sentence-level abbreviation cost; dictionary
  // credibility and the full-spelling candidate pool keep their normal role.
  const double spelling_penalty = o.t9_spelling_penalty_ * (single_t9_key ? 0.75 : 1.0);
  const string preceding = q.translator->GetPrecedingText(q.start);
  // Decoded results also depend on the committed text before the composition (n-gram history).
  // With neighbour correction the syllable graph also depends on the measured key geometry.
  const string cache_context = preceding + '\x1f' + o.t9_left_context_ + '\x1f' + T9TextAfter() + '\x1f' + T9TextRemoved() +
      (q.enable_correction ? '\x1f' + o.t9_neighbors_ : string());
  T9JointCache* cache = nullptr;
  const bool kv = o.t9_joint_ && !shorthand && T9UsesKvScorer(o.t9_sentence_model_) &&
                  T9SentenceModelAvailable(o.t9_sentence_model_);
  const size_t max_kv_cands = static_cast<size_t>(std::max(2, std::min(32, o.t9_sentence_max_candidates_)));
  const size_t effective_result_budget = (kv && !single_t9_key && total >= 8)
      ? std::max(o.t9_result_budget_, max_kv_cands)
      : o.t9_result_budget_;
  // t9/search_lines: after a pause the word model and the sentence model look for the sentence together (below).
  // Four syllables take eight keys or so; shorter input is left to the word model, as the sentence model leaves it.
  const bool searchable = o.t9_search_lines_ > 0 && !making_pieces && T9RefiningSentences() && o.t9_ngram_ &&
                         total >= (shorthand ? kShorthandKeys : 8) &&
                         total == input.size() && T9UsesKvScorer(o.t9_sentence_model_) &&
                         T9SentenceModelAvailable(o.t9_sentence_model_);
  const bool searching = searchable && T9BeginSentenceSearch(o.t9_sentence_model_, total, shorthand != nullptr);
  // After a pause the keys are read through more taps than the words are listed through (t9_pause_taps_): one character
  // alone too, and two slips in a word. Only for a search by both models: without one (a key waits, a slow phone) the
  // keys are read as they were while typing, and what was made then is there at once.
  const bool wide_slips = searching && !shorthand && q.syllables.cyime_word_correction_most >= 0 && pause_weighs;
  SyllableGraph every_tap;
  if (wide_slips) {
    every_tap = q.syllables;
    every_tap.cyime_word_correction_most = -1;
    every_tap.cyime_corrected_word_min_syllables = 1;
    every_tap.cyime_max_word_corrections = 2;
  }
  const auto& syllables = wide_slips ? every_tap : q.syllables;
  bool search_failed = false;  // cut short: what follows goes on as if there had been none
  bool found_by_search = false;
  bool slips_searched = false, slips_partial = false;  // the same for the search through slips
  bool search_partial = false;  // the wider pass was wanted and did not finish: not cached, the next pause tries again
  const string given = ((kv || searching) && o.t9_sentence_use_context_)
      ? (!o.t9_left_context_.empty() ? o.t9_left_context_ : preceding)
      : string();
  // After a mark, or in an empty box after a message, the sentence model reads the text before it. Right after a Han
  // character nine keys read only the Han characters there, without what stands before a mark further left.
  const string kv_ctx = nine_keys && cyime::GoesOnAfterHan(given) ? cyime::HanRightBefore(given) : given;
  // Rebuild native objects with this query's syllabifier/spans. Neither Menu
  // indices nor mutable Phrase entries from a previous query are reused.
  auto restore = [&](const vector<T9Path>& paths) {
    const size_t listed = static_cast<size_t>(
        std::count_if(paths.begin(), paths.end(), [](const T9Path& path) { return !path.border; }));
    vector<string> texts;
    vector<size_t> indices;
    bool asked = false;
    if (kv) {
      if (!paths.empty() && paths.front().kv_eligible) {
        // Without the sentences read through a tap near a border: one more text in the batch moves the scores of all
        // the others a little, enough to turn 溜达回来 into 就打回来 (they are scored below, by themselves).
        const bool found = std::any_of(paths.begin(), paths.end(), [](const T9Path& path) { return path.searched; });
        const size_t most = found ? searched.beside : max_kv_cands;
        for (size_t i = 0, usual = 0; i < listed; ++i) {
          if (!paths[i].kv_eligible || (!paths[i].searched && usual >= most)) continue;
          if (!paths[i].searched) ++usual;
          indices.push_back(i);
          texts.push_back(paths[i].sentence.text());
        }
        if (texts.size() < 2 ||
            (!found && o.t9_sentence_skip_margin_ > 0.0 &&
             paths[indices[0]].sentence.entry().weight - paths[indices[1]].sentence.entry().weight >=
                 o.t9_sentence_skip_margin_)) {
          texts.clear();
          indices.clear();
        }
      }
      // The keys as typed are not spelt out by two sentences (请帮我 with a 7 pressed for the 4: 上坡噶昂我), but a tap near
      // a border reads as another key: without a request there is no pause to weigh the two against each other in
      // (T9SentenceRefinementState), and the keys as typed stood whatever they said.
      if (texts.empty() && !T9RefiningSentences() && listed && !o.t9_pause_taps_.empty() &&
          (paths.front().kv_eligible || paths.front().cut_short) && !paths.front().still_typing) {
        // (Not where only the last syllable is short of a key: a pause there is one in the middle of typing, and it was
        // never refined. The end of the sentence counts then, and 味道还是不错 with the o to come would turn into 味道还是步步.)
        // (Two texts at least; the scores are not used, the pause reads other sentences.)
        vector<double> unused;
        T9RequestSentenceScores(o.t9_sentence_model_, kv_ctx, {paths.front().sentence.text(), paths.front().sentence.text()}, &unused);
        asked = true;
      }
    } else if (o.t9_joint_ && !shorthand && !o.t9_sentence_model_.empty()) {
      for (size_t i = 0; i < listed; ++i) texts.push_back(preceding + paths[i].sentence.text());
    }
    vector<double> neural;
    // The sentences found together were not among those the scores were asked for while keys arrived: read here, what
    // is left of them to read.
    const bool ready = o.t9_joint_ && !asked && !shorthand &&
        (searching && !search_failed ? T9ScoreSentencesSync(o.t9_sentence_model_, kv_ctx, texts, &neural)
                   : T9RequestSentenceScores(o.t9_sentence_model_, kv_ctx, texts, &neural));
    // Nothing asked the pause for a look at these keys (what leads is short, or read through an initial): the sentences
    // with words typed by their initials are made only then (T9PreferShorthand).
    if (o.t9_joint_ && !shorthand && o.t9_shorthand_word_ >= 0 && !T9InPause() && !asked && texts.empty() &&
        total == input.size() && total >= kShorthandKeys && is_numeric_input(input))
      T9WantRefinement();
    const bool apply = T9RefiningSentences() && ready && !texts.empty() && neural.size() == texts.size() &&
        (!kv ? std::all_of(neural.begin(), neural.end(), [](double n) { return std::isfinite(n); })
             : std::isfinite(neural[0]));
    // What the user typed after the same characters, for the sentence model too (learned_characters.h).
    if (apply && kv) T9AddLearnedCharacters(learned_context, learned_before, texts, &neural);
#if defined(CYIME_T9_WORK_COUNTERS)
    if (apply && kv)
      for (size_t j = 0; j < indices.size(); ++j)
        T9DumpSentence(input, j, paths[indices[j]].sentence.entry().weight, paths[indices[j]].end, neural[j],
                       paths[indices[j]].sentence);
#endif
    vector<std::pair<size_t, double>> order;
    for (size_t i = 0; i < listed; ++i)
      order.emplace_back(i, paths[i].sentence.entry().weight + (apply && !kv ? o.t9_sentence_weight_ * neural[i] : 0));
    if (o.t9_joint_ && !shorthand && o.t9_shorthand_word_ >= 0 && T9InPause()) {
      searched.weights.clear();
      searched.held = !paths.empty() && (paths.front().pinned || paths.front().learned_whole || paths.front().displaced ||
                                         paths.front().choices > 0);
      for (const auto& path : paths) searched.weights.emplace(path.sentence.text(), path.sentence.entry().weight);
    }
    bool rerank_displaced = false;
    if (apply && kv) {
      size_t winner_j = 0;
      double best_gain = o.t9_sentence_margin_;
      // A first sentence the user's choices at a place put there (pinned) stays; the model orders the others.
      for (size_t j = 1; !paths.front().pinned && j < indices.size(); ++j) {
        if (!std::isfinite(neural[j])) continue;
        const double gain = order[indices[j]].second - order[0].second +
                            o.t9_sentence_weight_ * (neural[j] - neural[0]);
        if (gain > best_gain &&
            T9KeepsLearnedNames(paths[0].sentence, paths[indices[j]].sentence, o.t9_ngram_.get())) {
          best_gain = gain;
          winner_j = j;
        }
      }
      // The best few once more by the second model (T9ChooseWithSecond), from the same gains.
      if (!paths.front().pinned && indices.size() > 1) {
        vector<double> gains(indices.size(), std::numeric_limits<double>::quiet_NaN());
        vector<char> learned(indices.size(), 0);
        gains[0] = o.t9_sentence_margin_;
        const bool legacy_learned_out = !(o.t9_learned_evidence_prior_ > 0);
        for (size_t j = 0; j < indices.size(); ++j) {
          if (j && std::isfinite(neural[j]) &&
              T9KeepsLearnedNames(paths[0].sentence, paths[indices[j]].sentence, o.t9_ngram_.get()))
            gains[j] = order[indices[j]].second - order[0].second + o.t9_sentence_weight_ * (neural[j] - neural[0]);
        }
        if (T9SecondWanted(o.t9_sentence_model_))
          T9KeepLearnedFromSecond(learned_context, texts, winner_j,
                                  [&](size_t j) -> const vector<DictEntry>& { return paths[indices[j]].sentence.components(); },
                                  &gains, &learned, T9TextRemovedAt(kv_ctx), legacy_learned_out);
        winner_j = T9ChooseWithSecond(o.t9_sentence_model_, kv_ctx, texts, gains, learned, winner_j);
      }
      const double top_anchor = order[0].second;
      if (winner_j > 0) {
        order[indices[winner_j]].second = top_anchor + 1e-3;
        rerank_displaced = true;
      }
      if (o.t9_sentence_reorder_all_ && indices.size() > 2) {
        // Order remaining kv-eligible sentence candidates by combined (dec + w * kv) strictly below top_anchor
        vector<std::pair<double, size_t>> rest;
        for (size_t j = 0; j < indices.size(); ++j) {
          if (j == winner_j || !std::isfinite(neural[j])) continue;
          const double comb = paths[indices[j]].sentence.entry().weight + o.t9_sentence_weight_ * neural[j];
          // Give incumbent #0 a slight stability tie-breaker if displaced, or keep it top if winner_j==0
          rest.emplace_back(comb + (j == 0 ? 0.25 : 0.0), indices[j]);
        }
        std::stable_sort(rest.begin(), rest.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
        for (size_t r = 0; r < rest.size(); ++r) {
          order[rest[r].second].second = top_anchor - 1e-3 * static_cast<double>(r + 1);
        }
      }
    }
    std::sort(order.begin(), order.end(), [&](const auto& a, const auto& b) {
      if (a.second != b.second) return a.second > b.second;
      const auto& x = paths[a.first]; const auto& y = paths[b.first];
      if (x.prior != y.prior) return x.prior > y.prior;
      if (x.sentence.text() != y.sentence.text()) return x.sentence.text() < y.sentence.text();
      return x.sentence.code() < y.sentence.code();
    });
    // The letter layouts choose among the sentences later (T9RescoreSentences) and take only the first of these.
    if (searching && !o.t9_joint_)
      std::stable_partition(order.begin(), order.end(), [&](const auto& item) { return paths[item.first].searched; });
    // One key alone (t9/single_key_initial_margin): the word model ranks a lone 3 by how a message starts or
    // by the preceding word (额 at a sentence start, 饿 after 就), and the initial reading pays the
    // abbreviation penalty, so 的 came second. A character the key starts as an initial goes first when its
    // corpus frequency is that many ln units above the vowel's (only 的 for 3: 你 for 6 and 不 for 2 are
    // within 20 times of 哦 and 啊); the vowel sentence is shown right behind it.
    size_t demoted = order.size();
    if (single_t9_key && o.t9_ngram_ && o.t9_single_key_initial_margin_ > 0 && order.size() > 1) {
      auto lone = [&](const T9Path& path, bool* initial) {
        const auto& parts = path.sentence.components();
        if (parts.size() != 1) return -std::numeric_limits<double>::infinity();
        *initial = parts.front().quality_len < 1.0;
        const int32_t id = o.t9_ngram_->Id(parts.front().text);
        return id == ::T9NgramModel::kUnseen ? -std::numeric_limits<double>::infinity()
                                             : o.t9_ngram_->Start(id, false);
      };
      bool initial = true;
      const double vowel = lone(paths[order.front().first], &initial);
      if (!initial && std::isfinite(vowel)) {
        size_t pick = 0;
        double best = vowel + o.t9_single_key_initial_margin_;
        for (size_t i = 1; i < order.size(); ++i) {
          bool abbreviated = false;
          const double frequency = lone(paths[order[i].first], &abbreviated);
          if (abbreviated && frequency >= best) { best = frequency; pick = i; }
        }
        if (pick) {
          auto item = order[pick];
          item.second = std::max(item.second, order.front().second);
          order.erase(order.begin() + pick);
          order.insert(order.begin(), item);
          demoted = 1;
        }
      }
    }
    // t9/display_sentence_margin (ln units for each character of the first sentence; 0: no limit): a further sentence
    // is listed only when it is within the margin of the first one, in the number the sentences are ordered by before
    // the places above are handed out (the word model's score, plus the sentence model's where it scored both).
    // 324249443 listed 大孩子和 right behind 大概一个 although it was 13 behind, 3.3 a character (2026-12-21). For
    // each character, because the distance of a sentence that differs in one word grows with the length: a margin
    // on the whole distance (5) took 30 wanted second sentences out of 813 long ones (在/再, 他/它, 买/卖). Host
    // replay at 2 a character: 4,193 inputs from running text listed a second sentence 1,839 times, 159 the wanted
    // one; 528 are gone, 1 of them wanted. 813 long sentences: 8 gone, none wanted. 300 fixture sentences: 81, none.
    // 650 chat sentences: 104, none. No first choice changes.
    vector<double> ordered_by(paths.size());
    vector<char> by_sentence_model(paths.size(), 0);
    for (size_t i = 0; i < paths.size(); ++i) ordered_by[i] = paths[i].sentence.entry().weight;
    if (apply && kv) {
      for (size_t j = 0; j < indices.size(); ++j) {
        if (!std::isfinite(neural[j])) continue;
        ordered_by[indices[j]] += o.t9_sentence_weight_ * neural[j];
        by_sentence_model[indices[j]] = 1;
      }
    } else if (apply) {
      for (size_t i = 0; i < listed; ++i) {
        ordered_by[i] += o.t9_sentence_weight_ * neural[i];
        by_sentence_model[i] = 1;
      }
    }
    auto far_behind = [&](size_t index) {
      if (o.t9_display_sentence_margin_ <= 0 || order.empty()) return false;
      const size_t lead = order.front().first;
      const double gap = by_sentence_model[lead] && by_sentence_model[index]
          ? ordered_by[lead] - ordered_by[index]
          : paths[lead].sentence.entry().weight - paths[index].sentence.entry().weight;
      const string& text = paths[lead].sentence.text();
      const auto characters = std::max<std::ptrdiff_t>(1, cyime::SafeDistance(text.begin(), text.end()));
      return gap > o.t9_display_sentence_margin_ * static_cast<double>(characters);
    };
    // When pause reranking replaces the sentence that led while typing (paths[0]), that sentence stays in the
    // menu, past the limits below, so what was first a moment ago does not vanish (2026-12-23: 946585426583 showed
    // 音律联觉 first while typing, the pause put 辛苦坚决 first and the margin dropped 音律联觉). It goes right
    // behind the new first sentence, unless the second sentence the models agree on is listed there (near enough
    // and the input long enough): then behind that one. Put second always, it took the place of the wanted second
    // sentence in 12 of 650 chat sentences and was the wanted one itself in 3 (host replay, first choices equal).
    if (rerank_displaced && demoted == order.size() && order.size() > 2 && order.front().first != 0) {
      auto it = std::find_if(order.begin() + 1, order.end(),
                             [](const std::pair<size_t, double>& item) { return item.first == 0; });
      if (it != order.end() && it != order.begin() + 1) {
        const bool second_listed = o.t9_display_sentences_ != 1 && total >= o.t9_more_sentences_min_keys_ &&
                                   !far_behind(order[1].first);
        auto kept = *it;
        order.erase(it);
        const size_t place = second_listed ? 2 : 1;
        const double below = place < order.size() ? order[place].second + 1e-4 : kept.second;
        kept.second = std::min(order[place - 1].second - 5e-4, std::max(kept.second, below));
        order.insert(order.begin() + place, kept);
      }
    }
    set<string> displayed;
#ifndef T9_ALGO_ONLY_BUILD
    // Sentences the user deleted (long press) are skipped here, so the next best one takes the slot.
    const auto suppressed = GetT9SuppressionStore();
#endif
    // The words before a sentence-final particle (礼貌 in 礼貌吗), or "" when the sentence does not end in one.
    auto particle_stem = [&](const Sentence& sentence) -> string {
      const auto& parts = sentence.components();
      if (!o.t9_final_particles_ || parts.size() < 2 || !o.t9_final_particles_->count(parts.back().text)) return {};
      return sentence.text().substr(0, sentence.text().size() - parts.back().text.size());
    };
    set<string> stems;
    bool particle_alternative = false;
    // Only where a particle is among the first three sentences (as for the particle end weight below).
    const bool particle_near = std::any_of(order.begin(), order.begin() + std::min<size_t>(order.size(), 3),
        [&](const auto& item) { return !particle_stem(paths[item.first].sentence).empty(); });
    // A sentence the word choice took from those not listed (T9ListSentence, below).
    const bool whole_input = total == input.size() && nine_keys && q.translator->scheme_translator();
    const string listed_too_text = whole_input ? ListedToo(input, o.t9_left_context_) : string();
    bool closed = false;  // no more are listed but that one
    for (size_t position = 0; position < order.size(); ++position) {
      const auto& item = order[position];
      const auto& path = paths[item.first];
      bool extra = false;
      const bool chosen = !listed_too_text.empty() && path.sentence.text() == listed_too_text;
      const bool kept_vowel = position == demoted || path.displaced || (rerank_displaced && item.first == 0);
      if (!listed_too_text.empty() && !chosen) {
        closed = closed || (!kept_vowel && !sentences->empty() && !displayed.count(listed_too_text) &&
                            (total < o.t9_more_sentences_min_keys_ || far_behind(item.first) ||
                             (o.t9_display_sentences_ && sentences->size() >= o.t9_display_sentences_)));
        if (closed) continue;
      }
      // t9/display_sentences: whole-input sentences shown before the dictionary words
      // (1 = the best sentence, then shorter words, as stock Rime; 0 = all decoded).
      // When a sentence ending in a particle (吗, 呢, 吧…) is among the first three, one more sentence is
      // shown: the best one ending in a particle after other words than those shown (济南吗, then 礼貌吗;
      // 我们那, then 我们吗). Behind the particle those words fell below every shorter word, so such a
      // sentence could not be typed although its words alone come second.
      if (kept_vowel || chosen) {
        extra = true;
      } else if (o.t9_display_sentences_ && sentences->size() >= o.t9_display_sentences_) {
        if (particle_alternative || !particle_near || o.t9_particle_alternative_margin_ <= 0) break;
        // Not far behind the first sentence (t9/particle_alternative_margin, ln units): 2026-11-02 host sweep,
        // 541 of the 546 wanted sentences (礼貌吗) were within 4 of it, and most odd ones (我门吗) beyond.
        if (order.front().second - item.second > o.t9_particle_alternative_margin_) break;
        const string stem = particle_stem(path.sentence);
        if (stem.empty() || stems.count(stem)) continue;
        extra = true;
      }
      // Further whole-input sentences only from t9/more_sentences_min_keys keys on: on short input they
      // are weak alternatives that push dictionary words (的, 觉得) out of the first four places.
      if (!sentences->empty() && total < o.t9_more_sentences_min_keys_ && !extra) break;
      // The next sentence is too far behind: the place goes to the words, not to a sentence further down (a
      // completed one taken here would also drop out of the words).
      if (!sentences->empty() && !extra && far_behind(item.first)) break;
#ifndef T9_ALGO_ONLY_BUILD
      if (suppressed && suppressed->Contains("t9_pinyin", path.sentence.text())) continue;
#endif
      if (!displayed.insert(path.sentence.text()).second) continue;
      {
        const string stem = particle_stem(path.sentence);
        if (!stem.empty()) stems.insert(stem);
      }
      auto sentence = New<Sentence>(path.sentence);
      sentence->Offset(q.start);
      sentence->set_syllabifier(q.syllabifier);
      sentence->set_weight(item.second);
      sentence->set_quality(path.coverage + 0.1 * (0.5 + std::atan(item.second / 10.0) / 3.141592653589793) + q.translator->initial_quality());
      sentences->push_back(std::move(sentence));
      if (extra && !kept_vowel && !chosen) particle_alternative = true;
    }
    if (whole_input && !shorthand && !sentences->empty()) {
      // What is left unlisted, for the word choice after a pause (t9_unlisted.h).
      auto rest = std::make_shared<T9Unlisted>();
      const size_t characters = sentences->front()->code().size();
      if (characters <= kPieceCharacters) {
        rest->input = input;
        rest->before = o.t9_left_context_;
        rest->describe = Describe(q);
        for (const auto& path : paths)
          if (path.choices > 0) rest->choices[path.sentence.text()] = path.choices;
        for (const auto& item : order) {
          if (rest->sentences.size() >= kUnlisted) break;
          const auto& path = paths[item.first];
          if (path.border || path.sentence.code().size() > kPieceCharacters || displayed.count(path.sentence.text())) continue;
#ifndef T9_ALGO_ONLY_BUILD
          if (suppressed && suppressed->Contains("t9_pinyin", path.sentence.text())) continue;
#endif
          auto sentence = New<Sentence>(path.sentence);
          sentence->Offset(q.start);
          sentence->set_syllabifier(q.syllabifier);
          rest->sentences.push_back(std::move(sentence));
        }
      }
      std::lock_guard<std::mutex> lock(unlisted_mutex);
      unlisted = std::move(rest);
    }
    if (listed == paths.size() || order.empty() || sentences->empty()) return;
    // The sentences read through a tap near a border, against the one that leads without them. While typing the
    // decoder's scores decide, what each correction costs paid (t9/correction_penalty). After a pause the sentence model
    // is asked too, in a batch of their own: it must agree with a corrected sentence that is ahead, and raises one
    // that is not only with t9/border_slip_margin on top, so what is typed right stays first.
    const size_t lead = order.front().first;
    double typed_weight = paths[lead].sentence.entry().weight;
    for (size_t i = 0; i < listed; ++i) typed_weight = std::max(typed_weight, paths[i].sentence.entry().weight);
    vector<std::pair<double, size_t>> slips;
    for (size_t i = listed; i < paths.size(); ++i) {
      const string& text = paths[i].sentence.text();
      if (displayed.count(text)) continue;
#ifndef T9_ALGO_ONLY_BUILD
      if (suppressed && suppressed->Contains("t9_pinyin", text)) continue;
#endif
      slips.emplace_back(paths[i].sentence.entry().weight, i);
    }
    if (slips.empty()) return;
    auto best_first = [](const auto& a, const auto& b) { return a.first > b.first; };
    std::stable_sort(slips.begin(), slips.end(), best_first);
    const bool ahead = slips.front().first > typed_weight;
    // (Where the sentence model has no say, after a pause as while typing: by the word model's alone, with the margin.)
    bool leads = wide_slips ? slips.front().first - typed_weight > o.t9_pause_slip_margin_ : ahead;
    double lead_score = typed_weight;
    if (T9RefiningSentences() && kv && (paths[lead].kv_eligible || paths[lead].cut_short)) {
      vector<string> batch{paths[lead].sentence.text()};
      vector<std::pair<double, size_t>> scored;
      for (const auto& slip : slips)
        if (paths[slip.second].kv_eligible) { scored.push_back(slip); batch.push_back(paths[slip.second].sentence.text()); }
      vector<double> values;
      if (!scored.empty() && T9ScoreSentencesSync(o.t9_sentence_model_, kv_ctx, batch, &values) &&
          values.size() == batch.size() &&
          std::all_of(values.begin(), values.end(), [](double value) { return std::isfinite(value); })) {
        T9AddLearnedCharacters(learned_context, learned_before, batch, &values);
#if defined(CYIME_T9_WORK_COUNTERS)
        // Numbered from 100: 100 the sentence that leads, then the ones through a tap near a border.
        T9DumpSentence(input, 100, paths[lead].sentence.entry().weight, typed_weight, values[0], paths[lead].sentence);
        for (size_t j = 0; j < scored.size(); ++j)
          T9DumpSentence(input, 101 + j, scored[j].first, paths[scored[j].second].end, values[j + 1], paths[scored[j].second].sentence);
#endif
        lead_score = paths[lead].sentence.entry().weight + o.t9_sentence_weight_ * values[0];
        for (size_t j = 0; j < scored.size(); ++j) scored[j].first += o.t9_sentence_weight_ * values[j + 1];
        std::stable_sort(scored.begin(), scored.end(), best_first);
        slips.swap(scored);
        // Not one the decoder itself finds far less likely: the sentence model knows few names and terms, and 伯牙绝弦
        // typed right lost to 安娜决战, 16 behind in the decoder's scores, by more than any margin on the sum.
        const double behind = paths[lead].sentence.entry().weight - paths[slips.front().second].sentence.entry().weight;
        // (After a pause the search weighs every one by both models, and what its taps say is paid: one margin.)
        const double margin = wide_slips ? (paths[lead].cut_short && !paths[lead].still_typing ? o.t9_pause_slip_cut_margin_ : o.t9_pause_slip_margin_)
                              : ahead    ? o.t9_border_slip_ahead_
                                         : o.t9_sentence_margin_ + o.t9_border_slip_margin_;
        leads = slips.front().first - lead_score > margin &&
                (wide_slips || ahead || behind <= o.t9_border_slip_margin_) &&
                T9KeepsLearnedNames(paths[lead].sentence, paths[slips.front().second].sentence, o.t9_ngram_.get());
      }
    }
    auto make = [&](size_t index, double weight) {
      const auto& path = paths[index];
      auto sentence = New<Sentence>(path.sentence);
      sentence->Offset(q.start);
      sentence->set_syllabifier(q.syllabifier);
      sentence->set_weight(weight);
      sentence->set_quality(path.coverage + 0.1 * (0.5 + std::atan(weight / 10.0) / 3.141592653589793) + q.translator->initial_quality());
      return sentence;
    };
    // Down to `keep` sentences, the first `stay` never: from the end, past the one that led while typing (it stays on
    // top of the limit, as above; 2026-12-26 review: a slip taking the first place dropped it).
    const string typed_first = rerank_displaced ? paths[0].sentence.text() : string();
    auto give_way = [&](size_t keep, size_t stay) {
      keep = std::max(keep, stay);
      const auto kept = [&](const an<Sentence>& one) { return !typed_first.empty() && one->text() == typed_first; };
      if (sentences->size() > stay && std::any_of(sentences->begin() + stay, sentences->end(), kept)) ++keep;
      while (sentences->size() > keep) {
        size_t at = sentences->size() - 1;
        while (at >= stay && kept((*sentences)[at])) --at;
        if (at < stay) break;
        sentences->erase(sentences->begin() + at);
      }
    };
    if (leads) {
      // What was typed follows, one place away at most, in the number of sentences usually shown.
      const double weight = sentences->front()->weight();
      // The one that led while typing, put back by the pause (rerank_displaced, above), stays: one behind it gives way.
      if (o.t9_display_sentences_) give_way(o.t9_display_sentences_ - 1, 1);
      sentences->push_front(make(slips.front().second, weight + 1e-3));
    } else if (wide_slips && slips.front().first > lead_score && o.t9_display_sentences_ != 1) {
      // Both models prefer it, not by enough to take the first place from the keys as typed: right behind that one,
      // before the second sentence they read as.
      sentences->insert(sentences->begin() + 1, make(slips.front().second, sentences->front()->weight() - 5e-4));
    } else if (sentences->size() == 1 && o.t9_display_sentences_ != 1 && total >= o.t9_more_sentences_min_keys_ &&
               lead_score - slips.front().first <= o.t9_border_slip_margin_) {
      // Only where a place for a second sentence is left; no sentence read as typed gives way.
      sentences->push_back(make(slips.front().second, sentences->front()->weight() - 1e-3));
    }
  };
  string cache_key = q.input + "#" + std::to_string(q.start) +
                     "#" + std::to_string(q.end_of_input) + (searching ? "#search" : "") + (q.every_initial ? "#initials" : "") +
                     // A reading chosen on the rail is read without 模糊音, the same letters flicked with it.
                     (o.t9_rail_choice_.empty() ? "" : "#rail" + o.t9_rail_choice_);
  // Taps near a border read otherwise (cyime_touch); the places are those of the whole input, this one's start included.
  if (q.enable_correction)
    for (const auto& tap : wide_slips ? o.t9_pause_taps_ : o.t9_border_taps_)
      if (tap.first >= q.start && tap.first < q.start + q.input.size())
        cache_key += "#" + std::to_string(tap.first) + tap.second;
  if (o.t9_decoded_cache_ && !shorthand && (!q.enable_correction || o.t9_cache_with_correction_) &&
      !q.translator->strict_spelling()) {
    auto& owned = q.translator->t9_joint_cache;
    if (!owned) owned = New<T9JointCache>();
    cache = owned.get();
    const auto revision = T9UserDictionaryRevision().load(std::memory_order_relaxed);
    const auto tick = user_dict ? user_dict->tick() : 0;
    auto* prism = dict->prism().get();
    T9JointCache::Options options{o.t9_source_budget_, o.t9_pool_budget_, o.t9_dictionary_beam_,
        o.t9_sentence_beam_, o.t9_result_budget_, o.t9_spelling_penalty_, o.t9_word_penalty_,
        o.t9_sentence_weight_, o.t9_sentence_model_, q.translator->enable_completion(),
        q.translator->enable_word_completion(), q.translator->complete_short_prefix(),
        o.t9_ngram_.get(), o.t9_ngram_user_weight_, o.t9_ngram_sentence_start_, o.t9_ngram_eos_weight_,
        o.t9_ngram_merge_segmentations_, o.t9_ngram_dictionary_prior_, o.t9_ngram_user_input_weight_,
        o.t9_whole_word_weight_margin_, o.t9_whole_word_pieces_margin_, o.t9_whole_word_sum_margin_,
        o.t9_sentence_margin_, o.t9_sentence_min_syllables_,
        o.t9_sentence_max_candidates_, o.t9_sentence_reorder_all_, o.t9_sentence_use_context_};
    if (cache->dict_checksum != prism->dict_file_checksum() ||
        cache->schema_checksum != prism->schema_file_checksum() ||
        cache->user_revision != revision || cache->user_tick != tick ||
        cache->user_dict != user_dict || cache->preceding != cache_context ||
        cache->blacklist != q.translator->blacklist() || cache->options != options) {
      cache->results.Clear();
      cache->frames.clear(); cache->frame_bytes = 0;
      cache->dict_checksum = prism->dict_file_checksum();
      cache->schema_checksum = prism->schema_file_checksum();
      cache->user_revision = revision;
      cache->user_tick = tick;
      cache->user_dict = user_dict;
      cache->preceding = cache_context;
      cache->blacklist = q.translator->blacklist();
      cache->options = std::move(options);
    }
    if (const auto* paths = slip_sentences ? nullptr : cache->results.Find(cache_key)) {
      T9_WORK_COUNT(joint_cache_hits);
      for (const auto& path : *paths) if (path.searched) searched.sentences.push_back(path.sentence.text());
      restore(*paths);
      return !sentences->empty();
    }
  }
  // Compare actual post-pruning graph rows, not just an assumed unchanged
  // digit prefix. A new key can change abbreviation pruning much earlier.
  auto sameRow = [](const EndVertexMap& a, const EndVertexMap& b) {
    if (a.size() != b.size()) return false;
    auto x = a.begin(); auto y = b.begin();
    for (; x != a.end(); ++x, ++y) {
      if (x->first != y->first || x->second.size() != y->second.size()) return false;
      auto u = x->second.begin(); auto v = y->second.begin();
      for (; u != x->second.end(); ++u, ++v) {
        const auto& p = u->second; const auto& q = v->second;
        if (u->first != v->first || p.type != q.type || p.end_pos != q.end_pos ||
            p.credibility != q.credibility || p.is_correction != q.is_correction ||
            p.tips != q.tips || p.ambiguous_source_positions != q.ambiguous_source_positions) return false;
      }
    }
    return true;
  };
  // Pruning may alternate between two valid graph shapes as a syllable
  // completes. Keep bounded recent shapes instead of losing the stable prefix
  // every other key. Selection uses exact graph rows, never a digit heuristic.
  const T9JointFrame* previous = nullptr;
  size_t best_prefix = 0;
  // (The search needs the words of every place, which the frames of long input no longer hold.)
  if (cache && !searching) for (const auto& frame : cache->frames) {
    if (frame.total >= total) continue;
    size_t prefix = frame.total;
    for (const auto& row : syllables.edges) {
      auto old = frame.edges.find(row.first);
      if (old == frame.edges.end() || !sameRow(row.second, old->second)) { prefix = std::min(prefix, row.first); break; }
    }
    for (const auto& old : frame.edges) if (!syllables.edges.count(old.first)) { prefix = std::min(prefix, old.first); break; }
    if (!previous || prefix > best_prefix) { previous = &frame; best_prefix = prefix; }
  }
  set<size_t> dirty;
  if (previous) {
    T9_WORK_COUNT(joint_frame_reuse);
    for (const auto& row : syllables.edges) {
      auto old = previous->edges.find(row.first);
      if (old == previous->edges.end() || !sameRow(row.second, old->second)) dirty.insert(row.first);
    }
    for (const auto& old : previous->edges)
      if (!syllables.edges.count(old.first)) dirty.insert(old.first);
    if (previous->total != total) dirty.insert(std::min(previous->total, total));
  }
  auto reusable = [&](int origin, const map<int, size_t>& reach) {
    const auto old = reach.find(origin);
    const auto changed = dirty.lower_bound(origin);
    return old != reach.end() && (changed == dirty.end() || *changed > old->second);
  };
  const size_t stable = previous && previous->total > 0
      ? std::min(previous->total - 1, dirty.empty() ? previous->total - 1 : *dirty.begin()) : 0;
  WordGraph graph, system;
  map<int, size_t> system_reach, user_reach, omitted_end;
  map<int, DictEntryList> learned_whole;
  DictEntryList tentative;
  vector<size_t> starts;
  for (const auto& row : syllables.edges) {
    const bool needs_evicted_edges = previous && previous->omitted_end.count(row.first) &&
        previous->omitted_end.at(row.first) > stable;
    if (previous && !needs_evicted_edges && reusable(row.first, previous->system_reach) && reusable(row.first, previous->user_reach)) {
      if (previous->omitted_end.count(row.first)) omitted_end[row.first] = previous->omitted_end.at(row.first);
      const auto found = previous->merged.find(row.first);
      if (found != previous->merged.end()) graph[row.first] = found->second;
      system_reach[row.first] = previous->system_reach.at(row.first);
      user_reach[row.first] = previous->user_reach.at(row.first);
      if (row.first == 0) learned_whole = previous->learned_whole;
      T9_WORK_COUNT(joint_origins_reused);
    } else { starts.push_back(row.first); system_reach[row.first] = row.first; }
  }
  T9_WORK_ADD(joint_origins_queried, starts.size());
  // A start is looked up again when its words reached the changed tail, but its words that end at or before the
  // stable boundary cover only syllable rows the previous frame had (every changed row is at or after the
  // boundary), and this key extends no line into them. Building those entries again was most of a key's
  // dictionary work on a long input (2026-11-26: 55-60 buckets merged a key, about 20 of them used). They are
  // taken from the previous frame instead; one that frame had already dropped (omitted_end) stays dropped.
  // 0 = build it, 1 = the previous frame holds it, 2 = dropped there.
  auto carried = [&](int start, int end) {
    if (!previous || static_cast<size_t>(end) > stable) return 0;
    const auto row = previous->merged.find(start);
    if (row != previous->merged.end() && row->second.count(end)) return 1;
    const auto omitted = previous->omitted_end.find(start);
    return omitted != previous->omitted_end.end() && static_cast<size_t>(end) <= omitted->second ? 2 : 0;
  };
  {
    T9LookupScope scope(&system_reach);
    // The dictionary does not build the chunks of those words either (skip_end): with a previous frame every
    // end at or before the stable boundary is carried or was dropped, never built here.
    auto buckets = dict->LookupAll(syllables, starts, &q.translator->blacklist(), false, 0, o.t9_dictionary_beam_,
                                   nine_keys, previous ? stable : 0);
    for (auto& start : buckets)
      T9Collect(system[start.first], start.second, o.t9_source_budget_,
                [&](int end) { return carried(static_cast<int>(start.first), end) == 0; },
                [&](int end, const DictEntry& entry) { return q.TonesAllow(start.first, static_cast<size_t>(end), entry); });
  }
  // One revision check and one cursor of the user dictionary for all the starts of this key.
  UserDictionary::Batch user_batch(user_dict);
  for (const auto start : starts) {
    map<int, DictEntryList> user;
    user_reach[start] = start;
    if (user_dict) {
      T9LookupScope scope(&user_reach); T9OriginScope origin(start);
      // The first start keeps every end: learned_whole below reads the user's words of all of them.
      T9Collect(user, user_dict->Lookup(syllables, start, 0), o.t9_source_budget_,
                [&](int end) { return start == 0 || carried(static_cast<int>(start), end) == 0; },
                [&](int end, const DictEntry& entry) { return q.TonesAllow(start, static_cast<size_t>(end), entry); });
    }
    // Keep what the user committed from the first key on: the merge below may keep the system entry of a
    // learned word, and the ordering of whole-input words reads the user's own evidence from here.
    // Nor what was just deleted here (T9SetTextRemoved), learned as it went in; a whole sentence is not read as one word
    // of the user's this time.
    const string deleted = start == 0 && q.translator ? T9TextRemovedAt(q.translator->LearnedBefore(q.start)) : string();
    if (!deleted.empty())
      for (auto& end : user)
        end.second.erase(std::remove_if(end.second.begin(), end.second.end(), [&](const auto& entry) {
          return entry && entry->text == deleted && entry->code.size() >= 4; }), end.second.end());
    if (start == 0 && o.t9_ngram_user_input_weight_ > 0) {
      for (const auto& end : user)
        for (const auto& entry : end.second)
          // (Not one the keys spell only through slips after a pause: it would stand for the whole input, which the
          // sentence model then leaves alone.)
          if (entry && entry->commit_count > 0 && (deleted.empty() || entry->text != deleted) &&
              (!wide_slips || T9ReadsUncorrected(syllables, entry->code, 0, start, static_cast<size_t>(end.first))))
            learned_whole[end.first].push_back(entry);
    }
    // Compare *dictionary* weights before the merge replaces one of the two
    // copies with the user's recency weight. Never rewrite the user record.
    // Only a complete nine-key input is ambiguous here, not a spelling in letters,
    // a prefix inside a sentence, or a personal word absent from the dictionary.
    // (With evidence one pick moves a word by one pick among the words of the keys: nothing to hold back.)
    if (!evidence_of_keys && start == 0 && learned_whole.count(total) && nine_keys) {
      const auto whole = system[start].find(static_cast<int>(total));
      if (whole != system[start].end()) {
        for (const auto& pick : learned_whole.at(total)) {
          if (pick->commit_count != 1 || pick->code.empty() || pick->code.size() > 2 ||
              pick->quality_len + 1e-9 < total || pick->IsPredictiveMatch()) continue;
          double own = -std::numeric_limits<double>::infinity(), best = own;
          for (const auto& word : whole->second) {
            if (word->code.size() != pick->code.size() || word->IsPredictiveMatch() ||
                word->quality_len + 1e-9 < total || !std::isfinite(word->weight)) continue;
            if (word->text == pick->text && word->code == pick->code) own = std::max(own, word->weight);
            else if (word->text != pick->text) best = std::max(best, word->weight);
          }
          // A single pick should still promote close alternatives (指导 / 知道).
          // Require a second pick only across a large frequency gap (葑 / 等).
          if (std::isfinite(own) && best - own > std::log(20.0)) tentative.push_back(pick);
        }
      }
    }
    auto merged = std::move(system[start]);
    for (const auto& end : merged) T9_WORK_ADD(system_entries, end.second.size());
    // With evidence his words come on top of the dictionary's (T9MergeAroundPicked): the dictionary's words of a span
    // are chosen here as they are without a user dictionary, before his are added, so that no word a new user can
    // type is out of reach after learning.
    const bool picked_on_top = evidence && o.t9_prefer_user_entries_;
    // What the user picked: a word chosen by hand counts its commits; a word that only came inside a committed
    // sentence (14 keys: 0.1 a word, commit_count 0) has its picks in `evidence` and its weight raised all the same.
    const auto picked_entry = [picked_on_top](const an<DictEntry>& entry) {
      return entry && (entry->commit_count > 0 || (picked_on_top && entry->evidence > 0));
    };
    if (picked_on_top) for (auto& end : merged) T9MergeEntries(end.second, o.t9_pool_budget_);
    for (const auto& end : user) {
      if (carried(static_cast<int>(start), end.first) != 0) continue;
      T9_WORK_ADD(user_entries_collected, end.second.size());
      auto& entries = merged[end.first];
      entries.insert(entries.end(), end.second.begin(), end.second.end());
    }
    if (o.t9_prefer_user_entries_) {
      // A learned word and the same system word share text and code; the merge keeps the higher
      // dictionary weight and would drop the user entry, so the user layer never applied.
      for (auto& end : merged) {
        auto& list = end.second;
        // Copy the learned identities first: remove_if moves elements while it runs, so the
        // predicate must not read the list itself (it saw moved-from null entries and crashed).
        vector<std::pair<string, Code>> learned;
        for (const auto& entry : list)
          if (picked_entry(entry)) learned.emplace_back(entry->text, entry->code);
        if (learned.empty()) continue;
        list.erase(std::remove_if(list.begin(), list.end(), [&](const an<DictEntry>& entry) {
          return entry && !picked_entry(entry) &&
                 std::any_of(learned.begin(), learned.end(), [&](const auto& other) {
                   return other.first == entry->text && other.second == entry->code;
                 });
        }), list.end());
      }
    }
    for (auto& end : merged) {
      T9_WORK_COUNT(merge_calls); T9_WORK_ADD(merge_entries_in, end.second.size());
      if (picked_on_top) {
        T9MergeAroundPicked(end.second, o.t9_pool_budget_, picked_entry);
      } else {
        DictEntryList learned;
        if (o.t9_prefer_user_entries_)
          for (const auto& entry : end.second) if (entry->commit_count > 0) learned.push_back(entry);
        T9MergeEntries(end.second, o.t9_pool_budget_);
        // Learned words survive the pool budget: their user-dictionary weight is on another scale.
        for (const auto& entry : learned)
          if (std::find(end.second.begin(), end.second.end(), entry) == end.second.end()) end.second.push_back(entry);
      }
      if (evidence) T9OrderLearnedForLines(end.second, o.t9_learned_evidence_share_);
      T9_WORK_ADD(merge_entries_out, end.second.size());
      graph[start][end.first] = std::move(end.second);
    }
    if (previous) {
      const auto row = previous->merged.find(static_cast<int>(start));
      if (row != previous->merged.end())
        for (const auto& end : row->second)
          if (static_cast<size_t>(end.first) <= stable) graph[start].emplace(end.first, end.second);
      const auto omitted = previous->omitted_end.find(static_cast<int>(start));
      if (omitted != previous->omitted_end.end())
        omitted_end[static_cast<int>(start)] =
            std::max(omitted_end[static_cast<int>(start)], std::min(omitted->second, stable));
    }
  }
  // Whole-input dictionary phrases bypass the prefix beam (26-key initials: the beam ranks prefixes by
  // single-character weight and can drop 化妆品 for hzp before the word model sees it).
  if (o.t9_whole_input_phrases_ > 0) {
    auto whole = dict->Lookup(syllables, 0, &q.translator->blacklist(), false, 0.0, 0, false, false);
    if (whole) {
      auto bucket = whole->find(static_cast<int>(total));
      if (bucket != whole->end()) {
        auto& list = graph[0][static_cast<int>(total)];
        for (size_t n = 0; n < o.t9_whole_input_phrases_ && !bucket->second.exhausted(); ++n) {
          auto entry = bucket->second.Peek();
          if (!entry->IsPredictiveMatch() && q.TonesAllow(0, total, *entry) &&
              std::none_of(list.begin(), list.end(), [&](const an<DictEntry>& x) { return x->text == entry->text; }))
            list.push_back(entry);
          bucket->second.Next();
        }
      }
    }
  }
  if (shorthand && T9KeyCame()) return false;
  // Only the words people type by their initials, and what each costs.
  std::unordered_map<const DictEntry*, double> shorthand_cost;
  if (shorthand) {
    // The last key is a syllable by itself, too (14 keys: the A of 啊, and of 是, 谁).
    const auto last = syllables.edges.find(total - 1);
    const bool ends_in_full = last != syllables.edges.end() && last->second.count(total) &&
        std::any_of(last->second.at(total).begin(), last->second.at(total).end(), [](const auto& spelling) {
          return spelling.second.type < kAbbreviation && !spelling.second.is_correction; });
    for (auto& start : graph)
      for (auto& end : start.second) {
        auto& list = end.second;
        size_t full = 0, initials = 0;
        list.erase(std::remove_if(list.begin(), list.end(), [&](const an<DictEntry>& entry) {
          const int how = HowTyped(syllables, entry->code, static_cast<size_t>(start.first), static_cast<size_t>(end.first));
          if (how == 1) return ++full > kFullWords;
          if (how && initials >= kShorthandWords) return true;
          if (how == 2 && entry->code.size() > 1) {
            // The same keys are a syllable typed in full, too (14 keys: na and 不是): that is what they mostly are.
            shorthand_cost[entry.get()] = shorthand->word + (full ? shorthand->rival : 0.0); ++initials; return false;
          }
          if (how >= 2 && static_cast<size_t>(end.first) == total) {
            shorthand_cost[entry.get()] = shorthand->tail + (ends_in_full ? shorthand->rival : 0.0); ++initials; return false;
          }
          return true;
        }), list.end());
      }
  }
  map<size_t, vector<an<T9Line>>> states;
  if (previous) for (const auto& state : previous->states) if (state.first <= stable) states.insert(state);
  if (states.empty()) {
    auto root = New<T9Line>();
    // Committed text before the composition ("\x1e" + text from the app; absent = unknown):
    // its last two model words are the first word's history. Nothing or a non-Han character
    // right before the composition is a sentence start, as for the training Han runs; so is a number (its mark,
    // number_before.h): with the numeral as another root beside it 900 public phrases after a number came out 597
    // against 612, and 611 to 614 with that root 1 to 3 ln behind.
    if (o.t9_ngram_ && !o.t9_left_context_.empty() && o.t9_left_context_[0] == '\x1e') {
      const string text = o.t9_left_context_.substr(1);
      auto run = text.end();
      size_t chars = 0;
      bool bounded = false;
      while (chars < 16) {
        if (run == text.begin()) break;
        auto at = run;
        const uint32_t c = cyime::SafePrior(at, text.begin());
        if (!((c >= 0x3400 && c <= 0x4DBF) || (c >= 0x4E00 && c <= 0x9FFF) || c == 0x3007)) { bounded = true; break; }
        run = at; ++chars;
      }
      if (!chars) {
        root->lm_id = o.t9_ngram_->Bos();
      } else {
        vector<int32_t> parts;
        o.t9_ngram_->Decompose(string(run, text.end()), &parts);
        root->lm_id = parts.back();
        root->lm_prev = parts.size() >= 2 ? parts[parts.size() - 2]
                                          : bounded ? o.t9_ngram_->Bos() : ::T9NgramModel::kUnseen;
        if (root->lm_id == ::T9NgramModel::kUnseen) root->lm_prev = ::T9NgramModel::kUnseen;
      }
    }
    states[0].push_back(root);
  }
  // Model word of each entry; an entry the corpus never contained is kept as its parts,
  // so a long unseen entry never wins by paying a single unseen-word cost.
  // typo: the entry's own words contain a t9/ngram_typo_bigrams pair (a learned 觉的); typo_follow: its first word
  // is the second word of such a pair (的), so only those entries look at the pair list while scoring.
  struct T9LmEntry {
    int32_t id; vector<int32_t> parts; double reading = 0; bool particle = false;
    bool typo = false, typo_follow = false;
    // What the picks of a learned word add to the model's score of it (learned_evidence.h, 3.): the same for every
    // line the word extends, so it is worked out once for the word and not for each of them.
    double learned = 0;
    // ln P(the word | a given name stands here) (person_names.h); -inf for a word that is none.
    double given = cyime::PersonNames::Never();
    // The surname of a name the user has picked before (杨志刚 learned whole); kUnseen for any other word.
    int32_t known_by = ::T9NgramModel::kUnseen;
  };
  // A given name after a surname (心怡 after 张), whatever the model has seen of the two.
  const cyime::PersonNames* const names = o.t9_ngram_ ? o.t9_ngram_->Names() : nullptr;
  std::unordered_map<const DictEntry*, T9LmEntry> lm_entries;
  // lm_entries goes by the address: words weighed for the search of edits and not taken stay alive as long as it does.
  vector<an<DictEntry>> weighed_edits;
  auto lm_entry_of = [&](const an<DictEntry>& entry) -> const T9LmEntry& {
    const auto found = lm_entries.find(entry.get());
    if (found != lm_entries.end()) return found->second;
    T9LmEntry lm{o.t9_ngram_->Id(entry->text), {}};
    if (lm.id == ::T9NgramModel::kUnseen) o.t9_ngram_->Decompose(entry->text, &lm.parts);
    if (const auto* typos = o.t9_ngram_typo_bigrams_.get()) {
      const int32_t head = lm.parts.empty() ? lm.id : lm.parts.front();
      for (const auto& pair : *typos) if (pair.second == head) lm.typo_follow = true;
      for (size_t k = 1; k < lm.parts.size(); ++k)
        if (::T9NgramModel::HasPair(*typos, lm.parts[k - 1], lm.parts[k])) lm.typo = true;
    }
    if (names) lm.given = names->Given(entry->text);
    if (names && entry->commit_count > 0 && lm.id == ::T9NgramModel::kUnseen) lm.known_by = names->PersonsSurname(entry->text);
    lm.particle = o.t9_final_particles_ && o.t9_final_particles_->count(entry->text);
    if (evidence && lm.parts.empty() && entry->evidence_bonus > 0)
      lm.learned = o.t9_learned_evidence_share_ * cyime::LearnedTextBonus(
          entry->evidence_bonus, entry->evidence / user_dict->evidence_prior(),
          o.t9_ngram_->LogProb(::T9NgramModel::kUnseen, lm.id));
    if (o.t9_readings_) {
      const auto readings = o.t9_readings_->find(entry->text);
      vector<string> spelling;
      if (readings != o.t9_readings_->end() && dict->Decode(entry->code, &spelling)) {
        const string code = boost::algorithm::join(spelling, " ");
        for (const auto& reading : readings->second)
          if (reading.first == code) lm.reading = reading.second;
      }
    }
    return lm_entries.emplace(entry.get(), std::move(lm)).first->second;
  };
  auto better = [](const an<T9Line>& a, const an<T9Line>& b) {
    if (a->score + a->ahead != b->score + b->ahead) return a->score + a->ahead > b->score + b->ahead;
    if (a->prior != b->prior) return a->prior > b->prior;
    if (a->text != b->text) return a->text < b->text;
    return a->code < b->code;
  };
  map<SyllableId, std::pair<size_t, size_t>> tail_syllables;  // completion syllable → digits typed, digits still to type
  // Extends the lines of states by the words of a graph into out (the main pass: out is states itself).
  // tail: words ending in a syllable the last digits only begin (see the tail pass below), from at most
  // tail_lines lines of each start.
  // t9/fuzzy_initial_penalty: the syllables read through a fuzzy initial. There are none unless 模糊音 is on for the
  // digits, and then the words are looked at only over spans that hold one, once per word (2026-11-30: looking at
  // every word for every line cost each nine-key user 10% more time a key).
  vector<std::pair<size_t, size_t>> fuzzy_initial_edges;
  if (o.t9_fuzzy_initial_penalty_ > 0)
    for (const auto& from : syllables.edges)
      for (const auto& to : from.second)
        if (std::any_of(to.second.begin(), to.second.end(),
                        [](const auto& spelling) { return T9FuzzyInitialSpelling(spelling.second); }))
          fuzzy_initial_edges.emplace_back(from.first, to.first);
  // Spans of corrected syllables (九键打字时纠错 on): only a word over one of them can be a correction.
  vector<std::pair<size_t, size_t>> correction_edges;
  if (q.enable_correction)
    for (const auto& from : syllables.edges)
      for (const auto& to : from.second)
        if (std::any_of(to.second.begin(), to.second.end(), [](const auto& spelling) { return spelling.second.is_correction; }))
          correction_edges.emplace_back(from.first, to.first);
  // Lines through a correction keep a few places of their own beside the beam (and beside the finished sentences
  // handed on), so they never push a typed line out: with 九键打字时纠错 on the typed lines are the ones it would
  // have without corrections. Sharing the beam, corrected lines took the places of typed ones that the later
  // ranking would have chosen (我发不了呢 came out 我打不了呢, 自带的 这次的: other readings of the same keys).
  // For `slip_sentences` they get more places: there they are what is asked for, several slips to a sentence.
  const size_t kCorrectedLines = slip_sentences ? 16 : 6;
  // Corrected words a line is extended with at each span, the first by dictionary order: every corrected word was
  // scored after every line, half the work of a key with 九键打字时纠错 on, for few slips read back.
  constexpr int kCorrectedWordsPerSpan = 4;
  constexpr size_t kCorrectedSentences = 3;
  // (With the wider taps of a pause they are all there is to go by: none is told apart.)
  const double kBorderCost = wide_slips ? std::numeric_limits<double>::infinity() : 3.0;
  // What a word read through a correction pays (t9/pause_slip_charge; t9/correction_penalty while typing).
  const auto slip_charge = [&](double cost) {
    return wide_slips ? o.t9_pause_slip_charge_ + o.t9_pause_slip_weight_ * cost
                      : std::max(0.0, -o.t9_correction_penalty_ - 4.605170185988091) + cost;
  };
  // What T9RescoreSentences will take from a line of `slip_sentences` beside its score (t9/touch_joint_weight,
  // t9/touch_joint_slip): the search weighs them as they will be weighed.
  const auto unpaid = [&](int slips, double cost) {
    return slip_sentences ? o.t9_touch_joint_slip_ * slips + (o.t9_touch_joint_weight_ - 1.0) * cost : 0.0;
  };
  // All of it: what a line lost to its slips, in the search.
  const auto paid_for_slips = [&](int slips, double cost) {
    return slip_sentences ? cost + unpaid(slips, cost) : slips * slip_charge(0) + (slip_charge(cost) - slip_charge(0));
  };
  // The search through every tap (wide_slips) tries more corrected words at each span, and hands on more sentences.
  constexpr int kSearchedWordsPerSpan = 8;
  constexpr size_t kSearchedSlips = 8;
  constexpr size_t kHalfwayLines = 4;
  // Well under ln 100, where the keyboard caps the cost and the point stops telling a slip from a key aimed at wrongly.
  bool correction_quota = !correction_edges.empty();
  // The graph the words of a search are read over (search_edits has one of its own).
  const SyllableGraph* reading = &syllables;
  // Its words read through a key left out, one too many or two in the wrong order: a sentence has at most two of them.
  // What each costs, and which part it reads of a pair swapped across two syllables (T9CrossedPart; 0: another edit).
  struct EditRead { double cost; int part; };
  std::unordered_map<const DictEntry*, EditRead> edits;
  constexpr int kEditsToASentence = 2;
  SyllableGraph edited, crossed;
  // Resolve the sparse set of matches once per input, outside the beam.
  // Held for the whole decode: [domain] points into it.
  std::shared_ptr<const DomainPairIndex> domain_index;
  vector<std::pair<size_t, const DomainPair*>> domain;
  if (o.t9_joint_ && total >= 6 && nine_keys) {
    domain_index = LoadDomainPairs();
    for (size_t end = std::max<size_t>(6, stable + 1); domain_index && end <= total; ++end) {
      const auto* pairs = DomainPairsEndingAt(*domain_index, input, end);
      if (!pairs || learned_whole.count(end)) continue;
      for (const auto& pair : *pairs) {
        const auto n = pair.digits.size();
        if (n <= end && input.compare(end - n, n, pair.digits) == 0)
          domain.emplace_back(end, &pair);
      }
    }
  }
  // `search` (t9/search_lines): from the lines of `out` itself, each place weighed by the sentence model before its lines
  // are extended (every line into a place comes from an earlier one, so they are all there by then).
  // How much a sentence through each place loses at least, by the frequencies of its words alone.
  vector<double> detour;
  struct SearchWidth {
    double detour;  // places further off are left out
    double far;     // lines this far behind the best one of their place are not read,
    double near;    // and once read these are not extended
    size_t tried, lines;
  };
  SearchWidth width{7.0, 13.0, 9.0, static_cast<size_t>(o.t9_search_tried_), static_cast<size_t>(o.t9_search_lines_)};
  auto weigh_searched = [&](vector<an<T9Line>>& lines) {
    const auto rank = [](const an<T9Line>& line) { return line->score + line->ahead; };
    const auto within = [&](double most) {
      const double best = rank(lines.front());
      size_t near = 1;
      while (near < lines.size() && best - rank(lines[near]) <= most) ++near;
      lines.resize(near);
    };
    if (lines.empty()) return;
    within(width.far);
    vector<string> texts;
    for (const auto& line : lines) texts.push_back(line->text);
    vector<double> values;
    if (!T9ScoreBeginnings(o.t9_sentence_model_, kv_ctx, texts, &values)) { search_failed = true; return; }
    T9AddLearnedCharacters(learned_context, learned_before, texts, &values);
    size_t kept = 0;
    for (size_t i = 0; i < lines.size(); ++i) {
      if (!std::isfinite(values[i])) continue;
      lines[i]->neural = values[i];
      lines[i]->ahead = o.t9_sentence_weight_ * values[i] - unpaid(lines[i]->slips, lines[i]->slip_cost);
      lines[kept++] = lines[i];
    }
    lines.resize(kept);
    std::stable_sort(lines.begin(), lines.end(), better);
    if (!lines.empty()) within(width.near);
  };
  auto extend = [&](const WordGraph& words, map<size_t, vector<an<T9Line>>>& out, bool tail, size_t tail_lines,
                    bool search = false, bool slips = false) {
  auto& from_states = search ? out : states;
  const size_t beam = search ? width.tried : o.t9_sentence_beam_;
  for (const auto& start : words) {
    const auto found = from_states.find(start.first);
    if (found == from_states.end()) continue;
    if (search && start.first > 0) {
      // A line halfway through a swapped pair has paid for all of it and has only one word to show for it: weighed by
      // itself, with places of its own.
      vector<an<T9Line>> halfway;
      if (!edits.empty()) {
        const auto typed = std::stable_partition(found->second.begin(), found->second.end(),
                                                 [](const an<T9Line>& line) { return !line->halfway; });
        halfway.assign(typed, found->second.end());
        found->second.erase(typed, found->second.end());
        weigh_searched(halfway);
        if (search_failed) return;
        if (halfway.size() > kHalfwayLines) halfway.resize(kHalfwayLines);
      }
      weigh_searched(found->second);
      if (search_failed) return;
      if (shorthand) {
        size_t kept[2] = {0, 0};
        found->second.erase(std::remove_if(found->second.begin(), found->second.end(), [&](const an<T9Line>& line) {
          return ++kept[line->shorthand] > (line->shorthand ? width.lines : (width.lines + 1) / 2); }), found->second.end());
      } else if (found->second.size() > width.lines) found->second.resize(width.lines);
      found->second.insert(found->second.end(), halfway.begin(), halfway.end());
    }
    for (const auto& end : start.second) {
      if (end.first <= start.first || static_cast<size_t>(end.first) > total || static_cast<size_t>(end.first) <= stable) continue;
      if (search && detour[static_cast<size_t>(end.first)] > width.detour) continue;
      auto& target = out[end.first];
      vector<int> fuzzy_initials;
      if (std::any_of(fuzzy_initial_edges.begin(), fuzzy_initial_edges.end(), [&](const auto& edge) {
            return edge.first >= static_cast<size_t>(start.first) && edge.second <= static_cast<size_t>(end.first);
          })) {
        fuzzy_initials.reserve(end.second.size());
        for (const auto& entry : end.second)
          fuzzy_initials.push_back(T9FuzzyInitials(*reading, entry->code, 0, static_cast<size_t>(start.first),
                                                   static_cast<size_t>(end.first)));
      }
      // Whether each word reads its span only through a corrected syllable: the same for every line it extends, and a
      // search of the syllable graph each time (nine keys with correction on: about a third of each key's time).
      // A word over a corrected span counts as corrected unless it also reads the span without a correction
      // (not ScriptSyllabifier::IsCorrection: it follows the first path it finds, so 发个 over 3243 could pass through a
      // corrected edge and pay as a slip while typed exactly, and 大哥 came first).
      vector<char> corrected;
      vector<double> corrected_cost;
      if (q.enable_correction) {
        const bool over_correction = std::any_of(correction_edges.begin(), correction_edges.end(), [&](const auto& edge) {
          return edge.first >= static_cast<size_t>(start.first) && edge.second <= static_cast<size_t>(end.first);
        });
        corrected.reserve(end.second.size());
        for (const auto& entry : end.second)
          corrected.push_back((!edits.empty() && edits.count(entry.get())) ||
                              (over_correction && !T9ReadsUncorrected(*reading, entry->code, 0,
                                  static_cast<size_t>(start.first), static_cast<size_t>(end.first))) ? 1 : 0);
        corrected_cost.assign(corrected.size(), 0.0);
        for (size_t i = 0; i < corrected.size(); ++i) {
          if (!corrected[i]) continue;
          if (!edits.empty()) {
            const auto edit = edits.find(end.second[i].get());
            if (edit != edits.end()) { corrected_cost[i] = edit->second.cost; continue; }
          }
          const double cost = T9CorrectionCost(*reading, end.second[i]->code, static_cast<size_t>(start.first),
                                               static_cast<size_t>(end.first));
          corrected_cost[i] = std::isfinite(cost) ? cost : 4.605170185988091;
        }
        // 2: a corrected word past kCorrectedWordsPerSpan, not tried.
        int kept = 0;
        for (size_t i = 0; i < corrected.size(); ++i)
          if (corrected[i] && !edits.count(end.second[i].get()) &&
              ++kept > (slips ? kSearchedWordsPerSpan : kCorrectedWordsPerSpan)) corrected[i] = 2;
      }
      size_t used = 0, used_corrected = 0;
      for (const auto& previous : found->second) {
        if (tail) {
          if (!previous->corrected && used++ >= tail_lines) { if (correction_quota) continue; break; }
          if (previous->corrected && used_corrected++ >= std::min(tail_lines, kCorrectedLines)) continue;
        }
        // The places a word after this line stands at, the same for every word tried after it.
        const auto learned_at = learned_context ? learned_context->At(learned_before + previous->text)
                                                : cyime::LearnedContext::Where();
        for (const auto& entry : end.second) {
          if (entry->IsPredictiveMatch()) continue;
          if (!corrected.empty() && corrected[static_cast<size_t>(&entry - end.second.data())] == 2) continue;
          const auto edit_read = edits.empty() ? edits.end() : edits.find(entry.get());
          const bool edit = edit_read != edits.end();
          const int part = edit ? edit_read->second.part : 0;
          if (previous->halfway != (part == 3) || (edit && part != 3 && previous->edited >= kEditsToASentence)) continue;
          // Slips have their own rules (restore, T9RescoreSentences); the search reads the keys as they were typed.
          if (search && !slips && !corrected.empty() && corrected[static_cast<size_t>(&entry - end.second.data())]) continue;
          T9_WORK_COUNT(beam_evaluations);
          double score = previous->score;
          double placed = previous->placed;
          double picked = previous->picked;
          int32_t lm_id = ::T9NgramModel::kUnseen, lm_prev = ::T9NgramModel::kUnseen;
          if (o.t9_ngram_) {
            // One weight scale: ln P(word | previous words) from one set of corpus counts
            // replaces the dictionary weight, the grammar and the per-word penalty.
            T9_WORK_COUNT(ngram_lookups);
            // The root carries a history only when the committed text before it is known.
            const bool first = !previous->entry && previous->lm_id == ::T9NgramModel::kUnseen;
            const auto& lm = lm_entry_of(entry);
            // A phrase spelling a corpus misspelling (觉的; t9/ngram_typo_bigrams), from the dictionary or learned
            // fewer than three times (most likely picked once because it came first), gets neither the dictionary
            // prior nor the user layer, which lifted a once-picked 觉的 over 觉得 by its user-dictionary weight.
            constexpr int kTypoLearnedMinCommits = 3;
            const bool typo_unconfirmed = lm.typo && entry->commit_count < kTypoLearnedMinCommits;
            double lp;
            if (!lm.parts.empty()) {
              lp = o.t9_ngram_->Chain(previous->lm_prev, previous->lm_id, first, o.t9_ngram_sentence_start_,
                                    lm.parts, &lm_prev, &lm_id,
                                    lm.typo || lm.typo_follow ? o.t9_ngram_typo_bigrams_.get() : nullptr);
              // With t9/learned_evidence_prior a learned word's weight inside a sentence is the dictionary's with
              // its picks added (DictEntry::sentence_weight), read here like any dictionary weight.
              const double word_weight = evidence && entry->evidence > 0 ? entry->sentence_weight : entry->weight;
              if (o.t9_ngram_dictionary_prior_ > 0 && std::isfinite(word_weight) && !typo_unconfirmed) {
                // A dictionary (or cell-pack) word the corpus never contained: its dictionary
                // frequency is the only evidence for the whole word, so mix it in as a unigram
                // probability of the entry, like the user layer; the chain of parts keeps 1-μ.
                const double parts = lp;
                lp = std::log((1 - o.t9_ngram_dictionary_prior_) * std::exp(parts) +
                              o.t9_ngram_dictionary_prior_ * std::exp(word_weight));
                if (evidence && entry->evidence > 0 && entry->evidence_bonus > 0)
                  picked += lp - std::log((1 - o.t9_ngram_dictionary_prior_) * std::exp(parts) +
                                          o.t9_ngram_dictionary_prior_ * std::exp(word_weight - entry->evidence_bonus));
              }
            } else if (first) {
              lm_id = lm.id;
              lm_prev = o.t9_ngram_sentence_start_ ? o.t9_ngram_->Bos() : ::T9NgramModel::kUnseen;
              lp = o.t9_ngram_->Start(lm.id, o.t9_ngram_sentence_start_);
            } else if (lm.typo_follow && ::T9NgramModel::HasPair(*o.t9_ngram_typo_bigrams_, previous->lm_id, lm.id)) {
              // A corpus misspelling (觉的 for 觉得): ln P(的 | 就 觉) was -0.66, so 就觉的 beat 就觉得.
              // Score the word as after an unknown history (its lower-order probability).
              lm_id = lm.id;
              lm_prev = previous->lm_id;
              lp = o.t9_ngram_->LogProb(::T9NgramModel::kUnseen, lm.id);
            } else {
              lm_id = lm.id;
              lm_prev = previous->lm_id;
              // A sentence-final particle right after the first word: which particle follows depends on that
              // word, while the sentence-start trigram (<s> 礼貌 嘛) rests on a few one-word messages and
              // put 礼貌嘛 over 礼貌吗; such a particle takes the bigram (t9/particle_bigram_after_start).
              lp = lm.particle && o.t9_particle_bigram_after_start_ && previous->lm_prev == o.t9_ngram_->Bos()
                  ? o.t9_ngram_->LogProb(previous->lm_id, lm.id)
                  : o.t9_ngram_->LogProb3(previous->lm_prev, previous->lm_id, lm.id);
            }
            // Not where the last keys only begin its last syllable: a name comes when it is all there.
            if (!tail && std::isfinite(lm.given))
              lp = cyime::PersonNames::Either(lp, names->After(previous->lm_id) + lm.given);
            if (lm.known_by != ::T9NgramModel::kUnseen) {
              const double unpicked = lp;
              lp = cyime::PersonNames::Either(
                  lp, (first ? o.t9_ngram_->Start(lm.known_by, o.t9_ngram_sentence_start_)
                             : o.t9_ngram_->LogProb3(previous->lm_prev, previous->lm_id, lm.known_by)) +
                          names->After(lm.known_by) + std::log(cyime::PersonNames::kKnown));
              picked += lp - unpicked;
            }
            if (evidence) {
              // CyIME (learned_evidence.h): the user layer below gave a learned word a floor that ignored the words
              // around it (λ·P(user): with λ 0.3 a word picked lately was never less likely than ln 0.00075 = -7.2
              // anywhere, and it skipped P(reading | word)), so sentences rebuilt after a pause drifted to picked
              // words. A learned word now gets the model's own score plus a share of what its picks added, measured
              // from the likelier of its dictionary weight and the model's own ln P of the text (LearnedTextBonus:
              // the model knows no readings, and a rare reading picked a few times gained e^4), and nothing else.
              // learned_context.h: and what the user typed after the same characters, measured from the model's
              // own probability of the word here, the rule of the letter layouts (Poet, T9RescoreSentences).
              const double typed_here = learned_at && !typo_unconfirmed
                  ? cyime::LearnedContext::Bonus(learned_at, entry->text, std::exp(lp)) : 0.0;
              lp += typed_here;
              placed += typed_here;
              picked += typed_here;
              if (!typo_unconfirmed) { lp += lm.learned; picked += lm.learned; }
              score += lm.reading;
            } else {
            if (entry->commit_count > 0 && o.t9_ngram_user_weight_ > 0 && !typo_unconfirmed) {
              // User layer: P = (1-λ)·P(base) + λ·P(user), where P(user) is the user dictionary's own
              // estimate (commit share plus a recency term that fades over a few hundred commits).
              // The base model is read-only and keeps weight 1-λ, so learning never forgets grammar.
              const double user = std::min(1.0, std::exp(entry->weight));
              lp = std::log((1 - o.t9_ngram_user_weight_) * std::exp(lp) + o.t9_ngram_user_weight_ * user);
            }
            // P(reading | word): the user's own entries were learned with this reading.
            if (entry->commit_count <= 0) score += lm.reading;
            }
            score += lp;
          } else {
            score += Grammar::Evaluate(
                previous->text.empty() ? preceding : previous->text,
                entry->text, evidence && entry->evidence > 0 ? entry->sentence_weight : entry->weight,
                static_cast<size_t>(end.first) == total, o.t9_grammar_.get());
            // Discourage over-segmentation.
            score -= o.t9_word_penalty_;
          }
          // Apply the same score before allocating a path. Strictly worse
          // paths cannot enter a full beam; equal scores still reach tie-breaks.
          // Keyboard-neighbour corrections (26-key touch typing): the word model scores a corrected
          // word as if it had been typed, so charge it t9/correction_penalty (nine keys: only with 九键打字时纠错 on).
          const bool entry_corrected = !corrected.empty() && corrected[static_cast<size_t>(&entry - end.second.data())];
          // With a touch point the key in the middle of which the finger came down costs as before, one on whose border
          // it did costs less by what the point says.
          // For `slip_sentences` T9RescoreSentences takes the penalty for each slip.
          const double entry_cost = entry_corrected ? corrected_cost[static_cast<size_t>(&entry - end.second.data())] : 0.0;
          // (The other half of a swapped pair was paid for with the first.)
          const double charge = !entry_corrected || part == 3 ? 0.0 : slip_sentences ? entry_cost : slip_charge(entry_cost);
          score -= charge;
          // t9/fuzzy_initial_penalty: a word reached only through a fuzzy initial (T9FuzzyInitials) pays for each.
          if (!fuzzy_initials.empty()) {
            const int fuzzy = fuzzy_initials[static_cast<size_t>(&entry - end.second.data())];
            if (fuzzy > 0) score -= o.t9_fuzzy_initial_penalty_ * fuzzy;
          }
          if (o.t9_erhua_alone_cost_ > 0 && start.first == 0 && static_cast<size_t>(end.first) == total &&
              entry->code.size() == 1 && entry->text.size() > 3 && boost::algorithm::ends_with(entry->text, "儿"))
            score -= o.t9_erhua_alone_cost_;
          // Penalize abbreviated/fuzzy spans. A completed last syllable is not spelled out: it pays
          // t9/tail_completion_weight for each key still to type instead.
          double unmatched = static_cast<double>(end.first - start.first) - entry->quality_len;
          if (tail) {
            const auto& completed = tail_syllables.at(entry->code.back());
            unmatched -= static_cast<double>(completed.first);
            score += o.t9_tail_completion_weight_ * static_cast<double>(completed.second);
          }
          score -= spelling_penalty * std::max(0.0, unmatched);
          bool by_initials = previous->shorthand;
          double paid = previous->paid;
          if (!shorthand_cost.empty()) {
            const auto cost = shorthand_cost.find(entry.get());
            if (cost != shorthand_cost.end()) { score -= cost->second; paid += cost->second; by_initials = true; }
          }
          const bool line_corrected = previous->corrected || entry_corrected;
          if (!domain.empty() && !tail && !line_corrected && previous->entry &&
              (evidence || (!entry->commit_count && !previous->entry->commit_count)) && unmatched <= 1e-9 &&
              previous->matched_length + 1e-9 >= previous->end) {
            for (const auto& match : domain) {
              const auto& pair = *match.second;
              if (match.first == static_cast<size_t>(end.first) && previous->previous &&
                  previous->previous->end + pair.digits.size() == match.first &&
                  previous->entry->text == pair.left && entry->text == pair.right)
                score = std::max(score, previous->score + pair.log_floor);
            }
          }
          const int line_slips = previous->slips + (entry_corrected && part != 3 ? 1 : 0);
          const double line_cost = previous->slip_cost + entry_cost;
          const double ahead = !search ? 0.0 : o.t9_sentence_weight_ * (previous->neural + score + charge - previous->score) -
                                                   unpaid(line_slips, line_cost);
          if (shorthand) {
            // Lines typed in full so far and lines with a word by its initials keep places of their own: the first would
            // take them all, and only the second are wanted at the end.
            if (!by_initials && static_cast<size_t>(end.first) == total) continue;
            size_t same = 0;
            const T9Line* worst = nullptr;
            for (const auto& other : target)
              if (other->shorthand == by_initials) { ++same; worst = other.get(); }
            if (same >= beam && score + ahead < worst->score + worst->ahead) continue;
          } else if (part == 2) {
            // (kHalfwayLines: few come here, find_crossed took the best.)
          } else if (!correction_quota || search) {
            if (target.size() >= beam && score + ahead < target.back()->score + target.back()->ahead) {
              T9_WORK_COUNT(beam_rejected); continue;
            }
          } else {
            size_t same = 0;
            const T9Line* worst = nullptr;
            for (const auto& other : target)
              if (other->corrected == line_corrected) { ++same; worst = other.get(); }
            if (same >= (line_corrected ? kCorrectedLines : o.t9_sentence_beam_) && score < worst->score) {
              T9_WORK_COUNT(beam_rejected); continue;
            }
          }
          auto line = New<T9Line>();
          line->previous = previous;
          line->entry = entry;
          line->matched_length = previous->matched_length + entry->quality_len;
          line->end = end.first;
          line->lm_id = lm_id;
          line->lm_prev = lm_prev;
          line->text = previous->text + entry->text;
          if (line->end == total) line->prior = T9WholeTextPrior(o.t9_gram_db_.get(), line->text);
          line->code = previous->code;
          line->code.insert(line->code.end(), entry->code.begin(), entry->code.end());
          line->score = score;
          line->ahead = ahead;
          line->placed = placed;
          line->picked = picked;
          line->corrected = line_corrected;
          line->edited = previous->edited + (edit && part != 3 ? 1 : 0);
          line->halfway = part == 2;
          line->crossed = part > 0;
          line->slip_cost = line_cost;
          line->slips = line_slips;
          line->shorthand = by_initials;
          line->paid = paid;
          line->unsupported_slip = previous->unsupported_slip ||
              (entry_corrected && entry_cost > kBorderCost);
          auto duplicate = std::find_if(target.begin(), target.end(), [&](const auto& other) {
            return line->text == other->text && line->code == other->code && line->halfway == other->halfway;
          });
          if (duplicate != target.end()) {
            // The same text and spelling through other words. Which words stand for it: the better line's, or, for
            // the sentences built for the letter layouts after a pause (cuts_as_new), the words of the line that is
            // better with nothing picked. Those sentences are weighed again by their words (T9RescoreSentences: a
            // dictionary phrase the word model lacks counts whole, Rime's weight pays for every word), and with his
            // words in the pool a text was cut through them where a new user's line goes through one phrase of the
            // dictionary (a five-character phrase cut into a word of three and one of two he had picked): the same
            // text came out e^4 less likely there and a sentence a new user gets first could not lead after
            // learning. Picks say which text was meant, not how it is cut; the score of the text keeps them.
            const an<T9Line> other = *duplicate;
            const bool uncorrected = !line->corrected && !other->corrected;
            const bool leads = better(line, other);
            const double free = line->score - line->picked, other_free = other->score - other->picked;
            const bool words = cuts_as_new && uncorrected && free != other_free ? free > other_free : leads;
            // A segmentation through a correction is not another way to have typed the text: it does not add to it.
            if (o.t9_ngram_ && o.t9_ngram_merge_segmentations_ && uncorrected) {
              // P(text) sums its segmentations. The words that stand are the history of what follows; lines ending
              // here have not been extended yet.
              const double a = line->score, b = other->score;
              if (!words) line = other;
              target.erase(duplicate);
              const double sum = std::max(a, b) + std::log1p(std::exp(-std::fabs(a - b)));
              line->picked += sum - line->score;
              line->score = sum;
            } else {
              if (!leads && !words) continue;
              if (leads != words) {
                const double score = std::max(line->score, other->score);
                if (!words) line = other;
                line->picked += score - line->score;
                line->score = score;
              }
              target.erase(duplicate);
            }
          }
          const auto pos = std::lower_bound(target.begin(), target.end(), line, better);
          target.insert(pos, line);
          T9_WORK_COUNT(beam_insertions);
          if (shorthand) {
            if (static_cast<size_t>(std::count_if(target.begin(), target.end(), [&](const auto& other) {
                  return other->shorthand == by_initials; })) > beam)
              target.erase(std::next(std::find_if(target.rbegin(), target.rend(), [&](const auto& other) {
                return other->shorthand == by_initials; })).base());
          } else if (!edits.empty()) {
            const bool halfway = line->halfway;
            if (static_cast<size_t>(std::count_if(target.begin(), target.end(), [&](const auto& other) {
                  return other->halfway == halfway; })) > beam)
              target.erase(std::next(std::find_if(target.rbegin(), target.rend(), [&](const auto& other) {
                return other->halfway == halfway; })).base());
          } else if (!correction_quota || search) {
            if (target.size() > beam) target.pop_back();
          } else {
            for (const bool kind : {false, true}) {
              const size_t cap = kind ? kCorrectedLines : o.t9_sentence_beam_;
              size_t same = static_cast<size_t>(std::count_if(target.begin(), target.end(),
                                                              [&](const auto& other) { return other->corrected == kind; }));
              for (auto it = target.end(); same > cap && it != target.begin();) {
                --it;
                if ((*it)->corrected == kind) { it = target.erase(it); --same; }
              }
            }
          }
        }
      }
    }
  }
  };
  extend(graph, states, false, 0);
  cyime::WordSpans spans;
  // (Not from the wider taps of a pause: the note of the keys as typed stands, and the order the user is looking at.)
  if (!shorthand && !slip_sentences && !making_pieces && !wide_slips && cyime::RestOfKeysNotes::Shared().wanted()) {
    cyime::AddWordSpans(graph, &spans);
    // Words the frame before had and this one no longer builds: only those that end where nothing changed.
    if (previous)
      for (const auto& start : previous->spans)
        for (const auto& end : start.second)
          if (static_cast<size_t>(end.first) <= stable) spans[start.first].emplace(end.first, end.second);
    cyime::RestOfKeysNotes::Shared().Put(input, cyime::RestOfKeys(spans, total));
  }
  if (cache && !searching) {
    // Keep the search frontier, not every dictionary bucket behind it. The
    // lattice already owns the winning prefixes. If future pruning moves the
    // stable boundary back past any evicted bucket, that origin is re-queried.
    WordGraph frontier = graph;
    const size_t cutoff = total > 12 ? total - 12 : 0;
    for (auto& start : frontier) for (auto it = start.second.begin(); it != start.second.end();) {
      if (static_cast<size_t>(it->first) <= cutoff) {
        omitted_end[start.first] = std::max(omitted_end[start.first], static_cast<size_t>(it->first));
        it = start.second.erase(it);
      } else ++it;
    }
    // Conservative accounting includes containers and copied line text/codes.
    size_t bytes = 0;
    for (const auto& start : frontier) {
      bytes += 128;
      for (const auto& end : start.second) {
        bytes += 128 + end.second.size() * 32;
        for (const auto& entry : end.second) bytes += T9EntryBytes(*entry);
      }
    }
    for (const auto& state : states) for (const auto& line : state.second)
      bytes += sizeof(T9Line) + 128 + line->text.capacity() + line->code.capacity() * sizeof(SyllableId);
    for (const auto& row : syllables.edges) for (const auto& end : row.second) bytes += 128 + end.second.size() * 256;
    // Frames are kept for any input length; the byte limits below bound the memory. A 128-key cap made
    // every key past it (about 45 syllables) decode the whole input again: 150 syllables took 90 ms a key.
    if (bytes <= 16 * 1024 * 1024) {
      // Retain distinct prefix shapes, rather than filling the budget with
      // near-identical consecutive suffixes and evicting a recurring shape.
      // Discarding a frame only affects reuse: every surviving frame still
      // goes through the exact dependency checks above.
      for (auto it = cache->frames.begin(); it != cache->frames.end();) {
        const size_t prefix = it->total > 12 ? it->total - 12 : 0;
        bool same_prefix = prefix > 0;
        for (const auto& row : it->edges) {
          if (row.first >= prefix) break;
          const auto current = syllables.edges.find(row.first);
          if (current == syllables.edges.end() || !sameRow(row.second, current->second)) { same_prefix = false; break; }
        }
        if (same_prefix) for (const auto& row : syllables.edges) {
          if (row.first >= prefix) break;
          if (!it->edges.count(row.first)) { same_prefix = false; break; }
        }
        if (same_prefix) { cache->frame_bytes -= it->bytes; it = cache->frames.erase(it); }
        else ++it;
      }
      while (!cache->frames.empty() && (cache->frames.size() >= 16 || cache->frame_bytes + bytes > 32 * 1024 * 1024)) {
        cache->frame_bytes -= cache->frames.front().bytes; cache->frames.pop_front();
      }
      cache->frames.push_back({syllables.edges, total, bytes, std::move(frontier),
          std::move(system_reach), std::move(user_reach), std::move(omitted_end), states, learned_whole, std::move(spans)});
      cache->frame_bytes += bytes;
    }
  }
  // The word model and the sentence model together (t9/search_lines, 2026-12-23). The sentences above are the best for the
  // word model, and the sentence model could only choose among them: a sentence best for the two together had often lost
  // its place halfway, to beginnings that only the word model prefers. Here both weigh every beginning. The lines keep
  // the word model's score alone, so that everything below compares them with the others as before; they only join.
  // The sentence model reads no sentence of more than T9MostCharacters().
  bool skip_neural_search = false;
  if (searching && o.t9_sentence_skip_margin_ > 0 && states.count(total)) {
    const auto& end_lines = states.at(total);
    const T9Line* first_uncorr = nullptr;
    double best_other = -std::numeric_limits<double>::infinity();
    for (const auto& ln : end_lines) {
      if (!first_uncorr && !ln->corrected) {
        first_uncorr = ln.get();
      } else if (first_uncorr && ln->text != first_uncorr->text) {
        best_other = std::max(best_other, ln->score);
      }
    }
    if (first_uncorr && (!std::isfinite(best_other) || first_uncorr->score - best_other >= o.t9_sentence_skip_margin_)) {
      skip_neural_search = true;
    }
  }
  if (searching && !skip_neural_search && states.count(0) && !states.at(0).empty() && states.count(total) && !states.at(total).empty() &&
      states.at(total).front()->code.size() <= T9MostCharacters()) {
    // Most places are worth nothing: the best sentence through them, each word by its frequency alone, is far behind
    // the best of all. One pass from each side finds that out, without the sentence model, which only has to read the
    // rest.
    constexpr double kNone = -std::numeric_limits<double>::infinity();
    vector<double> before, after;  // the best way to a place and on from it
    // A word by itself, what it pays for its slips left out.
    const auto word_alone = [&](const an<DictEntry>& entry, size_t from, size_t to) {
      const auto& lm = lm_entry_of(entry);
      double value = lm.reading + lm.learned -
                     spelling_penalty * std::max(0.0, static_cast<double>(to - from) - entry->quality_len);
      if (lm.parts.empty()) value += o.t9_ngram_->LogProb(::T9NgramModel::kUnseen, lm.id);
      for (const int32_t part : lm.parts) value += o.t9_ngram_->LogProb(::T9NgramModel::kUnseen, part);
      return value;
    };
    const auto find_detours = [&](const WordGraph& graph, bool slips) {
      before.assign(total + 1, kNone);
      after.assign(total + 1, kNone);
      map<std::pair<size_t, size_t>, double> alone;
      // The two words of a pair swapped across two syllables only go together: they are one way from the start of the first
      // to the end of the second (the second alone would be a way that pays for nothing).
      map<size_t, map<size_t, double>> ending, beginning;
      for (const auto& start : graph)
        for (const auto& end : start.second) {
          const auto from = static_cast<size_t>(start.first), to = static_cast<size_t>(end.first);
          if (to <= from || to > total) continue;
          const bool over_correction = std::any_of(correction_edges.begin(), correction_edges.end(), [&](const auto& edge) {
            return edge.first >= from && edge.second <= to;
          });
          double best = kNone;
          const auto halfway = [&](map<size_t, double>& ways, size_t place, double value) {
            const auto known = ways.emplace(place, value);
            if (!known.second) known.first->second = std::max(known.first->second, value);
          };
          for (const auto& entry : end.second) {
            if (entry->IsPredictiveMatch()) continue;
            double slip = 0;
            const auto edit = edits.empty() ? edits.end() : edits.find(entry.get());
            if (edit != edits.end()) {
              if (edit->second.part == 3) { halfway(beginning[from], to, word_alone(entry, from, to)); continue; }
              slip = -paid_for_slips(1, edit->second.cost);
              if (edit->second.part == 2) { halfway(ending[to], from, slip + word_alone(entry, from, to)); continue; }
            } else if (over_correction && !T9ReadsUncorrected(*reading, entry->code, 0, from, to)) {
              if (!slips) continue;
              const double cost = T9CorrectionCost(*reading, entry->code, from, to);
              slip = slip_sentences ? -cost - unpaid(1, cost) : -slip_charge(cost);
            }
            const auto cost = shorthand_cost.find(entry.get());
            if (cost != shorthand_cost.end()) slip -= cost->second;
            best = std::max(best, slip + word_alone(entry, from, to));
          }
          if (std::isfinite(best)) alone.emplace(std::make_pair(from, to), best);
        }
      for (const auto& place : ending) {
        const auto rest = beginning.find(place.first);
        if (rest == beginning.end()) continue;
        for (const auto& first : place.second)
          for (const auto& second : rest->second) {
            const auto way = alone.emplace(std::make_pair(first.first, second.first), first.second + second.second);
            if (!way.second) way.first->second = std::max(way.first->second, first.second + second.second);
          }
      }
      before[0] = after[total] = 0;
      for (const auto& word : alone)
        before[word.first.second] = std::max(before[word.first.second], before[word.first.first] + word.second);
      for (auto word = alone.rbegin(); word != alone.rend(); ++word)
        after[word->first.first] = std::max(after[word->first.first], after[word->first.second] + word->second);
      detour.resize(total + 1);
      for (size_t place = 0; place <= total; ++place) {
        detour[place] = after[0] - before[place] - after[place];
        if (!std::isfinite(detour[place])) detour[place] = std::numeric_limits<double>::infinity();
      }
      for (const auto& place : ending)
        if (const auto rest = beginning.find(place.first); rest != beginning.end())
          for (const auto& first : place.second)
            for (const auto& second : rest->second) {
              const double way = after[0] - before[first.first] - first.second - second.second - after[second.first];
              if (std::isfinite(way)) detour[place.first] = std::min(detour[place.first], way);
            }
    };
    find_detours(graph, false);
    // Twice: first as narrow as conversation needs, then wider. In written text (news, manuals, law) the word model, which
    // learnt from chat, says little of a word before the sentence model has read it, and the right one was left out long
    // before the end (复核期限, 由发行人向, 致敬). What the first pass read is remembered, so the second one costs only
    // what it adds; it does without waiting for anybody, and cut short it leaves what the first one found.
    // Public formal text (tools/ime_lab/public_eval/build_formal_set.py, tune half, 1898 clauses, host engine, second model on):
    // first choice right nine keys 1339 -> 1385, 14 keys 1386 -> 1427, full pinyin 1532 -> 1567; CrossWOZ (5398) within
    // four sentences either way. Each of the five on its own gained less (Sentence Eval 51675960388, 51675964845).
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons: CYIME_TWICE=0 (one pass, as before), CYIME_DETOUR, CYIME_FAR, CYIME_NEAR, CYIME_TRIED, CYIME_LINES.
    static const auto knob = [](const char* name, double usual) { const char* v = std::getenv(name); return v && *v ? std::atof(v) : usual; };
#else
    static const auto knob = [](const char*, double usual) { return usual; };
#endif
    static const SearchWidth wider{knob("CYIME_DETOUR", 12), knob("CYIME_FAR", 30), knob("CYIME_NEAR", 14),
                                   static_cast<size_t>(knob("CYIME_TRIED", 32)), static_cast<size_t>(knob("CYIME_LINES", 10))};
    static const bool twice = knob("CYIME_TWICE", 1) != 0;
    // Where the keys as typed read well (ln units a character, both models) the wider pass goes first, else this one:
    // a slow phone has time for one of them. Of 1180 public sentences typed right half are above it, of the 906 that
    // a slip had spoilt and this search put right 46 (host replay, 2026-12-25).
    constexpr double kReadsWell = -12.0;
    bool poor = true;
    // And where they read better than this no wider pass is made at all. `tune` halves, 5398 public dialogue clauses and
    // 4500 formal ones a layout: at -11 first choice right changes by -1 to +1 and -1 to -2; at -12 nine keys lose 6
    // formal ones. About three dialogue clauses in ten read that well (Sentence Eval 51767845688, 51767849303,
    // 51774092190, 51774095360). The search for a key left out or one too many stays: skipped here, 14 keys found 71 of
    // 1247 sentences less (51775954350), for the average hides the one place that is wrong.
    static const double wide_below = knob("CYIME_WIDE_BELOW", -11);
    bool widen = true;
    // A search through slips or edits is begun later too where the keys as typed make little sense: it has more to find
    // than the wider pass, and cut short it leaves what there was.
    const auto has_time = [&] { return poor ? T9SearchHasTime() : T9SearchMayGoOn(); };
    // The same for the best sentence found so far, what its slips cost left out: where the taps explain the keys, an edit
    // need not (search_edits).
    double reads = kNone;
    const auto note_reading = [&](const vector<an<T9Line>>& lines) {
      if (search_failed || lines.empty()) return;
      for (const auto& line : lines)
        reads = std::max(reads, (line->score + line->ahead + paid_for_slips(line->slips, line->slip_cost)) /
                                    static_cast<double>(line->code.size()));
    };
    // Once more with the words read through slips (cyime_touch_border_on_pause, cyime_touch), each paying for its own.
    // Before this only the word model put such sentences together, a few beginnings at a place.
    const auto search_through = [&](const WordGraph& graph) {
      // Not for a commit that waits: it takes what was seen.
      if (!has_time()) { slips_partial = true; return; }
      const SearchWidth usual = width;
      const auto typed_detour = detour;
      width = {10, 16, 10, 24, 8};
      find_detours(graph, true);
      map<size_t, vector<an<T9Line>>> read;
      read[0].push_back(states.at(0).front());
      extend(graph, read, false, 0, true, true);
      const auto ends = read.find(total);
      if (!search_failed && ends != read.end()) weigh_searched(ends->second);
      if (ends != read.end()) note_reading(ends->second);
      auto& finished = states[total];
      if (!search_failed && ends != read.end())
        for (const auto& line : ends->second) {
          if (!line->corrected || (line->unsupported_slip && !slip_sentences)) continue;
          const auto same = std::find_if(finished.begin(), finished.end(),
                                         [&](const auto& other) { return other->text == line->text; });
          if (same != finished.end()) { if ((*same)->corrected) (*same)->searched = true; continue; }
          line->ahead = 0;
          line->searched = true;
          finished.push_back(line);
        }
      slips_partial = search_failed;
      search_failed = false;
      width = usual;
      detour = typed_detour;
    };
    const auto search_slips = [&] {
      slips_searched = true;
      if (!(wide_slips || slip_sentences) || correction_edges.empty()) return;
      search_through(graph);
    };
    // A key left out, one too many, or two in the wrong order (translator/cyime_pause_edit_cost, 2026-12-25). Every
    // syllable may have any key more, thousands of words, so only those are read that lose least by frequency alone,
    // between the best way to them and the best way on (both through the taps). A sentence may have two (2026-12-26): each
    // is ranked with the other place read as badly as without it, which takes the same from every word beside the first, so
    // the words of both places are among those kept.
    constexpr size_t kEditsWeighed = 400, kEditsRead = 45, kEditsPerSpan = 6;
    static const size_t kCrossedPerSpan = static_cast<size_t>(knob("CYIME_CROSSED_SPAN", 8)),
                        kCrossedLooked = static_cast<size_t>(knob("CYIME_CROSSED_LOOKED", 48)),
                        kCrossedPerPlace = static_cast<size_t>(knob("CYIME_CROSSED_PLACE", 6)),
                        kCrossedRead = static_cast<size_t>(knob("CYIME_CROSSED_READ", 24));
    static const bool crosses = knob("CYIME_CROSSED", 1) != 0;
    bool edits_searched = false;
    const auto search_edits = [&] {
      if (edits_searched) return;
      edits_searched = true;
      if (!(wide_slips || slip_sentences) || slips_partial || !std::isfinite(reads)) return;
      // Double pinyin with a key over: likely the first of the next syllable, which is still being typed. Else a key was left
      // out or typed twice, and then nothing after it reads (T9RescoreSentences asks for more there).
      const bool shifted = o.t9_rescore_keys_per_syllable_ > 1 && total % o.t9_rescore_keys_per_syllable_;
      if (shifted && input.find('\'') != string::npos) return;  // where a syllable ends is said, not counted
      if (!has_time()) { slips_partial = true; return; }
      if (!q.translator->BuildEditGraph(input, &edited)) return;
      // The better the sentence reads without it, the less an edit is believed (t9/pause_edit_reads, t9/pause_edit_doubt).
      const double doubt = o.t9_pause_edit_doubt_ * std::max(0.0, reads - o.t9_pause_edit_reads_);
      edited.cyime_word_correction_most = -1;
      edited.cyime_corrected_word_min_syllables = 1;
      edited.cyime_max_word_corrections = 2;
      // In double pinyin a key left out or one too many puts every syllable after it one key further on, where the keys as
      // typed have none: the words there are looked up too, as they were typed.
      WordGraph shifted_words;
      const WordGraph* typed_words = &graph;
      SyllableGraph rest;  // the keys as typed, from every place
      if (shifted) {
        T9TypedGraph(edited, &rest);
        vector<size_t> places;
        for (const auto& row : rest.edges)
          if (row.first % o.t9_rescore_keys_per_syllable_) places.push_back(row.first);
        shifted_words = graph;
        for (auto& start : dict->LookupAll(rest, places, &q.translator->blacklist(), false, 0, o.t9_dictionary_beam_, true, 0)) {
          map<int, DictEntryList> read;
          T9Collect(read, start.second, static_cast<size_t>(o.t9_source_budget_));
          for (const auto& end : read) {
            auto& there = shifted_words[static_cast<int>(start.first)][end.first];
            for (const auto& entry : end.second) {
              if (entry->IsPredictiveMatch() || std::any_of(there.begin(), there.end(), [&](const auto& other) {
                    return other->text == entry->text && other->code == entry->code; })) continue;
              there.push_back(entry);
              weighed_edits.push_back(entry);
            }
          }
        }
        typed_words = &shifted_words;
        if (!has_time()) { slips_partial = true; return; }
      }
      // From here on the words are read over the graph with the edits.
      const auto tapped = correction_edges;
      const auto read_edited = [&] {
        correction_edges.clear();
        for (const auto& from : edited.edges)
          for (const auto& to : from.second)
            if (std::any_of(to.second.begin(), to.second.end(), [](const auto& spelling) { return spelling.second.is_correction; }))
              correction_edges.emplace_back(from.first, to.first);
        reading = &edited;
      };
      const auto read_typed = [&] { correction_edges = tapped; reading = &syllables; };
      const auto typed_detour = detour;
      if (shifted) read_edited();  // the keys as typed have no syllables where the shifted words are
      find_detours(*typed_words, true);
      read_typed();
      detour = typed_detour;
      vector<size_t> origins;
      for (const auto& row : edited.edges)
        if (row.first < total && std::isfinite(before[row.first])) origins.push_back(row.first);
      struct Edit { double value; int from, to; an<DictEntry> entry; double cost = 0; int part = 0; };
      vector<Edit> found_edits;
      const auto keep = [&](size_t most) {
        most = std::min(most, found_edits.size());
        std::partial_sort(found_edits.begin(), found_edits.begin() + static_cast<std::ptrdiff_t>(most), found_edits.end(),
                          [](const Edit& a, const Edit& b) { return a.value > b.value; });
        found_edits.resize(most);
      };
      // Two keys swapped across two syllables: the word that ends in the one and the word that begins with the other go
      // together, or one word reads both.
      bool cut_short = false;
      const auto find_crossed = [&](vector<Edit>* found) {
        if (!crosses) return;
        if (!has_time()) { cut_short = true; return; }
        if (!T9CrossedGraph(input, shifted ? rest : syllables, dict->prism().get(), o.t9_pause_swap_cost_, &crossed)) return;
        vector<size_t> places;
        for (const auto& row : crossed.edges)
          if (row.first < total) places.push_back(row.first);
        auto words = dict->LookupAll(crossed, places, &q.translator->blacklist(), false, 0, o.t9_dictionary_beam_, true, 0);
        const double paid = paid_for_slips(1, o.t9_pause_swap_cost_);
        map<size_t, vector<Edit>> ending, beginning;
        struct Pair { double value; const Edit* first; const Edit* second; };
        vector<Pair> pairs;
        deque<Edit> whole;
        for (auto& start : words) {
          if (!start.second) continue;
          if (!has_time()) { cut_short = true; return; }
          const size_t from = start.first;
          for (auto& end : *start.second) {
            const auto to = static_cast<size_t>(end.first);
            if (to > total) continue;
            // Most words are read as typed: looked at, not counted.
            size_t kept = 0;
            for (size_t looked = 0; looked < kCrossedLooked && kept < kCrossedPerSpan && !end.second.exhausted();
                 ++looked, end.second.Next()) {
              const auto entry = end.second.Peek();
              if (entry->IsPredictiveMatch()) continue;
              const int part = T9CrossedPart(crossed, entry->code, from, to);
              if (!part || (part != 3 && !std::isfinite(before[from])) || (part != 2 && !std::isfinite(after[to]))) continue;
              weighed_edits.push_back(entry);
              const double value = word_alone(entry, from, to) + (part == 3 ? 0 : before[from] - paid) + (part == 2 ? 0 : after[to]);
              ++kept;
              Edit edit{value, static_cast<int>(from), static_cast<int>(to), entry, part == 3 ? 0 : o.t9_pause_swap_cost_, part};
              if (part == 1) whole.push_back(edit);
              else (part == 2 ? ending[to] : beginning[from]).push_back(edit);
            }
          }
        }
        for (const auto& edit : whole) pairs.push_back({edit.value, &edit, nullptr});
        for (auto& half : ending) {
          const auto other = beginning.find(half.first);
          if (other == beginning.end()) continue;
          for (auto* side : {&half.second, &other->second}) {
            std::stable_sort(side->begin(), side->end(), [](const Edit& a, const Edit& b) { return a.value > b.value; });
            if (side->size() > kCrossedPerPlace) side->resize(kCrossedPerPlace);
          }
          for (const auto& a : half.second)
            for (const auto& b : other->second) pairs.push_back({a.value + b.value, &a, &b});
        }
        std::stable_sort(pairs.begin(), pairs.end(), [](const Pair& a, const Pair& b) { return a.value > b.value; });
        if (pairs.size() > kCrossedRead) pairs.resize(kCrossedRead);
        set<const Edit*> taken;
        for (const auto& pair : pairs)
          for (const Edit* edit : {pair.first, pair.second})
            if (edit && taken.insert(edit).second) found->push_back(*edit);
      };
      if (!has_time()) { slips_partial = true; return; }
      auto buckets = dict->LookupAll(edited, origins, &q.translator->blacklist(), false, 0, o.t9_dictionary_beam_, true, 0);
      for (auto& start : buckets) {
        map<int, DictEntryList> found;
        T9Collect(found, start.second, std::min(kEditsPerSpan, static_cast<size_t>(o.t9_source_budget_)));
        for (const auto& end : found) {
          const auto to = static_cast<size_t>(end.first);
          if (to > total || !std::isfinite(after[to])) continue;
          // First by the dictionary's own weight, without a walk through the graph for each.
          for (const auto& entry : end.second)
            if (!entry->IsPredictiveMatch())
              found_edits.push_back({before[start.first] + entry->weight + after[to], static_cast<int>(start.first), end.first, entry});
        }
      }
      keep(kEditsWeighed);
      size_t left = 0;
      for (auto& edit : found_edits) {
        const auto from = static_cast<size_t>(edit.from), to = static_cast<size_t>(edit.to);
        if (T9Edits(edited, edit.entry->code, from, to) != 1) continue;
        // Read through the taps already.
        const auto words_there = graph.find(edit.from);
        if (words_there != graph.end()) {
          const auto there = words_there->second.find(edit.to);
          if (there != words_there->second.end() && std::any_of(there->second.begin(), there->second.end(), [&](const auto& other) {
                return other->text == edit.entry->text && other->code == edit.entry->code; })) continue;
        }
        edit.cost = T9CorrectionCost(edited, edit.entry->code, from, to);
        edit.value = before[from] + word_alone(edit.entry, from, to) + after[to] - paid_for_slips(1, edit.cost);
        weighed_edits.push_back(edit.entry);
        if (&found_edits[left] != &edit) found_edits[left] = std::move(edit);
        ++left;
      }
      found_edits.resize(left);
      keep(kEditsRead);
      find_crossed(&found_edits);
      if (found_edits.empty()) { slips_partial = cut_short; return; }
      WordGraph words = *typed_words;
      for (const auto& edit : found_edits) {
        words[edit.from][edit.to].push_back(edit.entry);
        edits[edit.entry.get()] = {edit.cost, edit.part};
      }
      read_edited();
      const size_t known = states[total].size();
      search_through(words);
      edits.clear();
      read_typed();
      const auto& finished = states[total];
      for (size_t i = known; i < finished.size(); ++i)
        finished[i]->score -= doubt * finished[i]->edited;
      if (finished.size() > known) correction_quota = true;
      // Their edges are in this query's graph only (below): made again with the next one, not taken from the cache
      // without them.
      if (finished.size() > known || cut_short) slips_partial = true;
    };
    // Once is enough for words typed by their initials (T9ShorthandSentences).
    for (int pass = 0; pass < (twice && !shorthand ? 2 : 1) && !search_failed; ++pass) {
      if (pass && poor) {
        search_slips();
        if (reads < o.t9_pause_edit_reads_) search_edits();
      }
      if (pass && !widen) break;
      if (pass) search_partial = true;
      if (pass && !T9SearchMayGoOn()) break;
      if (pass)  // never narrower than the schema's own
        width = {std::max(width.detour, wider.detour), std::max(width.far, wider.far), std::max(width.near, wider.near),
                 std::max(width.tried, wider.tried), std::max(width.lines, wider.lines)};
      map<size_t, vector<an<T9Line>>> together;
      together[0].push_back(states.at(0).front());
      extend(graph, together, false, 0, true);
      const auto last = together.find(total);
      if (!search_failed && last != together.end()) weigh_searched(last->second);
      if (!search_failed && last == together.end() && !pass) search_slips();
      if (search_failed || last == together.end()) break;
      note_reading(last->second);
      if (!pass && !shorthand) {
        T9SentenceSearchDone();
        if (!last->second.empty()) {
          const auto& best = last->second.front();
          poor = (best->score + best->ahead) / static_cast<double>(best->code.size()) < kReadsWell;
          // The letter layouts give the sentence model twice the share: the measure is the nine keys' and the 14 keys'.
          constexpr double kShare = 2.05;
          const double ahead = o.t9_sentence_weight_ > 0 ? best->ahead * kShare / o.t9_sentence_weight_ : best->ahead;
          widen = (best->score + ahead) / static_cast<double>(best->code.size()) < wide_below;
        }
      }
      auto& finished = states[total];
      // The wider pass adds its best few only: every one is read again when the pause chooses.
      if (pass && last->second.size() > width.lines) last->second.resize(width.lines);
      for (const auto& line : last->second) {
        const auto same = std::find_if(finished.begin(), finished.end(),
                                       [&](const auto& other) { return other->text == line->text && !other->corrected; });
        if (same != finished.end() && (*same)->searched) continue;
        searched.sentences.push_back(line->text);
        if (same != finished.end()) { (*same)->searched = true; continue; }
        line->ahead = 0;
        line->searched = true;
        finished.push_back(line);
      }
      found_by_search = true;
      if (pass) search_partial = false;
    }
    if (!slips_searched && found_by_search && !search_failed) search_slips();
    if (!search_failed) search_edits();
    // The second pass cut short: what follows still reads the sentences of the first.
    if (found_by_search) search_failed = false;
  }
  // Last syllable still being typed (t9/tail_completion_weight, ln units for each key still to type; 0 = off): 542 is
  // jia, and also the start of jian, jiang, jiao. Nine keys spell every prefix of jian as a syllable of its own, so
  // the sentence never saw 时间 until the last key: 搁置了一段时 + 542 came out as 何止可以断食加. A word after other
  // words, or from the first key with three syllables or more (two would turn 史嘉 typed out into 时间), that ends in a
  // syllable the last digits begin also finishes a sentence, scored by the word model as typed out. One lookup in the
  // last few syllables on a small copy of their rows, after the frame for later keys is kept: the main pass, its graph
  // and the frames stay as they are (completions in the main graph made every next key look its words up again).
  map<size_t, vector<an<T9Line>>> tail_states;
  if (o.t9_tail_completion_weight_ < 0 && o.t9_ngram_ && !q.translator->strict_spelling() && total >= 4) {
    auto* prism = dict->prism().get();
    SyllableGraph tail_graph;
    set<SyllableId> typed;
    for (const auto& row : syllables.edges) {
      const auto last = row.second.find(total);
      if (last != row.second.end()) for (const auto& spelling : last->second)
        if (!wide_slips || !spelling.second.is_correction) typed.insert(spelling.first);
    }
    for (const auto& row : syllables.edges) {
      const auto last = row.second.find(total);
      const size_t length = total - row.first;
      if (row.first == 0 || length < 2 || length > 5) continue;
      // Digits that spell no syllable yet (842: tia, only the start of tian/tiao) are completed too: 546842 showed
      // 吉姆哈 while 今天 was being typed (2026-11-25).
      if (last != row.second.end() && std::none_of(last->second.begin(), last->second.end(),
                       [&](const auto& spelling) { return spelling.second.type == kNormalSpelling &&
                                                          (!wide_slips || !spelling.second.is_correction); })) continue;
      vector<Prism::Match> keys;
      prism->ExpandSearch(input.substr(row.first, length), &keys, 64);
      for (const auto& key : keys) {
        if (key.length <= length) continue;
        SpellingAccessor accessor(prism->QuerySpelling(key.value));
        for (; !accessor.exhausted(); accessor.Next()) {
          const SyllableId id = accessor.syllable_id();
          if (accessor.properties().type != kNormalSpelling || typed.count(id)) continue;
          EdgeProperties props(accessor.properties());
          props.type = kCompletion;
          props.end_pos = total;
          const size_t missing = key.length - length;
          tail_graph.edges[row.first][total].emplace(id, props);
          auto known = tail_syllables.emplace(id, std::make_pair(length, missing)).first;
          if (missing < known->second.second) known->second = {length, missing};
        }
      }
    }
    if (!tail_graph.edges.empty()) {
      // Words of up to four syllables end in the completion: their starts are the completed rows and up to three
      // syllables before them. Only these rows are copied, the completion edges replace their edges to the end.
      const size_t first_completed = tail_graph.edges.begin()->first;
      set<size_t> origins;
      for (const auto& row : tail_graph.edges) origins.insert(row.first);
      for (int step = 0; step < 3; ++step) {
        const set<size_t> reached = origins;
        for (const auto& row : syllables.edges)
          for (const auto& end : row.second)
            if (reached.count(end.first)) { origins.insert(row.first); break; }
      }
      for (const auto origin : origins) {
        const auto row = syllables.edges.find(origin);
        if (row == syllables.edges.end()) continue;
        for (const auto& end : row->second)
          if (static_cast<size_t>(end.first) < total) {
            // Only a few words are looked at from each start: with every tap of a pause read otherwise too, those read
            // through slips took the places (味道还是不错 with the o to come gave way to 味道还是步步).
            if (!wide_slips) { tail_graph.edges[origin][end.first] = end.second; continue; }
            for (const auto& spelling : end.second)
              if (!spelling.second.is_correction) tail_graph.edges[origin][end.first].insert(spelling);
          }
      }
      tail_graph.input_length = syllables.input_length;
      tail_graph.interpreted_length = total;
      for (const auto& start : tail_graph.edges) {
        auto& index = tail_graph.indices[start.first];
        for (auto end = start.second.rbegin(); end != start.second.rend(); ++end)
          for (const auto& spelling : end->second) index[spelling.first].push_back(&spelling.second);
      }
      vector<size_t> starts;
      for (const auto origin : origins) if (states.count(origin)) starts.push_back(origin);
      // Only entries from the first completed row on: words of four syllables are collected where their fourth
      // syllable starts, which is that row.
      auto buckets = dict->LookupAll(tail_graph, starts, &q.translator->blacklist(), false, first_completed,
                                     o.t9_dictionary_beam_,
                                     nine_keys);
      WordGraph words;
      for (auto& start : buckets) {
        map<int, DictEntryList> found;
        T9Collect(found, start.second, kTailWordsPerStart);
        const auto at_end = found.find(static_cast<int>(total));
        if (at_end == found.end()) continue;
        auto& list = words[start.first][static_cast<int>(total)];
        for (const auto& entry : at_end->second)
          if (entry && !entry->IsPredictiveMatch() && !entry->code.empty() && tail_syllables.count(entry->code.back()) &&
              (start.first > 0 || entry->code.size() >= kTailFirstWordSyllables))
            list.push_back(entry);
      }
      extend(words, tail_states, true, kTailLinesPerStart);
    }
  }
  // What shows a sentence's reading asks the syllabifier's graph: the edits of these join it, once nothing more is looked
  // up here (words are not listed through them, SyllableGraph::cyime_edits).
  if (states.count(total))
    for (const auto& line : states.at(total))
      if (line->edited) {
        bool pair = false;
        for (auto word = line; word && word->entry; word = word->previous) pair |= word->crossed;
        for (auto word = line; pair && word && word->entry; word = word->previous)
          if (word->crossed || line->edited > 1)
            T9AddReading(word->crossed ? crossed : edited, word->entry->code, word->previous ? word->previous->end : 0, word->end,
                         const_cast<SyllableGraph*>(&q.syllables));
        if (!pair) T9AddReading(edited, line->code, 0, total, const_cast<SyllableGraph*>(&q.syllables));
      }
  // Explicit final beam: all survivors receive the same bounded second pass.
  // Reorder the actual native Sentence objects before filters and Menu indexing.
  // Sentence end (n-gram </s>, weighted by t9/ngram_eos_weight): how naturally a finished
  // path could end here. It only orders the finished paths; states kept for later keys
  // are unchanged, since the composition may continue.
  vector<std::pair<double, an<T9Line>>> final;
  if (tail_states.count(total)) {
    auto& finished = states[total];
    for (const auto& line : tail_states[total])
      if (std::none_of(finished.begin(), finished.end(), [&](const auto& other) { return other->text == line->text; }))
        finished.push_back(line);
  }
  // After a pause t9/pause_eos_weight is added (see T9ScriptOptions::t9_pause_eos_weight_).
  const double eos_weight = o.t9_ngram_eos_weight_ + (T9RefiningSentences() ? o.t9_pause_eos_weight_ : 0.0);
  for (const auto& line : states[total]) {
    double rank = line->score;
    if (o.t9_ngram_ && eos_weight > 0)
      rank += eos_weight * o.t9_ngram_->LogProb3(line->lm_prev, line->lm_id, o.t9_ngram_->Eos());
    final.emplace_back(rank, line);
  }
  // What reads in full the other decoding has.
  if (shorthand) {
    final.erase(std::remove_if(final.begin(), final.end(), [](const auto& ranked) { return !ranked.second->shorthand; }),
                final.end());
    if (final.empty()) return false;
  }
  std::stable_sort(final.begin(), final.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
  if (slip_sentences) {
    // t9/touch_joint_weight: the lines read through slips, whole, best first; T9RescoreSentences weighs them. First the
    // ones the search by both models found: they are the likeliest to lead.
    for (const bool found : {true, false}) for (const auto& ranked : final) {
      if (!ranked.second->corrected || ranked.second->searched != found) continue;
      if (slip_sentences->size() >= 12) break;
      auto sentence = New<Sentence>(q.translator->language());
      vector<an<T9Line>> parts;
      for (auto cursor = ranked.second; cursor && cursor->entry; cursor = cursor->previous) parts.push_back(cursor);
      for (auto it = parts.rbegin(); it != parts.rend(); ++it) sentence->Extend(*(*it)->entry, (*it)->end, (*it)->score);
      sentence->Offset(q.start);
      sentence->set_syllabifier(q.syllabifier);
      slip_sentences->push_back(sentence);
    }
    // They are not among the sentences handed on below: only those read as typed keep a place for having been found.
    for (auto& ranked : final) if (ranked.second->corrected) ranked.second->searched = false;
  }
  // Lines read through a tap near a border (cyime_touch_border) are set aside: every rule below, and the sentence
  // model, order the others as if there were none. restore() weighs them against the one that leads.
  vector<std::pair<double, an<T9Line>>> border_lines;
  if (correction_quota) {
    const auto border = [](const auto& ranked) { return ranked.second->corrected && !ranked.second->unsupported_slip; };
    for (const auto& ranked : final)
      if (border(ranked) && border_lines.size() < (ranked.second->searched ? kSearchedSlips : kCorrectedSentences))
        border_lines.push_back(ranked);
    if (border_lines.size() < final.size() && !std::all_of(final.begin(), final.end(), border))
      final.erase(std::remove_if(final.begin(), final.end(), border), final.end());
    else
      border_lines.clear();
  }
  // The words put together that a dictionary word took the first place from (t9/whole_word_pieces_margin, below), on input
  // so short that no second sentence is shown (t9/more_sentences_min_keys): shown a little behind (candidate_policy.cc), no other candidate spells them.
  const T9Line* pieces_line = nullptr;
  std::map<const T9Line*, double> choices;  // T9Path::choices
  // One word typed as the whole input (t9/whole_word_weight_margin): the word model scores it as a sentence start,
  // where 事后 (often as 事 + 后) is likelier than 时候 and 王子 than 样子, though the dictionary has 时候 ten times
  // more often. When the first sentence reads as a dictionary word of the whole input and another dictionary word of
  // the same input has a weight higher by more than the margin, that word comes first. Sentences that are no
  // dictionary word (several words) keep the model's order.
  if (o.t9_whole_word_weight_margin_ > 0 && !final.empty() && states.count(0) && !states.at(0).empty()) {
    const auto& top = final.front().second;
    const auto row = graph.find(0);
    const DictEntryList* whole = nullptr;
    if (row != graph.end()) {
      const auto at_end = row->second.find(static_cast<int>(total));
      if (at_end != row->second.end()) whole = &at_end->second;
    }
    // With evidence a learned word is the dictionary's word with its picks in its weight, and counts as one here.
    auto system_word = [&](const an<DictEntry>& entry) {
      return entry && !entry->IsPredictiveMatch() && (evidence_of_keys || entry->commit_count <= 0) &&
             std::isfinite(entry->weight) &&
             entry->quality_len + 1e-9 >= static_cast<double>(total) &&
             cyime::SafeDistance(entry->text.begin(), entry->text.end()) >= 2;
    };
    an<DictEntry> shown, best;
    if (whole && cyime::SafeDistance(top->text.begin(), top->text.end()) >= 2)
      for (const auto& entry : *whole) {
        if (!system_word(entry)) continue;
        if (entry->text == top->text) { if (!shown || entry->weight > shown->weight) shown = entry; }
        else if (!best || entry->weight > best->weight) best = entry;
      }
    // Like for like. The dictionary's weights are compared when the first sentence is one word of the model. One
    // the model reads as several words (打一次: a dictionary entry, a rare one, read as 打 + 一次) is no rarer than
    // those words in a row, so there the model's own frequencies are compared: the words in a row against the other
    // word. 329424 gave 大宅 first because only the rare entry was looked at
    // (2026-12-21); the model has 打 一次 3.5 times as often as 大宅. Host replay of the 12,000 most frequent
    // words of two to four characters, one for each key string: the first choice of 5 changes (可以使 可以是, 我好想 我好像,
    // 冰的 爱你的), none of them among the first 5,000.
    bool other_first = shown && best && best->weight - shown->weight > o.t9_whole_word_weight_margin_;
    if (other_first && o.t9_ngram_) {
      const auto& first = lm_entry_of(shown);
      const auto& other = lm_entry_of(best);
      if (first.parts.size() > 1 && other.id != ::T9NgramModel::kUnseen &&
          std::none_of(first.parts.begin(), first.parts.end(),
                       [](int32_t part) { return part == ::T9NgramModel::kUnseen; })) {
        double follow = 0;
        for (size_t k = 1; k < first.parts.size(); ++k)
          follow += o.t9_ngram_->LogProb(first.parts[k - 1], first.parts[k]);
        // The words in a row keep the place only when the model clearly prefers them, in the middle of a text and at
        // the start of one. Asked for less than that, 968968 gave 哟哟 for 又有, 2496 哎哟 for 比我 and 336243 的那个
        // for 分别 (2026-12-22): near ties of the model against a dictionary weight several times higher.
        constexpr double kClearly = 0.5;
        other_first = false;
        for (const bool sentence_start : {false, true})
          if (o.t9_ngram_->Start(other.id, sentence_start) + kClearly >
              o.t9_ngram_->Start(first.parts.front(), sentence_start) + follow)
            other_first = true;
      }
    }
    // The model's own score of the other word at this place, for the two rules below. A text committed before the
    // input counts, as it does in the score of the first sentence: 我 + 家在 keeps its place over 加载.
    auto model_score = [&](const an<DictEntry>& entry) {
      const auto& word = lm_entry_of(entry);
      if (word.id == ::T9NgramModel::kUnseen) return -std::numeric_limits<double>::infinity();
      const auto& root = states.at(0).front();
      return word.reading + (root->lm_id == ::T9NgramModel::kUnseen
          ? o.t9_ngram_->Start(word.id, o.t9_ngram_sentence_start_)
          : o.t9_ngram_->LogProb3(root->lm_prev, root->lm_id, word.id));
    };
    const bool one_word = top->previous && !top->previous->entry;
    if (!other_first && o.t9_ngram_ && best && T9ReadsUncorrected(syllables, best->code, 0, 0, total)) {
      if (one_word && shown && o.t9_whole_word_sum_margin_ > 0 && best->weight > shown->weight &&
          lm_entry_of(shown).id != ::T9NgramModel::kUnseen) {
        // Both are words of the model and the dictionary's lead is smaller than the margin above: the two estimates
        // count alike (t9/whole_word_sum_margin). 长大 led 想法, 放大 方法 and 骑车 汽车 although the dictionary has the
        // latter up to e times more often and the model has them nearly even.
        other_first = best->weight - shown->weight + model_score(best) - top->score > o.t9_whole_word_sum_margin_;
      } else if (top->previous && top->previous->entry && o.t9_whole_word_pieces_margin_ > 0 && whole &&
                 std::none_of(whole->begin(), whole->end(),
                              [&](const an<DictEntry>& entry) { return entry->text == top->text; })) {
        // The first sentence is no word at all, only shorter ones put together (赵+丽 for 着急, 可+莉 for 科技, 昕+昕
        // for 信心: names from the model's texts), and the model hardly prefers them to a word that the dictionary has
        // many times more often than the model has the pieces: that word comes first (t9/whole_word_pieces_margin).
        // The more the model prefers the pieces, the more the dictionary has to say, and more again where one of them
        // is a longer word: 周边 + 有 is what people type, 帽子 + 的 (for 满意的) hardly ever.
        constexpr double kModelWeight = 1.5, kLongerPiece = 2.5;
        double margin = o.t9_whole_word_pieces_margin_ + kModelWeight * std::max(0.0, top->score - model_score(best));
        for (auto line = top; line && line->entry; line = line->previous)
          if (cyime::SafeDistance(line->entry->text.begin(), line->entry->text.end()) > 1) { margin += kLongerPiece; break; }
        other_first = best->weight - top->score > margin;
        // Characters put together and typed with no text before them: 开哥 led 来个, 手哥 首歌, 艺兴 自行 and 火华 火花,
        // because the model knows them as the start of a message (开哥 晚安) and the rule above asks the dictionary for
        // twenty times more. A short piece is as often the middle of what is being said: counted anywhere in a text the
        // model itself has the words more often (t9/whole_word_alone_margin). Not after a number (3 + 天了, 8 + 块的),
        // where these are what people type.
        const auto& root = states.at(0).front();
        if (!other_first && o.t9_whole_word_alone_margin_ > -100 && best->weight > top->score &&
            (root->lm_id == ::T9NgramModel::kUnseen || root->lm_id == o.t9_ngram_->Bos()) &&
            !cyime::EndsInNumber(o.t9_left_context_)) {
          vector<int32_t> pieces;
          bool single = true;
          for (auto line = top; line && line->entry; line = line->previous) {
            single = single && cyime::SafeDistance(line->entry->text.begin(), line->entry->text.end()) == 1;
            pieces.insert(pieces.begin(), lm_entry_of(line->entry).id);
          }
          const auto& other = lm_entry_of(best);
          vector<int32_t> word = other.parts;
          if (word.empty()) word.push_back(other.id);
          auto anywhere = [&](const vector<int32_t>& ids) {
            if (std::count(ids.begin(), ids.end(), ::T9NgramModel::kUnseen)) return -std::numeric_limits<double>::infinity();
            double p = o.t9_ngram_->Start(ids.front(), false);
            for (size_t k = 1; k < ids.size(); ++k) p += o.t9_ngram_->LogProb(ids[k - 1], ids[k]);
            return p;
          };
          other_first = single && anywhere(word) > anywhere(pieces) + o.t9_whole_word_alone_margin_;
        }
        // Before 2026-12-23 they were gone from the menu altogether (家在 behind 加载, 可莉 behind 科技).
        if (other_first && !top->corrected && total < o.t9_more_sentences_min_keys_) pieces_line = top.get();
      }
    }
    // The beam seldom keeps 时候 itself (its places at the end go to likelier pairs such as 是 后): the line is made here.
    if (other_first) {
      auto line = New<T9Line>();
      line->previous = states.at(0).front();
      line->entry = best;
      line->matched_length = best->quality_len;
      line->end = total;
      line->text = best->text;
      line->code = best->code;
      line->prior = T9WholeTextPrior(o.t9_gram_db_.get(), line->text);
      line->lm_prev = o.t9_ngram_ && o.t9_ngram_sentence_start_ ? o.t9_ngram_->Bos() : ::T9NgramModel::kUnseen;
      if (o.t9_ngram_) line->lm_id = lm_entry_of(best).id;
      // Just above the first sentence: equal weights are ordered by the gram prior, which kept 事后 first.
      line->score = final.front().first + 1e-3;
      // Its score is the first sentence's: so is what places and picks added to it (the share of each line among
      // the words of its keys reads the score without them, below).
      line->placed = final.front().second->placed;
      line->picked = final.front().second->picked;
      final.erase(std::remove_if(final.begin(), final.end(),
                                 [&](const auto& ranked) { return ranked.second->text == line->text; }), final.end());
      final.insert(final.begin(), {line->score, line});
    }
  }
  // Words typed as the whole input (指导 for 944326, 是要) that the user has committed lately: 26 keys order such words by
  // the user dictionary, nine keys only through the small user layer (λ), so 指导 needed four picks to pass 知道
  // and fell back after a few hundred other words. Among the whole-input words of two or more characters, spelled
  // out (no initial-only syllable), P(word) = (1-κe)·P(model) + κe·share·M, where M is these words' summed
  // probability (unchanged, so sentences, single characters and abbreviations keep their place), share is 1 for
  // the word picked most (recency-weighted) and 0 for the others, as 26 keys order learned words by their user
  // weight (picked 是要 once after 试验: 是要 comes back first; split between them, the model kept 试验 first),
  // and κe = κ·E/(E0+E) with E the summed recent picks here and E0 one pick 300 commits ago. Recent picks are the user dictionary's recency term (each pick fades by e
  // every 200 commits), without its long-run commit rate: a word picked 13 times 10,000 commits ago (食补 over
  // 是不) is not what the user is choosing now. A pick just made gets nearly κ, an old one next to nothing; with
  // nothing picked lately nothing changes. It reorders the finished lines only: no lookup, the beam is untouched.
  const T9Line* displaced_line = nullptr;
  if (o.t9_ngram_user_input_weight_ > 0 && o.t9_ngram_user_input_weight_ < 1 && learned_whole.count(total)) {
    // librime's user dictionary: p = m + (0.5 - m)·dee/kM for dee < 20, m = commits/T·(1 - e^(-T/10000))^10 at
    // tick T, 1/kM = 1 - e^(-0.005). The recent part 0.5·dee/kM; one pick 300 commits ago has dee = e^(-1.5).
    const double kOldPick = 0.5 * std::exp(-300.0 / 200) * (1 - std::exp(-0.005));
    const double present = user_dict ? static_cast<double>(user_dict->tick()) + 1 : 0;
    auto recent = [&](const an<DictEntry>& entry) {
      const double p = std::min(1.0, std::exp(entry->evidence > 0 ? entry->user_weight : entry->weight));
      const double m = present > 0 ? entry->commit_count / present * std::pow(1 - std::exp(-present / 10000), 10) : 0;
      return m < 0.5 ? 0.5 * std::max(0.0, p - m) / (0.5 - m) : 0.0;
    };
    const auto& learned = learned_whole.at(static_cast<int>(total));
    auto log_add = [](double a, double b) {
      if (!std::isfinite(a)) return b;
      if (!std::isfinite(b)) return a;
      return std::max(a, b) + std::log1p(std::exp(-std::fabs(a - b)));
    };
    // Single characters count too (2026-11-24, his「选多少次都调不了」: a picked character, 粤语字 and 生僻字 among them,
    // never moved on nine keys; the user layer λ alone gives a pick 5%). One syllable typed in full is a whole input
    // like a word is.
    auto spelled_word = [&](const an<DictEntry>& entry) {
      return cyime::SafeDistance(entry->text.begin(), entry->text.end()) >= 1 &&
             entry->quality_len + 1e-9 >= static_cast<double>(total);
    };
    // A learned word may be shown through words of the model (是要 = 是 + 要, the better segmentation of the same
    // text and spelling), so learned words are matched by the line's text and spelling.
    auto evidence = [&](const an<T9Line>& line) {
      double best = 0;
      for (const auto& entry : learned)
        if (entry->text == line->text && entry->code == line->code && spelled_word(entry))
          best = std::max(best, recent(entry));
      return best;
    };
    // Which word the recent picks go to: the one used most in the long run (DictEntry::learned), as 26 keys order
    // learned words since 2026-12-14. Recent picks still say how much to move (κe); two picks of 嘛 no longer give
    // 嘛 the place of 吗 picked 344 times.
    auto long_run = [&](const an<T9Line>& line) {
      double best = 0;
      for (const auto& entry : learned)
        if (entry->text == line->text && entry->code == line->code && spelled_word(entry))
          best = std::max(best, std::max(entry->learned, entry->evidence));
      return best;
    };
    auto eligible = [&](const an<T9Line>& line) {
      return line->entry && ((!(line->previous && line->previous->entry) && spelled_word(line->entry)) ||
                             evidence(line) > 0);
    };
    double mass = -std::numeric_limits<double>::infinity(), sum = 0;
    vector<double> user(final.size(), 0);
    for (size_t i = 0; i < final.size(); ++i) {
      if (!eligible(final[i].second)) continue;
      mass = log_add(mass, final[i].first);
      sum += evidence(final[i].second);
      user[i] = long_run(final[i].second);
    }
    if (evidence_of_keys) {
      // CyIME (learned_evidence.h, 4.): the rule below gave the word picked most a share κ of the other words'
      // probability by the user dictionary's recency term, whatever the others had been picked. With evidence every
      // line of these keys keeps its score and a learned word that reads all the keys gets its picks added, each
      // worth 1 / t9/learned_code_prior of all the lines together (a tenth: a word picked once or twice does not pass
      // one that is clearly more usual, learned_evidence.h); picking the other word as often brings the model's order
      // back.
      double keys_sum = -std::numeric_limits<double>::infinity();
      for (const auto& ranked : final) keys_sum = log_add(keys_sum, ranked.first);
      const T9Line* model_top = final.front().second.get();
      bool moved = false;
      for (auto& ranked : final) {
        double picks = 0;
        for (const auto& entry : learned)
          if (entry->text == ranked.second->text && entry->code == ranked.second->code && spelled_word(entry))
            picks = std::max(picks, entry->choices);  // the choices made on these keys (learned_evidence.h, 5.)
        if (!(picks > 0)) continue;
        choices[ranked.second.get()] = picks;
        ranked.first = cyime::LearnedKeysScore(ranked.first, picks, keys_sum, o.t9_learned_code_prior_);
        moved = true;
      }
      if (moved) {
        std::stable_sort(final.begin(), final.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
        if (final.front().second.get() != model_top) displaced_line = model_top;
      }
    } else if (sum > 0 && std::isfinite(mass)) {
      const T9Line* model_top = final.front().second.get();
      const double kappa = o.t9_ngram_user_input_weight_ * sum / (kOldPick + sum);
      const double most = *std::max_element(user.begin(), user.end());
      const double winners = static_cast<double>(std::count(user.begin(), user.end(), most));
      for (size_t i = 0; i < final.size(); ++i) {
        if (!eligible(final[i].second)) continue;
        // A single character not picked keeps its score (a whole syllable has dozens of them), so the model's best
        // character stays next in line behind the picked one and is shown second (T9Path::displaced).
        const auto& text = final[i].second->text;
        const bool single = cyime::SafeDistance(text.begin(), text.end()) == 1;
        final[i].first = log_add((single ? 0.0 : std::log(1 - kappa)) + final[i].first,
            user[i] == most ? std::log(kappa / winners) + mass : -std::numeric_limits<double>::infinity());
      }
      std::stable_sort(final.begin(), final.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
      if (final.front().second.get() != model_top) displaced_line = model_top;
    }
  }
  // Nine keys, which word leads after the text before it (learned_context.h, Leads; 2026-12-22). The letter layouts
  // ask this in the menu (PreferInContext); nine keys' lines are sentences there, so until now a place counted here
  // only through LearnedContext::Bonus in the beam: the user's share among everything typed at the place, measured
  // from the model's probability of the word. That is the rule for a word against the other ways to cut a sentence.
  // Between two words of the same keys it lifts the word the model finds rarer the most, whichever was typed there
  // more, it is weak by design (priors of 300 and 1000 choices), and the sentence model, which knows nothing of what
  // the user typed, ranks the lines again after it. Tablet, 1.16.14: 9443 taught 资格 thirty times and 一个 back; one
  // more pick of 资格 after 一个, and after 一个 资格 led from then on, with 一个 picked there three times as often
  // (the keys' own counts were level and the bonus decided); 权力 picked after 这个 in two sentences led the third in
  // the beam by 0.4 and the sentence model put 权利 back. Now the place decides as on the letter layouts. The lines
  // that are the first line with one word changed for another word of the same keys are that word's alternatives:
  // each has its share among them by the lines' scores without what places added, the choices made after the
  // characters before the word are added (kMenuPriorTwo, kMenuPriorOne), and the line with the most leads (a word
  // that reads all the keys is the case of one word). Only the leader moves; where it is not the line the scores
  // alone put first among these, the sentence model does not take the first place back (T9Path::pinned; a line
  // moved up counts as a learned word that displaced the model's line, as above); where nothing was typed after
  // these characters nothing changes.
  bool place_led = false;
  const T9Line* pinned_line = nullptr;  // the line the place put first; later reorderings must not move the pin
  const string deleted = q.translator ? T9TextRemovedAt(q.translator->LearnedBefore(q.start)) : string();
  if (learned_context && final.size() > 1 && nine_keys) {
    const auto as_typed = [&](const T9Line& line) {
      return !line.corrected && line.matched_length + 1e-9 >= static_cast<double>(total);
    };
    // The words of a line, the last one first: each is the line that ends with it.
    const auto words_of = [](const T9Line& line) {
      vector<const T9Line*> words;
      for (const T9Line* at = &line; at && at->entry; at = at->previous.get()) words.push_back(at);
      return words;
    };
    const auto first = words_of(*final.front().second);
    if (!first.empty() && as_typed(*final.front().second)) {
      const size_t none = first.size();
      vector<vector<size_t>> others(first.size());  // by the word changed: the lines that change it
      for (size_t i = 1; i < std::min<size_t>(16, final.size()); ++i) {
        if (!as_typed(*final[i].second)) continue;
        const auto words = words_of(*final[i].second);
        if (words.size() != first.size()) continue;
        size_t changed = none;
        bool same = true;
        for (size_t k = 0; k < words.size() && same; ++k) {
          if (words[k]->end != first[k]->end) same = false;
          else if (words[k]->entry->text == first[k]->entry->text) continue;
          else if (changed != none) same = false;
          else changed = k;
        }
        if (same && changed != none) others[changed].push_back(i);
      }
      for (size_t k = first.size(); k-- > 0;) {
        if (others[k].empty() || !first[k]->previous) continue;
        const auto where = learned_context->At(learned_before + first[k]->previous->text);
        if (!where) continue;
        vector<size_t> at{0};
        vector<string> words{first[k]->entry->text};
        vector<double> shares{1.0};
        const double top = final.front().first - final.front().second->placed;
        for (const size_t i : others[k]) {
          at.push_back(i);
          words.push_back(words_of(*final[i].second)[k]->entry->text);
          shares.push_back(std::exp(final[i].first - final[i].second->placed - top));
        }
        // Which line the scores alone put first among these. For Leads the first line's share is not below any
        // other's: a word never loses by what was typed here (as Bonus), so a line that leads through its place is
        // level with the one it passed and the choices made here among these words decide.
        const size_t model = std::max_element(shares.begin(), shares.end()) - shares.begin();
        double sum = 0;
        for (auto& share : shares) sum += share = std::min(share, 1.0);
        for (auto& share : shares) share /= sum;
        const size_t leads = cyime::LearnedContext::Leads(where, words, shares);
        // Not the one just deleted here: the models choose (T9SetTextRemoved).
        if (T9BeginsWith(final[at[leads]].second->text, deleted)) continue;
        if (!leads && !model) continue;  // the scores alone and the choices made here agree on the first line
        // The choices made here decided between these lines, or the first line led by them against the scores.
        place_led = true;
        if (const size_t winner = at[leads]) {
          displaced_line = final.front().second.get();
          final[winner].first = final.front().first + 1e-6;
          std::rotate(final.begin(), final.begin() + winner, final.begin() + winner + 1);
        }
        pinned_line = final.front().second.get();
        break;
      }
    }
  }
  // Both the beam's user probability and the whole-input bonus can put a
  // one-off pick first. Keep it available directly behind the best competing
  // reading. Change only the output scores, never the reusable prefix states.
  auto unconfirmed = [&](const auto& ranked) {
    const auto& line = *ranked.second;
    return std::any_of(tentative.begin(), tentative.end(), [&](const auto& pick) {
      return pick->text == line.text && pick->code == line.code;
    });
  };
  if (!tentative.empty() && final.size() > 1) {
    if (unconfirmed(final.front())) {
      auto alternative = std::find_if(final.begin() + 1, final.end(), [&](const auto& ranked) {
        const auto& line = *ranked.second;
        return !line.corrected && line.matched_length + 1e-9 >= total &&
               line.code.size() == final.front().second->code.size() &&
               line.text != final.front().second->text && !unconfirmed(ranked);
      });
      // A rare word may already be the natural continuation (硫 + 磺).
      // Never demote it just because the user accepted that suggestion.
      auto base_score = [&](const string& text) {
        const auto& root = *states.at(0).front();
        const auto id = o.t9_ngram_->Id(text);
        return root.lm_id == ::T9NgramModel::kUnseen
                   ? o.t9_ngram_->Start(id, o.t9_ngram_sentence_start_)
                   : o.t9_ngram_->LogProb3(root.lm_prev, root.lm_id, id);
      };
      if (alternative != final.end() && (!o.t9_ngram_ ||
          base_score(alternative->second->text) > base_score(final.front().second->text))) {
        displaced_line = final.front().second.get();
        alternative->first = final.front().first + 1e-6;
        std::rotate(final.begin(), alternative, alternative + 1);
      }
    }
  }
  // A typed character can finish the last committed token. A word model
  // counts 解封 as one token, so P(封 | 解) alone can lose to a stray 解 + 葑.
  // Only join a standalone final character, never split an existing word
  // (了解). Compare with the best split reading, including its context.
  if (o.t9_ngram_ && final.size() > 1 && final.front().second->code.size() == 1 &&
      !o.t9_left_context_.empty() && o.t9_left_context_[0] == '\x1e' &&
      o.t9_left_context_.size() > 1 && nine_keys) {
    const auto& model = *o.t9_ngram_;
    const auto& root = *states.at(0).front();
    const auto& top = *final.front().second;
    auto at = o.t9_left_context_.end();
    cyime::SafePrior(at, o.t9_left_context_.begin());
    const string left(at, o.t9_left_context_.end());
    const auto learned = learned_whole.find(static_cast<int>(total));
    const bool preferred = learned != learned_whole.end() && !unconfirmed(final.front()) &&
        std::any_of(learned->second.begin(), learned->second.end(), [&](const auto& e) {
          return e->text == top.text && e->code == top.code;
        });
    if (!preferred && root.lm_id != ::T9NgramModel::kUnseen && root.lm_id == model.Id(left) &&
        !top.corrected && top.matched_length + 1e-9 >= total) {
      const double separate = model.Start(root.lm_id, false);
      const double split = model.LogProb3(root.lm_prev, root.lm_id, model.Id(top.text));
      // Demand a clear advantage (20:1) over the split interpretation. An
      // existing compound with the current leader also competes on equal terms.
      double best = separate + split + std::log(20.0);
      auto winner = final.end();
      for (auto it = final.begin(); it != final.end(); ++it) {
        const auto& line = *it->second;
        if (line.code.size() != 1 || line.corrected || line.matched_length + 1e-9 < total ||
            cyime::SafeDistance(line.text.begin(), line.text.end()) != 1) continue;
        const auto joined = model.Id(left + line.text);
        if (joined == ::T9NgramModel::kUnseen) continue;
        const double score = model.Start(joined, false);
        if (score > best) { best = score; winner = it; }
      }
      if (winner != final.end() && winner != final.begin()) {
        winner->first = final.front().first + 1e-6;
        std::rotate(final.begin(), winner, winner + 1);
      }
    }
  }
  // Input that can end in a sentence-final particle (吗, 呢, 吧…: one of the first sentences ends with one) is
  // most likely typed to its end, so the end of the sentence counts there: 我们吗 over 我们那, 礼貌吗 over
  // 礼貌嘛. Other input keeps t9/ngram_eos_weight; it may still be typed on.
  if (o.t9_ngram_ && o.t9_final_particles_ && o.t9_particle_eos_weight_ > 0) {
    const size_t window = std::min<size_t>(final.size(), 3);
    const bool particle_end = std::any_of(final.begin(), final.begin() + window, [&](const auto& ranked) {
      return ranked.second->entry && o.t9_final_particles_->count(ranked.second->entry->text);
    });
    if (particle_end) {
      for (auto& ranked : final)
        ranked.first += o.t9_particle_eos_weight_ *
            o.t9_ngram_->LogProb3(ranked.second->lm_prev, ranked.second->lm_id, o.t9_ngram_->Eos());
      std::stable_sort(final.begin(), final.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
    }
  }
  if (correction_quota) {
    vector<std::pair<double, an<T9Line>>> kept;
    size_t typed = 0, slips = 0;
    for (auto& ranked : final) {
      auto& count = ranked.second->corrected ? slips : typed;
      if (count < (ranked.second->corrected ? kCorrectedSentences : effective_result_budget)) { ++count; kept.push_back(std::move(ranked)); }
      else if (ranked.second->searched) kept.push_back(std::move(ranked));
    }
    final.swap(kept);
  } else if (final.size() > effective_result_budget) {
    final.erase(std::remove_if(final.begin() + static_cast<std::ptrdiff_t>(effective_result_budget), final.end(),
                               [](const auto& ranked) { return !ranked.second->searched; }), final.end());
  }
  // CyIME (2026-11-26): a learned phrase that reads all the keys and is no word of the model (a sentence committed
  // before: 石棉肺的吗) leads by its user weight, and with one sentence shown (t9/display_sentences) the sentence the
  // model builds itself was not offered again (是免费的吗 was gone after one slip of the finger). That sentence is
  // shown right behind the learned one when it reads otherwise, as on the other layouts (ScriptTranslation::Evaluate).
  if (!displaced_line && o.t9_ngram_ && final.size() > 1) {
    auto learned_whole_line = [&](const an<T9Line>& line) {
      return line->entry && line->entry->commit_count > 0 && !(line->previous && line->previous->entry);
    };
    const auto& top = final.front().second;
    if (learned_whole_line(top) && cyime::SafeDistance(top->text.begin(), top->text.end()) >= 2 &&
        o.t9_ngram_->Id(top->text) == ::T9NgramModel::kUnseen) {
      for (size_t i = 1; i < final.size(); ++i) {
        const auto& line = final[i].second;
        if (learned_whole_line(line)) continue;  // another learned phrase: the dictionary words list it
        if (line->text != top->text) displaced_line = line.get();
        break;
      }
    }
  }
  // A learned whole phrase can share a system path with no commit counts
  // on its individual words. Other layouts also call this decoder on pause.
  // A first line the user's choices at its place put there is not reviewed: the review swaps the first two lines
  // when they are close, and the pin would then hold the line the choices did not pick.
  if (o.t9_joint_ && o.t9_ngram_ && !displaced_line && !learned_whole.count(total) && !place_led &&
      total >= 8 && total == input.size() && nine_keys)
    T9ReviewLongSentence(final, total, evidence);
  // A new domain term can displace the ordinary homophone from the two
  // displayed sentences. Keep the best competing reading of the same
  // syllables when it is close to second, never displacing a learned choice.
  if (!domain.empty() && final.size() > 2 && !learned_whole.count(total)) {
    const auto& best = *final.front().second;
    const bool term = std::any_of(domain.begin(), domain.end(), [&](const auto& hit) {
      return hit.first == total && best.entry && best.previous && best.previous->entry &&
             best.entry->text == hit.second->right && best.previous->entry->text == hit.second->left;
    });
    if (term && !best.corrected && best.code != final[1].second->code &&
        (evidence || !final[1].second->entry->commit_count)) {
      for (size_t i = 2; i < final.size() && final[i].first >= final[1].first - std::log(10.0); ++i) {
        const auto& alt = *final[i].second;
        if (alt.corrected || alt.code != best.code || alt.matched_length + 1e-9 < total) continue;
        final[i].first = std::min(final[0].first, final[1].first + 1e-6);
        std::rotate(final.begin() + 1, final.begin() + i, final.begin() + i + 1);
        break;
      }
    }
  }
  vector<T9Path> paths;
  double coverage = 0;
  for (const auto& ranked : final)
    coverage = std::max(coverage, std::min(1.0, ranked.second->matched_length / total));
  auto add_path = [&](double rank, const an<T9Line>& line, bool border) {
    auto sentence = New<Sentence>(q.translator->language());
    vector<an<T9Line>> components;
    for (auto cursor = line; cursor && cursor->entry; cursor = cursor->previous)
      components.push_back(cursor);
    for (auto it = components.rbegin(); it != components.rend(); ++it)
      sentence->Extend(*(*it)->entry, (*it)->end, (*it)->score);
    sentence->set_weight(rank);
    // All hypotheses in this translation share a match-coverage baseline,
    // preserving monotonic scores. Exact English can outrank an all-abbreviated
    // Chinese stream (e.g. two keys), without a forced language/source slot.
    sentence->set_quality(coverage + 0.1 *
                           (0.5 + std::atan(rank / 10.0) / 3.141592653589793));
    // The experimental KV scorer only sees complete, unlearned numeric
    // readings. Cache this with the path so an idle refresh has the same set.
    const size_t min_kv_syl = static_cast<size_t>(std::max(4, o.t9_sentence_min_syllables_));
    const bool spelt_out = line->matched_length + 1e-9 >= total;
    const bool eligible = kv && o.t9_joint_ && !displaced_line && !learned_whole.count(total) &&
        total == input.size() && pause_scores && !line->unsupported_slip &&
        line->code.size() >= min_kv_syl && line->code.size() <= T9MostCharacters() &&
        (line->code.size() >= 5 || components.size() >= 2) &&
        !std::any_of(components.begin(), components.end(), [&](const auto& part) {
          return (!evidence && part->entry->commit_count > 0) || part->entry->IsPredictiveMatch();
        });
    const bool kv_eligible = eligible && spelt_out;
    const double end = border ? 100 * line->slips + line->slip_cost : T9_SENTENCE_DUMPED && o.t9_joint_ && o.t9_ngram_
        ? o.t9_ngram_->LogProb3(line->lm_prev, line->lm_id, o.t9_ngram_->Eos()) : 0.0;
    const bool displaced = line.get() == displaced_line || (pieces_line && !displaced_line && line.get() == pieces_line);
    paths.push_back({*sentence, line->prior, coverage, displaced, kv_eligible, border, eligible && !spelt_out,
                     eligible && !spelt_out && !border && T9SpeltButLast(syllables, line->code, total), end});
    paths.back().pinned = place_led && !border && line.get() == pinned_line;
    paths.back().searched = line->searched;
    paths.back().learned_whole = learned_whole.count(total) > 0;
    if (shorthand) searched.paid.emplace(line->text, line->paid);
    if (const auto made_here = choices.find(line.get()); made_here != choices.end())
      paths.back().choices = made_here->second;
  };
  for (const auto& [rank, line] : final)
    if (paths.size() < effective_result_budget || line->searched) add_path(rank, line, false);
  for (const auto& [rank, line] : border_lines) add_path(rank, line, true);
  restore(paths);
  // (A search that was cut short is not what these keys come to.)
  if (cache && !slip_sentences && !search_failed && !search_partial && !slips_partial) {
    size_t bytes = paths.capacity() * sizeof(T9Path);
    for (const auto& path : paths) bytes += T9SentenceBytes(path.sentence);
    cache->results.Put(cache_key, std::move(paths), bytes);
  }
  return !sentences->empty();
}

}  // namespace rime
