// The text right before the letters being read: what the app reports before the composition (the
// cyime_left_context property, "\x1e" + text; empty: not known) and the words picked so far for the letters before
// them. A sentence put right word by word is read on from the words picked, like the same words committed one by one.
//
// Nine keys have nothing to add: the app hands every partial choice over with the property and the input holds only
// the digits left.
//
// Header only; the same reading of the composition as ScriptTranslator::LearnedBefore.
#ifndef CYIME_TEXT_BEFORE_H_
#define CYIME_TEXT_BEFORE_H_

#include <string>

#include <rime/candidate.h>
#include <rime/composition.h>
#include <rime/context.h>

#include "number_before.h"

namespace cyime {

// The part of the input not picked yet starts here: after the last of the words picked in a row from the start.
// kNone: the composition is not of that kind (a part in the middle still open, nothing picked but not one part).
constexpr size_t kNoRest = static_cast<size_t>(-1);
inline size_t RestStart(const rime::Composition& composition) {
  if (composition.empty() || composition.back().status >= rime::Segment::kSelected) return kNoRest;
  size_t at = 0;
  for (size_t i = 0; i + 1 < composition.size(); ++i) {
    const auto& part = composition[i];
    if (part.status < rime::Segment::kSelected || part.start != at || !part.GetSelectedCandidate()) return kNoRest;
    at = part.end;
  }
  return composition.back().start == at ? at : kNoRest;
}

// The words are taken as the dictionary has them (我们, not the 我們 traditional output shows): so the models read them
// and so a commit counts them.
inline std::string TextBefore(const rime::Context* context) {
  std::string text = context->get_property("cyime_left_context");
  std::string picked;
  for (const auto& part : context->composition()) {
    if (part.status < rime::Segment::kSelected) break;
    if (const auto word = part.GetSelectedCandidate()) picked += rime::Candidate::GetGenuineCandidate(word)->text();
  }
  if (picked.empty()) return text;
  return (text.empty() ? std::string("\x1e") : text) + picked;
}

// The same for the models, its numbers as they are said (number_before.h). What was typed here is counted by the text as it
// stands (learned_context.h), so TextBefore stays as it is.
inline std::string TextRead(const rime::Context* context) { return ReadNumbers(TextBefore(context)); }

}  // namespace cyime

#endif  // CYIME_TEXT_BEFORE_H_
