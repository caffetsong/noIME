// rest_of_keys.h: the words offered for part of the keys, by their own weight and how well the keys after them read.
#include "../../cyime_rime/rest_of_keys.h"

#include <cstdio>
#include <initializer_list>
#include <memory>

#include <rime/common.h>

using namespace rime;

static int failures = 0;
#define CHECK(x) do { if (!(x)) { std::printf("%s:%d: %s\n", __FILE__, __LINE__, #x); ++failures; } } while (0)

static DictEntryList Words(std::initializer_list<an<DictEntry>> words) {
  DictEntryList list;
  for (const auto& word : words) list.push_back(word);
  return list;
}

static an<DictEntry> Word(size_t syllables, double weight) {
  auto entry = New<DictEntry>();
  entry->code.resize(syllables);
  entry->weight = weight;
  return entry;
}

int main() {
  using Graph = map<int, map<int, DictEntryList>>;
  // Eight keys. 要 (3 keys) leaves keys that read as a common phrase; 丸子 (5 keys) leaves three no word reads as typed.
  Graph graph;
  graph[0][3] = Words({Word(1, -5.0)});
  graph[0][5] = Words({Word(2, -11.0), Word(2, -9.0)});
  graph[3][8] = Words({Word(2, -8.0)});
  graph[5][6] = Words({Word(1, -9.0)});
  cyime::WordSpans spans;
  cyime::AddWordSpans(graph, &spans);
  CHECK(spans[0][3] == -5.0 - cyime::kAloneCost);
  CHECK(spans[0][5] == -9.0);  // the likeliest of the words over the same keys, whatever their order
  const auto rest = cyime::RestOfKeys(spans, 8);
  CHECK(rest.size() == 9 && rest[8] == 0.0);
  CHECK(rest[3] == -8.0);
  CHECK(rest[5] < -17.0);  // three keys nothing reads to the end: charged by the key, not refused
  CHECK(rest[0] == -5.0 - cyime::kAloneCost - 8.0);
  const double yao = cyime::PieceScore(-5.0, 1, rest[3]), wanzi = cyime::PieceScore(-9.0, 2, rest[5]);
  CHECK(yao > wanzi);
  // Of two as good, the longer one: it saves a pick.
  CHECK(cyime::PieceScore(-9.0, 2, -4.0) > cyime::PieceScore(-9.0, 1, -4.0));

  auto& notes = cyime::RestOfKeysNotes::Shared();
  CHECK(!notes.wanted());
  notes.Open(true, "t9_pinyin");
  CHECK(notes.wanted() && !notes.Find("926"));
  notes.Put("926", {1.0});
  notes.Put("926", {2.0});
  CHECK(notes.Find("926") && notes.Find("926")->front() == 2.0);
  for (int i = 0; i < 200; ++i) notes.Put(std::to_string(1000 + i), {0.0});
  CHECK(!notes.Find("926") && notes.Find("1199") && !notes.Find("1000"));

  // A short-lived session of another scheme beside the keyboard's (the word lookup page): the keyboard's notes stay
  // wanted and kept, also after it is let go.
  notes.Open(false, "rime_ice");
  CHECK(notes.wanted() && notes.Find("1199"));
  notes.Close(false);
  CHECK(notes.wanted() && notes.Find("1199"));
  // One of the same scheme beside it: the notes stay (the same keys spell the same words); let go, still wanted.
  notes.Open(true, "t9_pinyin");
  CHECK(notes.wanted() && notes.Find("1199"));
  notes.Close(true);
  CHECK(notes.wanted());
  // The keyboard's let go, and one of other keys reads them: nothing of the last one stays.
  notes.Close(true);
  CHECK(!notes.wanted());
  notes.Open(true, "t9_other");
  CHECK(notes.wanted() && !notes.Find("1199"));
  notes.Close(true);
  CHECK(!notes.wanted());

  if (!failures) std::printf("ok\n");
  return failures ? 1 : 0;
}
