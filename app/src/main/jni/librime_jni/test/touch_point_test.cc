// 按键落点（会话属性 cyime_touch，librime NearSearchCorrector::RefreshTouch）。argv[1]：还不存在的目录。
// - 不给落点：邻键代价都一样，按词的常用程度排，和以前一样；
// - 给了落点：手指偏向哪个键，就先出按那个键读的词；
// - 删掉最后一个字母后，剩下的字母落点照算（键盘下一次按键才重发）；
// - 落点说的不是这串字母（换了一串）：当没有。
// - 打的字母本身读得通：不管按得多偏，打出来的字都排第一。
// - 九键（12-22，translator/cyime_touch_border）：「九键打字时纠错」关着时，只有按在两个键缝边上的那一下也按旁边的键读，
//   按得端正、没有落点时一概不纠；键码是数字，落点里用逗号隔开。
// - 九键停一下（12-25，translator/cyime_touch_border_on_pause）：放宽到更远的落点，只给整句用，词照打字途中列。
// - 停一下漏一个键、多一个键、两个键打反（12-25，translator/cyime_pause_edit_cost）：另建一张音节图（BuildEditGraph），同一个
//   音节可以有几种长短；整句最后多的一个键不算（那是下一个字的开头）。
// - 打反的两个键正好跨在两个字中间（12-26，t9_crossed_swap.h）：前一个字读到「后一个键」为止，后一个字从「前一个键」开始，两半
//   只能连着用。打反可以单独定代价（translator/cyime_pause_swap_cost）。
#include <rime_api.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/schema.h>
#include <rime/ticket.h>
#include <rime/algo/syllabifier.h>
#include <rime/dict/corrector.h>
#include <rime/dict/dictionary.h>
#include <rime/dict/user_dictionary.h>
#include <rime/gear/poet.h>
#include <rime/gear/script_translator.h>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <memory>
#include <string>
#include <t9_crossed_swap.h>

// 整句打分那一层这里不编（见 CMakeLists.txt），停没停由测试说了算。
namespace rime {
static bool pausing = false;
bool T9RefiningSentences() { return pausing; }
}

namespace {
RimeApi* api;
RimeSessionId session;
int failures = 0;

std::string List() {
  std::string all;
  RimeCandidateListIterator it = {0};
  if (api->candidate_list_begin(session, &it)) {
    while (api->candidate_list_next(&it)) all += (all.empty() ? "" : " ") + std::string(it.candidate.text);
    api->candidate_list_end(&it);
  }
  return all;
}

void Expect(const char* what, const std::string& got, const std::string& wanted) {
  std::printf("%s %s：%s\n", got == wanted ? "对" : "错", what, got.c_str());
  if (got == wanted) return;
  std::printf("   应为：%s\n", wanted.c_str());
  ++failures;
}

// 像键盘那样：每个键之前先交到这个键为止的落点。
std::string Type(const std::string& code, const std::string& touch) {
  api->clear_composition(session);
  size_t at = 0;
  for (size_t i = 0; i < code.size(); ++i) {
    if (!touch.empty()) {
      at = touch.find(';', at + (i > 0));
      api->set_property(session, "cyime_touch", touch.substr(0, at).c_str());
      if (at == std::string::npos) at = touch.size();
    }
    api->process_key(session, code[i], 0);
  }
  return List();
}
}  // namespace

int main(int argc, char** argv) {
  if (argc != 2 || !std::filesystem::create_directory(argv[1])) return 1;
  const auto root = std::filesystem::absolute(argv[1]);
  std::filesystem::create_directory(root / "user");
  std::ofstream(root / "default.yaml") << "config_version: '1'\nschema_list:\n  - schema: touch\n  - schema: nine\n";
  std::ofstream(root / "touch.schema.yaml") << R"(schema: {schema_id: touch, name: touch, version: '1'}
engine:
  processors: [speller, selector, express_editor]
  segmentors: [abc_segmentor, fallback_segmentor]
  translators: [script_translator]
  filters: [uniquifier]
speller: {alphabet: abcdefghijklmnopqrstuvwxyz}
translator:
  dictionary: letters
  enable_user_dict: false
  enable_correction: true
  cyime_neighbor_correction: true
)";
  std::ofstream(root / "nine.schema.yaml") << R"(schema: {schema_id: nine, name: nine, version: '1'}
engine:
  processors: [speller, selector, express_editor]
  segmentors: [abc_segmentor, fallback_segmentor]
  translators: [script_translator]
  filters: [uniquifier]
speller:
  alphabet: "23456789"
  algebra:
    - derive/[abc]/2/
    - derive/[def]/3/
    - derive/[ghi]/4/
    - derive/[mno]/6/
    - erase/[a-z]/
translator:
  dictionary: letters
  prism: nine
  enable_user_dict: false
  enable_correction: true
  cyime_neighbor_correction: true
  cyime_merged_key_neighbors: "2:35;3:26;4:57;5:2468;6:359;7:48;8:579;9:68"
  cyime_merged_neighbor_option: typing_correction
  cyime_transposition_correction: true
  cyime_touch_border: 2.5
  cyime_touch_border_on_pause: 4.5
  cyime_pause_edit_cost: 4.6
)";
  std::ofstream(root / "letters.dict.yaml") << R"(---
name: letters
version: '1'
sort: by_weight
use_preset_vocabulary: false
...

)" << "很\then\t1000\n汉\than\t300\n包\tbao\t500\n";
  api = rime_get_api();
  const auto shared = root.string(), user = (root / "user").string();
  RIME_STRUCT(RimeTraits, traits);
  traits.shared_data_dir = shared.c_str();
  traits.user_data_dir = user.c_str();
  traits.app_name = "rime.test";
  api->setup(&traits);
  api->initialize(&traits);
  if (api->start_maintenance(True)) api->join_maintenance_thread();
  session = api->create_session();
  if (!api->select_schema(session, "touch")) return 3;
  api->set_property(session, "cyime_neighbors", "a:se;s:ae;e:sa");
  Expect("没有落点", Type("hsn", ""), "很 汉");
  Expect("偏向 a", Type("hsn", "h;sa3e60;n"), "汉 很");
  Expect("偏向 e", Type("hsn", "h;se3a60;n"), "很 汉");
  Expect("隔壁键太远、不交", Type("hsn", "h;sa3;n"), "汉");
  Type("hsnb", "h;sa3e60;n;b");
  api->process_key(session, 0xff08, 0);  // BackSpace
  Expect("删掉最后一个字母", List(), "汉 很");
  api->set_property(session, "cyime_touch", "b;sa3e60;n");
  Expect("落点是别的字母的", Type("hsn", ""), "很 汉");
  Expect("打的读得通", Type("han", "h;ae1s70;n"), "汉 很");
  if (!api->select_schema(session, "nine")) return 3;
  api->set_property(session, "cyime_neighbors", "");
  api->set_property(session, "cyime_touch", "");
  Expect("九键，没有落点", Type("436", ""), "很");
  Expect("九键，按得端正", Type("436", "4,546,740;3,240,646;6,346"), "很");
  Expect("九键，按在 2、3 的缝边上", Type("436", "4;3,23,646;6"), "很 汉");
  Expect("九键，前一个键按在缝边上", Type("536", "5,48,246;3;6"), "很");
  Expect("九键，两个键打反不在这里纠", Type("463", "4;6,33;3,64"), "");
  const char* far = "4;3,234,646;6;4;3;6;4;3;6";
  Expect("九键，离得远一点、没停", Type("436436436", far), "很很很 很");
  rime::pausing = true;
  Expect("九键，停一下，离得远一点的不列词", Type("436436436", far), "很很很 很");
  Expect("九键，停一下，按在缝边上的照旧列", Type("436436436", "4;3,23,646;6;4;3;6;4;3;6"), "很很很 很 汉");
  rime::pausing = false;
  api->set_option(session, "typing_correction", True);
  Expect("九键，打字时纠错开着", Type("436", "4;3,240;6"), "很 汉");
  {
    std::unique_ptr<rime::Engine> engine(rime::Engine::Create());
    engine->ApplySchema(new rime::Schema("nine"));
    const auto translator = rime::New<rime::ScriptTranslator>(rime::Ticket(engine.get(), "translator"));
    // 音节按名字排：bao 0，han 1，hen 2。从 from 到 to 读得成 id 吗：照键读 = 键，漏、多、反 = 改，读不成 = 无。
    const auto reads = [&](const std::string& keys, size_t from, size_t to, rime::SyllableId id) -> std::string {
      std::string touch;
      for (const char key : keys) touch += (touch.empty() ? "" : ";") + std::string(1, key);
      engine->context()->set_property("cyime_touch", touch);
      engine->context()->set_input(keys);
      rime::SyllableGraph graph;
      if (!translator->BuildEditGraph(keys, &graph)) return "没建";
      const auto row = graph.edges.find(from);
      if (row == graph.edges.end() || !row->second.count(to) || !row->second.at(to).count(id)) return "无";
      const auto& edge = row->second.at(to).at(id);
      return edge.cyime_edit ? edge.is_correction && edge.cyime_touch_cost == 4.6 ? "改" : "代价不对" : "键";
    };
    rime::pausing = true;
    Expect("漏一个键", reads("43646436", 3, 5, 2), "改");
    Expect("漏一个键，旁边照键读", reads("43646436", 0, 3, 2), "键");
    Expect("多一个键", reads("4364436436", 3, 7, 2), "改");
    Expect("多一个键，照键读的短的还在", reads("4364366436", 3, 6, 2), "键");
    Expect("两个键打反", reads("436463436", 3, 6, 2), "改");
    Expect("最后多的一个键不算", reads("4364364364", 6, 10, 2), "无");
    // 很汉 = 436 426，中间两个键打反 = 434626；43 后面的 4、6 反了。
    const auto crossed = [&](const std::string& keys, rime::Code code, size_t from, size_t to) -> std::string {
      rime::Syllabifier syllabifier("'");
      rime::SyllableGraph typed, graph;
      auto* prism = translator->dict()->prism().get();
      syllabifier.BuildSyllableGraph(keys, *prism, &typed);
      if (!rime::T9CrossedGraph(keys, typed, prism, 4.6, &graph)) return "没有";
      static const char* parts[] = {"读不成", "整个", "前一半", "后一半"};
      return parts[rime::T9CrossedPart(graph, code, from, to)];
    };
    const auto code = [](std::initializer_list<rime::SyllableId> ids) { rime::Code c; for (auto id : ids) c.push_back(id); return c; };
    Expect("跨字打反，一个词跨过去", crossed("434626", code({2, 1}), 0, 6), "整个");
    Expect("跨字打反，前一个词", crossed("434626", code({2}), 0, 3), "前一半");
    Expect("跨字打反，后一个词", crossed("434626", code({1}), 3, 6), "后一半");
    Expect("跨字打反，后面换一个字", crossed("434626", code({2, 2}), 0, 6), "读不成");
    Expect("只用一半不算", crossed("4346436", code({2, 2}), 0, 6), "读不成");
    Expect("打对的没有这种读法", crossed("436426", code({2, 1}), 0, 6), "没有");
    rime::pausing = false;
    Expect("没停不找，读不到底", reads("436463436", 3, 6, 2), "没建");
  }
  api->destroy_session(session);
  api->finalize();
  return failures ? 2 : 0;
}
