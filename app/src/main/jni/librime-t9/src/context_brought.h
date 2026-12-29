// What was typed before typing counted a word by the characters before it (2026-12-21, 待办 A144).
//
// learned_context.h counts from the day it is installed. The app has kept, since 12-02, which word was committed
// after which (the association's TypedPhraseTable, up to 30,000 rows), and until now only the association read it
// (用户 12-21「我联想里面有9万条…学了十万条 还是巨他妈笨 没用 无效学习」). That record is counted at the same
// places once, by the engine's learnContext (librime_jni/rime_jni.cc). The record does not tell a word picked by
// hand from one taken as offered, so each time counts as offered (kAccepted). Nor does it tell when: the words of a
// place share it as often as each was typed (LearnedContext::Bring).
//
// Simulated typing, nine keys, four held-out sources: 500 sentences of history each typed without places while the
// record is kept as the app keeps it (about 1,500 rows a source), then 8,270 phrases; first choices against no
// places: places starting empty won 31 and lost 4; with the record counted 43 and 7 (at 0.3 a time 45 and 8, at 1
// 47 and 8: no better than the noise, so the cautious one); with places kept all along 62 and 11.
//
// The record can hold several times kContextPlaces. Rows come most typed first, and a row is left out when the
// places it would open pass kContextBrought: counted whole, the places kept would be whichever rows came last and
// what typing itself counted before would be dropped for them.
//
// Header only; tested in test/learned_context_test.cc.
#ifndef CYIME_CONTEXT_BROUGHT_H_
#define CYIME_CONTEXT_BROUGHT_H_

#include <cstddef>
#include <string>

#include "learned_context.h"

namespace cyime {

// Places that what was typed before may open: half, so that as many again are typed from then on before the first
// is dropped.
constexpr size_t kContextBrought = kContextPlaces / 2;

// How many places a word typed after `before` would open (0 to 2).
inline size_t ContextOpens(const LearnedContext& places, const std::string& before) {
  size_t opens = 0;
  for (int level = 1; level <= 2; ++level) {
    const std::string key = LearnedContext::Key(before, level);
    if (!key.empty() && !places.Find(key)) ++opens;
  }
  return opens;
}

// Whether a row of the record after `before` is counted: at places open already always, at new ones up to the half.
inline bool ContextBrings(const LearnedContext& places, const std::string& before) {
  const size_t opens = ContextOpens(places, before);
  return !opens || places.size() + opens <= kContextBrought;
}

}  // namespace cyime

#endif  // CYIME_CONTEXT_BROUGHT_H_
