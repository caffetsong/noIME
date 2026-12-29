// 一句话怎么读过打的字母（script_translator.cc 的 syllabify_dfs）：同一个字母连着很多个时，走不通的地方只试一次。
// 以前一遍遍重试，字母越多时间成倍地涨：连着四十几个 y，电脑上一个键也要八秒（安卓仓库 #1242 的 Windows 版同源）。
// 直接包含源文件，因为这个函数只在里面用。随机小图上和不记走不通的老写法逐一对照：走的路必须一模一样。
#include <rime/gear/script_translator.cc>
#include <cstdio>
#include <random>

namespace {
using Path = std::vector<size_t>;

rime::SyllabifyTask Task(const rime::Code& code, const rime::SyllableGraph& graph, size_t target, Path* path) {
  return rime::SyllabifyTask{code, graph, target,
      [path](rime::SyllabifyTask*, size_t, size_t, size_t next) { path->push_back(next); },
      [path](rime::SyllabifyTask*, size_t) { path->pop_back(); }};
}

// 老写法：先不经过纠错、先长后短，走不通就退回来，什么都不记。
bool Plain(const rime::Code& code, const rime::SyllableGraph& graph, size_t target, size_t depth, size_t pos, Path* path) {
  if (depth == code.size()) return pos == target;
  const auto from = graph.edges.find(pos);
  if (from == graph.edges.end()) return false;
  for (const bool corrections : {false, true}) {
    for (auto to = from->second.rbegin(); to != from->second.rend(); ++to) {
      const auto spelling = to->second.find(code[depth]);
      if (to->first > target || spelling == to->second.end() || spelling->second.is_correction != corrections) continue;
      path->push_back(to->first);
      if (Plain(code, graph, target, depth + 1, to->first, path)) return true;
      path->pop_back();
    }
  }
  return false;
}
}  // namespace

int main() {
  int failures = 0, found = 0;
  std::mt19937 dice(1242);
  for (int round = 0; round < 20000; ++round) {
    rime::SyllableGraph graph;
    const size_t letters = 3 + dice() % 9;
    for (size_t from = 0; from < letters; ++from)
      for (size_t to = from + 1; to <= std::min(letters, from + 3); ++to)
        for (rime::SyllableId id = 0; id < 3; ++id)
          if (dice() % 3 == 0) graph.edges[from][to][id].is_correction = dice() % 2;
    rime::Code code;
    for (size_t i = 0, n = 1 + dice() % letters; i < n; ++i) code.push_back(dice() % 3);
    const size_t start = dice() % 2, target = letters - dice() % 2;
    Path path, plain;
    auto task = Task(code, graph, target, &path);
    const bool reads = rime::syllabify_dfs(&task, 0, start);
    if (reads != Plain(code, graph, target, 0, start, &plain) || path != plain) ++failures;
    found += reads;
  }
  std::printf("随机小图 20000 张，读得通的 %d 张，和老写法不一样的 %d 张\n", found, failures);
  if (found < 1000) ++failures;  // 图太难，什么都没测到

  // 60 个相同的字母，一个或两个算一个音节，最后一个音节哪里都读不出来：以前要试的走法有几万亿种。
  rime::SyllableGraph graph;
  for (size_t from = 0; from < 60; ++from) {
    graph.edges[from][from + 1][1].is_correction = false;
    if (from < 59) graph.edges[from][from + 2][1].is_correction = true;
  }
  rime::Code code;
  for (int i = 0; i < 40; ++i) code.push_back(1);
  code.push_back(2);
  Path path;
  auto task = Task(code, graph, 60, &path);
  if (rime::syllabify_dfs(&task, 0, 0) || !path.empty()) ++failures;
  std::puts("60 个相同的字母：走不通，没有卡住");
  return failures ? 2 : 0;
}
