// 主要由长句组成的词库（诗词、话术）也能编译、每条都查得到。argv[1]：还不存在的目录。
// 以前按每条 64 字节估计文件大小，七个音节以上的词条占得更多，编译到一半文件扩容、换了地址，还按旧地址往里写：
// 部署时崩溃，或者编出一份空词库。
#include <rime/dict/table.h>
#include <rime/dict/vocabulary.h>
#include <cstdio>
#include <filesystem>
#include <string>

using namespace rime;

namespace {
int failures = 0;

// [count] 条、每条 [length] 个音节，音节编码各不相同；文字每个音节一个汉字。
void Case(const std::filesystem::path& root, int count, int length) {
  constexpr int kSyllables = 40;
  Syllabary syllabary;
  for (int i = 0; i < kSyllables; ++i) syllabary.insert(std::string("s") + char('a' + i / 26) + char('a' + i % 26));
  Vocabulary vocabulary;
  std::vector<std::pair<Code, std::string>> phrases;
  unsigned seed = 12345;
  for (int n = 0; n < count; ++n) {
    auto entry = New<ShortDictEntry>();
    for (int i = 0; i < length; ++i) {
      seed = seed * 1103515245u + 12345u;
      const int syllable = (seed >> 16) % kSyllables;
      entry->code.push_back(syllable);
      entry->text += {char(0xE4 + syllable % 5), char(0xB8 + syllable % 8), char(0x80 + syllable)};
    }
    entry->text += std::to_string(n);  // 每条文字都不同
    entry->weight = 1.0;
    phrases.emplace_back(entry->code, entry->text);
    vocabulary.LocateEntries(entry->code)->push_back(entry);
  }
  const auto file = root / (std::to_string(count) + "x" + std::to_string(length) + ".table.bin");
  Table table{path(file)};
  const bool built = table.Build(syllabary, vocabulary, count) && table.Save() && table.Load();
  int missing = 0;
  if (built) {
    for (const auto& [code, text] : phrases) {
      bool found = false;
      for (auto accessor = table.QueryPhrases(code); !accessor.exhausted() && !found; accessor.Next()) {
        found = accessor.code() == code && table.GetEntryText(*accessor.entry()) == text;
      }
      missing += !found;
    }
  }
  std::printf("%d 条、每条 %d 字：%s，查不到 %d 条\n", count, length, built ? "编译成功" : "编译失败", missing);
  if (!built || missing) ++failures;
}
}  // namespace

int main(int argc, char** argv) {
  if (argc != 2 || !std::filesystem::create_directory(argv[1])) return 1;
  for (const int count : {1, 60, 3000})
    for (const int length : {1, 2, 4, 7, 14, 40}) Case(argv[1], count, length);
  return failures ? 2 : 0;
}
