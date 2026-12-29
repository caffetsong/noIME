// Pass a fresh directory as argv[1]. 2026-12-25 (learned_given_name.h): a full name picked counts as a use of the
// given name, never as a pick on its own keys; taking the commit back takes both; forms of address, single characters and ordinary words teach nothing.
#include <rime/dict/level_db.h>
#include <rime/dict/table.h>
#include <rime/dict/user_db.h>
#include <rime/dict/user_dictionary.h>
#include <learned_given_name.h>
#include <filesystem>
#include <fstream>
#include <iostream>

using namespace rime;

int main(int argc, char** argv) {
  if (argc != 2 || !std::filesystem::create_directory(argv[1])) return 1;
  const auto root = rime::path(argv[1]);
  auto table = New<Table>(root / "test.table.bin");
  if (!table->Build({"hao", "lao", "li", "ran", "shi"}, {}, 0) || !table->Save() || !table->Load()) return 2;
  auto db = New<LevelDb>(root / "test.userdb", "test", "userdb");
  UserDictionary user("test", db);
  user.Attach(table, nullptr);
  if (!user.Load()) return 3;
  auto entry = [](const string& text, std::initializer_list<SyllableId> code) {
    DictEntry e;
    e.text = text;
    for (const auto id : code) e.code.push_back(id);
    return e;
  };
  auto commits = [&](const string& key) { string v; return db->Fetch(key, &v) ? UserDbValue(v).commits : 0; };
  const DictEntry name = entry("李浩然", {2, 0, 3});
  if (cyime::LearnGivenName(&user, name)) return 4;  // no table: nothing is a name

  std::ofstream(root / "names.txt") << "S\t李\t7\nG\t浩然\t8\nG\t浩\t25\nT\t老师\t2400\n";
  auto names = std::make_shared<cyime::PersonNames>();
  if (!names->Load((root / "names.txt").string(), [](const string& text) { return text == "李" ? 7 : -1; },
                   [](int32_t) { return -7.0; })) return 5;
  cyime::PersonNames::Share(names);
  if (names->PersonIn("李浩然") != "浩然" || !names->PersonIn("李老师").empty() || !names->PersonIn("浩然").empty()) return 6;

  if (!user.NewTransaction()) return 7;
  user.NoteCommit(name.text);
  if (!user.UpdateEntry(name, 1) || !cyime::LearnGivenName(&user, name) || !user.CommitPendingTransaction()) return 8;
  if (commits("li hao ran \t李浩然") != 1 || commits("hao ran \t浩然") != 0) return 9;
  string used;
  if (!db->Fetch("hao ran \t浩然", &used) || !(UserDbValue(used).lee > 0.05 && UserDbValue(used).lee < 0.2)) return 17;
  // 「删掉刚打的词不学习」 takes the whole commit back.
  if (user.Unlearn(name.text, 1) != 1 || commits("li hao ran \t李浩然") != 0 || db->Fetch("hao ran \t浩然", &used)) return 10;

  if (cyime::LearnGivenName(&user, entry("李老师", {2, 1, 4}))) return 11;
  if (cyime::LearnGivenName(&user, entry("李浩", {2, 0}))) return 12;
  if (cyime::LearnGivenName(&user, entry("浩然", {0, 3}))) return 13;
  if (cyime::LearnGivenName(&user, entry("李浩然", {2, 0}))) return 14;  // a code of another length
  DictEntry spelled = name;
  spelled.custom_code = "li hao ran ";
  if (cyime::LearnGivenName(&user, spelled)) return 15;
  if (cyime::LearnGivenName(static_cast<UserDictionary*>(nullptr), name)) return 16;
  std::cout << "given name checks passed\n";
  return 0;
}
