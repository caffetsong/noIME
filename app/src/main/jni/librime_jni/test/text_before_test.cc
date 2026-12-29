// 先选了前半句以后，剩下的编码接着谁读（librime-t9/src/text_before.h）。
#include <cstdio>

#include <rime/candidate.h>
#include <rime/composition.h>
#include <rime/context.h>
#include <rime/menu.h>
#include <rime/translation.h>

#include "text_before.h"

using namespace rime;

static int failures = 0;
static void Check(bool ok, const char* what) {
  std::printf("%s %s\n", ok ? "OK  " : "FAIL", what);
  if (!ok) ++failures;
}

static Segment Part(size_t start, size_t end, const char* text, Segment::Status status) {
  Segment part(start, end);
  part.status = status;
  part.menu = New<Menu>();
  part.menu->AddTranslation(New<UniqueTranslation>(New<SimpleCandidate>("phrase", start, end, text)));
  part.menu->Prepare(1);
  return part;
}

static void Set(Context* context, const vector<Segment>& parts) {
  Composition composition;
  for (const auto& part : parts) composition.push_back(part);
  context->set_composition(std::move(composition));
}

int main() {
  using cyime::kNoRest;
  using cyime::RestStart;
  using cyime::TextBefore;
  Context context;
  context.set_input("womenquchifan");
  const auto open = Part(5, 13, "去吃饭", Segment::kGuess);

  Set(&context, {Part(0, 13, "我们去吃饭", Segment::kGuess)});
  Check(RestStart(context.composition()) == 0, "nothing picked: the rest is the whole input");
  Check(TextBefore(&context).empty(), "nothing picked, text not known: still not known");
  context.set_property("cyime_left_context", "\x1e好的，");
  Check(TextBefore(&context) == "\x1e好的，", "nothing picked: the text the app reports");

  Set(&context, {Part(0, 5, "我们", Segment::kSelected), open});
  Check(RestStart(context.composition()) == 5, "one part picked: the rest starts after it");
  Check(TextBefore(&context) == "\x1e好的，我们", "one part picked: read on from it");
  context.set_property("cyime_left_context", "");
  Check(TextBefore(&context) == "\x1e我们", "text not known: the word picked is");

  Set(&context, {Part(0, 2, "我", Segment::kConfirmed), Part(2, 5, "们", Segment::kSelected), open});
  Check(RestStart(context.composition()) == 5 && TextBefore(&context) == "\x1e我们", "two parts picked");

  Set(&context, {Part(0, 2, "我", Segment::kGuess), open});
  Check(RestStart(context.composition()) == kNoRest && TextBefore(&context).empty(), "a part before still open");
  Set(&context, {Part(0, 5, "我们", Segment::kSelected), Part(6, 13, "去吃饭", Segment::kGuess)});
  Check(RestStart(context.composition()) == kNoRest, "letters between that nothing covers");
  Set(&context, {Part(0, 13, "我们去吃饭", Segment::kSelected)});
  Check(RestStart(context.composition()) == kNoRest, "all picked: nothing left");
  Set(&context, {});
  Check(RestStart(context.composition()) == kNoRest, "nothing typed");
  std::printf(failures ? "FAILED %d\n" : "PASSED\n", failures);
  return failures ? 1 : 0;
}
