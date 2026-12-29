#include "full_pinyin_aux.h"

#include <algorithm>
#include <cstdint>
#include <set>

namespace cyime {
namespace full_pinyin_aux {
namespace {

bool IsLetter(char c) { return c >= 'a' && c <= 'z'; }

// 单字母鼻音叹词 m/n（呒/嗯）在连续全拼中不作为无分隔独立音节，避免 om/em/am/mn/nm 等常见两码形码被误切为 o+m、n+m。
bool IsFullSyllable(const std::string& input, size_t pos, size_t len, const SpellingCheck& spelling) {
  if (len == 1 && (input[pos] == 'm' || input[pos] == 'n')) return false;
  return spelling(pos, len);
}

// reach[i]：[0, i) 能切成完整音节。
std::vector<char> Reach(const std::string& input, size_t end, const SpellingCheck& spelling) {
  std::vector<char> reach(end + 1, 0);
  reach[0] = 1;
  for (size_t i = 0; i < end; ++i) {
    if (!reach[i]) continue;
    if (input[i] == '\'') {
      reach[i + 1] = 1;
      continue;
    }
    for (size_t len = 1; len <= kMaxSyllableLength && i + len <= end; ++len) {
      if (!IsLetter(input[i + len - 1])) break;
      if (IsFullSyllable(input, i, len, spelling)) reach[i + len] = 1;
    }
  }
  return reach;
}

// suffix_reach[i]：[i, end) 能切成完整音节。
std::vector<char> SuffixReach(const std::string& input, size_t end, const SpellingCheck& spelling) {
  std::vector<char> reach(end + 1, 0);
  reach[end] = 1;
  for (size_t i = end; i-- > 0;) {
    if (input[i] == '\'') {
      if (i > 0 && i + 1 < end && input[i - 1] != '\'') reach[i] = reach[i + 1];
      continue;
    }
    for (size_t len = 1; len <= kMaxSyllableLength && i + len <= end; ++len) {
      if (!IsLetter(input[i + len - 1])) break;
      if (reach[i + len] && IsFullSyllable(input, i, len, spelling)) {
        reach[i] = 1;
        break;
      }
    }
  }
  return reach;
}

std::string PlanSignature(const ShapePlan& plan) {
  std::string sig;
  sig.reserve(plan.trimmed.size() + plan.rules.size() * 8 + 8);
  sig.append(plan.trimmed);
  sig.push_back(plan.is_phrase_tail_aux ? 'P' : 'C');
  for (const auto& r : plan.rules) {
    sig.push_back('|');
    sig.append(std::to_string(r.trimmed_offset));
    sig.push_back(':');
    sig.append(r.code);
  }
  return sig;
}

}  // namespace

bool SplitsIntoSyllables(const std::string& input, size_t end, const SpellingCheck& spelling) {
  if (end == 0 || end > input.size()) return false;
  return Reach(input, end, spelling)[end] != 0;
}

bool FindTrailingShape(const std::string& input, const SpellingCheck& spelling,
                       const PrefixCheck& starts_syllable, TrailingShape* out) {
  const size_t n = input.size();
  if (n < kShapeLength + 1) return false;
  for (char c : input) {
    if (!IsLetter(c) && c != '\'') return false;
  }
  const size_t pinyin = n - kShapeLength;
  if (!IsLetter(input[n - 1]) || !IsLetter(input[n - 2]) || input[pinyin - 1] == '\'') return false;
  // 整串就是完整拼音：用户打的是拼音，不抢。
  if (SplitsIntoSyllables(input, n, spelling)) return false;
  const std::string code = input.substr(pinyin, kShapeLength);
  // 末尾两码能开头一个音节：可能正在打下一个字（xiaozh → 小张），不当形码。
  if (starts_syllable(code)) return false;
  const auto reach = Reach(input, pinyin, spelling);
  if (!reach[pinyin]) return false;
  TrailingShape found;
  found.pinyin_length = pinyin;
  found.code = code;
  for (size_t len = 1; len <= kMaxSyllableLength && len <= pinyin; ++len) {
    const size_t start = pinyin - len;
    if (reach[start] && IsFullSyllable(input, start, len, spelling)) found.last_syllables.emplace_back(start, len);
  }
  if (found.last_syllables.empty()) return false;
  if (out) *out = std::move(found);
  return true;
}

std::vector<ShapePlan> FindShapePlans(const std::string& input,
                                      const SpellingCheck& spelling,
                                      const PrefixCheck& starts_syllable,
                                      const AuxFitCheck& aux_fits,
                                      const ExplicitEndCheck& explicit_end) {
  std::vector<ShapePlan> plans;
  const size_t n = input.size();
  if (n < kShapeLength + 1) return plans;
  for (char c : input) {
    if (!IsLetter(c) && c != '\'') return plans;
  }
  // 整串本身就是完整拼音：永不当形码。
  if (SplitsIntoSyllables(input, n, spelling)) return plans;

  auto is_locked = [&](size_t raw_end_pos) {
    return explicit_end && explicit_end(raw_end_pos);
  };

  std::set<std::string> seen;
  auto add_plan = [&](ShapePlan plan) {
    if (plans.size() >= kMaxPlans) return false;
    const std::string sig = PlanSignature(plan);
    if (!seen.insert(sig).second) return false;
    plans.push_back(std::move(plan));
    return true;
  };

  // 1. 句尾两码形码（与 FindTrailingShape 一致，优先尝试）。
  TrailingShape trailing;
  if (FindTrailingShape(input, spelling, starts_syllable, &trailing)) {
    const size_t pinyin = trailing.pinyin_length;
    if (!is_locked(pinyin) && !is_locked(pinyin + 1) && !is_locked(n)) {
      // 1a. 末字两码形码
      bool last_fits = false;
      for (const auto& s : trailing.last_syllables) {
        if (aux_fits(s.first, s.second, trailing.code)) {
          last_fits = true;
          break;
        }
      }
      if (last_fits) {
        ShapePlan p;
        p.trimmed = input.substr(0, pinyin);
        p.raw_to_trimmed.assign(n + 1, std::string::npos);
        for (size_t i = 0; i <= pinyin; ++i) p.raw_to_trimmed[i] = i;
        p.raw_to_trimmed[n - 1] = pinyin;
        p.raw_to_trimmed[n] = pinyin;
        p.trailing_raw_aux = trailing.code;
        p.is_phrase_tail_aux = true;  // 末尾直拼 preedit + code，行为与原版一致
        p.rules.push_back({pinyin, 0, trailing.code});
        add_plan(std::move(p));
      }

      // 1b. 词尾首末形词辅（至少两个音节 + 末尾两码 c1 c2：c1 筛首字、c2 筛末字，如 xiaoheld -> 小鹤）。
      const std::string c1 = trailing.code.substr(0, 1);
      const std::string c2 = trailing.code.substr(1, 1);
      bool last_c2_fits = false;
      for (const auto& s : trailing.last_syllables) {
        if (s.first > 0 && aux_fits(s.first, s.second, c2)) {
          last_c2_fits = true;
          break;
        }
      }
      if (last_c2_fits) {
        const auto sreach = SuffixReach(input, pinyin, spelling);
        for (size_t flen = 1; flen <= kMaxSyllableLength && flen < pinyin; ++flen) {
          if (!IsLetter(input[flen - 1])) break;
          if (!IsFullSyllable(input, 0, flen, spelling)) continue;
          const size_t after_first = (flen < pinyin && input[flen] == '\'') ? flen + 1 : flen;
          if (after_first >= pinyin || !sreach[after_first]) continue;
          if (is_locked(flen)) continue;
          if (!aux_fits(0, flen, c1)) continue;
          ShapePlan p;
          p.trimmed = input.substr(0, pinyin);
          p.raw_to_trimmed.assign(n + 1, std::string::npos);
          for (size_t i = 0; i <= pinyin; ++i) p.raw_to_trimmed[i] = i;
          p.raw_to_trimmed[n - 1] = pinyin;
          p.raw_to_trimmed[n] = pinyin;
          p.is_phrase_tail_aux = true;
          p.trailing_raw_aux = trailing.code;
          p.rules.push_back({flen, 1, c1});
          p.rules.push_back({pinyin, 0, c2});
          add_plan(std::move(p));
          break;
        }
      }
    }
  }

  // 2. 句中/多字 2 码直接辅助 DP（支持 xiaoldhao -> 小好、xiaoldhaonz -> 小好、nihaonzma -> 你好吗）。
  //    每个 2 码形码仍严格要求 !starts_syllable(code) 且 aux_fits(syl, code)，避免误抢正常全拼。
  constexpr uint32_t kAuxMask = (1u << (kMaxAuxPerSentence + 1)) - 1u;
  std::vector<uint32_t> reach(n + 1, 0u);
  reach[n] = 1u;
  // 缓存每个起始位置两码是否能开头音节，避免 DP 内重复查 prism。
  std::vector<int8_t> two_starts(n, -1);
  auto code_starts = [&](size_t pos) -> bool {
    if (pos + kShapeLength > n || !IsLetter(input[pos]) || !IsLetter(input[pos + 1])) return true;
    int8_t& cached = two_starts[pos];
    if (cached < 0) cached = starts_syllable(input.substr(pos, kShapeLength)) ? 1 : 0;
    return cached != 0;
  };

  for (size_t pos = n; pos-- > 0;) {
    if (input[pos] == '\'') {
      if (pos > 0 && pos + 1 < n && input[pos - 1] != '\'') reach[pos] = reach[pos + 1];
      continue;
    }
    for (size_t len = 1; len <= kMaxSyllableLength && pos + len <= n; ++len) {
      if (!IsLetter(input[pos + len - 1])) break;
      if (!IsFullSyllable(input, pos, len, spelling)) continue;
      const size_t after = pos + len;
      if (reach[after] != 0u) reach[pos] |= reach[after];
      if (after + kShapeLength <= n && !code_starts(after) &&
          !is_locked(after) && !is_locked(after + 1) && !is_locked(after + 2) &&
          reach[after + kShapeLength] != 0u) {
        const std::string code = input.substr(after, kShapeLength);
        if (aux_fits(pos, len, code)) {
          reach[pos] |= (reach[after + kShapeLength] << 1) & kAuxMask;
        }
      }
    }
  }

  const uint32_t avail = reach[0] & ~1u;
  if (avail == 0u) return plans;

  int min_k = 1;
  while (min_k <= kMaxAuxPerSentence && ((avail >> min_k) & 1u) == 0u) ++min_k;
  const int max_k = std::min(kMaxAuxPerSentence, min_k + 2);

  ShapePlan cur;
  cur.raw_to_trimmed.assign(n + 1, std::string::npos);
  cur.raw_to_trimmed[0] = 0;

  for (int k = min_k; k <= max_k && plans.size() < kMaxPlans; ++k) {
    if (((avail >> k) & 1u) == 0u) continue;
    size_t layer_added = 0;
    const size_t layer_cap = (k == min_k) ? 3 : 2;
    std::function<void(size_t, int, size_t)> dfs = [&](size_t pos, int rem, size_t tokens) {
      if (layer_added >= layer_cap || plans.size() >= kMaxPlans) return;
      if (pos == n) {
        if (rem == 0 && !cur.trimmed.empty() && !cur.rules.empty()) {
          if (add_plan(cur)) ++layer_added;
        }
        return;
      }
      if (input[pos] == '\'') {
        if (pos > 0 && pos + 1 < n && (((reach[pos + 1] >> rem) & 1u) != 0u)) {
          const size_t prev = cur.raw_to_trimmed[pos + 1];
          cur.trimmed.push_back('\'');
          cur.raw_to_trimmed[pos + 1] = cur.trimmed.size();
          dfs(pos + 1, rem, tokens);
          cur.trimmed.pop_back();
          cur.raw_to_trimmed[pos + 1] = prev;
        }
        return;
      }
      // 优先长音节（匹配最大切分习惯，如 xian 优于 xi+an）。
      const size_t max_len = std::min(kMaxSyllableLength, n - pos);
      for (size_t len = max_len; len >= 1; --len) {
        bool all_letters = true;
        for (size_t j = 0; j < len; ++j) {
          if (!IsLetter(input[pos + j])) {
            all_letters = false;
            break;
          }
        }
        if (!all_letters || !IsFullSyllable(input, pos, len, spelling)) continue;
        const size_t after = pos + len;
        // 先走无辅助分支，再走 2 码辅助分支。
        if ((((reach[after] >> rem) & 1u) != 0u)) {
          const size_t prev = cur.raw_to_trimmed[after];
          cur.trimmed.append(input, pos, len);
          cur.raw_to_trimmed[after] = cur.trimmed.size();
          dfs(after, rem, tokens + 1);
          cur.trimmed.resize(cur.trimmed.size() - len);
          cur.raw_to_trimmed[after] = prev;
        }
        if (rem > 0 && after + kShapeLength <= n && !code_starts(after) &&
            !is_locked(after) && !is_locked(after + 1) && !is_locked(after + 2) &&
            (((reach[after + kShapeLength] >> (rem - 1)) & 1u) != 0u)) {
          const std::string code = input.substr(after, kShapeLength);
          if (aux_fits(pos, len, code)) {
            const size_t prev1 = cur.raw_to_trimmed[after];
            const size_t prev2 = cur.raw_to_trimmed[after + kShapeLength];
            cur.trimmed.append(input, pos, len);
            const size_t t_end = cur.trimmed.size();
            cur.raw_to_trimmed[after] = t_end;
            cur.raw_to_trimmed[after + kShapeLength] = t_end;
            cur.rules.push_back({t_end, tokens + 1, code});
            dfs(after + kShapeLength, rem - 1, tokens + 1);
            cur.rules.pop_back();
            cur.trimmed.resize(cur.trimmed.size() - len);
            cur.raw_to_trimmed[after] = prev1;
            cur.raw_to_trimmed[after + kShapeLength] = prev2;
          }
        }
      }
    };
    dfs(0, k, 0);
  }

  return plans;
}

}  // namespace full_pinyin_aux
}  // namespace cyime
