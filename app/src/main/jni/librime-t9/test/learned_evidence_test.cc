// What a learned word weighs (learned_evidence.h), and that the Rime patch and the sentence scorers use it.
// 2026-12-14 P0: with a real user dictionary the first choice of 650 chat sentences fell from 544 to 507 on 26 keys.
#include <gtest/gtest.h>
#include <cmath>
#include <fstream>
#include <limits>
#include <sstream>
#include <string>
#include "learned_evidence.h"

using cyime::LearnedBonus;
using cyime::LearnedCodeWeight;
using cyime::LearnedKeysScore;
using cyime::LearnedTextBonus;
using cyime::LearnedWeight;
using cyime::CodePickWorth;
using cyime::LettersPickWeight;

namespace {
// What the schemes set (SchemesTurnItOn checks the number).
const double kPrior = 3000, kCodePrior = 10;
const double kNone = -std::numeric_limits<double>::infinity();
}

// Whether the dictionary itself has a learned word is read from what is left of its sentence weight without the picks.
TEST(LearnedEvidence, DictionaryKnowsAWordAboveTheUnknownWeight) {
  const double weight = -6.2, learned = LearnedWeight(weight, 3.0, kPrior), bonus = LearnedBonus(weight, learned);
  EXPECT_TRUE(cyime::DictionaryKnows(3.0, learned, bonus));
  // A word only the user dictionary has is weighed from an unknown word's weight: nothing is left above it.
  const double made = LearnedWeight(kNone, 3.0, kPrior);
  EXPECT_FALSE(cyime::DictionaryKnows(3.0, made, LearnedBonus(kNone, made)));
  EXPECT_FALSE(cyime::DictionaryKnows(0.0, weight, 0.0)) << "no evidence was worked out for it";
}

// Learning adds: a learned word is never below the same dictionary word, on either scale.
TEST(LearnedEvidence, NeverBelowTheDictionaryWord) {
  for (double weight : {-0.34, -2.07, -5.0, -9.0, -13.0})
    for (double evidence : {0.0, 0.01, 0.1, 1.0, 25.0, 344.0}) {
      EXPECT_GE(LearnedWeight(weight, evidence, kPrior), weight);
      EXPECT_GE(LearnedCodeWeight(weight, evidence, 0.05, kCodePrior, kPrior), LearnedWeight(weight, evidence, kPrior));
      EXPECT_GE(LearnedBonus(weight, LearnedWeight(weight, evidence, kPrior)), 0.0);
    }
  EXPECT_DOUBLE_EQ(LearnedWeight(-2.07, 0.0, kPrior), -2.07);
}

// The 12-14 report: 的 weighed -3.70 as a learned word against -0.34 in the dictionary and 是 -5.14 against -1.33.
// Hundreds of picks of a word the dictionary already finds common barely move it inside a sentence.
TEST(LearnedEvidence, CommonWordsKeepTheirDictionaryWeight) {
  const double de = LearnedWeight(-0.34, 300.0, kPrior);
  EXPECT_GE(de, -0.34);
  EXPECT_LT(LearnedBonus(-0.34, de), 0.5);
  const double shi = LearnedWeight(-1.33, 300.0, kPrior);
  EXPECT_LT(LearnedBonus(-1.33, shi), 0.5);
}

// More picks, more weight; and a rare word picked often rises more than a common one picked as often.
TEST(LearnedEvidence, GrowsWithPicks) {
  double last = LearnedWeight(-7.0, 0.0, kPrior);
  for (double evidence : {0.1, 1.0, 5.0, 25.0, 100.0}) {
    const double now = LearnedWeight(-7.0, evidence, kPrior);
    EXPECT_GT(now, last);
    last = now;
  }
  EXPECT_GT(LearnedBonus(-7.0, LearnedWeight(-7.0, 25.0, kPrior)), LearnedBonus(-2.0, LearnedWeight(-2.0, 25.0, kPrior)));
}

// His 吗/嘛 rule: picking the wrong one once and the right one once restores the order, and a few picks of one word
// do not pass a word used hundreds of times.
TEST(LearnedEvidence, SymmetricAndLongUseHolds) {
  const double sum = std::exp(-2.07) + std::exp(-5.0);
  const double ma = -2.07, ma2 = -5.0;  // 吗, 嘛
  EXPECT_GT(LearnedCodeWeight(ma, 344.0, sum, kCodePrior, kPrior), LearnedCodeWeight(ma2, 3.0, sum, kCodePrior, kPrior));
  EXPECT_GT(LearnedWeight(ma, 344.0, kPrior), LearnedWeight(ma2, 3.0, kPrior));
  // Two words the dictionary finds equally likely: one pick each leaves them equal, whichever came first.
  EXPECT_DOUBLE_EQ(LearnedCodeWeight(-6.0, 1.0, 0.01, kCodePrior, kPrior), LearnedCodeWeight(-6.0, 1.0, 0.01, kCodePrior, kPrior));
  EXPECT_GT(LearnedCodeWeight(-6.0, 2.0, 0.01, kCodePrior, kPrior), LearnedCodeWeight(-6.0, 1.0, 0.01, kCodePrior, kPrior));
}

// Among the words of the same letters a pick counts for more than inside a sentence: one pick passes a word the
// dictionary finds about as likely (同时 after 同事), not one it finds ten times as likely (指导 after 知道).
TEST(LearnedEvidence, PickOfTheLettersDecidesCloseWords) {
  const double close_first = std::log(0.0055), close_second = std::log(0.0049);
  const double close_sum = 0.0055 + 0.0049 + 0.0006;
  EXPECT_GT(LearnedCodeWeight(close_second, 1.0, close_sum, kCodePrior, kPrior), close_first);
  const double far_first = std::log(0.02), far_second = std::log(0.002);
  const double far_sum = 0.02 + 0.002 + 0.001;
  EXPECT_LT(LearnedCodeWeight(far_second, 1.0, far_sum, kCodePrior, kPrior), far_first);
  EXPECT_GT(LearnedCodeWeight(far_second, 10.0, far_sum, kCodePrior, kPrior), far_first);
}

// A word the dictionary does not have: its picks alone, and no weight at all once none is left.
TEST(LearnedEvidence, WordOutsideTheDictionary) {
  EXPECT_DOUBLE_EQ(LearnedWeight(kNone, 3.0, kPrior), std::log(3.0 / kPrior));
  EXPECT_FALSE(std::isfinite(LearnedWeight(kNone, 0.0, kPrior)));
  EXPECT_DOUBLE_EQ(LearnedBonus(kNone, LearnedWeight(kNone, 0.0, kPrior)), 0.0);
  EXPECT_GT(LearnedBonus(kNone, LearnedWeight(kNone, 3.0, kPrior)), 0.0);
  EXPECT_DOUBLE_EQ(LearnedCodeWeight(kNone, 3.0, 0.0, kCodePrior, kPrior), LearnedWeight(kNone, 3.0, kPrior));
}

// The word model scores the text, not the reading: a rare reading of a common character picked a few times (呢
// read ni) gets the small bonus of the common character, not the large one of the rare reading. Where the model knows no
// better than the dictionary the bonus is the dictionary's.
TEST(LearnedEvidence, BonusIsMeasuredFromTheTextTheModelScores) {
  const double user = 3.0 / kPrior;
  const double rare_reading = std::log(2e-6), text_in_model = std::log(3e-3);
  const double bonus = LearnedBonus(rare_reading, LearnedWeight(rare_reading, 3.0, kPrior));
  EXPECT_GT(bonus, 6.0);
  const double of_text = LearnedTextBonus(bonus, user, text_in_model);
  EXPECT_NEAR(of_text, std::log1p(user / 3e-3), 1e-9);
  EXPECT_LT(of_text, 0.3);
  EXPECT_DOUBLE_EQ(LearnedTextBonus(bonus, user, std::log(1e-7)), bonus);
  EXPECT_DOUBLE_EQ(LearnedTextBonus(bonus, user, kNone), bonus);
  EXPECT_DOUBLE_EQ(LearnedTextBonus(0.0, user, text_in_model), 0.0);
  for (double model : {-20.0, -12.0, -8.0, -4.0, -1.0}) {
    EXPECT_GE(LearnedTextBonus(bonus, user, model), 0.0);
    EXPECT_LE(LearnedTextBonus(bonus, user, model), bonus);
  }
}

// Keys that spell several readings (nine keys): a pick of a word that reads all the keys is one pick among everything
// the keys were decoded as, worth kCodePrior picks. One pick passes a line up to a tenth of the sum likelier and no
// more; picked as often, two words stand as the model had them; a line never loses by its picks.
TEST(LearnedEvidence, PickOfTheKeysCountsAmongAllTheirReadings) {
  const double first = std::log(0.40), second = std::log(0.35), third = std::log(0.25), sum = 0.0;  // ln(1)
  EXPECT_GT(LearnedKeysScore(second, 1.0, sum, kCodePrior), first);
  const double far_first = std::log(0.80), far_second = std::log(0.05), far_sum = std::log(0.80 + 0.05 + 0.15);
  EXPECT_LT(LearnedKeysScore(far_second, 1.0, far_sum, kCodePrior), far_first);
  EXPECT_LT(LearnedKeysScore(far_second, 3.0, far_sum, kCodePrior), far_first);
  EXPECT_GT(LearnedKeysScore(far_second, 10.0, far_sum, kCodePrior), far_first);
  EXPECT_GT(LearnedKeysScore(first, 2.0, sum, kCodePrior), LearnedKeysScore(second, 2.0, sum, kCodePrior));
  EXPECT_GT(LearnedKeysScore(third, 2.0, sum, kCodePrior), LearnedKeysScore(third, 1.0, sum, kCodePrior));
  EXPECT_DOUBLE_EQ(LearnedKeysScore(third, 0.0, sum, kCodePrior), third);
  EXPECT_GE(LearnedKeysScore(third, 1e-9, sum, kCodePrior), third);
  EXPECT_DOUBLE_EQ(LearnedKeysScore(kNone, 3.0, sum, kCodePrior), std::log(3.0 / kCodePrior));
}

// 2026-12-15, the nine-key patch that did not pass the engine gate: with a seed user dictionary a word picked twice
// (9426) took the first place of a word the model finds many times likelier, because a pick was worth a third of
// everything the keys or letters can be. A few picks do not pass a clearly more usual word, on the keys (nine keys)
// or among the words of the same letters (26 and 14 keys); many picks do; and picking the usual word as often brings
// it back, however many that is.
TEST(LearnedEvidence, AFewPicksDoNotPassAClearlyMoreUsualWord) {
  const double usual = 0.30, rare = 0.02, rest = 0.68;
  const double keys_sum = std::log(usual + rare + rest);
  for (double picks : {1.0, 2.0})
    EXPECT_LT(LearnedKeysScore(std::log(rare), picks, keys_sum, kCodePrior), std::log(usual)) << picks;
  EXPECT_GT(LearnedKeysScore(std::log(rare), 2.0, keys_sum, 3.0), std::log(usual)) << "a third for each pick did";
  EXPECT_GT(LearnedKeysScore(std::log(rare), 17.0, keys_sum, kCodePrior), std::log(usual));
  EXPECT_GT(LearnedKeysScore(std::log(usual), 17.0, keys_sum, kCodePrior),
            LearnedKeysScore(std::log(rare), 17.0, keys_sum, kCodePrior));
  // The same among the words of one spelling, in the dictionary's units (their sum 0.01).
  const double code_sum = 0.01;
  const double usual_weight = std::log(usual * code_sum), rare_weight = std::log(rare * code_sum);
  for (double picks : {1.0, 2.0})
    EXPECT_LT(LearnedCodeWeight(rare_weight, picks, code_sum, kCodePrior, kPrior), usual_weight) << picks;
  EXPECT_GT(LearnedCodeWeight(rare_weight, 2.0, code_sum, 3.0, kPrior), usual_weight);
  EXPECT_GT(LearnedCodeWeight(rare_weight, 17.0, code_sum, kCodePrior, kPrior), usual_weight);
  EXPECT_GT(LearnedCodeWeight(usual_weight, 17.0, code_sum, kCodePrior, kPrior),
            LearnedCodeWeight(rare_weight, 17.0, code_sum, kCodePrior, kPrior));
}

// 6. (GitHub #1262): typed as initials (dt) the letters read every word of d- t-. Before, three picks of 炖汤 typed in
// full were worth three tenths of its own homophones (dun tang) and it stayed 23rd for dt; now they are worth three
// tenths of what dt reads. Spelt in full the two sums are the same and nothing changes; it never lowers a weight.
TEST(LearnedEvidence, PicksCountAmongWhatInitialsRead) {
  // The weights of rime_ice's base dictionary (count / 1e8): 炖汤 10386, 冬天 664170.
  const double abbreviation = std::log(0.5) * 2;            // two syllables typed as initials
  const double code_sum = 1.1e-4;                            // 炖汤 and its homophones
  const double word = std::log(1.0386e-4);                   // 炖汤 itself
  const double letters_sum = 0.05 * std::exp(abbreviation);  // every word of d- t-, as the list of dt has them
  const double usual = std::log(6.6417e-3) + abbreviation;   // 冬天, 13 % of them
  const double worth = CodePickWorth(code_sum, kCodePrior, kPrior) * std::exp(abbreviation);
  const double before = LearnedCodeWeight(word, 2.9, code_sum, kCodePrior, kPrior) + abbreviation;
  EXPECT_LT(before, usual) << "three picks did nothing for the initials";
  const double after = LettersPickWeight(before, 2.9, letters_sum, kCodePrior, worth);
  EXPECT_GT(after, usual) << "three picks pass a word that is 13 % of the initials";
  EXPECT_LT(LettersPickWeight(before, 2.9, letters_sum, kCodePrior, worth), std::log(0.4 * letters_sum))
      << "and not one that is 40 % of them (怎么 for zm)";
  // Spelt in full: the letters read the word's own code, nothing is missing.
  const double spelt = LearnedCodeWeight(word, 2.9, code_sum, kCodePrior, kPrior);
  EXPECT_DOUBLE_EQ(LettersPickWeight(spelt, 2.9, code_sum, kCodePrior, CodePickWorth(code_sum, kCodePrior, kPrior)), spelt);
  // Never lower, nothing without choices or a sum.
  EXPECT_DOUBLE_EQ(LettersPickWeight(before, 2.9, letters_sum / 1000, kCodePrior, worth), before);
  EXPECT_DOUBLE_EQ(LettersPickWeight(before, 0.0, letters_sum, kCodePrior, worth), before);
  EXPECT_DOUBLE_EQ(LettersPickWeight(before, 2.9, 0.0, kCodePrior, worth), before);
  EXPECT_DOUBLE_EQ(LettersPickWeight(kNone, 1.0, 0.1, kCodePrior, 0.0), std::log(0.01));
  // More picks, more weight; it stays below what the choices alone could reach (a share of the letters).
  EXPECT_LT(LettersPickWeight(before, 1.0, letters_sum, kCodePrior, worth),
            LettersPickWeight(before, 2.9, letters_sum, kCodePrior, worth));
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

// 5.: what the choices made on some keys leave. A habit of any size gives the place back after about a dozen picks
// of the other word, one wrong pick is undone by one pick back, and a word still chosen four times in five stays.
TEST(LearnedEvidence, ChoicesOnTheSameKeysAreBounded) {
  EXPECT_NEAR(cyime::EvidenceMost(), 20.0, 1e-9);
  EXPECT_NEAR(cyime::EvidenceOfPicks(1), 1.0, 1e-9);
  EXPECT_NEAR(cyime::EvidenceOfPicks(3), 2.8525, 1e-4);
  EXPECT_LT(cyime::EvidenceOfPicks(30), cyime::EvidenceOfPicks(300));
  EXPECT_LE(cyime::EvidenceOfPicks(1e6), cyime::EvidenceMost());
  EXPECT_EQ(cyime::EvidenceOfPicks(0), 0.0);
  // Picks in a row under the rule are what a count of that many is read as.
  double word = 0;
  for (int i = 0; i < 30; ++i) word = cyime::EvidenceAfterChoice(word, 1, true);
  EXPECT_NEAR(word, cyime::EvidenceOfPicks(30), 1e-9);
  for (double stored : {10.0, 30.0, 100.0, 1000.0}) {
    double habit = cyime::EvidenceOfPicks(stored), other = 0;
    int picks = 0;
    while (other <= habit && picks < 100) {
      habit = cyime::EvidenceAfterChoice(habit, 1, false);
      other = cyime::EvidenceAfterChoice(other, 1, true);
      ++picks;
    }
    EXPECT_LE(picks, 14) << "a word stored " << stored << " times";
    EXPECT_GE(picks, stored >= 30 ? 10 : 4) << "a habit of " << stored << " is not undone by a few picks";
  }
  // One wrong pick, one pick back: the order is what it was.
  double a = cyime::EvidenceOfPicks(5), b = cyime::EvidenceOfPicks(4);
  b = cyime::EvidenceAfterChoice(b, 1, true), a = cyime::EvidenceAfterChoice(a, 1, false);
  a = cyime::EvidenceAfterChoice(a, 1, true), b = cyime::EvidenceAfterChoice(b, 1, false);
  EXPECT_GT(a, b);
  // Four choices in five: the habit never falls behind.
  double mostly = 0, sometimes = 0;
  for (int i = 0; i < 1000; ++i) {
    const bool first = i % 5 != 4;
    mostly = cyime::EvidenceAfterChoice(mostly, 1, first);
    sometimes = cyime::EvidenceAfterChoice(sometimes, 1, !first);
    if (i >= 5) ASSERT_GT(mostly, sometimes) << i;
  }
  // A word inside a longer commit counts a tenth.
  EXPECT_NEAR(cyime::EvidenceAfterChoice(0, 0.1, true), 0.1, 1e-12);
}

// The rule is only worth its test while Rime weighs learned words with it and gives them nothing else, in both copies
// of the patch: no place taken from a dictionary word in the sentence graph, no place before every dictionary word.
TEST(LearnedEvidence, RimePatchUsesTheRule) {
  for (const char* path : {CYIME_RIME_PATCH, CYIME_RIME_PATCH_TWIN}) {
    const std::string patch = ReadAll(path);
    ASSERT_FALSE(patch.empty()) << path;
    EXPECT_NE(patch.find("cyime::LearnedWeight("), std::string::npos) << path;
    EXPECT_NE(patch.find("cyime::LearnedCodeWeight("), std::string::npos) << path;
    EXPECT_NE(patch.find("if (join_learned) learned_words.swap(homophones);"), std::string::npos)
        << path << ": learned words are counted against the dictionary's places in the sentence graph again";
    EXPECT_NE(patch.find("if (user_exact == word_exact)"), std::string::npos)
        << path << ": learned words come before dictionary words whatever they weigh again";
    EXPECT_NE(patch.find("cyime::LearnedCodeWeight(dictionary, entry->choices,"), std::string::npos)
        << path << ": the words of one set of keys go by the long-run use again, which only grows (9443)";
    EXPECT_NE(patch.find("user_dict_->YieldOthers("), std::string::npos)
        << path << ": a choice no longer counts against the other learned words of its keys";
    EXPECT_NE(patch.find("cyime::LettersPickWeight(entry.weight, entry.choices, letters_sum,"), std::string::npos)
        << path << ": a word typed as initials counts its picks against its own homophones only again (#1262)";
  }
}

// The sentence scorers add the picks as a bonus and keep no sentence from the sentence model for a learned word.
TEST(LearnedEvidence, SentenceScorersUseTheRule) {
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string rescore = ReadAll(jni + "/cyime_rime/t9_sentence_rescore.cc");
  ASSERT_FALSE(rescore.empty());
  EXPECT_NE(rescore.find("learned_share * learned_bonus(sentence)"), std::string::npos);
  EXPECT_NE(rescore.find("(learned_out && w.commit_count > 0)"), std::string::npos);
  const std::string joint = ReadAll(jni + "/cyime_rime/t9_joint_decoder.cc");
  ASSERT_FALSE(joint.empty());
  EXPECT_NE(joint.find("o.t9_learned_evidence_share_ * cyime::LearnedTextBonus("), std::string::npos);
  EXPECT_NE(rescore.find("cyime::LearnedTextBonus("), std::string::npos);
  // Nine keys: picks of the whole input are counted among the lines of the keys, and the rule that held a word
  // picked once behind a frequent one is off with it.
  EXPECT_NE(joint.find("cyime::LearnedKeysScore(ranked.first, picks, keys_sum, o.t9_learned_code_prior_)"),
            std::string::npos);
  EXPECT_NE(joint.find("if (!evidence_of_keys && start == 0 && learned_whole.count(total)"), std::string::npos);
  EXPECT_NE(joint.find("(!evidence && part->entry->commit_count > 0)"), std::string::npos);
  // A learned word is tried where its score in a line puts it (the engine gate counts the lines built for each key).
  EXPECT_NE(joint.find("if (evidence) T9OrderLearnedForLines(end.second, o.t9_learned_evidence_share_);"),
            std::string::npos);
}

// Every Chinese pinyin scheme that learns turns the rule on (a scheme without the setting falls back to the old
// weights silently).
TEST(LearnedEvidence, SchemesTurnItOn) {
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string root = jni + "/../../../..";
  for (const char* file : {"/app/src/main/assets/rime_chinese/pinyin_14jian.schema.yaml",
                           "/app/src/main/assets/rime_chinese/double_pinyin_flypy_14jian.schema.yaml",
                           "/app/src/main/assets/rime_chinese/t9_pinyin.schema.yaml"}) {
    const std::string schema = ReadAll(root + file);
    ASSERT_FALSE(schema.empty()) << file;
    EXPECT_NE(schema.find("\n  learned_evidence_prior: "), std::string::npos) << file;
    EXPECT_NE(schema.find("\n  learned_code_prior: 10\n"), std::string::npos)
        << file << ": one pick is a tenth on every layout (learned_evidence.h)";
  }
  const std::string gradle = ReadAll(root + "/app/build-logic/tasks-chinese.gradle.kts");
  ASSERT_FALSE(gradle.empty());
  size_t count = 0;
  for (size_t at = gradle.find("learned_evidence_prior: "); at != std::string::npos;
       at = gradle.find("learned_evidence_prior: ", at + 1)) ++count;
  EXPECT_GE(count, 2u) << "26 keys and double pinyin both set t9/learned_evidence_prior";
  count = 0;
  for (size_t at = gradle.find("learned_code_prior: "); at != std::string::npos;
       at = gradle.find("learned_code_prior: ", at + 1))
    if (gradle.compare(at, 24, "learned_code_prior: 10\\n") == 0) ++count;
  EXPECT_EQ(count, 2u) << "26 keys and double pinyin: one pick is a tenth, as on the other layouts";
}
#endif
