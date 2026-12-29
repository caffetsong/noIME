// A number right before the composition (3 + 点, 10 + 块, 25 + 岁), as it is read.
//
// The models read runs of Han characters, so a number ended the text before the composition: after 「我住8」 the word
// typed next stood after nothing at all, and hao gave 好, kuai gave 快, ri on nine keys 日 in 39th place. ReadNumbers
// writes the numbers of the text the way they are said (3 三, 25 二十五, 100 一百, 1998 一九九八, 4.5 四点五), and puts
// kNumberEnd behind one that ends the text.
//
// The word model still needs to know that it was a number. Its texts were cut at everything that is not Han, numbers
// too, so 年, 元 and 分 are common words at the beginning of its sentences and rare after a numeral in characters, while
// 个, 块 and 首 are common after one. It takes both: AfterNumber, half and half. The sentence model reads the numeral
// only.
//
// Public dialogues (KdConv, CrossWOZ), what follows a number typed as one piece, host engine: see DEVELOPMENT.md.
//
// Header only; tested in test/number_before_test.cc.
#ifndef CYIME_NUMBER_BEFORE_H_
#define CYIME_NUMBER_BEFORE_H_

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <iterator>
#include <string>

namespace cyime {

// Behind a number that ends the text: no character of any text (the app's text comes without control characters like it
// in practice, and one there is only taken for a number that was not read).
constexpr char kNumberEnd = '\x1c';

inline bool EndsInNumber(const std::string& read) { return !read.empty() && read.back() == kNumberEnd; }

// ln of the two chances of a word after a number: read on from the numeral, and at the beginning of a sentence.
inline double AfterNumber(double after_numeral, double at_beginning) {
  const double more = after_numeral > at_beginning ? after_numeral : at_beginning;
  const double less = after_numeral > at_beginning ? at_beginning : after_numeral;
  if (!std::isfinite(less)) return more - std::log(2.0);
  return more + std::log1p(std::exp(less - more)) - std::log(2.0);
}

// Digits one by one: 1998 一九九八.
inline std::string ReadDigits(const std::string& digits) {
  static const char* const kDigits[] = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
  std::string out;
  for (const char c : digits) out += kDigits[c - '0'];
  return out;
}

// A whole number as it is said; empty for one nobody reads as an amount (a telephone number, a code). `two`: how a 2 on
// its own is said (两个, but 第二 and 十二月二日).
inline std::string ReadWhole(const std::string& digits, const char* two) {
  size_t from = 0;
  while (from + 1 < digits.size() && digits[from] == '0') ++from;
  const std::string n = digits.substr(from);
  if (n.empty()) return {};
  if (n.size() > 4) {
    if (n.size() > 8 || n.compare(n.size() - 2, 2, "00") != 0) return {};
    const std::string low = n.substr(n.size() - 4);
    return ReadWhole(n.substr(0, n.size() - 4), "两") + "万" +
           (low == "0000" ? std::string() : (low[0] == '0' ? "零" : "") + ReadWhole(low, "二"));
  }
  if (n.size() == 1) return n == "2" ? two : ReadDigits(n);
  // 1998, 2026: a year nearly always.
  if (n.size() == 4 && (n.compare(0, 2, "19") == 0 || n.compare(0, 2, "20") == 0) && n.compare(2, 2, "00") != 0)
    return ReadDigits(n);
  static const char* const kPlaces[] = {"", "十", "百", "千"};
  std::string out;
  bool skipped = false;
  for (size_t i = 0; i < n.size(); ++i) {
    const size_t place = n.size() - 1 - i;
    if (n[i] == '0') { skipped = true; continue; }
    if (skipped) out += "零";
    skipped = false;
    if (n[i] == '2' && place >= 2) out += "两";
    else if (!(n[i] == '1' && place == 1 && out.empty())) out += ReadDigits(std::string(1, n[i]));
    out += kPlaces[place];
  }
  return out;
}

// The text with its numbers as they are said. Left as they are: digits next to a Latin letter (K60, 5G, iPhone15), after a
// slash or an underscore, the thousands of 10,000, and numbers ReadWhole does not read. Nothing here throws, whatever the bytes are.
inline std::string ReadNumbers(const std::string& text) {
  static const char* const kOrdinal[] = {"第", "月", "周", "星期", "礼拜", "初"};
  const auto digit = [](char c) { return c >= '0' && c <= '9'; };
  const auto letter = [](char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'); };
  const auto ends = [](const std::string& s, const char* tail) {
    const std::string t(tail);
    return s.size() >= t.size() && s.compare(s.size() - t.size(), t.size(), t) == 0;
  };
  std::string out;
  for (size_t i = 0; i < text.size();) {
    if (!digit(text[i])) { out += text[i++]; continue; }
    size_t end = i;
    while (end < text.size() && digit(text[end])) ++end;
    const std::string run = text.substr(i, end - i);
    // 二点五, but 两 on its own; an ordinal is 二 (第二, 周二, 十二月二日).
    const bool ordinal = std::any_of(std::begin(kOrdinal), std::end(kOrdinal), [&](const char* word) { return ends(out, word); }) ||
                         (end + 1 < text.size() && text[end] == '.' && digit(text[end + 1]));
    const char before = i ? text[i - 1] : ' ';
    const bool goes_on = i > 1 && digit(text[i - 2]);  // 4.5, 8:30: the part behind the mark
    std::string read;
    if (letter(before) || (end < text.size() && letter(text[end]))) {
    } else if (before == '.') {
      if (goes_on && run.size() <= 2 && out.back() == '.') read = "点" + ReadDigits(run);
    } else if (before == ':') {
      if (goes_on && run.size() == 2 && out.back() == ':') read = "点" + (run == "00" ? std::string() : (run[0] == '0' ? "零" : "") + ReadWhole(run, "二"));
    } else if (before != '/' && before != '_' && !(before == ',' && goes_on && run.size() == 3)) {
      read = ReadWhole(run, ordinal ? "二" : "两");
    }
    if (!read.empty() && (before == '.' || before == ':')) out.pop_back();  // the mark is read
    out += read.empty() ? run : read;
    i = end;
    // 3 公里, with a space, as well.
    if (!read.empty() && text.find_first_not_of(' ', i) == std::string::npos) return out + kNumberEnd;
  }
  return out;
}

}  // namespace cyime

#endif  // CYIME_NUMBER_BEFORE_H_
