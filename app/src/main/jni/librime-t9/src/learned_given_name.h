#ifndef CYIME_LEARNED_GIVEN_NAME_H_
#define CYIME_LEARNED_GIVEN_NAME_H_

// Who has typed 张心怡 calls her 心怡 (2026-12-25): a whole commit that is a surname and a given name of the table
// (person_names.h) counts as a use of the given name too, as the words inside a sentence do (0.1 of a pick): the
// given name was not picked on its own keys, and a whole pick each time put 建国 over 见过, 世杰 over 世界 for somebody
// who had only ever typed 王建国, 张世杰. Before, 心怡 alone was as far down as on a new install. Of two characters only: one alone is an
// ordinary character. Forms of address (老师, 总) are words everybody says and are left out.
// Called inside the transaction of the commit, so that taking the commit back (UserDictionary::Unlearn) takes this back.
#include <cstddef>

#include "person_names.h"

namespace cyime {

// `whole`: what was committed (text, code of one syllable a character). Returns whether a given name was counted.
template <class Dictionary, class Entry>
bool LearnGivenName(Dictionary* dictionary, const Entry& whole) {
  const auto names = PersonNames::Shared();
  if (!dictionary || !names || !whole.custom_code.empty()) return false;
  const std::string given = names->PersonIn(whole.text);
  if (given.size() != 6 || whole.code.size() * 3 != whole.text.size()) return false;
  Entry part;
  part.text = given;
  part.code.assign(whole.code.end() - 2, whole.code.end());
  return dictionary->UpdateEntry(part, 0);
}

}  // namespace cyime

#endif  // CYIME_LEARNED_GIVEN_NAME_H_
