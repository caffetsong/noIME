#pragma once
// 候选里的附加条目（表情、时间日期、希腊字母）在候选栏顶条上同类最多一个、最早排第三（保前两个普通词）；
// 表情多余的不出（Cyletix 2026-12-07），时间日期和希腊字母多余的格式标记为仅展开页显示并延后到前 4 个普通词之后
// （Cyletix 2026-12-18：「时间的条目占太多了，说好的第三个 同类只能有一个呢，打个事件还要展开找词，多余的都放到展开里」）。
// 这里在每个方案自己的过滤器之后（cyime_pins 过滤器里，engine.cc 把它接在所有方案后面）统一处理，
// 所以所有布局、所有方案（26 键、九键、14/17/18 键、双拼、注音、五笔、仓颉、自建和导入方案）都一样：
// - 前面至少有两个普通候选（时间/日期/希腊字母互相不计入普通候选）：原来就排第三或更后，位置不变；排第一、第二的，
//   挪到第二个普通候选后面。表情凑不满两个普通候选不出；时间日期和希腊字母在纯快捷码（如 rqzh/rqen）下仍保留在末尾。
// - 候选栏顶条里同类最多一个：时间日期首个（如 22:12、2026-12-18、星期五）排第三起，其余格式（22:12:56、2026年12月18日、
//   周五、晚上 10:12 等）包成 cyime_datetime_extra（希腊字母大写包成 cyime_greek_extra），延后到第 4 个普通词之后并只在展开页显示。
// - 表情只管 simplifier 转出来的（候选类型 simplified）。用户自己固定的候选（cyime_pins）不挪不删；
//   符号方案里专门列表情的（/bq 这类 punct 候选）、我的短语里写的表情不受影响。
// 肤色不在候选栏上一个个摆出来：长按（Windows 右键）这个表情选肤色（安卓 EmojiSkinTone、Windows emoji_tone.hpp）。
// Shared by CyIME Android (app/src/main/jni/librime_jni) and CyIME Windows (third_party/cyime-engine/policy); keep both
// copies identical. No librime types here, so the rules can be tested without the engine (test/emoji_limit_test.cc).
#include <cstddef>
#include <cstdint>
#include <string>

namespace cyime::emoji_limit {

// The place a primary auxiliary candidate may take at the earliest (1-based): always protect the first two ordinary words.
constexpr std::size_t kEarliestPlace = 3;

// Ordinary candidates before deferred overflow extras (2nd+ datetime / greek) appear in the raw menu.
// Four ordinary words + one primary extra keeps a 5-item first page free of overflow while Android's
// expanded grid surfaces them right in row 1 (and hides them from the top bar via the expanded-only tag).
constexpr std::size_t kOverflowAfterWords = 4;

// Candidate types emitted for overflow extras: hidden from the collapsed/top candidate bar, shown in the expanded grid.
constexpr char kDatetimeExtraType[] = "cyime_datetime_extra";
constexpr char kGreekExtraType[] = "cyime_greek_extra";

enum class ExtraKind {
  kNormal,
  kDatetime,
  kGreek,
  kEmoji,
};

inline bool IsDatetimeType(const std::string& type) {
  return type == "cyime_datetime" || type == "date" || type == "time" || type == "week" ||
         type == "datetime" || type == "timestamp" || type == "lunar" || type == "date_hint" ||
         type == kDatetimeExtraType;
}

inline bool IsGreekType(const std::string& type) {
  return type == "greek" || type == kGreekExtraType;
}

inline bool IsExpandedExtraType(const std::string& type) {
  return type == kDatetimeExtraType || type == kGreekExtraType;
}

inline const char* OverflowTypeFor(ExtraKind kind) {
  return kind == ExtraKind::kGreek ? kGreekExtraType : kDatetimeExtraType;
}

namespace detail {
// Code points of UTF-8 text; false for malformed text.
template <typename Visit>
inline bool ForEachCodePoint(const std::string& text, Visit visit) {
  for (std::size_t i = 0; i < text.size();) {
    const auto c = static_cast<unsigned char>(text[i]);
    std::uint32_t cp = 0;
    std::size_t extra = 0;
    if (c < 0x80) cp = c;
    else if ((c >> 5) == 0x6) { cp = c & 0x1F; extra = 1; }
    else if ((c >> 4) == 0xE) { cp = c & 0x0F; extra = 2; }
    else if ((c >> 3) == 0x1E) { cp = c & 0x07; extra = 3; }
    else return false;
    if (i + extra >= text.size() && extra) return false;
    for (std::size_t k = 1; k <= extra; ++k) {
      const auto next = static_cast<unsigned char>(text[i + k]);
      if ((next >> 6) != 0x2) return false;
      cp = (cp << 6) | (next & 0x3F);
    }
    if (!visit(cp)) return false;
    i += extra + 1;
  }
  return true;
}

// Shown as a colour emoji by itself (Unicode Emoji_Presentation=Yes in the BMP; emoji-data.txt).
inline bool BmpEmojiPresentation(std::uint32_t cp) {
  switch (cp) {
    case 0x231A: case 0x231B: case 0x23F0: case 0x23F3: case 0x25FD: case 0x25FE: case 0x2614: case 0x2615:
    case 0x267F: case 0x2693: case 0x26A1: case 0x26AA: case 0x26AB: case 0x26BD: case 0x26BE: case 0x26C4:
    case 0x26C5: case 0x26CE: case 0x26D4: case 0x26EA: case 0x26F2: case 0x26F3: case 0x26F5: case 0x26FA:
    case 0x26FD: case 0x2705: case 0x270A: case 0x270B: case 0x2728: case 0x274C: case 0x274E: case 0x2753:
    case 0x2754: case 0x2755: case 0x2757: case 0x2795: case 0x2796: case 0x2797: case 0x27B0: case 0x27BF:
    case 0x2B1B: case 0x2B1C: case 0x2B50: case 0x2B55:
      return true;
    default:
      return (cp >= 0x23E9 && cp <= 0x23EC) || (cp >= 0x2648 && cp <= 0x2653);
  }
}

// A code point that makes text an emoji: pictographs from U+1F000, the emoji variation selector, the keycap mark,
// or a BMP character shown as emoji by itself.
inline bool Pictographic(std::uint32_t cp) {
  return (cp >= 0x1F000 && cp <= 0x1FAFF) || cp == 0xFE0F || cp == 0x20E3 || BmpEmojiPresentation(cp);
}

// A code point an emoji sequence may also contain: joiner, tags, symbols it is built from (♀ ♂ ⚕ ❤), keycap bases.
inline bool EmojiPart(std::uint32_t cp) {
  return Pictographic(cp) || cp == 0x200D || cp == 0xFE0E || (cp >= 0xE0020 && cp <= 0xE007F) ||
         (cp >= 0x2000 && cp <= 0x2BFF) || cp == 0x3030 || cp == 0x303D || cp == 0x3297 || cp == 0x3299 ||
         cp == 0x00A9 || cp == 0x00AE || (cp >= '0' && cp <= '9') || cp == '#' || cp == '*';
}
}  // namespace detail

// Text that is one emoji (or an emoji sequence): every code point belongs to emoji, and one of them shows it as an
// emoji. Symbols the 打符号名出符号 table gives (★ ♥ ✓ ← ① ℃) are not emoji: they are text symbols.
inline bool IsEmoji(const std::string& text) {
  if (text.empty()) return false;
  bool pictographic = false;
  const bool parts = detail::ForEachCodePoint(text, [&](std::uint32_t cp) {
    pictographic = pictographic || detail::Pictographic(cp);
    return detail::EmojiPart(cp);
  });
  return parts && pictographic;
}

// Decides candidate by candidate where the menu's one emoji goes. The caller reads candidates in order and asks
// Offer for each; a held emoji is shown as soon as HeldDue (after the second other candidate).
class Placement {
 public:
  enum class Action { kShow, kHold, kDrop };
  // `shown`: an emoji is already in the menu (the user pinned one), so no other is shown.
  explicit Placement(bool shown = false) : shown_(shown) {}
  Action Offer(bool emoji) {
    if (!emoji) { ++others_; return Action::kShow; }
    if (shown_ || held_) return Action::kDrop;
    if (others_ + 1 >= kEarliestPlace) { shown_ = true; return Action::kShow; }
    held_ = true;
    return Action::kHold;
  }
  // The held emoji may be shown now: enough other candidates are before it.
  bool HeldDue() const { return held_ && others_ + 1 >= kEarliestPlace; }
  void ShowHeld() { held_ = false; shown_ = true; }
  bool holding() const { return held_; }

 private:
  std::size_t others_ = 0;
  bool shown_ = false;
  bool held_ = false;
};

// Unified candidate-by-candidate placement for ordinary words and auxiliary kinds (datetime, greek, emoji).
// Only kNormal candidates count toward kEarliestPlace and kOverflowAfterWords, so datetime hints can never
// push the 2nd real word out of place 2 or let an emoji sneak ahead of it.
class ExtraPlacement {
 public:
  enum class Action {
    kShow,          // Emit immediately as a regular bar-visible candidate
    kHoldPrimary,   // Hold as this kind's one primary candidate until 2 ordinary words precede it
    kHoldOverflow,  // Hold as an expanded-only overflow item until kOverflowAfterWords ordinary words precede it
    kShowOverflow,  // Emit immediately as an expanded-only overflow item
    kDrop,          // Discard (2nd+ emoji)
  };

  explicit ExtraPlacement(bool pinned_emoji = false) : emoji_shown_(pinned_emoji) {}

  Action Offer(ExtraKind kind) {
    switch (kind) {
      case ExtraKind::kNormal:
        ++others_;
        return Action::kShow;
      case ExtraKind::kEmoji:
        if (emoji_shown_ || emoji_held_) return Action::kDrop;
        if (others_ + 1 >= kEarliestPlace) {
          emoji_shown_ = true;
          return Action::kShow;
        }
        emoji_held_ = true;
        return Action::kHoldPrimary;
      case ExtraKind::kDatetime:
        if (!datetime_shown_ && !datetime_held_) {
          if (others_ + 1 >= kEarliestPlace) {
            datetime_shown_ = true;
            return Action::kShow;
          }
          datetime_held_ = true;
          return Action::kHoldPrimary;
        }
        return (others_ >= kOverflowAfterWords && !datetime_held_) ? Action::kShowOverflow : Action::kHoldOverflow;
      case ExtraKind::kGreek:
        if (!greek_shown_ && !greek_held_) {
          if (others_ + 1 >= kEarliestPlace) {
            greek_shown_ = true;
            return Action::kShow;
          }
          greek_held_ = true;
          return Action::kHoldPrimary;
        }
        return (others_ >= kOverflowAfterWords && !greek_held_) ? Action::kShowOverflow : Action::kHoldOverflow;
    }
    return Action::kShow;
  }

  // Deterministic priority once 2 ordinary words have been shown: datetime -> greek -> emoji.
  ExtraKind NextPrimaryDue() const {
    if (others_ + 1 < kEarliestPlace) return ExtraKind::kNormal;
    if (datetime_held_) return ExtraKind::kDatetime;
    if (greek_held_) return ExtraKind::kGreek;
    if (emoji_held_) return ExtraKind::kEmoji;
    return ExtraKind::kNormal;
  }

  // At end of stream (fewer than 2 ordinary words, e.g. pure shortcut rqzh/rqen): keep datetime and greek
  // primaries, while still dropping emoji when fewer than 2 ordinary words exist.
  ExtraKind NextPrimaryAtEnd() const {
    if (datetime_held_) return ExtraKind::kDatetime;
    if (greek_held_) return ExtraKind::kGreek;
    return ExtraKind::kNormal;
  }

  void MarkPrimaryShown(ExtraKind kind) {
    if (kind == ExtraKind::kDatetime) { datetime_held_ = false; datetime_shown_ = true; }
    else if (kind == ExtraKind::kGreek) { greek_held_ = false; greek_shown_ = true; }
    else if (kind == ExtraKind::kEmoji) { emoji_held_ = false; emoji_shown_ = true; }
  }

  bool OverflowDue() const {
    return others_ >= kOverflowAfterWords && !datetime_held_ && !greek_held_ && !emoji_held_;
  }

 private:
  std::size_t others_ = 0;
  bool emoji_shown_ = false;
  bool emoji_held_ = false;
  bool datetime_shown_ = false;
  bool datetime_held_ = false;
  bool greek_shown_ = false;
  bool greek_held_ = false;
};

}  // namespace cyime::emoji_limit
