#pragma once

#include <rime/algo/algebra.h>
#include <rime/algo/spelling.h>
#include <rime/common.h>

#include <set>

namespace cyime {

// Spell syllables that are several readings joined by a delimiter (ri'fei in the radical dictionary).
// The schema's speller/algebra is applied once to each distinct reading, and each syllable is spelled by
// joining the spellings of its readings, in every combination, without the delimiter.
// Running the rules on the joined strings instead costs rules x syllables regular expressions: 66 rules on
// 59k syllables took about 4 s per schema on a desktop and several times that on a tablet's background cores.
// Returns false, with the script empty, when the rules change nothing or fail, like Projection::Apply.
bool ApplyAlgebraByPart(rime::Projection& projection, const std::set<rime::string>& syllables,
                        const rime::string& delimiter, rime::Script* script);

}  // namespace cyime
