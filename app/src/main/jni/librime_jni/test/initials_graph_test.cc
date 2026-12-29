// 九键一句里夹着简拼时首字母的读法怎么留（syllabifier.cc）：
// 1. 长一点的输入里，能读成拼全音节的地方不再留首字母；只在混合词里出现的音节（P一 的 Pyi = 794）不算读成了拼全的音节，不然
//    「还是这个个」（4 7 943 43 43）的 7 就没有首字母可读，整句一句也拼不出来，以前候选里只剩「个」。
// 2. KeepInitials：每个键的首字母读法都留着（停一下另拼夹着简拼的句子）；带 settle 时照 1 去掉。
// 3. cyime_unmixed_words：那时查词只跟着「整个打全、整个首字母、打全只差最后一个键」的走，一半一半的不查（table.cc）。
#include <rime/algo/algebra.h>
#include <rime/algo/syllabifier.h>
#include <rime/dict/prism.h>
#include <rime/dict/table.h>
#include <rime/dict/vocabulary.h>
#include <cstdio>
#include <filesystem>
#include <set>

int main() {
  int failures = 0;
  const auto check = [&](bool ok, const char* what) { if (!ok) { ++failures; std::printf("不对：%s\n", what); } };
  // 音节按名字排：Pyi 0，e 1，ge 2，hai 3，shi 4，zhe 5。
  const rime::Syllabary syllabary{"Pyi", "e", "ge", "hai", "shi", "zhe"};
  rime::Script script;
  const auto spell = [&](const char* keys, const char* syllable, rime::SpellingType type) {
    rime::Spelling spelling{std::string(syllable)};
    spelling.properties.type = type;
    script[keys].push_back(spelling);
  };
  for (const auto& [keys, syllable] : {std::pair{"794", "Pyi"}, {"3", "e"}, {"43", "ge"}, {"424", "hai"}, {"744", "shi"}, {"943", "zhe"}})
    spell(keys, syllable, rime::kNormalSpelling);
  for (const auto& [keys, syllable] : {std::pair{"4", "ge"}, {"4", "hai"}, {"7", "shi"}, {"9", "zhe"}})
    spell(keys, syllable, rime::kAbbreviation);
  const auto file = std::filesystem::temp_directory_path() / "cyime_initials_graph_test.prism.bin";
  rime::Prism prism{rime::path(file)};
  check(prism.Build(syllabary, &script), "建不出拼写表");

  const std::string input = "479434343";
  const auto reads = [](const rime::SyllableGraph& graph, size_t from, size_t to, rime::SyllableId id) {
    const auto row = graph.edges.find(from);
    if (row == graph.edges.end()) return false;
    const auto end = row->second.find(to);
    return end != row->second.end() && end->second.count(id) > 0;
  };
  const auto alone = [](rime::SyllableId id) { return id != 0; };
  {
    rime::Syllabifier syllabifier(" '");
    syllabifier.SetStandsAlone(alone);
    rime::SyllableGraph graph;
    check(syllabifier.BuildSyllableGraph(input, prism, &graph) == static_cast<int>(input.size()), "没读到底");
    check(reads(graph, 0, 1, 3) && reads(graph, 1, 2, 4) && reads(graph, 2, 5, 5), "还是这：两个首字母要读得出来");
    check(!reads(graph, 5, 6, 2), "拼得全的 43 不再留首字母");
  }
  {
    rime::Syllabifier syllabifier(" '");
    syllabifier.SetStandsAlone(alone);
    syllabifier.KeepInitials(false);
    rime::SyllableGraph graph;
    syllabifier.BuildSyllableGraph("43943", prism, &graph);
    check(reads(graph, 0, 1, 3) && reads(graph, 0, 2, 2) && reads(graph, 2, 5, 5), "拼得全的键也留着首字母");
  }
  {
    rime::Syllabifier syllabifier(" '");
    rime::SyllableGraph graph;
    syllabifier.BuildSyllableGraph("43943", prism, &graph);
    check(!reads(graph, 0, 1, 3) && reads(graph, 0, 2, 2), "平时拼得全就不读首字母");
  }
  {
    rime::Syllabifier syllabifier(" '");
    syllabifier.SetStandsAlone(alone);
    syllabifier.KeepInitials(true);
    rime::SyllableGraph graph;
    syllabifier.BuildSyllableGraph(input, prism, &graph);
    check(reads(graph, 1, 2, 4) && !reads(graph, 5, 6, 2), "settle：拼得全的地方照旧去掉");
  }
  // 还（hai）、个还（ge hai）、还这（hai zhe）、个还这（ge hai zhe）各从头查到哪些键为止。
  const auto table_file = std::filesystem::temp_directory_path() / "cyime_initials_graph_test.table.bin";
  {
    const auto word = [](std::initializer_list<rime::SyllableId> syllables) {
      rime::Code code;
      for (const auto syllable : syllables) code.push_back(syllable);
      return code;
    };
    const rime::Code words[] = {word({3}), word({2, 3}), word({3, 5}), word({2, 3, 5})};
    rime::Vocabulary vocabulary;
    for (const auto& code : words) {
      auto entry = rime::New<rime::ShortDictEntry>();
      entry->code = code;
      entry->text = "w" + std::to_string(code.size()) + std::to_string(code.front());
      entry->weight = 1.0;
      vocabulary.LocateEntries(code)->push_back(entry);
    }
    rime::Table table{rime::path(table_file)};
    check(table.Build(syllabary, vocabulary, 4) && table.Save() && table.Load(), "建不出词表");
    using Ends = std::set<int>;
    const auto ends = [&](const char* keys, bool unmixed, const rime::Code& wanted) {
      rime::Syllabifier syllabifier(" '");
      syllabifier.SetStandsAlone(alone);
      syllabifier.KeepInitials(false);
      rime::SyllableGraph graph;
      syllabifier.BuildSyllableGraph(keys, prism, &graph);
      graph.cyime_unmixed_words = unmixed;
      std::map<int, rime::TableQueryResult> found;
      table.QueryMulti(graph, {0}, &found);
      Ends result;
      for (auto& end : found[0])
        for (auto& accessor : end.second)
          for (; !accessor.exhausted(); accessor.Next())
            if (accessor.code() == wanted) result.insert(end.first);
      return result;
    };
    const auto& [one, ge_hai, hai_zhe, three] = words;
    check(ends("43424943", true, ge_hai) == Ends{5}, "打全的词查得到");
    check(ends("44943", true, ge_hai) == Ends{2}, "整个打首字母的词查得到");
    check(ends("49943", false, hai_zhe) == Ends{2} && ends("4943", false, hai_zhe) == (Ends{2, 4}), "不管的时候一半一半的也查到");
    check(ends("4943", true, hai_zhe) == Ends{2}, "首字母后面接打全的不查");
    check(ends("434", true, ge_hai) == Ends{3}, "打全只差最后一个键的查得到");
    check(ends("434943", true, ge_hai).empty(), "句子中间打全接首字母的不查");
    check(ends("434249", true, three) == Ends{6} && ends("449", true, three) == Ends{3} && ends("4349", true, three).empty(), "三个字的也一样");
    check(ends("4943", true, one).empty() && ends("4", true, one) == Ends{1} && ends("424943", true, one) == Ends{3}, "一个字打首字母只在最后");
  }
  std::error_code ignored;
  std::filesystem::remove(file, ignored);
  std::filesystem::remove(table_file, ignored);
  if (!failures) std::puts("首字母的读法、查词：都对");
  return failures ? 2 : 0;
}
