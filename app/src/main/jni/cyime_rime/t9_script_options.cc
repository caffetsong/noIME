#include "t9_script_options.h"
#include "t9_cylm_sentence.h"

#include <algorithm>
#include <cstdlib>
#include <fstream>
#include <map>
#include <mutex>

#include <gram_db.h>
#include <octagram.h>
#include <rime/config.h>
#include <rime/context.h>
#include <rime/dict/dictionary.h>
#include <rime/gear/grammar.h>
#include <rime/resource.h>
#include <rime/service.h>
#include <t9_ngram_model.h>
#include <t9_rail_choice.h>
#include <t9_sentence_scorer.h>
#include <text_before.h>

#ifdef __ANDROID__
#include <android/log.h>
#include <malloc.h>
#include <sys/system_properties.h>
#endif

namespace rime {

T9ScriptOptions::T9ScriptOptions() = default;
T9ScriptOptions::~T9ScriptOptions() = default;

namespace {
// The entries of `touch` (NearSearchCorrector::RefreshTouch: "5,412,634;6;?") with a key that costs at most `border`.
vector<std::pair<size_t, string>> T9BorderTaps(const string& touch, double border) {
  vector<std::pair<size_t, string>> taps;
  size_t place = 0;
  for (size_t from = 0; from < touch.size(); ++place) {
    const size_t to = std::min(touch.find(';', from), touch.size());
    string near;
    for (size_t at = touch.find(',', from); at < to;) {
      const size_t next = std::min(touch.find(',', at + 1), to);
      if (next > at + 2 && std::atof(touch.substr(at + 2, next - at - 2).c_str()) / 10.0 <= border)
        near += touch.substr(at, next - at);
      at = next;
    }
    if (!near.empty()) taps.emplace_back(place, near);
    from = to + 1;
  }
  return taps;
}
}  // namespace

namespace {
// t9/person_names: the table of surnames and given names the word model reads with it (person_names.h).
void T9UseNames(Config* config, const T9NgramModel* ngram) {
  string names;
  if (ngram && config->GetString("t9/person_names", &names) && !names.empty())
    ngram->UseNames(T9ScriptOptions::T9DeployedPath(names + ".txt"));
}
}  // namespace

void T9ScriptOptions::LoadT9Options(Config* config, Context* context) {
  // Text before the letters read here: committed before the composition, set by the app (RimeEngine.setT9LeftContext),
  // and the words picked so far, numbers as they are said (text_before.h);
  // `context` is the engine context parameter added by PinyinSyllableSelection.cmake.
  if (context) t9_left_context_ = cyime::TextRead(context);
  if (context) t9_rail_choice_ = context->get_property(cyime::kRailChoice);
  if (context) t9_neighbors_ = context->get_property("cyime_neighbors");
  if (!config) return;
  // 九键打字时纠错 (translator/cyime_merged_neighbor_option) reads a different syllable graph on and off: like the
  // measured key geometry it goes into the decoded cache's key, so sentences decoded before the switch moved are not reused.
  string merged_option;
  if (context && config->GetString("translator/cyime_merged_neighbor_option", &merged_option) && !merged_option.empty())
    t9_neighbors_ += context->get_option(merged_option) ? "\x1f+" : "\x1f-";
  // With the switch on every touch point changes the reading, whatever the schema (an older one has no border).
  double border = 0;
  config->GetDouble("translator/cyime_touch_border", &border);
  if (context && !merged_option.empty() && context->get_option(merged_option)) border = 99.0;
  double on_pause = 0;
  config->GetDouble("translator/cyime_touch_border_on_pause", &on_pause);
  if (context && border > 0) {
    const string touch = context->get_property("cyime_touch");
    if (on_pause > border && context->input().size() >= 8) t9_pause_taps_ = T9BorderTaps(touch, on_pause);
    t9_border_taps_ = T9BorderTaps(touch, border);
  }
  config->GetDouble("t9/pause_slip_charge", &t9_pause_slip_charge_);
  config->GetDouble("t9/pause_slip_weight", &t9_pause_slip_weight_);
  config->GetDouble("t9/pause_slip_margin", &t9_pause_slip_margin_);
  config->GetDouble("t9/pause_slip_cut_margin", &t9_pause_slip_cut_margin_);
  config->GetDouble("translator/cyime_pause_edit_cost", &t9_pause_swap_cost_);
  double swap = 0;
  if (config->GetDouble("translator/cyime_pause_swap_cost", &swap) && swap > 0) t9_pause_swap_cost_ = swap;
  config->GetDouble("t9/pause_edit_reads", &t9_pause_edit_reads_);
  config->GetDouble("t9/pause_edit_doubt", &t9_pause_edit_doubt_);
  config->GetDouble("t9/border_slip_margin", &t9_border_slip_margin_);
  config->GetDouble("t9/border_slip_ahead", &t9_border_slip_ahead_);
  config->GetBool("t9/joint_decoder", &t9_joint_);
  config->GetBool("t9/decoded_cache", &t9_decoded_cache_);
  config->GetBool("t9/sentence_rescore", &t9_sentence_rescore_);
  // Rescoring runs on each key, even when generating extra sentences waits for a pause.
  if (t9_joint_ || t9_sentence_rescore_)
    config->GetDouble("t9/context_weight", &t9_context_weight_);
  {
    // CyLM fills the sentence slot when the schema names its files (cylm/lexicon, cylm/model, optional
    // cylm/model2 and cylm/params). Nothing names them by default, so nothing is loaded.
    // Optional cylm/reranker + cylm/vocab: the ONNX reranker runs inside the same keystroke.
    // Optional cylm/prefer: "P<TAB>D" rows, P moves above its homophone D after ranking (cylm_prefer).
    // Optional cylm/adapt: the user's own trigram counts (cylm_adapt), only in packages for his own devices.
    string lexicon, model, model2, reranker, vocab, params, prefer, adapt, gate, gate_vocab;
    if (config->GetString("cylm/lexicon", &lexicon) && config->GetString("cylm/model", &model) &&
        !lexicon.empty() && !model.empty() && T9CylmEnabled()) {
      config->GetString("cylm/model2", &model2);
      config->GetString("cylm/reranker", &reranker);
      config->GetString("cylm/vocab", &vocab);
      config->GetString("cylm/params", &params);
      config->GetString("cylm/prefer", &prefer);
      config->GetString("cylm/adapt", &adapt);
      config->GetString("cylm/gate", &gate);
      config->GetString("cylm/gate_vocab", &gate_vocab);
      int budget = 0;
      if (config->GetInt("cylm/budget_ms", &budget) && budget > 0) T9CylmSetBudget(budget);
      bool guard = false;
      config->GetBool("cylm/guard_unknown_words", &guard);
      T9CylmSetGuardUnknownWords(guard);
      auto resolve = [](const string& name) { return name.empty() ? string() : T9ResolveOnce("cylm", "", name); };
      t9_cylm_ = T9CylmOpen(resolve(lexicon), resolve(model), resolve(model2),
                            vocab.empty() ? string() : resolve(reranker), resolve(vocab), params, resolve(prefer),
                            resolve(adapt));
      cylm_long_alternative_ = t9_cylm_ && context && !t9_joint_ && context->get_option("cyime_cylm_alternative");
      // A translation is created for every key: start CyLM on it now, so it decodes while Rime makes its own
      // sentence instead of after it.
      // The replace gate loads once per model (T9CylmGate keeps the set); only when the schema names it.
      static std::once_flag gate_once;
      if (t9_cylm_ && !gate.empty())
        std::call_once(gate_once, [&] { T9CylmGate(t9_cylm_.get(), resolve(gate), resolve(gate_vocab)); });
      if (t9_cylm_ && context) T9CylmPrefetch(t9_cylm_.get(), context->input(), t9_left_context_);
      if (t9_cylm_) T9CylmSyncWords(t9_cylm_.get(), Service::instance().deployer().user_data_dir.string());
      // Every commit of this input context teaches CyLM; connected once per context (marked by a property).
      if (t9_cylm_ && context && context->get_property("cyime_cylm_learn").empty()) {
        context->set_property("cyime_cylm_learn", "1");
        auto learner = t9_cylm_;
        // Incognito (the _cyime_incognito option, as Memory::OnCommit) teaches it nothing.
        context->commit_notifier().connect([learner](Context* ctx) {
          if (!ctx->get_option("_cyime_incognito")) T9CylmLearn(learner.get(), ctx->GetCommitText());
        });
      }
    }
  }
  if (t9_sentence_rescore_ && !t9_joint_) {
    // 26-key: Rime makes translator/max_sentences sentences as usual; the word model only picks
    // which one comes first (pinyin26-word-model-20261018.md, 2026-10-20).
    string ngram_model;
    if (config->GetString("t9/ngram_model", &ngram_model) && !ngram_model.empty()) {
      t9_ngram_ = T9NgramModel::Open(T9ResolveOnce("t9_ngram", ".lm", ngram_model));
      if (!t9_ngram_) t9_ngram_ = T9NgramModel::Open(T9ResolveOnce("t9_ngram", ".lm", ngram_model + "_builtin"));
    }
    T9UseNames(config, t9_ngram_.get());
    config->GetBool("t9/ngram_sentence_start", &t9_ngram_sentence_start_);
    config->GetDouble("t9/merged_tail_word_margin", &t9_merged_tail_word_margin_);
    config->GetDouble("t9/rescore_rime_weight", &t9_rescore_rime_weight_);
    config->GetDouble("t9/tail_correction_margin", &t9_tail_correction_margin_);
    config->GetDouble("t9/slip_correction_margin", &t9_slip_correction_margin_);
    config->GetDouble("t9/touch_joint_weight", &t9_touch_joint_weight_);
    config->GetDouble("t9/touch_joint_slip", &t9_touch_joint_slip_);
    config->GetDouble("t9/touch_joint_margin", &t9_touch_joint_margin_);
    config->GetDouble("t9/touch_joint_read_margin", &t9_touch_joint_read_margin_);
    config->GetBool("t9/touch_joint_without_points", &t9_touch_joint_without_points_);
    config->GetBool("translator/cyime_user_fuzzy", &t9_user_fuzzy_);
    config->GetBool("t9/slip_whole_words", &t9_slip_whole_words_);
    config->GetInt("t9/initials_choices", &t9_initials_choices_);
    config->GetDouble("t9/initials_lead_margin", &t9_initials_lead_margin_);
    config->GetDouble("t9/near_homophone_penalty", &t9_near_homophone_penalty_);
    config->GetInt("t9/menu_sentences", &t9_menu_sentences_);
    config->GetDouble("t9/menu_sentence_margin", &t9_menu_sentence_margin_);
    config->GetInt("t9/menu_sentence_chars", &t9_menu_sentence_chars_);
    config->GetInt("t9/menu_prefixes", &t9_menu_prefixes_);
    config->GetInt("t9/model_sentences", &t9_model_sentences_);
    config->GetBool("t9/model_sentences_on_pause", &t9_model_sentences_on_pause_);
    config->GetDouble("t9/model_sentences_rime_weight", &t9_model_sentences_rime_weight_);
    config->GetDouble("t9/model_sentences_fuzzy_penalty", &t9_model_sentences_fuzzy_penalty_);
    config->GetDouble("t9/final_g_word_margin", &t9_final_g_word_margin_);
    config->GetString("t9/sentence_model", &t9_sentence_model_);
    config->GetDouble("t9/sentence_weight", &t9_sentence_weight_);
    config->GetDouble("t9/sentence_margin", &t9_sentence_margin_);
    config->GetDouble("t9/sentence_skip_margin", &t9_sentence_skip_margin_);
    config->GetInt("t9/sentence_min_syllables", &t9_sentence_min_syllables_);
    config->GetInt("t9/sentence_max_candidates", &t9_sentence_max_candidates_);
    config->GetBool("t9/sentence_reorder_all", &t9_sentence_reorder_all_);
    config->GetBool("t9/sentence_use_context", &t9_sentence_use_context_);
    int keys_per_syllable = 0;
    config->GetInt("t9/rescore_keys_per_syllable", &keys_per_syllable);
    t9_rescore_keys_per_syllable_ = static_cast<size_t>(std::max(0, keys_per_syllable));
    // Calibrated double-pinyin prior for the 3.84 MB built-in fallback LM: higher Rime lexical prior prevents
    // pruned trigram sparse backoff from over-splitting 2-key double-pinyin spans before a full tier is downloaded.
    if (t9_ngram_ && t9_ngram_->IsBuiltin() && t9_rescore_keys_per_syllable_ == 2) {
      t9_rescore_rime_weight_ = std::max(t9_rescore_rime_weight_, 0.45);
      if (t9_near_homophone_penalty_ > 0.0) {
        t9_near_homophone_penalty_ = std::min(t9_near_homophone_penalty_, 1.5);
      }
    }
  }
  {
    // t9/reading_table: ln(count / count of the text's main reading) for minority readings
    // (的 di, 了 liao). The word model scores words, not readings, so without this 默默的 beat
    // 默默地 for momodi because 的 is also read di (目的).
    string readings;
    if (config->GetString("t9/reading_table", &readings) && !readings.empty()) {
      t9_readings_ = T9LoadReadings(T9DeployedPath(readings + ".txt"));
    }
  }
  // t9/model_sentences: the joint decoder runs beside the sentence rescoring and needs its settings too. A translation
  // is created for every key and every helper prism, so with t9/model_sentences_on_pause they are read only where the
  // decoder runs, in the refresh after a pause (26 keys: reading them for every translation cost 0.1 ms a key).
  const bool model_sentences = t9_model_sentences_ > 0 && t9_sentence_rescore_ && !t9_joint_ && t9_ngram_;
  if (!model_sentences) t9_model_sentences_ = 0;
  if (t9_joint_ || (model_sentences && (!t9_model_sentences_on_pause_ || T9RefiningSentences()))) {
    auto budget = [&](const char* key, size_t& value, int minimum, int maximum) {
      int configured = static_cast<int>(value);
      config->GetInt(key, &configured);
      value = static_cast<size_t>(std::max(minimum, std::min(maximum, configured)));
    };
    budget("t9/source_budget", t9_source_budget_, 8, 128);
    budget("t9/pool_budget", t9_pool_budget_, 8, 64);
    budget("t9/dictionary_beam", t9_dictionary_beam_, 8, 64);
    budget("t9/sentence_beam", t9_sentence_beam_, 8, 128);
    config->GetInt("t9/search_lines", &t9_search_lines_);
    config->GetInt("t9/search_tried", &t9_search_tried_);
    config->GetInt("t9/search_beside", &t9_search_beside_);
    t9_search_lines_ = std::clamp(t9_search_lines_, 0, 32);
    t9_search_tried_ = std::clamp(t9_search_tried_, std::max(1, t9_search_lines_), 96);
    budget("t9/result_budget", t9_result_budget_, 3, 64);
    int display = static_cast<int>(t9_display_sentences_);
    config->GetInt("t9/display_sentences", &display);
    { int keys = 0; config->GetInt("t9/more_sentences_min_keys", &keys);
      t9_more_sentences_min_keys_ = static_cast<size_t>(std::max(0, keys)); }
    config->GetBool("t9/cache_with_correction", &t9_cache_with_correction_);
    config->GetDouble("t9/display_sentence_margin", &t9_display_sentence_margin_);
    t9_display_sentences_ = static_cast<size_t>(std::max(0, display));
    if (model_sentences) t9_display_sentences_ = static_cast<size_t>(t9_model_sentences_);
    config->GetDouble("t9/spelling_penalty", &t9_spelling_penalty_);
    config->GetDouble("t9/fuzzy_initial_penalty", &t9_fuzzy_initial_penalty_);
    config->GetDouble("t9/erhua_alone_cost", &t9_erhua_alone_cost_);
    config->GetDouble("t9/word_penalty", &t9_word_penalty_);
    config->GetDouble("t9/tail_completion_weight", &t9_tail_completion_weight_);
    config->GetString("t9/sentence_model", &t9_sentence_model_);
    config->GetDouble("t9/sentence_weight", &t9_sentence_weight_);
    config->GetDouble("t9/sentence_margin", &t9_sentence_margin_);
    config->GetDouble("t9/sentence_skip_margin", &t9_sentence_skip_margin_);
    config->GetInt("t9/sentence_min_syllables", &t9_sentence_min_syllables_);
    config->GetInt("t9/sentence_max_candidates", &t9_sentence_max_candidates_);
    config->GetBool("t9/sentence_reorder_all", &t9_sentence_reorder_all_);
    config->GetBool("t9/sentence_use_context", &t9_sentence_use_context_);
    string ngram_model;
    if (!model_sentences && config->GetString("t9/ngram_model", &ngram_model) && !ngram_model.empty()) {
      // Not .bin: Rime cleanup moves *.bin in the user directory to trash.
      t9_ngram_ = T9NgramModel::Open(T9ResolveOnce("t9_ngram", ".lm", ngram_model));
      if (!t9_ngram_) t9_ngram_ = T9NgramModel::Open(T9ResolveOnce("t9_ngram", ".lm", ngram_model + "_builtin"));
      T9UseNames(config, t9_ngram_.get());
    }
    config->GetDouble("t9/ngram_user_weight", &t9_ngram_user_weight_);
    config->GetDouble("t9/ngram_user_input_weight", &t9_ngram_user_input_weight_);
    config->GetDouble("t9/learned_evidence_prior", &t9_learned_evidence_prior_);
    config->GetDouble("t9/learned_evidence_share", &t9_learned_evidence_share_);
    config->GetDouble("t9/learned_code_prior", &t9_learned_code_prior_);
    config->GetDouble("t9/ngram_dictionary_prior", &t9_ngram_dictionary_prior_);
    config->GetDouble("t9/whole_word_weight_margin", &t9_whole_word_weight_margin_);
    config->GetDouble("t9/whole_word_pieces_margin", &t9_whole_word_pieces_margin_);
    config->GetDouble("t9/whole_word_alone_margin", &t9_whole_word_alone_margin_);
    config->GetDouble("t9/whole_word_sum_margin", &t9_whole_word_sum_margin_);
    config->GetBool("t9/ngram_sentence_start", &t9_ngram_sentence_start_);
    config->GetDouble("t9/ngram_eos_weight", &t9_ngram_eos_weight_);
    config->GetDouble("t9/pause_eos_weight", &t9_pause_eos_weight_);
    config->GetDouble("t9/particle_eos_weight", &t9_particle_eos_weight_);
    config->GetBool("t9/particle_bigram_after_start", &t9_particle_bigram_after_start_);
    config->GetDouble("t9/particle_alternative_margin", &t9_particle_alternative_margin_);
    if (auto list = config->GetList("t9/final_particles")) {
      auto particles = std::make_shared<std::set<string>>();
      for (size_t i = 0; i < list->size(); ++i)
        if (auto value = list->GetValueAt(i)) particles->insert(value->str());
      if (!particles->empty()) t9_final_particles_ = std::move(particles);
    }
    config->GetBool("t9/ngram_merge_segmentations", &t9_ngram_merge_segmentations_);
    config->GetDouble("t9/single_key_initial_margin", &t9_single_key_initial_margin_);
    if (auto list = config->GetList("t9/ngram_typo_bigrams"); list && t9_ngram_) {
      auto pairs = std::make_shared<T9NgramModel::Pairs>();
      for (size_t i = 0; i < list->size(); ++i) {
        auto value = list->GetValueAt(i);
        if (!value) continue;
        const string& text = value->str();
        const size_t space = text.find(' ');
        if (space == string::npos) continue;
        const int32_t first = t9_ngram_->Id(text.substr(0, space));
        const int32_t second = t9_ngram_->Id(text.substr(space + 1));
        if (first != T9NgramModel::kUnseen && second != T9NgramModel::kUnseen) pairs->emplace_back(first, second);
      }
      if (!pairs->empty()) t9_ngram_typo_bigrams_ = std::move(pairs);
    }
    // Not with t9/model_sentences: the sentence rescoring pays back the corrector's own credibility with this value
    // (ScriptTranslation, the corrected n-best), and the decoder's sentences that hold a correction are not used.
    if (!model_sentences) config->GetDouble("t9/correction_penalty", &t9_correction_penalty_);
    config->GetBool("t9/prefer_user_entries", &t9_prefer_user_entries_);
    { int whole = 0; config->GetInt("t9/whole_input_phrases", &whole); t9_whole_input_phrases_ = static_cast<size_t>(std::max(0, whole)); }
    config->GetDouble("t9/shorthand_word", &t9_shorthand_word_);
    config->GetDouble("t9/shorthand_tail", &t9_shorthand_tail_);
    config->GetDouble("t9/shorthand_rival", &t9_shorthand_rival_);
#if defined(CYIME_T9_WORK_COUNTERS)
    if (const char* v = std::getenv("CYIME_SHORT_WORD")) t9_shorthand_word_ = std::atof(v);
    if (const char* v = std::getenv("CYIME_SHORT_RIVAL")) t9_shorthand_rival_ = std::atof(v);
    if (const char* v = std::getenv("CYIME_SHORT_TAIL")) t9_shorthand_tail_ = std::atof(v);
#endif
    // 26-key uses the decoder only with the word model; without the model file it keeps
    // the ordinary Rime phrase/sentence path rather than dictionary weights + word penalty.
    bool requires_ngram = false;
    config->GetBool("t9/joint_requires_ngram", &requires_ngram);
    if (requires_ngram && !t9_ngram_) t9_joint_ = false;
    // Without the word n-gram model, keep dictionary weight + grammar + word penalty.
    if (!t9_ngram_) {
      if (auto* component = Grammar::Require("grammar"))
        t9_grammar_.reset(component->Create(config));
      string language;
      if (config->GetString("grammar/language", &language)) {
        if (auto* component = dynamic_cast<OctagramComponent*>(Grammar::Require("grammar")))
          t9_gram_db_ = component->GetDb(language);
      }
    }
    if (!model_sentences) T9SetGrammarStatus(t9_gram_db_ != nullptr || t9_ngram_ != nullptr);
  }
}

string T9ScriptOptions::T9DeployedPath(const string& file) {
  return (Service::instance().deployer().shared_data_dir / file).string();
}

string T9ScriptOptions::T9ResolveOnce(const char* type_name, const char* suffix, const string& name) {
  static std::mutex mutex;
  static std::map<string, string> resolved;
  std::lock_guard<std::mutex> lock(mutex);
  // The model generation is part of the key: after the model files change, a path resolved while the user copy was
  // missing (to the shared directory) is resolved again.
  auto& path = resolved[Service::instance().deployer().user_data_dir.string() + '\n' + type_name + '\n' + name + '\n' +
                        std::to_string(T9NgramModel::Generation())];
  if (path.empty()) {
    const ResourceType type{type_name, "", suffix};
    std::unique_ptr<ResourceResolver> resolver(Service::instance().CreateResourceResolver(type));
    path = resolver->ResolvePath(name).string();
  }
  return path;
}

std::shared_ptr<const T9ScriptOptions::T9Readings> T9ScriptOptions::T9LoadReadings(const string& path) {
  static std::mutex mutex;
  static std::map<string, std::shared_ptr<const T9Readings>> loaded;
  std::lock_guard<std::mutex> lock(mutex);
  if (auto kept = loaded[path]) return kept;
  std::ifstream in(path);
  if (!in) return nullptr;
  auto table = std::make_shared<T9Readings>();
  string line;
  while (std::getline(in, line)) {
    const auto a = line.find('\t');
    const auto b = a == string::npos ? a : line.find('\t', a + 1);
    if (b == string::npos || line[0] == '#') continue;
    (*table)[line.substr(0, a)].emplace_back(line.substr(a + 1, b - a - 1), std::atof(line.c_str() + b + 1));
  }
  loaded[path] = table;
  return table;
}

const std::unordered_map<string, SyllableId>& T9ScriptOptions::T9SyllableIds(Dictionary* dict) {
  static std::mutex mutex;
  static std::map<const void*, std::unordered_map<string, SyllableId>> tables;
  std::lock_guard<std::mutex> lock(mutex);
  auto& ids = tables[dict->primary_table().get()];
  if (ids.empty()) {
    for (SyllableId id = 0;; ++id) {
      const string syllable = dict->primary_table()->GetSyllableById(id);
      if (syllable.empty()) break;
      ids.emplace(syllable, id);
    }
  }
  return ids;
}

std::shared_ptr<CylmModel> T9ScriptOptions::T9CylmOpen(const string& lexicon, const string& model,
                                                       const string& model2, const string& reranker,
                                                       const string& vocab, const string& params,
                                                       const string& prefer, const string& adapt) {
  static std::mutex mutex;
  static std::map<string, std::shared_ptr<CylmModel>> opened;
  std::lock_guard<std::mutex> lock(mutex);
  const string key = lexicon + '\n' + model + '\n' + model2 + '\n' + reranker + '\n' + vocab + '\n' + params +
                     '\n' + prefer + '\n' + adapt;
  auto found = opened.find(key);
  if (found != opened.end()) return found->second;
  const char* second = model2.empty() ? nullptr : model2.c_str();
  CylmModel* raw = reranker.empty()
                       ? cylm_open(lexicon.c_str(), model.c_str(), second, params.c_str())
                       : cylm_open2(lexicon.c_str(), model.c_str(), second, reranker.c_str(), vocab.c_str(), params.c_str());
  // Without the reranker CyLM still decodes (only its rescoring is lost), so a reranker that fails to load
  // does not take the whole model down.
  const bool without_reranker = !raw && !reranker.empty() &&
                                (raw = cylm_open(lexicon.c_str(), model.c_str(), second, params.c_str())) != nullptr;
  std::shared_ptr<CylmModel> handle(raw, [](CylmModel* m) { if (m) cylm_close(m); });
  if (!handle.get()) handle.reset();
  else {
    if (!prefer.empty()) cylm_prefer(handle.get(), prefer.c_str());
    // Before any session: sessions read the layer when they are created. A missing file (public packages) is
    // simply no layer. What the user taught it on this device is saved beside it (cylm_learned.tsv, the same
    // layer plus the learned counts) and read instead when present.
#ifdef __ANDROID__
    // Memory diagnosis (adb logcat -s CyLM): heap before and after the user layer; `setprop debug.cyime.cylm_adapt 0`
    // opens without it, to measure its share.
    char no_adapt[PROP_VALUE_MAX] = {0};
    const bool skip_adapt = __system_property_get("debug.cyime.cylm_adapt", no_adapt) > 0 && no_adapt[0] == '0';
    const double heap_before = mallinfo().uordblks / 1048576.0;
#else
    const bool skip_adapt = false;
#endif
    if (!adapt.empty() && !skip_adapt) {
      const string learned = adapt.substr(0, adapt.find_last_of('/') + 1) + "cylm_learned.tsv";
      if (cylm_adapt(handle.get(), learned.c_str()) < 0) cylm_adapt(handle.get(), adapt.c_str());
      T9CylmLearnInto(handle.get(), learned);
    }
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_INFO, "CyLM", "user layer %s: heap %.1f -> %.1f MB", skip_adapt ? "skipped" : "loaded",
                        heap_before, mallinfo().uordblks / 1048576.0);
#endif
    T9CylmWarm(handle.get());
  }
#ifdef __ANDROID__
  // Once per file set and process (adb logcat -s CyLM): whether the schema's CyLM files opened, and if not,
  // which file is missing and whether the settings alone are the problem.
  auto size = [](const string& path) -> long long {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    return in ? static_cast<long long>(in.tellg()) : -1;
  };
  __android_log_print(handle ? ANDROID_LOG_INFO : ANDROID_LOG_WARN, "CyLM",
                      "%s lexicon=%s(%lld) model=%s(%lld) reranker=%s(%lld) vocab=%lld",
                      !handle ? "failed to open" : without_reranker ? "opened without reranker (reranker failed)" : "opened",
                      lexicon.c_str(), size(lexicon), model.c_str(), size(model),
                      reranker.empty() ? "none" : reranker.c_str(), reranker.empty() ? 0LL : size(reranker),
                      vocab.empty() ? 0LL : size(vocab));
  if (!handle) {
    CylmModel* bare = cylm_open(lexicon.c_str(), model.c_str(), second, "");
    __android_log_print(ANDROID_LOG_WARN, "CyLM", "same files with default settings: %s", bare ? "open" : "fail");
    if (bare) cylm_close(bare);
  }
#endif
  return opened[key] = handle;
}

}  // namespace rime
