// Standalone host test:
// g++ -std=c++17 -Wall -Wextra -Werror -I.. double_pinyin_aux_test.cc ../double_pinyin_aux.cc && ./a.out
#include "../double_pinyin_aux.h"

#include <cmath>
#include <cstdio>
#include <map>
#include <set>
#include <string>
#include <vector>

using cyime::double_pinyin_aux::AuxPlan;
using cyime::double_pinyin_aux::Callbacks;
using cyime::double_pinyin_aux::PlanDirectAux;
using cyime::double_pinyin_aux::Result;
using cyime::double_pinyin_aux::ShouldKeepPlainFirst;

namespace {

int failures = 0;

void Check(bool ok, const char* msg) {
  if (!ok) {
    std::printf("FAIL: %s\n", msg);
    ++failures;
  }
}

bool HasPlan(const Result& r, const std::string& trimmed,
             const std::vector<std::pair<size_t, std::string>>& rules,
             bool phrase_tail = false) {
  for (const auto& p : r.plans) {
    if (p.trimmed != trimmed || p.is_phrase_tail_aux != phrase_tail || p.rules.size() != rules.size()) continue;
    bool same = true;
    for (size_t i = 0; i < rules.size(); ++i) {
      if (p.rules[i].trimmed_offset != rules[i].first || p.rules[i].raw_aux != rules[i].second) {
        same = false;
        break;
      }
    }
    if (same) return true;
  }
  return false;
}

}  // namespace

int main() {
  // 模拟小鹤双拼真实音节与字形（小 xn/ld、鹤 he/dn、对 dv/yc、时 uj/oc、间 ji/mr、他 ta、的 de、异 yi/sc、你们喝 ni/mf/he）。
  // 注意：ld(=liang)、yc(=yao)、sc(=sao) 都是合法小鹤双拼音节；dn、om、mr 不是合法双拼音节。
  const std::set<std::string> valid_syls = {
      "xn", "ld", "he", "dv", "yc", "uj", "ji", "ta", "de", "yi", "sc",
      "ni", "mf", "lh", "ed", "zd", "ar", "tc", "ly", "xx", "wf",
  };
  const std::map<std::string, std::set<std::string>> fits = {
      {"xn", {"l", "ld"}},
      {"he", {"d", "dn"}},
      {"dv", {"y", "yc"}},
      {"uj", {"o", "oc"}},
      {"ji", {"m", "mr"}},
      {"yi", {"s", "sc"}},
      {"zd", {"a", "ar"}},
      {"ni", {"r", "re", "h"}},
      {"mf", {"r", "e"}},
      {"ld", {"d", "h"}},
  };

  auto run = [&](const std::string& input, const std::set<size_t>& explicit_ends = {}) {
    Callbacks cb;
    cb.valid_syllable = [&](size_t pos) {
      return pos + 2 <= input.size() && valid_syls.count(input.substr(pos, 2)) != 0;
    };
    cb.code_at = [&](size_t pos, size_t len) { return input.substr(pos, len); };
    cb.aux_fits = [&](size_t syl_pos, const std::string& code) {
      if (syl_pos + 2 > input.size()) return false;
      auto it = fits.find(input.substr(syl_pos, 2));
      return it != fits.end() && it->second.count(code) != 0;
    };
    cb.explicit_end = [&](size_t raw_end) { return explicit_ends.count(raw_end) != 0; };
    return PlanDirectAux(input, cb);
  };

  // 1. 1.16.12 致命退化修复：xnldhedn（小鹤，4+4，dn 不是合法音节导致 pure=false 且 min_aux=1 曾剪掉 2 辅）。
  {
    const Result r = run("xnldhedn");
    Check(!r.pure_reaches_n, "xnldhedn pure_reaches_n should be false");
    Check(r.has_all_four_key_plan, "xnldhedn must detect all4 plan even when pure_reaches_n is false");
    Check(HasPlan(r, "xnhe", {{2, "ld"}, {4, "dn"}}), "xnldhedn must include 4+4 plan xn(ld)+he(dn)");
  }

  // 2. 1.16.12 退化修复：xnldhed（小鹤，4+3，min_aux=1 曾剪掉 4+3）。
  {
    const Result r = run("xnldhed");
    Check(!r.pure_reaches_n, "xnldhed pure_reaches_n should be false");
    Check(HasPlan(r, "xnhe", {{2, "ld"}, {4, "d"}}), "xnldhed must include 4+3 plan xn(ld)+he(d)");
  }

  // 3. 1.16.12 退化修复：xnldhe（首字 2 码辅 + 次字无辅，pure_reaches_n=true 曾跳过 DP 导致完全消失）。
  {
    const Result r = run("xnldhe");
    Check(r.pure_reaches_n, "xnldhe pure_reaches_n should be true");
    Check(HasPlan(r, "xnhe", {{2, "ld"}}), "xnldhe must include 4+2 plan xn(ld)+he");
  }

  // 4. 1.16.12 退化修复：xnlhed（3+3，每字 1 码辅，即使 lh/ed 恰好合法音节导致 pure=true 也必须切出来）。
  {
    const Result r = run("xnlhed");
    Check(r.pure_reaches_n, "xnlhed pure_reaches_n should be true in this test");
    Check(HasPlan(r, "xnhe", {{2, "l"}, {4, "d"}}), "xnlhed must include 3+3 plan xn(l)+he(d)");
  }

  // 5. 1.16.12 退化修复：xnlddvyche（4+4+2 = 10 键，n%4!=0 且 pure=true 曾完全消失）。
  {
    const Result r = run("xnlddvyche");
    Check(r.pure_reaches_n, "xnlddvyche pure_reaches_n should be true");
    Check(HasPlan(r, "xndvhe", {{2, "ld"}, {4, "yc"}}), "xnlddvyche must include 4+4+2 plan");
  }

  // 6. 全 4 码且 pure_reaches_n=true：xnlddvyc（小对）。
  {
    const Result r = run("xnlddvyc");
    Check(r.pure_reaches_n && r.has_all_four_key_plan, "xnlddvyc all4");
    Check(HasPlan(r, "xndv", {{2, "ld"}, {4, "yc"}}), "xnlddvyc must include 4+4 plan");
  }

  // 7. 新增词尾词辅（2+2+首形+尾形）：ujjiom -> 时间（pure=false），xnheld -> 小鹤（pure=true）。
  {
    const Result r1 = run("ujjiom");
    Check(!r1.pure_reaches_n, "ujjiom pure_reaches_n should be false");
    Check(HasPlan(r1, "ujji", {{2, "o"}, {4, "m"}}, /*phrase_tail=*/true),
          "ujjiom must include phrase-tail aux uj(o)+ji(m)");

    const Result r2 = run("xnheld");
    Check(r2.pure_reaches_n, "xnheld pure_reaches_n should be true");
    Check(HasPlan(r2, "xnhe", {{2, "l"}, {4, "d"}}, /*phrase_tail=*/true),
          "xnheld must include phrase-tail aux xn(l)+he(d)");
  }

  // 8. 保留原有 tadeyisc 句尾 2 码辅助与纯双拼首候选不误抢。
  {
    const Result r = run("tadeyisc");
    Check(r.pure_reaches_n, "tadeyisc pure_reaches_n should be true");
    Check(HasPlan(r, "tadeyi", {{6, "sc"}}), "tadeyisc must keep trailing 2-key aux");
  }

  // 9. 排名守卫：绝不误抢普通双拼（nimfhe / tadeyisc），同时让多字全 2 码辅助压过未学拼句。
  {
    const double margin = std::log(0.25);
    // n==4: hedn (鹤 over stitched 喝掉) -> 不保 plain
    Check(!ShouldKeepPlainFirst(4, true, false, true, false, -5.0, -5.0, margin),
          "n=4 stitched plain yields to 4-key aux");
    // n==4: mkxk (明星 common dict word over 名) -> 保 plain
    Check(ShouldKeepPlainFirst(4, true, false, false, false, -3.0, -3.5, margin),
          "n=4 common dict phrase stays #1");
    // n==6: nimfhe (你们喝, 词辅 1+1 或单辅) -> 即使 plain 是拼句也保 #1，防误抢
    Check(ShouldKeepPlainFirst(6, true, false, true, false, -8.0, -4.0, margin),
          "n>4 single/1-key aux never hijacks pure plain #1");
    // n==8/10: xnlddvyc / xnlddvyche (2+ 个完整 2 码辅助) -> 压过未学习拼句，但保留非拼句成语/已学词
    Check(!ShouldKeepPlainFirst(8, true, true, true, false, -8.0, -4.0, margin),
          "n>4 multi full-2-key aux beats unlearned stitched sentence");
    Check(ShouldKeepPlainFirst(8, true, true, false, false, -5.0, -4.0, margin),
          "n>4 real 4-char dictionary idiom stays #1");
    Check(ShouldKeepPlainFirst(8, true, true, true, true, -5.0, -4.0, margin),
          "n>4 user-learned sentence stays #1");
  }

  // 10. 显式分号/大写辅助锁定位置不被直接辅助重叠。
  {
    const Result r = run("xnldhedn", {2});
    Check(!r.has_all_four_key_plan, "explicit lock at offset 2 must block auto aux on first char");
  }

  if (failures == 0) std::printf("OK double_pinyin_aux\n");
  return failures == 0 ? 0 : 1;
}
