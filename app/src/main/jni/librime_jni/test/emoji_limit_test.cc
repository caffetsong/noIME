// 候选里的表情最多一个、最早排第三（emoji_limit.h）。No librime: g++ -std=c++17 -I.. emoji_limit_test.cc && ./a.out
// The menu loop below is the one EmojiLimitTranslation (candidate_pins.cc) runs over Rime's candidates.
#include "../emoji_limit.h"
#include <cstdio>
#include <deque>
#include <set>
#include <string>
#include <vector>

using cyime::emoji_limit::ExtraKind;
using cyime::emoji_limit::ExtraPlacement;
using cyime::emoji_limit::IsDatetimeType;
using cyime::emoji_limit::IsEmoji;
using cyime::emoji_limit::IsExpandedExtraType;
using cyime::emoji_limit::IsGreekType;
using cyime::emoji_limit::OverflowTypeFor;
using cyime::emoji_limit::Placement;

struct Item { std::string text; bool simplified; };
struct TypedItem { std::string text; std::string type; };
struct OutItem { std::string text; bool expanded_only; };

static ExtraKind ClassifyItem(const TypedItem& item) {
  if (item.type == "simplified" && IsEmoji(item.text)) return ExtraKind::kEmoji;
  if (IsDatetimeType(item.type)) return ExtraKind::kDatetime;
  if (IsGreekType(item.type)) return ExtraKind::kGreek;
  return ExtraKind::kNormal;
}

static std::vector<OutItem> ExtraMenu(const std::vector<TypedItem>& source, bool pinned_emoji = false) {
  ExtraPlacement placement(pinned_emoji);
  std::vector<OutItem> shown;
  std::set<std::string> seen_extras;
  std::string held_datetime, held_greek, held_emoji;
  std::deque<OutItem> deferred;
  size_t next = 0;
  while (true) {
    if (const auto due = placement.NextPrimaryDue(); due != ExtraKind::kNormal) {
      std::string& slot = due == ExtraKind::kDatetime ? held_datetime
                        : due == ExtraKind::kGreek ? held_greek : held_emoji;
      shown.push_back({std::move(slot), false});
      slot.clear();
      placement.MarkPrimaryShown(due);
      continue;
    }
    if (placement.OverflowDue() && !deferred.empty()) {
      shown.push_back(std::move(deferred.front()));
      deferred.pop_front();
      continue;
    }
    if (next == source.size()) {
      if (const auto end_due = placement.NextPrimaryAtEnd(); end_due != ExtraKind::kNormal) {
        std::string& slot = end_due == ExtraKind::kDatetime ? held_datetime : held_greek;
        shown.push_back({std::move(slot), false});
        slot.clear();
        placement.MarkPrimaryShown(end_due);
        continue;
      }
      if (!deferred.empty()) {
        shown.push_back(std::move(deferred.front()));
        deferred.pop_front();
        continue;
      }
      break;
    }
    const auto& item = source[next++];
    const auto kind = ClassifyItem(item);
    if ((kind == ExtraKind::kDatetime || kind == ExtraKind::kGreek) &&
        !seen_extras.insert(item.text).second) {
      continue;
    }
    switch (placement.Offer(kind)) {
      case ExtraPlacement::Action::kShow:
        shown.push_back({item.text, false});
        break;
      case ExtraPlacement::Action::kShowOverflow:
        shown.push_back({item.text, true});
        break;
      case ExtraPlacement::Action::kHoldPrimary:
        if (kind == ExtraKind::kDatetime) held_datetime = item.text;
        else if (kind == ExtraKind::kGreek) held_greek = item.text;
        else if (kind == ExtraKind::kEmoji) held_emoji = item.text;
        break;
      case ExtraPlacement::Action::kHoldOverflow:
        deferred.push_back({item.text, true});
        break;
      case ExtraPlacement::Action::kDrop:
        break;
    }
  }
  return shown;
}

static std::string JoinOut(const std::vector<OutItem>& items) {
  std::string out;
  for (const auto& item : items) {
    if (!out.empty()) out += " ";
    out += item.text;
    if (item.expanded_only) out += "[E]";
  }
  return out;
}

static std::vector<std::string> Menu(const std::vector<Item>& source, bool pinned_emoji = false) {
  Placement placement(pinned_emoji);
  std::vector<std::string> shown;
  std::string held;
  size_t next = 0;
  while (true) {
    if (placement.HeldDue()) { shown.push_back(held); placement.ShowHeld(); continue; }
    if (next == source.size()) break;
    const auto& item = source[next++];
    switch (placement.Offer(item.simplified && IsEmoji(item.text))) {
      case Placement::Action::kShow: shown.push_back(item.text); break;
      case Placement::Action::kHold: held = item.text; break;
      case Placement::Action::kDrop: break;
    }
  }
  return shown;
}

static int failures = 0;
static void Expect(bool ok, const char* what) {
  if (!ok) { std::printf("FAIL: %s\n", what); ++failures; }
}
static std::string Join(const std::vector<std::string>& texts) {
  std::string out;
  for (const auto& t : texts) out += (out.empty() ? "" : " ") + t;
  return out;
}

int main() {
  // Emoji: pictographs, ZWJ sequences, flags, keycaps, BMP emoji shown as emoji, text-default symbols with FE0F.
  for (const char* e : {"😄", "👍", "🙆‍♀️", "👨‍👩‍👧", "🇨🇳", "1️⃣", "#️⃣", "⭐", "✨", "☕", "⚡", "❤️", "☀️", "👍🏽", "🏻"})
    Expect(IsEmoji(e), e);
  // Not emoji: words, the 打符号名出符号 symbols (text symbols), digits, mixed text.
  for (const char* t : {"开心", "ok", "1", "#", "★", "☆", "♥", "♀", "✓", "←", "①", "℃", "²", "+", "开心😄", "😄a", ""})
    Expect(!IsEmoji(t), t);
  Expect(!IsEmoji(std::string("\xF0\x9F\x98", 3)), "truncated UTF-8");

  // kaixin: 开心 😄 😊 ... → the first emoji third, the second gone.
  auto menu = Menu({{"开心", false}, {"😄", true}, {"😊", true}, {"凯欣", false}, {"开", false}, {"🥳", true}});
  Expect(Join(menu) == "开心 凯欣 😄 开", Join(menu).c_str());
  // An emoji already third or later keeps its place.
  menu = Menu({{"好的", false}, {"浩荡", false}, {"号的", false}, {"👌", true}, {"🙆‍♂️", true}, {"好", false}});
  Expect(Join(menu) == "好的 浩荡 号的 👌 好", Join(menu).c_str());
  // Second place moves to third.
  menu = Menu({{"赞", false}, {"👍", true}, {"站", false}, {"🙌", true}, {"沾", false}});
  Expect(Join(menu) == "赞 站 👍 沾", Join(menu).c_str());
  // Only one other candidate: the emoji cannot be third and is not shown.
  menu = Menu({{"赞", false}, {"👍", true}});
  Expect(Join(menu) == "赞", Join(menu).c_str());
  // Emoji that are not simplifier output (punct lists, user phrases) are left alone.
  menu = Menu({{"😀", false}, {"😃", false}, {"😄", false}});
  Expect(Join(menu) == "😀 😃 😄", Join(menu).c_str());
  // Symbols from 打符号名出符号 (also simplifier output) are not emoji.
  menu = Menu({{"星号", false}, {"★", true}, {"☆", true}, {"⭐", true}, {"✨", true}, {"心", false}});
  Expect(Join(menu) == "星号 ★ ☆ ⭐ 心", Join(menu).c_str());
  // A pinned emoji counts as the one emoji: no other is shown.
  menu = Menu({{"开心", false}, {"😄", true}, {"凯欣", false}, {"开", false}}, true);
  Expect(Join(menu) == "开心 凯欣 开", Join(menu).c_str());
  // Never more than one in a long menu.
  std::vector<Item> many;
  for (int i = 0; i < 40; ++i) many.push_back({i % 2 ? "😄" : "字", i % 2 == 1});
  int emoji = 0;
  for (const auto& t : Menu(many)) emoji += IsEmoji(t);
  Expect(emoji == 1, "one emoji in a long menu");

  // ExtraPlacement: shijian with both datetime and emoji on (2026-12-18 user screenshot regression).
  // 事件 must stay 2nd; 22:12 goes 3rd; ⌚ goes 4th (never ahead of 事件); 22:12:56 is deferred & expanded-only.
  {
    auto out = ExtraMenu({
        {"时间", "phrase"}, {"⌚", "simplified"}, {"22:12", "cyime_datetime"}, {"22:12:56", "cyime_datetime"},
        {"事件", "phrase"}, {"实践", "phrase"}, {"失恋", "phrase"}, {"世间", "phrase"},
    });
    const auto got = JoinOut(out);
    Expect(got == "时间 事件 22:12 ⌚ 实践 失恋 22:12:56[E] 世间", ("shijian: " + got).c_str());
  }
  // ExtraPlacement: riqi with 3 date formats -> 日起 stays 2nd, only 1st format in bar, other 2 expanded-only.
  {
    auto out = ExtraMenu({
        {"日期", "phrase"}, {"2026-12-18", "cyime_datetime"}, {"2026年12月18日", "cyime_datetime"},
        {"12月18日 星期五", "cyime_datetime"}, {"日起", "phrase"}, {"日企", "phrase"},
        {"日妻", "phrase"}, {"日泣", "phrase"},
    });
    const auto got = JoinOut(out);
    Expect(got == "日期 日起 2026-12-18 日企 日妻 2026年12月18日[E] 12月18日 星期五[E] 日泣",
           ("riqi: " + got).c_str());
  }
  // ExtraPlacement: xingqi with 2 weekday formats -> 兴起 stays 2nd, 周五 expanded-only.
  {
    auto out = ExtraMenu({
        {"星期", "phrase"}, {"星期五", "cyime_datetime"}, {"周五", "cyime_datetime"},
        {"兴起", "phrase"}, {"星琪", "phrase"}, {"行期", "phrase"}, {"星旗", "phrase"},
    });
    const auto got = JoinOut(out);
    Expect(got == "星期 兴起 星期五 星琪 行期 周五[E] 星旗", ("xingqi: " + got).c_str());
  }
  // ExtraPlacement: sj shortcut with duplicate datetime from both date_translator and cyime_datetime.
  {
    auto out = ExtraMenu({
        {"手机", "phrase"}, {"时间", "phrase"}, {"22:12", "cyime_datetime"}, {"22:12", "cyime_datetime"},
        {"22:12:56", "cyime_datetime"}, {"世界", "phrase"}, {"司机", "phrase"},
        {"22:12:56", "cyime_datetime"}, {"晚上 10:12", "cyime_datetime"}, {"10:12 PM", "cyime_datetime"},
        {"设计", "phrase"},
    });
    const auto got = JoinOut(out);
    Expect(got == "手机 时间 22:12 世界 司机 22:12:56[E] 晚上 10:12[E] 10:12 PM[E] 设计",
           ("sj: " + got).c_str());
  }
  // ExtraPlacement: pure shortcut (rqzh) with 0 ordinary words still emits 1st format in bar and rest expanded-only.
  {
    auto out = ExtraMenu({
        {"二〇二六年十二月十八日", "cyime_datetime"},
        {"二零二六年十二月十八日", "cyime_datetime"},
        {"2026年12月18日", "cyime_datetime"},
    });
    const auto got = JoinOut(out);
    Expect(got == "二〇二六年十二月十八日 二零二六年十二月十八日[E] 2026年12月18日[E]",
           ("rqzh: " + got).c_str());
  }
  // ExtraPlacement: 1 ordinary word + datetime + emoji -> datetime kept, emoji still dropped (<2 ordinary words).
  {
    auto out = ExtraMenu({
        {"时间", "phrase"}, {"⌚", "simplified"}, {"22:12", "cyime_datetime"}, {"22:12:56", "cyime_datetime"},
    });
    const auto got = JoinOut(out);
    Expect(got == "时间 22:12 22:12:56[E]", ("single word: " + got).c_str());
  }
  // ExtraPlacement: greek letters -> lowercase at 3rd, uppercase expanded-only.
  {
    auto out = ExtraMenu({
        {"批", "phrase"}, {"皮", "phrase"}, {"π", "greek"}, {"Π", "greek"},
        {"匹", "phrase"}, {"屁", "phrase"}, {"疲", "phrase"},
    });
    const auto got = JoinOut(out);
    Expect(got == "批 皮 π 匹 屁 Π[E] 疲", ("greek: " + got).c_str());
  }
  // Helper type predicates.
  Expect(IsExpandedExtraType(OverflowTypeFor(ExtraKind::kDatetime)), "datetime extra type");
  Expect(IsExpandedExtraType(OverflowTypeFor(ExtraKind::kGreek)), "greek extra type");
  Expect(!IsExpandedExtraType("cyime_datetime"), "primary datetime not expanded-only");
  Expect(!IsExpandedExtraType("phrase"), "phrase not expanded-only");

  if (failures) return 1;
  std::printf("emoji_limit_test: all passed\n");
  return 0;
}
