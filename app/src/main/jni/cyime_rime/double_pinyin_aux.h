#pragma once

// 双拼直接辅助多字切分规划器（2026-12-17）：
// 将「双拼直接辅助码切分」从 ScriptTranslator::WithAutoAux 抽离为无 librime 依赖的纯算法模块，
// 便于在主机端直接用 g++ 对逐字多辅（4+4 / 4+3 / 3+3 / 4+2 / 4+4+2）、词尾双字词辅（AB+fAfB）
// 以及普通双拼零误抢边界做完整单元测试。

#include <cstddef>
#include <functional>
#include <string>
#include <vector>

namespace cyime {
namespace double_pinyin_aux {

constexpr int kMaxAuxPerSentence = 8;
constexpr size_t kMaxPlans = 10;

struct AuxRule {
  // 在 trimmed（去掉辅助码后的双拼音节串）中的结束字节偏移，恒为偶数（2, 4, ...）。
  size_t trimmed_offset = 0;
  // 原始输入里的 1 或 2 码辅助字符（用于 preedit 展示与加权区分 1 码/2 码）。
  std::string raw_aux;
  // 查 auto_aux 表用的键（含自建合并键精确字母大写掩码）。
  std::string lookup_code;
};

struct AuxPlan {
  std::string trimmed;
  size_t raw_end = 0;
  std::vector<size_t> raw_to_trimmed;
  std::vector<AuxRule> rules;
  // 全 4 码逐字音形（n >= 8 && n % 4 == 0，每字 2 码形码）。
  bool is_all_four_key = false;
  // 词尾词辅（2k+2，k >= 2：尾码第 1 键筛首字，尾码第 2 键筛末字，如 ujjiom -> 时间、xnheld -> 小鹤）。
  bool is_phrase_tail_aux = false;
};

struct Callbacks {
  // input[pos, pos+2) 是否是合法的双拼音节。
  std::function<bool(size_t pos)> valid_syllable;
  // 将 input[pos, pos+len) 映射为 auto_aux 查表键（处理自建布局精确字母掩码）。
  std::function<std::string(size_t pos, size_t len)> code_at;
  // lookup_code 是否存在于 auto_aux 表且至少命中 syl_pos 音节对应的一个汉字。
  std::function<bool(size_t syl_pos, const std::string& lookup_code)> aux_fits;
  // raw_end_pos（1-based 输入结束偏移）是否已被显式分号/大写辅助规则锁定。
  std::function<bool(size_t raw_end_pos)> explicit_end;
};

struct Result {
  bool pure_reaches_n = false;
  bool has_all_four_key_plan = false;
  std::vector<AuxPlan> plans;
};

// 为双拼输入串规划直接辅助切分方案（支持单字、逐字多字、句中/句尾以及词尾首末形词辅）。
Result PlanDirectAux(const std::string& input, const Callbacks& cb);

// 当整串同时也是合法纯双拼（pure_reaches_n）时，判断是否保留普通首选在辅助候选之前：
// - n == 4：沿用 S17 标定（hedn -> 鹤压过拼句喝掉，mkxk -> 明星保第一）。
// - n > 4：仅当最优辅助方案含 >=2 个完整 2 码辅助（如 4+4、4+4+2）且普通首选为未学习拼句时让位，
//   单辅助或 1 码规则绝不误抢正常多字双拼（nimfhe -> 你们喝、tadeyisc -> 原首选保第一）。
bool ShouldKeepPlainFirst(size_t input_len,
                          bool pure_reaches_n,
                          bool top_plan_all_two_key_multi,
                          bool is_stitched_sentence,
                          bool learned,
                          double raw_dict_weight,
                          double best_aux_entry_weight,
                          double word_over_aux_char_margin);

}  // namespace double_pinyin_aux
}  // namespace cyime
