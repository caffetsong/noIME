// The text before the composition as the sentence model reads it (librime-t9/src/sentence_context.h): from other apps, so with
// emoji, halves of emoji (the app asks for the last 16 units) and bytes that are no text at all. It must never throw.
#include "sentence_context.h"

#include <cstdio>
#include <string>

namespace {
int failures = 0;
void Expect(const char* what, const std::string& got, const std::string& want) {
  if (got == want) return;
  ++failures;
  std::printf("FAILED %s: got [%s], want [%s]\n", what, got.c_str(), want.c_str());
}
void Expect(const char* what, bool got, bool want) { Expect(what, std::string(got ? "yes" : "no"), std::string(want ? "yes" : "no")); }
}  // namespace

int main() {
  using namespace cyime;
  const std::string known = "\x1e", smile = "😀", half = "\xED\xB8\x80", pair = "\xED\xA0\xBD\xED\xB8\x80", message = "\x1d";
  Expect("over a comma", HanBefore(known + "你好，我想吃饭，", 16), "你好我想吃饭");
  Expect("sixteen characters, marks counted", HanBefore(known + "一二三，四五", 4), "三四五");
  Expect("a line break ends it", HanBefore(known + "上一行\n好的，", 16), "好的");
  Expect("stopping at a mark", HanBefore(known + "你好，我", 16, true), "我");
  Expect("over an emoji", HanBefore(known + "好的" + smile, 16), "好的");
  Expect("half an emoji far left", HanBefore(known + half + "今天很忙，", 16), "今天很忙");
  Expect("half an emoji at the end", HanBefore(known + "好的" + half, 16), "");
  Expect("an emoji as Java writes it", HanBefore(known + "好的" + pair + "走吧，", 16), "走吧");
  Expect("a previous message", HanBefore(known + "明天去哪吃饭" + message, 33), "明天去哪吃饭");
  Expect("nothing", HanBefore("", 16) + HanBefore(known, 16) + HanBefore(message, 16), "");
  Expect("goes on after Han", GoesOnAfterHan(known + "你好，我"), true);
  Expect("a comma", GoesOnAfterHan(known + "你好，"), false);
  Expect("a message", GoesOnAfterHan(known + "你好" + message), false);
  Expect("nothing before", GoesOnAfterHan("") || GoesOnAfterHan(known), false);
  Expect("half an emoji", GoesOnAfterHan(known + "好" + half), false);
  Expect("the run", HanRightBefore(known + "今天很忙，我们"), known + "我们");
  Expect("the run after a message", HanRightBefore(known + "吃饭" + message + "我们"), known + "我们");
  Expect("the run after half an emoji", HanRightBefore(known + half + "今天"), known + "今天");
  Expect("no run", HanRightBefore(known + "今天，"), known);
  Expect("after the cursor", HanRightAfter("吃饭，然后回家", 8), "吃饭");
  Expect("no more than asked", HanRightAfter("吃饭然后回家", 4), "吃饭然后");
  Expect("a mark, a space, a line, letters, an emoji after the cursor",
         HanRightAfter("，好", 8) + HanRightAfter(" 好", 8) + HanRightAfter("\n好", 8) + HanRightAfter("ok好", 8) + HanRightAfter(smile + "好", 8), "");
  Expect("cut in half after the cursor", HanRightAfter("吃饭" + half, 8) + HanRightAfter(std::string("吃饭").substr(0, 5), 8) + HanRightAfter("", 8), "吃饭吃");
  // Any bytes at all.
  unsigned seed = 1;
  for (int i = 0; i < 200000; ++i) {
    std::string bytes;
    for (int n = i % 12; n > 0; --n) bytes += static_cast<char>((seed = seed * 1103515245u + 12345u) >> 16);
    if (utf8::is_valid(bytes.begin(), bytes.end())) continue;
    const auto joined = HanBefore(bytes, 16), run = HanRightBefore(bytes), after = HanRightAfter(bytes, 8);
    if (!utf8::is_valid(after.begin(), after.end()) || !utf8::is_valid(joined.begin(), joined.end()) || run.size() > bytes.size()) { Expect("random bytes", false, true); break; }
    GoesOnAfterHan(bytes);
  }
  if (!failures) std::puts("sentence_context_test passed");
  return failures != 0;
}
