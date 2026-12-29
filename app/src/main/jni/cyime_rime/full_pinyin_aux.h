#pragma once

// 全拼直接辅助（12-13 默认关；12-17 扩展多字直接辅助与词尾词辅）：
// - 单字/句尾：xiaold → 小、nihaonz → 你好；
// - 多字/句中：xiaoldhao → 小好、xiaoldhaonz → 小好、nihaonzma → 你好吗；
// - 词尾词辅：xiaoheld → 小鹤（首字首形 l + 末字首形 d）、shijianom → 时间；
// 严格守卫，保证「打对的排第一」：
//  - 整串本身能切成完整音节（xian、xiaoli、nihao、zhongguo）→ 永不当形码；
//  - 两码形码能开头一个音节（zh、an、sh、ji）→ 不当形码，用户可能正在打下一个字；
//  - 音节部分必须切成完整正常拼写（不靠简拼）。
// 只做纯字符串判断，查拼写与字表由调用方给回调，可在主机上直接单测。

#include <cstddef>
#include <functional>
#include <string>
#include <utility>
#include <vector>

namespace cyime {
namespace full_pinyin_aux {

// input.substr(pos, len) 是不是一个完整音节的正常拼写（不是简拼、纠错、模糊音）。
using SpellingCheck = std::function<bool(size_t pos, size_t len)>;
// 有没有音节（含简拼）以 code 开头。
using PrefixCheck = std::function<bool(const std::string& code)>;
// 形码 code（1 或 2 码）是否至少命中音节 input.substr(syl_pos, syl_len) 对应的一个汉字。
using AuxFitCheck = std::function<bool(size_t syl_pos, size_t syl_len, const std::string& code)>;
// raw_end_pos（1-based 输入偏移）是否被显式 ;/大写 规则锁定。
using ExplicitEndCheck = std::function<bool(size_t raw_end_pos)>;

constexpr size_t kMaxSyllableLength = 6;  // zhuang / chuang / shuang
constexpr size_t kShapeLength = 2;
constexpr int kMaxAuxPerSentence = 6;
constexpr size_t kMaxPlans = 6;

struct TrailingShape {
  size_t pinyin_length = 0;  // 前面拼音的长度（形码从这里开始）
  std::string code;          // 两码形码
  // 能作为最后一个音节的拼写（起点, 长度），如 xian 有 xian 和 an 两种切法。
  std::vector<std::pair<size_t, size_t>> last_syllables;
};

struct ShapeRule {
  // 在 trimmed 拼音串中的结束字节偏移（用于 CyimeAuxQuery::Rule::offset）。
  size_t trimmed_offset = 0;
  // 1-based 音节序号（用于把形码插回格式化后的 preedit）。
  size_t token_index = 0;
  // 1 或 2 码形码。
  std::string code;
};

struct ShapePlan {
  std::string trimmed;
  std::vector<size_t> raw_to_trimmed;
  std::vector<ShapeRule> rules;
  // 词尾首末形词辅（如 xiaoheld -> xiao(l)+he(d)）：preedit 直接在末尾追加两码。
  bool is_phrase_tail_aux = false;
  std::string trailing_raw_aux;
};

// [0, end) 能不能整个切成完整音节；' 是分隔符。
bool SplitsIntoSyllables(const std::string& input, size_t end, const SpellingCheck& spelling);

// 输入是不是「完整拼音 + 两码形码」；是的话填 out 并返回 true。
bool FindTrailingShape(const std::string& input, const SpellingCheck& spelling,
                       const PrefixCheck& starts_syllable, TrailingShape* out);

// 为全拼输入规划全部合法的直接辅助切分（覆盖单字尾辅、句中/多字 2 码辅、词尾首末形词辅）。
std::vector<ShapePlan> FindShapePlans(const std::string& input,
                                      const SpellingCheck& spelling,
                                      const PrefixCheck& starts_syllable,
                                      const AuxFitCheck& aux_fits,
                                      const ExplicitEndCheck& explicit_end = {});

}  // namespace full_pinyin_aux
}  // namespace cyime
