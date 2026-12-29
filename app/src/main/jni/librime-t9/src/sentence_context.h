// What the sentence model reads of the text before the composition: "\x1e" + the app's text, "" when that is not known.
// The text comes from other apps: it may hold emoji, and a request for its last 16 units can cut one in half. Nothing here
// throws on bytes that are not UTF-8; the context ends there. (Until 2026-12-23 utf8::prior did: on nine keys nothing
// caught it, and the keyboard's process ended.)
#ifndef CYIME_SENTENCE_CONTEXT_H_
#define CYIME_SENTENCE_CONTEXT_H_

#include <cstddef>
#include <cstdint>
#include <string>

#include <utf8.h>

namespace cyime {

inline bool IsHanCode(uint32_t c) { return (c >= 0x3400 && c <= 0x4DBF) || (c >= 0x4E00 && c <= 0x9FFF) || c == 0x3007; }

// The character that ends at `*end`, which moves to where it begins; false at `from` and at bytes that are no character.
inline bool CharacterBefore(const std::string& text, size_t from, size_t* end, uint32_t* code) {
  if (*end <= from) return false;
  size_t at = *end - 1;
  while (at > from && *end - at < 4 && (static_cast<unsigned char>(text[at]) & 0xC0) == 0x80) --at;
  const auto first = text.begin() + static_cast<std::ptrdiff_t>(at), last = text.begin() + static_cast<std::ptrdiff_t>(*end);
  if (!utf8::is_valid(first, last)) return false;
  auto next = first;
  *code = utf8::unchecked::next(next);
  if (next != last) return false;
  *end = at;
  return true;
}

inline size_t KnownMark(const std::string& raw) { return !raw.empty() && raw[0] == '\x1e' ? 1 : 0; }

// The composition goes on right after a Han character: the same clause.
inline bool GoesOnAfterHan(const std::string& raw) {
  size_t at = raw.size();
  uint32_t code = 0;
  return CharacterBefore(raw, KnownMark(raw), &at, &code) && IsHanCode(code);
}

// The mark and the Han characters right before the composition, none further away.
inline std::string HanRightBefore(const std::string& raw) {
  const size_t from = KnownMark(raw);
  size_t run = raw.size(), at = run;
  uint32_t code = 0;
  while (CharacterBefore(raw, from, &at, &code) && IsHanCode(code)) run = at;
  return raw.substr(0, from) + raw.substr(run);
}

// The last 16 of the Han characters right before the composition: enough to tell one place in a text from another.
inline std::string PlaceBefore(const std::string& raw) {
  size_t at = raw.size(), start = at;
  uint32_t code = 0;
  for (int n = 0; n < 16 && CharacterBefore(raw, KnownMark(raw), &at, &code) && IsHanCode(code); ++n) start = at;
  return raw.substr(start);
}

// The Han characters among the last `most` characters, read on over punctuation, spaces and emoji; a line break ends it.
// `stop`: the first character that is not Han does too.
inline std::string HanBefore(const std::string& raw, size_t most, bool stop = false) {
  const size_t from = KnownMark(raw);
  size_t at = raw.size(), end = at;
  uint32_t c = 0;
  std::string joined;
  for (size_t n = 0; n < most && CharacterBefore(raw, from, &at, &c); ++n, end = at) {
    const bool han = IsHanCode(c);
    if (!han && (stop || c == '\n' || c == '\r' || c == 0x2028 || c == 0x2029)) break;
    if (han) joined.insert(0, raw, at, end - at);
  }
  return joined;
}

// The Han characters right after the cursor, at most `most`: up to the first mark, space or line break, where another
// clause begins. `raw` is the app's text, without a mark of its own.
inline std::string HanRightAfter(const std::string& raw, size_t most) {
  size_t at = 0;
  for (size_t n = 0; n < most && at < raw.size(); ++n) {
    size_t end = at + 1;
    while (end < raw.size() && end - at < 4 && (static_cast<unsigned char>(raw[end]) & 0xC0) == 0x80) ++end;
    const auto first = raw.begin() + static_cast<std::ptrdiff_t>(at), last = raw.begin() + static_cast<std::ptrdiff_t>(end);
    if (!utf8::is_valid(first, last)) break;
    auto next = first;
    if (!IsHanCode(utf8::unchecked::next(next)) || next != last) break;
    at = end;
  }
  return raw.substr(0, at);
}

}  // namespace cyime

#endif  // CYIME_SENTENCE_CONTEXT_H_
