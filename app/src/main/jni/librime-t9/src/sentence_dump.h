#ifndef CYIME_SENTENCE_DUMP_H_
#define CYIME_SENTENCE_DUMP_H_
// Host replay only (CYIME_T9_WORK_COUNTERS): with CYIME_SENTENCE_DUMP=<file>, the pause refinement appends every whole
// sentence it chose among, one row each, so weights can be compared offline (tools/ime_lab/public_eval/pool.py).
// input, number, word model score, ln P(sentence end), sentence model score, text, words separated by spaces.
// Android builds do not define CYIME_T9_WORK_COUNTERS and compile none of this.
#if defined(CYIME_T9_WORK_COUNTERS)
#include <cstdio>
#include <cstdlib>
#include <string>
namespace rime {
inline std::FILE* T9SentenceDump() {
  static std::FILE* file = [] {
    const char* name = std::getenv("CYIME_SENTENCE_DUMP");
    return name && *name ? std::fopen(name, "a") : nullptr;
  }();
  return file;
}
template <class Sentence>
void T9DumpSentence(const std::string& input, size_t number, double weight, double end, double neural,
                    const Sentence& sentence) {
  std::FILE* file = T9SentenceDump();
  if (!file) return;
  std::string words;
  for (const auto& part : sentence.components()) words += (words.empty() ? "" : " ") + part.text;
  std::fprintf(file, "%s\t%zu\t%.4f\t%.4f\t%.4f\t%s\t%s\n", input.c_str(), number, weight, end, neural,
               sentence.text().c_str(), words.c_str());
  std::fflush(file);
}
}  // namespace rime
#define T9_SENTENCE_DUMPED (::rime::T9SentenceDump() != nullptr)
#else
#define T9_SENTENCE_DUMPED false
#endif
#endif
