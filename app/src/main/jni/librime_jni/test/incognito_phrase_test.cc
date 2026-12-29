// 五笔、仓颉自动造的词组：无痕里打的词不进去；造好的词组能随选词记录备份、恢复到另一台设备。argv[1]：还不存在的目录。
// 码表方案会把连着上屏的几个词造成词组存进用户词库（encode_commit_history）。无痕只在上屏那一刻不学，词还留在
// 提交历史里：关掉无痕后第一次上屏，以前会把它拼进词组。走完整的引擎：部署小码表、按键、选词。
#include "../portable_user_db.h"
#include <rime_api.h>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <string>

namespace {
RimeApi* api;
int failures = 0;

std::string Candidates(RimeSessionId session, const char* code) {
  api->clear_composition(session);
  api->set_input(session, code);
  std::string all;
  RimeCandidateListIterator it = {0};
  if (api->candidate_list_begin(session, &it)) {
    while (api->candidate_list_next(&it)) all += std::string(it.candidate.text) + " ";
    api->candidate_list_end(&it);
  }
  api->clear_composition(session);
  return all;
}

void Commit(RimeSessionId session, const char* code, const std::string& word) {
  api->clear_composition(session);
  api->set_input(session, code);
  api->select_candidate(session, 0);
  RIME_STRUCT(RimeCommit, commit);
  const bool got = api->get_commit(session, &commit);
  if (!got || word != commit.text) {
    std::printf("%s 没有上屏「%s」\n", code, word.c_str());
    ++failures;
  }
  if (got) api->free_commit(&commit);
}

void Expect(RimeSessionId session, const char* code, const char* phrase, bool wanted, const char* what) {
  const auto all = Candidates(session, code);
  const bool there = all.find(phrase) != std::string::npos;
  std::printf("%s：%s %s（%s）\n", what, phrase, there ? "有" : "没有", all.c_str());
  if (there != wanted) ++failures;
}
}  // namespace

int main(int argc, char** argv) {
  if (argc != 2 || !std::filesystem::create_directory(argv[1])) return 1;
  const auto root = std::filesystem::absolute(argv[1]);
  std::filesystem::create_directory(root / "user");
  std::filesystem::create_directory(root / "other");
  std::ofstream(root / "default.yaml") << "config_version: '1'\nschema_list:\n  - schema: tiny\n";
  std::ofstream(root / "tiny.schema.yaml") << R"(schema: {schema_id: tiny, name: tiny, version: '1'}
engine:
  processors: [speller, selector, express_editor]
  segmentors: [abc_segmentor, fallback_segmentor]
  translators: [table_translator]
speller: {alphabet: abcdefghijklmnopqrstuvwxyz}
translator:
  dictionary: tiny
  enable_user_dict: true
  enable_sentence: false
  enable_encoder: true
  encode_commit_history: true
  max_phrase_length: 4
)";
  std::ofstream(root / "tiny.dict.yaml") << R"(---
name: tiny
version: '1'
sort: by_weight
use_preset_vocabulary: false
columns: [text, code, weight]
encoder:
  rules:
    - {length_equal: 2, formula: "AaAbBaBb"}
...

)" << "砖\tdfny\t9\n鹅\ttrng\t9\n红\txaaa\t9\n花\tawxb\t9\n";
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
  if (!api->select_schema(session, "tiny")) return 3;

  api->set_option(session, "_cyime_incognito", True);
  Commit(session, "dfny", "砖");
  api->set_option(session, "_cyime_incognito", False);
  Commit(session, "trng", "鹅");
  Expect(session, "dftr", "砖鹅", false, "无痕里打砖，关掉后打鹅");

  Commit(session, "xaaa", "红");
  Commit(session, "awxb", "花");
  Expect(session, "xaaw", "红花", true, "平常连着打红、花");

  api->destroy_session(session);
  api->finalize();

  // 这种词组的编码前有 DEL enc US 标记，App 的 PortableUserDb.kt 按这个样子认；样子变了那边也要改。
  std::string text, again;
  const std::string row = "\n\x7f" "enc\x1f" "xaaw \t红花\tc=";
  if (!cyime::portable::Read(user, "tiny", "tiny", 1 << 20, &text) || text.find(row) == std::string::npos ||
      !cyime::portable::Merge((root / "other").string(), "tiny", text) ||
      !cyime::portable::Read((root / "other").string(), "tiny", "tiny", 1 << 20, &again) ||
      again.find(row) == std::string::npos) {
    std::printf("自动造的词组没能备份、恢复：\n%s\n%s\n", text.c_str(), again.c_str());
    ++failures;
  }
  std::ofstream(root / "snapshot.txt", std::ios::binary) << text;
  return failures ? 2 : 0;
}
