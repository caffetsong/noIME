#pragma once
// 辅助码「逐字筛选」（1.15 的筛法，设置里可以选）：打完一串拼音再打辅助码，只看候选的第一个字对不对得上。
// 和当时雾凇的 search.lua 一样，接在所有过滤器之后：第一个字对不上的不出，现拼出来的整句也不出，只留词和单字，
// 点一个，再筛下一个。条件写在上下文属性 cyime_aux 的“^\t允许的字”这一行（rime_jni.cc setAuxCode），
// 只在输入和写下时一样（“=\t输入”那一行）才算；没有这一行时什么都不做。
// No librime types here, so the rules can be tested without the engine (test/leading_aux_test.cc).
#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_set>

namespace cyime::leading_aux {

// First code point of UTF-8 text; 0 for empty or malformed text. `length` receives its bytes.
inline uint32_t FirstCodePoint(const char* text, std::size_t size, std::size_t* length = nullptr) {
  if (length) *length = 1;
  if (size == 0) return 0;
  const auto lead = static_cast<unsigned char>(text[0]);
  const std::size_t bytes = lead < 0x80 ? 1 : (lead >> 5) == 0x6 ? 2 : (lead >> 4) == 0xE ? 3 : (lead >> 3) == 0x1E ? 4 : 0;
  if (bytes == 0 || bytes > size) return 0;
  uint32_t value = bytes == 1 ? lead : lead & (0x7F >> bytes);
  for (std::size_t i = 1; i < bytes; ++i) {
    const auto next = static_cast<unsigned char>(text[i]);
    if ((next & 0xC0) != 0x80) return 0;
    value = (value << 6) | (next & 0x3F);
  }
  if (length) *length = bytes;
  return value;
}

class Rule {
 public:
  // Reads the property again only when it changed.
  void Read(const std::string& spec) {
    if (spec == spec_) return;
    spec_ = spec;
    input_.clear();
    chars_.clear();
    std::size_t at = 0;
    while (at < spec.size()) {
      std::size_t end = spec.find('\n', at);
      if (end == std::string::npos) end = spec.size();
      if (end - at >= 2 && spec[at + 1] == '\t') {
        if (spec[at] == '=') input_ = spec.substr(at + 2, end - at - 2);
        if (spec[at] == '^')
          for (std::size_t p = at + 2; p < end;) {
            std::size_t length = 1;
            if (const auto c = FirstCodePoint(spec.data() + p, end - p, &length)) chars_.insert(c);
            p += length;
          }
      }
      at = end + 1;
    }
  }
  bool Holds(const std::string& input) const { return !chars_.empty() && !input.empty() && input == input_; }
  bool Allows(const std::string& text) const { return chars_.count(FirstCodePoint(text.data(), text.size())) > 0; }

 private:
  std::string spec_;
  std::string input_;
  std::unordered_set<uint32_t> chars_;
};

}  // namespace cyime::leading_aux
