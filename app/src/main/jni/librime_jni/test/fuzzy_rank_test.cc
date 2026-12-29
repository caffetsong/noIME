// fuzzy_rank.h：开着模糊音时，按近音读出的词什么时候能排在照打读得通的前面。权重是 ln(词库次数 / 1e8)，和引擎里一样。
#include "fuzzy_rank.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>

namespace {
double Ln(double count) { return std::log(count) - 18.420680743952367; }
double Fuzzy(double count) { return Ln(count) + std::log(0.5); }  // fuzz/ 每个音节 ln 0.5
void Check(bool ok, const char* what) {
  if (ok) return;
  std::fprintf(stderr, "FAIL %s\n", what);
  std::exit(1);
}
}  // namespace

int main() {
  using cyime::FuzzyWordLeads;
  using cyime::FuzzyWordLeadsPiece;
  // 没人用的词让开：zidao 知道 / 自导，mintian 明天 / 民田。
  Check(FuzzyWordLeads(2, Fuzzy(1380000), false, Ln(77), false), "知道 / 自导");
  Check(FuzzyWordLeads(2, Fuzzy(2000000), false, Ln(57), false), "明天 / 民田");
  // 两个都常用的，打准的排第一（作者 11-02：uuzi 首选是素质不是数字）；教过也不翻。
  Check(!FuzzyWordLeads(2, Fuzzy(644574), false, Ln(330346), false), "素质 / 数字");
  Check(!FuzzyWordLeads(2, Fuzzy(644574), true, Ln(330346), false), "素质教过 / 数字");
  // 单字不动（作者 11-05：ne 首选是呢不是了）。
  Check(!FuzzyWordLeads(1, Fuzzy(18000000), true, Ln(10), false), "了 / 呢");
  // 差二十倍以上：教过才领先；打准的那个也用过，就还是它。
  Check(!FuzzyWordLeads(2, Fuzzy(1000000), false, Ln(10000), false), "没教过");
  Check(FuzzyWordLeads(2, Fuzzy(1000000), true, Ln(10000), false), "教过");
  Check(!FuzzyWordLeads(2, Fuzzy(1000000), true, Ln(10000), true), "两个都用过");
  // 拼凑的字让开；三个字以上、了和呢不走这条。
  const double made = Ln(20000) + Ln(3000000) - 13.8;  // 粗 + 去
  Check(FuzzyWordLeadsPiece(2, "出去", Fuzzy(1206736), made), "出去 / 粗去");
  Check(!FuzzyWordLeadsPiece(2, "除却", Fuzzy(300), made), "少见的词不顶");
  Check(!FuzzyWordLeadsPiece(4, "提供注册", Fuzzy(1206736), made), "四个字");
  Check(!FuzzyWordLeadsPiece(3, "不少了", Fuzzy(1206736), made), "了");
  Check(cyime::FuzzyWordCost("我是", false) < cyime::FuzzyWordCost("好了", true), "了、呢扣得多");
  Check(cyime::FuzzyWordCost("我是", true) <= 3.0, "学过的停一下不掉下去");
  std::puts("fuzzy rank ok");
}
