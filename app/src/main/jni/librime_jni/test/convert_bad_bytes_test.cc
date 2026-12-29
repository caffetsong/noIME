// 简繁转换、表情、符号对照（librime 的 simplifier，里面是 OpenCC）遇到不是 UTF-8 的候选：不抛异常，原样留着。
// OpenCC 遇到这种字节会抛 InvalidUTF8，按键到出候选之间没有地方接住，键盘进程直接退出。
#include <cstdio>
#include <exception>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>
#include <rime/common.h>
#include <rime/gear/opencc.h>

static int failures = 0;

static void Expect(bool ok, const char* what) {
  if (!ok) {
    std::fprintf(stderr, "FAIL: %s\n", what);
    ++failures;
  }
}

int main() {
  const auto dir = std::filesystem::temp_directory_path() / "cyime_convert_bad_bytes_test";
  std::filesystem::remove_all(dir);
  std::filesystem::create_directories(dir);
  std::ofstream(dir / "words.txt") << "中国\t中國\n国\t國\n";
  std::ofstream(dir / "test.json") << R"({"name":"test",
    "segmentation":{"type":"mmseg","dict":{"type":"text","file":"words.txt"}},
    "conversion_chain":[{"dict":{"type":"text","file":"words.txt"}}]})";
  rime::Opencc converter(rime::path((dir / "test.json").string()));

  std::vector<std::string> forms;
  std::string text;
  Expect(converter.ConvertWord("中国", &forms) && forms.size() == 1 && forms[0] == "中國", "整词照常转换");
  Expect(converter.ConvertText("我爱中国", &text) && text == "我爱中國", "整句照常转换");
  Expect(converter.RandomConvertText("爱国", &text) && text == "爱國", "随机一种照常转换");
  Expect(!converter.ConvertText("你好", &text), "没有别的写法的不算转换过");

  const std::vector<std::string> bad = {
      "\xd6\xd0\xce\xc4",          // GBK 写的「中文」
      "\xd6\xd0\xb9\xfa",          // GBK 写的「中国」
      "中\xe5\x9b",                // 「中国」只剩一个半字
      "\xad\xe5\x9b\xbd",          // 开头是半个字
      "国\xff",                    // 哪种编码都不是
  };
  for (const auto& word : bad) {
    try {
      forms.clear();
      Expect(!converter.ConvertWord(word, &forms) && forms.empty(), "坏字节：整词不转换");
      Expect(!converter.RandomConvertText(word, &text), "坏字节：随机一种不转换");
      Expect(!converter.ConvertText(word, &text), "坏字节：整句不转换");
    } catch (const std::exception& e) {
      std::fprintf(stderr, "FAIL: 抛了异常：%s\n", e.what());
      ++failures;
    } catch (...) {   // OpenCC 的异常不一定从 std::exception 来
      std::fprintf(stderr, "FAIL: 抛了异常\n");
      ++failures;
    }
  }
  std::filesystem::remove_all(dir);
  if (failures == 0) std::puts("convert_bad_bytes_test: ok");
  return failures == 0 ? 0 : 1;
}
