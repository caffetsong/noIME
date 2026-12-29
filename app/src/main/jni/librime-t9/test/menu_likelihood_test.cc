// The candidates that read all the keys, in the order of how likely each is (menu_likelihood.h).
#include <gtest/gtest.h>
#include <cmath>
#include <string>
#include <vector>
#include "menu_likelihood.h"

#include <fstream>
#include <sstream>

using cyime::kMenuMargin;
using cyime::kSlip;
using cyime::MenuAlternative;
using cyime::MenuKind;
using cyime::MergeByLikelihood;

namespace {
constexpr auto kWord = MenuKind::kTypedWord;
constexpr auto kSentence = MenuKind::kTypedSentence;
constexpr auto kFixed = MenuKind::kCorrected;
using Order = std::vector<size_t>;
}  // namespace

// 14 keys, gulide (GUlUDE) behind 鼓励的 (-14.0): the corrected 记录的 (-12.6 - slip), 估计得 (-12.3 - slip) and
// 孤寂的 (-14.7 - slip) stood second to fourth and 孤立的 was not offered. The sentences the keys spell as typed
// (护理的 -13.9, 孤立的 -14.5) are likelier than a slip to a likelier word, and come first.
TEST(MenuLikelihood, TheKeysAsTypedComeBeforeALikelierWordAKeyAway) {
  const std::vector<MenuAlternative> items = {
      {kFixed, -12.610 - kSlip},     // 0 记录的 (a corrected sentence, kept behind the first)
      {kSentence, -13.887},          // 1 护理的
      {kSentence, -14.518},          // 2 孤立的
      {kFixed, -12.269 - kSlip},     // 3 估计得
      {kFixed, -14.657 - kSlip},     // 4 孤寂的
  };
  size_t kept = 0;
  EXPECT_EQ(MergeByLikelihood(items, -14.012, false, kMenuMargin, &kept), (Order{1, 2, 0, 3, 4}));
  EXPECT_EQ(kept, 5u);
}

// A correction to a far more common word still comes before a rare word spelt as typed (26 keys, guansi behind
// 官司: 关系, a key away, before 关死): one number for both, not typed first as a rule. Measured: with corrected
// candidates behind the typed ones outright, the word meant after a slip lost a quarter of its score.
TEST(MenuLikelihood, ACommonWordAKeyAwayComesBeforeARareSentenceAsTyped) {
  const std::vector<MenuAlternative> items = {
      {kSentence, -19.0},            // 0 a rare reading of the keys as typed
      {kFixed, -9.0 - kSlip},        // 1 a common word one key away: -13.6
  };
  size_t kept = 0;
  EXPECT_EQ(MergeByLikelihood(items, -13.0, false, kMenuMargin, &kept), (Order{1, 0}));
  EXPECT_EQ(kept, 2u);
}

// Dictionary words the keys spell as typed (and words picked before, given as typed words) keep the order they
// have: the dictionaries' weights and the user's own choices decided it, and the word model is not asked again.
// Another list goes in front of them only where its next candidate is likelier than their next one.
TEST(MenuLikelihood, TypedWordsKeepTheirOrder) {
  const std::vector<MenuAlternative> items = {
      {kWord, -16.0},                // 0 first by the dictionary, rare by the model
      {kWord, -11.0},                // 1
      {kFixed, -10.0 - kSlip},       // 2: -14.6, before word 0, and then word 1 follows word 0 at once
      {kWord, -20.0},                // 3
  };
  size_t kept = 0;
  EXPECT_EQ(MergeByLikelihood(items, -10.0, false, kMenuMargin, &kept), (Order{2, 0, 1, 3}));
  EXPECT_EQ(kept, 4u);
  // Typed words stay however unlikely: nothing of theirs goes behind.
  const std::vector<MenuAlternative> rare = {{kWord, -40.0}, {kWord, -45.0}};
  EXPECT_EQ(MergeByLikelihood(rare, -10.0, false, kMenuMargin, &kept), (Order{0, 1}));
  EXPECT_EQ(kept, 2u);
}

// 26 keys, jiudianhui behind 酒店回: 馈线柜 (three keys off) stood second. A corrected candidate a thousand times
// less likely than the first candidate goes behind everything read ahead, in the order it stood. A sentence the
// keys spell as typed stays however unlikely (一天时间要冲两次电 behind 一天时间要充两次电).
TEST(MenuLikelihood, WhatIsAThousandTimesLessLikelyGoesBehind) {
  const double lead = -15.0;
  const std::vector<MenuAlternative> items = {
      {kFixed, -22.0 - 3 * kSlip},            // 0 馈线柜: three corrected syllables
      {kSentence, lead - kMenuMargin + 0.1},  // 1 just inside
      {kSentence, lead - kMenuMargin - 0.1},  // 2 as typed: stays
      {kFixed, -12.0 - kSlip},                // 3 a likely word one key away
      {kFixed, lead - kMenuMargin - 5.0},     // 4
  };
  size_t kept = 0;
  EXPECT_EQ(MergeByLikelihood(items, lead, false, kMenuMargin, &kept), (Order{3, 1, 2, 0, 4}));
  EXPECT_EQ(kept, 3u);
  // After a slip the first candidate itself is unlikely (the keys as typed read as nonsense), so every correction
  // is within the margin of it and stays.
  EXPECT_EQ(MergeByLikelihood({{kFixed, -12.0 - kSlip}, {kFixed, -20.0 - kSlip}}, -35.0, false, kMenuMargin, &kept),
            (Order{0, 1}));
  EXPECT_EQ(kept, 2u);
}

// A correction that leads (t9/slip_correction_margin) is followed by the keys as typed, whatever they score: what
// was typed is never further than the second place (2026-11-29, 「每次准确打出的拼音都会是在候选栏靠后的位置」).
TEST(MenuLikelihood, TheKeysAsTypedStayBehindACorrectionThatLeads) {
  const std::vector<MenuAlternative> items = {
      {kSentence, -30.0},   // 0 the typed sentence, far below the corrected first candidate
      {kSentence, -31.0},   // 1 another typed sentence: merged behind the correction
      {kFixed, -13.0 - kSlip},
  };
  size_t kept = 0;
  EXPECT_EQ(MergeByLikelihood(items, -10.0 - kSlip, true, kMenuMargin, &kept), (Order{0, 2, 1}));
  EXPECT_EQ(kept, 3u);
  // The same candidates behind a first candidate that is not a correction: the likelier correction comes first and
  // both sentences stay behind it.
  EXPECT_EQ(MergeByLikelihood(items, -10.0 - kSlip, false, kMenuMargin, &kept), (Order{2, 0, 1}));
  EXPECT_EQ(kept, 3u);
  // A typed word counts as the keys as typed too.
  EXPECT_EQ(MergeByLikelihood({{kFixed, -11.0 - kSlip}, {kWord, -30.0}, {kSentence, -12.0}}, -10.0 - kSlip, true,
                              kMenuMargin, &kept),
            (Order{1, 2, 0}));
  EXPECT_EQ(kept, 3u);
}

// 26 keys, jiusuanba behind 就算吧: the sentences that lost (就算八, 就算爸) were listed before the first sentence
// with its last character read another way (就算把), which is likelier than both. Sentences have no order of their
// own; words do, and a corrected candidate keeps its place among the corrected ones.
TEST(MenuLikelihood, TypedSentencesStandByLikelihood) {
  const std::vector<MenuAlternative> items = {
      {kSentence, -16.0},   // 0 就算八
      {kSentence, -17.0},   // 1 就算爸
      {kSentence, -12.0},   // 2 就算把
      {kFixed, -15.0},      // 3
      {kFixed, -14.0},      // 4: likelier than 3, but the corrected list keeps its order
  };
  size_t kept = 0;
  EXPECT_EQ(MergeByLikelihood(items, -11.0, false, kMenuMargin, &kept), (Order{2, 3, 4, 0, 1}));
  EXPECT_EQ(kept, 5u);
}

TEST(MenuLikelihood, NothingToMerge) {
  size_t kept = 7;
  EXPECT_TRUE(MergeByLikelihood({}, -10.0, false, kMenuMargin, &kept).empty());
  EXPECT_EQ(kept, 0u);
  EXPECT_EQ(MergeByLikelihood({{kSentence, -11.0}}, -10.0, false, kMenuMargin, nullptr), (Order{0}));
  // Equal scores: typed words, then typed sentences, then corrections.
  EXPECT_EQ(MergeByLikelihood({{kFixed, -11.0}, {kSentence, -11.0}, {kWord, -11.0}}, -10.0, false, kMenuMargin, &kept),
            (Order{2, 1, 0}));
}

// 2026-12-15 (「我不想在没展开的时候让整个屏幕全被整句占满，我还是希望选一些词的…打五六个字儿的整句都占据了大半个屏幕」):
// the shorter the first sentence, the more sentences may follow it; none behind five characters or more.
TEST(MenuLikelihood, FewerSentencesBehindALongerOne) {
  EXPECT_EQ(cyime::MoreSentences(9, 2), 3);
  EXPECT_EQ(cyime::MoreSentences(9, 3), 2);
  EXPECT_EQ(cyime::MoreSentences(9, 4), 1);
  EXPECT_EQ(cyime::MoreSentences(9, 5), 0);
  EXPECT_EQ(cyime::MoreSentences(9, 12), 0);
  EXPECT_EQ(cyime::MoreSentences(9, 0), 0);
  // Not set: t9/menu_sentences alone decides, as before.
  EXPECT_GT(cyime::MoreSentences(0, 12), 1000);
}

TEST(MenuLikelihood, TheSlipCostIsRimesOwn) {
  EXPECT_NEAR(kSlip, -std::log(0.01), 1e-12);  // syllabifier.cc kCorrectionCredibility
  EXPECT_NEAR(kMenuMargin, std::log(1000.0), 1e-12);
}

#ifdef CYIME_RIME_PATCH
namespace {
std::string ReadAll(const std::string& path) {
  std::ifstream in(path);
  std::stringstream text;
  text << in.rdbuf();
  return text.str();
}
}  // namespace

// The rule is only worth its tests while the engine uses it: both copies of the Rime patch limit the sentences by
// the first one's length, the menu is ordered by it, and the schemes that are meant to turn it on do.
TEST(MenuLikelihood, RimeAndTheMenuUseIt) {
  for (const char* path : {CYIME_RIME_PATCH, CYIME_RIME_PATCH_TWIN}) {
    const std::string patch = ReadAll(path);
    ASSERT_FALSE(patch.empty()) << path;
    EXPECT_NE(patch.find("cyime::MoreSentences(t9_menu_sentence_chars_, "), std::string::npos) << path;
    EXPECT_NE(patch.find("if (static_cast<int>(at) >= t9_menu_sentences_ || more <= 0) break;"), std::string::npos)
        << path;
  }
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string options = ReadAll(jni + "/cyime_rime/t9_script_options.cc");
  ASSERT_FALSE(options.empty());
  EXPECT_NE(options.find("config->GetInt(\"t9/menu_sentence_chars\", &t9_menu_sentence_chars_);"), std::string::npos);
  const std::string policy = ReadAll(jni + "/librime_jni/candidate_policy.cc");
  ASSERT_FALSE(policy.empty());
  EXPECT_NE(policy.find("if (context.likelihood && !numeric) OrderByLikelihood(context);"), std::string::npos);
  EXPECT_NE(policy.find("cyime::MergeByLikelihood(items, likelihood(lead), Corrected(lead), cyime::kMenuMargin, &kept)"),
            std::string::npos);
  EXPECT_NE(policy.find("engine_->schema()->config()->GetBool(\"t9/menu_by_likelihood\", &menu_by_likelihood_);"),
            std::string::npos);
  // 26 keys (written by the build) and 14 keys turn it on; nine keys and double pinyin are not measured yet.
  const std::string root = jni + "/../../../..";
  const std::string fourteen = ReadAll(root + "/app/src/main/assets/rime_chinese/pinyin_14jian.schema.yaml");
  ASSERT_FALSE(fourteen.empty());
  for (const char* line : {"\n  menu_by_likelihood: true\n", "\n  menu_sentences: 5\n", "\n  menu_sentence_chars: 9\n",
                           "\n  menu_sentence_margin: 6.9\n"})
    EXPECT_NE(fourteen.find(line), std::string::npos) << line;
  const std::string build = ReadAll(root + "/app/build-logic/tasks-chinese.gradle.kts");
  ASSERT_FALSE(build.empty());
  for (const char* line : {"\"  menu_by_likelihood: true\\n\" +", "\"  menu_sentences: 5\\n\" +",
                           "\"  menu_sentence_chars: 9\\n\" +", "\"  menu_sentence_margin: 6.9\\n\" +"})
    EXPECT_NE(build.find(line), std::string::npos) << line;
}
// Nine keys: a second sentence far behind the first for its length is not listed, and a first sentence of several
// model words is weighed as those words (2026-12-21: 大孩子和 second for 324249443, 大宅 before 打一次 for 329424).
TEST(MenuLikelihood, NineKeysLeaveOutASentenceFarBehind) {
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string options = ReadAll(jni + "/cyime_rime/t9_script_options.cc");
  ASSERT_FALSE(options.empty());
  EXPECT_NE(options.find("config->GetDouble(\"t9/display_sentence_margin\", &t9_display_sentence_margin_);"),
            std::string::npos);
  const std::string decoder = ReadAll(jni + "/cyime_rime/t9_joint_decoder.cc");
  ASSERT_FALSE(decoder.empty());
  EXPECT_NE(decoder.find("return gap > o.t9_display_sentence_margin_ * static_cast<double>(characters);"),
            std::string::npos);
  EXPECT_NE(decoder.find("if (!sentences->empty() && !extra && far_behind(item.first)) break;"), std::string::npos);
  // A pre-pause #1 sentence displaced by pause reranking stays in the menu and is not dropped by far_behind.
  EXPECT_NE(decoder.find("const bool kept_vowel = position == demoted || path.displaced || (rerank_displaced && item.first == 0);"),
            std::string::npos);
  // Words in a row keep the first place over a likelier dictionary word only when the model clearly prefers them.
  EXPECT_NE(decoder.find("if (o.t9_ngram_->Start(other.id, sentence_start) + kClearly >"), std::string::npos);
  const std::string nine = ReadAll(jni + "/../../../../app/src/main/assets/rime_chinese/t9_pinyin.schema.yaml");
  ASSERT_FALSE(nine.empty());
  EXPECT_NE(nine.find("\n  display_sentence_margin: 2.0\n"), std::string::npos);
  EXPECT_NE(nine.find("\n  display_sentences: 2\n"), std::string::npos);
}
// Nine keys spell a common mixed word's syllable (capitals followed by pinyin: B站 = Bzhan) as the keys of its
// lowercase letters, so the word joins sentences (2026-12-21, 待办 A146: 2942648652433 read 啊笑过来的). The rule
// lists the syllables (the build checks the list against the dictionary), stands before the digits are derived, and
// takes neither every capital syllable (looked up on every press) nor capitals alone (PPT, GMAT came up inside
// everyday sentences).
TEST(MenuLikelihood, NineKeysSpellCommonWordsThatStartWithALetter) {
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string nine = ReadAll(jni + "/../../../../app/src/main/assets/rime_chinese/t9_pinyin.schema.yaml");
  ASSERT_FALSE(nine.empty());
  const auto rule = nine.find("\n    - derive/^(AAAji|");
  const auto digits = nine.find("\n    - derive/[abc]/2/\n");
  ASSERT_NE(rule, std::string::npos);
  ASSERT_NE(digits, std::string::npos);
  EXPECT_LT(rule, digits);
  const std::string line = nine.substr(rule + 1, nine.find('\n', rule + 1) - rule - 1);
  EXPECT_EQ(line.rfind(")$/\\L$1/"), line.size() - 8);
  for (const char* syllable : {"|Bzhan|", "|Txu|", "|Upan|", "|Cpan|", "|Kge|"})
    EXPECT_NE(line.find(syllable), std::string::npos) << syllable;
  for (const char* syllable : {"|PPT|", "|GMAT|", "|USBjie|", "|bzhan|"})
    EXPECT_EQ(line.find(syllable), std::string::npos) << syllable;
  EXPECT_EQ(nine.find("derive/^(.*[A-Z].*)$"), std::string::npos);
  EXPECT_EQ(nine.find("derive/^([A-Z]+[a-z]+)$"), std::string::npos);
  // The words come from the build's cyime_mixed dictionary, which writes such syllables and compares the list.
  const std::string build = ReadAll(jni + "/../../../../app/build-logic/tasks-chinese.gradle.kts");
  ASSERT_FALSE(build.empty());
  EXPECT_NE(build.find("sentenceMixedWords.any { it.startsWith(\"B站\\tBzhan\\t\") }"), std::string::npos);
  EXPECT_NE(build.find("readLines().contains(nineKeyRule)"), std::string::npos);
}
#endif  // CYIME_RIME_PATCH
