#include <gtest/gtest.h>
#include "t9_candidate_pool.h"
#include <memory>
#include <vector>
#include <string>

namespace {
struct Entry {
  std::string text;
  std::vector<int> code;
  double weight;
  double quality_len = 3;
  int matching_code_size = 0;
  bool IsPredictiveMatch() const { return matching_code_size > 0; }
};
using Pool = std::vector<std::shared_ptr<Entry>>;
auto Word(std::string text, int code, double weight) {
  return std::make_shared<Entry>(Entry{text, {code}, weight});
}
TEST(T9CandidatePool, LateSystemSourceCannotBeStarvedByUserEntries) {
  Pool pool;
  for (int i = 0; i < 64; ++i) pool.push_back(Word("user" + std::to_string(i), 1, -100-i));
  pool.push_back(Word("system", 2, -1));
  auto reversed = pool;
  std::reverse(reversed.begin(), reversed.end());
  rime::T9MergeEntries(pool, 8);
  rime::T9MergeEntries(reversed, 8);
  ASSERT_EQ(8u, pool.size());
  ASSERT_EQ("system", pool.front()->text);
  for (size_t i = 0; i < pool.size(); ++i) EXPECT_EQ(pool[i], reversed[i]);
}
TEST(T9CandidatePool, DifferentPronunciationsAndMatchTypesRetainIdentity) {
  Pool pool{Word("same", 1, -1), Word("same", 2, -2), Word("same", 1, -3)};
  auto completion = Word("same", 1, -1);
  completion->matching_code_size = 1;
  pool.push_back(completion);
  rime::T9MergeEntries(pool, 8);
  ASSERT_EQ(3u, pool.size());
  EXPECT_EQ(2, pool[1]->code[0]);
  EXPECT_TRUE(pool[2]->IsPredictiveMatch());
}
TEST(T9CandidatePool, LowerFrequencyReadingSurvivesHomophoneFlood) {
  Pool pool;
  for (int i=0; i<20; ++i) pool.push_back(Word(std::to_string(i),1,-i));
  pool.push_back(Word("different reading",2,-30));
  rime::T9MergeEntries(pool, 8);
  EXPECT_EQ(8u, pool.size());
  EXPECT_TRUE(std::any_of(pool.begin(),pool.end(),[](auto entry){ return entry->code[0]==2; }));
}
TEST(T9CandidatePool, PickedWordsTakeNoPlaceOfTheOthers) {
  // The pool of a new user: eight words, the last two rare.
  Pool fresh;
  for (int i = 0; i < 8; ++i) fresh.push_back(Word("word" + std::to_string(i), 1 + i % 2, -i));
  auto pool = fresh;
  // Six words he picked, their picks in their weights: all of them above the dictionary's rare words.
  Pool picks;
  for (int i = 0; i < 6; ++i) picks.push_back(Word("pick" + std::to_string(i), 3, -0.5 - i));
  pool.insert(pool.end(), picks.begin(), picks.end());
  auto picked = [&](const std::shared_ptr<Entry>& entry) {
    return std::find(picks.begin(), picks.end(), entry) != picks.end();
  };
  auto together = pool;
  rime::T9MergeEntries(together, 8);
  EXPECT_TRUE(std::none_of(together.begin(), together.end(), [](auto entry) { return entry->text == "word7"; }));
  rime::T9MergeAroundPicked(pool, 8, picked);
  ASSERT_EQ(14u, pool.size());
  for (const auto& entry : fresh) EXPECT_NE(pool.end(), std::find(pool.begin(), pool.end(), entry)) << entry->text;
  for (const auto& entry : picks) EXPECT_NE(pool.end(), std::find(pool.begin(), pool.end(), entry)) << entry->text;
  EXPECT_TRUE(std::is_sorted(pool.begin(), pool.end(), rime::T9EntryBefore<std::shared_ptr<Entry>>));
  // The others still share the budget among themselves, and nothing changes without picks.
  Pool many;
  for (int i = 0; i < 20; ++i) many.push_back(Word("many" + std::to_string(i), 1, -i));
  auto plain = many;
  rime::T9MergeEntries(plain, 8);
  rime::T9MergeAroundPicked(many, 8, picked);
  ASSERT_EQ(plain.size(), many.size());
  for (size_t i = 0; i < plain.size(); ++i) EXPECT_EQ(plain[i], many[i]);
}
}  // namespace
