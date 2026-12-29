// 一个字母连着按（#1246）：hhhhh 出「哈哈哈哈哈」，不拼凑成「还好还好哈」。argv[1]：还不存在的目录。
// - 用哪几个字写在方案的 translator/cyime_repeated_letters 里，按几下出几个；
// - 选过一次的下次排第一，别的还在；不到五下、夹着别的字母、表里没有的字母照旧；
// - 不写这张表的方案照旧。走完整的引擎：部署小词库、按键、看候选。
#include <rime_api.h>
#include <algorithm>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace {
RimeApi* api;
int failures = 0;

std::vector<std::string> Type(RimeSessionId session, const std::string& code) {
  api->clear_composition(session);
  for (const char key : code) api->process_key(session, key, 0);
  std::vector<std::string> all;
  RimeCandidateListIterator it = {0};
  if (api->candidate_list_begin(session, &it)) {
    while (all.size() < 50 && api->candidate_list_next(&it)) all.push_back(it.candidate.text);
    api->candidate_list_end(&it);
  }
  return all;
}

std::string Times(const std::string& character, size_t times) {
  std::string text;
  while (times--) text += character;
  return text;
}

void Check(bool ok, const std::string& what, const std::vector<std::string>& all) {
  std::printf("%s %s：", ok ? "对" : "错", what.c_str());
  for (size_t i = 0; i < std::min<size_t>(6, all.size()); ++i) std::printf(" %s", all[i].c_str());
  std::printf("\n");
  if (!ok) ++failures;
}

bool Leads(const std::vector<std::string>& all, const std::vector<std::string>& wanted) {
  return all.size() >= wanted.size() && std::equal(wanted.begin(), wanted.end(), all.begin());
}

void Pick(RimeSessionId session, const std::string& code, const std::string& word) {
  const auto all = Type(session, code);
  const auto at = std::find(all.begin(), all.end(), word);
  RIME_STRUCT(RimeCommit, commit);
  const bool got = at != all.end() && api->select_candidate(session, at - all.begin()) && api->get_commit(session, &commit);
  Check(got && word == commit.text, "上屏 " + word, all);
  if (got) api->free_commit(&commit);
}

void Schema(const std::filesystem::path& root, const std::string& id, const char* extra) {
  std::ofstream(root / (id + ".schema.yaml")) << "schema: {schema_id: " << id << ", name: " << id << R"(, version: '1'}
engine:
  processors: [speller, selector, express_editor]
  segmentors: [abc_segmentor, fallback_segmentor]
  translators: [script_translator]
  filters: [uniquifier]
speller:
  alphabet: abcdefghijklmnopqrstuvwxyz
  algebra: ['abbrev/^([a-z]).+$/$1/']
translator:
  dictionary: words
  enable_user_dict: true
)" << extra;
}
}  // namespace

int main(int argc, char** argv) {
  if (argc != 2 || !std::filesystem::create_directory(argv[1])) return 1;
  const auto root = std::filesystem::absolute(argv[1]);
  std::filesystem::create_directory(root / "user");
  std::ofstream(root / "default.yaml") << "config_version: '1'\nschema_list:\n  - schema: many\n  - schema: plain\n";
  Schema(root, "many", "  cyime_repeated_letters:\n    h: 哈 ha 嘿 hei 呵 he\n    a: 啊 a\n");
  Schema(root, "plain", "  user_dict: plain\n");
  std::ofstream(root / "words.dict.yaml") << R"(---
name: words
version: '1'
sort: by_weight
use_preset_vocabulary: false
...

)" << "还\thai\t9000\n好\thao\t9000\n哈\tha\t500\n还好\thai hao\t90000\n好好好\thao hao hao\t20\n"
      "哈哈哈\tha ha ha\t900\n哈哈哈哈\tha ha ha ha\t300\n嘿嘿嘿\thei hei hei\t400\n呵呵呵\the he he\t200\n"
      "啊\ta\t500\n啊啊啊\ta a a\t100\n学\txue\t900\n学习\txue xi\t900\n习\txi\t900\n";
  api = rime_get_api();
  const auto shared = root.string(), user = (root / "user").string();
  RIME_STRUCT(RimeTraits, traits);
  traits.shared_data_dir = shared.c_str();
  traits.user_data_dir = user.c_str();
  traits.app_name = "rime.test";
  api->setup(&traits);
  api->initialize(&traits);
  if (api->start_maintenance(True)) api->join_maintenance_thread();
  const auto session = api->create_session();

  if (!api->select_schema(session, "plain")) return 3;
  const auto plain5 = Type(session, "hhhhh"), plain4 = Type(session, "hhhh"), plain_x = Type(session, "xxxxx"),
             plain_mixed = Type(session, "hhhhhx");
  Check(!plain5.empty() && plain5[0] != "哈哈哈哈哈", "没开时 hhhhh 照旧", plain5);

  if (!api->select_schema(session, "many")) return 3;
  Check(Type(session, "hhhh") == plain4, "四下照旧", Type(session, "hhhh"));
  Check(Type(session, "xxxxx") == plain_x, "表里没有的字母照旧", Type(session, "xxxxx"));
  Check(Type(session, "hhhhhx") == plain_mixed, "后面跟着别的字母照旧", Type(session, "hhhhhx"));
  for (const size_t times : {5, 7, 24}) {
    const auto all = Type(session, std::string(times, 'h'));
    Check(Leads(all, {Times("哈", times), Times("嘿", times), Times("呵", times)}) &&
              std::find(all.begin(), all.end(), Times("好", times)) == all.end(),
          "h 按 " + std::to_string(times) + " 下", all);
  }
  Check(Leads(Type(session, "aaaaa"), {"啊啊啊啊啊"}), "元音 aaaaa", Type(session, "aaaaa"));

  // 选过的在前，后选的更前，别的还在，每个只出一次；中间打过更长的，也不挡在它们之间。
  Pick(session, "hhhhh", "呵呵呵呵呵");
  auto all = Type(session, "hhhhh");
  Check(Leads(all, {"呵呵呵呵呵", "哈哈哈哈哈", "嘿嘿嘿嘿嘿"}) && std::count(all.begin(), all.end(), "呵呵呵呵呵") == 1,
        "选过一次的在前", all);
  Check(Leads(Type(session, "hhhhhh"), {"哈哈哈哈哈哈"}), "只记那个长度", Type(session, "hhhhhh"));
  Pick(session, "hhhhhhhh", Times("哈", 8));
  Pick(session, "hhhhh", "嘿嘿嘿嘿嘿");
  all = Type(session, "hhhhh");
  Check(Leads(all, {"嘿嘿嘿嘿嘿", "呵呵呵呵呵", "哈哈哈哈哈"}), "选过两种，都在没选过的前面", all);

  api->destroy_session(session);
  api->finalize();
  return failures ? 2 : 0;
}
