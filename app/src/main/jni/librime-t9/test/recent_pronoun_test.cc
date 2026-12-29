#include <gtest/gtest.h>

#include <cmath>
#include <limits>
#include <string>
#include <vector>

#include "recent_pronoun.h"

using cyime::PronounIn;
using cyime::RecentPronoun;

TEST(RecentPronoun, FindsTheOneThatStandsForSomebody) {
  EXPECT_EQ(PronounIn("我和她说他来了", true), "她");
  EXPECT_EQ(PronounIn("我和她说他来了", false), "他");
  EXPECT_EQ(PronounIn("把它们收好，还有其他的", false), "它") << "其他 is no pronoun";
  EXPECT_EQ(PronounIn("其它吉他", true), "");
  EXPECT_EQ(PronounIn("", true), "");
  for (const char* word : {"维他命", "影响他人", "他乡", "真他妈的累", "排他", "維他命", "他鄉", "他媽的", "在他国", "他日", "他山之石"}) EXPECT_EQ(PronounIn(word, true), "") << word;
  EXPECT_EQ(PronounIn("尤其她喜欢", true), "她");
  EXPECT_EQ(PronounIn("他妈妈来了", true), "他");
  EXPECT_EQ(PronounIn("他国庆去", true), "他");
  EXPECT_EQ(PronounIn("abc，。", false), "");
  EXPECT_EQ(PronounIn("\xE5\xA5", false), "") << "half a character";
}

TEST(RecentPronoun, AsInAnotherText) {
  EXPECT_EQ(cyime::PronounAsIn("其他人等她给他", "他用iPhone"), "其他人等他给他");
  EXPECT_EQ(cyime::PronounAsIn("她来了", "没有"), "她来了");
  EXPECT_EQ(cyime::PronounAsIn("没有", "她来了"), "没有");
}

TEST(RecentPronoun, TheSentenceThatTurnsToAnotherOneLoses) {
  RecentPronoun recent;
  const std::vector<std::string> texts{"他明天来吗", "她明天来吗", "它明天来吗", "踏明天来吗"};
  const auto weighed = [&](const std::string& before, double now) {
    std::vector<double> scores{-10, -11, -12, -13};
    recent.Weigh(before, texts, &scores, now);
    return scores;
  };
  const double t0 = 100;
  EXPECT_EQ(weighed("", t0), (std::vector<double>{-10, -11 - cyime::kPronounDefault, -12, -13}))
      << "nothing typed yet: 她 a little behind the same with 他";
  recent.Typed("我刚见到她", t0);
  recent.Typed("好的，其他的再说", t0);
  constexpr double kPull = cyime::kPronounPull;
  EXPECT_EQ(weighed("", t0), (std::vector<double>{-10 - kPull, -11, -12 - kPull, -13}));
  EXPECT_NEAR(weighed("", t0 + 10)[0], -10 - kPull / 2, 1e-9) << "fades";
  EXPECT_NEAR(weighed("", t0 + 600)[0], -10, 1e-9);
  EXPECT_EQ(weighed("它坏了，", t0), (std::vector<double>{-10 - kPull, -11 - kPull, -12, -13})) << "the text before is later";
  recent.Typed("他也来", t0);
  EXPECT_EQ(weighed("", t0)[1], -11 - kPull) << "the last one typed counts";
  recent.OtherField();
  recent.OtherField();
  EXPECT_EQ(weighed("", t0)[1], -11 - kPull / 2) << "perhaps another chat";
  recent.Typed("他也来", t0);
  EXPECT_EQ(weighed("", t0)[1], -11 - kPull);
  recent.Clear();
  EXPECT_EQ(weighed("", t0)[0], -10);
}

TEST(RecentPronoun, SeveralPeopleFollowSeveral) {
  RecentPronoun recent;
  double pull = 0;
  EXPECT_EQ(recent.Follow("", "他的", &pull, 0), "");
  recent.Typed("她真好", 0);
  EXPECT_EQ(recent.Follow("", "知道他", &pull, 0), "她");
  EXPECT_EQ(pull, cyime::kPronounPull);
  EXPECT_EQ(recent.Follow("", "我们", &pull, 0), "");
  EXPECT_EQ(recent.Follow("", "他们都来", &pull, 0), "") << "她, then 他们 or 她们: not known";
  EXPECT_EQ(pull, 0);
  recent.Typed("他们和她们都来", 0);
  EXPECT_EQ(recent.Follow("", "他们都来", &pull, 0), "她");
  recent.Typed("他走了", 0);
  EXPECT_EQ(recent.Follow("", "她的", &pull, 0), "他");
  EXPECT_EQ(recent.Follow("", "他们都来", &pull, 0), "她") << "the last of several";
  EXPECT_EQ(recent.Follow("它们和她，", "他们都来", &pull, 0), "它");
  EXPECT_EQ(recent.Follow("它们和她，", "他来", &pull, 0), "她");
  recent.OtherField();
  recent.Typed("他来了", 0);
  EXPECT_EQ(recent.Follow("", "他们都来", &pull, 0), "她");
  EXPECT_EQ(pull, cyime::kPronounPull / 2) << "typed in the other text field";
  recent.Follow("", "她的", &pull, 0);
  EXPECT_EQ(pull, cyime::kPronounPull);
}

TEST(RecentPronoun, LeavesWhatHasNoScore) {
  RecentPronoun recent;
  recent.Typed("她");
  std::vector<double> scores{std::numeric_limits<double>::quiet_NaN(), -std::numeric_limits<double>::infinity()};
  recent.Weigh("", {"他来了吗", "他走了吗"}, &scores);
  EXPECT_TRUE(std::isnan(scores[0]));
  EXPECT_TRUE(std::isinf(scores[1]));
  std::vector<double> fewer{-1};
  recent.Weigh("", {"他来了吗", "他走了吗"}, &fewer);
  EXPECT_EQ(fewer, std::vector<double>{-1});
}

TEST(RecentPronoun, WithNothingToFollowSheGoesALittleBehindTheSameWithHe) {
  RecentPronoun recent;
  const auto weighed = [&](const std::vector<std::string>& texts, const std::string& before = "") {
    std::vector<double> scores(texts.size(), -10);
    recent.Weigh(before, texts, &scores, 100);
    return scores;
  };
  constexpr double kDefault = cyime::kPronounDefault;
  EXPECT_EQ(weighed({"她明天来吗", "他明天来吗"}), (std::vector<double>{-10 - kDefault, -10}));
  EXPECT_EQ(weighed({"她们明天来吗", "他们明天来吗"}), (std::vector<double>{-10 - kDefault, -10})) << "她们 and 他们 too";
  EXPECT_EQ(weighed({"她明天来吗", "踏明天来吗"}), (std::vector<double>{-10, -10})) << "only against the same with 他";
  EXPECT_EQ(weighed({"她明天来吗", "它明天来吗"}), (std::vector<double>{-10, -10})) << "它 is not touched";
  EXPECT_EQ(weighed({"他说她明天来", "他说他明天来"}), (std::vector<double>{-10, -10})) << "only where the first one stands";
  EXPECT_EQ(weighed({"我和她说", "我和他说"}, "她刚来，"), (std::vector<double>{-10, -10 - cyime::kPronounPull}))
      << "named in the text before: that one, not the default";
  recent.Typed("我见到她了", 100);
  EXPECT_EQ(weighed({"她明天来吗", "他明天来吗"}), (std::vector<double>{-10, -10 - cyime::kPronounPull})) << "typed here: that one";
  std::vector<double> few{-10};
  recent.Weigh("", {"她明天来吗", "他明天来吗"}, &few, 100);
  EXPECT_EQ(few, std::vector<double>{-10}) << "scores of another size are left";
}
