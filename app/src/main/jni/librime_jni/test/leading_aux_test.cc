// 辅助码「逐字筛选」的条件（leading_aux.h）。No librime: g++ -std=c++17 -I.. leading_aux_test.cc && ./a.out
#include "../leading_aux.h"
#include <cstdio>

using cyime::leading_aux::FirstCodePoint;
using cyime::leading_aux::Rule;

static int failures = 0;
static void Check(bool ok, const char* what) {
  if (!ok) { ++failures; std::printf("FAIL %s\n", what); }
}

int main() {
  Check(FirstCodePoint("a", 1) == 'a', "ascii");
  Check(FirstCodePoint("你好", 6) == 0x4F60, "three bytes");
  Check(FirstCodePoint("𠮷", 4) == 0x20BB7, "four bytes");
  Check(FirstCodePoint("", 0) == 0 && FirstCodePoint("\xE4\xBD", 2) == 0 && FirstCodePoint("\x80", 1) == 0, "malformed");

  Rule rule;
  rule.Read("");
  Check(!rule.Holds("nihao"), "nothing without a rule");
  rule.Read("=\tnihao\n^\t你𠮷\n5\t好");
  Check(rule.Holds("nihao"), "holds for the input it was written for");
  Check(!rule.Holds("nihaoa") && !rule.Holds("niha") && !rule.Holds(""), "not for another input");
  Check(rule.Allows("你好") && rule.Allows("𠮷"), "listed first characters");
  Check(!rule.Allows("好你") && !rule.Allows("尼") && !rule.Allows(""), "others, and only the first character counts");
  rule.Read("=\tnihao\n5\t好");
  Check(!rule.Holds("nihao"), "a rule on a position is not this rule");
  rule.Read("^\t你");
  Check(!rule.Holds("nihao"), "no input line, no rule");
  rule.Read("=\tnihao\n^\t");
  Check(!rule.Holds("nihao"), "no characters listed, no rule");
  std::printf(failures ? "%d failed\n" : "ok\n", failures);
  return failures ? 1 : 0;
}
