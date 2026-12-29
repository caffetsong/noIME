// CyIME settings and shared resources of one script translation: the nine-key joint decoder,
// the 26-key sentence rescoring and CyLM. ScriptTranslation derives from this struct, so the
// decoder code reads these members by their own names (cmake/T9PhraseBeforeSentence.cmake).
#ifndef CYIME_T9_SCRIPT_OPTIONS_H_
#define CYIME_T9_SCRIPT_OPTIONS_H_

#include <cstddef>
#include <cstdint>
#include <memory>
#include <set>
#include <unordered_map>
#include <utility>
#include <vector>

#include <cylm.h>
#include <rime/common.h>
#include <rime/dict/vocabulary.h>

class T9NgramModel;

namespace rime {

class Config;
class Context;
class Dictionary;
class Grammar;
class GramDb;

struct T9ScriptOptions {
  T9ScriptOptions();
  ~T9ScriptOptions();
  // Reads t9/*, cylm/* and the app's context properties; called once per translation.
  void LoadT9Options(Config* config, Context* context);

  bool t9_joint_ = false;
  bool t9_sentence_rescore_ = false;
  bool cylm_long_alternative_ = false;
  // t9/rescore_keys_per_syllable: double pinyin counts syllables by keys (2) for the rescoring's gate.
  size_t t9_rescore_keys_per_syllable_ = 0;
  using T9Readings = std::unordered_map<string, vector<std::pair<string, double>>>;
  std::shared_ptr<const T9Readings> t9_readings_;
  bool t9_decoded_cache_ = true;
  size_t t9_source_budget_ = 128;
  size_t t9_pool_budget_ = 64;
  size_t t9_dictionary_beam_ = 16;
  size_t t9_sentence_beam_ = 24;
  size_t t9_result_budget_ = 12;
  size_t t9_display_sentences_ = 0;
  // t9/display_sentence_margin (nine keys; ln units for each character of the first sentence, 0: no limit): the
  // further sentences of t9/display_sentences are listed only within this of the first (大孩子和 under 大概一个).
  double t9_display_sentence_margin_ = 0.0;
  double t9_spelling_penalty_ = 5.0;
  double t9_word_penalty_ = 8.0;
  // t9/tail_completion_weight (ln units, 0 = off): words ending in a syllable the last typed digits only begin.
  double t9_tail_completion_weight_ = 0;
  size_t t9_whole_input_phrases_ = 0;
  // t9/shorthand_word, t9/shorthand_tail (ln units; word < 0: off): T9ShorthandSentences.
  double t9_shorthand_word_ = -1, t9_shorthand_tail_ = 3;
  // t9/shorthand_rival: what a word by its initials pays besides where its keys are also a syllable typed in full.
  double t9_shorthand_rival_ = 0;
  bool t9_prefer_user_entries_ = false;
  double t9_correction_penalty_ = -4.605170185988091;  // log(0.01): Rime's corrected-syllable credibility
  // t9/fuzzy_initial_penalty (ln units, 0 = off): what a word pays in the nine-key sentence for each key read as the
  // initial of a 模糊音 spelling (T9FuzzyInitials in t9_joint_decoder.cc).
  double t9_fuzzy_initial_penalty_ = 0;
  // t9/erhua_alone_cost (ln units, 0 = off): what 事儿 typed shir (one syllable for two
  // characters) pays when it is the whole input. On nine keys the same keys are as often a common word whose last
  // syllable was typed by its initial (7447: 视频 shi p, 9267: 晚上 wan s), and those pay t9/spelling_penalty for it.
  // Inside a sentence nothing is paid.
  double t9_erhua_alone_cost_ = 0;
  double t9_sentence_weight_ = 0.25;
  double t9_sentence_margin_ = 4.605170185988091;  // ln(100) default; configurable via t9/sentence_margin
  double t9_sentence_skip_margin_ = 0.0;           // configurable via t9/sentence_skip_margin (confidence gate tau; 0 = off)
  int t9_sentence_min_syllables_ = 10;             // configurable via t9/sentence_min_syllables
  int t9_sentence_max_candidates_ = 12;            // configurable via t9/sentence_max_candidates
  bool t9_sentence_reorder_all_ = false;           // configurable via t9/sentence_reorder_all
  bool t9_sentence_use_context_ = false;           // configurable via t9/sentence_use_context
  string t9_sentence_model_;
  an<GramDb> t9_gram_db_;
  the<Grammar> t9_grammar_;
  std::shared_ptr<const T9NgramModel> t9_ngram_;
  double t9_ngram_user_weight_ = 0.05;
  // t9/ngram_user_input_weight: share of recent picks among the spelled-out words that cover the whole input.
  double t9_ngram_user_input_weight_ = 0;
  // t9/learned_evidence_prior, t9/learned_evidence_share (librime-t9/src/learned_evidence.h): with a prior above 0 a
  // learned word's picks are in its weight as evidence, and the word model's score of a learned word takes this share
  // of what they added (DictEntry::evidence_bonus) in place of the user layer above.
  double t9_learned_evidence_prior_ = 0;
  double t9_learned_evidence_share_ = 0.5;
  // t9/learned_code_prior: what the decoded sentences and words of the whole input are worth in picks when a learned
  // word reads all the keys (nine keys; LearnedKeysScore). The user dictionary reads the same setting for the words
  // of one reading.
  double t9_learned_code_prior_ = 0;
  double t9_ngram_dictionary_prior_ = 0;
  bool t9_ngram_sentence_start_ = false;
  // t9/whole_word_weight_margin (ln units, 0 = off): when the first sentence is one dictionary word spelling the whole
  // input, a word of the same input whose dictionary weight is higher by more than this comes first (744468: 时候
  // over 事后). 2026-11-25 他：「你直接改词权」.
  double t9_whole_word_weight_margin_ = 0;
  // t9/whole_word_pieces_margin (ln units, 0 = off): the same where the first sentence is no word but shorter ones put
  // together (赵丽 for 942654, 着急): the word comes first when its dictionary weight is above the score of the pieces
  // by this much and the model hardly prefers the pieces.
  double t9_whole_word_pieces_margin_ = 0;
  // t9/whole_word_alone_margin (ln units, absent = off): the same for single characters put together (开哥 for 52443,
  // 来个) typed with no text before them: the word comes first when the model has it more often by this much anywhere in a
  // text, not only at the start of one, and its dictionary weight is above the score of the pieces.
  double t9_whole_word_alone_margin_ = -100;
  // t9/whole_word_sum_margin (ln units, 0 = off): the same where both are words of the model and the dictionary's lead
  // is below t9/whole_word_weight_margin: the leads of the dictionary and of the model are added up (想法 over 长大).
  double t9_whole_word_sum_margin_ = 0;
  double t9_ngram_eos_weight_ = 0;
  // t9/pause_eos_weight: after a pause (T9RefiningSentences: the person stopped typing, the input is most likely
  // all there) every whole-input sentence also gets this weight of ln P(</s> | last two words). While typing the
  // input may go on, so t9/ngram_eos_weight stays 0 there; at a pause a sentence that reads well only as the start
  // of a longer one loses to one that ends there. 2026-12-14 (他：纠错、打字不如百度), typo-correction-1214 set,
  // held-out 300 long sentences typed right, first candidate: 14 keys +2/-0, 26 keys +3/-0, double pinyin +3/-0,
  // nine keys unchanged (the pause pass there runs only when the neural rerank was asked for, 4+ syllables).
  double t9_pause_eos_weight_ = 0;
  // Sentence-final particles (t9/final_particles: 吗, 呢, 吧…) and t9/particle_eos_weight: when one of
  // the first whole-input sentences ends with such a particle, every finished sentence is ordered with
  // that weight of ln P(</s> | last words), so 我们吗 beats 我们那 and 礼貌吗 beats 礼貌嘛 at the end of
  // input, while input that cannot end in a particle keeps t9/ngram_eos_weight.
  std::shared_ptr<const std::set<string>> t9_final_particles_;
  double t9_particle_eos_weight_ = 0;
  bool t9_particle_bigram_after_start_ = false;
  double t9_particle_alternative_margin_ = 0;
  // t9/single_key_initial_margin (ln units): when one key alone (2–9) decodes to a complete vowel (额, 啊, 哦)
  // first, a character it starts as an initial (的 for 3) comes first instead if its corpus frequency is at
  // least that much higher; the vowel stays second. 0 keeps the decoder order.
  double t9_single_key_initial_margin_ = 0;
  // t9/ngram_typo_bigrams ("觉 的"): word pairs whose corpus count is mostly a misspelling (觉的 for 觉得).
  // The pair is scored as if never seen, from the second word's lower-order probability.
  std::shared_ptr<const std::vector<std::pair<int32_t, int32_t>>> t9_ngram_typo_bigrams_;  // T9NgramModel::Pairs
  // 14-key: see T9PreferMergedTailWord (t9_sentence_rescore.h); 0 keeps the typed letters' sentence first.
  double t9_merged_tail_word_margin_ = 0;
  // t9/rescore_rime_weight: how much Rime's own sentence weight counts next to the word model when the
  // 26-key rescoring picks a sentence (0: the word model alone, as before).
  double t9_rescore_rime_weight_ = 0;
  // t9/tail_correction_margin: see T9RescoreSentences; 0 keeps a slip in the last syllable behind the typed reading.
  double t9_tail_correction_margin_ = 0;
  // t9/slip_correction_margin: see T9RescoreSentences; 0 keeps a typed reading that reads in full before every
  // corrected sentence.
  double t9_slip_correction_margin_ = 0;
  // t9/touch_joint_weight (26 and 14 keys, with touch points, after a pause; 0 = off): the joint decoder also reads the
  // taps through slips, and those sentences are weighed against the typed one by the engine's score + the sentence
  // model's - this weight for each nat the touch points say against a reading - t9/touch_joint_slip for each slip.
  // A reading leads when it is better by t9/touch_joint_margin, or by t9/touch_joint_read_margin where the letters as
  // typed read in full; the keyboard's correction strength is added to both. See T9RescoreSentences.
  double t9_touch_joint_weight_ = 0;
  double t9_touch_joint_slip_ = 4.0;
  double t9_touch_joint_margin_ = 5.7;
  double t9_touch_joint_read_margin_ = 21.7;
  // t9/touch_joint_without_points: also with a keyboard that tells no points (a physical one): every neighbour of a key
  // then costs ln 100.
  bool t9_touch_joint_without_points_ = false;
  // translator/cyime_user_fuzzy: the user turned 模糊音 on (SpellingPatches.kt writes it). The fuzz/ rules of the schemas
  // themselves (14 keys: ou left out as o) make the same kind of spelling, and what is said of 模糊音 is not meant for them.
  bool t9_user_fuzzy_ = false;
  // t9/search_lines (after a pause; 0 = off): the word model and the sentence model look for the sentence together, from
  // the first key to the last, this many beginnings kept at every place, out of t9/search_tried that the word model
  // offers there. Without it the sentence model only chooses among sentences the word model finished alone: a sentence
  // that is best for the two together was often dropped halfway. See T9DecodeJoint.
  int t9_search_lines_ = 0;
  int t9_search_tried_ = 16;
  // t9/search_beside: how many of the word model's own sentences the sentence model still reads beside the ones found
  // that way, in place of t9/sentence_max_candidates. They are read for what follows the first sentence, and in case.
  int t9_search_beside_ = 8;
  // t9/slip_whole_words (14 keys): the best corrected dictionary word for all the keys joins the sentences, so the
  // slip rule above weighs it against the typed choice too (TAUDAJE: 太大了 against 太大可). See ScriptTranslation.
  bool t9_slip_whole_words_ = false;
  // t9/initials_choices: for input typed as initials only, how many leading candidates are chosen by the same
  // computed score as full sentences (word model + rescore_rime_weight of Rime's weight). 0: dictionary order.
  int t9_initials_choices_ = 0;
  // t9/initials_lead_margin (ln units): see T9RescoreSentences; how much higher a score must be to take the first
  // place from the dictionary's first word with these initials.
  double t9_initials_lead_margin_ = 0.0;
  // t9/near_homophone_penalty (ln units): what a sentence pays for each word that is only the second dictionary
  // word of its letters (translator/sentence_near_homophone_margin lets those in). See T9RescoreSentences.
  double t9_near_homophone_penalty_ = 0.0;
  // t9/menu_sentences (26 keys, t9/sentence_rescore): how many whole sentences lead the menu, in the order of the
  // computed score. 1: the chosen one alone, as before.
  int t9_menu_sentences_ = 1;
  // t9/menu_sentence_margin (ln units): a sentence that lost is listed only when its score is within this of the
  // best one (0: no limit). Keeps out the readings nobody means (尼上课了嘛 under 你上课了嘛).
  double t9_menu_sentence_margin_ = 0.0;
  // t9/menu_sentence_chars: the first sentence and the typed sentences listed behind it take about this many
  // characters of the candidate bar together (menu_likelihood.h MoreSentences; 0: t9/menu_sentences alone decides).
  int t9_menu_sentence_chars_ = 0;
  // t9/menu_prefixes: after the whole sentences, the first sentence cut at its word boundaries, longest first, at
  // most this many (0: none, as before). Picking one keeps the words that were right; the rest is made again.
  int t9_menu_prefixes_ = 0;
  // t9/model_sentences (letters with t9/sentence_rescore; 2026-11-23): Rime's n-best is made from the first
  // dictionary word of every span, so the sentence the word model would choose is often not among it. With this many
  // (> 0) the joint decoder also builds sentences with the word model, and those typed out in full are compared with
  // the typed choice (T9RescoreSentences, `built`). 0: none, as before. The decoder reads its own t9/* settings
  // (source_budget … ngram_dictionary_prior, reading_table); t9/joint_decoder stays false.
  int t9_model_sentences_ = 0;
  // t9/model_sentences_on_pause: the decoder's run costs as much as the whole key (14 keys: every tenth key took
  // 16 ms instead of 7), so with this on it runs only in the refresh after a pause (RefineOmission sets
  // T9SetRefiningSentences, as the nine-key refinement does) and no key waits for it.
  bool t9_model_sentences_on_pause_ = false;
  // t9/model_sentences_rime_weight: a sentence built with the word model is made of more and shorter words than
  // the typed choice, and on the word model alone it leads too often where t9/rescore_rime_weight is 0 (14 keys): a
  // word the dictionary holds and the model does not know loses to common words of the same keys. When a built
  // sentence is compared with the typed choice, this share of Rime's own sentence weight is added on both sides. The
  // choice among the typed sentences does not use it.
  double t9_model_sentences_rime_weight_ = 0.0;
  // t9/model_sentences_fuzzy_penalty (ln units, 2026-11-24): built sentences with syllables read only through a fuzzy
  // spelling (模糊音, the user's fuzz/ rules) join too, on places of their own, and pay this for each such syllable.
  // Negative (unset): they do not join, as before. 14 keys with fuzzy pinyin on: a sentence with an accent typo (lao
  // typed nao) was never rebuilt by the word model after a pause.
  double t9_model_sentences_fuzzy_penalty_ = -1.0;
  // t9/final_g_word_margin (ln units): a dictionary word that reads the whole input with the final g added
  // (translator/cyime_final_g_correction; yianzhuan: 已安装) leads the sentence of the typed letters (一按转) when the
  // word model finds its text more likely by more than this; 0 keeps the typed sentence first. Uses
  // T9PreferMergedTailWord.
  double t9_final_g_word_margin_ = 0;
  bool t9_ngram_merge_segmentations_ = false;
  string t9_left_context_;
  string t9_rail_choice_;  // readings chosen on the nine-key rail, qing'bang (t9_rail_choice.h)
  // t9/context_weight: share of the committed text's say in T9RescoreSentences (letter layouts; 0 = off).
  double t9_context_weight_ = 0;
  string t9_neighbors_;
  // Where the finger came down near the border of another key (translator/cyime_touch_border, cyime_touch): "place:key
  // cost" of each such tap. Part of the decoded results' key: the same digits read otherwise with other taps.
  vector<std::pair<size_t, string>> t9_border_taps_;
  // t9/border_slip_margin (ln units): how much more the sentence model must gain by a sentence read through such a tap
  // than by one read as typed, when a sentence read as typed leads.
  double t9_border_slip_margin_ = 8.0;
  // t9/border_slip_ahead: the same where the decoder's own scores already put the corrected sentence first.
  double t9_border_slip_ahead_ = 0.0;
  // translator/cyime_touch_border_on_pause (nine keys, 2026-12-25): where the keys rest, every tap that says another key
  // was not out of the question is read as that key too, several in a sentence, and the word model and the sentence
  // model look for the sentence through them together (T9DecodeJoint). Such taps, as t9_border_taps_:
  vector<std::pair<size_t, string>> t9_pause_taps_;
  // What a word read through slips pays there: t9/pause_slip_charge + t9/pause_slip_weight for each nat the taps say
  // against it (ln units of the two models' sum, which is why a nat of the finger's counts more than one). The sentence
  // leads when it is better than the one the keys spell by t9/pause_slip_margin, or by t9/pause_slip_cut_margin where
  // they spell none in full.
  double t9_pause_slip_charge_ = 5.5;
  double t9_pause_slip_weight_ = 3.0;
  double t9_pause_slip_margin_ = 6.0;
  double t9_pause_slip_cut_margin_ = 2.0;
  // A sentence with a key left out, one too many or two in the wrong order (translator/cyime_pause_edit_cost) pays
  // t9/pause_edit_doubt more for each unit (ln, a syllable) by which the best one without reads better than
  // t9/pause_edit_reads.
  double t9_pause_swap_cost_ = 0.0;  // translator/cyime_pause_swap_cost, or cyime_pause_edit_cost without it
  double t9_pause_edit_reads_ = -14.0;
  double t9_pause_edit_doubt_ = 1.0;
  size_t t9_more_sentences_min_keys_ = 0;
  bool t9_cache_with_correction_ = false;
  std::shared_ptr<CylmModel> t9_cylm_;

  // A file of the deployed set in use (reading table, word pairs, sentence tails: RimePaths.active), never of the
  // files being edited. Models are the user's downloads and go through T9ResolveOnce.
  static string T9DeployedPath(const string& file);
  // Resource paths resolved once per type and name. Resolving stats files in the user and shared
  // data directories, and the translation reading this config is rebuilt on every key. Resolved again after
  // T9NgramModel::ForgetOpened (the model files changed in the settings).
  static string T9ResolveOnce(const char* type_name, const char* suffix, const string& name);
  // Loaded once per file and kept: a translation (and this member) is rebuilt on every key, so a
  // weak cache reread the file per key. Lines are text<TAB>spelling<TAB>ln share.
  static std::shared_ptr<const T9Readings> T9LoadReadings(const string& path);
  // Syllable text -> id of a dictionary's syllabary (CyLM returns pinyin as text), built once per dictionary.
  static const std::unordered_map<string, SyllableId>& T9SyllableIds(Dictionary* dict);
  // One CyLM model per set of files for the process (memory-mapped); a failed open is remembered too.
  static std::shared_ptr<CylmModel> T9CylmOpen(const string& lexicon, const string& model, const string& model2,
                                               const string& reranker, const string& vocab, const string& params,
                                               const string& prefer, const string& adapt);
};

}  // namespace rime

#endif  // CYIME_T9_SCRIPT_OPTIONS_H_
