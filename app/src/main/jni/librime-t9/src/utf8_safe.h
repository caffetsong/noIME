// Counting and stepping through UTF-8 that may not be UTF-8 (2026-12-24).
//
// utf8::distance and utf8::next (checked) throw on bytes that are no character, and between a key press and the menu
// nothing catches it: the keyboard's process ends (sentence_context.h has the same story for the text before the cursor).
// Candidate texts are not always well formed: a Lua translator may make one (unicode.lua turns U + d800 into a lone
// surrogate), a hand-edited or imported word list may be in GBK. These never throw and never step past `end`; for
// well-formed text they give what the checked ones give.
//
// Header only, no Rime types.
#ifndef CYIME_UTF8_SAFE_H_
#define CYIME_UTF8_SAFE_H_

#include <cstddef>
#include <cstdint>
#include <string>

#include <utf8.h>

namespace cyime {

inline bool IsContinuationByte(char c) { return (static_cast<unsigned char>(c) & 0xC0) == 0x80; }

// Characters in [first, last), as many as SafeNext takes steps: a byte and the bytes that continue it.
template <typename It>
inline std::ptrdiff_t SafeDistance(It first, It last) {
  std::ptrdiff_t count = 0;
  while (first != last) {
    ++count;
    ++first;
    while (first != last && IsContinuationByte(*first)) ++first;
  }
  return count;
}

inline std::ptrdiff_t SafeDistance(const std::string& text) { return SafeDistance(text.begin(), text.end()); }

// Moves `p` over one character (a byte and the bytes that continue it) and returns its code point, or U+FFFD for bytes
// that are none.
template <typename It>
inline uint32_t SafeNext(It& p, It end) {
  const It begin = p;
  ++p;
  while (p != end && IsContinuationByte(*p)) ++p;
  It check = begin;
  if (!utf8::is_valid(begin, p)) return 0xFFFD;
  return utf8::unchecked::next(check);
}

// Moves `p` back over one character, never before `begin`, and returns its code point, or U+FFFD for bytes that are none
// (then `p` moves back one byte). utf8::unchecked::prior reads up to three bytes past the end when the text ends in a
// lead byte alone, and before the beginning when it begins with continuation bytes (2026-12-24 review: the text before
// the keys holds the words picked so far, which can be a learned word in GBK).
template <typename It>
inline uint32_t SafePrior(It& p, It begin) {
  const It end = p;
  if (p == begin) return 0xFFFD;
  --p;
  for (int back = 0; back < 3 && p != begin && IsContinuationByte(*p); ++back) --p;
  if (!utf8::is_valid(p, end)) {
    p = end;
    --p;
    return 0xFFFD;
  }
  It check = p;
  return utf8::unchecked::next(check);
}

}  // namespace cyime

#endif  // CYIME_UTF8_SAFE_H_
