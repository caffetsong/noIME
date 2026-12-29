// The user's own characters after characters, for the sentence model's score (learned_characters.h).
#include <gtest/gtest.h>
#include <cmath>
#include <string>
#include "learned_context.h"

using cyime::LearnedContext;

TEST(LearnedCharacters, NothingTypedNoGain) {
  LearnedContext learned;
  EXPECT_EQ(learned.CharacterGain("我想去", "书店"), 0.0);
}

TEST(LearnedCharacters, WhatWasTypedGainsWhereverItIsCut) {
  LearnedContext learned;
  learned.Add("我想找一个", "景点", 1.0, 1);
  learned.Add("找一个景点", "游玩", 1.0, 2);
  // The very text, and the same words after other ones: the characters inside a word follow each other anywhere.
  const double same = learned.CharacterGain("", "我想找一个景点游玩");
  const double other = learned.CharacterGain("", "附近的景点");
  EXPECT_GT(same, other);
  EXPECT_GT(other, 0.0);
  EXPECT_EQ(learned.CharacterGain("", "我想找一个经典"), 0.0);
  // The text before counts as the text itself does.
  EXPECT_GT(learned.CharacterGain("我想找一个", "景点"), learned.CharacterGain("附近的", "景点"));
}

TEST(LearnedCharacters, NeverLoses) {
  LearnedContext learned;
  for (int i = 0; i < 50; ++i) learned.Add("我想找一个", "景点", 1.0, i);
  EXPECT_EQ(learned.CharacterGain("我想找一个", "朋友"), 0.0);
  EXPECT_GE(learned.CharacterGain("我想找一个", "景色"), 0.0);
}

TEST(LearnedCharacters, OftenTypedCountsMoreOfferedLess) {
  LearnedContext once, often, offered;
  once.Add("我在", "书店", 1.0, 1);
  offered.Add("我在", "书店", cyime::kAccepted, 1);
  for (int i = 0; i < 10; ++i) often.Add("我在", "书店", 1.0, i);
  const double one = once.CharacterGain("我在", "书店");
  EXPECT_GT(often.CharacterGain("我在", "书店"), one);
  EXPECT_LT(offered.CharacterGain("我在", "书店"), one);
  EXPECT_GT(offered.CharacterGain("我在", "书店"), 0.0);
  // Bounded: no more than a character being certain.
  EXPECT_LE(often.CharacterGain("我在", "书店"), 2 * -std::log(cyime::LearnedCharacters::kAnyCharacter));
}

TEST(LearnedCharacters, ForgottenAndTakenBackAreGone) {
  LearnedContext learned;
  learned.Add("我在", "书店", 1.0, 1);
  ASSERT_GT(learned.CharacterGain("我在", "书店"), 0.0);
  learned.Forget("书店");
  EXPECT_EQ(learned.CharacterGain("我在", "书店"), 0.0);
  learned.Add("我在", "书店", 1.0, 2);
  ASSERT_GT(learned.CharacterGain("我在", "书店"), 0.0);
  learned.Remove("我在", "书店", 1.0);
  EXPECT_EQ(learned.CharacterGain("我在", "书店"), 0.0);
  learned.Add("我在", "书店", 1.0, 3);
  const std::string stored = learned.Pack("1在");
  ASSERT_GT(learned.CharacterGain("我在", "书店"), 0.0);
  learned.Restore("1在", "");
  learned.Restore("2我在", "");
  EXPECT_EQ(learned.CharacterGain("我在", "书店"), 0.0);
  ASSERT_TRUE(learned.Unpack("1在", stored));
  EXPECT_GT(learned.CharacterGain("我在", "书店"), 0.0);
  learned.Clear();
  EXPECT_EQ(learned.CharacterGain("我在", "书店"), 0.0);
}

TEST(LearnedCharacters, ALongerWordStillSpeaksForAForgottenOne) {
  LearnedContext learned;
  learned.Add("附近的", "景点", 1.0, 1);
  learned.Add("我想去", "景点门票", 1.0, 2);
  const double both = learned.CharacterGain("附近的", "景点");
  learned.Forget("景点");
  EXPECT_LT(learned.CharacterGain("附近的", "景点"), both);
  learned.Forget("景点门票");
  EXPECT_EQ(learned.CharacterGain("附近的", "景点"), 0.0);
}

TEST(LearnedCharacters, MarksLettersAndTheUnknownStartAnew) {
  LearnedContext learned;
  learned.Add("好的，", "书店", 1.0, 1);  // the start of a text
  EXPECT_GT(learned.CharacterGain("", "书"), 0.0);
  EXPECT_GT(learned.CharacterGain("iPhone", "书"), 0.0);
  EXPECT_EQ(learned.CharacterGain("我", "书"), 0.0);
  const std::string unknown(1, cyime::kUnknownBefore);
  EXPECT_EQ(learned.CharacterGain(unknown, "书"), 0.0);
  EXPECT_GT(learned.CharacterGain(unknown, "书店"), 0.0);
  // Not UTF-8: neither thrown nor counted.
  learned.Add("我在", "\xD6\xD0\xCE\xC4", 1.0, 2);
  EXPECT_GE(learned.CharacterGain("\xE4\xBD", "\xD6\xD0书店\xE4"), 0.0);
}
