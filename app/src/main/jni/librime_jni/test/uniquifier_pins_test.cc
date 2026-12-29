// Link with the host replay's rime-static and dependencies (or compile with
// librime_jni/candidate_pins.cc, librime/src/rime/gear/uniquifier.cc, menu.cc, translation.cc).
// Verifies that cyime_pins (EmojiLimitTranslation, SentenceBlockTranslation, PinTranslation)
// appended after uniquifier never causes the last candidate (or buffered candidates) to repeat.
#include "../candidate_pins.h"
#include <cstdio>
#include <filesystem>
#include <iostream>
#include <string>
#include <utility>
#include <vector>
#include <rime/candidate.h>
#include <rime/filter.h>
#include <rime/gear/uniquifier.h>
#include <rime/menu.h>
#include <rime/registry.h>
#include <rime/ticket.h>
#include <rime/translation.h>

using namespace rime;

namespace {

int failures = 0;

void Expect(bool ok, const std::string& what) {
  if (!ok) {
    std::cerr << "FAIL: " << what << '\n';
    ++failures;
  }
}

std::string Join(const std::vector<std::string>& items) {
  std::string out;
  for (size_t i = 0; i < items.size(); ++i) {
    if (i) out += " ";
    out += items[i];
  }
  return out;
}

// Simulates a lookahead filter appended after uniquifier (PinTranslation, SentenceBlockTranslation,
// or a schema's post-uniquifier Lua filter) that drains up to kLookahead candidates before
// Menu::Prepare has pushed any candidate into Menu::candidates_.
class LookaheadFilter : public Filter {
 public:
  explicit LookaheadFilter(size_t lookahead) : Filter(Ticket{}), lookahead_(lookahead) {}
  an<Translation> Apply(an<Translation> translation, CandidateList*) override {
    if (!translation) return translation;
    auto out = New<FifoTranslation>();
    for (size_t i = 0; i < lookahead_ && !translation->exhausted(); ++i) {
      if (auto c = translation->Peek()) out->Append(c);
      translation->Next();
    }
    if (translation->exhausted()) return out;
    return out + translation;
  }

 private:
  size_t lookahead_;
};

struct MenuResult {
  std::vector<std::string> texts;
  std::vector<size_t> genuine_counts;
};

MenuResult RunWithPins(const std::vector<std::pair<std::string, std::string>>& items,
                       size_t extra_lookahead = 0) {
  Menu menu;
  auto fifo = New<FifoTranslation>();
  for (const auto& [text, type] : items) {
    fifo->Append(New<SimpleCandidate>(type, 0, 2, text));
  }
  menu.AddTranslation(fifo);
  Uniquifier uniq(Ticket{});
  menu.AddFilter(&uniq);
  auto* comp = Filter::Require("cyime_pins");
  the<Filter> pins(comp->Create(Ticket{}));
  menu.AddFilter(pins.get());
  LookaheadFilter lookahead(extra_lookahead);
  if (extra_lookahead > 0) menu.AddFilter(&lookahead);
  menu.Prepare(50);
  MenuResult result;
  for (size_t i = 0; i < menu.candidate_count(); ++i) {
    auto c = menu.GetCandidateAt(i);
    result.texts.push_back(c->text());
    result.genuine_counts.push_back(Candidate::GetGenuineCandidates(c).size());
  }
  return result;
}

}  // namespace

int main() {
  const auto dir = std::filesystem::temp_directory_path() / "cyime_uniquifier_pins_test";
  std::filesystem::remove_all(dir);
  std::filesystem::create_directories(dir);
  cyime::pins::Initialize(dir.string());

  // Regression: ik -> 溃 澡 溃 澡 previously produced 溃 澡 澡 because EmojiLimitTranslation
  // called source_->Next() before Menu::Prepare pushed 澡 into Menu::candidates_.
  {
    auto r = RunWithPins({{"溃", "table"}, {"澡", "table"}, {"溃", "completion"}, {"澡", "completion"}});
    Expect(Join(r.texts) == "溃 澡", "ik repeated set -> got: " + Join(r.texts));
    Expect(r.genuine_counts.size() == 2 && r.genuine_counts[0] == 2 && r.genuine_counts[1] == 2,
           "ik candidates should preserve UniquifiedCandidate merge");
  }
  // Longer repeated list: last candidate must not repeat.
  {
    auto r = RunWithPins({{"甲", "table"}, {"乙", "table"}, {"丙", "table"},
                          {"甲", "table"}, {"乙", "table"}, {"丙", "table"}});
    Expect(Join(r.texts) == "甲 乙 丙", "abc repeated -> got: " + Join(r.texts));
  }
  // Adjacent duplicates at start and at end.
  {
    auto r1 = RunWithPins({{"溃", "table"}, {"澡", "table"}, {"澡", "user_table"}});
    Expect(Join(r1.texts) == "溃 澡", "tail adjacent duplicate -> got: " + Join(r1.texts));
    Expect(r1.genuine_counts.size() == 2 && r1.genuine_counts[1] == 2,
           "tail adjacent duplicate should merge into UniquifiedCandidate");

    auto r2 = RunWithPins({{"溃", "user_table"}, {"溃", "table"}, {"澡", "table"}});
    Expect(Join(r2.texts) == "溃 澡", "head adjacent duplicate -> got: " + Join(r2.texts));
  }
  // Emoji placement + duplicate immediately after 2nd candidate.
  {
    auto r = RunWithPins({{"开心", "phrase"}, {"😄", "simplified"}, {"😊", "simplified"},
                          {"凯欣", "phrase"}, {"凯欣", "phrase"}});
    Expect(Join(r.texts) == "开心 凯欣 😄", "emoji held + duplicate -> got: " + Join(r.texts));
  }
  // Held emoji flushed cleanly at end of 2-word list.
  {
    auto r = RunWithPins({{"赞", "phrase"}, {"👍", "simplified"}, {"站", "phrase"}});
    Expect(Join(r.texts) == "赞 站 👍", "held emoji at tail -> got: " + Join(r.texts));
  }
  // Fewer than 2 non-emoji candidates: held emoji dropped.
  {
    auto r = RunWithPins({{"赞", "phrase"}, {"👍", "simplified"}});
    Expect(Join(r.texts) == "赞", "single word drops held emoji -> got: " + Join(r.texts));
  }
  // Emoji at position 1 moves to 3.
  {
    auto r = RunWithPins({{"👍", "simplified"}, {"赞", "phrase"}, {"站", "phrase"}});
    Expect(Join(r.texts) == "赞 站 👍", "leading emoji moves to 3 -> got: " + Join(r.texts));
  }
  // Emoji already 3rd stays 3rd; later emoji dropped.
  {
    auto r = RunWithPins({{"赞", "phrase"}, {"站", "phrase"}, {"👍", "simplified"},
                          {"🙌", "simplified"}, {"沾", "phrase"}});
    Expect(Join(r.texts) == "赞 站 👍 沾", "third emoji kept, second dropped -> got: " + Join(r.texts));
  }
  // Empty stream.
  {
    auto r = RunWithPins({});
    Expect(r.texts.empty(), "empty stream");
  }
  // Lookahead filter after uniquifier (same pattern as PinTranslation / SentenceBlockTranslation /
  // post-uniquifier Lua filters): Menu::candidates_ is empty during the scan, yet UniquifiedTranslation
  // must still deduplicate all yielded texts.
  {
    auto r = RunWithPins({{"溃", "table"}, {"澡", "table"}, {"溃", "completion"}, {"澡", "completion"},
                          {"丙", "table"}, {"丙", "completion"}}, /*extra_lookahead=*/8);
    Expect(Join(r.texts) == "溃 澡 丙", "lookahead filter dedup -> got: " + Join(r.texts));
  }
  // Datetime + emoji + overflow extras after uniquifier: ordinary 2nd word stays 2nd, 1st datetime 3rd,
  // 1st emoji 4th, 2nd datetime deferred past 4 ordinary words and tagged cyime_datetime_extra.
  {
    auto r = RunWithPins({{"时间", "phrase"}, {"⌚", "simplified"}, {"22:12", "cyime_datetime"},
                          {"22:12:56", "cyime_datetime"}, {"事件", "phrase"}, {"事件", "phrase"},
                          {"实践", "phrase"}, {"失恋", "phrase"}, {"世间", "phrase"}});
    Expect(Join(r.texts) == "时间 事件 22:12 ⌚ 实践 失恋 22:12:56 世间",
           "shijian datetime+emoji+dedup -> got: " + Join(r.texts));
  }

  std::filesystem::remove_all(dir);
  if (failures) return 1;
  std::printf("uniquifier_pins_test: all passed\n");
  return 0;
}
