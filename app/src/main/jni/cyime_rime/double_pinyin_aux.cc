#include "double_pinyin_aux.h"

#include <algorithm>
#include <cstdint>
#include <set>

namespace cyime {
namespace double_pinyin_aux {
namespace {

std::string PlanSignature(const AuxPlan& plan) {
  std::string sig;
  sig.reserve(plan.trimmed.size() + plan.rules.size() * 8 + 16);
  sig.append(plan.trimmed);
  sig.push_back('|');
  sig.append(std::to_string(plan.raw_end));
  sig.push_back(plan.is_phrase_tail_aux ? 'P' : 'C');
  for (const auto& r : plan.rules) {
    sig.push_back('|');
    sig.append(std::to_string(r.trimmed_offset));
    sig.push_back(':');
    sig.append(r.lookup_code);
  }
  return sig;
}

}  // namespace

Result PlanDirectAux(const std::string& input, const Callbacks& cb) {
  Result out;
  const size_t n = input.size();
  if (n < 3) return out;

  const bool has_sep = input.find('\'') != std::string::npos;
  bool pure = !has_sep && (n % 2 == 0);
  if (pure) {
    for (size_t pos = 0; pos < n; pos += 2) {
      if (!cb.valid_syllable(pos)) {
        pure = false;
        break;
      }
    }
  }
  out.pure_reaches_n = pure;

  std::set<std::string> seen;
  auto add_plan = [&](AuxPlan plan) {
    if (out.plans.size() >= kMaxPlans) return false;
    const std::string sig = PlanSignature(plan);
    if (!seen.insert(sig).second) return false;
    out.plans.push_back(std::move(plan));
    return true;
  };

  // 1. 全 4 码逐字音形（n >= 8 && n % 4 == 0）：无论 pure_reaches_n 真假都优先尝试。
  //    修复旧版当某字形码不是合法音节（如 xnldhedn 的 dn）时跳过 all4 且被 min_aux=1 剪枝的问题。
  if (!has_sep && n >= 8 && (n % 4 == 0) && n <= 4 * static_cast<size_t>(kMaxAuxPerSentence)) {
    AuxPlan all4;
    all4.raw_end = n;
    all4.is_all_four_key = true;
    all4.raw_to_trimmed.assign(n + 1, std::string::npos);
    all4.raw_to_trimmed[0] = 0;
    bool all_ok = true;
    for (size_t pos = 0; pos < n; pos += 4) {
      if (!cb.valid_syllable(pos) || cb.explicit_end(pos + 2) || cb.explicit_end(pos + 3) ||
          cb.explicit_end(pos + 4)) {
        all_ok = false;
        break;
      }
      const std::string lookup = cb.code_at(pos + 2, 2);
      if (!cb.aux_fits(pos, lookup)) {
        all_ok = false;
        break;
      }
      all4.trimmed.append(input, pos, 2);
      all4.raw_to_trimmed[pos + 2] = all4.trimmed.size();
      all4.raw_to_trimmed[pos + 4] = all4.trimmed.size();
      all4.rules.push_back({all4.trimmed.size(), input.substr(pos + 2, 2), lookup});
    }
    if (all_ok && !all4.rules.empty()) {
      out.has_all_four_key_plan = true;
      add_plan(std::move(all4));
    }
  }

  // 2. 词尾词辅（2k + 2，k >= 2）：前面全部是完整 2 码双拼音节，末尾两键分别作为首字首形 + 末字首形。
  //    例：ujjiom -> 时间（o 筛时、m 筛间），xnheld -> 小鹤（l 筛小、d 筛鹤）。
  if (!has_sep && n >= 6 && (n % 2 == 0) &&
      !cb.explicit_end(2) && !cb.explicit_end(n - 2) && !cb.explicit_end(n - 1) && !cb.explicit_end(n)) {
    bool prefix_all_syl = true;
    for (size_t pos = 0; pos + 2 <= n - 2; pos += 2) {
      if (!cb.valid_syllable(pos)) {
        prefix_all_syl = false;
        break;
      }
    }
    if (prefix_all_syl) {
      const std::string c1 = cb.code_at(n - 2, 1);
      const std::string c2 = cb.code_at(n - 1, 1);
      if (cb.aux_fits(0, c1) && cb.aux_fits(n - 4, c2)) {
        AuxPlan tail;
        tail.trimmed = input.substr(0, n - 2);
        tail.raw_end = n;
        tail.is_phrase_tail_aux = true;
        tail.raw_to_trimmed.assign(n + 1, std::string::npos);
        for (size_t p = 0; p <= n - 2; ++p) tail.raw_to_trimmed[p] = p;
        tail.raw_to_trimmed[n - 1] = n - 2;
        tail.raw_to_trimmed[n] = n - 2;
        tail.rules.push_back({2, input.substr(n - 2, 1), c1});
        tail.rules.push_back({n - 2, input.substr(n - 1, 1), c2});
        add_plan(std::move(tail));
      }
    }
  }

  // 3. 通用位掩码分层 DP（同时覆盖 pure_reaches_n == true 与 false）：
  //    支持任意多字混合辅助（4+2、2+4、3+3、4+3、3+4、4+4+2、句中辅助等），不再在 pure_reaches_n 时跳过，
  //    也不再被 min_aux 剪掉多字辅助方案（如 xnldhed 的 4+3 不再被 2+2+3 挤掉）。
  auto build_plans = [&](size_t target_len) {
    constexpr uint32_t kAuxMask = (1u << (kMaxAuxPerSentence + 1)) - 1u;
    std::vector<uint32_t> reach(target_len + 1, 0u);
    reach[target_len] = 1u;
    for (size_t pos = target_len; pos-- > 0;) {
      if (input[pos] == '\'') {
        if (pos > 0 && pos + 1 < target_len && input[pos - 1] != '\'') reach[pos] = reach[pos + 1];
        continue;
      }
      if (!cb.valid_syllable(pos)) continue;
      if (pos + 2 <= target_len && reach[pos + 2] != 0u) reach[pos] |= reach[pos + 2];
      const bool locked = cb.explicit_end(pos + 2);
      if (!locked && pos + 3 <= target_len && input[pos + 2] != '\'' && !cb.explicit_end(pos + 3) &&
          reach[pos + 3] != 0u) {
        const std::string c1 = cb.code_at(pos + 2, 1);
        if (cb.aux_fits(pos, c1)) reach[pos] |= (reach[pos + 3] << 1) & kAuxMask;
      }
      if (!locked && pos + 4 <= target_len && input[pos + 2] != '\'' && input[pos + 3] != '\'' &&
          !cb.explicit_end(pos + 3) && !cb.explicit_end(pos + 4) && reach[pos + 4] != 0u) {
        const std::string c2 = cb.code_at(pos + 2, 2);
        if (cb.aux_fits(pos, c2)) reach[pos] |= (reach[pos + 4] << 1) & kAuxMask;
      }
    }
    const uint32_t avail = reach[0] & ~1u;
    if (avail == 0u) return;

    int min_k = 1;
    while (min_k <= kMaxAuxPerSentence && ((avail >> min_k) & 1u) == 0u) ++min_k;
    if (min_k > kMaxAuxPerSentence) return;
    const int max_k = std::min(kMaxAuxPerSentence, min_k + 2);

    AuxPlan cur;
    cur.raw_end = target_len;
    cur.raw_to_trimmed.assign(n + 1, std::string::npos);
    cur.raw_to_trimmed[0] = 0;

    for (int k = min_k; k <= max_k && out.plans.size() < kMaxPlans; ++k) {
      if (((avail >> k) & 1u) == 0u) continue;
      const size_t layer_cap = (k == min_k) ? 4 : (k == min_k + 1 ? 4 : 2);
      size_t layer_added = 0;
      std::function<void(size_t, int)> dfs = [&](size_t pos, int rem) {
        if (layer_added >= layer_cap || out.plans.size() >= kMaxPlans) return;
        if (pos == target_len) {
          if (rem == 0 && !cur.trimmed.empty() && !cur.rules.empty()) {
            if (add_plan(cur)) ++layer_added;
          }
          return;
        }
        if (input[pos] == '\'') {
          if (pos > 0 && pos + 1 < target_len && (((reach[pos + 1] >> rem) & 1u) != 0u)) {
            const size_t prev = cur.raw_to_trimmed[pos + 1];
            cur.raw_to_trimmed[pos + 1] = cur.trimmed.size();
            dfs(pos + 1, rem);
            cur.raw_to_trimmed[pos + 1] = prev;
          }
          return;
        }
        if (!cb.valid_syllable(pos)) return;
        // 先走纯 2 码音节（让单辅助优先落在末尾，保持 tadeyisc 等原有顺序），再优先 2 码辅助，最后 1 码辅助。
        if (pos + 2 <= target_len && (((reach[pos + 2] >> rem) & 1u) != 0u)) {
          const size_t prev2 = cur.raw_to_trimmed[pos + 2];
          cur.trimmed.append(input, pos, 2);
          cur.raw_to_trimmed[pos + 2] = cur.trimmed.size();
          dfs(pos + 2, rem);
          cur.trimmed.resize(cur.trimmed.size() - 2);
          cur.raw_to_trimmed[pos + 2] = prev2;
        }
        const bool locked = cb.explicit_end(pos + 2);
        if (!locked && rem > 0 && pos + 4 <= target_len && input[pos + 2] != '\'' && input[pos + 3] != '\'' &&
            !cb.explicit_end(pos + 3) && !cb.explicit_end(pos + 4) && (((reach[pos + 4] >> (rem - 1)) & 1u) != 0u)) {
          const std::string c2 = cb.code_at(pos + 2, 2);
          if (cb.aux_fits(pos, c2)) {
            const size_t prev2 = cur.raw_to_trimmed[pos + 2];
            const size_t prev4 = cur.raw_to_trimmed[pos + 4];
            cur.trimmed.append(input, pos, 2);
            cur.raw_to_trimmed[pos + 2] = cur.trimmed.size();
            cur.raw_to_trimmed[pos + 4] = cur.trimmed.size();
            cur.rules.push_back({cur.trimmed.size(), input.substr(pos + 2, 2), c2});
            dfs(pos + 4, rem - 1);
            cur.rules.pop_back();
            cur.trimmed.resize(cur.trimmed.size() - 2);
            cur.raw_to_trimmed[pos + 2] = prev2;
            cur.raw_to_trimmed[pos + 4] = prev4;
          }
        }
        if (!locked && rem > 0 && pos + 3 <= target_len && input[pos + 2] != '\'' &&
            !cb.explicit_end(pos + 3) && (((reach[pos + 3] >> (rem - 1)) & 1u) != 0u)) {
          const std::string c1 = cb.code_at(pos + 2, 1);
          if (cb.aux_fits(pos, c1)) {
            const size_t prev2 = cur.raw_to_trimmed[pos + 2];
            const size_t prev3 = cur.raw_to_trimmed[pos + 3];
            cur.trimmed.append(input, pos, 2);
            cur.raw_to_trimmed[pos + 2] = cur.trimmed.size();
            cur.raw_to_trimmed[pos + 3] = cur.trimmed.size();
            cur.rules.push_back({cur.trimmed.size(), input.substr(pos + 2, 1), c1});
            dfs(pos + 3, rem - 1);
            cur.rules.pop_back();
            cur.trimmed.resize(cur.trimmed.size() - 2);
            cur.raw_to_trimmed[pos + 2] = prev2;
            cur.raw_to_trimmed[pos + 3] = prev3;
          }
        }
      };
      dfs(0, k);
    }
  };

  build_plans(n);
  if (out.plans.empty() && !pure && n >= 4 && input[n - 1] != '\'') {
    // 句中 1 码辅助后刚打下一个字的声母（如 dep+h）：保持前缀稳定，不回退闪烁。
    build_plans(n - 1);
  }
  return out;
}

bool ShouldKeepPlainFirst(size_t input_len,
                          bool pure_reaches_n,
                          bool top_plan_all_two_key_multi,
                          bool is_stitched_sentence,
                          bool learned,
                          double raw_dict_weight,
                          double best_aux_entry_weight,
                          double word_over_aux_char_margin) {
  if (!pure_reaches_n) return false;
  if (input_len <= 4) {
    return !is_stitched_sentence &&
           (learned || raw_dict_weight >= best_aux_entry_weight + word_over_aux_char_margin);
  }
  return !top_plan_all_two_key_multi || !is_stitched_sentence || learned;
}

}  // namespace double_pinyin_aux
}  // namespace cyime
