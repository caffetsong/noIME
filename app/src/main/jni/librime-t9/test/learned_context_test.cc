// What the user typed, by the characters before it (learned_context.h).
#include <gtest/gtest.h>
#include <cmath>
#include <string>
#include "learned_context.h"
#include "context_brought.h"

#include <fstream>
#include <sstream>

using cyime::LearnedContext;

TEST(LearnedContext, APlaceIsTheChineseCharactersBefore) {
  EXPECT_EQ(LearnedContext::Key("他没有", 2), "2没有");
  EXPECT_EQ(LearnedContext::Key("他没有", 1), "1有");
  EXPECT_EQ(LearnedContext::Key("有", 2), "2^有");
  EXPECT_EQ(LearnedContext::Key("", 2), "2^^");
  EXPECT_EQ(LearnedContext::Key("", 1), "1^");
  // A letter, a digit or a mark starts the text anew.
  EXPECT_EQ(LearnedContext::Key("好的，", 2), "2^^");
  EXPECT_EQ(LearnedContext::Key("iPhone有", 2), "2^有");
  EXPECT_EQ(LearnedContext::Key("第3个", 2), "2^个");
  EXPECT_EQ(LearnedContext::Key("\xF0\xA0\x80\x80有", 2), "2\xF0\xA0\x80\x80有");  // a character outside the BMP
  // Text the app could not read is no place: nothing is counted or read for the characters not known.
  const std::string unknown(1, cyime::kUnknownBefore);
  EXPECT_EQ(LearnedContext::Key(unknown, 1), "");
  EXPECT_EQ(LearnedContext::Key(unknown, 2), "");
  EXPECT_EQ(LearnedContext::Key(unknown + "有", 1), "1有");
  EXPECT_EQ(LearnedContext::Key(unknown + "有", 2), "");
  EXPECT_EQ(LearnedContext::Key(unknown + "没有", 2), "2没有");
  LearnedContext learned;
  EXPECT_TRUE(learned.Add(unknown, "我们", 1.0, 1).empty());
  EXPECT_TRUE(learned.empty());
  EXPECT_EQ(learned.Add(unknown + "有", "意义", 1.0, 2).size(), 1u);
  EXPECT_GT(learned.Bonus(unknown + "有", "意义", 1e-3), 0.0);
  EXPECT_EQ(learned.Bonus(unknown, "意义", 1e-3), 0.0);
}

// The scorer's probability of a word after the word before it is small even for the word it prefers (a common
// pair about 0.02, a rare one a few in 100,000), so these tests use such numbers and not shares of one reading.
//
// A correction made once after two characters carries to another sentence with the same two characters. Where only
// the one character before is the same it counts for less, and a common pair keeps its lead. Where neither is the
// same nothing changes.
TEST(LearnedContext, ACorrectionCarriesToTheSameCharactersBefore) {
  LearnedContext learned;
  // The scorer after 有: 异议 rare; 意义 ten times as likely, and elsewhere four hundred times.
  const double rare = 5e-5, likely = 5e-4, common = 0.02;
  EXPECT_EQ(learned.Bonus("他没有", "异议", rare), 0.0);
  learned.Add("他没有", "异议", 1.0, 1);
  // 我也没有 + yiyi: the same two characters before. One correction is worth a word ten times as likely there.
  const double two = learned.Bonus("我也没有", "异议", rare);
  EXPECT_GT(std::log(rare) + two, std::log(likely) + learned.Bonus("我也没有", "意义", likely))
      << "异议 after 没有 once it was corrected there";
  // It does not stand before a word four hundred times as likely for one correction; a habit there does.
  EXPECT_LT(std::log(rare) + two, std::log(common) + learned.Bonus("我也没有", "意义", common));
  for (int i = 0; i < 9; ++i) learned.Add("他没有", "异议", 1.0, 2 + i);
  EXPECT_GT(std::log(rare) + learned.Bonus("我也没有", "异议", rare),
            std::log(common) + learned.Bonus("我也没有", "意义", common));
  // 这件事很有 + yiyi: only the one character before is the same: less.
  const double one = learned.Bonus("这件事很有", "异议", rare);
  EXPECT_GT(one, 0.0);
  EXPECT_LT(one, learned.Bonus("我也没有", "异议", rare));
  // 重要 + yiyi: nothing typed after these characters, nothing changes.
  EXPECT_EQ(learned.Bonus("非常重要", "异议", rare), 0.0);
  EXPECT_EQ(learned.Bonus("非常重要", "意义", common), 0.0);
}

// Never more than the user's own share, and a word never loses by what was typed at a place: a word not typed
// there, or typed there less than the scorer expects, keeps the scorer's estimate.
TEST(LearnedContext, TheBonusIsAShareAndOnlyAdds) {
  LearnedContext learned;
  for (int i = 0; i < 100; ++i) learned.Add("没有", "异议", 1.0, i);
  const double bonus = learned.Bonus("没有", "异议", 5e-5);
  EXPECT_GT(bonus, 0.0);
  EXPECT_LE(std::log(5e-5) + bonus, 0.0) << "a probability";
  EXPECT_EQ(learned.Bonus("没有", "意义", 0.02), 0.0);
  learned.Add("没有", "意义", cyime::kAccepted, 200);
  EXPECT_EQ(learned.Bonus("没有", "意义", 0.5), 0.0) << "typed here, but less than the scorer expects";
  EXPECT_GT(learned.Bonus("没有", "意义", 1e-4), 0.0);
}

// First candidates taken as they stood count a tenth: thirty of them weigh as three picks, and three corrections
// by hand at the place outweigh them.
TEST(LearnedContext, AcceptedWordsCountATenth) {
  LearnedContext accepted, picked;
  for (int i = 0; i < 30; ++i) accepted.Add("没有", "意义", cyime::kAccepted, i);
  for (int i = 0; i < 3; ++i) picked.Add("没有", "意义", 1.0, i);
  EXPECT_NEAR(accepted.Find("2没有")->total(), picked.Find("2没有")->total(), 0.2);
  // Thirty sentences taken as offered weigh what three picks do: the word then picked there once gains the same.
  accepted.Add("没有", "异议", 1.0, 31);
  picked.Add("没有", "异议", 1.0, 4);
  EXPECT_NEAR(accepted.Bonus("没有", "异议", 5e-5), picked.Bonus("没有", "异议", 5e-5), 0.05);
}

// What was typed before places were kept comes most typed first and does not say when: it must not come out with the
// most typed word last (Add, where every use takes from what is there, gave 60 and 50 times 4.6 and 5.0).
TEST(LearnedContext, WhatWasTypedBeforeKeepsItsOrder) {
  const auto amount = [](const LearnedContext& learned, const char* word) {
    for (const auto& entry : learned.Find("2没有")->words)
      if (entry.first == word) return entry.second;
    return 0.0;
  };
  LearnedContext two, back;
  two.Bring("没有", "意义", 6.0, 1);
  two.Bring("没有", "异议", 5.0, 1);
  back.Bring("没有", "异议", 5.0, 1);
  back.Bring("没有", "意义", 6.0, 1);
  EXPECT_NEAR(amount(two, "意义") / amount(two, "异议"), 6.0 / 5.0, 1e-9);
  EXPECT_NEAR(amount(two, "意义"), amount(back, "意义"), 1e-9) << "whatever comes first";
  EXPECT_NEAR(two.Find("2没有")->total(), cyime::EvidenceOfPicks(11.0), 1e-9) << "as much as typing it leaves";
  // One word typed 200 times and 500 rarer ones after the same characters: the frequent words are the ones kept.
  LearnedContext many;
  many.Bring("没有", "办法", 20.0, 1);
  for (int i = 0; i < 500; ++i) many.Bring("没有", "词" + std::to_string(i), (100 - i / 5) * 0.1, 1);
  EXPECT_EQ(many.Find("2没有")->words.size(), cyime::kContextWords);
  EXPECT_GT(amount(many, "办法"), 1.0);
  for (const auto& entry : many.Find("2没有")->words) EXPECT_LE(entry.second, amount(many, "办法"));
  // Typed from then on as anywhere else.
  many.Add("没有", "关系", 1.0, 2);
  EXPECT_GT(amount(many, "关系"), 0.99);
}

// A place remembers the last twenty or so choices: a word learned wrong there gives way to the word typed now.
TEST(LearnedContext, APlaceForgetsByTheChoicesMadeThere) {
  LearnedContext learned;
  for (int i = 0; i < 300; ++i) learned.Add("没有", "意义", 1.0, i);
  EXPECT_LE(learned.Find("2没有")->total(), cyime::EvidenceMost() + 1e-9);
  int picks = 0;
  while (picks < 100 && std::log(0.5) + learned.Bonus("没有", "异议", 0.5) <=
                            std::log(0.5) + learned.Bonus("没有", "意义", 0.5)) {
    learned.Add("没有", "异议", 1.0, 300 + picks);
    ++picks;
  }
  EXPECT_LE(picks, 14);
  // Typing elsewhere takes nothing from this place.
  const double before = learned.Find("2没有")->total();
  for (int i = 0; i < 50; ++i) learned.Add("我们", "一起", 1.0, 500 + i);
  EXPECT_EQ(learned.Find("2没有")->total(), before);
}

TEST(LearnedContext, TakenBackAndStored) {
  LearnedContext learned;
  auto changed = learned.Add("他没有", "异议", 1.0, 7);
  ASSERT_EQ(changed.size(), 2u);
  EXPECT_EQ(changed[0], "1有");
  EXPECT_EQ(changed[1], "2没有");
  learned.Add("他没有", "意义", cyime::kAccepted, 8);
  const std::string packed = learned.Pack("2没有");
  EXPECT_EQ(packed.find('\t'), std::string::npos) << "a tab ends the value in a text snapshot";
  LearnedContext read;
  ASSERT_TRUE(read.Unpack("2没有", packed));
  ASSERT_TRUE(read.Unpack("1有", learned.Pack("1有")));
  EXPECT_NEAR(read.Bonus("没有", "异议", 0.02), learned.Bonus("没有", "异议", 0.02), 1e-3);
  EXPECT_EQ(read.Find("2没有")->used, 8u);
  EXPECT_FALSE(read.Unpack("2没有", "garbage"));
  EXPECT_FALSE(read.Unpack("x", packed));
  // A commit undone takes the word back; a place left empty is deleted from storage.
  learned.Remove("他没有", "异议", 1.0);
  learned.Remove("他没有", "意义", cyime::kAccepted);
  EXPECT_TRUE(learned.Pack("2没有").empty());
  EXPECT_EQ(learned.Bonus("没有", "异议", 0.02), learned.Bonus("没有", "意义", 0.02));
}

TEST(LearnedContext, ForgottenAndPutBack) {
  LearnedContext learned;
  learned.Add("他没有", "异议", 1.0, 1);
  learned.Add("很有", "意义", 1.0, 2);
  const std::string stored = learned.Pack("1有");
  learned.Add("也有", "异议", 1.0, 3);
  // The commit is taken back: the place is as storage has it.
  learned.Restore("1有", stored);
  EXPECT_EQ(learned.Pack("1有"), stored);
  learned.Restore("2也有", std::string());
  EXPECT_EQ(learned.Find("2也有"), nullptr);
  // Forgetting a word takes it from every place and leaves the other words.
  const auto changed = learned.Forget("异议");
  EXPECT_EQ(changed.size(), 2u);
  EXPECT_EQ(learned.Find("2没有"), nullptr) << "nothing else was typed after 没有";
  EXPECT_TRUE(learned.Pack("2没有").empty());
  EXPECT_GT(learned.Bonus("很有", "意义", 0.02), 0.0);
  EXPECT_EQ(learned.Bonus("很有", "异议", 5e-5), 0.0);
}

TEST(LearnedContext, TwoDevicesMergeWordByWord) {
  LearnedContext here, there;
  for (int i = 0; i < 3; ++i) here.Add("没有", "异议", 1.0, 10 + i);
  here.Add("没有", "意义", 1.0, 20);
  there.Add("没有", "异议", 1.0, 5);
  there.Add("没有", "问题", 1.0, 30);
  const std::string merged = LearnedContext::MergePacked(here.Pack("2没有"), there.Pack("2没有"));
  LearnedContext read;
  ASSERT_TRUE(read.Unpack("2没有", merged));
  const auto* place = read.Find("2没有");
  ASSERT_EQ(place->words.size(), 3u);
  EXPECT_EQ(place->used, 30u);
  for (const auto& word : place->words) {
    if (word.first == "异议") {
      EXPECT_NEAR(word.second, here.Find("2没有")->words[0].second, 1e-3);
    }
  }
  EXPECT_EQ(LearnedContext::MergePacked("", there.Pack("2没有")), there.Pack("2没有"));
  EXPECT_EQ(LearnedContext::MergePacked(here.Pack("2没有"), "garbage"), here.Pack("2没有"));
  EXPECT_TRUE(LearnedContext::MergePacked("", "").empty());
}

// 2026-12-23: the text before the cursor may be somebody else's, or typed in incognito. It names a place only as far as
// it was typed here with learning on, or the place is in the records already.
TEST(LearnedContext, OnlyTextTypedHereNamesAPlace) {
  const std::string unknown(1, cyime::kUnknownBefore);
  LearnedContext learned;
  cyime::TypedText typed;
  EXPECT_EQ(typed.Within("他的密语", learned), unknown);
  EXPECT_EQ(typed.Within("", learned), "") << "the start of a text";
  EXPECT_EQ(typed.Within("他的密语，", learned), "他的密语，") << "a mark: no character of it is kept";
  EXPECT_EQ(typed.Within(unknown, learned), unknown);
  EXPECT_TRUE(learned.Add(typed.Within("他的密语", learned), "很多", 1, 1).empty());
  typed.Learned("我们说汉语");
  EXPECT_EQ(typed.Within("密语", learned), unknown + "语") << "语 was typed here, 密 was not";
  EXPECT_EQ(typed.Within("说汉语", learned), "说汉语");
  EXPECT_EQ(typed.Within("我", learned), "我");
  learned.Add("密语", "很多", 1, 1);
  EXPECT_EQ(typed.Within("他的密语", learned), "他的密语") << "a place already in the records";
  for (int i = 0; i < 200; ++i) typed.Learned("天天");
  EXPECT_EQ(typed.Within("说汉", learned), unknown) << "typed long ago";
  EXPECT_EQ(typed.Within("天天", learned), "天天");
  typed.Shown("漢");
  typed.Shown("語");
  EXPECT_EQ(typed.Within("漢語", learned), "漢語") << "as it stands in the editor, across two commits";
  typed.Learned("我去找他");
  typed.Shown("我去找她");
  typed.Learned("其中有他");
  std::vector<double> scores{0, 0};
  typed.pronoun().Weigh("", {"他明天来吗", "她明天来吗"}, &scores);
  EXPECT_EQ(scores[1], 0);
  EXPECT_LT(scores[0], -2) << "which of 他, 她 and 它 was typed last (recent_pronoun.h)";
  typed.Clear();
  EXPECT_EQ(typed.Within("天天", learned), unknown);
  EXPECT_EQ(typed.Within("漢語", learned), unknown);
}

TEST(LearnedContext, BoundedWordsAndPlaces) {
  LearnedContext learned;
  for (int i = 0; i < 30; ++i) learned.Add("没有", "词" + std::to_string(i), 1.0, i);
  EXPECT_LE(learned.Find("2没有")->words.size(), cyime::kContextWords);
  EXPECT_EQ(learned.Find("2没有")->words.front().first, "词29") << "the word just typed is kept";
  for (size_t i = 0; i < cyime::kContextPlaces + 50; ++i) {
    std::string before = "\xE4\xB8\x80";  // 一
    before[2] = static_cast<char>(0x80 + i % 64);
    before[1] = static_cast<char>(0xB8 + (i / 64) % 8);
    std::string second = "\xE5\xA4\xA7";
    second[2] = static_cast<char>(0x80 + (i / 512) % 64);
    learned.Add(before + second, "好", 1.0, 100 + i);
  }
  const auto dropped = learned.DropOldest();
  EXPECT_FALSE(dropped.empty());
  EXPECT_LE(learned.size(), cyime::kContextPlaces);
  EXPECT_EQ(learned.Find("2没有"), nullptr) << "the place typed longest ago went first";
}

// The menu: which of the words for the same keys leads (2026-12-20).
TEST(LearnedContext, TheMenuLeadsWithWhatWasTypedHere) {
  using cyime::LearnedContext;
  const std::vector<std::string> words = {"意义", "异议", "一一"};
  const std::vector<double> shares = {0.7, 0.25, 0.05};
  LearnedContext learned;
  EXPECT_EQ(LearnedContext::Leads(learned.At("大家都没有"), words, shares), 0u) << "nothing typed: the menu's first";

  // Picked once after 没有: leads after the same two characters, also in another sentence.
  learned.Add("他没有", "异议", 1.0, 1);
  EXPECT_EQ(LearnedContext::Leads(learned.At("大家都没有"), words, shares), 1u);
  // After one of the two characters only (很有), one pick is not enough against a clear first; three are.
  EXPECT_EQ(LearnedContext::Leads(learned.At("这件事很有"), words, shares), 0u);
  learned.Add("我有", "异议", 1.0, 2);
  learned.Add("都有", "异议", 1.0, 3);
  EXPECT_EQ(LearnedContext::Leads(learned.At("这件事很有"), words, shares), 1u);
  // Elsewhere nothing moves.
  EXPECT_EQ(LearnedContext::Leads(learned.At("人生的"), words, shares), 0u);

}

// Picked wrong once, picked right once: back (他 12-14: 选错一次，反选一次就回来).
TEST(LearnedContext, OnePickBackUndoesOnePick) {
  using cyime::LearnedContext;
  const std::vector<std::string> words = {"意义", "异议"};
  const std::vector<double> shares = {0.7, 0.3};
  LearnedContext learned;
  learned.Add("他没有", "异议", 1.0, 1);
  EXPECT_EQ(LearnedContext::Leads(learned.At("大家都没有"), words, shares), 1u);
  learned.Add("这没有", "意义", 1.0, 2);
  EXPECT_EQ(LearnedContext::Leads(learned.At("大家都没有"), words, shares), 0u);
  // And the other way round, for a word the menu does not lead with: one pick of it after the first was confirmed.
  learned.Add("也没有", "异议", 1.0, 3);
  EXPECT_EQ(LearnedContext::Leads(learned.At("大家都没有"), words, shares), 1u);
}

// A word the user has typed for years for these keys (its share by the menu, which counts those picks) is not
// displaced by one pick of a rare word, not even after the same two characters (他 12-14: 长期常用的不被几次选择顶掉);
// picked there again it leads there, and only there.
TEST(LearnedContext, AHabitHoldsAgainstOnePick) {
  using cyime::LearnedContext;
  const std::vector<std::string> words = {"意义", "异议"};
  const std::vector<double> shares = {0.95, 0.05};
  LearnedContext learned;
  learned.Add("他没有", "异议", 1.0, 1);
  EXPECT_EQ(LearnedContext::Leads(learned.At("大家都没有"), words, shares), 0u);
  EXPECT_EQ(LearnedContext::Leads(learned.At("这件事很有"), words, shares), 0u);
  learned.Add("我没有", "异议", 1.0, 2);
  EXPECT_EQ(LearnedContext::Leads(learned.At("大家都没有"), words, shares), 1u);
  EXPECT_EQ(LearnedContext::Leads(learned.At("这件事很有"), words, shares), 0u);
  EXPECT_EQ(LearnedContext::Leads(learned.At("人生的"), words, shares), 0u);
}

// A sentence that leads may hold the word inside a phrase (这个世界 is one dictionary word) where another has the
// characters before it and a word (这个, 师姐). Picked that way, the choice is recorded under the phrase, at the
// place before the phrase: it is the same choice as 世界 after 这个 (t9_sentence_rescore.cc), so a choice made in
// sentences cut one way is made back by sentences cut the other way (2026-12-23).
TEST(LearnedContext, APhraseWithTheCharactersBeforeIsTheSameChoice) {
  using cyime::LearnedContext;
  const std::vector<double> shares = {0.7, 0.3};  // 世界, 师姐
  const auto leads = [&](const LearnedContext& learned, const std::string& before) {
    const auto where = learned.At(before);
    std::vector<double> one, two;
    for (const std::string word : {"世界", "师姐"}) {
      const double phrase = learned.TypedAnywhere("这个" + word);
      one.push_back(LearnedContext::Amount(where.one, word) + learned.TypedAnywhere("个" + word) + phrase);
      two.push_back(LearnedContext::Amount(where.two, word) + phrase);
    }
    return LearnedContext::Leads(one, two, shares);
  };
  LearnedContext learned;
  EXPECT_EQ(leads(learned, "我们没有这个"), 0u);
  EXPECT_EQ(learned.TypedAnywhere("这个世界"), 0.0);
  learned.Add("你有这个", "师姐", 1.0, 1);
  EXPECT_EQ(leads(learned, "我们没有这个"), 1u) << "picked after the same two characters";
  learned.Add("我们没有", "这个世界", 1.0, 2);
  EXPECT_EQ(learned.TypedAnywhere("这个世界"), 1.0) << "once, not once a level";
  EXPECT_EQ(leads(learned, "他们有这个"), 0u) << "one pick back, as a phrase, after other characters";
  // Twice one way: once back is not enough, twice is.
  LearnedContext twice;
  twice.Add("你有这个", "师姐", 1.0, 1);
  twice.Add("他有这个", "师姐", 1.0, 2);
  twice.Add("我们没有", "这个世界", 1.0, 3);
  EXPECT_EQ(leads(twice, "大家都爱这个"), 1u);
  twice.Add("他们有", "这个世界", 1.0, 4);
  EXPECT_EQ(leads(twice, "大家都爱这个"), 0u);
  // The amounts given are the amounts read: the same answer as by the places.
  const std::vector<std::string> words = {"意义", "异议"};
  LearnedContext plain;
  plain.Add("他没有", "异议", 1.0, 1);
  const auto where = plain.At("大家都没有");
  const std::vector<double> menu = {0.7, 0.3};
  const std::vector<double> one = {LearnedContext::Amount(where.one, "意义"), LearnedContext::Amount(where.one, "异议")};
  const std::vector<double> two = {LearnedContext::Amount(where.two, "意义"), LearnedContext::Amount(where.two, "异议")};
  EXPECT_EQ(LearnedContext::Leads(where, words, menu), 1u);
  EXPECT_EQ(LearnedContext::Leads(one, two, menu), 1u);
  EXPECT_EQ(LearnedContext::Amount(nullptr, "意义"), 0.0);
}

// A first candidate taken after a part of the sentence was picked is a pick by hand when the sentence that led for
// all the letters had other characters there (2026-12-23).
TEST(LearnedContext, AFirstCandidateAfterAPickIsByHandWhenTheSentenceHadOtherCharacters) {
  EXPECT_TRUE(cyime::ChangedFromOffered("他有这个权利", "他有这个", "权力"));
  EXPECT_FALSE(cyime::ChangedFromOffered("他有这个权利", "他有这个", "权利")) << "what the sentence had: as offered";
  EXPECT_FALSE(cyime::ChangedFromOffered("他有这个权利", "他有", "这个"));
  EXPECT_TRUE(cyime::ChangedFromOffered("他有这个权利", "他有", "着个"));
  EXPECT_FALSE(cyime::ChangedFromOffered("他有这个权利", "", "他有这个权利"));
  EXPECT_TRUE(cyime::ChangedFromOffered("他有这个权利", "", "她"));
  // The sentence offered ends before this text (letters typed after it led): nothing is known, as offered.
  EXPECT_FALSE(cyime::ChangedFromOffered("他有这个", "他有这个", "权力"));
  EXPECT_FALSE(cyime::ChangedFromOffered("他有这个权", "他有这个", "权力"));
  EXPECT_FALSE(cyime::ChangedFromOffered("", "", "权力"));
  // Letters and characters outside the BMP count as one character each.
  EXPECT_TRUE(cyime::ChangedFromOffered("用iPhone拍照", "用iPhone", "排着"));
  EXPECT_FALSE(cyime::ChangedFromOffered("\xF0\xA0\x80\x80有权利", "\xF0\xA0\x80\x80有", "权利"));
}

TEST(LearnedContext, TheMenuCountsOnlyTheWordsOffered) {
  using cyime::LearnedContext;
  const std::vector<std::string> words = {"意义", "异议"};
  const std::vector<double> shares = {0.7, 0.3};
  LearnedContext quiet, busy;
  for (int i = 0; i < 3; ++i) quiet.Add("我有", "异议", 1.0, i);
  for (int i = 0; i < 3; ++i) busy.Add("我有", "异议", 1.0, i);
  // Many other words typed after 有 since: which of these two is meant is the same question.
  for (int i = 0; i < 4; ++i) busy.Add("都有", "词" + std::to_string(i), 0.1, 10 + i);
  EXPECT_EQ(LearnedContext::Leads(quiet.At("他有"), words, shares), 1u);
  EXPECT_EQ(LearnedContext::Leads(busy.At("他有"), words, shares), 1u);
  // A word taken as offered counts a tenth: ten of them hold against one pick of the other word, not against two.
  LearnedContext accepted;
  for (int i = 0; i < 10; ++i) accepted.Add("他没有", "意义", cyime::kAccepted, i);
  accepted.Add("他没有", "异议", 1.0, 20);
  EXPECT_EQ(LearnedContext::Leads(accepted.At("我没有"), words, shares), 0u);
  accepted.Add("他没有", "异议", 1.0, 21);
  EXPECT_EQ(LearnedContext::Leads(accepted.At("我没有"), words, shares), 1u);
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

// The rule is only worth its tests while the engine counts by it and reads it: in both copies of the Rime patch
// (commits counted at their places, the sentence maker adding the share), where sentences are ranked, and where the
// menu chooses its first word; and while the schemes that are meant to turn it on do.
TEST(LearnedContext, RimeAndTheMenuReadIt) {
  for (const char* path : {CYIME_RIME_PATCH, CYIME_RIME_PATCH_TWIN}) {
    const std::string patch = ReadAll(path);
    ASSERT_FALSE(patch.empty()) << path;
    EXPECT_NE(patch.find("config->GetBool(\"t9/learned_context\", &learned_context_);"), std::string::npos) << path;
    EXPECT_NE(patch.find("if (user_dict_ && learned_context_) user_dict_->set_context_learning(true);"),
              std::string::npos) << path;
    EXPECT_NE(patch.find("cyime::LearnedContext::Bonus(learned_at, entry->text, std::exp(entry->weight))"),
              std::string::npos) << path << ": the sentence maker no longer adds what was typed at a place";
    EXPECT_NE(patch.find("cyime::LearnedContext::MergePacked(ours.empty() ? theirs : ours, theirs)"), std::string::npos)
        << path << ": places are no longer merged word by word between devices";
    EXPECT_NE(patch.find("user_dict_->TypedHere(left)"), std::string::npos)
        << path << ": text not typed here is written into the records again";
  }
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string rescore = ReadAll(jni + "/cyime_rime/t9_sentence_rescore.cc");
  ASSERT_FALSE(rescore.empty());
  EXPECT_NE(rescore.find("learned_share * learned_bonus(sentence) + context_bonus(sentence);"), std::string::npos);
  const std::string policy = ReadAll(jni + "/librime_jni/candidate_policy.cc");
  ASSERT_FALSE(policy.empty());
  EXPECT_NE(policy.find("cyime::LearnedContext::Leads(where, words, shares)"), std::string::npos);
  EXPECT_NE(policy.find("engine_->schema()->config()->GetBool(\"t9/learned_context\", &learned_context_);"),
            std::string::npos);
  // 26 keys (written by the build), 14 keys and nine keys turn it on; double pinyin is not wired yet.
  const std::string root = jni + "/../../../..";
  const std::string fourteen = ReadAll(root + "/app/src/main/assets/rime_chinese/pinyin_14jian.schema.yaml");
  ASSERT_FALSE(fourteen.empty());
  EXPECT_NE(fourteen.find("\n  learned_context: true\n"), std::string::npos);
  const std::string build = ReadAll(root + "/app/build-logic/tasks-chinese.gradle.kts");
  ASSERT_FALSE(build.empty());
  EXPECT_NE(build.find("\"  learned_context: true\\n\" +"), std::string::npos);
}

// Nine keys commit through T9Processor::MemorizeEntry, not through the translator's memory, and make their sentences
// in the joint decoder, not in the Poet: both have to count and read places themselves (2026-12-21, 待办 A128).
TEST(LearnedContext, NineKeysCountAndReadIt) {
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string processor = ReadAll(jni + "/librime-t9/src/t9_processor.cc");
  ASSERT_FALSE(processor.empty());
  EXPECT_NE(processor.find("config->GetBool(\"t9/learned_context\", &context_learning_);"), std::string::npos);
  EXPECT_NE(processor.find("if (context_learning_) user_dict_->set_context_learning(true);"), std::string::npos);
  EXPECT_NE(processor.find("if (result) LearnContextOfCommit(*capture);"), std::string::npos);
  EXPECT_NE(processor.find("user_dict_->TypedHere(commit_before_.substr(1))"), std::string::npos);
  EXPECT_NE(processor.find("const double amount = part.by_hand ? 1.0 : cyime::kAccepted;"), std::string::npos);
  EXPECT_NE(processor.find("capture->by_hand = i > 0;"), std::string::npos);
  // The text before is read while nothing of the composition is picked: the app appends each pick to it.
  EXPECT_NE(processor.find("if (context_learning_ && undo_model_.commit_captures().empty())\n"
                           "        commit_before_ = ctx->get_property(\"cyime_left_context\");"),
            std::string::npos);
  const std::string decoder = ReadAll(jni + "/cyime_rime/t9_joint_decoder.cc");
  ASSERT_FALSE(decoder.empty());
  EXPECT_NE(decoder.find("learned_context->At(learned_before + previous->text)"), std::string::npos);
  EXPECT_NE(decoder.find("cyime::LearnedContext::Bonus(learned_at, entry->text, std::exp(lp))"), std::string::npos);
  const std::string nine = ReadAll(jni + "/../../../../app/src/main/assets/rime_chinese/t9_pinyin.schema.yaml");
  ASSERT_FALSE(nine.empty());
  EXPECT_NE(nine.find("\n  learned_context: true\n"), std::string::npos);
}

// 2026-12-21, 待办 A144 (context_brought.h): what was typed before places were kept (the association's record of
// which word was committed after which) is counted once, most typed first, and opens no more than half the places.
TEST(LearnedContext, WhatWasTypedBeforeOpensHalfThePlacesAtMost) {
  LearnedContext learned;
  EXPECT_EQ(cyime::ContextOpens(learned, "明天"), 2u);
  learned.Add("明天", "开会", cyime::kAccepted, 1);
  EXPECT_EQ(cyime::ContextOpens(learned, "明天"), 0u);
  EXPECT_EQ(cyime::ContextOpens(learned, "今天"), 1u) << "after 天 is open already, after 今天 is not";
  const std::string unknown(1, cyime::kUnknownBefore);
  EXPECT_EQ(cyime::ContextOpens(learned, unknown + "天"), 0u);
  EXPECT_EQ(cyime::ContextOpens(learned, unknown + "地"), 1u) << "one character known: one place, none for two";
  EXPECT_EQ(cyime::ContextOpens(learned, unknown), 0u);
  EXPECT_EQ(cyime::kContextBrought * 2, cyime::kContextPlaces) << "as many again typed before the first is dropped";

  // Rows after different characters until the half is full; then only rows at places open already.
  size_t counted = 0;
  for (size_t i = 0; i < cyime::kContextPlaces; ++i) {
    std::string before = "\xE4\xB8\x80\xE5\xA4\xA7";  // 一大: both characters vary
    before[2] = static_cast<char>(0x80 + i % 64);
    before[1] = static_cast<char>(0xB8 + (i / 64) % 8);
    before[5] = static_cast<char>(0x80 + (i / 512) % 64);
    if (!cyime::ContextBrings(learned, before)) continue;
    learned.Add(before, "好", cyime::kAccepted, 1);
    ++counted;
  }
  EXPECT_LE(learned.size(), cyime::kContextBrought);
  EXPECT_GE(learned.size() + 2, cyime::kContextBrought) << "the half is used";
  EXPECT_LT(counted, cyime::kContextPlaces);
  EXPECT_TRUE(cyime::ContextBrings(learned, "明天")) << "a place open already still counts";
  EXPECT_FALSE(cyime::ContextBrings(learned, "\xE9\xBE\x99\xE9\xBE\x9F")) << "龙龟: two new places, past the half";

  // The engine's entry (RimeEngine.learnContext): each time counts as a word taken as offered.
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string entry = ReadAll(jni + "/librime_jni/rime_jni.cc");
  ASSERT_FALSE(entry.empty());
  EXPECT_NE(entry.find("if (!cyime::ContextBrings(*places, before)) continue;"), std::string::npos);
  EXPECT_NE(entry.find("times * cyime::kAccepted);"), std::string::npos);
  EXPECT_NE(entry.find("Java_com_kingzcheung_xime_rime_RimeEngine_nativeLearnContext"), std::string::npos);
}
// Both ways of typing ask whether a first candidate changed what the sentence offered (ChangedFromOffered): the
// letter layouts at the commit, nine keys at both places that keep a picked part.
TEST(LearnedContext, BothWaysOfTypingAskWhatTheSentenceOffered) {
  const std::string jni = std::string(CYIME_RIME_PATCH).substr(0, std::string(CYIME_RIME_PATCH).rfind("/cmake/"));
  const std::string patch = ReadAll(CYIME_RIME_PATCH);
  ASSERT_FALSE(patch.empty());
  EXPECT_NE(patch.find("queue_by_hand_.push_back(seg.selected_index > 0 || ChangedWhatWasOffered(seg, phrase->text()));"),
            std::string::npos);
  EXPECT_NE(patch.find("return found && cyime::ChangedFromOffered(offered, taken, text);"), std::string::npos);
  const std::string nine = ReadAll(jni + "/librime-t9/src/t9_processor.cc");
  ASSERT_FALSE(nine.empty());
  EXPECT_NE(nine.find("captured->by_hand = cyime::ChangedFromOffered(captures[first].led, taken, captured->text);"),
            std::string::npos);
  const std::string kept = "MarkChangedFromOffered(&captured);\n    undo_model_.PushCommitCapture(captured);";
  size_t places = 0;
  for (size_t at = nine.find(kept); at != std::string::npos; at = nine.find(kept, at + 1)) ++places;
  EXPECT_EQ(places, 2u);
  EXPECT_EQ(nine.find("\n    undo_model_.PushCommitCapture(captured);"), nine.find(kept) + kept.find("\n    undo_model_"))
      << "no place keeps a picked part without asking";
}
#endif  // CYIME_RIME_PATCH
