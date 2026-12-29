// mixed_word_rank.h：「装B、J盘」这类字母加汉字的词和只打了末音节声母的中文词（装备、姐姐）比，谁在前。
// 权重是词库里的数（雾凇、cyime_mixed_word_counts.tsv）；声母读出来的中文词带简拼的一半折扣，和引擎里一样。
#include "../mixed_word_rank.h"
#include <cstdio>
#include <cstdlib>

namespace {
double Ln(double count) { return std::log(count) - 18.420680743952367; }           // 词库的次数 → 引擎的权重
double Guess(double count) { return Ln(count) + std::log(0.5); }
double Worth(double count, double choices = 0, double sum = 0) { return cyime::MixedWordWorth(Ln(count), choices, sum, 10); }
void Check(bool ok, const char* what) {
  if (ok) return;
  std::fprintf(stderr, "FAIL %s\n", what);
  std::exit(1);
}
}  // namespace

int main() {
  // 大家都认得的混合词打全了就在前面。
  Check(Worth(73447) > Guess(38883), "B站 / 霸占");
  Check(Worth(203009) > Guess(29494), "T恤 / 头绪");
  Check(Worth(39672) > Guess(16698), "C罗 / 村落");
  Check(Worth(5000) > Guess(63675), "Q币 / 铅笔");
  Check(Worth(26396) > Guess(288582), "B超 / 彼此");
  Check(Worth(101168) > Guess(313281), "大V / 大众");
  Check(Worth(6180) > Guess(109007), "C盘 / 裁判");
  // 几乎没人用的不压常用词。
  Check(Worth(887) < Guess(311984), "装B / 装备");
  Check(Worth(1) < Guess(1137976), "J盘 / 姐姐");
  // 选过的混合词：选一次不翻过来，一直选会到前面；没有学习分量（code_prior 0）时不变。
  const double sum = std::exp(Guess(311984)) + std::exp(Guess(40000));
  Check(Worth(887, 1, sum) < Guess(311984), "装B 选一次");
  Check(Worth(887, 12, sum) > Guess(311984), "装B 选十几次");
  Check(cyime::MixedWordWorth(Ln(887), 12, sum, 0) == Worth(887), "没有学习设置");
  std::puts("mixed word rank ok");
}
