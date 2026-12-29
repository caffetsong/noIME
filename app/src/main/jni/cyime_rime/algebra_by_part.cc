#include "algebra_by_part.h"

namespace cyime {

using rime::Script;
using rime::Spelling;
using rime::SpellingProperties;
using rime::map;
using rime::string;
using rime::vector;

namespace {

vector<string> Split(const string& text, const string& delimiter) {
  vector<string> parts;
  size_t start = 0;
  for (;;) {
    const size_t end = text.find(delimiter, start);
    parts.push_back(text.substr(start, end == string::npos ? end : end - start));
    if (end == string::npos)
      return parts;
    start = end + delimiter.length();
  }
}

}  // namespace

bool ApplyAlgebraByPart(rime::Projection& projection, const std::set<string>& syllables,
                        const string& delimiter, Script* script) {
  script->clear();
  if (delimiter.empty())
    return false;
  Script parts;
  for (const auto& syllable : syllables) {
    for (const auto& part : Split(syllable, delimiter)) {
      if (!part.empty())
        parts.AddSyllable(part);
    }
  }
  if (!projection.Apply(&parts))
    return false;
  // reading -> how it can be typed
  map<string, vector<Spelling>> spellings;
  for (const auto& entry : parts) {
    for (const Spelling& reading : entry.second) {
      Spelling typed(entry.first);
      typed.properties = reading.properties;
      spellings[reading.str].push_back(typed);
    }
  }
  for (const auto& syllable : syllables) {
    vector<Spelling> joined(1);
    for (const auto& part : Split(syllable, delimiter)) {
      if (part.empty())
        continue;
      vector<Spelling> longer;
      for (const Spelling& typed : spellings[part]) {
        for (const Spelling& prefix : joined) {
          longer.push_back(prefix);
          longer.back().str += typed.str;
          longer.back().properties.Compose(typed.properties);
        }
      }
      joined.swap(longer);  // empty when the rules erased this reading: the syllable cannot be typed
    }
    for (const Spelling& typed : joined) {
      if (!typed.str.empty())
        script->Merge(typed.str, typed.properties, {Spelling(syllable)});
    }
  }
  return true;
}

}  // namespace cyime
