// 语法模型（.gram）在引擎开着时被导入、换掉、删掉（GitHub #1249）：下一次建会话就用现在的文件，旧会话手里的那份还能读；
// 没下完的文件不装载（以前读到文件末尾以外，整个输入法会崩）。编的是打过 OctagramT9.patch 的 librime-octagram。
#include "gram_db.h"
#include "gram_encoding.h"
#include "octagram.h"
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <rime/config.h>
#include <rime/service.h>

namespace fs = std::filesystem;
using namespace rime;

static int failures = 0;
#define CHECK(condition) \
  do { if (!(condition)) { std::printf("%s:%d: %s\n", __FILE__, __LINE__, #condition); ++failures; } } while (0)

// The way an import writes a model: beside the old one, then renamed over it.
static void Install(const fs::path& directory, double weight) {
  const auto pending = directory / "pending";
  {
    GramDb db{path(pending)};
    vector<pair<string, double>> rows{{grammar::encode("今天") + grammar::encode("天气"), weight}};
    CHECK(db.Build(rows) && db.Save());
  }
  fs::rename(pending, directory / "words.gram");
}

// Mappings of the model this process holds, replaced ones ("(deleted)") included: each keeps its blocks on the disk.
static int Mapped(const fs::path& directory) {
  std::ifstream maps("/proc/self/maps");
  int count = 0;
  for (std::string line; std::getline(maps, line);)
    count += line.find(fs::absolute(directory).lexically_normal().string()) != std::string::npos;
  return count;
}

static double Score(Grammar* grammar) { return grammar->Query("今天", "天气", false); }

int main(int argc, char** argv) {
  const fs::path root = argc > 1 ? argv[1] : "work-grammar_model_test";
  fs::create_directories(root);
  Service::instance().deployer().user_data_dir = path(root);
  Service::instance().deployer().shared_data_dir = path(root / "shared");
  Config config;
  config.SetString("grammar/language", "words");
  OctagramComponent component;

  // 装好方案、模型还没导入：能打字，没有搭配分。
  the<Grammar> before(component.Create(&config));
  const double none = Score(before.get());
  Install(root, 50);
  the<Grammar> first(component.Create(&config));
  const double low = Score(first.get());
  CHECK(low > none);
  CHECK(Score(before.get()) == none);

  // 换成另一份：新会话用新的，旧会话手里的还能读。
  Install(root, 5000);
  the<Grammar> second(component.Create(&config));
  CHECK(Score(second.get()) > low);
  CHECK(Score(first.get()) == low);
  CHECK(component.GetDb("words") == component.GetDb("words"));

  // 旧的随最后一个用它的会话一起放掉，不会每换一次多占一份空间。
  CHECK(Mapped(root) == 2);
  first.reset();
  CHECK(Mapped(root) == 1);
  Install(root, 5000);
  second.reset(component.Create(&config));
  CHECK(Mapped(root) == 1);

  // 没下完、空文件、别的文件、删掉：不装载，照样能打字。
  const auto model = root / "words.gram";
  const auto whole = fs::file_size(model);
  CHECK(whole > 200);
  for (const auto size : {whole / 2, static_cast<uintmax_t>(0)}) {
    fs::copy_file(model, root / "cut", fs::copy_options::overwrite_existing);
    fs::resize_file(root / "cut", size);
    fs::rename(root / "cut", model);
    CHECK(component.GetDb("words") == nullptr);
    Install(root, 50);
    CHECK(component.GetDb("words") != nullptr);
  }
  { std::ofstream(root / "other") << string(4096, 'x'); }
  fs::rename(root / "other", model);
  CHECK(component.GetDb("words") == nullptr);
  fs::remove(model);
  CHECK(component.GetDb("words") == nullptr);
  the<Grammar> after(component.Create(&config));
  CHECK(Score(after.get()) == none);
  CHECK(Score(second.get()) > low);

  if (!failures) std::printf("grammar model ok\n");
  return failures ? 1 : 0;
}
