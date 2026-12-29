#ifndef T9_ALGO_ONLY_BUILD
#include "t9_sentence_scorer.h"
#include "learned_context.h"
#include "number_before.h"
#include "sentence_context.h"
#include "t9_ngram_model.h"
#include "t9_rerank_model.h"
#include <rime/resource.h>
#include <rime/service.h>
#include <onnxruntime_cxx_api.h>
#include <utf8.h>
#include "utf8_safe.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <condition_variable>
#include <cstdlib>
#include <filesystem>
#include <functional>
#include <fstream>
#include <limits>
#include <map>
#include <memory>
#include <mutex>
#if defined(__ANDROID__) || defined(__GLIBC__)
#include <malloc.h>
#endif
#include <system_error>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>
#if defined(__ANDROID__)
#include <sys/resource.h>
#endif

namespace rime {
namespace {

// How far back the sentence model reads (2026-12-24, until then 16 and 32): what the keyboard reads before the cursor
// (XimeInputMethodService.sentenceContextBefore) and of a previous message (PreviousMessage.MAX_CHARS). KdConv and
// CrossWOZ dialogues, first clause of a turn after all the same person said before, the 34 MB model, `final` half
// 9749 sentences as the keyboard hands them over (Sentence Eval 51496429471, host engine): first choice right
//   in the text box, 16 -> 48: nine keys 6641 -> 6784, 14 keys 7019 -> 7141, full pinyin 7605 -> 7736, Xiaohe 7606 -> 7740;
//   after a message, 32 -> 64: nine keys 6724 -> 6824, 14 keys 7111 -> 7182, full pinyin 7704 -> 7769, Xiaohe 7705 -> 7773.
// The pause's p95 grows 15-42 ms. 88 characters were no better than 64; the model was trained on runs of 2-40.
constexpr size_t kFieldChars = 48;
constexpr size_t kPreviousChars = 64;

#if defined(CYIME_T9_WORK_COUNTERS)
// Host comparisons only: CYIME_CONTEXT_MODE=stop reads the context as before 2026-12-23.
bool ContextStopsAtPunctuation() {
  static const bool stop = [] { const char* v = std::getenv("CYIME_CONTEXT_MODE"); return v && std::string(v) == "stop"; }();
  return stop;
}
// CYIME_PREVIOUS_CHARS: how many characters of a previous message (kPreviousMessageEnd) are read.
size_t PreviousMessageChars() {
  static const int chars = [] { const char* v = std::getenv("CYIME_PREVIOUS_CHARS"); return v ? std::atoi(v) : 0; }();
  return chars > 0 && chars <= 100 ? static_cast<size_t>(chars) : kPreviousChars;
}
// CYIME_FIELD_CHARS: how many characters before the cursor are read when the text box is not empty.
size_t FieldChars() {
  static const int chars = [] { const char* v = std::getenv("CYIME_FIELD_CHARS"); return v ? std::atoi(v) : 0; }();
  return chars > 0 && chars <= 100 ? static_cast<size_t>(chars) : kFieldChars;
}
#else
bool ContextStopsAtPunctuation() { return false; }
size_t PreviousMessageChars() { return kPreviousChars; }
size_t FieldChars() { return kFieldChars; }
#endif

// How much of a sentence's score is its reading after the text before it; the rest is its reading as a beginning. After a
// comma or a message sent the model takes both for one run of characters (its vocabulary has no punctuation): it knows
// better what is meant, and takes the sentence for the rest of the one before (「…玩，」 吃完饭 → 吃晚饭). Read both ways the
// second goes and most of the first stays. Share of the first reading, `tune` half of the public dialogues, host engine,
// 34 MB model, first choice right (2026-12-23):
//   after a comma, 5772 clauses: nine keys none 4543, 0.3 4645, 0.5 4685, 0.7 4692, all 4656; 14 keys 4644, 4709, 4727,
//   4759, 4733; full pinyin 4962, 5029, 5049, 5054, 5020;
//   after the previous message, 8536: nine keys none 5527, 0.5 5734, 0.7 5758, all 5719, and with the message of another
//   chat 0.5 5409, 0.7 5347, all 5165. That happens, so the message counts for less.
// The `final` half: 7301 different clauses after a comma, nine keys 75.4% → 77.4%, 14 keys 79.8% → 80.3%, the others level
// (count each clause once: one cut-off phrase stands there 288 times); another chat's message, 9745: nine keys 5895 → 6173.
constexpr double kAfterMark = 0.7, kAfterMessage = 0.5;
// ln: a sentence this far behind in the first reading is not read a second time.
constexpr double kNoHope = 6.0;

#if defined(CYIME_T9_WORK_COUNTERS)
// Host comparisons only. CYIME_CONTEXT_SHARE=1: one reading, as before; CYIME_CONTEXT_HOPE: kNoHope.
double Setting(const char* name, double usual) { const char* v = std::getenv(name); return v ? std::atof(v) : usual; }
double ShareAfter(bool message) {
  static const double share = Setting("CYIME_CONTEXT_SHARE", -1);
  return share >= 0 ? share : message ? kAfterMessage : kAfterMark;
}
double NoHope() { static const double hope = Setting("CYIME_CONTEXT_HOPE", kNoHope); return hope; }
#else
double ShareAfter(bool message) { return message ? kAfterMessage : kAfterMark; }
double NoHope() { return kNoHope; }
#endif

// The sentence model's context: the Han characters among the last `max_chars` characters before the composition,
// read on over punctuation, spaces and other non-Han characters (the model's vocabulary has no punctuation, and it
// was trained on runs of Han characters); a line break ends it (the line above is another message). Until
// 2026-12-23 it stopped at the first character that is not Han, so after 「好的，」 the clause had no context at all.
// CrossWOZ clauses after a comma, 5986 (34 MB model, host engine): first choice right, 14 keys 4832 → 4925,
// full pinyin 5111 → 5167, Xiaohe 5112 → 5168. Nine keys gained nothing from it (301 better, 289 worse) until such a
// sentence was read both ways (kAfterMark above).
std::string ExtractTrailingHanContext(const std::string& raw, size_t max_chars = FieldChars()) {
  // The previous message of an empty box (PreviousMessage.kt) is read further: dialogues of KdConv and CrossWOZ,
  // first clause of a turn, 17 MB model, nine keys right 5951 → 6023 with 16 characters of it, → 6071 with 32.
  if (!raw.empty() && raw.back() == kPreviousMessageEnd) max_chars = PreviousMessageChars() + 1;
  return cyime::HanBefore(raw, max_chars, ContextStopsAtPunctuation());
}

// How many characters after the cursor are read, how much what the models make of them counts, and the share left to
// there being something more to type before them (AfterGain). Host engine, 34 MB model, `tune` halves of CrossWOZ and CPED
// (build_middle_set.py, 2026-12-26), first choice right of 747 words typed into the middle of a sentence, nine keys / full
// pinyin: without 660 / 701, with 696 / 722 (share 1.5 707 / 724, gap 0.3 695 / 722, 4 characters 693 / 720). The word after
// it still missing, 720: 629 / 681, with 632 / 674 (share 1.5 624 / 671, gap 0.3 634 / 676).
// Read behind the best 12 texts only (24 words of nine keys or 32 sentences would push what the model remembers of the pause
// out of it).
constexpr size_t kAfterChars = 8, kAfterMost = 12;
constexpr double kAfterShare = 1.0, kAfterGap = 0.1;
#if defined(CYIME_T9_WORK_COUNTERS)
// Host comparisons: CYIME_AFTER_CHARS (0: not read), CYIME_AFTER_SHARE, CYIME_AFTER_GAP.
size_t AfterChars() { static const size_t n = static_cast<size_t>(Setting("CYIME_AFTER_CHARS", kAfterChars)); return n; }
double AfterShare() { static const double v = Setting("CYIME_AFTER_SHARE", kAfterShare); return v; }
double AfterGap() { static const double v = Setting("CYIME_AFTER_GAP", kAfterGap); return v; }
size_t AfterMost() { static const size_t n = static_cast<size_t>(Setting("CYIME_AFTER_MOST", kAfterMost)); return n; }
#else
size_t AfterMost() { return kAfterMost; }
size_t AfterChars() { return kAfterChars; }
double AfterShare() { return kAfterShare; }
double AfterGap() { return kAfterGap; }
#endif

std::mutex text_after_mutex;
std::string text_after;    // the Han characters read
std::string text_removed, removed_place;  // as T9SetTextRemoved
thread_local int pieces_only = 0;

// ln, of the sentence model's score: less for a text that begins with what was just deleted (or is all of it), and for one
// that is only the beginning of it (what is wrong may come after it, or it went only because the key was held too long).
// Host engine as above, words the engine had got wrong, deleted and typed again, first choice right (nine keys of 624, full
// pinyin of 189): 0 175 / 49, 3 273 / 90, 5 312 / 100; the right word deleted and typed again, of 747: 0 696 / 722,
// 3 662 / 694, 5 617 / 669. Everything from the wrong word on typed again, 352 / 210: 0 53 / 34, 4 154 / 125. The beginning:
// from 1 on it takes more from what was deleted by mistake than it puts right. With learning on, the wrong word chosen there
// just before (-Dremoved.learned=true), the `final` half, new install, words / everything typed again, before -> now: nine
// keys 12.7% -> 35.8% / 3.7% -> 27.2%, 14 keys 14.9% -> 42.6% / 5.7% -> 30.9%, full pinyin 15.8% -> 37.8% / 5.9% -> 35.4%.
constexpr double kRemoved = 4.0, kRemovedBeginning = 0.5;
#if defined(CYIME_T9_WORK_COUNTERS)
double Removed(bool all) {
  static const double whole = Setting("CYIME_REMOVED", kRemoved), part = Setting("CYIME_REMOVED_PART", kRemovedBeginning);
  return all ? whole : part;
}
#else
double Removed(bool all) { return all ? kRemoved : kRemovedBeginning; }
#endif
void WeighRemoved(const std::string& left_context, const std::vector<std::string>& texts, std::vector<double>* scores) {
  const std::string removed = T9TextRemovedAt(left_context);
  if (removed.empty() || scores->size() != texts.size()) return;
  for (size_t i = 0; i < texts.size(); ++i) {
    const size_t shared = std::min(texts[i].size(), removed.size());
    if (shared && !texts[i].compare(0, shared, removed, 0, shared)) (*scores)[i] -= Removed(shared == removed.size());
  }
}

// What `after` adds to a text, ln: how likely it is right behind the text (`follows`), or, when something is still to be
// typed between them, as likely as anywhere (`anywhere`). So a text loses no more by it than the gap allows: the first of two
// words put in is not turned into one that happens to go with what stands behind the second.
double AfterGain(double follows, double anywhere) {
  const double gap = AfterGap();
  const double a = std::log1p(-gap) + follows, b = std::log(gap) + anywhere, most = std::max(a, b);
  return AfterShare() * (most + std::log(std::exp(a - most) + std::exp(b - most)));
}

// How long after a key the background waits before it scores the sentences: keys closer together than this are not worth it.
// 65 until 2026-12-26: the scoring itself takes some 20 ms on a cloud host, so the scores were there about 86 ms after the
// last key, and on anything slower they missed the first look the keyboard takes 100 ms after it, whose next one is at
// up to 200 (T9InputController.scheduleRefinement); a space waits for them too, 100 ms at most. Keys are 100 ms apart and
// more as a rule, so about as many sentences are scored as before.
int DebounceMs() {
  static const int configured = []() {
    if (const char* env = std::getenv("CYIME_KV_DEBOUNCE_MS")) {
      const int v = std::atoi(env);
      if (v >= 0 && v <= 500) return v;
    }
    return 30;
  }();
  return configured;
}

// One shared model across sync (letter-layout pause) and async (T9 pause) paths. The rerank model is computed by
// cyime::T9RerankModel (same weights, about a third less time, finer rounding, and what the last pause read is kept);
// ONNX Runtime does it only for a file that class does not know.
struct SentenceScorer {
  std::unique_ptr<cyime::T9RerankModel> own;
  Ort::Env environment{ORT_LOGGING_LEVEL_ERROR, "CyIME-T9"};
  Ort::Session session{nullptr};
  Ort::MemoryInfo memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
  std::unordered_map<std::string, int64_t> vocabulary;
  std::unordered_map<std::string, double> scores;
  bool kv = false;
  int64_t past_layers = 6, past_heads = 6, past_head_dim = 64;

  explicit SentenceScorer(const path& model, const path& vocab) {
    std::ifstream input(vocab);
    std::string token;
    int64_t id = 0;
    // Split on LF only: the vocabulary contains U+2028/U+2029 tokens.
    while (std::getline(input, token)) {
      if (!token.empty() && token.back() == '\r') token.pop_back();
      vocabulary.emplace(token, id++);
    }
    kv = model.stem().string() == "t9_rerank";
    if (kv ? (id != 8000 || vocabulary.size() != 8000 || vocabulary.at("<s>") != 1 ||
              vocabulary.at("<unk>") != 3) : (id != 21128 || vocabulary.at("[MASK]") != 103))
      throw std::runtime_error("invalid T9 sentence vocabulary");
    if (kv && UseOwn()) {
      try {
        own = cyime::T9RerankModel::Load(model);
      } catch (const std::exception& error) {
        LOG(ERROR) << "T9 rerank model not read, ONNX Runtime does it: " << error.what();
      }
    }
    if (own && own->vocabulary() == vocabulary.size() && own->places() >= 126) return;
    own.reset();
    Ort::SessionOptions options;
    const int threads = kv ? 2 : 1;
    options.SetIntraOpNumThreads(threads);
    options.SetInterOpNumThreads(1);
    options.SetExecutionMode(ExecutionMode::ORT_SEQUENTIAL);
    options.AddConfigEntry("session.intra_op.allow_spinning", "0");
    options.AddConfigEntry("session.inter_op.allow_spinning", "0");
    options.DisableCpuMemArena();
    options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_EXTENDED);
    session = Ort::Session(environment, model.c_str(), options);
    if (kv) {
      const auto shape = session.GetInputTypeInfo(3).GetTensorTypeAndShapeInfo().GetShape();
      if (shape.size() != 4 || shape[0] <= 0 || shape[0] > 32 ||
          shape[1] <= 0 || shape[1] > 32 || shape[3] <= 0 || shape[3] > 256) {
        throw std::runtime_error("invalid KV past_k shape in ONNX model");
      }
      past_layers = shape[0];
      past_heads = shape[1];
      past_head_dim = shape[3];
    }
  }

  static bool UseOwn() {
#if defined(CYIME_T9_WORK_COUNTERS)
    static const bool runtime = std::getenv("CYIME_RERANK_ONNXRUNTIME") != nullptr;  // comparisons on the host
    return !runtime;
#else
    return true;
#endif
  }

  std::vector<int32_t> Tokens(const std::string& text) const {
    std::vector<int32_t> tokens;
    for (auto p = text.begin(); p != text.end();) {
      const auto begin = p;
      cyime::SafeNext(p, text.end());
      const auto it = vocabulary.find(std::string(begin, p));
      tokens.push_back(it == vocabulary.end() ? 3 : static_cast<int32_t>(it->second));
    }
    return tokens;
  }

  // `stop`: as T9RerankModel::Score asks it, between layers; then every score is NaN.
  std::vector<double> ScoreOwn(const std::string& left_context, const std::vector<std::string>& texts,
                               int min_characters, const std::function<bool()>& stop = {},
                               const std::string& after = std::string()) {
    const auto context = Tokens(ExtractTrailingHanContext(left_context));
    std::vector<std::vector<int32_t>> tokens;
    for (const auto& text : texts) {
      tokens.push_back(Tokens(text));
      const size_t count = tokens.back().size();
      if (count < static_cast<size_t>(std::max(1, min_characters)) || count > T9MostCharacters() || context.size() + count >= 126) tokens.back().clear();
    }
    return ReadWithAfter(own.get(), context, tokens, after.empty() ? std::vector<int32_t>() : Tokens(after), 126, stop);
  }

  // The scores of `texts` after `context`, each with what `after` adds to it (AfterGain). All alike: where one of them leaves
  // no room for `after`, it is read for none. Read behind the first one, which the callers compare the others with, and the
  // best few: one further back gets what AfterGain gives at least.
  static std::vector<double> ReadWithAfter(cyime::T9RerankModel* model, const std::vector<int32_t>& context,
                                           const std::vector<std::vector<int32_t>>& texts, const std::vector<int32_t>& after,
                                           size_t places, const std::function<bool()>& stop) {
    size_t longest = 0;
    for (const auto& text : texts) longest = std::max(longest, text.size());
    if (after.empty() || context.size() + longest + after.size() >= places) return model->Score(context, texts, stop);
    constexpr double kNone = std::numeric_limits<double>::quiet_NaN();
    const std::vector<double> stopped(texts.size(), kNone);
    const double anywhere = model->Score({}, {after}, stop).front();
    if (!std::isfinite(anywhere)) return stopped;
    auto scores = model->Score(context, texts, stop);
    std::vector<size_t> near;
    for (size_t i = 0; i < scores.size(); ++i)
      if (std::isfinite(scores[i])) near.push_back(i);
    if (near.empty()) return scores;
    std::stable_sort(near.begin(), near.end(), [&](size_t a, size_t b) { return scores[a] > scores[b]; });
    if (near.size() > AfterMost()) near.resize(AfterMost());
    if (std::isfinite(scores[0]) && std::find(near.begin(), near.end(), 0) == near.end()) near.push_back(0);
    std::vector<std::vector<int32_t>> with;
    for (const size_t i : near) {
      with.push_back(texts[i]);
      with.back().insert(with.back().end(), after.begin(), after.end());
    }
    const auto read = model->Score(context, with, stop);
    std::vector<double> gains(texts.size(), AfterGain(-std::numeric_limits<double>::infinity(), anywhere));
    for (size_t k = 0; k < near.size(); ++k) {
      if (!std::isfinite(read[k])) return stopped;
      gains[near[k]] = AfterGain(read[k] - scores[near[k]], anywhere);
    }
    for (size_t i = 0; i < scores.size(); ++i) scores[i] += gains[i];
    return scores;
  }

  // Whole sentences: read after `left_context`, and where a clause begins anew also without it (kAfterMark). Not the
  // beginnings of a search (T9ScoreBeginnings): there are many, and they are only for finding the sentences. `hurry`:
  // somebody waits, the first reading has to do (for all of these texts alike).
  std::vector<double> ScoreSentences(const std::string& left_context, const std::vector<std::string>& texts,
                                     int min_characters, const std::function<bool()>& hurry,
                                     const std::function<bool()>& stop, const std::string& after) {
    auto scores = ScoreKv(left_context, texts, min_characters, stop, after);
    // The words after a number go on from it (number_before.h).
    if (left_context.empty() || cyime::EndsInNumber(left_context) || cyime::GoesOnAfterHan(left_context) || ExtractTrailingHanContext(left_context).empty()) return scores;
    const double share = ShareAfter(left_context.back() == kPreviousMessageEnd);
    size_t best = scores.size();
    for (size_t i = 0; i < scores.size(); ++i)
      if (std::isfinite(scores[i]) && (best == scores.size() || scores[i] > scores[best])) best = i;
    if (share >= 1 || best == scores.size() || hurry()) return scores;
    auto near = texts;
    // The first one is what the callers compare the others with: always read.
    for (size_t i = 1; i < scores.size(); ++i)
      if (!(scores[i] >= scores[best] - NoHope())) near[i].clear();
    const auto anew = ScoreKv(std::string(), near, min_characters, stop, after);
    // One not read again moves as the best one does.
    const double moved = anew[best] - scores[best];
    for (size_t i = 0; i < scores.size(); ++i)
      scores[i] += (1 - share) * (std::isfinite(anew[i]) ? anew[i] - scores[i] : moved);
    return scores;
  }

  // Tree-Attention deduplicated KV scoring over optional Han context + N-best candidates.
  // Shared context and shared candidate prefixes execute once; no branch attends to sibling branches.
  std::vector<double> ScoreKv(const std::string& left_context, const std::vector<std::string>& texts,
                              int min_characters = 4, const std::function<bool()>& stop = {},
                              const std::string& after = std::string()) {
    if (own) return ScoreOwn(left_context, texts, min_characters, stop, after);  // ONNX Runtime reads none of `after`
    std::vector<int64_t> ids, positions, targets;
    std::vector<int32_t> parents;
    std::map<std::pair<int32_t, int64_t>, int32_t> children;

    const std::string ctx = ExtractTrailingHanContext(left_context);
    int32_t cur = -1;
    int64_t prev_tok = 1;  // <s>
    int64_t depth = 0;
    for (auto p = ctx.begin(); p != ctx.end();) {
      auto begin = p;
      cyime::SafeNext(p, ctx.end());
      const auto it = vocabulary.find(std::string(begin, p));
      const int64_t tok = (it == vocabulary.end()) ? 3 : it->second;
      const int32_t u = static_cast<int32_t>(ids.size());
      children[{cur, tok}] = u;
      ids.push_back(prev_tok);
      positions.push_back(depth);
      targets.push_back(tok);
      parents.push_back(cur);
      cur = u;
      prev_tok = tok;
      ++depth;
    }
    const int32_t ctx_node = cur;
    const int64_t ctx_last_tok = prev_tok;
    const int64_t ctx_depth = depth;

    std::vector<std::vector<int32_t>> cand_nodes(texts.size());
    for (size_t i = 0; i < texts.size(); ++i) {
      const auto& text = texts[i];
      const auto count = cyime::SafeDistance(text.begin(), text.end());
      if (count < min_characters || count > 36 || ctx_depth + count >= 126) continue;  // more would not fit in the 1280 below
      int32_t node = ctx_node;
      int64_t ptok = ctx_last_tok;
      int64_t d = ctx_depth;
      for (auto p = text.begin(); p != text.end();) {
        auto begin = p;
        cyime::SafeNext(p, text.end());
        const auto it = vocabulary.find(std::string(begin, p));
        const int64_t tok = (it == vocabulary.end()) ? 3 : it->second;
        const auto key = std::make_pair(node, tok);
        const auto found = children.find(key);
        int32_t u;
        if (found != children.end()) {
          u = found->second;
        } else {
          u = static_cast<int32_t>(ids.size());
          children.emplace(key, u);
          ids.push_back(ptok);
          positions.push_back(d);
          targets.push_back(tok);
          parents.push_back(node);
        }
        cand_nodes[i].push_back(u);
        node = u;
        ptok = tok;
        ++d;
      }
    }

    const size_t n = ids.size();
    if (n == 0 || n > 1280) throw std::runtime_error("invalid T9 rerank tree batch");
    std::vector<float> mask(n * (n + 1), -std::numeric_limits<float>::infinity());
    for (size_t u = 0; u < n; ++u) {
      for (int32_t a = static_cast<int32_t>(u); a >= 0; a = parents[static_cast<size_t>(a)]) {
        mask[u * (n + 1) + static_cast<size_t>(a) + 1] = 0.0f;
      }
    }
    const int64_t len = static_cast<int64_t>(n);
    const int64_t past_shape[] = {past_layers, past_heads, 1, past_head_dim};
    const int64_t mask_shape[] = {len, len + 1};
    std::vector<float> past(static_cast<size_t>(past_layers * past_heads * past_head_dim), 0.0f);
    Ort::Value inputs[] = {
        Ort::Value::CreateTensor<int64_t>(memory, ids.data(), n, &len, 1),
        Ort::Value::CreateTensor<int64_t>(memory, positions.data(), n, &len, 1),
        Ort::Value::CreateTensor<int64_t>(memory, targets.data(), n, &len, 1),
        Ort::Value::CreateTensor<float>(memory, past.data(), past.size(), past_shape, 4),
        Ort::Value::CreateTensor<float>(memory, past.data(), past.size(), past_shape, 4),
        Ort::Value::CreateTensor<float>(memory, mask.data(), mask.size(), mask_shape, 2)};
    const char* names[] = {"ids", "pos", "tgt", "past_k", "past_v", "mask"};
    const char* outputs[] = {"logp"};
    auto out = session.Run(Ort::RunOptions{nullptr}, names, inputs, 6, outputs, 1);
    auto info = out.front().GetTensorTypeAndShapeInfo();
    if (info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT || info.GetElementCount() != n)
      throw std::runtime_error("invalid T9 rerank output");
    const auto* values = out.front().GetTensorData<float>();
    std::vector<double> result(texts.size(), std::numeric_limits<double>::quiet_NaN());
    for (size_t i = 0; i < texts.size(); ++i) {
      if (cand_nodes[i].empty()) continue;
      double sum = 0.0;
      for (int32_t u : cand_nodes[i]) sum += values[u];
      result[i] = sum;
    }
    return result;
  }

  double Score(const std::string& text) {
    if (const auto found = scores.find(text); found != scores.end()) return found->second;
    std::vector<int64_t> ids{101};
    auto p = text.begin();
    while (p != text.end()) {
      const auto begin = p;
      cyime::SafeNext(p, text.end());
      auto token = vocabulary.find(std::string(begin, p));
      if (token == vocabulary.end()) return std::numeric_limits<double>::quiet_NaN();
      ids.push_back(token->second);
    }
    const size_t characters = ids.size() - 1;
    if (characters < 5 || characters > 24) return std::numeric_limits<double>::quiet_NaN();
    ids.push_back(102);
    constexpr size_t batch = 4;
    const size_t width = ids.size();
    std::vector<int64_t> tokens, mask(batch * width, 1), positions, targets;
    for (size_t position = characters - batch + 1; position <= characters; ++position) {
      tokens.insert(tokens.end(), ids.begin(), ids.end());
      tokens[tokens.size() - width + position] = 103;
      positions.push_back(position);
      targets.push_back(ids[position]);
    }
    const std::array<int64_t, 2> shape{batch, static_cast<int64_t>(width)};
    const std::array<int64_t, 1> rows{batch};
    std::array<Ort::Value, 4> inputs{
        Ort::Value::CreateTensor<int64_t>(memory, tokens.data(), tokens.size(), shape.data(), 2),
        Ort::Value::CreateTensor<int64_t>(memory, mask.data(), mask.size(), shape.data(), 2),
        Ort::Value::CreateTensor<int64_t>(memory, positions.data(), batch, rows.data(), 1),
        Ort::Value::CreateTensor<int64_t>(memory, targets.data(), batch, rows.data(), 1)};
    const char* names[] = {"input_ids", "attention_mask", "positions", "targets"};
    const char* outputs[] = {"scores"};
    auto result = session.Run(Ort::RunOptions{nullptr}, names, inputs.data(), 4, outputs, 1);
    const auto* values = result.front().GetTensorData<float>();
    double total = 0;
    for (size_t i = 0; i < batch; ++i) total += values[i];
    if (!std::isfinite(total)) throw std::runtime_error("non-finite T9 sentence score");
    if (scores.size() >= 2048) scores.clear();
    scores.emplace(text, total);
    return total;
  }
};

struct SentenceModelPathCache {
  std::mutex mutex;
  std::string key;
  path resolved;

  path Resolve(const std::string& model) {
    const std::string current_key = Service::instance().deployer().user_data_dir.string() + '\n' +
                                    model + '\n' + std::to_string(T9NgramModel::Generation());
    std::lock_guard<std::mutex> lock(mutex);
    if (current_key == key) return resolved;
    const ResourceType type{"t9_sentence", "", ".onnx"};
    std::unique_ptr<ResourceResolver> resolver(Service::instance().CreateResourceResolver(type));
    const path candidate = resolver->ResolvePath(model);
    const path vocab = candidate.parent_path() / (candidate.stem().string() + ".vocab");
    std::error_code ec1, ec2;
    key = current_key;
    if (std::filesystem::is_regular_file(candidate, ec1) &&
        std::filesystem::is_regular_file(vocab, ec2)) {
      resolved = candidate;
    } else {
      resolved.clear();
    }
    return resolved;
  }

  void Reset() {
    std::lock_guard<std::mutex> lock(mutex);
    key.clear();
    resolved.clear();
  }
};

SentenceModelPathCache& ModelPathCache() {
  static SentenceModelPathCache cache;
  return cache;
}

struct SharedModelHolder {
  std::mutex infer_mutex;
  std::unique_ptr<SentenceScorer> instance;
  path loaded_path;
  unsigned loaded_revision = 0;
  path failed_path;
  unsigned failed_revision = 0;

  SentenceScorer* Ensure(const path& model, unsigned revision) {
    if (!instance || loaded_path != model || loaded_revision != revision) {
      if (failed_path == model && failed_revision == revision) return nullptr;
      instance.reset();
      loaded_path.clear();
      const path vocab = model.parent_path() / (model.stem().string() + ".vocab");
      std::error_code ec1, ec2;
      if (!std::filesystem::is_regular_file(model, ec1) ||
          !std::filesystem::is_regular_file(vocab, ec2)) {
        failed_path = model;
        failed_revision = revision;
        return nullptr;
      }
      try {
        instance = std::make_unique<SentenceScorer>(model, vocab);
        loaded_path = model;
        loaded_revision = revision;
        failed_path.clear();
        failed_revision = 0;
      } catch (...) {
        failed_path = model;
        failed_revision = revision;
        throw;
      }
    }
    return instance.get();
  }
  void Reset() {
    std::lock_guard<std::mutex> lock(infer_mutex);
    instance.reset();
    loaded_path.clear();
    loaded_revision = 0;
    failed_path.clear();
    failed_revision = 0;
  }
};

SharedModelHolder& SharedScorer() {
  static SharedModelHolder holder;
  return holder;
}

// The session starts its threads with the priority of the thread that makes it. The worker below runs at a low one,
// and the engine thread, which waits for the same session after a pause, would wait for threads as slow as that.
struct FullPriority {
#if defined(__ANDROID__)
  FullPriority() { setpriority(PRIO_PROCESS, 0, 0); }
  ~FullPriority() { setpriority(PRIO_PROCESS, 0, 10); }
#else
  FullPriority() {}
#endif
};

class AsyncScorer {
 public:
  AsyncScorer() : worker_([this] { Work(); }) {}
  ~AsyncScorer() {
    { std::lock_guard<std::mutex> lock(mutex_); stopping_ = true; }
    wake_.notify_one();
    worker_.join();
  }
  bool Request(const path& model, const std::string& left_context,
               const std::vector<std::string>& texts, std::vector<double>* result) {
    const auto revision = T9NgramModel::Generation();
    std::lock_guard<std::mutex> lock(mutex_);
    const bool replaced = model_ != model || revision != revision_;
    if (!replaced && failed_) return false;
    const std::string after = T9TextAfter();
    if (replaced || texts_ != texts || context_ != left_context || after_ != after) {
      if (replaced) { revision_ = revision; loaded_ = failed_ = false; }
      model_ = model; context_ = left_context; after_ = after; texts_ = texts; ++generation_; ready_ = false;
      changed_ = std::chrono::steady_clock::now();
      wake_.notify_one();
    }
    if (ready_) *result = result_;
    return ready_;
  }
  int State() {
    std::lock_guard<std::mutex> lock(mutex_);
    return failed_ || texts_.empty() ? 0 : ready_ ? 2 : 1;
  }
  void Cancel() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (texts_.empty()) return;
    texts_.clear(); context_.clear(); ++generation_; ready_ = false;
    wake_.notify_one();
  }
  bool Loaded() { std::lock_guard<std::mutex> lock(mutex_); return loaded_; }
  void Preload(const path& model) {
    std::lock_guard<std::mutex> lock(mutex_);
    preload_ = model;
    wake_.notify_one();
  }
  std::string Status() {
    std::lock_guard<std::mutex> lock(mutex_);
    return failed_ ? "unavailable" : loaded_ ? "ready" : "loading";
  }
 private:
  void Work() {
#if defined(__ANDROID__)
    setpriority(PRIO_PROCESS, 0, 10);
#endif
    uint64_t processed = 0;
    const int debounce = DebounceMs();
    std::unique_lock<std::mutex> lock(mutex_);
    while (!stopping_) {
      wake_.wait(lock, [&] { return stopping_ || processed != generation_ || !preload_.empty(); });
      if (stopping_) break;
      if (!preload_.empty()) {
        const path model = preload_;
        preload_.clear();
        lock.unlock();
        try {
          auto& holder = SharedScorer();
          std::lock_guard<std::mutex> infer_lock(holder.infer_mutex);
          const FullPriority priority;
          holder.Ensure(model, T9NgramModel::Generation());
        } catch (const std::exception& error) {
          LOG(ERROR) << "T9 sentence model unavailable: " << error.what();
        }
        lock.lock();
        continue;
      }
      const auto generation = generation_;
      if (texts_.empty()) { processed = generation; continue; }
      if (debounce > 0 && wake_.wait_until(lock, changed_ + std::chrono::milliseconds(debounce),
            [&] { return stopping_ || generation_ != generation; })) continue;
      const auto model = model_;
      const auto revision = revision_;
      const auto context = context_, after = after_;
      const auto texts = texts_;
      lock.unlock();
      std::vector<double> result;
      bool failed = false;
      bool has_instance = false;
      try {
        auto& holder = SharedScorer();
        std::lock_guard<std::mutex> infer_lock(holder.infer_mutex);
        SentenceScorer* s;
        {
          const FullPriority priority;
          s = holder.Ensure(model, revision);
        }
        has_instance = (s != nullptr);
        if (!s) {
          failed = true;
        } else if (s->kv) {
          result = s->ScoreSentences(context, texts, 4, [&] {  // another key came: nobody asks for these any more
            std::lock_guard<std::mutex> guard(mutex_);
            return stopping_ || generation != generation_;
          }, {}, after);
        } else {
          for (const auto& text : texts) {
            { std::lock_guard<std::mutex> guard(mutex_);
              if (stopping_ || generation != generation_) break; }
            result.push_back(s->Score(text));
          }
        }
      } catch (const std::exception& error) {
        LOG(ERROR) << "T9 sentence scoring unavailable: " << error.what();
        SharedScorer().Reset();
        failed = true;
        result.clear();
      }
      lock.lock();
      processed = generation;
      if (generation == generation_) {
        loaded_ = has_instance && !failed;
        failed_ = failed;
        result_ = std::move(result);
        ready_ = !failed;
      }
    }
  }
  std::mutex mutex_;
  std::condition_variable wake_;
  bool stopping_ = false, ready_ = false, loaded_ = false, failed_ = false;
  uint64_t generation_ = 0;
  unsigned revision_ = 0;
  path model_, preload_;
  std::string context_, after_;
  std::vector<std::string> texts_;
  std::vector<double> result_;
  std::chrono::steady_clock::time_point changed_;
  std::thread worker_;
};

std::unique_ptr<AsyncScorer> scorer;
bool grammar_loaded = false;
bool refining = false;
bool requested = false;
}  // namespace

#if defined(CYIME_T9_WORK_COUNTERS)
size_t T9MostCharacters() {
  static const size_t most = static_cast<size_t>(Setting("CYIME_MOST_CHARACTERS", static_cast<double>(kT9MostCharacters)));
  return most;
}
#endif

void T9SetTextAfter(const std::string& raw) {
  std::string read = cyime::HanRightAfter(raw, AfterChars());
  std::lock_guard<std::mutex> lock(text_after_mutex);
  text_after.swap(read);
}
void T9SetTextRemoved(const std::string& raw, const std::string& left_context) {
  const std::string place = cyime::PlaceBefore(left_context);
  std::lock_guard<std::mutex> lock(text_after_mutex);
  text_removed = raw;
  removed_place = place;
}
std::string T9TextRemoved() {
  if (pieces_only) return {};
  std::lock_guard<std::mutex> lock(text_after_mutex);
  return text_removed;
}
std::string T9TextRemovedAt(const std::string& left_context) {
  if (pieces_only) return {};
  std::lock_guard<std::mutex> lock(text_after_mutex);
  return !text_removed.empty() && cyime::PlaceBefore(left_context) == removed_place ? text_removed : std::string();
}
T9PieceOnly::T9PieceOnly() { ++pieces_only; }
T9PieceOnly::~T9PieceOnly() { --pieces_only; }
std::string T9TextAfter() {
  if (pieces_only) return {};
  std::lock_guard<std::mutex> lock(text_after_mutex);
  return text_after;
}

bool T9SentenceModelAvailable(const std::string& model) {
  if (model.empty()) return false;
  try {
    return !ModelPathCache().Resolve(model).empty();
  } catch (...) {
    return false;
  }
}

static void T9CancelWanted();
bool T9RequestSentenceScores(const std::string& model, const std::string& left_context,
                             const std::vector<std::string>& texts, std::vector<double>* scores) {
  T9CancelWanted();
  requested = false;
  if (model.empty() || texts.empty()) { T9CancelSentenceScores(); return false; }
  const bool is_kv = T9UsesKvScorer(model);
  size_t valid_count = 0;
  for (const auto& text : texts) {
    const auto count = cyime::SafeDistance(text.begin(), text.end());
    if (is_kv ? (count >= 4 && count <= static_cast<std::ptrdiff_t>(T9MostCharacters())) : (count >= 5 && count <= 24)) ++valid_count;
    else if (!is_kv) { T9CancelSentenceScores(); return false; }
  }
  if (valid_count < 2 && is_kv) { T9CancelSentenceScores(); return false; }
  try {
    const auto resolved = ModelPathCache().Resolve(model);
    if (resolved.empty() || is_kv != (resolved.stem().string() == "t9_rerank")) {
      T9CancelSentenceScores();
      return false;
    }
    if (!scorer) scorer = std::make_unique<AsyncScorer>();
    requested = true;
    const bool ready = scorer->Request(resolved, left_context, texts, scores);
    if (ready && is_kv) {
      cyime::TypedText::Here().pronoun().Weigh(left_context, texts, scores);
      WeighRemoved(left_context, texts, scores);
    }
    return ready;
  } catch (const std::exception& error) {
    T9CancelSentenceScores();
    LOG(ERROR) << "T9 sentence worker unavailable: " << error.what();
    return false;
  }
}

namespace {
// Characters a search may keep read: 64 KB each in the larger model, given back when it ends.
constexpr size_t kSearchedCharacters = 640;

using Clock = std::chrono::steady_clock;
#if defined(__ANDROID__)
constexpr bool kTimed = true;
constexpr double kIdleMs = 400;   // nobody waits: a slow phone gives up here
#elif defined(CYIME_T9_WORK_COUNTERS)
// Host replays do not depend on the machine's speed, unless CYIME_SEARCH_MS gives the search a limit: 200 stands for a
// phone half as fast as this computer.
const double kIdleMs = Setting("CYIME_SEARCH_MS", 0);
const bool kTimed = kIdleMs > 0;
#else
constexpr bool kTimed = false;
constexpr double kIdleMs = 400;
#endif
constexpr double kCommitMs = 50;  // a commit waits
// The wider pass (T9SearchMayGoOn) ends at this share of kIdleMs. It used to run up to all of it, and then the choice among
// what both passes found had no time left to read the sentences a second time without the text before (kAfterMark): on a
// phone that is slow enough for the wider pass to be cut short, the pause after a comma or a message sent chose by the
// first reading alone (2026-12-25 review).
#if defined(CYIME_T9_WORK_COUNTERS)
const double kWiderUntil = Setting("CYIME_WIDER_UNTIL", 0.75);
#else
constexpr double kWiderUntil = 0.75;
#endif

// Written by any thread.
std::atomic<unsigned> keys_waiting{0}, commits_waiting{0}, lists_waiting{0};
// The engine thread's own: the refinement under way (T9SetRefiningSentences) and the search in it.
unsigned keys_before = 0, commits_before = 0, lists_before = 0;
bool awaited_next = false, awaited = false, search_open = false;
bool search_reached_end = false;  // once: what follows is the wider pass, which no commit waits for
size_t search_keys = 0;
Clock::time_point search_began, commit_seen;
bool commit_waits = false;
double ms_per_key = 0;  // of recent searches; 0: none yet

double MsSince(Clock::time_point from) { return std::chrono::duration<double, std::milli>(Clock::now() - from).count(); }

// Something of the refinement was left out for a key (T9RefinementGaveWay).
bool gave_way = false;
bool KeyWaits() {
  const bool waits = !awaited && keys_waiting.load(std::memory_order_relaxed) != keys_before;
  if (waits && refining) gave_way = true;
  return waits;
}
// The single word's choice (T9SetChoosingWords): keys queued since it began.
bool choosing_words = false;
unsigned word_keys_before = 0;
bool KeyWaitsForWord() { return choosing_words && keys_waiting.load(std::memory_order_relaxed) != word_keys_before; }

// A commit queued behind a refinement nobody waited for when it began has waited long enough.
bool CommitTimeUp() {
  if (!kTimed || awaited) return false;
  if (!commit_waits && commits_waiting.load(std::memory_order_relaxed) != commits_before) {
    commit_waits = true;
    commit_seen = Clock::now();
  }
  return commit_waits && MsSince(commit_seen) > kCommitMs;
}

bool SearchTimeUp() {
  if (!kTimed) return false;
  const bool commit = CommitTimeUp();
  return MsSince(search_began) > (awaited ? kCommitMs : kIdleMs) || commit;
}

// Whether the wider pass has to end: also for somebody who opens the list of all candidates, which is read behind the
// refinement (T9ListWaiting) and gains nothing by it.
bool WiderTimeUp() {
  return commit_waits || lists_waiting.load(std::memory_order_relaxed) != lists_before ||
         (kTimed && MsSince(search_began) > kWiderUntil * kIdleMs);
}

// The second model, before and between its layers: a key waits, or a commit has waited long enough, whether the
// refinement was begun for it (`awaited`) or it came meanwhile. Until 2026-12-25 the latter was not looked at: a space
// pressed while the second model read waited until it had read to the end.
bool SecondHasToStop() { return refining && (KeyWaits() || (awaited ? search_open && SearchTimeUp() : CommitTimeUp())); }

// The scorer with the model read, or null. The caller holds the lock.
SentenceScorer* SearchScorer(const std::string& model) {
  if (model.empty() || !T9UsesKvScorer(model)) return nullptr;
  const auto resolved = ModelPathCache().Resolve(model);
  if (resolved.empty() || resolved.stem().string() != "t9_rerank") return nullptr;
  auto* s = SharedScorer().Ensure(resolved, T9NgramModel::Generation());
  return s && s->kv && s->own ? s : nullptr;
}
}  // namespace

bool T9ScoreSentencesSync(const std::string& model, const std::string& left_context,
                          const std::vector<std::string>& texts, std::vector<double>* scores, int min_characters) {
  if (model.empty() || texts.size() < 2 || !scores || !T9UsesKvScorer(model)) return false;
  if (refining && KeyWaits()) return false;  // a key waits: this candidate list is gone in a moment
  try {
    const auto resolved = ModelPathCache().Resolve(model);
    if (resolved.empty() || resolved.stem().string() != "t9_rerank") return false;
    const auto revision = T9NgramModel::Generation();
    auto& holder = SharedScorer();
    std::lock_guard<std::mutex> infer_lock(holder.infer_mutex);
    auto* s = holder.Ensure(resolved, revision);
    if (!s || !s->kv) return false;
    const auto key = [] { return refining && KeyWaits(); };
    *scores = s->ScoreSentences(left_context, texts, min_characters,
                                [] { return refining && (KeyWaits() || (search_open && SearchTimeUp())); }, key, T9TextAfter());
    if (key()) return false;  // perhaps stopped half way
    if (min_characters > 1) cyime::TypedText::Here().pronoun().Weigh(left_context, texts, scores);
    WeighRemoved(left_context, texts, scores);
    return scores->size() == texts.size();
  } catch (const std::exception& error) {
    LOG(ERROR) << "T9 sync sentence scoring unavailable: " << error.what();
    return false;
  }
}

namespace {
// The second model: 6 layers 768 wide (uer/gpt2-distil-chinese-cluecorpussmall, 60 M) or more, read by the same class as the
// rerank model. Public pools of the pause (CrossWOZ, KdConv, reviews: 4043 sentences a keyboard, host engine, 34 MB rerank;
// tools/ime_lab/second_opinion), best 4 within 6 of the first, share 1.5: first choice right nine keys 2957 -> 3099,
// 14 keys 3060 -> 3154, full pinyin 3341 -> 3396. Our own rerank models as the second gained a fifth of that: two models
// that learnt from the same text agree on what they get wrong.
// 2026-12-25, tried and not kept: 6 of them and share 3 chose right more often in the tune halves of formal text and CrossWOZ
// (second_sweep.py), but in the final half of CrossWOZ (10820) 14 keys lost 28 sentences, nine keys 12 (Sentence Eval
// 51684614452); formal text gained 5 to 10 of 3740.
constexpr size_t kSecondMost = 4;
constexpr double kSecondSpan = 6.0, kSecondShare = 1.5;
#if defined(CYIME_T9_WORK_COUNTERS)
// Host comparisons: CYIME_SECOND_SHARE (0: off), CYIME_SECOND_MOST, CYIME_SECOND_SPAN, CYIME_SECOND_CONTEXT=0 (read without
// the text before).
double SecondShare() { static const double v = Setting("CYIME_SECOND_SHARE", kSecondShare); return v; }
size_t SecondMost() { static const double v = Setting("CYIME_SECOND_MOST", kSecondMost); return static_cast<size_t>(v); }
double SecondSpan() { static const double v = Setting("CYIME_SECOND_SPAN", kSecondSpan); return v; }
bool SecondReadsContext() { static const bool v = Setting("CYIME_SECOND_CONTEXT", 1) != 0; return v; }
bool SecondHalved() { static const bool v = Setting("CYIME_SECOND_HALF", 1) != 0; return v; }
#else
double SecondShare() { return kSecondShare; }
size_t SecondMost() { return kSecondMost; }
double SecondSpan() { return kSecondSpan; }
bool SecondReadsContext() { return true; }
bool SecondHalved() { return true; }
#endif

struct SecondHolder {
  std::mutex mutex;                            // the model and its state; scoring holds it
  std::unique_ptr<cyime::T9RerankModel> model;  // null: none yet, or not to be had
  path file, failed;
  // Size and time of the file read (`file`) and of the one that could not be (`failed`; empty: there was none).
  std::string file_stamp, failed_stamp;
  std::atomic<bool> loading{false};
  std::thread loader;
  // Counted up by Release (under `mutex`): a read begun before it is thrown away when it ends, so that Release need not
  // wait for it (2026-12-25 review: closing the engine, restoring a backup, waited for 55 MB read on a low priority thread,
  // seconds on a slow phone). The holder is never destroyed, so that such a read may still end after the process began to
  // exit.
  uint64_t generation = 0;
  // Given back for want of memory (T9RestSecondModel): not read again before this, or the next pause would take it back.
  std::chrono::steady_clock::time_point rests_until{};
  static std::string Stamp(const path& at) {
    std::error_code error;
    if (!std::filesystem::is_regular_file(at, error)) return std::string();
    const auto size = std::filesystem::file_size(at, error);
    if (error) return std::string();
    const auto time = std::filesystem::last_write_time(at, error);
    if (error) return std::string();
    // Nanoseconds: Android's file clock counts in 128 bits, which std::to_string does not take (it did not compile there).
    const auto since = std::chrono::duration_cast<std::chrono::nanoseconds>(time.time_since_epoch());
    return std::to_string(size) + ":" + std::to_string(static_cast<long long>(since.count()));
  }
  // Ready to read `wanted`; false meanwhile (the first call starts reading it in the background).
  // 2026-12-25 review: the file taken away (the model removed in the app) takes the model out of memory too (about 60 MB)
  // and it is no longer asked; a file put there or replaced later is read then. A file that cannot be read is tried again
  // only once it changes, so a bad file is not read again at every pause.
  bool Ready(const path& wanted) {
    if (model && file == wanted) {
      if (Stamp(wanted) == file_stamp) return true;
      model.reset();
      file.clear();
    }
    if (loading.load() || std::chrono::steady_clock::now() < rests_until) return false;
    if (failed == wanted) {
      if (Stamp(wanted) == failed_stamp) return false;
      failed.clear();
    }
    std::error_code error;
    if (!std::filesystem::is_regular_file(wanted, error)) { failed = wanted; failed_stamp.clear(); return false; }
    const auto load = [this, wanted, began = generation] {
      const std::string stamp = Stamp(wanted);  // before reading: changed while read, it is read again
      std::unique_ptr<cyime::T9RerankModel> read;
      try {
        // In half the room: it only settles between a few sentences, and that came out the same.
        read = cyime::T9RerankModel::Load(wanted, SecondHalved());
      } catch (const std::exception& error) {
        LOG(ERROR) << "T9 second sentence model not read: " << error.what();
      }
      std::lock_guard<std::mutex> lock(mutex);
      if (began != generation) { loading = false; return; }  // released meanwhile: this one is not wanted any more
      if (read && read->vocabulary() == 8000 && read->places() >= 126) { model = std::move(read); file = wanted; file_stamp = stamp; }
      else { model.reset(); failed = wanted; failed_stamp = stamp; LOG(ERROR) << "T9 second sentence model unusable: " << wanted; }
      loading = false;
    };
    if (loader.joinable()) loader.join();
    loading = true;
#if defined(__ANDROID__) || defined(CYIME_SECOND_IN_BACKGROUND)  // the latter as on the phone, for the thread checker
    // No thread to be had (short of memory, the very case it is let go for): tried again later, not never again.
    try {
#if defined(__ANDROID__)
      loader = std::thread([this, load] { setpriority(PRIO_PROCESS, 0, 10); load(); });
#else
      loader = std::thread(load);
#endif
    } catch (const std::exception& error) {
      loading = false;
      LOG(ERROR) << "T9 second sentence model not read, no thread: " << error.what();
    }
    return false;
#else
    mutex.unlock();  // the caller holds it; on the host it is read at once, so that a run does not depend on the disk
    load();
    mutex.lock();
    return model && file == wanted;
#endif
  }
  // Without waiting for a read under way: it ends on its own and is thrown away. Until then `loading` keeps a new one
  // from starting beside it.
  // Whether there was a model in memory.
  bool Release(std::chrono::seconds rest = std::chrono::seconds(0)) {
    std::lock_guard<std::mutex> lock(mutex);
    // Closing the engine (no rest) does not end one; and with nothing to give back there is nothing to keep away.
    if (rest.count() > 0 && (model || loading.load())) rests_until = std::chrono::steady_clock::now() + rest;
    ++generation;
    if (loader.joinable()) loader.detach();
    const bool had = model != nullptr;
    model.reset();
    file.clear();
    failed.clear();
    file_stamp.clear();
    failed_stamp.clear();
    return had;
  }
};

SecondHolder& Second() {
  static SecondHolder* const holder = new SecondHolder;  // never destroyed: see `generation`
  return *holder;
}
// The second model's places hold the longest of the texts; the farthest characters before them go.
void KeepRoom(std::vector<int32_t>* context, const std::vector<std::vector<int32_t>>& texts, size_t places) {
  size_t longest = 0;
  for (const auto& text : texts) longest = std::max(longest, text.size());
  const size_t room = places > longest + 4 ? places - longest - 4 : 0;
  if (context->size() > room) context->erase(context->begin(), context->end() - room);
}
}  // namespace

bool T9SecondWanted(const std::string& model) {
  if (!(SecondShare() > 0)) return false;
  try {
    const auto resolved = ModelPathCache().Resolve(model);
    std::error_code error;
    return !resolved.empty() && std::filesystem::is_regular_file(resolved.parent_path() / "t9_second.onnx", error);
  } catch (const std::exception&) {
    return false;
  }
}

std::vector<size_t> T9SecondNear(const std::vector<double>& gains, size_t today) {
  std::vector<size_t> near;
  if (today >= gains.size()) return near;
  for (size_t i = 0; i < gains.size(); ++i)
    if (std::isfinite(gains[i]) && gains[i] >= gains[today] - SecondSpan()) near.push_back(i);
  std::stable_sort(near.begin(), near.end(), [&](size_t a, size_t b) { return gains[a] > gains[b]; });
  if (near.size() > SecondMost()) near.resize(SecondMost());
  return near;
}

size_t T9ChooseWithSecond(const std::string& model, const std::string& left_context, const std::vector<std::string>& texts,
                          const std::vector<double>& gains, const std::vector<char>& learned, size_t today) {
  if (texts.size() != gains.size() || learned.size() != texts.size() || today >= texts.size() || !(SecondShare() > 0)) return today;
  // A key or a commit waiting: today's choice, at once. The second model cannot stop half way (no cancel in Score), so it is
  // not started when a key came since the pause began, with or without a search open (short input, a slow phone that
  // declined the search, nine keys' own path), nor when a commit waits on the refinement and its time is up
  // (2026-12-25 review: the rerank model stops in these cases, the second model ran to the end).
  const auto waits = SecondHasToStop;
  if (waits()) return today;
  const std::vector<size_t> near = T9SecondNear(gains, today);
  if (near.size() < 2 || std::any_of(near.begin(), near.end(), [&](size_t i) { return learned[i] != 0; })) return today;
  try {
    const auto resolved = ModelPathCache().Resolve(model);
    if (resolved.empty()) return today;
    std::vector<int32_t> context, after;
    std::vector<std::vector<int32_t>> tokens;
    {
      // The characters as the rerank model has them (the same vocabulary).
      std::lock_guard<std::mutex> lock(SharedScorer().infer_mutex);
      const auto* s = SharedScorer().instance.get();
      if (!s || !s->kv || SharedScorer().loaded_path != resolved) return today;
      if (SecondReadsContext()) context = s->Tokens(ExtractTrailingHanContext(left_context));
      after = s->Tokens(T9TextAfter());
      for (size_t i : near) tokens.push_back(s->Tokens(texts[i]));
    }
    auto& second = Second();
    std::lock_guard<std::mutex> lock(second.mutex);
    if (!second.Ready(resolved.parent_path() / "t9_second.onnx")) return today;
    KeepRoom(&context, tokens, second.model->places());
    if (waits()) return today;  // the tokens and the lock took a while
    // A key coming while it reads: given up after the layer under way, today's choice (all NaN below).
    const auto scores = SentenceScorer::ReadWithAfter(second.model.get(), context, tokens, after, second.model->places(), waits);
#if defined(CYIME_T9_WORK_COUNTERS)
    // Offline comparisons of how many, how far and how much (tools/ime_lab/public_eval/second_sweep.py): every sentence
    // within 16 of today's choice with what both sides make of it.
    static std::FILE* const dump = [] { const char* name = std::getenv("CYIME_SECOND_DUMP"); return name && *name ? std::fopen(name, "a") : nullptr; }();
    if (dump) {
      std::vector<size_t> wide;
      std::vector<std::vector<int32_t>> all;
      {
        std::lock_guard<std::mutex> lock(SharedScorer().infer_mutex);
        const auto* s = SharedScorer().instance.get();
        for (size_t i = 0; s && i < texts.size(); ++i) {
          if (!std::isfinite(gains[i]) || gains[i] < gains[today] - 16) continue;
          wide.push_back(i);
          all.push_back(s->Tokens(texts[i]));
        }
      }
      const auto read = second.model->Score(context, all);
      std::fprintf(dump, "#\t%s\n", left_context.c_str());
      for (size_t k = 0; k < wide.size(); ++k)
        std::fprintf(dump, "%s\t%.4f\t%.4f\t%d\n", texts[wide[k]].c_str(), gains[wide[k]], read[k], wide[k] == today);
      std::fflush(dump);
    }
#endif
    size_t pick = today;
    double best = -std::numeric_limits<double>::infinity();
    for (size_t k = 0; k < near.size(); ++k) {
      if (!std::isfinite(scores[k])) return today;  // all of them or none
      const double value = gains[near[k]] + SecondShare() * scores[k];
      if (value > best) { best = value; pick = near[k]; }
    }
    return pick;
  } catch (const std::exception& error) {
    LOG(ERROR) << "T9 second sentence model unavailable: " << error.what();
    return today;
  }
}

bool T9SecondScores(const std::string& model, const std::string& left_context, const std::vector<std::string>& texts,
                    std::vector<double>* scores) {
  if (!scores || texts.empty() || !(SecondShare() > 0)) return false;
  // As in T9ChooseWithSecond: not with a key or a commit waiting, and given up between its layers when one comes. The
  // single word's choice is no sentence refinement (`refining` false): there a key queued since it began counts.
  const auto waits = [] { return KeyWaitsForWord() || SecondHasToStop(); };
  if (waits()) return false;
  try {
    const auto resolved = ModelPathCache().Resolve(model);
    if (resolved.empty()) return false;
    std::vector<int32_t> context, after;
    std::vector<std::vector<int32_t>> tokens;
    {
      std::lock_guard<std::mutex> lock(SharedScorer().infer_mutex);
      const auto* s = SharedScorer().instance.get();
      if (!s || !s->kv || SharedScorer().loaded_path != resolved) return false;
      if (SecondReadsContext()) context = s->Tokens(ExtractTrailingHanContext(left_context));
      after = s->Tokens(T9TextAfter());
      for (const auto& text : texts) {
        tokens.push_back(s->Tokens(text));
        if (tokens.back().empty() || tokens.back().size() > T9MostCharacters()) return false;
      }
    }
    auto& second = Second();
    std::lock_guard<std::mutex> lock(second.mutex);
    if (!second.Ready(resolved.parent_path() / "t9_second.onnx")) return false;
    KeepRoom(&context, tokens, second.model->places());
    if (waits()) return false;
    *scores = SentenceScorer::ReadWithAfter(second.model.get(), context, tokens, after, second.model->places(), waits);
    return scores->size() == texts.size() &&
           std::all_of(scores->begin(), scores->end(), [](double v) { return std::isfinite(v); });
  } catch (const std::exception& error) {
    LOG(ERROR) << "T9 second sentence model unavailable: " << error.what();
    return false;
  }
}

bool T9BeginSentenceSearch(const std::string& model, size_t keys, bool further) {
  // One more search in the same pause has what is left of its time, and no commit waits for it.
  if (further && search_open) return T9SearchMayAdd() && (search_reached_end = true);
  if (!refining || KeyWaits() || (kTimed && awaited && ms_per_key * static_cast<double>(keys) > kCommitMs)) return false;
  try {
    std::lock_guard<std::mutex> lock(SharedScorer().infer_mutex);
    auto* s = SearchScorer(model);
    if (!s) return false;
    s->own->Remember(kSearchedCharacters);
    search_open = true;
    search_reached_end = false;
    search_keys = std::max<size_t>(1, keys);
    search_began = Clock::now();
    return true;
  } catch (const std::exception& error) {
    LOG(ERROR) << "T9 sentence search unavailable: " << error.what();
    return false;
  }
}

bool T9ScoreBeginnings(const std::string& model, const std::string& left_context,
                       const std::vector<std::string>& texts, std::vector<double>* scores) {
  if (texts.empty() || !scores || KeyWaits()) return false;
  // The wider pass (T9SearchMayGoOn) stops for a commit at once: what is shown is what it commits.
  if (SearchTimeUp() || (search_reached_end && WiderTimeUp())) {
    // At least this slow: the next commit does not wait for a search of this length.
    if (!search_reached_end) ms_per_key = std::max(ms_per_key, 1.5 * MsSince(search_began) / static_cast<double>(search_keys));
    return false;
  }
  try {
    std::lock_guard<std::mutex> lock(SharedScorer().infer_mutex);
    auto* s = SearchScorer(model);
    if (!s) return false;
    // A key stops it between layers too: the wider pass reads up to 32 beginnings at once. Not a commit, which goes on with
    // what is there: stopping forgets what was read.
    *scores = s->ScoreOwn(left_context, texts, 1, [] { return KeyWaits(); });
    if (KeyWaits()) return false;
    cyime::TypedText::Here().pronoun().Weigh(left_context, texts, scores);
    WeighRemoved(left_context, texts, scores);
    return scores->size() == texts.size();
  } catch (const std::exception& error) {
    LOG(ERROR) << "T9 sentence search unavailable: " << error.what();
    return false;
  }
}

void T9SentenceSearchDone() {
  search_reached_end = true;
  const double took = MsSince(search_began) / static_cast<double>(search_keys);
  ms_per_key = ms_per_key > 0 ? 0.7 * ms_per_key + 0.3 * took : took;
}

bool T9SearchMayAdd() {
  if (!refining || awaited || KeyWaits() || commits_waiting.load(std::memory_order_relaxed) != commits_before) return false;
  return !kTimed || !search_open || 4 * MsSince(search_began) < 3 * kIdleMs;
}

bool T9SearchHasTime() { return search_open && !awaited && !KeyWaits() && !SearchTimeUp() && !WiderTimeUp(); }

bool T9SearchMayGoOn() {
  // The wider pass costs about three quarters of the first one again (host, 2026-12-25): begun later than half the time
  // there is, it would mostly be cut short, and the sentence the first one found would only show later.
  return T9SearchHasTime() && (!kTimed || 2 * MsSince(search_began) < kIdleMs);
}

void T9KeyWaiting(bool commit) { (commit ? commits_waiting : keys_waiting).fetch_add(1, std::memory_order_relaxed); }
void T9ListWaiting() { lists_waiting.fetch_add(1, std::memory_order_relaxed); }
void T9SetRefinementAwaited(bool value) { awaited_next = value; }
bool T9RefinementAwaited() { return awaited_next; }
void T9SetChoosingWords(bool active) {
  choosing_words = active;
  if (active) word_keys_before = keys_waiting.load(std::memory_order_relaxed);
}

bool T9SentenceModelLoaded(const std::string& model) {
#if defined(__ANDROID__)
  if (!T9UsesKvScorer(model)) return false;
  try {
    const auto resolved = ModelPathCache().Resolve(model);
    if (resolved.empty()) return false;
    {
      auto& holder = SharedScorer();
      // Busy: the worker is loading it or scoring with it, and the caller does not wait.
      std::unique_lock<std::mutex> lock(holder.infer_mutex, std::try_to_lock);
      if (!lock) return false;
      if (holder.instance && holder.loaded_path == resolved && holder.loaded_revision == T9NgramModel::Generation())
        return true;
      if (holder.failed_path == resolved && holder.failed_revision == T9NgramModel::Generation()) return false;
    }
    if (!scorer) scorer = std::make_unique<AsyncScorer>();
    scorer->Preload(resolved);
  } catch (const std::exception& error) {
    LOG(ERROR) << "T9 sentence model unavailable: " << error.what();
  }
  return false;
#else
  // Host replays read the model at once, so that a run does not depend on how fast the file is read.
  return T9SentenceModelAvailable(model);
#endif
}

namespace {
bool wanted = false, only_wanted = false;  // the refinement under way was asked for by T9WantRefinement alone
int whole_pause = 0;
}
void T9WantRefinement() { wanted = true; }
void T9ForgetWanted() { wanted = false; }
int T9SentenceRefinementState() { return wanted ? 2 : !requested || !scorer ? 0 : scorer->State(); }
void T9CancelSentenceScores() { requested = wanted = false; if (scorer) scorer->Cancel(); }
static void T9CancelWanted() { wanted = false; }
bool T9RefiningSentences() { return refining && (!only_wanted || whole_pause); }
bool T9InPause() { return refining; }
bool T9KeyCame() {
  return refining && (KeyWaits() || (!awaited && commits_waiting.load(std::memory_order_relaxed) != commits_before));
}
T9WholePause::T9WholePause() { ++whole_pause; }
T9WholePause::~T9WholePause() { --whole_pause; }
bool T9KeyWaitsForRefinement() { return refining && KeyWaits(); }
bool T9RefinementGaveWay() { return gave_way; }
void T9SetRefiningSentences(bool active) {
  refining = active;
  if (active) {
    gave_way = false;
    only_wanted = wanted;
    wanted = false;
    keys_before = keys_waiting.load(std::memory_order_relaxed);
    commits_before = commits_waiting.load(std::memory_order_relaxed);
    lists_before = lists_waiting.load(std::memory_order_relaxed);
    awaited = awaited_next;
    commit_waits = false;
    return;
  }
  awaited = false;
  if (!search_open) return;
  search_open = false;
  std::lock_guard<std::mutex> lock(SharedScorer().infer_mutex);
  if (SharedScorer().instance && SharedScorer().instance->own) SharedScorer().instance->own->Remember(0);
}
void T9RestSecondModel() {
  if (!Second().Release(std::chrono::minutes(3))) return;
  // The allocator keeps freed memory for the next one who asks: without this the process stays as large as before (glibc,
  // 2026-12-25: 139 MB before and after).
#if defined(__ANDROID__) && __ANDROID_API__ >= 28
  mallopt(M_PURGE, 0);
#elif defined(__GLIBC__)
  malloc_trim(0);
#endif
}
void T9ReleaseSentenceScorer() {
  Second().Release();
  scorer.reset();
  SharedScorer().Reset();
  ModelPathCache().Reset();
  grammar_loaded = false;
  refining = false;
  requested = false;
}
void T9SetGrammarStatus(bool loaded) { grammar_loaded = loaded; }
bool T9SentenceScorerReady() { return (scorer && scorer->Loaded()) || SharedScorer().instance != nullptr; }
std::string T9ScoringStatus() {
  std::string status = std::string("grammar=") + (grammar_loaded ? "ready" : "unavailable") +
      ";sentence=" + (scorer && !(SharedScorer().instance && scorer->Status() == "loading") ? scorer->Status()
                          : SharedScorer().instance ? "ready" : "not_requested");
  // Who computes the rerank model: its own code (phones, x86 with AVX2) or ONNX Runtime; the two differ by a few tenths
  // for a sentence, enough to turn a near tie (tests on the emulator). Only when the model is free this moment.
  auto& holder = SharedScorer();
  std::unique_lock<std::mutex> lock(holder.infer_mutex, std::try_to_lock);
  if (lock.owns_lock() && holder.instance && holder.instance->kv) status += holder.instance->own ? ";rerank=own" : ";rerank=onnx";
  return status;
}
}  // namespace rime
#endif
