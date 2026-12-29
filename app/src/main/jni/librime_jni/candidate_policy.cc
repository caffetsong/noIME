#include "candidate_policy.h"
#include "candidate_pins.h"
#include "basic_particle_choices.h"
#include "mixed_input.h"
#include "fuzzy_rank.h"
#include "mixed_word_rank.h"
#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <functional>
#include <limits>
#include <map>
#include <set>
#include <sstream>
#include <unordered_map>
#include <utility>
#include <utf8.h>
#include <utf8_safe.h>
#include <rime/candidate.h>
#include <rime/config.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/filter.h>
#include <rime/menu.h>
#include <rime/schema.h>
#include <rime/translator.h>
#include <rime/dict/dictionary.h>
#include <rime/dict/user_dictionary.h>
#include <learned_context.h>
#include <learned_evidence.h>
#include <menu_likelihood.h>
#include <exact_letter_mask.h>
#include <rime/gear/memory.h>
#include <rime/gear/translator_commons.h>
#include <rime/language.h>
#include <rime/registry.h>
#include <rime/resource.h>
#include <rime/service.h>
#include <rime/translation.h>
#include <pinyin_syllable_selection.h>
#include <sentence_context.h>
#include <t9_ngram_model.h>
#include <t9_pinyin_map.h>
#include <t9_sentence_scorer.h>
#include <text_before.h>
#include "../cyime_rime/t9_unlisted.h"
#include "../cyime_rime/rest_of_keys.h"

namespace cyime {
namespace {
using namespace rime;
// All access belongs to the serialized Rime engine, including initialization.
std::set<std::string> hidden;
std::string hidden_path;
thread_local Context* omission_context = nullptr;
thread_local bool omission_inserted = false;
// The refresh after a pause put a completion of the last syllable first (TailCompletion).
thread_local bool completion_led = false;
thread_local an<Candidate> pending_digit_edit;
// How common English and mixed words are in Chinese text (cyime_english_weights.txt, built by prepareChineseDictionaries
// from word model and public corpus counts): lowercase text -> dictionary weight in ln units (ln count - ln 1e8, as
// Dictionary's kS), and the weight from which a word counts as common (median of base.dict's two-character words).
// Empty when the file is missing: everything then behaves as before 2026-12-04.
std::unordered_map<std::string, double> english_weights;
double english_common = 0.0;

// The text's weight, or null when it was not measured (en_ext's brand names; any non-ASCII-letter text).
const double* EnglishWeight(const std::string& text) {
  if (english_weights.empty()) return nullptr;
  std::string key = text;
  for (auto& ch : key) if (ch >= 'A' && ch <= 'Z') ch = static_cast<char>(ch - 'A' + 'a');
  const auto it = english_weights.find(key);
  return it == english_weights.end() ? nullptr : &it->second;
}

void LoadEnglishWeights(const std::string& path) {
  english_weights.clear();
  english_common = 0.0;
  std::ifstream in(path);
  const double scale = std::log(1e8);
  double common = 0.0;
  std::string line;
  while (std::getline(in, line)) {
    if (line.rfind("#! common\t", 0) == 0) { common = std::atof(line.c_str() + 10); continue; }
    if (line.empty() || line[0] == '#') continue;
    const auto tab = line.find('\t');
    if (tab == std::string::npos) continue;
    const double count = std::atof(line.c_str() + tab + 1);
    if (count > 0) english_weights[line.substr(0, tab)] = std::log(count) - scale;
  }
  if (common <= 0) { english_weights.clear(); return; }
  english_common = std::log(common) - scale;
}

std::vector<std::string> HanCharacters(const std::string& text) {
  std::vector<std::string> chars;
  auto it = text.begin();
  while (it != text.end()) {
    const auto begin = it;
    const auto cp = SafeNext(it, text.end());
    if (!((cp >= 0x3400 && cp <= 0x9fff) || (cp >= 0x20000 && cp <= 0x323af)))
      return {};
    chars.emplace_back(begin, it);
  }
  return chars;
}

std::vector<size_t> SyllableEnds(const an<Phrase>& phrase) {
  std::vector<size_t> ends;
  const auto spans = phrase->spans();
  for (size_t position = phrase->start(); position < phrase->end();) {
    const auto next = spans.NextStop(position);
    if (next <= position) return {};
    ends.push_back(next);
    position = next;
  }
  return ends;
}

// Two sentences that end in the same word over the same keys (济南吗 and 礼貌吗): they differ only in the
// words before it, so the second is an alternative to the first, not another segmentation of the input.
bool SameLastWord(const an<Phrase>& phrase, const an<Phrase>& best) {
  const auto a = As<Sentence>(phrase);
  const auto b = As<Sentence>(best);
  if (!a || !b || a->components().size() < 2 || b->components().size() < 2 ||
      a->word_lengths().empty() || b->word_lengths().empty())
    return false;
  return a->components().back().text == b->components().back().text &&
         a->word_lengths().back() == b->word_lengths().back();
}

// A word reached through a spelling correction (neighbour key, swapped letters…): some syllable reads "typed=correct".
bool Corrected(const an<Phrase>& phrase) {
  return phrase && phrase->correction_marks().find('=') != std::string::npos;
}

// Every corrected syllable of the reading is one letter typed right before a capital (p=o in pH read as o H).
bool InitialReadAsVowel(const an<Phrase>& phrase, const std::string& input) {
  if (!Corrected(phrase)) return false;
  std::istringstream syllables(phrase->correction_marks());
  size_t at = phrase->start();  // behind what was picked before it
  for (std::string syllable; syllables >> syllable;) {
    const auto eq = syllable.find('=');
    const auto typed = syllable.substr(0, eq);
    at = input.find(typed, at);
    if (at == std::string::npos) return false;
    at += typed.size();
    if (eq != std::string::npos &&
        (typed.size() != 1 || !std::islower(static_cast<unsigned char>(typed[0])) || at >= input.size() ||
         !std::isupper(static_cast<unsigned char>(input[at])))) return false;
  }
  return true;
}

// Syllables read otherwise than typed: corrected ones (typed=read in correction_marks), or one when the reading goes
// through a fuzzy spelling (模糊音) only.
int CorrectedSyllables(const an<Candidate>& candidate) {
  const auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(candidate));
  if (!phrase) return 0;
  const auto marks = phrase->correction_marks();
  return std::max<int>(static_cast<int>(std::count(marks.begin(), marks.end(), '=')), phrase->fuzzy_spelling() ? 1 : 0);
}

// 26 keys: the reading is spelt with the typed letters and one more, i.e. the typed input is its spelling with
// exactly one letter left out (caoche for chao che: 超车). correction_marks lists each syllable as typed, or as
// typed=read where it was corrected.
bool LeavesOneOut(const an<Candidate>& candidate, const std::string& input) {
  const auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(candidate));
  if (!phrase || input.empty()) return false;
  std::string spelt;
  std::istringstream syllables(phrase->correction_marks());
  for (std::string syllable; syllables >> syllable;) {
    const auto eq = syllable.find('=');
    spelt += eq == std::string::npos ? syllable : syllable.substr(eq + 1);
  }
  if (spelt.size() != input.size() + 1) return false;
  for (size_t i = 0; i < spelt.size(); ++i)
    if (spelt.compare(0, i, input, 0, i) == 0 && spelt.compare(i + 1, std::string::npos, input, i) == 0) return true;
  return false;
}

// Every corrected syllable is the typed letters with one key replaced, same length (wp=wo, ni for nu): a slip of one
// key on a whole syllable. Not a reading that grows the letters into a longer syllable (ok read as kong).
bool OneKeySubstitution(const std::string& marks) {
  std::istringstream syllables(marks);
  bool corrected = false;
  for (std::string syllable; syllables >> syllable;) {
    const auto eq = syllable.find('=');
    if (eq == std::string::npos) continue;
    const auto typed = syllable.substr(0, eq), correct = syllable.substr(eq + 1);
    if (typed.size() != correct.size()) return false;
    size_t changed = 0;
    for (size_t i = 0; i < typed.size(); ++i) changed += typed[i] != correct[i];
    if (changed != 1) return false;
    corrected = true;
  }
  return corrected;
}

// A whole-input candidate that is the typed letters in other capitals (OK when ok was typed).
bool SameWordOtherCase(const an<Candidate>& c, const std::string& input, size_t end) {
  const auto& text = c->text();
  if (c->start() != 0 || c->end() != end || text.size() != input.size() || text == input) return false;
  for (size_t i = 0; i < text.size(); ++i)
    if (std::tolower(static_cast<unsigned char>(text[i])) != std::tolower(static_cast<unsigned char>(input[i])))
      return false;
  return true;
}

// A word the user has picked before.
bool Learned(const an<Candidate>& c) {
  const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
  return p && (p->type() == "user_phrase" || p->entry().commit_count > 0);
}

double SpellingCoverage(const an<Phrase>& phrase) {
  double complete = phrase->entry().quality_len;
  if (const auto sentence = As<Sentence>(phrase)) {
    complete = 0;
    for (const auto& part : sentence->components()) complete += part.quality_len;
  }
  return complete / std::max<size_t>(1, phrase->end() - phrase->start());
}

// The candidate reads every key of the input with full syllables (no initials-only part).
bool WholeAndSpelt(const an<Candidate>& candidate, size_t end) {
  const auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(candidate));
  return phrase && candidate->start() == 0 && candidate->end() == end && SpellingCoverage(phrase) >= 1.0;
}

// `phrase` with its first 他, 她 or 它 written as `pronoun`: the same keys and the same syllable, so the only thing that tells
// them apart is who is meant. The dictionaries and the sentences the engine makes often have only one of the three (他家的
// but no 它家的), and then the other could not be typed in one go. What was learned of the word is not said of the new one.
an<Phrase> WithPronoun(const an<Phrase>& phrase, const string& pronoun) {
  const size_t at = phrase ? cyime::PronounAt(phrase->text(), true) : string::npos;
  if (at == string::npos || pronoun.empty() || !phrase->text().compare(at, pronoun.size(), pronoun)) return nullptr;
  const auto write = [&pronoun](DictEntry* word, size_t from) {
    word->text.replace(from, pronoun.size(), pronoun);
    word->weight -= word->evidence_bonus;
    word->commit_count = 0;
    word->learned = word->choices = word->choice_worth = word->evidence = word->evidence_bonus = 0.0;
    word->sentence_weight = word->user_weight = 0.0;
  };
  struct Line : Sentence {
    Line(const Sentence& other, size_t at, const string& pronoun, const std::function<void(DictEntry*, size_t)>& write)
        : Sentence(other) {
      size_t from = 0;
      for (auto& word : components_) {
        if (at < from + word.text.size()) {
          if (at + pronoun.size() <= from + word.text.size()) write(&word, at - from);
          break;
        }
        from += word.text.size();
      }
      entry_->text.replace(at, pronoun.size(), pronoun);
    }
  };
  struct Word : Phrase {
    Word(const Phrase& other, size_t at, const std::function<void(DictEntry*, size_t)>& write) : Phrase(other) {
      entry_ = New<DictEntry>(*entry_);
      write(entry_.get(), at);
      if (type() == "user_phrase") set_type("phrase");
    }
  };
  if (const auto sentence = As<Sentence>(phrase)) return New<Line>(*sentence, at, pronoun, write);
  return New<Word>(*phrase, at, write);
}

// A sentence reading every key left (all of the input, or what follows the part already chosen) with full syllables, as
// typed; and one that is a single dictionary word.
bool TypedInFull(const an<Phrase>& phrase, size_t end) {
  return phrase && phrase->end() == end && !Corrected(phrase) && SpellingCoverage(phrase) >= 1.0;
}
bool WholeWord(const an<Sentence>& sentence, size_t end) {
  return sentence && sentence->components().size() == 1 && TypedInFull(sentence, end);
}

// Kinds of single edit a nine-key lookup may offer (the keyboard's 拼音纠错 switches, see RefineOmission).
enum : int { kEditOmission = 1, kEditSwap = 2, kEditTap = 4, kEditAll = 7, kEditExtra = 8 };

// The auxiliary prism can match an edit in several syllables. Only offer a
// whole reading that differs from the actual input by one edit in total.
bool IsSingleSpellingEdit(const string& input, const string& pinyin, bool digits, Config* tap_grid = nullptr,
                          int kinds = kEditAll) {
  string expected;
  for (char ch : pinyin) {
    if (ch == ' ') continue;
    if (ch < 'a' || ch > 'z') return false;
    expected += digits ? T9PinyinMap::LetterToDigit(ch) : ch;
  }
  size_t pos = 0;
  while (pos < input.size() && pos < expected.size() && input[pos] == expected[pos]) ++pos;
  if (tap_grid) {
    string adjacent;
    return expected.size() == input.size() && pos < input.size() &&
           input.compare(pos + 1, string::npos, expected, pos + 1, string::npos) == 0 &&
           tap_grid->GetString("cyime_tap_neighbors/" + string(1, input[pos]), &adjacent) &&
           adjacent.find(expected[pos]) != string::npos;
  }
  if (digits && expected.size() == input.size() + 1)
    return (kinds & kEditOmission) && expected.compare(pos + 1, string::npos, input, pos, string::npos) == 0;
  return (kinds & kEditSwap) && expected.size() == input.size() && pos + 1 < input.size() &&
         input[pos] == expected[pos + 1] && input[pos + 1] == expected[pos] &&
         input.compare(pos + 2, string::npos, expected, pos + 2, string::npos) == 0;
}

// ScriptTranslator consults its engine's schema and current input when querying.
// Use the small edit prism's own engine so it cannot start the active keyboard's
// joint decoder, sentence model, or learning callbacks a second time.
// Double pinyin (every syllable is two keys): the one-key slip a reading from the pause prism assumes, by the keys
// the whole input has for its characters. One short: a key was left out. One over: a key was pressed twice. Even:
// two keys are swapped. (Not by each syllable's span: the search for spans takes the longest spelling first, and
// reads vege typed veeg as vee + g, two slips, where it is ve + eg, one.)
int KeyEdit(size_t keys, size_t expected) {
  return keys + 1 == expected ? kEditOmission : keys == expected + 1 ? kEditExtra : keys == expected ? kEditSwap : 0;
}

int TwoKeyEdit(const std::string& text, size_t keys) { return KeyEdit(keys, 2 * HanCharacters(text).size()); }

// One key a letter (14 keys, cyime_pause_correction/letters): the slip kind from the reading's syllables spelt with the
// merged keys (qw -> Q ..., l and m alone) against the keys typed. Exactly one key left out, one key pressed twice
// (next to itself) or two neighbouring keys swapped; a reading spelt as typed is no slip (0). Counting letters alone
// took every other reading of the same length for a swap (2026-11-20 PC check: 已经用得很失望了 for 已经用得很爽了).
int LetterKeyEdit(const an<Candidate>& candidate, Dictionary* dict, const std::string& input) {
  const auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(candidate));
  std::vector<std::string> syllables;
  if (!phrase || !dict || !dict->Decode(phrase->code(), &syllables) || syllables.empty()) return 0;
  static const std::string kFrom = "qwertyuiopasdfghjkzxcvbn", kTo = "QQEETTUUOOAADDGGJJZZCCBB";
  std::string spelt, keys;
  for (const auto& syllable : syllables)
    for (char c : syllable) {
      const auto at = kFrom.find(c);
      spelt.push_back(at == std::string::npos ? c : kTo[at]);
    }
  for (char c : input) if (c != '\'' && c != ' ') keys.push_back(c);
  if (spelt == keys) return 0;
  auto without = [](const std::string& value, size_t at) { return value.substr(0, at) + value.substr(at + 1); };
  if (keys.size() + 1 == spelt.size()) {
    for (size_t i = 0; i < spelt.size(); ++i) if (without(spelt, i) == keys) return kEditOmission;
  } else if (keys.size() == spelt.size() + 1) {
    for (size_t i = 0; i + 1 < keys.size(); ++i) if (keys[i] == keys[i + 1] && without(keys, i) == spelt) return kEditExtra;
  } else if (keys.size() == spelt.size()) {
    size_t first = 0;
    while (first < keys.size() && keys[first] == spelt[first]) ++first;
    if (first + 1 < keys.size() && keys[first] == spelt[first + 1] && keys[first + 1] == spelt[first] &&
        keys.compare(first + 2, std::string::npos, spelt, first + 2, std::string::npos) == 0) return kEditSwap;
  }
  return 0;
}

// Whether a reading from the pause prism only finishes the last syllable typed (2026-11-29, guangga: 广告 is
// guang gao, its last letter not typed yet): its syllables spell the keys typed and one letter more at the end.
// 14 keys (letters) compares the merged keys. Such a reading is a word still being typed, not a slip.
bool TailCompletion(const an<Candidate>& candidate, Dictionary* dict, const std::string& input, bool letters) {
  const auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(candidate));
  std::vector<std::string> syllables;
  if (!phrase || !dict || !dict->Decode(phrase->code(), &syllables) || syllables.empty()) return false;
  static const std::string kFrom = "qwertyuiopasdfghjkzxcvbn", kTo = "QQEETTUUOOAADDGGJJZZCCBB";
  std::string spelt, keys;
  for (const auto& syllable : syllables)
    for (char c : syllable) {
      const auto at = letters ? kFrom.find(c) : std::string::npos;
      spelt.push_back(at == std::string::npos ? c : kTo[at]);
    }
  for (char c : input) if (c != '\'' && c != ' ') keys.push_back(c);
  return !keys.empty() && spelt.size() == keys.size() + 1 && spelt.compare(0, keys.size(), keys) == 0;
}

class EditLookup : public Engine {
 public:
  EditLookup(const string& id, const string& active_dictionary) {
    schema_.reset(new Schema(id));
    string prism;
    auto component = Translator::Require("script_translator");
    if (component && schema_->config()->GetString("translator/prism", &prism) && prism == id &&
        schema_->config()->GetString("translator/dictionary", &dictionary_) && dictionary_ == active_dictionary) {
      translator_.reset(component->Create(Ticket(this, "translator")));
      schema_->config()->GetString("cyime_tap_schema", &tap_schema_);
    }
  }

  an<Candidate> Best(const string& input, bool digits, const string& original_first, int kinds = kEditAll) {
    auto hit = Lookup(input);
    if (hit && IsSingleSpellingEdit(input, hit->comment(), digits, nullptr, kinds)) return hit;
    // Two independent decodings agree with the original reading. Looking for
    // a substituted key here mostly introduces alternatives to correctly typed text.
    if (!digits || tap_schema_.empty() || !(kinds & kEditTap) || (hit && hit->text() == original_first)) return nullptr;
    if (!taps_) taps_.reset(new EditLookup(tap_schema_, dictionary_));
    auto neighbor = taps_->Lookup(input);
    return neighbor && IsSingleSpellingEdit(input, neighbor->comment(), true, taps_->schema()->config()) ?
        neighbor : nullptr;
  }

 private:
  an<Candidate> Lookup(const string& input) {
    if (!translator_) return nullptr;
    context_->set_input(input);
    Segment segment(0, input.size());
    segment.tags.insert("abc");
    auto matches = translator_->Query(input, segment);
    auto candidate = matches && !matches->exhausted() ? matches->Peek() : nullptr;
    return candidate && candidate->start() == 0 && candidate->end() == input.size() ? candidate : nullptr;
  }

  string dictionary_, tap_schema_;
  the<Translator> translator_;
  the<EditLookup> taps_;
};

// Nine keys (t9/alone_table, tools/ime_lab/nine_key_alone.py): digits that spell one character and also a word of two, each
// with how common it is on its own, in the unit of candidate weights.
// The text on both sides of the input: what a choice after a pause was made by, so the same letters elsewhere ask again.
static string TextAround(const Context* context) { 
  return TextBefore(context) + '\x1f' + T9TextAfter() + '\x1f' + T9TextRemoved();
}

using AloneRow = std::unordered_map<string, double>;
static std::shared_ptr<const std::unordered_map<string, AloneRow>> LoadAlone(const path& file) {
  auto table = std::make_shared<std::unordered_map<string, AloneRow>>();
  std::ifstream in(file.c_str(), std::ios::binary);
  for (string line; std::getline(in, line);) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line[0] == '#') continue;
    size_t at = line.find('\t');
    auto& row = (*table)[line.substr(0, at)];
    while (at != string::npos) {
      const size_t value = line.find('\t', at + 1);
      if (value == string::npos) break;
      const size_t next = line.find('\t', value + 1);
      row[line.substr(at + 1, value - at - 1)] = std::strtod(line.c_str() + value + 1, nullptr);
      at = next;
    }
  }
  return table;
}

// Consumed synchronously while the menu is built. No editor text is kept across compositions.
struct PhraseContext {
  const T9NgramModel* model = nullptr;
  string left;
  string read;  // `left` for the model, its numbers as they are said (number_before.h)
  size_t start = 0;  // where the letters after `left` begin: behind the words picked so far
  double weight = 0;
  // t9/learned_context (learned_context.h): PreferInContext instead of PreferHomophone.
  bool learned = false;
  // translator/cyime_fuzzy_lead_margin (14 keys, ln units; 0 = off): see FuzzyLeads.
  double fuzzy_lead_margin = 0;
  bool user_fuzzy = false;  // translator/cyime_user_fuzzy: 模糊音 is on, not only the schema's own fuzz/ rules (fuzzy_rank.h)
  // Explicit auxiliary filter (cyime_aux) or double-pinyin direct auxiliary table (cyime_aux_auto) is active.
  bool explicit_aux = false;
  bool auto_aux = false;
  // A reading is chosen on the left rail (pinyin_selection::HasActiveSelection): words with Latin letters are dropped.
  bool reading_chosen = false;
  // Nine keys, input that reads as one character or as a two-character word: see WordsAmongCharacters.
  const AloneRow* alone = nullptr;
  // t9/menu_by_likelihood (menu_likelihood.h): ln P(text) under the word model; null when off or without a model.
  std::function<double(const std::string&)> likelihood;
  // t9/word_choice_weight: the word the sentence model chose for these keys after the text before (RefineWordChoice);
  // empty: none.
  string chosen;
  size_t chosen_start = 0;
  string chosen_from;  // not empty: listed for the chosen one to be made from, which takes its place
  double code_prior = 0;  // t9/learned_code_prior: what the words of some keys are worth in picks
  // Letters: the candidate that led when the typing stopped (RefineOmission, RefineWordChoice): see KeepSeen.
  an<Candidate> seen;
  // rest_of_keys.h, by place in what is left of the input after `rest_start`; empty: the words for part of it stay longest
  // first. A copy: a look-up made on the way (the pause prism) may note the same keys again.
  std::vector<double> rest;
  size_t rest_start = 0;
  // The sentences of these keys that are not listed (t9_unlisted.h), asked for once the menu has been read, for the engine
  // makes them on the way (null: none), ln P(text) of a message that begins so, and where to note what ListPieces listed.
  std::function<std::shared_ptr<const T9Unlisted>()> pieces;
  std::function<double(const std::string&)> piece_worth;
  std::set<string>* pieces_listed = nullptr;
};

// 14 keys (2026-12-08, 「14 键本身就有这种重码，所以尽可能用权重去修」): a key covers two letters, so the keys typed
// spell many readings, and the one read through a fuzzy spelling is often the word meant: DO is 佛 (fo) as typed and
// 都 (dou with the u left off, a fuzzy spelling since 11-30), and 都 is 6.6 times as common. A fuzzy-read word whose
// dictionary weight (its fuzzy penalty included) is at least [margin] above the typed word's keeps first place;
// the two rules below that put the typed word first otherwise still apply. Corrections are not weighed here.
static bool FuzzyLeads(const an<Phrase>& fuzzy, const an<Phrase>& typed, double margin) {
  return margin > 0 && fuzzy && typed && fuzzy->weight() - typed->weight() >= margin;
}

// Whether the word read through a fuzzy spelling (模糊音) stays before the one typed right (fuzzy_rank.h).
static bool FuzzyFarLikelier(const an<Candidate>& fuzzy, const an<Candidate>& typed) {
  const auto word = As<Phrase>(Candidate::GetGenuineCandidate(fuzzy));
  const auto other = As<Phrase>(Candidate::GetGenuineCandidate(typed));
  return word && other && !As<Sentence>(word) && word->type() != "completion" && word->is_exact_match() &&
         cyime::FuzzyWordLeads(HanCharacters(word->text()).size(), word->weight(), Learned(fuzzy), other->weight(), Learned(typed));
}

// The word RefineWordChoice put first is one read through a fuzzy spelling: it was weighed against those typed right there.
static bool ChosenFuzzy(const an<Candidate>& c, const PhraseContext& context) {
  return context.user_fuzzy && !context.chosen.empty() && c->text() == context.chosen;
}

// How many sentences PolicyTranslation::ListPieces lists.
static size_t PiecesListed() {
#if defined(CYIME_T9_WORK_COUNTERS)
  // Host comparisons only: CYIME_PIECES_LISTED=0 lists none, as before 2026-12-25.
  static const size_t most = [] { const char* v = std::getenv("CYIME_PIECES_LISTED"); return v ? std::atoi(v) : 3; }();
  return most;
#else
  return 3;
#endif
}

class PolicyTranslation : public Translation {
 public:
  PolicyTranslation(an<Translation> source, const std::string& input, bool numeric, Translator* omission,
                    EditLookup* edits, an<Candidate> edit, BasicParticleChoices* particles, size_t particle_start,
                    bool drop_corrections = false, double correction_lead_bias = 0.0, int pause_kinds = -1,
                    const std::function<bool(const an<Candidate>&, const an<Candidate>&, bool, int, bool)>& pause_likely = nullptr,
                    Dictionary* pause_letters = nullptr, bool merged_corrections = false,
                    Dictionary* omission_dict = nullptr,
                    const std::function<bool(const an<Candidate>&, const an<Candidate>&)>& completion_leads = nullptr,
                    bool deep_mixed = false, bool common_english_only = false,
                    const PhraseContext& context = {},
                    const std::string& exact_lookup = {})
      : source_(source), end_(input.size()), drop_corrections_(drop_corrections),
        merged_corrections_(merged_corrections), common_english_only_(common_english_only),
        capitals_(std::any_of(input.begin(), input.end(), [](unsigned char ch) { return ch < 0x80 && std::isupper(ch); })),
        input_(capitals_ ? input : std::string()),
        reading_chosen_(context.reading_chosen) {
    // Bound the work independently of dictionary size. This is native candidate
    // identity-preserving ordering, not a separate UI list with stale indices.
    for (size_t i = 0; i < 64 && !source_->exhausted(); ++i) {
      auto cand = Prepare(source_->Peek());
      source_->Next();
      if (cand) head_.push_back(cand);
    }
    // Double pinyin with 双拼简拼 (deep_mixed): the main translator lists every word read through initials before
    // the mixed-word table gets a turn (librime elects between neighbouring translators only), so 大V for dav came
    // 71st and B超 for bic 86th, after 大众 打折 … and 彼此 爆炒 …. When the first 64 hold no mixed word spelt by the
    // whole input, up to 256 more are read ahead for one; the rest keep their order and follow the first 64.
    // Reading stops at the first candidate for part of the input: by then a whole-input word of the table would
    // already have been elected over it (a longer candidate wins), so typing that has no mixed word pays little.
    if (deep_mixed && !numeric && !head_.empty() && head_.back()->start() == 0 && head_.back()->end() == end_ &&
        std::none_of(head_.begin(), head_.end(), [&](const auto& c) { return MixedWord(c, end_); })) {
      for (size_t i = 0; i < 256 && !source_->exhausted(); ++i) {
        auto cand = source_->Peek();
        if (cand && (cand->start() != 0 || cand->end() != end_)) break;
        source_->Next();
        if (!cand) continue;
        if (MixedWord(cand, end_)) {
          if (auto prepared = Prepare(cand)) head_.push_back(prepared);
          break;
        }
        tail_.push_back(cand);
      }
    }
    // 2026-12-07 #871 v3 follow-up (他主打 14 键：「都、我、没有、不要」的首选被英文抢走绝对不行；规则不加例外): on 14 keys
    // an English word not picked before never comes first while there is a Chinese candidate. Raising common short
    // words (k14_english common_short_quality) put go before 后, do before 都, my before 没有, by before 不要 for 70 short
    // codes; words that led a single weak reading before (it for UT before 哦有) follow the same rule. The first Chinese
    // candidate goes back in front before anything below orders the menu, so the rules that look at the first
    // candidate (an exact reading before a corrected one: 后 before 头 for GO) work as before, and the English word
    // follows (ok second for OJ). Learned words keep the place their user frequency gives them. Nine keys unchanged.
    // Checked again at the end: a rule below can put the word back in front (CEO typed as CEO passes the guessed 测评).
    K14EnglishNotFirst();
    // Chinese candidates use native matching evidence and native weights only.
    // Preserve the slots of English, dates, commands and pinned non-Phrase items.
    struct Ranked { an<Candidate> candidate; int group; double coverage; };
    std::vector<size_t> slots;
    std::vector<Ranked> ranked;
    an<Phrase> best_sentence;
    for (const auto& c : head_) {
      auto p = As<Sentence>(Candidate::GetGenuineCandidate(c));
      if (p && (!best_sentence || p->weight() > best_sentence->weight())) best_sentence = p;
    }
    const auto best_ends = best_sentence ? SyllableEnds(best_sentence) : std::vector<size_t>();
    bool corrected_leads = numeric && Corrected(best_sentence);
    // The other way round after a pause (t9/pause_slip_margin): the sentence read through a slip that comes second.
    bool corrected_beside = numeric && !corrected_leads && T9RefiningSentences();
    // On short nine-key input (under t9/more_sentences_min_keys) a second sentence is only there when a dictionary word
    // took its place, and it is shown right behind that word (T9Path::displaced), however its syllables end.
    // With a reading chosen on the left rail the input holds letters too (ke'54).
    const bool nine = input.find_first_of("23456789") != std::string::npos;
    const bool behind_word = nine && best_sentence && end_ - best_sentence->start() < 9 &&
                             WholeWord(As<Sentence>(best_sentence), end_);
    // 26 keys: after the whole-input words, the shorter words that break the input where the first one does come
    // before those that read its syllables another way (2026-11-06, kejishuip: 科技 and 客机 before 科技社会, which
    // reads shui as s + hui, and 科技树, which stops inside shui). Both stay; only their order changes.
    std::vector<size_t> whole_ends;
    if (!numeric) {
      for (const auto& c : head_) {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        if (p && p->end() == end_ && !HanCharacters(p->text()).empty()) { whole_ends = SyllableEnds(p); break; }
      }
    }
    for (size_t i = 0; i < head_.size(); ++i) {
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(head_[i]));
      if (!p || HanCharacters(p->text()).empty()) continue;
      int group = p->end() == end_ ? 0 : 1;
      // Alternative T9 segmentations remain accessible, after dictionary prefixes.
      // Words on the best-scoring segmentation (including ambiguous final initials)
      // keep competing by existing weights; no text blacklist or external model.
      // A sentence ending in the best sentence's last word stays with it (the T9 decoder shows one such
      // sentence after one ending in a particle: 直播吗, then 遗憾吗).
      // When the best sentence was read through a tap near the border of two keys (cyime_touch_border), the first one
      // read as typed stays right behind it, however its syllables end (2026-12-22).
      // One dictionary word typed in full is no composition (2026-12-23, nine keys 482648264: 观光 first, 荒唐 the second
      // sentence and so taken out of the words, came 64th, behind every prefix, with the rare 黄汤 second).
      if (numeric && As<Sentence>(p) && !best_ends.empty() && SyllableEnds(p) != best_ends &&
          !SameLastWord(p, best_sentence) && !WholeWord(As<Sentence>(p), end_) &&
          !(behind_word && TypedInFull(p, end_))) {
        if (corrected_leads && p->end() == end_ && !Corrected(p)) corrected_leads = false;
        else if (corrected_beside && p->end() == end_ && Corrected(p)) corrected_beside = false;
        else group = 2;
      }
      if (group == 1 && !whole_ends.empty()) {
        const auto ends = SyllableEnds(p);
        if (ends.empty() || std::any_of(ends.begin(), ends.end(), [&](size_t e) {
              return std::find(whole_ends.begin(), whole_ends.end(), e) == whole_ends.end();
            }))
          group = 2;
      }
      slots.push_back(i);
      ranked.push_back({head_[i], group, numeric ? SpellingCoverage(p) : 0.0});
    }
    std::stable_sort(ranked.begin(), ranked.end(), [](const auto& a, const auto& b) {
      if (a.group != b.group) return a.group < b.group;
      // Native translation already orders by word weights and explicit learned
      // preference. Keep that order instead of overriding user-history priority.
      return false;
    });
    // Do not reorder ordinary dictionary words by spelling coverage: a single
    // 3 must retain frequent d-initial words ahead of rare full-syllable e words.
    // Only the best full-spelling composition may precede an abbreviated whole
    // word. This repairs the sentence's missing native quality without promoting
    // every alternative sentence or assigning an arbitrary insertion position.
    if (numeric && best_sentence && SpellingCoverage(best_sentence) >= 1.0) {
      const auto sentence = std::find_if(ranked.begin(), ranked.end(), [&](const auto& r) {
        return Candidate::GetGenuineCandidate(r.candidate) == best_sentence;
      });
      const auto weaker = std::find_if(ranked.begin(), sentence, [](const auto& r) {
        return r.group == 0 && r.coverage < 1.0;
      });
      if (sentence != ranked.end() && weaker != sentence)
        std::rotate(weaker, sentence, sentence + 1);
    }
    // That second sentence is what the word model reads and no dictionary has (家在 behind 加载, 可莉 behind 科技): within
    // reach, behind two more words of the whole input, not before them (级后 behind 机构 is as common).
    if (behind_word && ranked.size() > 2 && ranked.front().group == 0) {
      const auto sentence = std::find_if(ranked.begin() + 1, ranked.end(), [&](const auto& r) {
        const auto p = As<Sentence>(Candidate::GetGenuineCandidate(r.candidate));
        return p && p->components().size() > 1 && r.group == 0 && TypedInFull(p, end_) && !Learned(r.candidate);
      });
      if (sentence != ranked.end()) {
        auto after = sentence + 1;
        for (size_t place = sentence - ranked.begin(); place < 3 && after != ranked.end() && after->group == 0 &&
             TypedInFull(As<Phrase>(Candidate::GetGenuineCandidate(after->candidate)), end_); ++place) ++after;
        std::rotate(sentence, sentence + 1, after);
      }
    }
    for (size_t i = 0; i < slots.size(); ++i) head_[slots[i]] = ranked[i].candidate;
    if (context.alone) WordsAmongCharacters(*context.alone);
    if (context.learned && head_.size() >= 2)
      PreferInContext(context);
    else if (context.model && head_.size() >= 2)
      PreferHomophone(context);
    if (!context.chosen.empty()) {
      const auto chosen = std::find_if(head_.begin(), head_.end(), [&](const auto& c) {
        return c->text() == context.chosen && c->start() == context.chosen_start && c->end() == end_;
      });
      if (chosen != head_.end()) {
        std::rotate(head_.begin(), chosen, chosen + 1);
      } else {
        // The same with another 他/她/它 (WithPronoun): not made by the engine.
        const auto other = std::find_if(head_.begin(), head_.end(), [&](const auto& c) {
          return c->start() == context.chosen_start && c->end() == end_ &&
                 (context.chosen_from.empty() || c->text() == context.chosen_from) &&
                 cyime::PronounAsIn(c->text(), context.chosen) == context.chosen;
        });
        const auto made = other == head_.end() ? nullptr
            : WithPronoun(As<Phrase>(Candidate::GetGenuineCandidate(*other)), cyime::PronounIn(context.chosen, true));
        if (made && made->text() == context.chosen) {
          if (!context.chosen_from.empty()) head_.erase(other);
          head_.insert(head_.begin(), made);
        }
      }
    }
    KeepFixedOrder();
    // Fuzzy pinyin (模糊音) only adds readings: the first word is always one the typed letters spell (2026-11-05:
    // with n/l on, ne gave 了 before 呢 and neng 冷 before 能, the frequent fuzzy word winning by weight). The best
    // such word moves up to the first fuzzy word's place; the fuzzy words keep their order after it. Sentences
    // stay where they are, and nine-key digits keep their own order.
    // Not with auxiliary codes, whose words are weighed up for matching them.
    const bool weigh_fuzzy = context.user_fuzzy && !context.explicit_aux && !context.auto_aux;
    if (!numeric) {
      auto whole_word = [&](const an<Candidate>& c) -> an<Phrase> {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        return p && !As<Sentence>(p) && p->end() == end_ && !HanCharacters(p->text()).empty() ? p : nullptr;
      };
      const auto first = std::find_if(head_.begin(), head_.end(), [&](const auto& c) { return whole_word(c) != nullptr; });
      if (first != head_.end() && whole_word(*first)->fuzzy_spelling()) {
        const auto typed = std::find_if(first + 1, head_.end(), [&](const auto& c) {
          const auto p = whole_word(c);
          return p && !p->fuzzy_spelling();
        });
        if (typed != head_.end() && !FuzzyLeads(whole_word(*first), whole_word(*typed), context.fuzzy_lead_margin) &&
            !(weigh_fuzzy && FuzzyFarLikelier(*first, *typed)) && !ChosenFuzzy(*first, context))
          std::rotate(first, typed, typed + 1);
      }
      // Nor does a piece put together from the typed letters (粗去, 桑班) stand before a dictionary word far likelier.
      const auto lead = !weigh_fuzzy || head_.empty() || head_.front()->text() == context.chosen ? nullptr : As<Sentence>(Candidate::GetGenuineCandidate(head_.front()));
      if (lead && lead->end() == end_ && lead->components().size() > 1 && !lead->fuzzy_spelling()) {
        const auto word = std::find_if(head_.begin() + 1, head_.end(), [&](const auto& c) { return whole_word(c) != nullptr; });
        const auto of = word == head_.end() ? nullptr : whole_word(*word);
        if (of && of->fuzzy_spelling() && of->type() != "completion" && of->is_exact_match() &&
            cyime::FuzzyWordLeadsPiece(HanCharacters(of->text()).size(), of->text(), of->weight(), lead->weight()))
          std::rotate(head_.begin(), word, word + 1);
      }
    }
    // A whole English word should not lose to guessed Chinese abbreviations.
    // Fully spelled Chinese (e.g. you -> 有) and explicit non-dictionary entries
    // retain their native priority. No word list or fixed candidate is injected.
    // Nor does it lose to a word reached only through a spelling correction (2026-11-11: with 邻键纠错 on, a
    // corrected 空 "kong" in second place kept ok below it).
    // The same word written another way (OK for ok, US for us: the English dictionary has both, with the same
    // code) does not stop it either: before, ok stopped right behind OK, which came after the guessed 偶看 欧卡
    // 藕块 欧坑, so ok was 6th with the switch off too (2026-11-11, tablet probe). The variant keeps its place
    // after the Chinese words.
    if (!numeric && !input.empty() && input.find_first_not_of("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ") == std::string::npos) {
      const auto exact = std::find_if(head_.begin(), head_.end(), [&](const auto& c) {
        return c->start() == 0 && c->end() == end_ && c->text() == input && c->type() == "table";
      });
      if (exact != head_.end()) {
        // 2026-12-04 (他：「bug 都在 不过 前面 这种就不合理 但是 ok 这种中文也常用的应该在前面」): a guessed abbreviation at
        // least as common as the English word in Chinese text keeps its place (不过 for bug, 2.1M against 0.12M); a
        // rarer one does not (偶看 for ok, 6256 against 0.19M). cyime_english_weights.txt; an English word it does not
        // measure goes up past every guess as before.
        const double* english = EnglishWeight(input);
        auto insertion = exact;
        while (insertion != head_.begin()) {
          auto previous = insertion - 1;
          const auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(*previous));
          if (SameWordOtherCase(*previous, input, end_)) { insertion = previous; continue; }
          // 2026-12-14 (emulator, ok 5th with and without 邻键纠错 since 1.16.11): the mixed words that only start with
          // what was typed (OK啊 OK了 OK吗 …, completions from cyime_cn_en) came between OK and ok and stopped it, so the
          // rule above never reached the guessed 偶看 欧卡. A completion is longer than what was typed; the word the keys
          // spell in full goes ahead of it (as a learned completion gives way to a word spelt in full, learned_spelling.h).
          if (phrase && phrase->type() == "completion") { insertion = previous; continue; }
          if (!phrase || HanCharacters(phrase->text()).empty() ||
              (SpellingCoverage(phrase) >= 1.0 && !Corrected(phrase))) break;
          if (english && !Corrected(phrase) && phrase->weight() >= *english) break;
          insertion = previous;
        }
        std::rotate(insertion, exact, exact + 1);
      }
    }
    // 2026-11-30 group chat (double pinyin with 双拼简拼 on: C罗 16th, 大V Q币 B超 not in the first 30): a mixed word
    // whose code is the whole input (clo C罗, qbi Q币) is typed out in full, while 简拼 makes every key an initial too
    // and fills the menu with words read through initials (村落 c'lo, 铅笔 q'bi). As a whole English word above, it does
    // not lose to those guesses; Chinese words spelling every key in full (频段 for PC端's pcdt) keep their order.
    // Double pinyin's mixed-word tables only (en_dicts/cn_en_<scheme>); 26 keys' cyime_cn_en stands there already.
    if (!numeric && !input.empty()) {
      const auto mixed = std::find_if(head_.begin(), head_.end(), [&](const auto& c) { return MixedWord(c, end_); });
      if (mixed != head_.end()) {
        auto insertion = mixed;
        while (insertion != head_.begin()) {
          const auto phrase = As<Phrase>(Candidate::GetGenuineCandidate(*(insertion - 1)));
          if (!phrase || HanCharacters(phrase->text()).empty() ||
              (SpellingCoverage(phrase) >= 1.0 && !Corrected(phrase))) break;
          --insertion;
        }
        std::rotate(insertion, mixed, mixed + 1);
      }
      // From there it gives way to the far more common of those words (装备 before 装B for zhuangb), on 26 keys too.
      MixedWordsByWorth(context.code_prior);
    }
    // Imported English words (CellDictionaryEnglish) come right after the first Chinese
    // candidate on nine keys, where short digit codes collide with common Chinese: they
    // never take the first place from it.
    if (!input.empty() && input.find_first_not_of("0123456789' ") == std::string::npos) {
      const auto chinese = std::find_if(head_.begin(), head_.end(), [](const auto& c) {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        return !p || !p->language() || p->language()->name().rfind("user_cyime_cells_en", 0) != 0;
      });
      if (chinese != head_.begin() && chinese != head_.end()) std::rotate(head_.begin(), chinese, chinese + 1);
    }
    // 2026-11-08「九键打不出来 fuck、B站」: the bundled English and mixed words (B站, T恤) of nine keys and 14 keys
    // (t9_english_translator, exact_quality) come right after the Chinese candidates that spell every key of the
    // input in full (nine-key bang: 帮 棒 绑 … 傍), and at the earliest in the 6th place; 26 keys' mixed words
    // (cn_en) move up to that place when they come later. Before, they came after every Chinese word (shit 87th
    // on nine keys, B站 118th on 14 keys and 45th on 26 keys). A first version put them 6th outright, which moved
    // a fully spelled 傍 from 20th to 21st (nine-key replay gate, 2026-11-08). A learned one is left where its
    // learned quality puts it (first after one pick); 26 keys' English words (melt_eng) keep their rule above.
    // 2026-11-11「都按权重算」: mixed words (B站, 哆啦A梦, C罗) are no longer placed here. Typed in full they sat 6th,
    // off the candidate bar; they now carry public-corpus weights on the Chinese scale (data/cyime_mixed_word_counts.tsv)
    // and stand where Rime's quality puts them. Only pure English words keep this rule.
    {
      constexpr size_t kSlot = 5;
      auto bundled_kind = [&](const an<Candidate>& c) -> int {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        if (!p || !p->language() || c->end() != end_ || p->entry().commit_count > 0) return 0;
        const auto& name = p->language()->name();
        if (name != "cyime_t9_english" && name != "cyime_k14_english") return 0;
        // Prefix completions (advance, Beta版 for 2382; lambda演算 for 526232) carry end == end_ and would otherwise
        // jump ahead of partial Chinese words and ahead of the exact whole English word moved below.
        if (p->type() == "completion") return 2;
        if (p->type() != "table" && p->type() != "user_table") return 0;
        // Four keys or more: shorter English words (go, the) stay after the Chinese ones. Mixed words: by weight.
        return c->end() - c->start() >= 4 && HanCharacters(p->text()).empty() ? 1 : 0;
      };
      // A single-syllable Chinese character reading every key of the input as a full letter of its pinyin
      // (nine-key bang: 帮 棒 绑 … 傍, 20th in the replay gate). Multi-character homophones beyond the first kSlot
      // (42662: 24 homophones of hao ma / gan ma) do not push exact five-letter English words like gamma off the menu.
      auto fully_spelled_char = [&](const an<Candidate>& c) {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        if (!p || c->end() != end_ || HanCharacters(p->text()).size() != 1) return false;
        size_t keys = 0, letters = 0;
        for (size_t i = c->start(); i < end_ && i < input.size(); ++i) keys += input[i] != ' ' && input[i] != '\'';
        for (unsigned char ch : c->comment())
          letters += (ch & 0xC0) != 0x80 && ch != ' ' && ch != '\'' && !(ch >= '0' && ch <= '9');
        return letters > 0 && letters == keys;
      };
      size_t whole_others = 0, others = 0, exact_slot = 0;
      bool saw_partial = false;
      std::vector<int> move(head_.size(), 0);  // 1: exact whole word, 2: prefix completion
      for (size_t i = 0; i < head_.size(); ++i) {
        const int kind = bundled_kind(head_[i]);
        if (kind) {
          move[i] = kind;
        } else {
          if (!saw_partial && head_[i]->end() == end_) {
            ++whole_others;
            if (whole_others <= kSlot) exact_slot = others + 1;
          } else {
            saw_partial = true;
          }
          if (fully_spelled_char(head_[i])) exact_slot = std::max(exact_slot, others + 1);
          ++others;
        }
      }
      if (exact_slot == 0 && others > 0) exact_slot = std::min(kSlot, others);
      const size_t completion_slot = std::max(exact_slot, std::min(kSlot, others));
      CandidateList moved_exact, moved_completions;
      for (size_t i = 0; i < head_.size(); ++i) {
        if (move[i] == 1) moved_exact.push_back(head_[i]);
        else if (move[i] == 2) moved_completions.push_back(head_[i]);
      }
      if (!moved_exact.empty() || !moved_completions.empty()) {
        CandidateList result;
        result.reserve(head_.size());
        size_t emitted = 0;
        bool exact_inserted = moved_exact.empty();
        bool comp_inserted = moved_completions.empty();
        for (size_t i = 0; i < head_.size(); ++i) {
          if (move[i] != 0) continue;
          if (!exact_inserted && emitted == exact_slot) {
            result.insert(result.end(), moved_exact.begin(), moved_exact.end());
            exact_inserted = true;
          }
          if (!comp_inserted && emitted == completion_slot) {
            result.insert(result.end(), moved_completions.begin(), moved_completions.end());
            comp_inserted = true;
          }
          result.push_back(head_[i]);
          ++emitted;
        }
        if (!exact_inserted) result.insert(result.end(), moved_exact.begin(), moved_exact.end());
        if (!comp_inserted) result.insert(result.end(), moved_completions.begin(), moved_completions.end());
        head_.swap(result);
      }
      // (2026-11-09's「a learned mixed word comes first」was removed on 2026-11-11: a pick raises its weight in the
      // user dictionary like any learned word, and the weight decides.)
    }
    // 2026-11-27 GitHub #539「部分中英混合词优先级高于更常用的中文词」(26 keys without a word model: sx gave S形
    // before 实现, xg X光 before 效果). cn_en's quality is that of a pinyin word typed in full (2.2, 2026-11-11), so the
    // weight decides between B站 and 霸占 for bzhan. Typed only in part (sx of sxing) the mixed word is a completion and
    // pays nothing for the letters left out, while a Chinese word read through initials pays for every syllable typed
    // in part: S形 (2017, ln -10.81) came before 实现 (631251, ln -5.07, read through s + x -11.06). Such a completion
    // now pays ln 0.5 (Rime's abbreviation penalty) for each of its Chinese characters, none of which is known to be
    // typed in full, and follows every Chinese candidate of the whole input that still weighs more (S形 -11.50 after
    // 实现; X光 -7.77 after 效果 习惯 性格 西瓜). Typed in full (bzhan, cluo) nothing changes, and one picked before
    // keeps its place.
    if (!numeric) {
      auto mixed_completion = [&](const an<Candidate>& c) -> an<Phrase> {
        if (c->start() != 0 || c->end() != end_) return nullptr;
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        if (!p || p->type() != "completion" || !p->language() || p->entry().commit_count > 0) return nullptr;
        const auto& name = p->language()->name();
        return name == "cyime_cn_en" || name == "en_dicts/cn_en" ? p : nullptr;
      };
      static const double kPartlyTyped = std::log(0.5);
      auto heavier_chinese = [&](const an<Candidate>& c, double weight) {
        if (c->start() != 0 || c->end() != end_ || mixed_completion(c)) return false;
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        return p && p->language() && p->language()->name() != "cyime_cn_en" &&
               p->language()->name() != "en_dicts/cn_en" && !HanCharacters(p->text()).empty() && p->weight() > weight;
      };
      for (size_t i = 0; i < head_.size();) {
        size_t last = i;
        if (const auto p = mixed_completion(head_[i])) {
          // HanCharacters() is empty for a text with letters, so the characters of S形 are counted here.
          size_t han = 0;
          for (auto it = p->text().begin(); it != p->text().end();) {
            const auto cp = SafeNext(it, p->text().end());
            han += (cp >= 0x3400 && cp <= 0x9fff) || (cp >= 0x20000 && cp <= 0x323af);
          }
          const double weight = p->weight() + kPartlyTyped * static_cast<double>(han);
          for (size_t j = i + 1; j < head_.size(); ++j)
            if (heavier_chinese(head_[j], weight)) last = j;
        }
        // Moved: the candidate now at i is the next one, and the moved completion has nothing heavier after it.
        if (last > i) std::rotate(head_.begin() + i, head_.begin() + i + 1, head_.begin() + last + 1);
        else ++i;
      }
    }
    // A corrected whole word goes first when it is far more common than the typed reading's word (2026-11-05,
    // replacing the 10-21 rule that kept the typed reading first: fandu gave 贩毒 before 单独). The corrected word's
    // own frequency (its weight without the log 0.01 correction penalty per corrected syllable) must be at least
    // 2000 times the typed word's (2026-11-08, was 50: genshou gave 分手 before 跟手, which is not a slip; at 50 times
    // 18 of 3000 correctly typed dictionary words lost first place to a correction, at 2000 none, and keyifuzhi keeps
    // 可以复制, which is just 1000 times rarer than 可以辅助). Words in the user's own dictionary are never compared:
    // their weights are on another scale (canting gave 反映 over 餐厅 once both were learned), and a learned typed word
    // is the user's own choice; a typed reading that is a sentence keeps its place (promoting over sentences
    // changed 35 of 3158 correctly typed comment clauses, 牛逼 → 就比), and so does a typed word read mostly
    // through initials (ld 老大, not 了; wyjyx 我研究一下, not 网易邮箱). A slip often leaves one letter read as an
    // initial, so a word with at least half of its letters fully spelled still counts as typed out. A single
    // syllable keeps its typed character: one slipped letter there is a different syllable (ga 尬, not 他; ao 奥, not 我;
    // den 扽, not 人, though 的呢 read as de + n comes first here and only cyime_single_syllable moves it down).
    if (!numeric && head_.size() >= 2) {
      auto corrections = [](const an<Phrase>& p) {
        const auto marks = p->correction_marks();
        return static_cast<int>(std::count(marks.begin(), marks.end(), '='));
      };
      const bool syllable = std::any_of(head_.begin(), head_.end(), [&](const auto& c) {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
        return p && p->end() == end_ && HanCharacters(p->text()).size() == 1 && corrections(p) == 0;
      });
      const auto top = As<Phrase>(Candidate::GetGenuineCandidate(head_.front()));
      if (!context.explicit_aux && !syllable && top && !As<Sentence>(top) && top->end() == end_ &&
          HanCharacters(top->text()).size() >= 2 && SpellingCoverage(top) >= 0.5) {
        // A corrected whole word is first listed by its weight among the typed words (2026-11-12): the translator puts
        // every typed word of the full length before any corrected one, so 已经 for yijin came after ten words read
        // yi'jin, off the first page (of the 1500 most common words, 600 end in ng; with the g left off 484 were not
        // in the first five). Its weight carries the correction penalty (0.01 per corrected syllable), so it only
        // passes typed words at least 100 times rarer, and never takes the first place here: that is decided below.
        // Learned words keep their places (their weights are on another scale).
        {
          size_t best = 0;
          double best_weight = 0;
          for (size_t i = 2; i < head_.size(); ++i) {
            const auto p = As<Phrase>(Candidate::GetGenuineCandidate(head_[i]));
            if (!p || As<Sentence>(p) || p->end() != end_ || head_[i]->start() != 0 || p->type() == "user_phrase" ||
                corrections(p) == 0 || HanCharacters(p->text()).size() < 2) continue;
            if (!best || p->weight() > best_weight) { best = i; best_weight = p->weight(); }
          }
          for (size_t i = 1; best && i < best; ++i) {
            const auto p = As<Phrase>(Candidate::GetGenuineCandidate(head_[i]));
            if (!p || As<Sentence>(p) || p->end() != end_ || p->type() == "user_phrase" || corrections(p) > 0 ||
                HanCharacters(p->text()).empty() || p->weight() >= best_weight) continue;
            std::rotate(head_.begin() + i, head_.begin() + best, head_.begin() + best + 1);
            break;
          }
        }
        const auto limit = head_.begin() + std::min<size_t>(5, head_.size());
        int count = 0;
        const auto corrected = std::find_if(head_.begin() + 1, limit, [&](const auto& c) {
          const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
          return p && !As<Sentence>(p) && p->end() == end_ && !HanCharacters(p->text()).empty() &&
                 (count = corrections(p)) > 0;
        });
        // t9/correction_lead_bias (the keyboard's correction strength, ln units) is added to the 2000.
        const double kMargin = std::log(2000.0) + correction_lead_bias;
        if (corrected != limit && corrections(top) == 0) {
          const auto p = As<Phrase>(Candidate::GetGenuineCandidate(*corrected));
          // Only the first corrected syllable's penalty is given back (2026-11-12): a word that needs two or three
          // slips at once must be 100 times more common again for each further one. With every penalty given back,
          // paofuchan (剖腹产 as commonly misread) gave 排土场 first once a dropped final g counted as a slip too:
          // o for i, f for t and the g, three in one word. That entry has no count in the dictionary at all (the
          // misreadings of others.dict), which reads as rarer than anything: a typed word counts as seen once at least
          // (a dictionary weight is ln count - ln 1e8, Dictionary's kS).
          static const double kOnce = -std::log(1e8);
          // What that syllable was charged: ln 100, or less for a tap on the border of the two keys.
          const double penalty = p->correction_charge();
          if (top->type() != "user_phrase" && p->type() != "user_phrase" && count > 0 &&
              p->weight() + penalty >= std::max(top->weight(), kOnce) + kMargin)
            std::rotate(head_.begin(), corrected, corrected + 1);
        }
      }
    }
    // 2026-11-29 (「每次准确打出的拼音都会是在候选栏靠后的位置」; jiangehao gave 减少, read through ian/iang 模糊音 and
    // e for s, before 间隔号): when the letters as typed spell a whole dictionary word, that word comes first and a
    // first candidate that reads them otherwise (a correction, a fuzzy syllable) follows it, one tap away. Pinyin is
    // dense, so a slip often spells another word; the word model cannot tell which was meant, and a person who typed
    // the letters right must not have to look for the word. Corrected words still lead where the typed letters spell
    // no whole word, and a typed reading partly made of initials is still weighed by the rule above. 5638 correctly
    // typed rare words and clauses (26 keys, 保守): 16 lost first place to such a reading, 2 now; of 3350 slips, the
    // share whose first candidate is the word meant fell by 1.3 points for one wrong key in a word. Learned words keep
    // their places.
    // Nine keys too (2026-11-29, 模糊音 all on): 526326 gave 难道 (l for k, then n for l) before 看到, and 43632 很好 before
    // 很大; 1855 of 5638 correctly typed words lost first place. Digits spell a word in full only through its syllables'
    // own keys (spelt_in_full; quality_len stops at three syllables).
    if (head_.size() >= 2) {
      const auto top = As<Phrase>(Candidate::GetGenuineCandidate(head_.front()));
      if (top && top->end() == end_ &&
          (top->type() != "user_phrase" || ((context.explicit_aux || context.auto_aux) && Corrected(top))) &&
          (Corrected(top) || top->fuzzy_spelling())) {
        const auto exact = std::find_if(head_.begin() + 1, head_.end(), [&](const auto& c) {
          const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
          return p && !As<Sentence>(p) && c->start() == 0 && c->end() == end_ &&
                 ((!numeric && WholeAndSpelt(c, end_)) || p->spelt_in_full()) && !HanCharacters(p->text()).empty() &&
                 p->type() != "completion" && !Corrected(p) && !p->fuzzy_spelling();
        });
        if (exact != head_.end() &&
            (Corrected(top) || (!FuzzyLeads(top, As<Phrase>(Candidate::GetGenuineCandidate(*exact)),
                                            context.fuzzy_lead_margin) &&
                                !(weigh_fuzzy && FuzzyFarLikelier(head_.front(), *exact)) &&
                                !ChosenFuzzy(head_.front(), context))))
          std::rotate(head_.begin(), exact, exact + 1);
      }
    }
    if (context.likelihood && !numeric) OrderByLikelihood(context);
    // A lone initial with a capital after it (pT, 怕T) is an initial, not a slip of a, o or e: 噢T and 噢H是 came first with
    // 邻键纠错 on, p read as o, for the vowel is a syllable of its own and pays only for the slip, not for being an initial
    // (2026-12-26, #1298). What reads the letters as typed goes before them, among those that read as many letters; a slip
    // in a longer syllable (nihsoH) is still put right.
    if (capitals_ && !numeric && !merged_corrections_) {
      for (auto from = head_.begin(); from != head_.end();) {
        const auto until = std::find_if(from, head_.end(), [&](const auto& c) { return c->end() != (*from)->end(); });
        std::stable_partition(from, until, [&](const auto& c) {
          return Learned(c) || !InitialReadAsVowel(As<Phrase>(Candidate::GetGenuineCandidate(c)), input);
        });
        from = until;
      }
    }
    // 2026-11-09「打完前面有 B站，顿一下被挤到后面」: the readings added after a pause (omission, swapped letters)
    // never push down a 26-key mixed word whose code is the whole typed input (bzhan B站, txu T恤): it keeps its
    // place among the first ten and the added readings go before or after it. Chinese words, learned ones too, still
    // make room as before (most typed words are learned, so they would keep every correction off the first page).
    std::vector<std::pair<size_t, an<Candidate>>> kept;
    if (!numeric && (omission || edits)) {
      for (size_t i = 2; i < std::min<size_t>(10, head_.size()); ++i) {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(head_[i]));
        if (p && p->language() && head_[i]->start() == 0 && head_[i]->end() == end_ && p->type() != "completion" &&
            (p->language()->name() == "cyime_cn_en" || p->language()->name() == "en_dicts/cn_en"))
          kept.emplace_back(i, head_[i]);
      }
    }
    auto weight = [](const an<Candidate>& item) {
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(item));
      return p ? p->weight() : 0.0;
    };
    auto corrected = [&](const an<Candidate>& item) {
      if (numeric || item->type() == "cyime_omission" || item->end() != end_) return false;
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(item));
      return p && p->correction_marks().find('=') != std::string::npos;
    };
    size_t inserted = 0;
    if (omission && head_.size() >= 2) {
      Segment segment(0, input.size());
      segment.tags.insert("abc");
      auto alternatives = omission->Query(input, segment);
      // 14 keys (pause_letters): readings spelt as typed come first in the pause prism and are passed over one by one
      // (LetterKeyEdit), so its first reading being the first candidate says nothing (PC check: 时候 for shi huo, whose
      // first reading 失火 is spelt as typed).
      // 26 keys (pause_likely without pause_kinds, see Apply; 2026-12-21, 这也敢草车 for 这也敢超车): the pause prism
      // lists the readings spelt as typed too, so its first reading is often the first candidate itself (caoche: 槽车,
      // then 倒车 and 超车), and looking no further left a dropped letter's common word out of the menu altogether.
      // There the readings are passed over one by one, as on 14 keys, and a reading is taken only when it is the typed
      // letters with exactly one left out (LeavesOneOut) and pause_likely finds it likely enough. Where the prism's
      // first reading is another, it is offered as before, but a reading with two or more syllables changed must pass
      // pause_likely too (zheyegancaoche gained 这也感到错愕 third: cao read as dao, che as cuo e).
      const bool weighed = !numeric && pause_kinds < 0 && !pause_letters && static_cast<bool>(pause_likely);
      const bool past_typed = weighed && alternatives && !alternatives->exhausted() && alternatives->Peek() &&
                              alternatives->Peek()->text() == head_.front()->text();
      if (alternatives && !alternatives->exhausted() && alternatives->Peek() &&
          (pause_letters || past_typed || alternatives->Peek()->text() != head_.front()->text())) {
        const auto original = head_;
        // Letter-input corrections the typing already found (neighbour key, swapped, doubled or extra letter)
        // are not pushed down by a rarer omission reading: an omission reading goes above such a correction in the
        // first five only when its word weight is higher (2026-11-03: a pause moved 今天 for jintiab from 3rd to
        // 6th; jntian still gets 今天 above 纪念日). The two translators' qualities are on different scales.
        // Only corrections of the whole input count: a shorter word's weight is not comparable with a sentence's.
        for (size_t i = 0; i < (pause_letters ? 64 : 10) && inserted < 2 && !alternatives->exhausted(); ++i) {
          auto c = alternatives->Peek();
          alternatives->Next();
          if (!c || c->start() != 0 || c->end() != input.size() ||
              hidden.count(c->text()) || HanCharacters(c->text()).empty()) continue;
          // Double pinyin (cyime_pause_correction): only a reading with one key left out, doubled or swapped, of a
          // kind whose switch is on, and only when the word model finds it more likely than the first candidate by
          // the scheme's margin. Two keys a syllable leave so many such readings that correctly typed clauses got
          // one too (22 of 670: 你到家了没 gained 你到家了吗我).
          // 14 keys (pause_letters): one key a letter, the kind read from the reading's syllables.
          const int kind = pause_letters ? LetterKeyEdit(c, pause_letters, input) : TwoKeyEdit(c->text(), input.size());
          // 14 keys, a key left out while every key as typed is already spelt out by the first candidate (whole
          // input, full syllables): the shorter syllable is a real one too (yan for yuan, ang for wang), so the
          // model alone cannot tell a slip (2026-11-20 PC check: 语言键 gained 医院见 and 以演讲, 已经用得很爽了
          // gained 很失望了). A dictionary word typed out key by key (语言键) is not traded for a sentence pieced
          // together from shorter words, only for another dictionary word (新栽 for xin zai: 现在); a sentence is not
          // traded for a reading of a different number of characters (one syllable read as two, 爽 as 失望).
          // Doubled and swapped keys keep only the model gate (九百元 for jiin tian, 西瓜刀 for zih dao: 今天, 知道).
          bool spelt_word = false;
          if (pause_letters && kind == kEditOmission && WholeAndSpelt(head_.front(), end_)) {
            spelt_word = !As<Sentence>(Candidate::GetGenuineCandidate(head_.front()));
            if (spelt_word ? static_cast<bool>(As<Sentence>(Candidate::GetGenuineCandidate(c)))
                           : HanCharacters(c->text()).size() != HanCharacters(head_.front()->text()).size()) continue;
          }
          if (pause_kinds >= 0 && (!(kind & pause_kinds) ||
                                   (pause_likely && !pause_likely(c, head_.front(), head_.front()->end() == end_, kind,
                                                                  spelt_word)))) continue;
          if (past_typed && !LeavesOneOut(c, input)) continue;
          if (weighed && (past_typed || CorrectedSyllables(c) >= 2) &&
              !pause_likely(c, head_.front(), head_.front()->end() == end_, kind, spelt_word)) continue;
          auto same = [&](const auto& item) { return item->text() == c->text(); };
          auto first_five = original.begin() + std::min<size_t>(5, original.size());
          // 14 keys: a word in the first five that reads only part of the keys does not count as offered (choosing it
          // leaves keys behind); one in the first two stays where it is.
          auto offered = [&](const auto& item) { return same(item) && (!pause_letters || item->end() == end_); };
          if (std::any_of(original.begin(), original.begin() + std::min<size_t>(2, original.size()), same) ||
              std::any_of(original.begin(), first_five, offered) ||
              std::any_of(head_.begin() + 2, head_.begin() + std::min<size_t>(7, head_.size()), [&](const auto& item) {
                return item->type() == "cyime_omission" && same(item);
              })) continue;
          const double own = weight(c);
          auto old = std::find_if(head_.begin(), head_.end(), same);
          // 26 keys & 14 keys (#781): the same word already further down may read only part of the keys
          // (e.g. 你好 for niho of nihoa, or 我们 for QOm of QOmBE); never replace a full-input pause reading
          // with a partial candidate, otherwise tapping it consumes only part of the input and requires a second tap.
          if (old != head_.end()) {
            if ((*old)->end() == end_) c = *old;
            head_.erase(old);
          }
          seen_.insert(c->text());
          // A dictionary word that only finishes the last syllable typed (TailCompletion) leads a first candidate
          // that is a sentence pieced together from the letters as typed, when the word model finds the word more
          // likely by kCompletionMargin (2026-11-29, guangga: 广告 after 光噶, third and marked 纠错; on 14 keys 逛哈).
          // The letters as typed spell no word there, so nothing typed in full loses its place; the sentence follows.
          // It is not marked 纠错: nothing was corrected.
          if (!context.explicit_aux && !context.auto_aux && completion_leads && omission_dict &&
              As<Sentence>(Candidate::GetGenuineCandidate(head_.front())) && head_.front()->end() == end_ &&
              !As<Sentence>(Candidate::GetGenuineCandidate(c)) && HanCharacters(c->text()).size() >= 2 &&
              TailCompletion(c, omission_dict, input, pause_letters != nullptr) && completion_leads(c, head_.front())) {
            head_.insert(head_.begin(), New<ShadowCandidate>(c, "cyime_omission", c->text(), c->comment(), false));
            ++inserted;
            omission_inserted = true;
            completion_led = true;
            continue;
          }
          size_t at = 2;
          while (at < std::min<size_t>(5 + inserted, head_.size()) &&
                 (head_[at]->type() == "cyime_omission" || (corrected(head_[at]) && weight(head_[at]) >= own)))
            ++at;
          head_.insert(head_.begin() + std::min(at, head_.size()),
                       New<ShadowCandidate>(c, "cyime_omission", c->text(), "纠错", false));
          ++inserted;
          omission_inserted = true;
        }
      }
    }
    if (edits && head_.size() >= 2) edit = edits->Best(input, false, head_.front()->text());
    if (edit && head_.size() >= 2 && !hidden.count(edit->text()) && !HanCharacters(edit->text()).empty()) {
      auto same = [&](const auto& c) { return c->text() == edit->text(); };
      auto original = std::find_if(head_.begin(), head_.end(), same);
      if (original >= head_.begin() + std::min<size_t>(5, head_.size())) {
        if (original != head_.end()) head_.erase(original);
        seen_.insert(edit->text());
        // Among the readings added after a pause and the corrections found while typing, the more common word comes
        // first (2026-11-16): the swapped-letter reading used to go behind the omission readings, which the omission
        // prism finds for nearly any input, so it was fifth (26-key words with two letters swapped, wanted word in
        // the first three after the pause 58%, 79% with the omission readings off). It now passes those of lower
        // word weight only: put third outright, it pushed 你说 for nihuo behind 你后 (uo read as ou).
        const double own = weight(edit);
        size_t at = 2;
        while (at < std::min<size_t>(5 + inserted, head_.size()) &&
               (head_[at]->type() == "cyime_omission" || corrected(head_[at])) && weight(head_[at]) >= own)
          ++at;
        head_.insert(head_.begin() + std::min(at, head_.size()), New<ShadowCandidate>(
            edit, "cyime_spelling_edit", edit->text(), numeric ? edit->comment() : "纠错", false));
        omission_inserted = true;
      }
    }
    // After a pause the most common corrected whole word comes third when only made-up sentences, initials and
    // shorter words are ahead of it (2026-11-16): while typing, the translator lists every sentence it can compose
    // from the letters as typed before any corrected word, so a doubled or extra letter left the wanted word fourth
    // to tenth (duuole: 都有了, 度U哦了, 度过了 before 多了). A word typed out in full, a learned word and a more
    // common pause reading keep their places before it, and so do the first two candidates. Not in double pinyin
    // (pause_kinds >= 0): its pause readings cover these slips already, and the corrected words listed for a correctly
    // typed clause there are longer phrases it could begin (是这样的 gained 一个运动员 third, 10 of 670 clauses).
    if (!numeric && pause_kinds < 0 && (omission || edits) && head_.size() > 3) {
      size_t best = 0;
      double best_weight = 0;
      for (size_t i = 2; i < head_.size(); ++i) {
        if (!corrected(head_[i]) || head_[i]->start() != 0) continue;
        // Not one OrderByLikelihood put behind as unlikely: this would bring it back to third after every pause.
        if (std::find(unlikely_.begin(), unlikely_.end(), head_[i]) != unlikely_.end()) continue;
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(head_[i]));
        if (As<Sentence>(p) || p->type() == "user_phrase" || HanCharacters(p->text()).size() < 2) continue;
        if (!best || p->weight() > best_weight) { best = i; best_weight = p->weight(); }
      }
      auto stays = [&](const an<Candidate>& item) {
        if (item->type() == "cyime_omission" || item->type() == "cyime_spelling_edit")
          return weight(item) >= best_weight;
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(item));
        if (!p || HanCharacters(p->text()).empty()) return false;
        if (p->type() == "user_phrase") return true;
        return !As<Sentence>(p) && item->start() == 0 && p->end() == end_ && SpellingCoverage(p) >= 0.5 &&
               p->correction_marks().find('=') == std::string::npos;
      };
      size_t at = 2;
      while (best > 2 && at < std::min<size_t>(5, best) && stays(head_[at])) ++at;
      if (best > 2 && at < std::min<size_t>(5, best)) {
        std::rotate(head_.begin() + at, head_.begin() + best, head_.begin() + best + 1);
        omission_inserted = true;
      }
    }
    for (const auto& [index, cand] : kept) {
      const auto now = std::find(head_.begin(), head_.end(), cand);
      if (now != head_.end() && static_cast<size_t>(now - head_.begin()) > index)
        std::rotate(head_.begin() + index, now, now + 1);
    }
    // Merged keys: the corrected reading never leads a reading of all the keys as typed (corrected dictionary words
    // outweighed typed sentences: 很容易 before 很同意 for GEBTOBGTU, 不要脸 before 不太乱); it follows the first one.
    // When nothing reads all the keys as typed it keeps its place. A word that is not Chinese counts only right
    // behind it, where it stood first before the correction came in (CTUmE: CyIME, not 吃么).
    if (merged_corrections_ && head_.size() >= 2) {
      auto is_corrected = [](const an<Candidate>& item) {
        const auto p = As<Phrase>(Candidate::GetGenuineCandidate(item));
        return p && p->correction_marks().find('=') != std::string::npos;
      };
      // A corrected sentence first is the word model's choice (t9/slip_correction_margin, t9/slip_whole_words) and stays
      // before Chinese readings; the word model knows nothing of a word that is not Chinese, so that one still leads.
      const auto front = Candidate::GetGenuineCandidate(head_.front());
      if (is_corrected(head_.front())) {
        const bool chosen = front && front->type() == "sentence";
        const auto second = head_.begin() + 1;
        const auto typed = std::find_if(second, head_.end(), [&](const an<Candidate>& item) {
          if (is_corrected(item)) return false;
          return item == *second || (!chosen && !HanCharacters(item->text()).empty());
        });
        // A sentence put together with such a word in it is no word: the model weighed it (你告诉我一亿K金G点的电话吧 stood
        // before 你告诉我一下景点的电话吧, one key pressed for the next, 2026-12-25).
        const bool typed_sentence = typed != head_.end() && As<Sentence>(Candidate::GetGenuineCandidate(*typed));
        if (typed != head_.end() && (*typed)->start() == 0 && (*typed)->end() == end_ &&
            (!chosen || (HanCharacters((*typed)->text()).empty() && !typed_sentence)))
          std::rotate(head_.begin(), typed, typed + 1);
      }
    }
    if (!context.rest.empty()) OrderPieces(context.rest, context.rest_start);
    K14EnglishNotFirst();
    KeepSeen(context.seen);
    ListPieces(context);
    if (particles) particles->Promote(input, particle_start, head_, hidden, seen_, exact_lookup);
    Advance();
  }
  bool Next() override { current_.reset(); Advance(); return !exhausted(); }
  an<Candidate> Peek() override { return current_; }
 private:
  // 14 keys: an English word not picked before (cyime_k14_english) gives the first place to the first Chinese candidate.
  void K14EnglishNotFirst() {
    if (head_.size() < 2) return;
    const auto top = As<Phrase>(Candidate::GetGenuineCandidate(head_.front()));
    if (!top || !top->language() || top->language()->name() != "cyime_k14_english" || top->entry().commit_count > 0 ||
        !HanCharacters(top->text()).empty()) return;
    const auto chinese = std::find_if(head_.begin() + 1, head_.end(), [](const an<Candidate>& c) {
      return !HanCharacters(c->text()).empty();
    });
    if (chinese != head_.end()) std::rotate(head_.begin(), chinese, chinese + 1);
  }
  // The candidate the user was looking at when the typing stopped does not vanish from the menu. After a pause the menu
  // is made again and of other sentences (t9/model_sentences_on_pause, T9PieceSentences), and the rules that keep what led
  // (t9_sentence_rescore.cc) only know what led among those: 餐馆的 gave way to 参观的 and could be found nowhere. Pieces of
  // public dialogue after their text and at the start of a message, 2439 of one to six characters (2026-12-24, 34 MB
  // model): it was gone at 95 on 14 keys, 39 in Xiaohe and 8 on 26 keys, and was the one wanted at 6, 17 and 0. It
  // stands third where another candidate reads all the keys behind the new first one: the models prefer that one
  // (nine keys, 2026-12-23: held at the second place it took 12 wanted sentences from there and gave 3).
  void KeepSeen(const an<Candidate>& seen) {
    if (!seen || head_.empty() || hidden.count(seen->text())) return;
    const auto same = [&](const an<Candidate>& c) { return c->text() == seen->text(); };
    if (std::any_of(head_.begin(), head_.end(), same)) return;
    size_t place = 1;
    while (place < SeenPlace() && place < head_.size() && head_[place]->end() == end_) ++place;
    head_.insert(head_.begin() + place, seen);
    seen_.insert(seen->text());
  }
  // Two or three characters that no dictionary has as one word (没关火, 有点懒, 投诉我): short input lists one sentence on nine
  // keys and none on letters where a word reads the keys, so when another one was meant it was nowhere, on no page
  // (nine keys 246 of 1403 everyday phrases, 14 keys 185, 26 keys 132; 2026-12-25). The best kPiecesListed of the others
  // stand behind the candidates that read all the keys and before those that read a part, none more than kPieceFar less
  // likely than the first candidate. Nothing else moves: the first candidate and the words keep their places.
  static constexpr double kPieceFar = 5.0;
  void ListPieces(const PhraseContext& context) {
    if (context.pieces_listed) context.pieces_listed->clear();
    const size_t most = PiecesListed();
    if (!most || !context.pieces || !context.piece_worth || !context.pieces_listed || head_.empty()) return;
    const auto first = As<Phrase>(Candidate::GetGenuineCandidate(head_.front()));
    const size_t characters = first && first->end() == end_ ? HanCharacters(first->text()).size() : 0;
    if (characters < 2 || characters > 3) return;
    const auto unlisted = context.pieces();
    if (!unlisted) return;
    size_t place = 1;
    while (place < head_.size() && head_[place]->end() == end_) ++place;
    const double least = context.piece_worth(first->text()) - kPieceFar;
    size_t listed = 0;
    for (const auto& sentence : unlisted->sentences) {
      if (listed >= most) break;
      const string& text = sentence->text();
      if (sentence->components().size() < 2 || !TypedInFull(sentence, end_) || HanCharacters(text).size() < 2 || hidden.count(text) ||
          std::any_of(head_.begin(), head_.end(), [&](const auto& c) { return c->text() == text; })) continue;
      if (context.piece_worth(text) < least) continue;
      unlisted->describe(sentence);
      head_.insert(head_.begin() + place++, sentence);
      seen_.insert(text);
      context.pieces_listed->insert(text);
      ++listed;
    }
  }
  static size_t SeenPlace() {
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons only: CYIME_SEEN_PLACE=1 puts it second.
    static const size_t place = [] { const char* v = std::getenv("CYIME_SEEN_PLACE"); return v ? std::atoi(v) : 2; }();
    return place;
#else
    return 2;
#endif
  }
  // A word in the user's own dictionary: picked before (user_phrase, or a table word with commits).
  // CyIME (menu_likelihood.h, 2026-12-20, 待办 A138, t9/menu_by_likelihood): behind the first candidate, the candidates
  // that read all the keys stand in the order of how likely each is: the dictionary words the keys spell as typed
  // and the words picked before (their own order kept), the other sentences the keys spell, and the candidates read
  // through a corrected key, merged by ln P(text) less kSlip for each corrected syllable. A corrected candidate
  // more than kMenuMargin less likely than the first candidate follows everything read ahead (unlikely_).
  // The first candidate is not touched, nor is anything that reads part of the keys, is not Chinese, or was added
  // after a pause. Called before the pause readings are placed, so they find the same menu with and without a pause.
  void OrderByLikelihood(const PhraseContext& context) {
    const auto whole = [&](const an<Candidate>& c) -> an<Phrase> {
      if (c->type() == "cyime_omission" || c->type() == "cyime_spelling_edit") return nullptr;
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
      return p && p->end() == end_ && !HanCharacters(p->text()).empty() ? p : nullptr;
    };
    if (head_.size() < 2) return;
    const auto lead = whole(head_.front());
    if (!lead) return;
    // Bounds the texts scored for one key.
    constexpr size_t kRead = 32;
    std::vector<size_t> slots;
    std::vector<cyime::MenuAlternative> items;
    bool any = false;
    for (size_t i = 1; i < head_.size() && slots.size() < kRead; ++i) {
      const auto p = whole(head_[i]);
      if (!p) continue;
      const auto kind = Learned(head_[i]) ? cyime::MenuKind::kTypedWord
                        : Corrected(p) ? cyime::MenuKind::kCorrected
                        : As<Sentence>(p) ? cyime::MenuKind::kTypedSentence : cyime::MenuKind::kTypedWord;
      any = any || kind != cyime::MenuKind::kTypedWord;
      slots.push_back(i);
      items.push_back({kind, 0.0});
    }
    // Dictionary words spelt as typed alone: their order is the dictionaries' and the user's, nothing to merge.
    if (!any) return;
    const auto likelihood = [&](const an<Phrase>& p) {
      const auto& marks = p->correction_marks();
      return context.likelihood(p->text()) -
             cyime::kSlip * static_cast<double>(std::count(marks.begin(), marks.end(), '='));
    };
    for (size_t i = 0; i < slots.size(); ++i) items[i].likelihood = likelihood(whole(head_[slots[i]]));
    size_t kept = 0;
    const auto order = cyime::MergeByLikelihood(items, likelihood(lead), Corrected(lead), cyime::kMenuMargin, &kept);
    CandidateList merged;
    for (size_t index : order) merged.push_back(head_[slots[index]]);
    for (size_t i = 0; i < kept; ++i) head_[slots[i]] = merged[i];
    for (size_t i = slots.size(); i-- > kept;) head_.erase(head_.begin() + slots[i]);
    unlikely_.assign(merged.begin() + kept, merged.end());
    head_.insert(head_.end(), unlikely_.begin(), unlikely_.end());
  }
  // Direct dictionary hits bypass sentence rescoring. Only compare the same fully typed reading
  // in the existing menu, moving the native candidate so selection and learning follow it.
  void PreferHomophone(const PhraseContext& context) {
    const size_t winner = ModelLead(context, false, nullptr);
    if (winner) std::rotate(head_.begin(), head_.begin() + winner, head_.begin() + winner + 1);
  }
  // Whether numbers in general go before the text: the model has it joined to most of these.
  static bool Counted(const T9NgramModel& model, const string& text) {
    int joined = 0;
    for (const char* numeral : {"三", "四", "五", "六", "八"})
      if (model.Id(numeral + text) != T9NgramModel::kUnseen) ++joined;
    return joined >= 3;
  }
  // The word the model puts first after the text before (0: the first stays) and, in `gain`, how much more likely
  // than the first it finds it (ln). `learned_too`: words the user picked before are weighed like the others
  // (PreferInContext); without it they are left alone, a learned word that leads stays and none is moved up.
  size_t ModelLead(const PhraseContext& context, bool learned_too, double* gain) const {
    if (!context.model) return 0;
    const auto& model = *context.model;
    const auto& left = context.left;
    if (left.size() < 2 || left.front() != '\x1e') return 0;
    const bool number = cyime::EndsInNumber(context.read);
    const string read(context.read, 0, context.read.size() - (number ? 1 : 0));
    const auto word = [&](const an<Candidate>& c) -> an<Phrase> {
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
      if (!p || As<Sentence>(p) || p->start() != context.start || p->end() != end_) return nullptr;
      if (learned_too ? p->type() != "phrase" && p->type() != "user_phrase" : p->type() != "phrase" || Learned(c))
        return nullptr;
      return p;
    };
    const auto first = word(head_.front());
    if (!first || !first->spelt_in_full()) return 0;

    auto run = read.end();
    for (size_t n = 0; n < 16 && run != read.begin() + 1; ++n) {
      auto at = run;
      const auto ch = cyime::SafePrior(at, read.begin());
      if (!((ch >= 0x3400 && ch <= 0x4dbf) || (ch >= 0x4e00 && ch <= 0x9fff) || ch == 0x3007)) break;
      run = at;
    }
    if (run == read.end()) return 0;
    vector<int32_t> parts;
    model.Decompose(string(run, read.end()), &parts);
    constexpr auto unseen = T9NgramModel::kUnseen;
    const auto prev = parts.back();
    const auto prev2 = parts.size() > 1 ? parts[parts.size() - 2] : run == read.begin() + 1 ? unseen : model.Bos();
    const auto here = [&](int32_t id) {
      const double p = model.LogProb3(prev2, prev, id);
      return number ? cyime::AfterNumber(p, model.Start(id, true)) : p;
    };
    const auto top = model.Id(first->text());
    if (prev == unseen || top == unseen) return 0;

    // Backoff alone gives every homophone the same lift, preserving the dictionary order.
    double split_best = here(top);
    const double top_lift = split_best - model.LogProb(unseen, top);
    double best = 0;
    size_t winner = 0;
    // Recover the last complete model token (解 + 封, 不太 + 行). Never peel 解 off 了解.
    auto last = read.end();
    do {
      cyime::SafePrior(last, run);
    } while (last != run && model.Id(&*last, read.end() - last) != prev);
    const string tail(last, read.end());
    double joined_best = -std::numeric_limits<double>::infinity();
    double joined_top = joined_best;
    size_t joined_winner = 0;
    for (size_t i = 0; i < std::min<size_t>(16, head_.size()); ++i) {
      const auto p = word(head_[i]);
      if (!p || !p->is_exact_match() || p->code() != first->code() ||
          HanCharacters(p->text()).size() != first->code().size()) break;
      // Behind a number only what is counted: 十块, 两遍, not 十足 (for 10 组), 五官 (5 关), 四川 (4 串) or 一般 (1 班).
      const auto compound = number && !Counted(model, p->text()) ? unseen : model.Id(tail + p->text());
      if (compound != unseen) {
        const double score = model.Start(compound, false);
        if (!i) joined_top = score;
        if (score > joined_best) { joined_best = score; joined_winner = i; }
      }
      if (i == 0) continue;
      const auto id = model.Id(p->text());
      if (id == unseen) continue;
      const double split = here(id);
      split_best = std::max(split_best, split);
      const double lift = split - model.LogProb(unseen, id);
      if (lift <= top_lift + 1e-6) continue;
      const double more = p->weight() - first->weight() + context.weight * (lift - top_lift);
      if (more > best) { best = more; winner = i; }
    }
    // Compare against the strongest split (硫 + 磺), not just the first dictionary entry.
    // Require 20:1 to promote a compound, but keep a leading compound that already beats the split.
    const double separate = model.Start(prev, false) + split_best;
    if (joined_best > separate + std::log(20.0)) {
      winner = joined_winner;
      best = joined_best - separate;
    } else if (joined_top >= separate) {
      return 0;
    }
    if (gain) *gain = best;
    return winner;
  }
  // CyIME (learned_context.h, 2026-12-20, t9/learned_context): PreferHomophone for a user with a history. A word that
  // reads the whole input comes straight from the dictionaries and is never weighed by the sentence maker, where
  // what the user typed after the same characters is counted; and people commit a phrase at a time (没有, then
  // yiyi), so this is most of what is typed. Two things change:
  // 1. Words picked before are weighed by the model like the others. PreferHomophone left them alone, so one pick of
  //    a word switched the text before off for its reading: the word could no longer be moved up where the text
  //    calls for it, and once it led, the other reading could not be either. Cloud replay, 62 homophone pairs typed
  //    after their sentences' text, one of each pair picked once: of 240 places where the other word is right and
  //    led before, 37 no longer led.
  // 2. What the user typed after the same characters is counted (LearnedContext::Leads): each whole-input word
  //    offered has a share by the menu alone (the model's lead as far as it finds it more likely, the others no
  //    more likely than the first), and the user's choices here are added to it.
  // Only the word that leads moves, to the front. Nothing learned: PreferHomophone exactly.
  void PreferInContext(const PhraseContext& context) {
    const auto whole_word = [&](const an<Candidate>& c) -> an<Phrase> {
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
      if (!p || (p->type() != "phrase" && p->type() != "user_phrase") || As<Sentence>(p) || !p->language() ||
          p->start() != context.start || p->end() != end_ || !p->is_exact_match() || !p->spelt_in_full())
        return nullptr;
      return p;
    };
    double gain = 0;
    size_t winner = ModelLead(context, true, &gain);
    const auto first = whole_word(head_.front());
    const cyime::LearnedContext* learned =
        first ? UserDictionary::LearnedContextOf(first->language()->name()) : nullptr;
    if (learned && !learned->empty()) {
      const auto& left = context.left;
      const bool known = !left.empty() && left.front() == '\x1e';
      const auto where = learned->At(known ? left.substr(1) : string(1, cyime::kUnknownBefore));
      if (where) {
        vector<size_t> at;
        vector<string> words;
        vector<double> shares;
        double sum = 0;
        for (size_t i = 0; i < std::min<size_t>(16, head_.size()); ++i) {
          const auto p = i ? whole_word(head_[i]) : first;
          if (!p) continue;
          at.push_back(i);
          words.push_back(p->text());
          shares.push_back(std::exp(i == 0 ? 0.0 : i == winner ? gain : std::min(0.0, p->weight() - first->weight())));
          sum += shares.back();
        }
        for (auto& share : shares) share /= sum;
        winner = at[cyime::LearnedContext::Leads(where, words, shares)];
      }
    }
    if (winner) std::rotate(head_.begin(), head_.begin() + winner, head_.begin() + winner + 1);
  }
  // Nine keys (2026-12-22, 「按权重去比，自己分析哪个更常见」): 9426 is xian, xiao and also xi an. The dictionary counts a
  // character wherever it stands, inside words too (险 and 占 are hardly said alone), a word as a whole, so 西安 came 25th.
  // A word typed in full takes the place its own use gives it among the characters. The first candidate stays, so do the
  // characters among themselves and the words among themselves, and nothing passes what the user has picked before.
  void WordsAmongCharacters(const AloneRow& alone) {
    struct Item { an<Candidate> candidate; an<Phrase> phrase; size_t characters; bool full; };
    std::vector<size_t> slots;
    std::vector<Item> items;
    for (size_t i = 0; i < head_.size(); ++i) {
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(head_[i]));
      if (!p || p->start() != 0 || p->end() != end_) continue;
      const size_t characters = HanCharacters(p->text()).size();
      if (!characters) continue;
      slots.push_back(i);
      items.push_back({head_[i], p, characters, SpellingCoverage(p) >= 1.0});
    }
    const auto common = [&](const Item& item) {
      const auto found = alone.find(item.phrase->text());
      return found == alone.end() ? item.phrase->weight() : found->second;
    };
    // Behind a corrected or fuzzy first candidate a rule below puts the first one spelt as typed in front: that stays
    // the one it was.
    size_t first = 1;
    const auto as_typed = [](const Item& item) {
      return item.full && !Corrected(item.phrase) && !item.phrase->fuzzy_spelling() && !As<Sentence>(item.phrase);
    };
    if (!items.empty() && (Corrected(items[0].phrase) || items[0].phrase->fuzzy_spelling()))
      first = std::find_if(items.begin() + 1, items.end(), as_typed) - items.begin() + 1;
    for (size_t i = first + 1; i < items.size(); ++i) {
      const auto& word = items[i];
      // One picked before too: left where the user dictionary puts it, 西安 fell from 7th to 24th once it was picked.
      if (word.characters < 2 || !word.full || As<Sentence>(word.phrase) || Corrected(word.phrase) ||
          !alone.count(word.phrase->text())) continue;
      const double weight = common(word);
      // It goes after as many characters as are more common than it is, and never past another word typed in full.
      size_t floor = first, more = 0;
      for (size_t k = 0; k < i; ++k) {
        const auto& before = items[k];
        const bool kept = Learned(before.candidate) || As<Sentence>(before.phrase);
        if (kept || (before.characters > 1 && before.full)) floor = k + 1;
        if (before.characters == 1 && (kept || common(before) >= weight)) ++more;
      }
      // Words typed in part (下面 for 9426 as xia m) stand among the characters and are passed only together with one.
      size_t characters = 0;
      for (size_t to = 0; to < i; ++to) {
        if (items[to].characters != 1) continue;
        if (to >= floor && characters >= more) {
          std::rotate(items.begin() + to, items.begin() + i, items.begin() + i + 1);
          break;
        }
        ++characters;
      }
    }
    for (size_t i = 0; i < slots.size(); ++i) head_[slots[i]] = items[i].candidate;
  }
  // Merged keys (nine keys, 14 keys): the words that read part of the input, by their own weight and how well the keys
  // they leave behind read (rest_of_keys.h), not longest first. They are what is picked from when the sentence is not the
  // one meant, and its first word stood behind dozens of longer ones that leave nonsense behind. Whatever reads all the
  // keys keeps its place, and so do sentences, English and corrected words.
  void OrderPieces(const std::vector<double>& rest, size_t start) {
    if (head_.empty() || head_.front()->end() != end_ || rest.size() != end_ - start + 1) return;
    constexpr size_t kRead = 160;  // 要 came 74th, 于 88th. Fewer than the pins look through (candidate_pins.cc, kScan).
    while (head_.size() < kRead && !source_->exhausted()) {
      auto cand = Prepare(source_->Peek());
      source_->Next();
      if (cand) head_.push_back(cand);
    }
    struct Piece { an<Candidate> candidate; double score; };
    std::vector<size_t> slots;
    std::vector<Piece> pieces;
    for (size_t i = 0; i < head_.size(); ++i) {
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(head_[i]));
      if (!p || As<Sentence>(p) || p->start() != start || p->end() >= end_ || p->end() <= start || p->type() == "completion" ||
          Corrected(p) || HanCharacters(p->text()).empty() || HasLatin(p->text())) continue;
      slots.push_back(i);
      pieces.push_back({head_[i], cyime::PieceScore(p->weight(), HanCharacters(p->text()).size(), rest[p->end() - start])});
    }
    std::stable_sort(pieces.begin(), pieces.end(), [](const Piece& a, const Piece& b) { return a.score > b.score; });
    for (size_t i = 0; i < slots.size(); ++i) head_[slots[i]] = pieces[i].candidate;
    KeepFixedOrder();
  }
  // Pairs the user ranks for himself, whatever was learned (2026-10-31): the plain 那个 comes
  // before the question 哪个 on the same span, even after picking 哪个 more often. Only the
  // first word moves, to just before the second; nothing else changes place.
  void KeepFixedOrder() {
    static const std::pair<const char*, const char*> kPairs[] = {{"那个", "哪个"}};
    for (const auto& pair : kPairs) {
      const auto find = [&](const char* text) {
        return std::find_if(head_.begin(), head_.end(), [&](const auto& c) { return c->text() == text; });
      };
      const auto first = find(pair.first), second = find(pair.second);
      if (first == head_.end() || second == head_.end() || first < second) continue;
      if ((*first)->start() != (*second)->start() || (*first)->end() != (*second)->end()) continue;
      std::rotate(second, first, first + 1);
    }
  }
  // Double pinyin's mixed-word tables: since 2026-12-04 compiled dictionaries with a user dictionary
  // (cyime_cn_en_flypy, cyime_cn_en_<scheme>), so a pick is remembered; before, read-only en_dicts/cn_en_<scheme>.
  // 26 keys' own table is cyime_cn_en (no underscore after it).
  static bool DoublePinyinMixedTable(const string& name) {
    return name.rfind("en_dicts/cn_en_", 0) == 0 || name.rfind("cyime_cn_en_", 0) == 0;
  }
  // A word of double pinyin's mixed-word tables (DoublePinyinMixedTable) with letters and Chinese, spelt by the
  // whole input. full_pinyin: 26 keys' own table (cyime_cn_en) counts too.
  static bool MixedWord(const an<Candidate>& c, size_t end, bool full_pinyin = false) {
    if (!c || c->start() != 0 || c->end() != end || (c->type() != "table" && c->type() != "user_table")) return false;
    const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
    if (!p || !p->language() || (!DoublePinyinMixedTable(p->language()->name()) &&
                                 !(full_pinyin && p->language()->name() == "cyime_cn_en"))) return false;
    bool latin = false, other = false;
    for (unsigned char ch : p->text()) {
      if (std::isalpha(ch)) latin = true;
      else if (ch >= 0x80) other = true;
    }
    return latin && other;
  }
  // mixed_word_rank.h: each mixed word the whole input spells goes behind the Chinese words after it that the same keys
  // reach only through an initial and that are worth more. Words spelt in full keep their order with it.
  void MixedWordsByWorth(double code_prior) {
    // A Chinese word of the whole input read partly through initials, as typed.
    auto guess = [&](const an<Candidate>& c) -> an<Phrase> {
      if (!c || c->start() != 0 || c->end() != end_) return nullptr;
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
      return p && !As<Sentence>(p) && p->type() != "completion" && !HanCharacters(p->text()).empty() &&
             SpellingCoverage(p) < 1.0 && !Corrected(p) ? p : nullptr;
    };
    std::vector<an<Candidate>> words;
    for (const auto& c : head_) if (MixedWord(c, end_, true)) words.push_back(c);
    if (words.empty()) return;
    // What the picks of the Chinese words added is taken out of the sum: each was worth 1 / code_prior of what the
    // letters read before any pick (learned_evidence.h, 6.), and so is a pick of the mixed word.
    double sum = 0, picks = 0;
    for (const auto& c : head_) {
      const auto p = guess(c);
      if (!p) continue;
      sum += std::exp(p->weight());
      if (p->entry().commit_count > 0) picks += p->entry().choices;
    }
    if (code_prior > 0) sum /= 1 + picks / code_prior;
    // The last one first, so that those which give way to the same words keep their own order.
    for (auto word = words.rbegin(); word != words.rend(); ++word) {
      const auto p = As<Phrase>(Candidate::GetGenuineCandidate(*word));
      const double* weight = EnglishWeight(p->text());
      const double worth = cyime::MixedWordWorth(weight ? *weight : p->weight(),
                                                 p->entry().commit_count > 0 ? p->entry().choices : 0.0, sum, code_prior);
      const auto from = std::find(head_.begin(), head_.end(), *word);
      auto last = from;
      int unpicked = 0;
      for (auto it = from + 1; it != head_.end(); ++it) {
        const auto rival = guess(*it);
        if (!rival || rival->weight() <= worth) continue;
        if (!Learned(*it) && ++unpicked > cyime::kMixedWordBehind) break;
        last = it;
      }
      if (last != from) std::rotate(from, from + 1, last + 1);
    }
  }
  // An English or mixed word that is not common in Chinese text (cyime_english_weights.txt), listed by a Chinese layout:
  // with 中英混输 off it is not offered (2026-12-04, 他：「中英混输就应该控制那些不常用的词 就不能打出来」; 群友：关了中英混输
  // 还联想英文). Common ones (ok, bug, B站) stay. Words the user picked before, custom phrases, imported word lists and
  // words the file does not measure are kept; so are the English words layout's own words (no Chinese table).
  static bool UncommonEnglish(const an<Candidate>& c) {
    const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
    if (!p || As<Sentence>(p) || !p->language() || p->type() == "user_phrase" || p->entry().commit_count > 0) return false;
    const auto& name = p->language()->name();
    if (name.find("custom_phrase") != std::string::npos || name.rfind("user_cyime_cells", 0) == 0) return false;
    const auto& text = p->text();
    if (std::none_of(text.begin(), text.end(), [](unsigned char ch) { return std::isalpha(ch); })) return false;
    // English of Chinese layouts: 26 keys' melt_eng, nine and 14 keys' tables, the mixed-word tables; elsewhere only
    // words with Chinese characters in them (mixed words of the pinyin dictionary, B站 in cyime_mixed).
    const bool english_table = name == "melt_eng" || name == "cyime_t9_english" || name == "cyime_k14_english" ||
                               name == "cyime_cn_en" || DoublePinyinMixedTable(name);
    if (!english_table && HanCharacters(text).empty()) return false;
    const double* weight = EnglishWeight(text);
    return weight && *weight < english_common;
  }
  // 26 keys: the word was typed to its last letter with a capital among them (Nintendo, PayPal, mRNA, LaTeX). Pinyin has no
  // capitals, so an English word is meant, however rare it is in Chinese text; without it N哦闹腾都 came first and the word
  // was nowhere (2026-12-26, #1298). On merged keys a capital is a key, not a letter: their words are in other tables.
  bool TypedWithCapitals(const an<Candidate>& c) const {
    if (!capitals_ || c->start() != 0 || c->end() != end_) return false;
    const auto p = As<Phrase>(Candidate::GetGenuineCandidate(c));
    return p && p->language() && p->language()->name() == "melt_eng" &&
           (p->text() == input_ || SameWordOtherCase(p, input_, end_));
  }
  static bool HasLatin(const std::string& text) {
    return std::any_of(text.begin(), text.end(), [](unsigned char ch) { return ch < 0x80 && std::isalpha(ch); });
  }
  an<Candidate> Prepare(an<Candidate> cand) {
    if (!cand || hidden.count(cand->text())) return nullptr;
    if (common_english_only_ && UncommonEnglish(cand) && !TypedWithCapitals(cand)) return nullptr;
    if (reading_chosen_ && HasLatin(cand->text())) return nullptr;
    // Two letters or fewer in full pinyin: only a one-key slip on a whole syllable is corrected (wp → 我, ni typed
    // nu). A correction that reads the letters as a longer syllable invents one (2026-11-11: ok gave 空 kong second,
    // and an emoji for it third, only with 邻键纠错 on). Longer input keeps every correction.
    if (drop_corrections_ && !reading_chosen_) {
      if (const auto p = As<Phrase>(Candidate::GetGenuineCandidate(cand))) {
        const auto marks = p->correction_marks();
        if (marks.find('=') != std::string::npos && !OneKeySubstitution(marks)) return nullptr;
      }
    }
    // Merged keys (14 keys, translator/cyime_merged_key_neighbors): a key covers two letters, so nearly every word is
    // one neighbouring key away from what was typed, and corrected words filled the menu (yijinghao: 于静瑶, 偷井盖
    // before 已经; taidake: 还打嗝, 要发歌). Only the first [kMergedWholeCorrections] corrected readings of all the keys
    // stay (太大了 for 太大可, the word or the sentence the word model chose); corrected words for part of the keys are
    // dropped. 2026-12-14 (tablet gi7, ZGUBGGUO: o pressed as the ui key): with one, 在英国 (Z read as zai, plus a slip)
    // came first and took the place, and 中国 was nowhere, not even in the expanded candidates. Three, measured on the
    // 4,812 one-slip sentences of tune-1127 with the measured keys (together with the corrected sentence kept behind
    // the typed choice, t9_sentence_rescore.cc): target in the first 5 62.7% -> 65.8%; typed right first 74.5%
    // unchanged, first 5 77.8% -> 77.7% (5 of 6,457 moved from 5th to 6th or 7th); cloud per key median +0.1 ms.
    if (merged_corrections_ && !reading_chosen_) {
      if (const auto p = As<Phrase>(Candidate::GetGenuineCandidate(cand))) {
        const auto& marks = p->correction_marks();
        if (marks.find('=') != std::string::npos) {
          // One slip corrects one syllable. A reading through more corrected syllables (GABGZGUBQUE: 当众侮辱 for
          // 刚准确) is listed only where the word model put it first (t9/slip_correction_margin, paid per syllable).
          const bool one_slip = std::count(marks.begin(), marks.end(), '=') == 1;
          // Or right behind such a one: where the keys rested and another reading went first (t9/touch_joint_weight), the
          // one that led while typing must not vanish under the eyes, nor be lost to a space already on its way.
          const bool led_before = head_.size() == 1 && As<Sentence>(p) &&
                                  As<Sentence>(Candidate::GetGenuineCandidate(head_.front())) &&
                                  As<Phrase>(Candidate::GetGenuineCandidate(head_.front()))->correction_marks().find('=') != std::string::npos;
          const bool single_char_whole = cand->start() == 0 && cand->end() == end_ && one_slip &&
                                         !As<Sentence>(p) && p->code().size() == 1 &&
                                         HanCharacters(p->text()).size() == 1;
          if (cand->end() != end_ || (!one_slip && !head_.empty() && !led_before))
            return nullptr;
          if (merged_corrected_whole_ >= kMergedWholeCorrections) {
            if (single_char_whole && admitted_corrected_syllables_.count(p->code().front())) {
              if (!in_tail_) {
                if (!hidden.count(cand->text()) && !seen_.count(cand->text()) &&
                    deferred_seen_.insert(cand->text()).second) {
                  deferred_corrected_chars_.push_back(cand);
                }
                return nullptr;
              }
              // Past head_ (expanded / single-char menu): keep all remaining homophones of admitted syllables.
            } else {
              return nullptr;
            }
          } else {
            ++merged_corrected_whole_;
            if (single_char_whole) admitted_corrected_syllables_.insert(p->code().front());
          }
        }
      }
    }
    // Keep the engine's complete predictive word and identity. Trimming to the
    // matched prefix discarded precisely the completion the user could select.
    if (hidden.count(cand->text()) || !seen_.insert(cand->text()).second) return nullptr;
    return cand;
  }
  void Advance() {
    if (position_ < head_.size()) { current_ = head_[position_++]; return; }
    in_tail_ = true;
    while (deferred_position_ < deferred_corrected_chars_.size()) {
      auto cand = deferred_corrected_chars_[deferred_position_++];
      if (!cand || hidden.count(cand->text()) || !seen_.insert(cand->text()).second) continue;
      current_ = cand;
      return;
    }
    while (tail_position_ < tail_.size()) {
      current_ = Prepare(tail_[tail_position_++]);
      if (current_) return;
    }
    while (!source_->exhausted()) {
      current_ = Prepare(source_->Peek()); source_->Next();
      if (current_) return;
    }
    set_exhausted(true);
  }
  an<Translation> source_;
  size_t end_, position_ = 0, tail_position_ = 0, deferred_position_ = 0;
  bool drop_corrections_ = false;
  bool merged_corrections_ = false;
  bool in_tail_ = false;
  // Corrected readings of all the keys listed so far (merged keys); see Prepare.
  static constexpr int kMergedWholeCorrections = 3;
  int merged_corrected_whole_ = 0;
  std::set<SyllableId> admitted_corrected_syllables_;
  std::set<std::string> deferred_seen_;
  CandidateList deferred_corrected_chars_;
  bool common_english_only_ = false;
  bool capitals_ = false;  // the input has one
  std::string input_;
  bool reading_chosen_ = false;
  CandidateList head_;
  CandidateList tail_;  // read ahead past the first 64 for a mixed word (deep_mixed), not yet prepared
  CandidateList unlikely_;  // OrderByLikelihood: put behind everything read ahead
  std::set<std::string> seen_;
  an<Candidate> current_;
};

// Typed with a key that is no letter: ; is ing in 微软双拼, ' parts syllables (a glide puts one before each stroke). The
// indexes of slips (cyime_omission_schema, cyime_edit_schema) are made of letters only.
bool BeyondLetters(const string& input) { return input.find_first_of(";'") != string::npos; }

class CandidatePolicy;
// Each opt-in schema owns its lookup until its filter is destroyed on a schema
// switch or session close. RefineOmission can probe it before rebuilding a menu.
std::map<Context*, CandidatePolicy*> spelling_policies;

class CandidatePolicy : public Filter {
 public:
  explicit CandidatePolicy(const Ticket& ticket) : Filter(ticket), particles_(ticket) {
    ticket.schema->config()->GetBool("cyime_particle_shortcuts/selected_tail", &selected_tail_);
    engine_->schema()->config()->GetString("cyime_omission_schema", &omission_id_);
    // Full pinyin keeps its short-input guard when swapped-key correction is explicitly disabled.
    // Double pinyin and merged keys have no such setting and keep their two-key corrections.
    bool swap_enabled = false;
    full_pinyin_ = ticket.schema->config()->GetBool("translator/cyime_transposition_correction", &swap_enabled) &&
                   (swap_enabled || ticket.schema->config()->IsMap("full_pinyin"));
    // Double pinyin's mixed-word table (cn_en/dictionary: cyime_cn_en_<scheme>, before 12-04 cn_en/user_dict:
    // en_dicts/cn_en_<scheme>); see PolicyTranslation.
    {
      string mixed_dict, mixed_user_dict;
      const auto config = engine_->schema()->config();
      mixed_table_ = (config->GetString("cn_en/dictionary", &mixed_dict) && mixed_dict.rfind("cyime_cn_en_", 0) == 0) ||
                     (config->GetString("cn_en/user_dict", &mixed_user_dict) &&
                      mixed_user_dict.rfind("en_dicts/cn_en_", 0) == 0);
    }
    // Merged keys (14 keys) correct neighbouring keys with a fixed key grid; see PolicyTranslation::Prepare.
    string merged_neighbors;
    merged_corrections_ = engine_->schema()->config()->GetString("translator/cyime_merged_key_neighbors", &merged_neighbors) &&
                          !merged_neighbors.empty();
    // t9/model_sentences_on_pause: the sentences the word model builds (t9/model_sentences) cost as much as a whole
    // key, so the translator makes them only in the refresh after a pause; see RefineOmission.
    {
      int count = 0;
      bool on_pause = false, rescore = false;
      string kv_model;
      const bool has_rescore = engine_->schema()->config()->GetBool("t9/sentence_rescore", &rescore) && rescore;
      const bool has_kv = engine_->schema()->config()->GetString("t9/sentence_model", &kv_model) && !kv_model.empty();
      pause_sentences_ = has_rescore &&
                         ((engine_->schema()->config()->GetInt("t9/model_sentences", &count) && count > 0 &&
                           engine_->schema()->config()->GetBool("t9/model_sentences_on_pause", &on_pause) && on_pause) ||
                          has_kv);
    }
    // Registered for RefineOmission when there is anything to look up after a pause.
    // t9/word_choice_weight: see RefineWordChoice.
    if (engine_->schema()->config()->GetDouble("t9/word_choice_weight", &word_weight_) && word_weight_ > 0 &&
        engine_->schema()->config()->GetString("t9/sentence_model", &word_model_) && !T9UsesKvScorer(word_model_))
      word_model_.clear();
    engine_->schema()->config()->GetDouble("t9/word_choice_margin", &word_margin_);
    engine_->schema()->config()->GetDouble("t9/sentence_weight", &line_weight_);
    engine_->schema()->config()->GetDouble("t9/learned_code_prior", &code_prior_);
    engine_->schema()->config()->GetBool("t9/pieces_by_rest", &pieces_by_rest_);
    cyime::RestOfKeysNotes::Shared().Open(pieces_by_rest_, engine_->schema()->schema_id());
    if (engine_->schema()->config()->GetString("cyime_edit_schema", &edit_id_) || !omission_id_.empty() ||
        pause_sentences_ || !word_model_.empty())
      spelling_policies[engine_->context()] = this;
    engine_->schema()->config()->GetDouble("t9/correction_lead_bias", &correction_lead_bias_);
    string alone;
    if (engine_->schema()->config()->GetString("t9/alone_table", &alone) && !alone.empty())
      alone_ = LoadAlone(Service::instance().deployer().shared_data_dir / (alone + ".txt"));
    engine_->schema()->config()->GetDouble("translator/cyime_fuzzy_lead_margin", &fuzzy_lead_margin_);
    engine_->schema()->config()->GetBool("translator/cyime_user_fuzzy", &user_fuzzy_);
    // cyime_pause_correction (double pinyin, two keys a syllable): the pause prism (cyime_omission_schema) reads one
    // key left out, pressed twice or swapped with its neighbour. margin is the word-model gate (ln units): such a
    // reading is offered only when its text is that much more likely than the first candidate's. max_keys is the
    // longest input looked up (the lookup grows with length). The keyboard's 漏键, 多键, 顺序 switches reach it as
    // session options, see PauseKinds.
    pause_gate_ = engine_->schema()->config()->GetDouble("cyime_pause_correction/margin", &pause_margin_);
    engine_->schema()->config()->GetBool("t9/joint_decoder", &nine_keys_);
    // t9/digits_spell (注音): the keys are all of the 大千 layout, digits among them; none of them is a nine-key input.
    engine_->schema()->config()->GetBool("t9/digits_spell", &digits_spell_);
    engine_->schema()->config()->GetInt("cyime_pause_correction/max_keys", &pause_max_keys_);
    // letters (14 keys): one key a letter, so the slip kind is read from the letters of the reading's syllables.
    engine_->schema()->config()->GetBool("cyime_pause_correction/letters", &pause_letters_);
    // swap_margin (14 keys): the gate for a key pressed twice or two keys swapped; margin when not set.
    if (!engine_->schema()->config()->GetDouble("cyime_pause_correction/swap_margin", &pause_swap_margin_))
      pause_swap_margin_ = pause_margin_;
    // word_margin (14 keys): how much higher the dictionary weight (ln units) of a reading with a key left out must be
    // than that of a first candidate which is one word spelt as typed.
    if (!engine_->schema()->config()->GetDouble("cyime_pause_correction/word_margin", &pause_word_margin_))
      pause_word_margin_ = pause_margin_;
    if (pause_letters_) engine_->schema()->config()->GetBool("t9/ngram_sentence_start", &pause_sentence_start_);
    // t9/digit_edit_margin (nine keys): a reading with one digit edited is offered after a pause only when the
    // word model finds its text more likely than the first candidate's by this margin (ln units). Digits are
    // ambiguous enough that an edited reading exists for most correctly typed input (16% of everyday clauses got
    // one in third place, like 你老板我的小姨了吗 for 你看到我的消息了吗); a slip leaves a first candidate the model
    // finds unlikely. Without the option or the model file every edited reading is offered.
    string model;
    // The full-pinyin scheme remains full pinyin with swapped-key correction switched off.
    if (engine_->schema()->config()->IsMap("full_pinyin"))
      engine_->schema()->config()->GetDouble("t9/context_weight", &phrase_context_weight_);
    engine_->schema()->config()->GetBool("t9/learned_context", &learned_context_);
    engine_->schema()->config()->GetBool("t9/menu_by_likelihood", &menu_by_likelihood_);
    // The pause prism's completions (TailCompletion) are weighed by the model too.
    if ((engine_->schema()->config()->GetDouble("t9/digit_edit_margin", &edit_margin_) || pause_gate_ ||
         !omission_id_.empty() || phrase_context_weight_ > 0 || menu_by_likelihood_ || !word_model_.empty()) &&
        engine_->schema()->config()->GetString("t9/ngram_model", &model) && !model.empty()) {
      const ResourceType type{"t9_ngram", "", ".lm"};
      the<ResourceResolver> resolver(Service::instance().CreateResourceResolver(type));
      edit_model_ = T9NgramModel::Open(resolver->ResolvePath(model).string());
      if (!edit_model_) edit_model_ = T9NgramModel::Open(resolver->ResolvePath(model + "_builtin").string());
    }
  }
  ~CandidatePolicy() override {
    const auto it = spelling_policies.find(engine_->context());
    if (it != spelling_policies.end() && it->second == this) spelling_policies.erase(it);
    if (!chosen_.text.empty()) T9ListSentence({}, {}, {});
    T9ForgetUnlisted();
    cyime::RestOfKeysNotes::Shared().Close(pieces_by_rest_);
  }
  EditLookup* Edits() {
    string dictionary;
    if (!edits_ && !edit_id_.empty() &&
        engine_->schema()->config()->GetString("translator/dictionary", &dictionary))
      edits_.reset(new EditLookup(edit_id_, dictionary));
    return edits_.get();
  }
  bool HasOmission() const { return !omission_id_.empty(); }
  // The one-key slips a double pinyin scheme's pause readings may assume (off when the option is set); -1 for other
  // schemes, where every reading of the pause prism is offered.
  int PauseKinds() const {
    if (!pause_gate_) return -1;
    const auto* context = engine_->context();
    const int kinds = (context->get_option("_cyime_pause_omission_off") ? 0 : kEditOmission) |
                      (context->get_option("_cyime_pause_extra_off") ? 0 : kEditExtra) |
                      (context->get_option("_cyime_pause_swap_off") ? 0 : kEditSwap);
    return kinds;
  }
  // The look-ups of slips grow with the input and cannot be stopped once begun; the sentences of longer input are weighed
  // all the same (RefineOmission), which stops for a key.
  static constexpr size_t kMostLookedUpKeys = 80;
  bool OmissionLookup(size_t keys) const {
    return keys <= kMostLookedUpKeys && HasOmission() && (!pause_gate_ || (PauseKinds() != 0 &&
        (pause_max_keys_ <= 0 || keys <= static_cast<size_t>(pause_max_keys_))));
  }
  // Letters: whether a pause has anything to look up for input of this many keys.
  bool PauseLookup(size_t keys) const { return keys <= kMostLookedUpKeys && (!edit_id_.empty() || OmissionLookup(keys)); }
  // Letters: the word model's sentences are made after a pause (t9/model_sentences_on_pause).
  bool PauseSentences() const { return pause_sentences_; }
  bool EditLikely(const string& edited, const string& first) const { return Likely(edited, first, edit_margin_); }
  // sentence_start: the first word is scored as the start of a sentence (nine keys, double pinyin). 14 keys scores
  // it without (t9/ngram_sentence_start: false, its input rarely starts a sentence): from the start of a sentence
  // 试过 was more likely than 时候 for AGUGUO, as a word on its own 时候 is 5 times as common.
  bool Likely(const string& edited, const string& first, double margin, bool sentence_start = true) const {
    if (!edit_model_) return true;
    auto score = [&](const string& text) {
      std::vector<int32_t> parts;
      edit_model_->Decompose(text, &parts);
      return edit_model_->Chain(T9NgramModel::kUnseen, T9NgramModel::kUnseen, true, sentence_start, parts, nullptr,
                                nullptr);
    };
    return score(edited) >= score(first) + margin;
  }
  an<Translation> Apply(an<Translation> source, CandidateList*) override {
    const auto& input = engine_->context()->input();
    // Typed again from the start (after another word was picked, say): chosen anew, with what was learned since.
    if (!chosen_.text.empty() && chosen_.input != input) SetChosen({});
    if (seen_.first && seen_.input != input) seen_ = Seen();
    const bool numeric = !digits_spell_ && !input.empty() && input.find_first_not_of("23456789' ") == std::string::npos;
    const bool explicit_aux = !engine_->context()->get_property("cyime_aux").empty();
    const bool auto_aux = !engine_->context()->get_property("cyime_aux_auto").empty();
    const auto& parts = engine_->context()->composition();
    // The look-ups of slips read the whole input, not what is left of it after a pick, and nothing but letters.
    // Nor for a key that came meanwhile: they take about 100 ms on a computer with 14 keys (2026-12-25), and stop for nothing
    // once begun.
    const bool idle = omission_context == engine_->context() && parts.size() == 1 && !BeyondLetters(input) && !digits_spell_ &&
                      !rime::T9KeyWaitsForRefinement();
    auto* edits = !explicit_aux && idle && !numeric && input.size() <= kMostLookedUpKeys && !engine_->context()->get_property("cyime_neighbors").empty() ?
        Edits() : nullptr;
    const auto& comp = engine_->context()->composition();
    const bool at_end = !comp.empty() && comp.back().HasTag("abc") && comp.back().end == input.size() &&
        engine_->context()->caret_pos() == input.size();
    const bool whole = at_end && comp.size() == 1 && comp.back().start == 0;
    const bool tail = selected_tail_ && at_end && comp.size() >= 2 && comp.back().start + 1 == input.size() &&
        comp[comp.size() - 2].status >= Segment::kSelected && comp[comp.size() - 2].end == comp.back().start;
    const bool short_letters = full_pinyin_ && !input.empty() && input.size() <= 2 &&
        input.find_first_not_of("abcdefghijklmnopqrstuvwxyz") == std::string::npos;
    const int pause_kinds = PauseKinds();
    std::function<bool(const an<Candidate>&, const an<Candidate>&, bool, int, bool)> pause_likely;
    // Without the model file nothing is offered: ungated, 22 of 670 correctly typed inputs gained a made-up sentence.
    if (pause_gate_)
      // 14 keys (letters): when the first candidate covers only part of the input there is no reading of all the keys
      // as typed (a merged key has two letters, so such input is nearly always a slip); the corrected reading then
      // only has to be at least as likely as that first word, not e^margin times.
      // A key pressed twice or two keys swapped (14 keys) against a first candidate spelt as typed: swap_margin
      // (scheme default 3.0: 时候 is only 1.6 above 试过 for AGUGUO; at 1.5, 18 more of 2000 common words typed
      // right gained a third candidate, 2026-11-20).
      // A key left out against a first candidate that is one dictionary word spelt as typed: besides the model, the
      // reading's dictionary weight must be word_margin above that word's. Two common words often differ by one key
      // (几天 and 今天, 下载 and 现在: 40 of 2000 common words typed right gained one on the model alone), and the
      // model does not know words added to the dictionary (语言键 5000 against 医院见 135, 倚天剑 67), while a slip
      // usually leaves a rare word first (新栽 8 against 现在 2821291 for xin zai). A word the user typed before
      // (user dictionary, its own weights) is kept.
      pause_likely = [this](const an<Candidate>& edited_candidate, const an<Candidate>& first_candidate,
                            bool whole_first, int kind, bool spelt_word) {
        if (!edit_model_) return false;
        const auto& edited = edited_candidate->text();
        const auto& first = first_candidate->text();
        if (!pause_letters_) return Likely(edited, first, pause_margin_);
        const bool start = pause_sentence_start_;
        if (!whole_first) return Likely(edited, first, 0.0, start);
        if (spelt_word) {
          const auto a = As<Phrase>(Candidate::GetGenuineCandidate(edited_candidate));
          const auto b = As<Phrase>(Candidate::GetGenuineCandidate(first_candidate));
          return a && b && b->type() != "user_phrase" && a->weight() >= b->weight() + pause_word_margin_ &&
                 Likely(edited, first, pause_margin_, start);
        }
        return Likely(edited, first, kind != kEditOmission ? pause_swap_margin_ : pause_margin_, start);
      };
    // 26 keys (full pinyin, no pause gate; 2026-12-21「去除掉一些明显不符合普遍使用逻辑或者频率低的，让正常候选词在首位」):
    // a pause reading that PolicyTranslation weighs (a dropped letter past the typed reading, or two or more syllables
    // changed) is taken when the word model finds its text more likely than the first candidate's after paying ln 100
    // for each syllable read otherwise, the penalty Rime itself gives a corrected syllable: one slip has to be 100 times
    // more likely, two 10000 times. Cloud replay (efce55f59, word model, no CyLM): with one letter h left out of 3643
    // common words, the word in the first three 1453 -> 2056; any one letter left out of 1500 words 842 -> 946; 7276
    // words and 1200 clauses typed right keep every rank, and corrected sentences among the first three of those
    // clauses fall from 635 to 355.
    if (!pause_gate_ && full_pinyin_ && edit_model_)
      pause_likely = [this](const an<Candidate>& edited, const an<Candidate>& first, bool, int, bool) {
        static const double kSlip = std::log(100.0);
        return Likely(edited->text(), first->text(), kSlip * CorrectedSyllables(edited));
      };
    // The pause prism is opened only after a pause, never while typing, never while an explicit cyime_aux filter
    // constrains the composition, and only when the input uses characters indexed by that pause prism
    // (skipping ';' / '\'' and 14-key exact lowercase letters here while still allowing PauseSentences() to run, F2).
    const bool omission_chars_ok = input.find_first_of(";'") == std::string::npos &&
                                   (!pause_letters_ || input.find_first_not_of("QETUOADGJZCBlm") == std::string::npos);
    auto* omission = !explicit_aux && idle && omission_chars_ok && OmissionLookup(input.size()) ? Omission() : nullptr;
    auto* letters = pause_letters_ ? dynamic_cast<Memory*>(omission) : nullptr;
    auto* omission_memory = dynamic_cast<Memory*>(omission);
    // ln units. At 2.0, four of 5638 correctly typed 14-key words gave way to a completion (能挖 to 能玩, 会被删 to
    // 会悲伤). 2026-11-30: with the word model on devices (v9) 广告 is only 5.69 above 逛哈 (14 keys, GUABGGA), so at
    // 6.0 it stayed third; on 12095 correctly typed 14-key and 26-key words and clauses, 5.5 lets no completion lead
    // that 6.0 did not, under v9 or the next model.
    constexpr double kCompletionMargin = 5.5;
    std::function<bool(const an<Candidate>&, const an<Candidate>&)> completion_leads;
    if (edit_model_)
      completion_leads = [this](const an<Candidate>& word, const an<Candidate>& first) {
        return Likely(word->text(), first->text(), kCompletionMargin, pause_letters_ ? pause_sentence_start_ : false);
      };
    PhraseContext context;
    // The words after the text before: the whole input, or what is left of it after a pick (text_before.h).
    const bool rest = at_end && RestStart(comp) != kNoRest;
    if (rest && !numeric && phrase_context_weight_ > 0 && edit_model_ && !explicit_aux) {
      context.model = edit_model_.get();
      context.weight = phrase_context_weight_;
    }
    if (rest && !numeric && learned_context_ && !explicit_aux) context.learned = true;
    if (context.model || context.learned) {
      context.left = TextBefore(engine_->context());
      context.read = cyime::ReadNumbers(context.left);
      context.start = comp.back().start;
    }
    if (menu_by_likelihood_ && edit_model_ && whole && !numeric && !explicit_aux)
      context.likelihood = [this](const std::string& text) {
        std::vector<int32_t> parts;
        edit_model_->Decompose(text, &parts);
        return edit_model_->Chain(T9NgramModel::kUnseen, T9NgramModel::kUnseen, true, false, parts, nullptr, nullptr);
      };
    context.fuzzy_lead_margin = fuzzy_lead_margin_;
    context.user_fuzzy = user_fuzzy_;
    context.code_prior = code_prior_;
    if (alone_ && whole && numeric && !explicit_aux) {
      const auto row = alone_->find(input);
      if (row != alone_->end()) context.alone = &row->second;
    }
    if (at_end && !explicit_aux && !chosen_.text.empty() && chosen_.input == input &&
        RestStart(comp) != kNoRest && chosen_.left == TextAround(engine_->context())) {
      context.chosen = chosen_.text;
      context.chosen_start = comp.back().start;
      context.chosen_from = chosen_.listed;
    }
    if (at_end && !numeric && !explicit_aux && !auto_aux && seen_.first && KeepsSeen() && RestStart(comp) != kNoRest &&
        seen_.first->start() == comp.back().start && seen_.left == TextAround(engine_->context()) &&
        !cyime::pinyin_selection::HasActiveSelection(*engine_->context(), engine_->schema()))
      context.seen = seen_.first;
    if (at_end && pieces_by_rest_ && !explicit_aux && !auto_aux && comp.back().start < input.size() &&
        !cyime::pinyin_selection::HasActiveSelection(*engine_->context(), engine_->schema())) {
      context.rest_start = comp.back().start;
      if (const auto* rest = cyime::RestOfKeysNotes::Shared().Find(input.substr(context.rest_start))) context.rest = *rest;
    }
    // Letters: a syllable chosen on the rail and a letter slid out change what the keys may read, not the input, and the
    // sentences made before that stay until the next pause.
    if (at_end && !explicit_aux && !auto_aux && edit_model_ && comp.back().start < input.size() && RestStart(comp) != kNoRest &&
        (NineKeys(input) || (engine_->context()->get_property(cyime::exact_letter::kProperty).empty() &&
                             !cyime::pinyin_selection::HasActiveSelection(*engine_->context(), engine_->schema())))) {
      context.pieces = [keys = input.substr(comp.back().start), before = cyime::TextRead(engine_->context())] {
        auto unlisted = T9UnlistedSentences();
        return unlisted && unlisted->input == keys && unlisted->before == before ? unlisted : nullptr;
      };
      context.piece_worth = [this](const std::string& text) {
        std::vector<int32_t> parts;
        edit_model_->Decompose(text, &parts);
        return edit_model_->Chain(T9NgramModel::kUnseen, T9NgramModel::kUnseen, true, true, parts, nullptr, nullptr);
      };
    }
    context.pieces_listed = &pieces_listed_;
    context.explicit_aux = explicit_aux;
    context.auto_aux = auto_aux;
    context.reading_chosen = cyime::pinyin_selection::HasActiveSelection(*engine_->context(), engine_->schema());
    const auto exact_prop = engine_->context()->get_property(cyime::exact_letter::kProperty);
    const std::string exact_lookup(cyime::exact_letter::Lookup(exact_prop, input));
    return New<PolicyTranslation>(source, input, numeric, omission,
                                  edits, idle && numeric ? pending_digit_edit : nullptr,
                                  whole || tail ? &particles_ : nullptr, tail ? comp.back().start : 0, short_letters,
                                  correction_lead_bias_, pause_kinds, pause_likely, letters ? letters->dict() : nullptr,
                                  merged_corrections_, omission_memory ? omission_memory->dict() : nullptr,
                                  completion_leads, mixed_table_ && whole,
                                  // 中英混输 off: only English and mixed words common in Chinese text (UncommonEnglish).
                                  !english_weights.empty() && !engine_->context()->get_option("cyime_mixed_input"),
                                  context, exact_lookup);
  }
  // Nine keys, also with syllables chosen on the left rail, which stand in the input as letters (qing'426789).
  bool NineKeys(const string& input) const {
    return nine_keys_ || (!digits_spell_ && input.find_first_not_of("23456789' ") == string::npos);
  }
  // Every key of the schema's own alphabet spells, not only the letters (t9/digits_spell).
  bool DigitsSpell() const { return digits_spell_; }
  static bool WordsAfterMark() {
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons only: CYIME_WORD_AFTER_MARK=0 leaves the first word after punctuation as before 2026-12-24.
    static const bool on = [] { const char* v = std::getenv("CYIME_WORD_AFTER_MARK"); return !v || *v != '0'; }();
    return on;
#else
    return true;
#endif
  }
  static bool PiecesAtStart() {
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons only: CYIME_PIECE_AT_START=0 leaves pieces at the start of a sentence as before 2026-12-24.
    static const bool on = [] { const char* v = std::getenv("CYIME_PIECE_AT_START"); return !v || *v != '0'; }();
    return on;
#else
    return true;
#endif
  }
  // The first word typed after the previous message of an empty box (PreviousMessage.kt) is chosen by that message too,
  // as one after a comma (below), nine keys included, and the first word keeps ln 0.5 more (kAfterMessageMargin). Host
  // comparisons only: CYIME_WORD_AFTER_MESSAGE=0 leaves it as before 2026-12-24, CYIME_WORD_AFTER_MESSAGE_NINE=0 on nine
  // keys only, CYIME_WORD_AFTER_MESSAGE_MARGIN for kAfterMessageMargin.
  static bool WordsAfterMessage(bool nine) {
#if defined(CYIME_T9_WORK_COUNTERS)
    static const bool on = [] { const char* v = std::getenv("CYIME_WORD_AFTER_MESSAGE"); return !v || *v != '0'; }();
    static const bool on_nine = [] { const char* v = std::getenv("CYIME_WORD_AFTER_MESSAGE_NINE"); return !v || *v != '0'; }();
    return on && (!nine || on_nine);
#else
    (void)nine;
    return true;
#endif
  }
  // First word typed after a message, `tune` half of the KdConv/CrossWOZ turns (each word at most 12 times, 2929, 34 MB
  // model), right first / made right / made wrong with 0, 0.5, 1: nine keys 1950 160 45, 1934 130 31, 1921 107 21; 14 keys
  // 2070 111 24, 2062 93 14, 2041 67 9; full pinyin 2296 82 12, 2285 65 6, 2271 47 2 (before: 1835, 1983, 2226). Half the
  // common words lost (知道 → 直到, 不是 → 你是) for a few less gained.
  static constexpr double kAfterMessageMargin = 0.5;
  // The second model (T9ChooseWithSecond) on the best few words too, as on the best few sentences (2026-12-25). Host
  // engine, 34 MB rerank, new install, the `final` half (public dialogue, KdConv + CrossWOZ), first choice right, off -> on:
  // first word after the previous message 3058: nine keys 2001 -> 2104, 14 keys 2118 -> 2217, full pinyin 2332 -> 2411;
  // after a comma 2907: 14 keys 2291 -> 2329, full pinyin 2443 -> 2469 (nine keys do not choose there); pieces of two or
  // three characters after Han characters 2743: nine keys 1915 -> 2039, 14 keys 1975 -> 2080, full pinyin 2202 -> 2276.
  // The 3000 commonest words of three characters alone: not one changed. Share 1 and 2, span 3 and 6 tried on the `tune`
  // half: alike, 2 lost more. The pause waits longer (p95 on the host +5 to +35 ms). Nine keys mix words of two and three
  // characters, which the second model reads without regard to length. Host comparisons: CYIME_SECOND_WORD_SHARE (0: off),
  // CYIME_SECOND_WORD_MOST, CYIME_SECOND_WORD_SPAN.
  static constexpr double kSecondWordShare = 1.0, kSecondWordSpan = 6.0;
  static constexpr size_t kSecondWordMost = 4;
  static double SecondWordShare() {
#if defined(CYIME_T9_WORK_COUNTERS)
    static const double v = [] { const char* e = std::getenv("CYIME_SECOND_WORD_SHARE"); return e ? std::atof(e) : kSecondWordShare; }();
    return v;
#else
    return kSecondWordShare;
#endif
  }
  static double SecondWordSpan() {
#if defined(CYIME_T9_WORK_COUNTERS)
    static const double v = [] { const char* e = std::getenv("CYIME_SECOND_WORD_SPAN"); return e ? std::atof(e) : kSecondWordSpan; }();
    return v;
#else
    return kSecondWordSpan;
#endif
  }
  static size_t SecondWordMost() {
#if defined(CYIME_T9_WORK_COUNTERS)
    static const size_t v = [] { const char* e = std::getenv("CYIME_SECOND_WORD_MOST"); return e ? static_cast<size_t>(std::atoi(e)) : kSecondWordMost; }();
    return v;
#else
    return kSecondWordMost;
#endif
  }
  static double AfterMessageMargin() {
#if defined(CYIME_T9_WORK_COUNTERS)
    static const double margin = [] { const char* v = std::getenv("CYIME_WORD_AFTER_MESSAGE_MARGIN"); return v ? std::atof(v) : kAfterMessageMargin; }();
    return margin;
#else
    return kAfterMessageMargin;
#endif
  }
  static bool ReadsAhead() {
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons only: CYIME_WORD_AHEAD=0 weighs no word where nothing before the cursor tells, whatever is after it.
    static const bool on = [] { const char* v = std::getenv("CYIME_WORD_AHEAD"); return !v || *v != '0'; }();
    return on;
#else
    return true;
#endif
  }
  static bool ReadsUnlisted() {
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons only: CYIME_WORD_UNLISTED=0 chooses among the words of the menu, as before 2026-12-24.
    static const bool on = [] { const char* v = std::getenv("CYIME_WORD_UNLISTED"); return !v || *v != '0'; }();
    return on;
#else
    return true;
#endif
  }
  // 他, 她 or 它 in a word: as typed here last (recent_pronoun.h), like in whole sentences.
  static double PronounShare(bool sentence) {
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons only: 0 leaves 他/她/它 to the models, as before 2026-12-24.
    static const double word = [] { const char* v = std::getenv("CYIME_WORD_PRONOUN"); return v ? std::atof(v) : 1.0; }();
    static const double line = [] { const char* v = std::getenv("CYIME_LINE_PRONOUN"); return v ? std::atof(v) : 1.0; }();
    return sentence ? line : word;
#else
    (void)sentence;
    return 1.0;
#endif
  }
  // The first candidate has another 他/她/它 than the one typed here last: the same words with that one go before it when the
  // models do not find them less likely by more than the pull of recent_pronoun.h. For whole sentences, which are chosen
  // among those the engine made (it often makes only one of the three), and for the words the word choice below has
  // nothing to go by for (an empty box, nine keys after a comma). Returns the text to lead, or nothing.
  // `sentence`: only of more than three characters, else only of three at most.
  string PronounToFollow(const an<Phrase>& first, const string& before, bool sentence) const {
    if ((HanCharacters(first->text()).size() > 3) != sentence || PronounShare(sentence) <= 0) return {};
    double pull = 0;
    const string pronoun = cyime::TypedText::Here().pronoun().Follow(before, first->text(), &pull);
    const string its = cyime::PronounIn(first->text(), true);
    if (pronoun.empty() || its == pronoun || !edit_model_) return {};
    string text = first->text();
    text.replace(cyime::PronounAt(text, true), pronoun.size(), pronoun);
    if (hidden.count(text)) return {};
    const double weight = sentence ? line_weight_ : word_weight_;
    pull *= PronounShare(sentence) * (sentence ? line_weight_ : 1.0);
    const auto value = [&](const string& words) {
      vector<int32_t> parts;
      edit_model_->Decompose(words, &parts);
      return edit_model_->Chain(T9NgramModel::kUnseen, T9NgramModel::kUnseen, true, true, parts, nullptr, nullptr);
    };
    double ahead = value(text) - value(first->text());
    vector<double> scores;
    const bool numeric = NineKeys(engine_->context()->input());
    const string read = numeric && cyime::GoesOnAfterHan(before) ? cyime::HanRightBefore(before) : before;
    if (!T9SentenceModelLoaded(word_model_) ||
        !T9ScoreSentencesSync(word_model_, read, {first->text(), text}, &scores, 1) ||
        !std::isfinite(scores[0]) || !std::isfinite(scores[1])) return {};
    ahead += weight * (scores[1] - scores[0]);
    return ahead + pull > 0 ? text : string();
  }
  // One word at a time (没有 | 一遍, 昨晚 | 刷): the sentence model weighs whole sentences, and a word on its own came
  // first by how common it is, helped only by the two words before (t9/context_weight). After a pause the words that
  // read all the keys are weighed by the same small language model, which reads up to 16 characters of what is
  // already typed. Cloud host engine, 3,000 words of public dialogue typed one by one after their text, first choice:
  // nine keys 86.9% -> 92.9%, 14 keys 87.8% -> 93.9%, 26 keys and double pinyin 91.8% -> 95.1% (2026-12-22).
  // Returns the word to lead (empty: the first stays) for the menu as it stands.
  // The pieces that no dictionary has (餐馆吗, 地址是) are weighed too, listed or not (t9_unlisted.h, 2026-12-24); on nine
  // keys also words of another length than the first (的你 and 帮). Four characters were worse with it: 14 keys 13 of
  // 980 righted, 16 lost; there the sentences are weighed whole (T9RescoreSentences).
  // Nothing to go on from before the cursor: see ChooseWord.
  static bool NothingBefore(const string& before) {
    return before.size() <= 1 || before.back() == '\n' ||
           (before.back() == kPreviousMessageEnd && cyime::HanBefore(cyime::ReadNumbers(before), 17).empty());
  }
  // Right after a comma or full stop of a text in Chinese, or in an empty box after a message in Chinese. (K60 | 手机 goes on, it is no new clause.)
  static bool NewClause(const string& before) {
    const size_t last = before.find_last_not_of(' ');
    return !before.empty() && !cyime::GoesOnAfterHan(before) &&
           last != string::npos && !std::isalnum(static_cast<unsigned char>(before[last])) &&
           !cyime::HanBefore(cyime::ReadNumbers(before), 17).empty();
  }
  // `pieces`: letters, and the sentences not listed were made for this. `line`: the word is a sentence, listed or not: the
  // look-up of slips right after makes the sentences again and may leave a listed one out (友情真 came back for 有清真).
  // `choice->open`: there was nothing to choose by, PronounToFollow may. `choice->made_from`: the word is not in the menu nor
  // among the sentences unlisted; it is this one with another 他/她/它. `choice->extra`: this one is not in the menu.
  struct Choice { bool line = false, open = false, extra = false; string made_from; };
  string ChooseWord(Menu* menu, bool pieces, Choice* choice) const {
    auto* context = engine_->context();
    const string typed_before = TextBefore(context);
    // For the models the numbers are read as they are said (number_before.h).
    string left = cyime::ReadNumbers(typed_before);
    const bool number = cyime::EndsInNumber(left);
    if (number) left.pop_back();
    const size_t start = context->composition().back().start;
    // Nothing here to go on from: an empty box, a text the app does not tell, a new line. Letters only, and pieces of three characters (below).
    // Characters right after the cursor (T9SetTextAfter), a word put right in the middle of a text, or what was just deleted
    // here (T9SetTextRemoved): they say which word it is also where nothing before the cursor does, so it is weighed there
    // too, of whatever length and on nine keys.
    const string removed = T9TextRemovedAt(typed_before);
    const auto deleted = [&](const string& text) { return T9BeginsWith(text, removed); };
    const auto shown = menu->GetCandidateAt(0);
    const bool ahead = ReadsAhead() && (!T9TextAfter().empty() || (shown && deleted(shown->text())));
    const bool nothing = NothingBefore(typed_before);
    const bool at_start = PiecesAtStart() && nothing && !ahead;
    if (at_start || (nothing && ahead)) left = "\x1e";
    choice->open = nothing || left.size() < 4 || left.front() != '\x1e';
    if (word_model_.empty() || !edit_model_ || (!at_start && !(nothing && ahead) && choice->open) ||
        !context->get_property("cyime_aux").empty() || !context->get_property("cyime_aux_auto").empty() ||
        cyime::pinyin_selection::HasActiveSelection(*context, engine_->schema()))
      return {};
    // The Chinese characters right before the cursor. At the start of a sentence the model has nothing to go by, and
    // the order the menu has is better (nine keys, 280 first words: 258 right, by the model at most 256).
    // Right after a comma or full stop the text before it counts (「有这么多好吃的地方，」 景点, not 经典): the model
    // reads the word both after it and as a beginning (kAfterMark in t9_sentence_scorer.cc). The word model has no
    // punctuation and is left out: with its share the two did worse. Words of two or three characters only: of one
    // the model makes the rest of the clause before (「你好，」 帮 -> 棒). Not nine keys: better on the half it was
    // tuned on, not on the other. First words after a mark, CrossWOZ, the half not tuned on, 34 MB model, host engine
    // (2026-12-24), first choice right of 1789: 14 keys 1637 -> 1656, full pinyin and Xiaohe 1649 -> 1671; each word
    // counted at most 12 times, 2362: 1926 -> 1948, 2041 -> 2059, 2041 -> 2058. After the previous message of an empty
    // box too, on nine keys as well (WordsAfterMessage above).
    // Three characters (地址是, 是一张) are more often a piece of a sentence than a word: there the word model's estimate
    // of a sentence that begins so counts, after a mark and at the start alike, and the pieces that are not in the menu are
    // read (WantsPieces). Of two characters this gained nothing at the start (14 keys 12 righted, 9 lost).
    auto run = left.end();
    for (size_t n = 0; n < 16 && run != left.begin() + 1; ++n) {
      auto at = run;
      const auto ch = cyime::SafePrior(at, left.begin());
      if (!((ch >= 0x3400 && ch <= 0x4dbf) || (ch >= 0x4e00 && ch <= 0x9fff) || ch == 0x3007)) break;
      run = at;
    }
    const bool numeric = NineKeys(context->input());
    const bool after_mark = run == left.end();
    const bool after_message = after_mark && !at_start && left.back() == kPreviousMessageEnd;
    choice->open = after_mark;
    if (after_mark && !ahead && (!WordsAfterMark() || (after_message ? !WordsAfterMessage(numeric) : numeric) ||
                                 (!at_start && !NewClause(typed_before)))) return {};
    constexpr double kAfterMarkWeight = 1.0;  // 0.5, 0.75, 1, 1.3 tried
    constexpr double kStartMargin = 1.0;      // 0, 0.5, 1 tried
    constexpr size_t kRead = 24, kWords = 12, kUnlisted = 6, kCharacters = 3;
    constexpr auto unseen = T9NgramModel::kUnseen;
    const size_t end = context->input().size();
    const auto& model = *edit_model_;
    vector<int32_t> parts;
    if (after_mark) parts.push_back(model.Bos());
    else model.Decompose(string(run, left.end()), &parts);
    const auto prev = parts.back();
    const auto prev2 = after_mark ? unseen : parts.size() > 1 ? parts[parts.size() - 2]
        : run == left.begin() + 1 ? unseen : model.Bos();
    vector<string> words;
    vector<double> values, picks, typed;
    vector<char> lines;
    vector<char> made;     // of several words
    vector<double> alone;  // after a mark or at the start: the values words are compared by among themselves
    constexpr double kByHand = 0.5;
    bool picked_first = false;  // the first was picked before: after a mark no made-up sentence passes it
    bool by_place_too = true;  // the word model's estimate after the text before counts
    bool by_hand = false;  // a line of several words put together by hand here before
    size_t characters = 0;
    const Language* language = nullptr;
    menu->Prepare(kRead);
    // Then the sentences that are not in the menu (t9_unlisted.h).
    const auto unlisted = ReadsUnlisted() && (numeric || pieces) ? T9UnlistedSentences() : nullptr;
    const bool others = unlisted && unlisted->input == context->input().substr(start) &&
                        unlisted->before == cyime::TextRead(context);
    size_t next = 0, from_menu = 0;
    for (size_t i = 0;; ++i) {
      an<Candidate> c;
      if (!next && i < kRead && words.size() < kWords) c = menu->GetCandidateAt(i);
      if (!c) {
        if (!next) from_menu = words.size();  // what follows is not in the menu
        if (!i || !others || next >= unlisted->sentences.size() || words.size() >= from_menu + kUnlisted) break;
        c = unlisted->sentences[next++];
        if (hidden.count(c->text())) continue;
      } else if (others && ListedPiece(c)) {
        continue;  // weighed with those not listed, below (without them, as any other in the menu: never left unweighed)
      }
      // Readings of slips are words of another spelling, whatever they look like inside.
      bool slip = false;
      for (auto layer = c; layer && !slip;) {
        slip = layer->type() == "cyime_omission" || layer->type() == "cyime_spelling_edit";
        const auto shadow = As<ShadowCandidate>(layer);
        layer = shadow ? shadow->item() : nullptr;
      }
      const auto p = slip ? nullptr : As<Phrase>(Candidate::GetGenuineCandidate(c));
      const auto sentence = As<Sentence>(p);
      const size_t count = p && p->start() == start && p->end() == end ? HanCharacters(p->text()).size() : 0;
      const bool fits = count > 0 && count <= kCharacters && p->code().size() == count &&
          (p->type() == "phrase" || p->type() == "user_phrase" || p->type() == "sentence") && !Corrected(p) &&
          (p->fuzzy_spelling() && user_fuzzy_ ? !numeric && (sentence || p->is_exact_match())
                               : sentence ? SpellingCoverage(p) >= 1.0 : p->is_exact_match() && p->spelt_in_full() && !p->fuzzy_spelling()) &&
          (numeric || !characters || count == characters);
      if (!fits) {
        // The first is no such word (a date, an English word, a correction): it stays.
        if (!i) return {};
        continue;
      }
      // After a mark or a message no word of one character, the first or one further down (nine keys mix lengths): the
      // model reads it as the end of the clause before (帮 -> 棒).
      if (after_mark && !ahead && count < 2 && i) continue;
      if (!i) {
        if (after_mark && !ahead && count < (at_start ? 3 : 2)) return {};
        characters = count;
        language = p->language();
        // A name the user picked and the models do not know (徐梓菡): the sentence model finds it unlikely anywhere.
        const DictEntry* word = !sentence ? &p->entry()
                                : sentence->components().size() == 1 ? &sentence->components().front() : nullptr;
        if (word && model.LearnedName(p->text(), word->commit_count,
                                      cyime::DictionaryKnows(word->evidence, word->sentence_weight,
                                                             word->evidence_bonus))) {
          choice->open = true;  // 他家的 is no name
          return {};
        }
        // Picked before at the start of a sentence, where nothing tells one time from another.
        if (after_mark && word && word->choices >= kByHand) {
          if (at_start) return {};
          picked_first = true;
        }
      }
      if (std::find(words.begin(), words.end(), p->text()) != words.end()) continue;
      // How common the word is by the dictionary (with the user's own picks), moved by how much likelier the word
      // model finds it after this text than anywhere. A line of several words has only the word model's estimate.
      vector<int32_t> units;
      model.Decompose(p->text(), &units);
      double here = 0, anywhere = 0, anew = 0;
      int32_t last2 = prev2, last = prev, before = unseen, start2 = unseen, start1 = model.Bos();
      for (const auto unit : units) {
        here += model.LogProb3(last2, last, unit);
        if (number) {
          anew += model.LogProb3(start2, start1, unit);
          start2 = start1; start1 = unit;
        }
        anywhere += model.LogProb(before, unit);
        last2 = last; last = before = unit;
      }
      // 程 + 志强, a surname and a given name put together: read as a name too (person_names.h), as in the sentences.
      if (const auto* names = model.Names(); names && sentence && sentence->components().size() > 1) {
        if (const int32_t surname = names->SurnameOf(p->text()); surname != unseen) {
          const double as_name = names->After(surname) + names->GivenAfterSurname(p->text());
          here = cyime::PersonNames::Either(here, model.LogProb3(prev2, prev, surname) + as_name);
          anew = cyime::PersonNames::Either(anew, model.LogProb(model.Bos(), surname) + as_name);
          anywhere = cyime::PersonNames::Either(anywhere, model.LogProb(unseen, surname) + as_name);
        }
      }
      if (number) here = cyime::AfterNumber(here, anew);
      double common = 0.0;
      if (!sentence || sentence->components().size() == 1) {
        common = !sentence ? p->weight() : sentence->components().front().weight;
      } else {
        // 3-char 2+1 assemblies (地址+是, 底子+是, 餐馆+吗) already have ln P(w1)+ln P(w2|w1) on the same scale as
        // 3-char dict entries; 2-char non-particle 1+1 stitchings (唱+是) are unlisted out-of-vocabulary pairs and pay
        // a 2.5-nat stitching penalty so a high-frequency copula/verb tail cannot hijack real 2-char words (常识/尝试).
        static const std::set<string> kPieceParticles = {
            "吗", "呢", "吧", "啊", "嘛", "啦", "呀", "哦", "哇", "呗", "咯", "哟", "了", "的", "过", "着"};
        const bool non_particle_pair =
            count == 2 && !kPieceParticles.count(sentence->components().back().text);
        common = anywhere - (non_particle_pair ? 2.5 : 0.0);
      }
      words.push_back(p->text());
      lines.push_back(sentence != nullptr);
      made.push_back(sentence && sentence->components().size() > 1);
      by_place_too = !(after_mark && (numeric || characters < 3 || !PiecesAtStart()));
      const double fuzzy = p->fuzzy_spelling() && user_fuzzy_ ? cyime::FuzzyWordCost(p->text(), Learned(c)) : 0.0;
      values.push_back((by_place_too ? common + here - anywhere : common) - fuzzy);
      alone.push_back(common - fuzzy);
      picks.push_back(!sentence ? p->entry().choices
          : sentence->components().size() == 1 ? sentence->components().front().choices
          : others && unlisted->choices.count(p->text()) ? unlisted->choices.at(p->text()) : 0.0);
      typed.push_back(0.0);
      if (sentence && sentence->components().size() > 1 && learned_context_ && language) {
        // 周边 + 有, put together by hand before: the second word was typed after the first.
        const auto* learned = UserDictionary::LearnedContextOf(language->name());
        string text = typed_before.empty() ? string(1, cyime::kUnknownBefore) : typed_before.substr(1);
        bool every = learned != nullptr;
        for (const auto& part : sentence->components()) {
          every = every && cyime::LearnedContext::Amount(learned->At(text).one, part.text) >= kByHand;
          if (learned) typed.back() += learned->Bonus(text, part.text, std::exp(model.LogProb(unseen, model.Id(part.text))));
          text += part.text;
        }
        by_hand = by_hand || (every && !next && !deleted(p->text()));  // one not in the menu gains by it, and stops nothing
      }
    }
    // The first words again with the 他/她/它 typed here last, where the engine has them with another one only.
    // Of kPronounPull. build_pronoun_piece_set.py, `tune` half, pieces after a Chinese character: 1, 1.7, 2.5, 4 gave 337,
    // 357, 358, 352 of 495 (nine keys) and 377, 400, 399, 394 (26 keys), and fewer and fewer where the talk turns to another.
    constexpr double kWordPronoun = 1.5;
    constexpr size_t kOthers = 3;
    const auto& recent = cyime::TypedText::Here().pronoun();
    size_t from_engine = words.size();
    vector<string> of;  // the word each of them was made from
    for (size_t i = 0; PronounShare(false) > 0 && i < from_engine && of.size() < kOthers; ++i) {
      double pull = 0;
      const string pronoun = recent.Follow(left, words[i], &pull);
      if (pronoun.empty()) continue;
      string text = words[i];
      text.replace(cyime::PronounAt(text, true), pronoun.size(), pronoun);
      if (std::find(words.begin(), words.end(), text) != words.end() || hidden.count(text)) continue;
      // As far from the word it was made from as the word model finds the two apart.
      const auto read = [&](const string& word, bool here) {
        vector<int32_t> units;
        model.Decompose(word, &units);
        double value = 0;
        int32_t last2 = here ? prev2 : unseen, last = here ? prev : unseen;
        for (const auto unit : units) {
          value += here ? model.LogProb3(last2, last, unit) : model.LogProb(last, unit);
          last2 = last; last = unit;
        }
        return value;
      };
      const double by_place = values[i] + read(text, by_place_too) - read(words[i], by_place_too);
      const double by_word = alone[i] + read(text, false) - read(words[i], false);
      of.push_back(words[i]);
      words.push_back(text); values.push_back(by_place); alone.push_back(by_word);
      picks.push_back(0.0); typed.push_back(0.0); lines.push_back(lines[i]); made.push_back(true);
    }
    vector<double> scores, turns;
    // Leaves the words of the menu, and those made from them.
    const auto menu_only = [&] {
      vector<size_t> kept;
      vector<string> kept_of;
      for (size_t i = 0; i < words.size(); ++i) {
        if (i >= from_menu && i < from_engine) continue;
        if (i >= from_engine) {
          const string& from = of[i - from_engine];
          if (std::find(words.begin(), words.begin() + from_menu, from) == words.begin() + from_menu) continue;
          kept_of.push_back(from);
        }
        kept.push_back(i);
      }
      const auto keep = [&](auto* list) {
        if (list->size() != words.size()) return;  // not made yet
        for (size_t i = 0; i < kept.size(); ++i) (*list)[i] = (*list)[kept[i]];
        list->resize(kept.size());
      };
      keep(&values); keep(&alone); keep(&picks); keep(&typed); keep(&lines); keep(&made); keep(&scores); keep(&turns);
      for (size_t i = 0; i < kept.size(); ++i) words[i] = words[kept[i]];
      words.resize(kept.size());
      of.swap(kept_of);
      from_engine = from_menu;
    };
    if (words.size() < 2 || !T9SentenceModelLoaded(word_model_)) return {};
    const auto* learned = learned_context_ && language ? UserDictionary::LearnedContextOf(language->name()) : nullptr;
    const auto where = learned && !learned->empty() && !typed_before.empty() ? learned->At(typed_before.substr(1))
                                                                             : cyime::LearnedContext::Where();
    // One of these words was picked by hand at the start of a clause: what was learned decides (put right once, 71 of
    // 150 words led the next time on 26 keys, and 47 with the model weighed in). A first choice taken as it stood
    // (kAccepted) does not count, or taking the model's word would turn the model off for it.
    if (after_mark && (by_hand || std::any_of(words.begin(), words.end(), [&](const string& word) {
          return cyime::LearnedContext::Amount(where.one, word) >= kByHand && !deleted(word); }))) return {};
    choice->open = false;
    // The same for the sentences that are not in the menu, after the same two characters (put right twice, 地质师 stayed
    // behind 地址是).
    if (words.size() > from_menu &&
        std::any_of(words.begin(), words.begin() + from_menu, [&](const string& word) {
          return cyime::LearnedContext::Amount(where.two, word) >= kByHand && !deleted(word); })) {
      menu_only();
      if (words.size() < 2) return {};
    }
    // The Han characters right before the cursor, as the edit model reads them; after a mark, the text with its marks.
    if (!T9ScoreSentencesSync(word_model_, after_mark ? left : string(run, left.end()), words, &scores, 1)) return {};
    for (size_t i = 0; i < words.size(); ++i) {
      if (!std::isfinite(scores[i])) return {};
      values[i] += (after_mark ? kAfterMarkWeight : word_weight_) * scores[i];
      double pull = 0;
      const string pronoun = recent.Follow(left, words[i], &pull);
      turns.push_back(!pronoun.empty() && cyime::PronounIn(words[i], true) != pronoun
                          ? kWordPronoun * PronounShare(false) * pull : 0.0);
      values[i] -= turns.back();
    }
    const double margin = at_start ? kStartMargin : word_margin_ + (after_message ? AfterMessageMargin() : 0.0);
    values.front() += margin;
    // The best few, as close as kSecondWordSpan to the first, read once more by the second model (T9SecondScores): each
    // loses its share of how much less likely that model finds it than the likeliest of them, so the one to lead is one of
    // them still. Not where the user picked one of them (learning decides there), and not without the file.
    const string second_context = after_mark ? left : string(run, left.end());
    const auto ask_second = [&] {
      const double share = SecondWordShare();
      if (!(share > 0) || values.size() < 2) return;
      const size_t top = std::max_element(values.begin(), values.end()) - values.begin();
      vector<size_t> near;
      for (size_t i = 0; i < values.size(); ++i)
        if (values[i] >= values[top] - SecondWordSpan()) near.push_back(i);
      std::stable_sort(near.begin(), near.end(), [&](size_t a, size_t b) { return values[a] > values[b]; });
      if (near.size() > SecondWordMost()) near.resize(SecondWordMost());
      if (near.size() < 2) return;
      vector<string> texts;
      for (const size_t i : near) {
        // Picked by hand, as above (kByHand): one taken as it stood (kAccepted) does not turn it off, or the word it lifted
        // would lose its place the next time (2026-12-25 review).
        if (!deleted(words[i]) && (picks[i] >= kByHand || typed[i] > 0 || cyime::LearnedContext::Amount(where.one, words[i]) >= kByHand)) return;
        texts.push_back(words[i]);
      }
      vector<double> second;
      if (!T9SecondScores(word_model_, second_context, texts, &second)) return;
      const double most = *std::max_element(second.begin(), second.end());
      for (size_t k = 0; k < near.size(); ++k) values[near[k]] += share * (second[k] - most);
    };
    ask_second();
    size_t winner = std::max_element(values.begin(), values.end()) - values.begin();
    bool starts = after_mark && !numeric && characters == 3 && PiecesAtStart();
    if (starts && !made.front() && (!made[winner] || picked_first)) {
      starts = false;
      // One word against another: 不一定 and 你一定, 以外的 and 意外的. How a sentence begins does not tell them apart (the
      // 3,000 commonest words of three characters: 14 keys 19 righted, 36 lost); after a mark, as for two characters.
      choice->open = at_start;
      if (at_start) return {};
      menu_only();
      for (size_t i = 0; i < words.size(); ++i) values[i] = alone[i] + kAfterMarkWeight * scores[i] - turns[i];
      values.front() += margin;
      ask_second();
      winner = std::max_element(values.begin(), values.end()) - values.begin();
    }
    const vector<double> unlearned = values;
    // What the user picked: on these very keys (nine keys, learned_evidence.h, 4.) and after the same characters
    // (learned_context.h), counted as everywhere. The two models read the same text, so together they are surer than
    // they should be: at full strength a word put right once led the next time at 53 of 80 places (nine keys), at half
    // strength at 68 (71 without the sentence model).
    constexpr double kSure = 0.5;
    const auto some = [](const vector<double>& amounts) {
      return std::any_of(amounts.begin(), amounts.end(), [](double n) { return n > 0; });
    };
    const bool picked = numeric && some(picks);
    if (where || picked || some(typed)) {
      const double most = values[winner];
      double sum = 0;
      for (size_t i = 0; i < values.size(); ++i)
        sum += std::exp(values[i] = kSure * (values[i] - most) + typed[i]);
      if (picked)
        for (size_t i = 0; i < values.size(); ++i)
          values[i] = cyime::LearnedKeysScore(values[i], picks[i], std::log(sum), code_prior_);
      winner = std::max_element(values.begin(), values.end()) - values.begin();
      if (where) {
        vector<double> shares;
        sum = 0;
        for (const double value : values) sum += shares.emplace_back(std::exp(value));
        for (double& share : shares) share /= sum;
        winner = cyime::LearnedContext::Leads(where, words, shares);
      }
    }
    // What was learned when it went in does not put back the word just deleted here.
    if (deleted(words[winner])) winner = std::max_element(unlearned.begin(), unlearned.end()) - unlearned.begin();
    // Which of 他, 她 and 它 goes by the last one typed, not by how often each was picked here before.
    {
      double pull = 0;
      const string pronoun = PronounShare(false) > 0 ? recent.Follow(left, words[winner], &pull) : string();
      if (!pronoun.empty() && cyime::PronounIn(words[winner], true) != pronoun) {
        string text = words[winner];
        text.replace(cyime::PronounAt(text, true), pronoun.size(), pronoun);
        const size_t other = std::find(words.begin(), words.end(), text) - words.begin();
        if (other < words.size() && unlearned[other] > unlearned[winner]) winner = other;
      }
    }
    // What was learned moved another word up: no more than above.
    if (starts && winner && !made[winner] && !made.front()) return {};
    choice->line = lines[winner];
    if (winner >= from_engine) {
      // Made from a sentence: that one stays listed, or is listed only for this one.
      choice->made_from = of[winner - from_engine];
      choice->extra = std::find(words.begin(), words.begin() + from_menu, choice->made_from) == words.begin() + from_menu;
    }
    return winner ? words[winner] : string();
  }
  void SetChosen(const string& text, bool line = false, const string& made_from = {}, bool extra = false) {
    chosen_ = text.empty() ? Chosen() : Chosen{engine_->context()->input(),
                                               TextAround(engine_->context()), text, extra ? made_from : string()};
    if (!line) return T9ListSentence({}, {}, {});
    T9ListSentence(chosen_.input.substr(engine_->context()->composition().back().start),
                   cyime::TextRead(engine_->context()), made_from.empty() ? text : made_from);
  }
  static bool KeepsSeen() {
#if defined(CYIME_T9_WORK_COUNTERS)
    // Host comparisons only: CYIME_KEEP_SEEN=0 lets it vanish, as before 2026-12-24.
    static const bool on = [] { const char* v = std::getenv("CYIME_KEEP_SEEN"); return !v || *v != '0'; }();
    return on;
#else
    return true;
#endif
  }
  // What leads as the typing stops, before anything makes the menu again (PolicyTranslation::KeepSeen). The first of
  // several refinements of the same keys after the same text counts: the later ones see what the first made of it.
  void NoteSeen(Menu* menu) {
    const auto* context = engine_->context();
    const auto& input = context->input();
    // A menu narrowed by auxiliary codes or a reading chosen on the left shows what fits them, not what led.
    if (!context->get_property("cyime_aux").empty() || !context->get_property("cyime_aux_auto").empty() ||
        cyime::pinyin_selection::HasActiveSelection(*context, engine_->schema())) return;
    if (seen_.first && seen_.input == input && seen_.left == TextAround(context)) return;
    seen_ = Seen();
    const auto shown = menu->GetCandidateAt(0);
    // Not a reading of a slip added after an earlier pause.
    if (!shown || shown->type() == "cyime_omission" || shown->type() == "cyime_spelling_edit") return;
    const auto first = Candidate::GetGenuineCandidate(shown);
    if (!As<Phrase>(first) || first->end() != input.size() || HanCharacters(first->text()).empty()) return;
    seen_ = Seen{input, TextAround(context), first};
  }
  // The user deleted a candidate, or what was learned of it: it does not come back.
  void DropSeen() { seen_ = Seen(); }
  // Letters: whether the sentences of a short piece are to be made for the word choice (t9_unlisted.h), which costs what a
  // key does: where the first candidate is a piece of two or three characters right after a Chinese character, or of three
  // where a sentence begins.
  // (Of two characters where a sentence begins too, to be listed, not to be chosen: ChoosesPieces.)
  bool WantsPieces(Menu* menu) const {
    const auto* context = engine_->context();
    const size_t start = context->composition().back().start;
    constexpr size_t kMostKeys = 18;
    // (Nine keys make no such sentences, T9PieceSentences: with every syllable chosen on the rail the input is letters too.)
    if (nine_keys_ || !ReadsUnlisted() || word_model_.empty() || !edit_model_ || context->input().size() - start > kMostKeys ||
        (!digits_spell_ && context->input().find_first_of("23456789", start) != string::npos) ||
        !context->get_property("cyime_aux").empty() || !context->get_property("cyime_aux_auto").empty() ||
        cyime::pinyin_selection::HasActiveSelection(*context, engine_->schema()) || !T9SentenceModelLoaded(word_model_))
      return false;
    const auto first = As<Phrase>(Candidate::GetGenuineCandidate(menu->GetCandidateAt(0)));
    const size_t characters = first && first->end() == context->input().size() ? HanCharacters(first->text()).size() : 0;
    if (characters < 2 || characters > 3 || Corrected(first)) return false;
    const string before = TextBefore(context);
    return cyime::GoesOnAfterHan(before) || (PiecesAtStart() && (characters == 3 || PiecesListed()) &&
                                             (NothingBefore(before) || NewClause(before)));
  }
  bool ChoosesPieces(Menu* menu) const {
    const auto first = Candidate::GetGenuineCandidate(menu->GetCandidateAt(0));
    return HanCharacters(first->text()).size() == 3 || cyime::GoesOnAfterHan(TextBefore(engine_->context()));
  }
  // Listed by PolicyTranslation::ListPieces, as far as this menu goes to be looked through.
  bool ListedPiece(const an<Candidate>& c) const {
    const auto sentence = pieces_listed_.empty() ? nullptr : As<Sentence>(Candidate::GetGenuineCandidate(c));
    return sentence && pieces_listed_.count(sentence->text());
  }
  // To go with a menu that is put back.
  const std::set<string>& PiecesInMenu() const { return pieces_listed_; }
  void SetPiecesInMenu(const std::set<string>& listed) { pieces_listed_ = listed; }
  bool ListsPieces(Menu* menu) const {
    if (pieces_listed_.empty()) return false;
    for (size_t i = 0; i < 64; ++i) {
      const auto c = menu->Prepare(i + 1) > i ? menu->GetCandidateAt(i) : nullptr;
      if (!c) return false;
      if (ListedPiece(c)) return true;
    }
    return false;
  }
  bool ChoosesWords() const { return !word_model_.empty(); }

 private:
  // RefineWordChoice's word for this input after this text: kept, so a menu made again for the same keys agrees.
  // `listed`: the sentence listed only to make it from (WithPronoun).
  struct Chosen { string input, left, text, listed; };
  Chosen chosen_;
  struct Seen { string input, left; an<Candidate> first; };
  Seen seen_;
  string word_model_;
  double word_weight_ = 0, word_margin_ = 1.5, code_prior_ = 0, line_weight_ = 2.05;
  Translator* Omission() {
    if (!omission_ && HasOmission()) {
      Schema schema(omission_id_);
      std::string prism;
      auto component = Translator::Require("script_translator");
      if (component && schema.config()->GetString("translator/prism", &prism) && prism == omission_id_) {
        Ticket ticket(engine_, "translator");
        ticket.schema = &schema;
        omission_.reset(component->Create(ticket));
      }
    }
    return omission_.get();
  }
  the<Translator> omission_;
  the<EditLookup> edits_;
  string edit_id_, omission_id_;
  std::shared_ptr<const T9NgramModel> edit_model_;
  std::shared_ptr<const std::unordered_map<string, AloneRow>> alone_;
  double phrase_context_weight_ = 0.0;
  // t9/learned_context (PreferInContext).
  bool learned_context_ = false;
  // t9/menu_by_likelihood (OrderByLikelihood).
  bool menu_by_likelihood_ = false;
  double edit_margin_ = 0.0;
  // cyime_pause_correction/margin is set: a double pinyin scheme, whose pause readings are gated and sorted by kind.
  bool pause_gate_ = false;
  bool nine_keys_ = false;  // t9/joint_decoder
  bool digits_spell_ = false;  // t9/digits_spell
  double pause_margin_ = 0.0;
  double pause_swap_margin_ = 0.0;
  double pause_word_margin_ = 0.0;
  bool pause_sentence_start_ = true;
  int pause_max_keys_ = 0;
  bool pause_letters_ = false;
  bool pause_sentences_ = false;
  std::set<string> pieces_listed_;  // PolicyTranslation::ListPieces
  bool pieces_by_rest_ = false;  // t9/pieces_by_rest: PolicyTranslation::OrderPieces
  bool merged_corrections_ = false;
  // How much more common than 2000 times (ln units, either sign) a corrected word must be to lead the word as typed.
  double correction_lead_bias_ = 0.0;
  // translator/cyime_fuzzy_lead_margin (PhraseContext::fuzzy_lead_margin).
  double fuzzy_lead_margin_ = 0.0;
  bool user_fuzzy_ = false;
  BasicParticleChoices particles_;
  bool selected_tail_ = false;
  bool full_pinyin_ = false;
  bool mixed_table_ = false;
};

bool StoreHidden(const std::set<std::string>& next) {
  if (hidden_path.empty()) return false;
  const auto pending = hidden_path + ".tmp";
  std::ofstream out(pending, std::ios::trunc | std::ios::binary);
  if (!out) return false;
  for (const auto& text : next) out << text << '\n';
  out.close();
  if (!out || std::rename(pending.c_str(), hidden_path.c_str()) != 0) return false;
  hidden = next;
  return true;
}
}

namespace { bool omission_gave_way = false; }
bool TakeRefineOmissionGaveWay() { return std::exchange(omission_gave_way, false); }

// Letters a pause looks at: more than sentences of kT9MostCharacters take (some 3 a character, at most 6), so that their own
// limit decides. ImeSessionController.MAX_PAUSE_KEYS is the same.
constexpr size_t kMostPauseKeys = 240;

bool RefineOmission(rime::Context* context) {
  omission_gave_way = false;
  // After a pick in letters the rest of the input has its sentences made and weighed like an input of its own
  // (behind the words picked, text_before.h). The look-ups of slips stay with an input nothing was picked from.
  const size_t rest = context ? RestStart(context->composition()) : kNoRest;
  const auto registered = context ? spelling_policies.find(context) : spelling_policies.end();
  // 注音: its keys are the letters, the digits and - , . / ; and the space, all of them spell.
  const bool digits_spell = registered != spelling_policies.end() && registered->second->DigitsSpell();
  if (rest == kNoRest || context->input().size() < rest + 4 || context->input().size() > kMostPauseKeys ||
      // Letters: a-z, and the 14-key merged keys (QETUOADGJZCB); a scheme without a pause prism for them finds nothing.
      // And ; (ing of 微软双拼) and ' (between the strokes of a glide, or typed): the sentences are weighed all the same,
      // slips are not looked up (BeyondLetters).
      (!digits_spell && context->input().find_first_not_of("abcdefghijklmnopqrstuvwxyzQETUOADGJZCB;'") != std::string::npos &&
       (context->input().size() < 6 || context->input().size() > 32 ||
        context->input().find_first_not_of("23456789") != std::string::npos)) ||
      context->caret_pos() != context->input().size() ||
      context->composition().back().selected_index != 0) return false;
  const auto original = context->composition().back();
  if (!original.menu || original.menu->Prepare(2) < 2) return false;
  an<Candidate> digit_edit;
  const bool numeric = !digits_spell && context->input().front() >= '2' && context->input().front() <= '9';
  // Letters: the sentences the word model builds are made now when the scheme leaves them to the pause.
  const bool sentences = !numeric && registered != spelling_policies.end() && registered->second->PauseSentences();
  // Letters: nothing to look up when the scheme has no pause prism, its switches are all off or the input is too long.
  if (!numeric && !sentences &&
      (registered == spelling_policies.end() || !registered->second->PauseLookup(context->input().size()) ||
       digits_spell || BeyondLetters(context->input())))
    return false;
  if (context->composition().size() > 1 && !sentences) return false;
  if (!numeric && registered != spelling_policies.end()) registered->second->NoteSeen(original.menu.get());
  const auto policy = numeric ? registered : spelling_policies.end();
  if (policy != spelling_policies.end()) {
    auto* edits = policy->second->Edits();
    auto first = original.menu->GetCandidateAt(0);
    // The keyboard's switches (邻键纠错, 顺序纠错, 漏键纠错) reach nine keys as session options, off when set.
    const int kinds = (context->get_option("_cyime_digit_omission_off") ? 0 : kEditOmission) |
                      (context->get_option("_cyime_digit_swap_off") ? 0 : kEditSwap) |
                      (context->get_option("_cyime_digit_tap_off") ? 0 : kEditTap);
    if (edits && first && kinds)
      digit_edit = edits->Best(context->input(), true, Candidate::GetGenuineCandidate(first)->text(), kinds);
    if (digit_edit && (hidden.count(digit_edit->text()) || HanCharacters(digit_edit->text()).empty() ||
                       !policy->second->EditLikely(digit_edit->text(), Candidate::GetGenuineCandidate(first)->text())))
      digit_edit.reset();
    for (size_t i = 0; digit_edit && i < 5; ++i) {
      auto present = original.menu->GetCandidateAt(i);
      if (!present) break;
      if (present->text() == digit_edit->text()) digit_edit.reset();
    }
    if (!digit_edit && !policy->second->HasOmission()) return false;
  }
  struct Scope {
    Scope(rime::Context* ctx, an<Candidate> digit_edit, bool sentences) : sentences(sentences) {
      omission_context = ctx; omission_inserted = false; completion_led = false; pending_digit_edit = std::move(digit_edit);
      if (sentences) { rime::T9ForgetWanted(); rime::T9SetRefiningSentences(true); }
    }
    ~Scope() {
      omission_context = nullptr; pending_digit_edit.reset();
      if (sentences) rime::T9SetRefiningSentences(false);
    }
    const bool sentences;
  } scope(context, digit_edit, sentences);
  const auto listed = registered != spelling_policies.end() ? registered->second->PiecesInMenu() : std::set<string>();
  const auto put_back = [&] {
    context->composition().back() = original;
    if (registered != spelling_policies.end()) registered->second->SetPiecesInMenu(listed);
  };
  if (!context->RefreshNonConfirmedComposition() || context->composition().empty()) return false;
  auto menu = context->composition().back().menu;
  if (!menu) return false;
  menu->Prepare(5);
  if (sentences && rime::T9RefinementGaveWay()) {
    omission_gave_way = true;
    put_back();
    return false;
  }
  // Late filters (e.g. simplified/traditional conversion) run after CandidatePolicy.
  // Keep the menu the user saw if the refresh failed to add anything or displaced a protected choice.
  bool keep = omission_inserted;
  for (size_t i = 0; keep && i < 2; ++i) {
    auto before = original.menu->GetCandidateAt(i);
    auto after = menu->GetCandidateAt(i);
    keep = before && after && before->text() == after->text() && before->end() == after->end();
  }
  if (keep) {
    // A downstream filter may hide or merge the extra candidate. Do not
    // invalidate taps on a menu that still shows the same first five choices.
    keep = false;
    for (size_t i = 2; i < 5; ++i) {
      auto before = original.menu->GetCandidateAt(i);
      auto after = menu->GetCandidateAt(i);
      if (after && (!before || before->text() != after->text() || before->end() != after->end())) {
        keep = true;
        break;
      }
    }
  }
  // The word model's sentence leads the refreshed menu: pause readings never take the first two places, so a new
  // first candidate is the sentence made in this refresh. The menu is the refreshed one.
  // A completion of the last syllable leads (TailCompletion): the old first candidate follows it, second.
  if (!keep && completion_led) {
    auto before = original.menu->GetCandidateAt(0);
    auto after = menu->GetCandidateAt(0);
    auto second = menu->GetCandidateAt(1);
    keep = before && after && second && after->type() == "cyime_omission" && second->text() == before->text();
  }
  if (!keep && sentences) {
    auto before = original.menu->GetCandidateAt(0);
    auto after = menu->GetCandidateAt(0);
    keep = before && after && before->text() != after->text();
    // A learned phrase of the whole input keeps the first place and the sentence follows it (ScriptTranslation::
    // Evaluate, 2026-11-26), so there the sentence made in this refresh is the second candidate.
    if (!keep && before && after && Candidate::GetGenuineCandidate(after)->type() == "user_phrase") {
      auto second_before = original.menu->GetCandidateAt(1);
      auto second = menu->GetCandidateAt(1);
      keep = second && Candidate::GetGenuineCandidate(second)->type() == "sentence" && second->end() == after->end() &&
             (!second_before || second_before->text() != second->text());
    }
    if (!keep) {
      for (size_t i = 1; i < 5; ++i) {
        auto b_i = original.menu->GetCandidateAt(i);
        auto a_i = menu->GetCandidateAt(i);
        if (a_i && Candidate::GetGenuineCandidate(a_i)->type() == "sentence" &&
            (!b_i || b_i->text() != a_i->text() || b_i->end() != a_i->end())) {
          keep = true;
          break;
        }
      }
    }
  }
  if (!keep) put_back();
  return keep;
}

namespace {
// The genuine word or sentence behind a candidate that reads every key left as typed and has a 他/她/它; null otherwise.
an<Phrase> WholeWithPronoun(const Context* context, const an<Candidate>& candidate) {
  const auto phrase = candidate ? As<Phrase>(Candidate::GetGenuineCandidate(candidate)) : nullptr;
  return phrase && candidate->type() != "cyime_omission" && candidate->type() != "cyime_spelling_edit" &&
         phrase->start() == context->composition().back().start && phrase->end() == context->input().size() &&
         phrase->is_exact_match() && phrase->code().size() == HanCharacters(phrase->text()).size() &&
         cyime::PronounAt(phrase->text(), true) != string::npos ? phrase : nullptr;
}

class AsShown : public SimpleCandidate {
 public:
  AsShown(const an<Candidate>& item, const an<Candidate>& like, const string& text)
      : SimpleCandidate(like->type(), like->start(), like->end(), text, like->comment(), like->preedit()), item_(item) {
    set_quality(like->quality());
  }
  an<Candidate> genuine() const override { return item_; }

 private:
  an<Candidate> item_;
};

// A menu that was weighed already with one candidate put before the others; its own copy further down is left out.
class OneBefore : public Translation {
 public:
  OneBefore(const an<Candidate>& one, const an<Menu>& menu) : one_(one), menu_(menu) {}
  bool Next() override {
    if (exhausted()) return false;
    if (one_first_) one_first_ = false; else ++at_;
    Settle();
    return true;
  }
  an<Candidate> Peek() override { return exhausted() ? nullptr : one_first_ ? one_ : menu_->GetCandidateAt(at_); }

 private:
  void Settle() {
    for (auto c = menu_->GetCandidateAt(at_); c && c->text() == one_->text(); c = menu_->GetCandidateAt(at_)) ++at_;
    if (!menu_->GetCandidateAt(at_)) set_exhausted(true);
  }
  an<Candidate> one_;
  an<Menu> menu_;
  bool one_first_ = true;
  size_t at_ = 0;
};
}  // namespace

// After the sentences are weighed: the first one with the 他/她/它 typed here last (PronounToFollow). The menu stays as it
// was made, with that sentence before it: made again it would be without what the pause found.
bool RefinePronoun(rime::Context* context) {
  const auto registered = spelling_policies.find(context);
  if (!context || registered == spelling_policies.end() || !registered->second->ChoosesWords() ||
      context->caret_pos() != context->input().size() || RestStart(context->composition()) == kNoRest ||
      context->composition().back().selected_index != 0 || !context->get_property("cyime_aux").empty() ||
      !context->get_property("cyime_aux_auto").empty()) return false;
  auto& segment = context->composition().back();
  const auto shown = segment.menu && segment.menu->Prepare(2) ? segment.menu->GetCandidateAt(0) : nullptr;
  const auto first = WholeWithPronoun(context, shown);
  if (!first) return false;
  const string text = registered->second->PronounToFollow(first, TextBefore(context), true);
  if (text.empty()) return false;
  const string pronoun = PronounIn(text, true);
  an<Candidate> made = WithPronoun(first, pronoun);
  if (!made) return false;
  // Shown otherwise than the dictionary has it (traditional output, the letters of nine keys): the same around the other
  // character.
  if (shown != first) {
    // The character at the same place: 維他命 is written otherwise there.
    string as_shown = shown->text();
    const string ahead = first->text().substr(0, PronounAt(first->text(), true));
    const auto place = static_cast<size_t>(SafeDistance(ahead.begin(), ahead.end()));
    size_t at = 0;
    for (size_t n = 0; n < place && at < as_shown.size(); ++n)
      do ++at; while (at < as_shown.size() && (static_cast<unsigned char>(as_shown[at]) & 0xC0) == 0x80);
    if (at + pronoun.size() > as_shown.size() || as_shown.compare(at, pronoun.size(), PronounIn(first->text(), true)) != 0 ||
        SafeDistance(as_shown.begin(), as_shown.end()) != SafeDistance(text.begin(), text.end())) return false;
    as_shown.replace(at, pronoun.size(), pronoun);
    made = New<AsShown>(made, shown, as_shown);
  }
  // Not past what the user pinned for these keys, and not what the user deleted.
  const string code = pins::ActiveCode(context);
  if ((!pins::Pinned(code).empty() && pins::PinnedPlace(code, made->text()) != 0) || pins::Blocked(context, made->text()) ||
      pins::Blocked(context, text)) return false;
  auto menu = New<Menu>();
  menu->AddTranslation(New<OneBefore>(made, segment.menu));
  if (!menu->Prepare(2)) return false;
  segment.menu = menu;
  registered->second->SetChosen(text);
  return true;
}

bool RefineWordChoice(rime::Context* context) {
  const auto registered = spelling_policies.find(context);
  if (!context || registered == spelling_policies.end() || !registered->second->ChoosesWords() ||
      context->caret_pos() != context->input().size() || RestStart(context->composition()) == kNoRest ||
      context->input().size() == RestStart(context->composition()) ||
      context->input().size() - RestStart(context->composition()) > 32 || context->composition().back().selected_index != 0) return false;
  // Keys queued from here on stop the second model's reading (T9SecondScores in ChooseWord).
  struct Choosing {
    Choosing() { rime::T9SetChoosingWords(true); }
    ~Choosing() { rime::T9SetChoosingWords(false); }
  } choosing;
  const auto original = context->composition().back();
  if (!original.menu || original.menu->Prepare(2) < 2) return false;
  registered->second->NoteSeen(original.menu.get());
  const auto listed = registered->second->PiecesInMenu();
  const auto put_back = [&] {
    if (!context->composition().empty()) context->composition().back() = original;
    registered->second->SetPiecesInMenu(listed);
  };
  // While a space waits for the first candidate only those that may become it.
  const bool pieces = registered->second->WantsPieces(original.menu.get()) &&
                      (!rime::T9RefinementAwaited() || registered->second->ChoosesPieces(original.menu.get()));
  if (pieces) {
    const T9PiecesWanted wanted;
    context->RefreshNonConfirmedComposition();
  }
  CandidatePolicy::Choice choice;
  string word = registered->second->ChooseWord(original.menu.get(), pieces && registered->second->ChoosesPieces(original.menu.get()),
                                               &choice);
  if (word.empty() && choice.open) {
    const auto first = WholeWithPronoun(context, original.menu->GetCandidateAt(0));
    // Whole sentences: RefinePronoun, when they are weighed.
    if (first) word = registered->second->PronounToFollow(first, TextBefore(context), false);
  }
  if (word.empty()) {
    if (pieces && !context->composition().empty()) {
      // The menu made with the pieces, when it lists some (ListPieces) and leads with the same. What the look-up of slips
      // adds comes after this step; a menu that has the pieces already went through both.
      const auto menu = context->composition().back().menu;
      const auto first = menu && menu->Prepare(1) ? menu->GetCandidateAt(0) : nullptr;
      if (first && first->text() == original.menu->GetCandidateAt(0)->text() && registered->second->ListsPieces(menu.get()) &&
          !registered->second->ListsPieces(original.menu.get())) return true;
      put_back();
    }
    return false;
  }
  registered->second->SetChosen(word, choice.line, choice.made_from, choice.extra);
  if (context->RefreshNonConfirmedComposition() && !context->composition().empty()) {
    const auto menu = context->composition().back().menu;
    const auto first = menu && menu->Prepare(1) ? menu->GetCandidateAt(0) : nullptr;
    if (first && Candidate::GetGenuineCandidate(first)->text() == word) return true;
  }
  // A later rule kept another word first: the menu the user saw stays.
  registered->second->SetChosen({});
  put_back();
  return false;
}

void DropWordChoice(rime::Context* context) {
  const auto registered = spelling_policies.find(context);
  if (registered == spelling_policies.end()) return;
  registered->second->SetChosen({});
  registered->second->DropSeen();
}

void InitializeCandidatePolicy(const std::string& user_dir, const std::string& shared_dir) {
  hidden.clear();
  std::string line;
  hidden_path = user_dir + "/cyime-hidden-candidates.txt";
  LoadEnglishWeights(shared_dir + "/cyime_english_weights.txt");
  std::ifstream preferences(hidden_path);
  while (std::getline(preferences, line)) if (!line.empty()) hidden.insert(line);
  Registry::instance().Register("cyime_candidate_policy", new Component<CandidatePolicy>());
  cyime::RegisterMixedInput();
  pins::Initialize(user_dir);
}

bool HideCandidate(const std::string& text) {
  if (text.empty() || text.find_first_of("\r\n") != std::string::npos) return false;
  auto next = hidden; next.insert(text); return StoreHidden(next);
}
bool RestoreCandidate(const std::string& text) {
  auto next = hidden; next.erase(text); return StoreHidden(next);
}
std::vector<std::string> HiddenCandidates() {
  return std::vector<std::string>(hidden.begin(), hidden.end());
}
}
