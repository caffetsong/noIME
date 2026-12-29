// Numbers before the composition as they are said (librime-t9/src/number_before.h). The text is another app's: any bytes.
#include "number_before.h"
#include "sentence_context.h"

#include <cmath>
#include <cstdio>
#include <random>
#include <string>

namespace {
int failures = 0;
void Expect(const std::string& text, const std::string& want) {
  const std::string got = cyime::ReadNumbers(text);
  if (got == want) return;
  ++failures;
  std::printf("FAILED [%s]: got [%s], want [%s]\n", text.c_str(), got.c_str(), want.c_str());
}
void Check(bool good, const char* what) {
  if (good) return;
  ++failures;
  std::printf("FAILED %s\n", what);
}
}  // namespace

int main() {
  using namespace cyime;
  const std::string end(1, kNumberEnd);
  // Ends in a number: read, and marked.
  Expect("\x1e明天下午3", "\x1e明天下午三" + end);
  Expect("2", "两" + end);
  Expect("第2", "第二" + end);
  Expect("走了3 ", "走了三" + end);
  Expect("周2", "周二" + end);
  Expect("星期2下午3", "星期二下午三" + end);
  Expect("2.5", "二点五" + end);
  Expect("8:05", "八点零五" + end);
  Expect("100500", "十万零五百" + end);
  Expect("10,000", "十,000");
  Expect("2,3", "两,三" + end);
  Expect("12月2", "十二月二" + end);
  Expect("10", "十" + end);
  Expect("今年25", "今年二十五" + end);
  Expect("100", "一百" + end);
  Expect("105", "一百零五" + end);
  Expect("110", "一百一十" + end);
  Expect("250", "两百五十" + end);
  Expect("1000", "一千" + end);
  Expect("1005", "一千零五" + end);
  Expect("2000", "两千" + end);
  Expect("1998", "一九九八" + end);
  Expect("2026", "二零二六" + end);
  Expect("10000", "一万" + end);
  Expect("12500", "一万两千五百" + end);
  Expect("5000000", "五百万" + end);
  Expect("07", "七" + end);
  Expect("0", "零" + end);
  Expect("评分4.5", "评分四点五" + end);
  Expect("0.05", "零点零五" + end);
  Expect("8:30", "八点三十" + end);
  Expect("8:00", "八点" + end);
  Expect("50-100", "五十-一百" + end);
  // In the middle: read, no mark.
  Expect("3点", "三点");
  Expect("买2个,", "买两个,");
  Expect("明天3点见\x1d", "明天三点见\x1d");
  // Nobody says these as amounts, or they belong to a name: left alone.
  for (const char* same : {"", "\x1e", "你好", "13800138000", "123456", "K60", "iPhone15", "5G", "3D", "a_1", ".5", ":30"}) Expect(same, same);
  Expect("24/7", "二十四/7");
  Expect("1.234", "一.234");
  Expect("3:5", "三:5");
  Expect(std::string(300, '0'), "零" + end);
  // Bytes that are no text pass through.
  Expect("\xED\xB8\x80", "\xED\xB8\x80");
  Expect("\xE4\xBD" "3", "\xE4\xBD" "三" + end);
  std::mt19937 random(20261224);
  const std::string some = "0123456789.:/_-aZ\x1e\x1d\x1c \xE4\xBD\xA0\xE6\x9C\x88\xE7\xAC\xAC";
  for (int n = 0; n < 200000; ++n) {
    std::string bytes;
    for (int k = random() % 14; k > 0; --k) bytes += random() % 9 ? some[random() % some.size()] : static_cast<char>(random() % 255 + 1);
    const std::string read = ReadNumbers(bytes);
    HanBefore(read, 16);
    if (EndsInNumber(read) && bytes.back() != kNumberEnd && !(bytes.back() >= '0' && bytes.back() <= '9') && bytes.back() != ' ') { Check(false, "a mark behind no number"); break; }
  }
  // What follows a number goes on from the numeral and is no sentence start; the mark itself is not read.
  Check(HanBefore(ReadNumbers("\x1e我住8"), 16) == "我住八", "the sentence model's text");
  Check(!GoesOnAfterHan(ReadNumbers("\x1e我住8")), "the word model's sentence start");
  // Half of each chance; one of them may be none at all.
  Check(std::fabs(AfterNumber(std::log(0.2), std::log(0.4)) - std::log(0.3)) < 1e-12, "half and half");
  Check(std::fabs(AfterNumber(-1.0, -INFINITY) - (-1.0 - std::log(2.0))) < 1e-12, "one is none");
  if (!failures) std::puts("number_before_test passed");
  return failures ? 1 : 0;
}
