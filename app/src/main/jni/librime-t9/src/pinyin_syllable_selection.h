#ifndef CYIME_PINYIN_SYLLABLE_SELECTION_H_
#define CYIME_PINYIN_SYLLABLE_SELECTION_H_

#include <algorithm>
#include <cstdint>
#include <iomanip>
#include <map>
#include <memory>
#include <sstream>
#include <set>
#include <string>
#include <string_view>
#include <vector>
#include <rime/algo/syllabifier.h>
#include <rime/candidate.h>
#include <rime/context.h>
#include <rime/dict/dictionary.h>
#include <rime/dict/corrector.h>
#include <rime/engine.h>
#include <rime/gear/translator_commons.h>
#include <rime/menu.h>
#include <rime/schema.h>
#include <rime/ticket.h>
#include "exact_letter_mask.h"
#include "t9_rail_choice.h"

namespace cyime {
namespace pinyin_selection {

// A session-local constraint, never a spelling rewrite. The underscore makes
// Rime discard it at the schema boundary. The engine update hook preserves
// an unchanged selected prefix across suffix edits, while dropping damaged
// readings immediately so that clearing/retyping cannot revive an old selection.
inline constexpr const char* kProperty = "_cyime_pinyin_syllable_lock_v1";
inline constexpr const char* kAppliedProperty = "_cyime_pinyin_syllable_applied_v1";
// Local sentence editing includes initials even alongside a complete spelling.
inline constexpr const char* kAllowAbbreviationProperty = "_cyime_sentence_allow_abbreviation";

// One chosen reading. Like nine-key choices, readings are chosen one after
// another: each span starts where the previous one ended (after delimiters).
struct Span {
  size_t start = 0;
  size_t end = 0;
  rime::SyllableId syllable = -1;
  // #573: readings that 模糊音 put on the same keys as the chosen one (jin when
  // jing is chosen with in/ing on). They stay, behind every candidate of the
  // chosen reading (kFuzzyEquivalentPenalty), instead of vanishing.
  std::vector<rime::SyllableId> fuzzy;
};

// Far below any dictionary weight difference: the chosen reading's candidates
// all come first, the fuzzy equivalents after them.
inline constexpr double kFuzzyEquivalentPenalty = -20.0;

struct Lock {
  std::string schema;
  std::string input;
  std::string confirmed_text;
  uint64_t epoch = 0;
  uint32_t dictionary_checksum = 0;
  uint32_t schema_checksum = 0;
  size_t confirmed = 0;
  std::vector<Span> spans;
};

struct Option {
  rime::SyllableId syllable = -1;
  std::string pinyin;
  size_t start = 0;
  size_t end = 0;
  bool selected = false;
  // Reached through a 模糊音 rule (fuzz/), not the typed spelling itself.
  bool fuzzy = false;
};

// One form for readings that the 模糊音 groups (SpellingPatches.Fuzzy) join:
// z/zh c/ch s/sh, n/l r/l f/h, an/ang en/eng in/ing ian/iang uan/uang.
inline std::string FuzzyKey(std::string reading) {
  if (reading.size() >= 2 && reading[1] == 'h' &&
      (reading[0] == 'z' || reading[0] == 'c' || reading[0] == 's')) reading.erase(1, 1);
  else if (!reading.empty() && (reading[0] == 'n' || reading[0] == 'r')) reading[0] = 'l';
  else if (!reading.empty() && reading[0] == 'h') reading[0] = 'f';
  const auto n = reading.size();
  if (n >= 3 && reading.compare(n - 2, 2, "ng") == 0 &&
      (reading[n - 3] == 'a' || reading[n - 3] == 'e' || reading[n - 3] == 'i')) reading.pop_back();
  return reading;
}

inline std::string ConfirmedText(const rime::Context& context) {
  const auto confirmed = context.composition().GetConfirmedPosition();
  std::string text;
  for (const auto& segment : context.composition()) {
    if (segment.end > confirmed || segment.status < rime::Segment::kSelected)
      break;
    if (auto candidate = segment.GetSelectedCandidate()) text += candidate->text();
  }
  return text;
}

inline std::string Encode(const Lock& lock) {
  std::ostringstream out;
  out << 3 << ' ' << std::quoted(lock.schema) << ' ' << std::quoted(lock.input)
      << ' ' << std::quoted(lock.confirmed_text) << ' ' << lock.epoch << ' '
      << lock.dictionary_checksum << ' ' << lock.schema_checksum << ' '
      << lock.confirmed << ' ' << lock.spans.size();
  for (const auto& span : lock.spans) {
    out << ' ' << span.start << ' ' << span.end << ' ' << span.syllable << ' ' << span.fuzzy.size();
    for (const auto id : span.fuzzy) out << ' ' << id;
  }
  return out.str();
}

inline bool Decode(const std::string& value, Lock* lock) {
  if (value.empty() || !lock) return false;
  std::istringstream in(value);
  unsigned version = 0;
  size_t count = 0;
  Lock parsed;
  if (!(in >> version >> std::quoted(parsed.schema) >> std::quoted(parsed.input)
        >> std::quoted(parsed.confirmed_text) >> parsed.epoch
        >> parsed.dictionary_checksum >> parsed.schema_checksum
        >> parsed.confirmed >> count) ||
      version != 3 || count == 0 || count > parsed.input.size()) {
    return false;
  }
  size_t previous_end = parsed.confirmed;
  for (size_t i = 0; i < count; ++i) {
    Span span;
    size_t fuzzy = 0;
    if (!(in >> span.start >> span.end >> span.syllable >> fuzzy) || span.syllable < 0 ||
        span.start >= span.end || span.end > parsed.input.size() || fuzzy > 64 ||
        (i == 0 ? span.start != parsed.confirmed : span.start < previous_end)) return false;
    for (size_t j = 0; j < fuzzy; ++j) {
      rime::SyllableId id = -1;
      if (!(in >> id) || id < 0) return false;
      span.fuzzy.push_back(id);
    }
    previous_end = span.end;
    parsed.spans.push_back(span);
  }
  in >> std::ws;
  if (!in.eof()) return false;
  *lock = std::move(parsed);
  return true;
}

inline std::string Delimiters(const rime::Schema* schema) {
  std::string delimiters = " '";
  if (schema && schema->config()) schema->config()->GetString("speller/delimiter", &delimiters);
  return delimiters;
}

// Delimiters typed after a reading belong to it, as in Rime's own graph edges.
inline size_t SkipDelimiters(const std::string& input, size_t position,
                             const std::string& delimiters, size_t limit) {
  limit = std::min(limit, input.size());
  while (position < limit && delimiters.find(input[position]) != std::string::npos) ++position;
  return position;
}

// Readings that lie before the composition caret. Moving the caret into a
// chosen reading pauses it and the ones after it; moving out restores them.
inline size_t ActiveSpans(const Lock& lock, size_t caret) {
  size_t active = 0;
  while (active < lock.spans.size() && lock.spans[active].end <= caret) ++active;
  return active;
}

// Whether a reading chosen on the left rail is in force before the caret: the reader asked for Chinese there, so
// English words and mixed sentences for the same letters are not offered (12-10 他：「我选了 bei 为什么…反而是一堆英文」).
// Off in ascii mode, after the rail choice is undone, and while the caret sits inside the chosen reading.
inline bool HasActiveSelection(const rime::Context& context, const rime::Schema* schema) {
  if (!schema || context.get_option("ascii_mode")) return false;
  Lock lock;
  if (!Decode(context.get_property(kProperty), &lock) || lock.schema != schema->schema_id() ||
      lock.input != context.input()) return false;
  return ActiveSpans(lock, context.caret_pos()) > 0;
}

inline void ClearLock(rime::Context* context) {
  if (!context) return;
  if (!context->get_property(kProperty).empty()) context->set_property(kProperty, "");
  if (!context->get_property(kAppliedProperty).empty())
    context->set_property(kAppliedProperty, "");
}

// Runs before the engine composes an updated Context. Comparing the protected
// raw prefix at every edit (including Clear) prevents delete/retype ABA, while
// appending or removing only the unselected suffix keeps the chosen reading.
inline void BeforeContextUpdate(rime::Context* context, const rime::Schema* schema) {
  if (!context) return;
  const auto exact = context->get_property(exact_letter::kProperty);
  if (!exact.empty()) {
    const auto updated = !schema || context->get_option("ascii_mode") ? std::string() :
        exact_letter::AfterEdit(exact, context->input(), context->caret_pos());
    if (updated != exact) context->set_property(exact_letter::kProperty, updated);
  }
  const auto value = context->get_property(kProperty);
  if (value.empty()) return;
  Lock lock;
  if (!schema || !Decode(value, &lock) || context->get_option("ascii_mode") ||
      schema->schema_id() != lock.schema || context->input().empty() ||
      context->composition().GetConfirmedPosition() != lock.confirmed ||
      ConfirmedText(*context) != lock.confirmed_text) {
    ClearLock(context);
    return;
  }
  // Keep the readings whose code is untouched; an edit inside one drops it and
  // every reading after it, never the readings before it.
  const auto& input = context->input();
  size_t same = 0;
  while (same < input.size() && same < lock.input.size() && input[same] == lock.input[same]) ++same;
  size_t kept = 0;
  while (kept < lock.spans.size() && lock.spans[kept].end <= same) ++kept;
  if (kept == 0) {
    ClearLock(context);
    return;
  }
  if (kept != lock.spans.size() || lock.input != input ||
      lock.epoch != context->composition_epoch()) {
    lock.spans.resize(kept);
    lock.input = context->input();
    lock.epoch = context->composition_epoch();
    context->set_property(kProperty, Encode(lock));
    if (!context->get_property(kAppliedProperty).empty())
      context->set_property(kAppliedProperty, "");
  }
}

// OnSelect has paths that call Compose directly, or only Forward when the
// entire input was selected. Do not wait for a subsequent update/translation.
// A word that covers exactly the first chosen readings keeps the readings
// chosen after it, as the rest of the code is still waiting for its word.
inline void BeforeCandidateSelection(rime::Context* context) {
  if (!context) return;
  Lock lock;
  const auto& composition = context->composition();
  if (composition.empty() || !Decode(context->get_property(kProperty), &lock) ||
      lock.input != context->input() || lock.epoch != context->composition_epoch()) {
    ClearLock(context);
    return;
  }
  const auto& segment = composition.back();
  const auto candidate = segment.GetSelectedCandidate();
  std::string confirmed_text;
  for (size_t i = 0; i + 1 < composition.size(); ++i) {
    if (composition[i].status < rime::Segment::kSelected) break;
    if (auto previous = composition[i].GetSelectedCandidate()) confirmed_text += previous->text();
  }
  size_t first = 1;
  while (candidate && first < lock.spans.size() && lock.spans[first].start != candidate->end()) ++first;
  if (!candidate || segment.start != lock.confirmed || confirmed_text != lock.confirmed_text ||
      first >= lock.spans.size()) {
    ClearLock(context);
    return;
  }
  lock.spans.erase(lock.spans.begin(), lock.spans.begin() + first);
  lock.confirmed = candidate->end();
  lock.confirmed_text = confirmed_text + candidate->text();
  context->set_property(kProperty, Encode(lock));
  if (!context->get_property(kAppliedProperty).empty())
    context->set_property(kAppliedProperty, "");
}

inline bool Matches(const Lock& lock, const rime::Context& context,
                    const rime::Schema& schema, const rime::Prism& prism) {
  return !context.get_option("ascii_mode") && lock.schema == schema.schema_id() &&
         lock.input == context.input() && lock.epoch == context.composition_epoch() &&
         lock.dictionary_checksum == prism.dict_file_checksum() &&
         lock.schema_checksum == prism.schema_file_checksum() &&
         lock.confirmed == context.composition().GetConfirmedPosition() &&
         lock.confirmed_text == ConfirmedText(context) &&
         !lock.spans.empty() && lock.spans.front().start == lock.confirmed;
}

inline bool ReadLock(rime::Context* context, const rime::Schema* schema,
                     const rime::Prism& prism, Lock* lock) {
  if (!context || !schema || !lock) return false;
  const auto value = context->get_property(kProperty);
  if (value.empty()) return false;
  if (Decode(value, lock) && Matches(*lock, *context, *schema, prism)) return true;
  ClearLock(context);
  return false;
}

// Rebuild pointer-bearing indices after pruning edges. Copying the old index
// would retain dangling EdgeProperties pointers into erased syllable paths.
inline void RebuildIndices(rime::SyllableGraph* graph) {
  graph->indices.clear();
  for (const auto& start : graph->edges) {
    for (auto end = start.second.rbegin(); end != start.second.rend(); ++end) {
      for (const auto& spelling : end->second) {
        graph->indices[start.first][spelling.first].push_back(&spelling.second);
      }
    }
  }
}

// Pure graph operation, also used by the native regression probe. Span ends
// include any trailing speller delimiters, exactly as Rime's graph does.
inline bool ConstrainGraph(rime::SyllableGraph* graph, size_t start, size_t end,
                           rime::SyllableId syllable, bool allow_partial = false,
                           const std::vector<rime::SyllableId>& fuzzy = {}) {
  if (!graph || start >= end || end > graph->input_length) return false;
  auto from = graph->edges.find(start);
  if (from == graph->edges.end()) return false;
  auto to = from->second.find(end);
  if (to == from->second.end()) return false;
  auto target = to->second.find(syllable);
  if (target == to->second.end() || (target->second.type >= rime::kAbbreviation &&
      !(allow_partial && (target->second.type == rime::kAbbreviation ||
                          target->second.type == rime::kCompletion)))) return false;
  auto chosen = target->second;
  chosen.ambiguous_source_positions.clear();
  if (chosen.is_correction) {
    chosen.is_correction = false;
    chosen.cyime_edit = false;
    chosen.credibility = 0.0;
  }
  // #573: the 模糊音 equivalents still on these keys, ranked after the chosen reading.
  std::vector<std::pair<rime::SyllableId, rime::EdgeProperties>> equivalents;
  for (const auto id : fuzzy) {
    auto found = to->second.find(id);
    if (id == syllable || found == to->second.end() || found->second.type >= rime::kAbbreviation) continue;
    auto properties = found->second;
    properties.ambiguous_source_positions.clear();
    properties.credibility = std::min(properties.credibility, chosen.credibility) + kFuzzyEquivalentPenalty;
    equivalents.emplace_back(id, std::move(properties));
  }

  graph->indices.clear();
  for (auto source = graph->edges.begin(); source != graph->edges.end();) {
    for (auto edge = source->second.begin(); edge != source->second.end();) {
      if (edge->first <= start || source->first >= end) {
        ++edge;
      } else if (source->first == start && edge->first == end) {
        edge->second.clear();
        edge->second.emplace(syllable, chosen);
        for (const auto& equivalent : equivalents) edge->second.emplace(equivalent.first, equivalent.second);
        ++edge;
      } else {
        edge = source->second.erase(edge);
      }
    }
    if (source->second.empty()) source = graph->edges.erase(source);
    else ++source;
  }
  for (auto vertex = graph->vertices.upper_bound(start);
       vertex != graph->vertices.end() && vertex->first < end;) {
    vertex = graph->vertices.erase(vertex);
  }
  graph->vertices[start] = rime::kNormalSpelling;
  graph->vertices[end] = chosen.type;
  RebuildIndices(graph);
  return true;
}

// Called only in the script translator, after its actual graph has been built.
// A valid lock that cannot be represented must yield no translation; silently
// ignoring it would show candidates for a different pronunciation.
inline bool ApplyGraphLock(rime::Context* context, rime::Schema* schema,
                           rime::Prism& prism, size_t segment_start,
                           rime::SyllableGraph* graph, bool* constrained = nullptr) {
  if (constrained) *constrained = false;
  Lock lock;
  if (!ReadLock(context, schema, prism, &lock)) return true;
  // Moving the composition caret into a chosen syllable pauses it and the
  // ones after it. Moving it out again restores them without rewriting code.
  const size_t active = ActiveSpans(lock, context->caret_pos());
  if (active == 0) return true;
  const size_t lock_start = lock.spans.front().start;
  const size_t lock_end = lock.spans[active - 1].end;
  if (segment_start >= lock_end || segment_start + graph->input_length <= lock_start)
    return true;
  bool applied = segment_start <= lock_start &&
      lock_end <= segment_start + graph->input_length;
  for (size_t i = 0; applied && i < active; ++i) {
    // Select already validated this specific syllable and span against the prism.
    applied = ConstrainGraph(graph, lock.spans[i].start - segment_start,
                             lock.spans[i].end - segment_start, lock.spans[i].syllable,
                             /* allow_partial = */ true,
                             lock.spans[i].fuzzy);
  }
  if (applied) {
    if (constrained) *constrained = true;
    context->set_property(kAppliedProperty, Encode(lock));
    return true;
  }
  graph->indices.clear();
  graph->edges.clear();
  graph->vertices.clear();
  graph->interpreted_length = 0;
  return false;
}

// Append a separately syllabified part using offsets into the unchanged raw
// input. Edge indices point inside maps, so only rebuild them after all parts
// have been copied into their final owner.
inline void AppendGraph(const rime::SyllableGraph& part, size_t offset,
                        rime::SyllableGraph* graph) {
  for (const auto& vertex : part.vertices)
    graph->vertices[vertex.first + offset] = vertex.second;
  for (const auto& source : part.edges) {
    for (const auto& edge : source.second) {
      auto& destination = graph->edges[source.first + offset][edge.first + offset];
      for (const auto& spelling : edge.second) {
        auto properties = spelling.second;
        properties.end_pos += offset;
        std::set<size_t> ambiguous;
        for (const auto position : properties.ambiguous_source_positions)
          ambiguous.insert(position + offset);
        properties.ambiguous_source_positions = std::move(ambiguous);
        destination.emplace(spelling.first, std::move(properties));
      }
    }
  }
}

// Numeric input can be fuzzy, but the rail already offered those alternate
// readings. Do not expand a chosen spelling a second time. Preserve every
// normal reading of the spelling (tones, double-pinyin aliases) and let
// initials with only abbreviated edges keep their normal completion logic.
inline void ApplyRailChoice(rime::Context* context, const std::string& input,
                            size_t segment_start, rime::SyllableGraph* graph) {
  if (!context || input.empty() || input.front() < 'a' || input.front() > 'z') return;
  const auto prefix = context->get_property(cyime::kRailChoice);
  if (prefix.size() <= segment_start || context->input().compare(0, prefix.size(), prefix) != 0 ||
      (segment_start && prefix[segment_start - 1] != '\'')) return;
  bool changed = false;
  for (size_t start = 0; start < input.size() && segment_start + start < prefix.size();) {
    auto end = input.find('\'', start);
    if (end == std::string::npos) end = input.size();
    if (end + segment_start > prefix.size() ||
        prefix.compare(start + segment_start, end - start, input, start, end - start) != 0) break;
    const size_t next = end < input.size() ? end + 1 : end;
    auto from = graph->edges.find(start);
    if (from != graph->edges.end()) {
      auto to = from->second.find(next);
      if (to != from->second.end()) {
        auto& spellings = to->second;
        auto exact = [](const auto& item) {
          return item.second.type == rime::kNormalSpelling && !item.second.is_correction;
        };
        if (std::any_of(spellings.begin(), spellings.end(), exact)) {
          for (auto it = spellings.begin(); it != spellings.end();) {
            if (exact(*it)) { ++it; continue; }
            if (!changed) graph->indices.clear();
            changed = true;
            it = spellings.erase(it);
          }
        }
      }
    }
    start = next;
  }
  if (changed) RebuildIndices(graph);
}

// An explicit syllable boundary must participate BEFORE global pruning. For
// example ni+n must remain available after choosing ni, even though the normal
// unselected graph prefers the complete syllable nin and removes that path.
// Reuse the translator's own builder so completion/correction/strict options
// are identical; no synthetic delimiter or full-pinyin replacement is written.
inline size_t BuildGraph(rime::Syllabifier& builder, const std::string& raw,
                         rime::Prism& prism, rime::Context* context,
                         rime::Schema* schema, size_t segment_start,
                         rime::SyllableGraph* graph,
                         rime::SyllableGraphCache* cache, bool* constrained) {
  const auto exact = context ? exact_letter::Segment(context->get_property(exact_letter::kProperty),
      context->input(), segment_start, raw) : std::string();
  const auto& input = exact.empty() ? raw : exact;
  if (constrained) *constrained = !exact.empty();
  Lock lock;
  const size_t active = ReadLock(context, schema, prism, &lock)
      ? ActiveSpans(lock, context->caret_pos()) : 0;
  if (active == 0 || segment_start >= lock.spans[active - 1].end ||
      segment_start + input.size() <= lock.spans.front().start) {
    const auto consumed = static_cast<size_t>(builder.BuildSyllableGraph(
        input, prism, graph, exact.empty() ? cache : nullptr));
    ApplyRailChoice(context, input, segment_start, graph);
    return consumed;
  }
  if (constrained) *constrained = true;
  const auto fail = [&]() -> size_t {
    graph->indices.clear();
    graph->edges.clear();
    graph->vertices.clear();
    graph->input_length = input.size();
    graph->interpreted_length = 0;
    return 0;
  };
  if (segment_start > lock.spans.front().start ||
      lock.spans[active - 1].end > segment_start + input.size() ||
      context->input().compare(segment_start, raw.size(), raw) != 0) return fail();
  const size_t start = lock.spans.front().start - segment_start;
  // A newly typed delimiter belongs to the preceding graph edge, just as in
  // ordinary Rime syllabification. It need not enlarge the immutable lock span.
  const auto delimiters = Delimiters(schema);
  rime::SyllableGraph before;
  if (start != 0 && static_cast<size_t>(builder.BuildSyllableGraph(
          input.substr(0, start), prism, &before)) != start) return fail();
  std::vector<std::pair<size_t, rime::SyllableGraph>> chosen(active);
  size_t end = start;
  for (size_t i = 0; i < active; ++i) {
    // Each later reading was chosen right where the previous one ended.
    if (lock.spans[i].start - segment_start != end) return fail();
    const size_t chosen_end = SkipDelimiters(
        input, lock.spans[i].end - segment_start, delimiters, input.size());
    const size_t chosen_length = chosen_end - end;
    chosen[i].first = end;
    auto& part = chosen[i].second;
    const auto code = input.substr(end, chosen_length);
    if (static_cast<size_t>(builder.BuildSyllableGraph(code, prism, &part)) != chosen_length) return fail();
    // Older pinyin tables contain standalone m/n. Global pruning then removes
    // mei/ni even in an isolated segment. Restore only the explicitly chosen
    // abbreviation, with its original prism properties and exact raw span.
    const auto syllable = lock.spans[i].syllable;
    if (const auto from = part.indices.find(0);
        from == part.indices.end() || !from->second.count(syllable)) {
      int value;
      const auto key = code.substr(0, code.find_first_of(delimiters));
      bool strict = false;
      schema->config()->GetBool("translator/strict_spelling", &strict);
      if (!strict && SkipDelimiters(code, key.size(), delimiters, code.size()) == code.size() &&
          prism.GetValue(key, &value)) {
        for (auto item = prism.QuerySpelling(value); !item.exhausted(); item.Next()) {
          if (item.syllable_id() != syllable || item.properties().type != rime::kAbbreviation ||
              item.properties().is_correction) continue;
          rime::EdgeProperties props(item.properties());
          props.end_pos = chosen_length;
          part.edges[0][chosen_length].emplace(syllable, props);
          break;
        }
      }
    }
    if (!ConstrainGraph(&part, 0, chosen_length, syllable,
                        /* allow_partial = */ true,
                        lock.spans[i].fuzzy)) return fail();
    end = chosen_end;
  }
  rime::SyllableGraph after;
  const size_t suffix_length = end < input.size()
      ? static_cast<size_t>(builder.BuildSyllableGraph(input.substr(end), prism, &after))
      : 0;
  graph->indices.clear();
  graph->edges.clear();
  graph->vertices.clear();
  graph->input_length = input.size();
  graph->interpreted_length = end + suffix_length;
  AppendGraph(before, 0, graph);
  for (const auto& part : chosen) AppendGraph(part.second, part.first, graph);
  AppendGraph(after, end, graph);
  RebuildIndices(graph);
  context->set_property(kAppliedProperty, Encode(lock));
  return graph->interpreted_length;
}

inline std::unique_ptr<rime::Dictionary> OpenDictionary(rime::Schema* schema) {
  if (!schema || !schema->config()) return nullptr;
  auto* config = schema->config();
  auto has_component = [&](const char* path, const std::string& component,
                           bool primary_namespace) {
    const auto list = config->GetList(path);
    if (!list) return false;
    for (const auto& item : *list) {
      const auto value = rime::As<rime::ConfigValue>(item);
      if (!value) continue;
      const auto& name = value->str();
      if (name == component ||
          (primary_namespace && name == component + "@translator") ||
          (!primary_namespace && name.compare(0, component.size() + 1,
                                              component + "@") == 0)) return true;
    }
    return false;
  };
  // Query the primary phonetic translator, not the physical key count. T9 has
  // its own stateful syllable-selection contract and must never enter this API.
  if (!has_component("engine/translators", "script_translator", true) ||
      has_component("engine/processors", "t9_processor", false)) return nullptr;
  std::string alphabet;
  if (!config->GetString("speller/alphabet", &alphabet) ||
      alphabet.find_first_of("abcdefghijklmnopqrstuvwxyz") == std::string::npos ||
      alphabet.find_first_of("0123456789") != std::string::npos) return nullptr;
  auto component = rime::Dictionary::Require("dictionary");
  if (!component) return nullptr;
  std::unique_ptr<rime::Dictionary> dictionary(
      component->Create(rime::Ticket(schema, "translator")));
  if (!dictionary || (!dictionary->loaded() && !dictionary->Load()) ||
      !dictionary->loaded() ||
      !dictionary->prism() || !dictionary->primary_table()) return nullptr;
  // Legacy deployed schemas lack language/scheme metadata. Their dictionary's
  // actual syllabary is the authority, independent of full/double/merged codes.
  // These Mandarin readings distinguish the shared pinyin table from kana and
  // alphabetic word tables without guessing schema or dictionary filenames.
  rime::Syllabary syllabary;
  if (!dictionary->primary_table()->GetSyllabary(&syllabary) ||
      syllabary.count("ni") == 0 || syllabary.count("hao") == 0 ||
      syllabary.count("zhong") == 0) return nullptr;
  return dictionary;
}

// Readings that start at [start] and end by the caret, from the prism itself.
inline std::vector<Option> OptionsAt(rime::Context* context, rime::Schema* schema, rime::Engine* engine,
                                     rime::Dictionary* dictionary, size_t start,
                                     const Lock* selected, bool* partial_only = nullptr) {
  std::vector<Option> result;
  std::vector<Option> initials;
  const bool include_all = context->get_property(kAllowAbbreviationProperty) == "1";
  const size_t caret = context->caret_pos();
  const auto delimiters = Delimiters(schema);
  bool strict = false;
  schema->config()->GetBool("translator/strict_spelling", &strict);
  const size_t code_start = SkipDelimiters(context->input(), start, delimiters, caret);
  if (code_start >= caret) return result;
  std::vector<rime::Prism::Match> matches;
  const auto exact = context->get_property(exact_letter::kProperty);
  const auto lookup = exact_letter::Lookup(exact, context->input()).substr(code_start, caret - code_start);
  dictionary->prism()->CommonPrefixSearch(lookup, &matches);
  std::set<std::pair<size_t, rime::SyllableId>> seen;
  // Query the authoritative prism before whole-input pruning: choosing ni from
  // nin is legitimate and locks ni+n rather than making ni disappear from UI.
  for (const auto& match : matches) {
    if (match.length == 0 || match.length > caret - code_start) continue;
    size_t end = code_start + match.length;
    while (end < caret && delimiters.find(context->input()[end]) != std::string::npos) ++end;
    for (auto spelling = dictionary->prism()->QuerySpelling(match.value);
         !spelling.exhausted(); spelling.Next()) {
      const auto properties = spelling.properties();
      const bool abbreviation = properties.type == rime::kAbbreviation;
      if (properties.type > rime::kAbbreviation || properties.is_correction ||
          (strict && abbreviation && !include_all) ||
          (strict && end == caret && properties.type != rime::kNormalSpelling && !abbreviation)) continue;
      const auto syllable = spelling.syllable_id();
      if (!seen.emplace(end, syllable).second) continue;
      const auto pinyin = dictionary->primary_table()->GetSyllableById(syllable);
      if (pinyin.empty()) continue;
      auto& choices = abbreviation && !include_all ? initials : result;
      choices.push_back({syllable, pinyin, start, end,
          selected && std::any_of(selected->spans.begin(), selected->spans.end(),
              [&](const Span& span) {
                return span.start == start && span.end >= code_start + match.length &&
                       span.end <= end && span.syllable == syllable;
              }), properties.type == rime::kFuzzySpelling});
    }
  }
  // ym (displayed as y'm) has no complete first spelling. Offer the real
  // readings of y, without flooding a complete spelling like yi with all of y.
  // Standalone syllabic consonants (呒 m, 嗯 n) coexist with initial
  // readings in older dictionaries. Keep both, but never bury a full ni.
  if (!initials.empty() && std::all_of(result.begin(), result.end(), [](const Option& option) {
        return option.pinyin == "m" || option.pinyin == "n";
      })) {
    if (partial_only) *partial_only = true;
    const auto longest = std::max_element(initials.begin(), initials.end(),
        [](const Option& a, const Option& b) { return a.end < b.end; })->end;
    for (auto& option : initials)
      if (option.end == longest) result.push_back(std::move(option));
  }
  // A lone double-pinyin initial can produce candidates through completion
  // even with abbreviations off. Ask the same syllabifier as the translator,
  // only when the prism did not already yield a reading or correction is on.
  bool completion = true;
  schema->config()->GetBool("translator/enable_completion", &completion);
  const bool need_completion = result.empty() && completion && !strict;
  bool correction = false;
  std::unique_ptr<rime::Corrector> corrector;
  bool has_neighbors = !context->get_property("cyime_neighbors").empty();
  if (!has_neighbors && !context->get_option("_cyime_merged_neighbor_off")) {
    std::string merged_nb, merged_opt;
    if (schema->config()->GetString("translator/cyime_merged_key_neighbors", &merged_nb) && !merged_nb.empty()) {
      has_neighbors = !schema->config()->GetString("translator/cyime_merged_neighbor_option", &merged_opt) ||
                      merged_opt.empty() || context->get_option(merged_opt);
    }
  }
  if (engine && has_neighbors &&
      schema->config()->GetBool("translator/enable_correction", &correction) && correction) {
    auto component = rime::Corrector::Require("corrector");
    if (component) corrector.reset(component->Create(
        rime::Ticket(engine, "translator", "script_translator")));
  }
  if (need_completion || corrector) {
    rime::Syllabifier builder(delimiters, completion, strict);
    bool preserve_final_ne = false;
    if (!strict && schema->config()->GetBool("translator/preserve_final_ne", &preserve_final_ne) && preserve_final_ne)
      builder.PreserveFinalNe();
    if (corrector) builder.EnableCorrection(corrector.get());
    rime::SyllableGraph graph;
    builder.BuildSyllableGraph(std::string(lookup), *dictionary->prism(), &graph);
    auto from = graph.edges.find(0);
    if (from != graph.edges.end()) {
      for (const auto& edge : from->second) {
        const size_t end = code_start + edge.first;
        if (end > caret) continue;
        for (const auto& spelling : edge.second) {
          const auto& props = spelling.second;
          const bool completed = need_completion && end == caret &&
              props.type == rime::kCompletion && !props.is_correction;
          if (!completed && (!props.is_correction || props.type >= rime::kAbbreviation)) continue;
          if (!seen.emplace(end, spelling.first).second) continue;
          const auto pinyin = dictionary->primary_table()->GetSyllableById(spelling.first);
          if (pinyin.empty()) continue;
          if (completed && partial_only) *partial_only = true;
          result.push_back({spelling.first, pinyin, start, end,
              selected && std::any_of(selected->spans.begin(), selected->spans.end(),
                  [&](const Span& span) { return span.start == start && span.end == end && span.syllable == spelling.first; }),
              props.type == rime::kFuzzySpelling});
        }
      }
    }
  }
  // -hui, the 会儿 of yihuir (cyime_erhua; =tou 头儿), is a spelling of the build's own, not a reading to choose.
  result.erase(std::remove_if(result.begin(), result.end(),
      [](const Option& option) { return option.pinyin[0] == '-' || option.pinyin[0] == '='; }), result.end());
  // Prefer readings used by already-visible candidates, in their existing
  // order. Use the actual syllable IDs and spans rather than formatted comments.
  std::map<std::pair<size_t, rime::SyllableId>, size_t> candidate_rank;
  if (!context->composition().empty()) {
    const auto menu = context->composition().back().menu;
    if (menu) for (size_t i = 0; i < std::min<size_t>(menu->candidate_count(), 20); ++i) {
      const auto displayed = menu->GetCandidateAt(i);
      if (!displayed) continue;
      const auto phrase = rime::As<rime::Phrase>(rime::Candidate::GetGenuineCandidate(displayed));
      if (!phrase || phrase->start() > start || phrase->end() <= start) continue;
      const auto spans = phrase->spans();
      if (!spans.HasVertex(start)) continue;
      const auto index = spans.Count(phrase->start(), start);
      if (index >= phrase->code().size()) continue;
      for (const auto& option : result) {
        if (option.syllable == phrase->code()[index] && spans.HasVertex(option.end) &&
            spans.Count(start, option.end) == 1)
          candidate_rank.emplace(std::make_pair(option.end, option.syllable), i);
      }
    }
  }
  const auto rank = [&](const Option& option) {
    const auto found = candidate_rank.find(std::make_pair(option.end, option.syllable));
    return found == candidate_rank.end() ? size_t{20} : found->second;
  };
  std::stable_sort(result.begin(), result.end(), [&](const Option& a, const Option& b) {
    const auto a_rank = rank(a), b_rank = rank(b);
    if (a_rank != b_rank) return a_rank < b_rank;
    return a.end != b.end ? a.end > b.end : a.pinyin < b.pinyin;
  });
  return result;
}

inline std::vector<Option> Options(rime::Context* context, rime::Schema* schema, rime::Engine* engine,
                                   rime::Dictionary* dictionary) {
  if (!context || !schema || !dictionary || context->get_option("ascii_mode")) return {};
  const size_t confirmed = context->composition().GetConfirmedPosition();
  const size_t caret = context->caret_pos();
  if (confirmed >= caret || caret > context->input().size()) return {};
  Lock selected;
  const bool has_selected = ReadLock(context, schema, *dictionary->prism(), &selected);
  const Lock* lock = has_selected ? &selected : nullptr;
  const size_t active = has_selected ? ActiveSpans(selected, caret) : 0;
  if (active == 0) return OptionsAt(context, schema, engine, dictionary, confirmed, lock);
  // Like the nine-key rail, the next syllable is offered once one is chosen.
  // When nothing can follow before the caret, the last chosen one can be changed.
  const auto& last = selected.spans[active - 1];
  const auto next_start = SkipDelimiters(context->input(), last.end, Delimiters(schema), caret);
  bool partial_only = false;
  auto next = OptionsAt(context, schema, engine, dictionary, next_start, lock, &partial_only);
  if (!next.empty() && !partial_only) return next;
  auto previous = OptionsAt(context, schema, engine, dictionary, last.start, lock);
  // Preserve reselecting ni -> nin after appending n to an already chosen ni.
  if (next.empty() || std::any_of(previous.begin(), previous.end(),
      [&](const Option& option) { return option.end == caret && option.end > next_start; })) return previous;
  return next;
}

// Applies [lock] (empty spans: none) and keeps it only if Rime still has a menu.
inline bool Apply(rime::Context* context, rime::Schema* schema, const rime::Prism& prism,
                  const Lock& lock) {
  const auto previous_property = context->get_property(kProperty);
  const auto previous_applied = context->get_property(kAppliedProperty);
  const auto previous_composition = context->composition();
  const auto caret = context->caret_pos();
  const auto encoded = lock.spans.empty() ? std::string() : Encode(lock);
  context->set_property(kAppliedProperty, "");
  context->set_property(kProperty, encoded);
  const bool refreshed = context->RefreshNonConfirmedComposition();
  if (refreshed && context->caret_pos() == caret && context->HasMenu() &&
      (lock.spans.empty() || (context->get_property(kAppliedProperty) == encoded &&
                              Matches(lock, *context, *schema, prism)))) return true;

  // No input/caret/commit API participates in a successful selection. Restore
  // the old constraint and composition if the selected graph has no result.
  context->set_property(kProperty, previous_property);
  context->set_property(kAppliedProperty, previous_applied);
  context->set_composition(rime::Composition(previous_composition));
  return false;
}

// [keep_fuzzy]: tapping a reading on the screen (#573) keeps its 模糊音 equivalents
// behind it. Sentence re-editing pins exact readings and passes false.
inline bool Select(rime::Context* context, rime::Schema* schema, rime::Engine* engine,
                   const std::string& expected_input, const std::string& expected_schema,
                   size_t start, size_t end, rime::SyllableId syllable, bool keep_fuzzy = false) {
  if (!context || !schema || context->get_option("ascii_mode") ||
      context->input() != expected_input || schema->schema_id() != expected_schema ||
      start >= end || end > context->caret_pos() ||
      start < context->composition().GetConfirmedPosition()) return false;
  auto dictionary = OpenDictionary(schema);
  if (!dictionary) return false;
  const auto options = Options(context, schema, engine, dictionary.get());
  const auto picked = std::find_if(options.begin(), options.end(), [&](const Option& option) {
        return option.start == start && option.end == end && option.syllable == syllable;
      });
  if (picked == options.end()) return false;
  // #573: with 模糊音 on (in/ing), choosing jing on the keys jj used to drop jin's 金 今 进 too.
  // Only readings that a fuzz rule joins to the chosen one; other readings of the same
  // keys (merged keys: kan, kuai) are still dropped, as choosing a reading means.
  std::vector<rime::SyllableId> fuzzy;
  if (keep_fuzzy) {
    const auto key = FuzzyKey(picked->pinyin);
    for (const auto& option : options) {
      if (option.start != start || option.end != end || option.syllable == syllable ||
          !(option.fuzzy || picked->fuzzy) || FuzzyKey(option.pinyin) != key ||
          std::find(fuzzy.begin(), fuzzy.end(), option.syllable) != fuzzy.end()) continue;
      fuzzy.push_back(option.syllable);
    }
  }

  // The readings chosen before this syllable stay; this one replaces any
  // reading chosen at the same place and the readings after it.
  Lock previous;
  const bool has_previous = ReadLock(context, schema, *dictionary->prism(), &previous);
  const auto confirmed = context->composition().GetConfirmedPosition();
  Lock lock{expected_schema, expected_input, ConfirmedText(*context),
            context->composition_epoch(), dictionary->prism()->dict_file_checksum(),
            dictionary->prism()->schema_file_checksum(), confirmed, {}};
  if (has_previous) {
    for (const auto& span : previous.spans) {
      if (span.end > start) break;
      lock.spans.push_back(span);
    }
  }
  if (lock.spans.empty() && start != confirmed) return false;
  lock.spans.push_back({start, end, syllable, std::move(fuzzy)});
  return Apply(context, schema, *dictionary->prism(), lock);
}

// Number of chosen syllables, for the rail and its delete key.
inline size_t ChosenCount(rime::Context* context, rime::Schema* schema) {
  Lock lock;
  if (!context || !schema || context->get_option("ascii_mode") ||
      !Decode(context->get_property(kProperty), &lock) ||
      lock.schema != schema->schema_id() || lock.input != context->input() ||
      lock.epoch != context->composition_epoch() ||
      lock.confirmed != context->composition().GetConfirmedPosition()) return 0;
  return lock.spans.size();
}

// The rail's delete key takes back the last chosen syllable, like nine-key.
inline bool Undo(rime::Context* context, rime::Schema* schema,
                 const std::string& expected_input, const std::string& expected_schema) {
  if (!context || !schema || context->input() != expected_input ||
      schema->schema_id() != expected_schema || ChosenCount(context, schema) == 0) return false;
  auto dictionary = OpenDictionary(schema);
  if (!dictionary) return false;
  Lock lock;
  if (!ReadLock(context, schema, *dictionary->prism(), &lock)) return false;
  lock.spans.pop_back();
  return Apply(context, schema, *dictionary->prism(), lock);
}

}  // namespace pinyin_selection
}  // namespace cyime
#endif  // CYIME_PINYIN_SYLLABLE_SELECTION_H_
