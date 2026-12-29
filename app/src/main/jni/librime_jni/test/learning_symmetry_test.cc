// Link with the host replay's rime-static and dependencies. Pass a fresh directory as argv[1].
// 2026-12-14 (his 吗 over 嘛): one commit changes only the committed word's own record, one reading's learned words go
// by long-run use, so picking wrong once and picking back once weigh the same and nothing else moves.
// 2026-12-19: UpdateEntry still changes the committed word alone; that the other words of the keys give way is the
// committer's call to YieldOthers (replayed on three layouts, see the learning gate).
#include <rime/dict/level_db.h>
#include <rime/dict/table.h>
#include <rime/dict/user_db.h>
#include <rime/dict/user_dictionary.h>
#include <learned_context.h>
#include <learned_evidence.h>
#include <cmath>
#include <filesystem>
#include <iostream>

using namespace rime;

static string First(UserDictionary& user) {
  UserDictEntryIterator it;
  user.LookupWords(&it, "ma", false, 0, nullptr);
  return it.exhausted() ? string() : it.Peek()->text;
}

int main(int argc, char** argv) {
  if (argc != 2 || !std::filesystem::create_directory(argv[1])) return 1;
  const auto root = rime::path(argv[1]);
  auto table = New<Table>(root / "test.table.bin");
  if (!table->Build({"ma", "mo"}, {}, 0) || !table->Save() || !table->Load()) return 2;
  auto db = New<LevelDb>(root / "test.userdb", "test", "userdb");
  UserDictionary user("test", db);
  user.Attach(table, nullptr);
  if (!user.Load()) return 3;
  auto entry = [](const string& text) { DictEntry e; e.text = text; e.code.assign({0}); return e; };
  auto row = [&](const string& text) { string v; db->Fetch("ma \t" + text, &v); return v; };
  // A habit of 40.
  for (int i = 0; i < 40; ++i) if (!user.UpdateEntry(entry("吗"), 1)) return 4;
  const string habit = row("吗");
  // A few picks of the other word leave the habit first and its record untouched (before: two picks cut it to 0.5).
  for (int i = 0; i < 3; ++i) if (!user.UpdateEntry(entry("嘛"), 1)) return 5;
  if (First(user) != "吗") { std::cerr << "3 picks of 嘛 passed 40 of 吗\n"; return 6; }
  if (row("吗") != habit) { std::cerr << "picking 嘛 changed 吗: " << row("吗") << "\n"; return 7; }
  // Taking the picks back restores the very same order.
  if (user.Unlearn("嘛", 3) != 3 || First(user) != "吗") return 8;
  // Equal use: the one used last leads; one more use of the other is enough to lead again.
  for (int i = 0; i < 3; ++i) if (!user.UpdateEntry(entry("妈"), 1)) return 9;
  for (int i = 0; i < 3; ++i) if (!user.UpdateEntry(entry("码"), 1)) return 10;
  UserDictEntryIterator it;
  user.LookupWords(&it, "ma", false, 0, nullptr);
  vector<string> order;
  for (; !it.exhausted(); it.Next()) order.push_back(it.Peek()->text);
  if (order.size() < 3 || order[0] != "吗" || order[1] != "码" || order[2] != "妈") return 11;
  if (!user.UpdateEntry(entry("妈"), 1)) return 12;
  it = UserDictEntryIterator();
  user.LookupWords(&it, "ma", false, 0, nullptr);
  order.clear();
  for (; !it.exhausted(); it.Next()) order.push_back(it.Peek()->text);
  if (order[1] != "妈" || order[2] != "码") return 13;
  // A row written before the long-run field reads its commits as long-run use.
  UserDbValue old("c=344 d=2.19 t=100");
  if (old.lee != -1.0 || old.LongEvidence(100) != 344.0) return 14;
  // It gives way by a twentieth to one other choice even when old: stored as of its own tick it may pass the most a
  // word can hold, and cut to that first it lost half at once (300 uses, 2,000 commits ago: 20 to 12).
  UserDbValue yielded = old;
  yielded.cee = cyime::EvidenceAfterChoice(old.Choices(2100), 1, false) / std::exp(-2000.0 / UserDbValue::kLongTicks);
  if (std::abs(yielded.Choices(2100) - old.Choices(2100) * cyime::kEvidenceKept) > 1e-6) return 30;
  UserDbValue packed(old.Pack());
  if (packed.Pack().find(" l=") != string::npos) return 15;  // not written until the entry is next updated
  // 2026-12-19 (learned_evidence.h, 5.): among the words of its own keys a word goes by the choices made on those
  // keys, of which the last twenty or so count. A count from before is read as that many picks in a row: bounded,
  // in the same order, and nothing stored is changed.
  UserDbValue few("c=3 d=1 t=100"), many("c=30 d=1 t=100");
  if (old.cee != -1.0 || !(old.Choices(100) > 19.99 && old.Choices(100) <= 20.0)) return 16;
  if (!(few.Choices(100) > 2.8 && few.Choices(100) < 3.0) || !(few.Choices(100) < many.Choices(100)) ||
      !(many.Choices(100) < old.Choices(100))) return 17;
  if (old.Pack().find(" r=") != string::npos) return 18;
  // A row the new rule wrote holds both: 40 picks are 40 of long-run use (the first pick of a new word is one pick,
  // it was two) and no more than 20 among the words of the keys.
  UserDbValue kept(row("吗"));
  if (row("吗").find(" r=") == string::npos || !(kept.cee > 17.0 && kept.cee <= 20.0)) return 19;
  if (!(kept.lee > 39.0 && kept.lee <= 40.0)) { std::cerr << "40 picks came to " << kept.lee << "\n"; return 20; }
  // 2026-12-23: one commit may save the same word twice (two parts with something else between them). What the first
  // step wrote is still in the transaction; read from the database it was the old value, and the first pick was lost.
  const int before = UserDbValue(row("吗")).commits;
  const auto tick = user.tick();
  if (!user.NewTransaction() || !user.UpdateEntry(entry("吗"), 1) || !user.UpdateEntry(entry("吗"), 1)) return 21;
  if (UserDbValue(row("吗")).commits != before + 2) return 22;
  if (!user.CommitPendingTransaction() || UserDbValue(row("吗")).commits != before + 2 || user.tick() != tick + 2) return 23;
  if (!user.NewTransaction() || !user.UpdateEntry(entry("吗"), 1) || !user.RevertRecentTransaction()) return 24;
  if (UserDbValue(row("吗")).commits != before + 2) return 25;  // taken back: nothing of it stays
  // 2026-12-23: a commit deleted right after it landed is taken back whole, the words inside it included, and a word it
  // was the first to teach leaves no record. The one that takes back is another object on the same database.
  UserDictionary other("test", db);
  other.Attach(table, nullptr);
  if (!other.Load()) return 31;
  const string ma = row("吗"), mo = row("妈");
  if (!user.NewTransaction()) return 32;
  user.NoteCommit("吗");
  if (!user.UpdateEntry(entry("妈"), 0) || !user.UpdateEntry(entry("骂"), 0) || !user.UpdateEntry(entry("吗"), 1) ||
      !user.CommitPendingTransaction()) return 33;
  if (row("吗") == ma || row("妈") == mo || row("骂").empty()) return 34;
  if (other.Unlearn("吗", 1) != 1 || row("吗") != ma || row("妈") != mo || !row("骂").empty()) return 35;
  // Not twice for one commit: a second time counts one pick back the plain way.
  if (other.Unlearn("吗", 1) != 1 || UserDbValue(row("吗")).commits != UserDbValue(ma).commits - 1) return 36;
  // What was written since stays: here 妈 was picked after the commit that is taken back.
  if (!user.NewTransaction()) return 37;
  user.NoteCommit("吗");
  if (!user.UpdateEntry(entry("妈"), 0) || !user.UpdateEntry(entry("吗"), 1) || !user.NewTransaction()) return 38;
  user.NoteCommit("妈");
  if (!user.UpdateEntry(entry("妈"), 1) || !user.CommitPendingTransaction()) return 39;
  const string later = row("妈");
  if (other.Unlearn("吗", 1) != 1 || row("妈") != later || UserDbValue(row("吗")).commits != UserDbValue(ma).commits - 1) return 40;
  // Words taught outside a commit (an import) are never part of one.
  if (!user.NewTransaction()) return 41;
  user.NoteCommit("吗");
  if (!user.UpdateEntry(entry("吗"), 1) || !user.CommitPendingTransaction() || !user.UpdateEntry(entry("马"), 5)) return 42;
  const string taught = row("马");
  if (other.Unlearn("吗", 1) != 1 || row("马") != taught) return 43;
  // Nor when the commit is still open (Rime writes it on the next key) and another object teaches: the word is not in
  // the commit's record, and taking the commit back leaves what was taught.
  if (!user.NewTransaction()) return 44;
  user.NoteCommit("吗");
  if (!user.UpdateEntry(entry("吗"), 1) || !other.UpdateEntry(entry("马"), 1)) return 45;
  const int horses = UserDbValue(row("马")).commits;
  if (other.Unlearn("吗", 1) != 1 || UserDbValue(row("马")).commits != horses || !other.CommitPendingTransaction()) return 46;
  if (other.Unlearn("马", 1) != 1 || UserDbValue(row("马")).commits != horses - 1) return 47;
  // A commit Rime itself took back leaves no record: the pick before it is not taken for it.
  if (!user.NewTransaction()) return 48;
  user.NoteCommit("新吗");
  if (!user.UpdateEntry(entry("新吗"), 1) || !user.RevertRecentTransaction()) return 49;
  if (!row("新吗").empty() || other.Unlearn("新吗", 1) != 0) return 50;
  // A field that cannot be read is as if it were not there; the word stays.
  UserDbValue odd("c=3 d=1 t=100 l=3 r=1e-310");
  if (odd.commits != 3 || odd.lee != 3.0 || !(odd.Choices(100) >= 0)) return 26;
  UserDbValue broken;
  if (!broken.Unpack("c=3 d=1 t=100 l=3 r=x") || broken.commits != 3 || broken.cee != -1.0) return 27;
  // 2026-12-23: what stands before the cursor is somebody else's text until it was typed here with learning on: its
  // characters name no place. What was committed is remembered for every dictionary open on the database.
  user.set_context_learning(true);
  other.set_context_learning(true);
  const string unknown(1, cyime::kUnknownBefore);
  if (user.TypedHere("密语") != unknown || user.TypedHere("好的，") != "好的，") return 51;
  user.LearnContext(user.TypedHere("密语"), "吗", 1.0);
  user.EndContextCommit("吗");
  if (!user.learned_context()->empty()) return 52;
  if (other.TypedHere("密语吗") != unknown + "吗") return 53;
  user.LearnContext("", "密语", 1.0);
  user.EndContextCommit("密语");
  if (other.TypedHere("密语") != "密语") return 54;
  // 2026-12-23: a word deleted here does not come back after the characters a backup has it at; the others there do.
  if (!user.UpdateEntry(entry("骂"), 1) || !user.UpdateEntry(entry("骂"), -1)) return 55;
  if (UserDbValue(row("骂")).commits >= 0) return 56;
  {
    UserDbMerger merger(db.get());
    if (!merger.MetaPut("/x/1妈", "5\x1f骂\x1f""3\x1f吗\x1f""2")) return 57;
  }
  string place;
  if (!db->MetaFetch("/x/1妈", &place) || place.find("吗") == string::npos || place.find("骂") != string::npos) return 58;
  std::cout << "learning symmetry checks passed\n";
  return 0;
}
