// 删掉的现算整句不再排第一（sentence_block.h）。No librime: g++ -std=c++17 -I.. sentence_block_test.cc && ./a.out
// The menu loop below is the one SentenceBlockTranslation (candidate_pins.cc) runs over Rime's candidates.
#include "../sentence_block.h"
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

using namespace cyime::sentence_block;

struct Item { std::string text; bool sentence; };

static std::vector<std::string> Menu(const std::vector<Item>& source, const std::set<std::string>& blocked) {
  std::vector<bool> flags;
  std::size_t others = 0, next = 0;
  while (others < kKeep && next < source.size()) {
    const auto& item = source[next++];
    const bool hit = item.sentence && blocked.count(item.text);
    if (!hit) ++others;
    flags.push_back(hit);
  }
  std::vector<std::string> shown;
  for (const auto index : Demote(flags)) shown.push_back(source[index].text);
  for (; next < source.size(); ++next) shown.push_back(source[next].text);
  return shown;
}

static int failures = 0;
static void Expect(bool ok, const char* what) {
  if (!ok) { std::printf("FAIL: %s\n", what); ++failures; }
}

int main() {
  const auto parsed = Parse("# comment\nni'hao\t你好吗\r\nnihao\t拟好\n\nbad line\n\tempty code\nx\t\nab\tc\td\n");
  Expect(parsed.size() == 1 && parsed.at("nihao").size() == 2, "delimiters normalized, bad lines skipped");
  Expect(NormalizeCode("ni hao'ma") == "nihaoma", "spaces and quotes dropped");

  const std::set<std::string> blocked{"错句"};
  std::vector<Item> many{{"错句", true}, {"a", false}, {"b", false}, {"c", false}, {"d", false}, {"e", false},
                         {"f", false}, {"g", false}};
  auto shown = Menu(many, blocked);
  Expect(shown.size() == 8 && shown[0] == "a" && shown[6] == "错句" && shown[7] == "g", "goes to place 7");

  std::vector<Item> few{{"错句", true}, {"a", false}, {"b", false}};
  shown = Menu(few, blocked);
  Expect(shown == std::vector<std::string>({"a", "b", "错句"}), "fewer than six: last");

  std::vector<Item> word{{"错句", false}, {"a", false}};
  shown = Menu(word, blocked);
  Expect(shown[0] == "错句", "a dictionary word with the same text stays");

  std::vector<Item> late{{"a", false}, {"b", false}, {"c", false}, {"d", false}, {"e", false}, {"f", false},
                         {"错句", true}};
  shown = Menu(late, blocked);
  Expect(shown[6] == "错句", "already below place 6: unchanged");

  // The filter reads the file from the Rime user directory it was opened with (candidate_pins.cc Initialize), where
  // SentenceBlockList.kt writes it: File(userDataDir, FILE_NAME), the same directory the engine is started with.
  namespace fs = std::filesystem;
  const fs::path dir = fs::temp_directory_path() / "cyime_sentence_block_test";
  fs::remove_all(dir);
  fs::create_directories(dir);
  Expect(FilePath(dir.u8string()) == dir / "cyime_sentence_block.txt", "path = <user dir>/cyime_sentence_block.txt");
  {
    std::ifstream kotlin(fs::path(__FILE__).parent_path() /
                         "../../../java/com/kingzcheung/xime/settings/SentenceBlockList.kt");
    std::stringstream source;
    source << kotlin.rdbuf();
    if (source.str().empty()) std::printf("skip: SentenceBlockList.kt not found next to this test\n");
    else Expect(source.str().find(std::string("FILE_NAME = \"") + kFileName + "\"") != std::string::npos,
                "Kotlin writes the same file name");
  }
  const auto write = [&](const std::string& content) {
    std::ofstream out(dir / kFileName, std::ios::binary | std::ios::trunc);
    out << content;
  };
  BlockFile file;
  write("jintianwanshang\t今天完善\n");
  Expect(!file.HasAny() && file.For("jintianwanshang").empty(), "not opened: nothing read");
  file.Open(dir.u8string());
  Expect(file.HasAny(), "opened with entry: HasAny is true");
  Expect(file.Contains("jintianwanshang", "今天完善"), "Contains matches normalized code and text");
  Expect(!file.Contains("jintianwanshang", "今天晚上"), "Contains ignores other text");
  Expect(!file.Contains("nihao", "今天完善"), "Contains ignores other code");
  const auto read = file.For("jintianwanshang");
  Expect(read == std::set<std::string>{"今天完善"}, "opened with the user dir: the line Kotlin wrote is read");
  std::vector<Item> menu{{"今天完善", true}, {"今天晚上", false}, {"今天", false}, {"金田", false}, {"进", false},
                         {"今", false}, {"近", false}, {"尽", false}};
  shown = Menu(menu, read);
  Expect(shown[0] == "今天晚上" && shown[6] == "今天完善", "the sentence of that code goes after the sixth other");
  Expect(file.For("nihao").empty(), "another code: nothing");
  write("jintianwanshang\t今天完善\nbin\t彬\n");  // a line added (the size changes): read again
  Expect(file.Contains("bin", "彬"), "unlearned dict word added: Contains sees it immediately");
  write("nihao\t拟好\n");  // picked by hand once: its line removed
  Expect(file.For("jintianwanshang").empty() && !file.Contains("bin", "彬"), "line removed: no longer moved");
  fs::remove(dir / kFileName);  // last line removed (or undo with no file before): the file is deleted
  Expect(!file.HasAny() && file.For("nihao").empty(), "no file: nothing");
  write("nihao\t拟好\n");  // undo puts the file back
  Expect(file.HasAny() && file.For("nihao") == std::set<std::string>{"拟好"}, "file back: read again");
  fs::remove_all(dir);

  if (failures) return 1;
  std::printf("sentence_block_test: all passed\n");
  return 0;
}
