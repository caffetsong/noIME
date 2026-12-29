// 他, 她 or 它: who is being written about does not change from one sentence to the next (2026-12-23).
//
// The three sound alike and mostly fit the same places, so the models give the commonest, 他, whoever the talk is of: a
// person writing about a woman corrected 他 in every sentence. A pick does not help the next sentence either; inside a
// sentence it counts as one use among thousands (learned_evidence.h 2.). But a person who used one of them uses the same
// one again: in the dialogues of KdConv and CrossWOZ 83 to 96 of 100 times, where 他 every time is right 33 to 73 times.
//
// So the sentence model's score of a sentence whose first 他/她/它 is another than the last one typed here is lowered by
// kPronounPull (ln units), which fades with the time since. Lowered, not the same one raised: that would favour 他 over 塔 and 踏
// too, about which this says nothing. It only orders sentences the engine made for the same keys; one the models find
// much likelier (它 for a thing by its verb) still leads. A word or a piece of a message (她的, 知道她) follows too since 2026-12-24
// (candidate_policy.cc): typed piece by piece, 他 came first again and again however often it was corrected.
//
// That holds within one conversation. With the last one of another conversation the sentences right fell from 1260 to
// 1130 of 2581 (nine keys), where they rise to 1513 within one; at half the pull 1213 and 1434. So a text field that may
// be another chat halves it (OtherField), and the caller forgets it with the app.
//
// What is kept: one character (and one for 他们/她们/它们) and when, in memory only. Nothing is counted, stored or sent, and what may not be learned
// (incognito, passwords) is not noted: this is part of TypedText (learned_context.h), whose callers see to that.
//
// Header only, no Rime types: unit tested in t9_test (test/recent_pronoun_test.cc).
#ifndef CYIME_RECENT_PRONOUN_H_
#define CYIME_RECENT_PRONOUN_H_

#include <chrono>
#include <cmath>
#include <cstddef>
#include <ctime>
#include <mutex>
#include <string>
#include <vector>

namespace cyime {

// tools/ime_lab/public_eval/build_pronoun_set.py, `tune` half: the sentences right rise until 4 or so and stay there,
// while those where the talk turns to another (13% of these) are lost more and more; 3 keeps most of both.
constexpr double kPronounPull = 3.0;
constexpr double kPronounHalfMinutes = 10.0;  // the talk may have moved on: half as much after this long

// Nothing typed here yet to follow (a new app, the first one of the talk): the models find 他 and 她 about as likely
// wherever they stand, so a sentence the engine made with 她 where it also made the same with 他 came first one time in
// three or so whoever was meant. Of two such the one with 她 loses kPronounDefault: 他 is written about far more often,
// and once 她 is typed or chosen the pull above takes over. 2026-12-26, offline on the sentences the pause chose among
// (Sentence Eval 51856172227, CPED `tune` half, 9103 sentences), first choice right, changed for the better / worse:
// at 0.75 nine keys +83 / -16, 14 keys +70 / -13, 26 keys (sentence weight 4, so twice as much) +85 / -22. CrossWOZ
// and formal sentences, where 她 is rare: +18 / -1 and +4 / -3 or so. 它 is not touched: CrossWOZ writes it of
// hotels by the hundred, the films of CPED hardly ever.
constexpr double kPronounDefault = 0.75;

// Minutes on a clock that goes on while the device sleeps.
inline double PronounMinutes() {
#if defined(CLOCK_BOOTTIME)
  timespec now{};
  if (clock_gettime(CLOCK_BOOTTIME, &now) == 0) return static_cast<double>(now.tv_sec) / 60.0;
#endif
  return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count() / 60.0;
}

// Where the first or the last 他/她/它 of `text` begins that stands for somebody or something (not the ones
// that are part of a word, 其他, 吉他, 维他命, 他人, 他国; in traditional characters too); std::string::npos for none. Each is three bytes.
inline size_t PronounAt(const std::string& text, bool first) {
  size_t found = std::string::npos;
  for (size_t at = 0; at + 3 <= text.size(); ++at) {
    const unsigned char lead = static_cast<unsigned char>(text[at]);
    if (lead != 0xE4 && lead != 0xE5) continue;
    if (text.compare(at, 3, "他") != 0 && text.compare(at, 3, "她") != 0 && text.compare(at, 3, "它") != 0) continue;
    const auto is = [&](size_t from, const char* c) { return text.compare(from, 3, c) == 0; };
    if (at >= 3) {
      if (is(at - 3, "吉") || is(at - 3, "维") || is(at - 3, "維") || is(at - 3, "排") || is(at - 3, "利")) continue;
      // 尤其她, 与其他去: there 其 belongs to the word before.
      if (is(at - 3, "其") && !(at >= 6 && (is(at - 6, "尤") || is(at - 6, "与") || is(at - 6, "極") || is(at - 6, "與") || is(at - 6, "极")))) continue;
    }
    if (at + 6 <= text.size() && (is(at + 3, "人") || is(at + 3, "乡") || is(at + 3, "鄉") || is(at + 3, "山"))) continue;
    // 他国, 他日, not 他国庆去, 他日子好.
    if (at + 6 == text.size() && (is(at + 3, "国") || is(at + 3, "國") || is(at + 3, "日"))) continue;
    if (at + 6 <= text.size() && (is(at + 3, "妈") || is(at + 3, "媽")) &&
        !(at + 9 <= text.size() && (is(at + 6, "妈") || is(at + 6, "媽")))) continue;  // 他妈的
    found = at;
    if (first) break;
  }
  return found;
}

// That one, or "".
inline std::string PronounIn(const std::string& text, bool first) {
  const size_t at = PronounAt(text, first);
  return at == std::string::npos ? std::string() : text.substr(at, 3);
}

// `text` with its first 他/她/它 as in `other`: what is left to compare of the two when that choice was made elsewhere.
inline std::string PronounAsIn(std::string text, const std::string& other) {
  const size_t at = PronounAt(text, true), its = PronounAt(other, true);
  if (at != std::string::npos && its != std::string::npos) text.replace(at, 3, other, its, 3);
  return text;
}

// Whether the 他/她/它 at `at` is 他们, 她们 or 它们.
inline bool PronounOfMany(const std::string& text, size_t at) { return text.compare(at + 3, 3, "们") == 0; }

// The last 他们/她们/它们 of `text`, its first character, or "".
inline std::string PronounOfManyIn(std::string text) {
  for (size_t at; (at = PronounAt(text, false)) != std::string::npos; text.resize(at))
    if (PronounOfMany(text, at)) return text.substr(at, 3);
  return std::string();
}

// One that was typed: its character ("": none), when, and how much it still counts (another text field, perhaps another chat).
struct PronounTyped {
  std::string which;
  double at = 0, share = 1.0;
};

// The one that `text`, typed after `before`, is likely to have where its first 他/她/它 stands ("": it has none, or not known),
// and how much a text with another loses. One named in the text before is the latest there is; else `last`, the last of any
// kind. 他们 follows only `many`, the last 他们/她们/它们: after 她 comes 他们 more often than 她们 (18 to 10 times in KdConv and
// CrossWOZ, after 它 138 to 53), and following the last of any kind 177 of 787 were wrong, this way 81.
inline std::string FollowPronoun(const std::string& before, const std::string& text, const PronounTyped& last,
                                 const PronounTyped& many, double now, double* pull) {
  *pull = 0;
  const size_t at = PronounAt(text, true);
  if (at == std::string::npos) return std::string();
  const bool of_many = PronounOfMany(text, at);
  const std::string named = of_many ? PronounOfManyIn(before) : PronounIn(before, false);
  if (!named.empty()) {
    *pull = kPronounPull;
    return named;
  }
  const PronounTyped& typed = of_many ? many : last;
  const double minutes = now - typed.at;
  if (!typed.which.empty()) *pull = kPronounPull * typed.share * (minutes > 0 ? std::exp2(-minutes / kPronounHalfMinutes) : 1.0);
  return typed.which;
}

// Lowers the scores of the sentences, typed after `before`, that turn to another one. A score that is not finite stays as it is.
// With nothing to follow, the sentences with 她 that the engine also made with 他 lose kPronounDefault.
inline void WeighPronouns(const std::string& before, const PronounTyped& last, const PronounTyped& many, double now,
                          const std::vector<std::string>& texts, std::vector<double>* scores) {
  if (!scores || scores->size() != texts.size()) return;
  for (size_t i = 0; i < texts.size(); ++i) {
    double pull = 0;
    const std::string follows = FollowPronoun(before, texts[i], last, many, now, &pull);
    if (!follows.empty()) {
      if (PronounIn(texts[i], true) != follows) (*scores)[i] -= pull;
    } else if (PronounIn(texts[i], true) == "她") {
      const std::string with_he = PronounAsIn(texts[i], "他");
      for (const auto& other : texts)
        if (other == with_he) { (*scores)[i] -= kPronounDefault; break; }
    }
  }
}

class RecentPronoun {
 public:
  // What was typed here. Text without one of them changes nothing.
  void Typed(const std::string& text, double now = PronounMinutes()) {
    const std::string last = PronounIn(text, false), many = PronounOfManyIn(text);
    if (last.empty()) return;
    std::lock_guard<std::mutex> lock(mutex_);
    last_ = {last, now, 1.0};
    if (!many.empty()) many_ = {many, now, 1.0};
  }

  // Another text field, perhaps another chat, perhaps the same one again: half, however often it is told.
  void OtherField() {
    std::lock_guard<std::mutex> lock(mutex_);
    last_.share = many_.share = 0.5;
  }

  std::string Follow(const std::string& before, const std::string& text, double* pull, double now = PronounMinutes()) const {
    std::lock_guard<std::mutex> lock(mutex_);
    return FollowPronoun(before, text, last_, many_, now, pull);
  }

  void Weigh(const std::string& before, const std::vector<std::string>& texts, std::vector<double>* scores,
             double now = PronounMinutes()) const {
    std::lock_guard<std::mutex> lock(mutex_);
    WeighPronouns(before, last_, many_, now, texts, scores);
  }

  void Clear() {
    std::lock_guard<std::mutex> lock(mutex_);
    last_ = many_ = PronounTyped();
  }

 private:
  mutable std::mutex mutex_;  // the editor is written on another thread than the engine's
  PronounTyped last_, many_;  // of any kind; of 他们, 她们, 它们
};

}  // namespace cyime

#endif  // CYIME_RECENT_PRONOUN_H_
