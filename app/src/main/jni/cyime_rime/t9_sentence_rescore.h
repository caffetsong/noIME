// 26-key sentence choice (t9/sentence_rescore): Rime makes translator/max_sentences sentences as usual
// and the word model only picks which one comes first (pinyin26-word-model-20261018.md).
#ifndef CYIME_T9_SENTENCE_RESCORE_H_
#define CYIME_T9_SENTENCE_RESCORE_H_

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <limits>
#include <map>

#include <rime/common.h>
#include <rime/dict/vocabulary.h>
#include <rime/gear/poet.h>

#include <learned_context.h>
#include <t9_sentence_scorer.h>

#include "t9_script_query.h"

class T9NgramModel;

namespace rime {

class Sentence;

// What the user's own characters after characters (learned_characters.h) weigh in the sentence model's score.
// Half (2026-12-24): in full, a word taught in three sentences took over sentences that mean the other word of the
// same keys (吃嘛 typed once, 你吃吗 came out 你吃嘛; nine keys: 4 of 240 such sentences lost, 1 won, and the learning
// gate stops that). At half none is lost on any keyboard and most of the gain stays: sentences never typed that come
// out right after three taught ones, of 273, without / half / full: 26 keys 94 / 113 / 118, 14 keys 80 / 93 / 99,
// nine keys 84 / 93 / 101 (three quarters on nine keys: 97, 3 lost).
constexpr double kT9LearnedCharactersShare = 0.5;
inline double T9LearnedCharactersShare() {
#if defined(CYIME_T9_WORK_COUNTERS)
  // Host comparisons only: CYIME_LEARNED_CHARACTERS=0 is the engine without them.
  static const double share = [] {
    const char* v = std::getenv("CYIME_LEARNED_CHARACTERS");
    return v ? std::atof(v) : kT9LearnedCharactersShare;
  }();
  return share;
#else
  return kT9LearnedCharactersShare;
#endif
}

// Adds it to the sentence model's `scores` of `texts`, which stand after `before` (Translator::LearnedBefore). Wherever
// that model compares sentences after a pause: left out of one, a sentence that leads thanks to it would lose there.
inline void T9AddLearnedCharacters(const cyime::LearnedContext* learned, const string& before, const vector<string>& texts,
                                   vector<double>* scores) {
  if (!learned || learned->empty() || scores->size() != texts.size()) return;
  // Just deleted here (T9SetTextRemoved): what its going in taught a moment ago does not speak for it.
  const string removed = T9TextRemovedAt(before);
  for (size_t i = 0; i < texts.size(); ++i) {
    const double gain = T9LearnedCharactersShare() * learned->CharacterGain(before, texts[i]);
    (*scores)[i] += T9BeginsWith(texts[i], removed) ? std::min(gain, 0.0) : gain;
  }
}

// What keeps the second model (T9ChooseWithSecond) from undoing what the user taught, where a pause chooses among
// whole sentences (nine keys: t9_joint_decoder.cc; the letter layouts: t9_sentence_rescore.cc). `gains`, `win`: as
// T9ChooseWithSecond takes them; `components(j)`: the words of `texts[j]`. Sets `learned` (that model is not asked) and
// takes out of `gains` the sentences it must not choose (2026-12-25):
//  - a sentence of the best few with a word the user dictionary has (committed, or with evidence) that not all of them
//    have: what they differ by is the user's (a word they all have, 我们 typed every day, says nothing of which is meant);
//  - a sentence whose words that not all of the best few have the user typed less of (LearnedContext::TypedAnywhere)
//    than of today's choice's, by more than kT9SecondTypedEdge: 景点 typed, 经典 never.
// Before, any word the user dictionary had kept the second model out of the sentence, and every word taken as it
// stood once is there: after a few days of use it was hardly ever asked on the letter layouts. Host engine, 34 MB
// rerank, six topics of 1000 sentences typed in order with learning on and mistakes corrected by hand (Sentence Eval
// 51683257786), first choice right, without the second model / before / now: 14 keys 4746 / 4760 / 4802, full pinyin
// 5158 / 5168 / 5188, 小鹤 5162 / 5172 / 5194, nine keys 4640 / 4748 / 4768; after that, 1800 sentences of other topics
// not learned: 1407 / 1408 / 1426, 1502 / 1500 / 1510, 1505 / 1502 / 1512, 1325 / 1357 / 1362; 1380 everyday
// sentences: 1250 / 1253 / 1262, 1306 / 1315 / 1320, 1306 / 1315 / 1326, 1177 / 1175 / 1173. A new install has no
// such words: not one sentence changes. Tried: no hold at all (14 keys 4832, but 景点 → 经典 again after it was taught,
// 57 times against 15); words picked by hand only (choices >= 0.5: 4808); what the user's characters add
// (learned_characters.h) as the hold: no change. Host comparisons: CYIME_SECOND_LEARNED 0 (before), 3 (the first hold
// only), 8 (the second only: 14 keys 4851, but 景点 → 经典 20 times and 1245 of the everyday ones).
constexpr int kT9SecondLearned = 7;
constexpr double kT9SecondTypedEdge = 0.25;
inline int T9SecondLearnedMode() {
#if defined(CYIME_T9_WORK_COUNTERS)
  static const int mode = [] { const char* v = std::getenv("CYIME_SECOND_LEARNED"); return v ? std::atoi(v) : kT9SecondLearned; }();
  return mode;
#else
  return kT9SecondLearned;
#endif
}
template <class Components>
void T9KeepLearnedFromSecond(const cyime::LearnedContext* learned_context, const vector<string>& texts, size_t win,
                             Components components, vector<double>* gains, vector<char>* learned,
                             const string& removed = string(), bool legacy_learned_out = false) {
  // A sentence just deleted here (T9SetTextRemoved): the user does not hold on to it.
  const int mode = T9SecondLearnedMode();
  // Graded protection (P0-1): a single accidental commit_count > 0 does not grant absolute veto over Second Opinion;
  // only repeated user choices (choices >= 3.0) or legacy schemas without evidence tracking are protected.
  const auto user_has = [legacy_learned_out](const DictEntry& word) {
    return (legacy_learned_out && word.commit_count > 0) || word.choices >= 3.0;
  };
  if (mode == 0) {
    for (size_t j = 0; j < texts.size(); ++j)
      if (!T9BeginsWith(texts[j], removed))
        for (const auto& word : components(j))
          if (user_has(word)) (*learned)[j] = 1;
    return;
  }
  if (win >= texts.size()) return;
  if ((mode == 7 || mode == 8) && learned_context && !learned_context->empty()) {
    const auto first = T9SecondNear(*gains, win);
    std::map<string, double> seen;  // TypedAnywhere walks every place: once a word
    const auto typed = [&](size_t j) {
      double sum = 0;
      if (T9BeginsWith(texts[j], removed)) return sum;
      for (const auto& word : components(j))
        if (std::any_of(first.begin(), first.end(), [&](size_t k) { return texts[k].find(word.text) == string::npos; })) {
          auto it = seen.find(word.text);
          if (it == seen.end()) it = seen.emplace(word.text, learned_context->TypedAnywhere(word.text)).first;
          sum += it->second;
        }
      return sum;
    };
    const double own = typed(win);
    // Those that come in among the best few for one taken out are looked at too.
    for (bool again = own > 0; again;) {
      again = false;
      for (const size_t j : T9SecondNear(*gains, win))
        if (j != win && !T9BeginsWith(texts[j], removed) && typed(j) < own - kT9SecondTypedEdge) {
          (*gains)[j] = std::numeric_limits<double>::quiet_NaN();
          again = true;
        }
    }
  }
  if (mode == 8) return;
  const auto near = T9SecondNear(*gains, win);
  for (const size_t j : near)
    for (const auto& word : components(j))
      if (user_has(word) && !T9BeginsWith(texts[j], removed) &&
          std::any_of(near.begin(), near.end(), [&](size_t k) { return texts[k].find(word.text) == string::npos; }))
        (*learned)[j] = 1;
}

// Leaves one sentence in `sentences`: the word model's choice among Rime's n-best made without
// corrected words, followed by Rime's best when that one is a correction. `sentence_graph` is the
// word graph the n-best came from; without it no second n-best is made. `keys_per_syllable`
// (t9/rescore_keys_per_syllable) counts syllables by keys for double pinyin, whose keys say nothing
// about vowels; 0 counts the vowel groups of pinyin letters. `rime_weight` (t9/rescore_rime_weight) adds that
// share of Rime's own sentence weight to the word model's score, so the model overrules Rime's order only by a
// clear margin (youfaxyigewenti: Rime ranks 又发现一个问题 first, the model alone took 有发现一个问题).
// `tail_correction_margin` (t9/tail_correction_margin): a sentence corrected only in its last word of three letters
// or more leads when the typed letters do not read in full and it beats the typed choice by this margin (0: off).
// `slip_margin` (t9/slip_correction_margin): a corrected sentence leads a typed one that reads in full when it
// beats it by this margin for every corrected syllable (0: off).
// `slip_only` (t9/slip_whole_words, 14 keys): a corrected sentence leads only by `slip_margin`; the stray-initials
// rule below, which lets the best corrected sentence lead without any margin, is off (a key covers two letters, so
// nearly every key sequence has stray initials: 刚准确 led by 当众侮辱).
// `initials_choices` (t9/initials_choices): input typed as initials only (wmjs) used to keep the dictionary's order and
// made no sentence when a dictionary word had those initials, so a common combination the dictionary lacks or counts
// low (我们就是, 需要多久) never led. With a count above 0 the n-best (whole words and sentences alike) is ordered by
// the same score as full sentences and that many lead the menu.
// `initials_margin` (t9/initials_lead_margin): the first choice of the old order (`initials_first`, the dictionary's
// first word with these initials; Rime's first sentence when empty) stays first unless another candidate beats it by
// this margin (0: the highest score always leads).
// `runners_up` (t9/menu_sentences): the typed sentences in the order of the computed score, best first (Rime's own
// order and weights without the word model), each with how far its score is below the best one (ln units), for a
// menu that lists more than one. The caller leaves out what it already lists.
// `built` (t9/model_sentences): whole sentences the caller built with the word model, typed out in full. The best
// of them leads when its score beats the typed choice's, and the typed choice follows it. `built_rime_weight`
// (t9/model_sentences_rime_weight) adds that share of Rime's own sentence weight to both sides of this comparison
// only.
// `stray_decided`: set when the typed letters hold stray initials and the corrected sentence was weighed against the
// typed choice by t9/stray_correction_margin (whichever leads), so the caller does not put Rime's best first again.
// `built_fuzzy` (beside `built`, t9/model_sentences_fuzzy_penalty): the syllables of each built sentence read only
// through a fuzzy spelling; each costs `fuzzy_penalty`. When such a sentence leads, the one that leads without them
// follows it, before the typed choice.
// `left_context` ("\x1e" + committed text, empty = unknown) and `context_weight` (t9/context_weight, 0 = off): the
// score of a sentence moves that share of the way from its score alone to its score after the committed text.
// T9InitialsOnly: every letter of `input` is a consonant (no key of it can be a whole syllable of pinyin letters).
struct T9KvRescoreOptions {
  string model;
  double weight = 2.05;
  double margin = 4.605170185988091;
  double skip_margin = 0.0;
  int min_syllables = 5;
  int max_candidates = 16;
  bool use_context = false;
  // t9/touch_joint_*: see T9ScriptOptions. A weight of 0 leaves corrected sentences to the other rules.
  double touch_weight = 0.0;
  double touch_slip = 0.0;
  double touch_margin = 0.0;
  double touch_read_margin = 0.0;
  // 模糊音 turned on by the user (translator/cyime_user_fuzzy), after a pause: a sentence that reads some syllables only through a fuzzy spelling leads the ones that read the
  // letters as typed when both models together find it better by `fuzzy_margin` times `weight`, `fuzzy_slip` paid for each
  // such syllable. Off: the typed reading is always first.
  bool user_fuzzy = false;
  double fuzzy_slip = 1.5;
  double fuzzy_margin = 3.0;
};

bool T9InitialsOnly(const string& input);

// Whether `other` still has every learned word of `led` that the word model does not know (a name: 徐梓菡). The small
// language model finds such a name unlikely wherever it stands and put a common one in its place: a sentence that
// drops one does not go before.
bool T9KeepsLearnedNames(const Sentence& led, const Sentence& other, const T9NgramModel* ngram);

void T9RescoreSentences(const T9ScriptQuery& q, const T9NgramModel* ngram, bool ngram_sentence_start,
                        size_t keys_per_syllable, double rime_weight, double tail_correction_margin,
                        double slip_margin, int initials_choices, double initials_margin,
                        const string& initials_first, double near_penalty, Poet* poet,
                        const WordGraph* sentence_graph, int max_sentences, double cutoff,
                        const an<Sentence>& exact_sentence, const an<Sentence>& rime_best,
                        deque<an<Sentence>>* sentences, bool slip_only = false,
                        vector<std::pair<double, an<Sentence>>>* runners_up = nullptr,
                        const deque<an<Sentence>>* built = nullptr, double built_rime_weight = 0.0,
                        bool* stray_decided = nullptr, const vector<int>* built_fuzzy = nullptr,
                        double fuzzy_penalty = 0.0, const string& left_context = string(),
                        double context_weight = 0.0, const T9KvRescoreOptions* kv_opts = nullptr,
                        double eos_weight = 0.0, const deque<an<Sentence>>* fixes = nullptr,
                        const vector<double>* built_cost = nullptr);
// `built_cost` (beside `built`, t9/shorthand_word): what each built sentence pays for words typed by their initials.
// When such a sentence leads, the one that leads without them follows it.
// `eos_weight` (t9/pause_eos_weight, given only after a pause): every sentence's score also gets that weight of
// ln P(</s> | its last two words), the input being most likely typed to its end then.
// `fixes` (t9/touch_joint_weight, given only after a pause and with touch points): sentences the joint decoder read
// through slips, weighed with the corrected ones of `sentences` against the typed choice.

// 14-key: a whole-input word read through the initial of the final merged key (都是 for DOUA, the A key read
// as s) normally follows the sentence of the typed letters (都啊). With the word model it goes first when its
// text is more likely than that sentence's by more than `margin` (ln units; t9/merged_tail_word_margin), and
// the sentence follows it. `word` is the best such whole-input word.
void T9PreferMergedTailWord(const T9ScriptQuery& q, const T9NgramModel* ngram, double margin,
                            const an<DictEntry>& word, deque<an<Sentence>>* sentences);

}  // namespace rime

#endif  // CYIME_T9_SENTENCE_RESCORE_H_
