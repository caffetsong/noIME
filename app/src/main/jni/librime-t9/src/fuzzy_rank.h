#ifndef CYIME_FUZZY_RANK_H_
#define CYIME_FUZZY_RANK_H_
// 模糊音 (2026-12-25): what a word or a sentence read through a fuzzy spelling needs to go before one that reads the letters
// as typed. The word typed right goes first, but somebody who turned 模糊音 on because zh and z sound alike to them types
// the wrong one often, and the letters nearly always still read as something: 自导 stood before 知道 (zidao), 民田 before
// 明天 (mintian), 粗去 before 出去 (cuqu), however often 知道 was picked. Only where the user turned 模糊音 on
// (translator/cyime_user_fuzzy): the schemas have fuzz/ rules of their own (14 keys: DO is 都 with the u left out).
#include <cstddef>
#include <string>

namespace cyime {

// 了 and 呢 are typed by heart whatever n and l sound like to the user, and end the same sentences: with n/l on, one in fifty
// sentences typed right that end in 呢 came out with 了. A fuzzy spelling is hardly ever why one of them fits the letters.
inline bool TypedByHeart(const std::string& text) {
  return text.find("了") != std::string::npos || text.find("呢") != std::string::npos;
}

// Two dictionary words of the same letters, `fuzzy` ahead of `typed` by its weight (ln of its frequency, picks included).
// It stays ahead when the typed one is a thousand times as rare, or twenty times when the user has typed the first before
// and never the other. Two words in use (素质 / 数字) and single characters (呢 / 了) keep the one typed right first.
inline bool FuzzyWordLeads(size_t characters, double fuzzy, bool fuzzy_learned, double typed, bool typed_learned) {
  constexpr double kUnheardOf = 6.9, kTaught = 3.0;  // ln 1000, ln 20
  return characters >= 2 && !typed_learned && fuzzy - typed >= (fuzzy_learned ? kTaught : kUnheardOf);
}

// A piece put together from the typed letters (粗去, 桑班, 为森么; `made`, the weight of the sentence) against a dictionary
// word read through a fuzzy spelling: there is no word of these letters to protect. A second word in a sentence costs it
// about 14 besides its own weight, so 20 is a gap of ln 400 between 出去 and 粗 with 去. Four characters and more are weighed
// after the pause (t9_sentence_rescore.cc): 提供租车 is no slip for 提供注册.
inline bool FuzzyWordLeadsPiece(size_t characters, const std::string& text, double fuzzy, double made) {
  constexpr double kPutTogether = 20.0;
  return (characters == 2 || characters == 3) && !TypedByHeart(text) && fuzzy - made >= kPutTogether;
}

// What a word or a short piece pays when the sentence model weighs the words of a pause (RefineWordChoice), ln units.
// Pieces of public dialogue of two to four characters after their text (build_piece_set.py, `tune` half, 1778, 26 keys),
// typed by somebody without zh ch sh ing eng: first choice right 1144 before, 1363, 1356, 1346, 1327 with a cost of 2, 4,
// 6, 8; typed right 1481, then 1479, 1481, 1482, 1482. One typed before pays what FuzzyWordLeads asks of it, or it would
// lead while the keys arrive and fall back at the pause.
inline double FuzzyWordCost(const std::string& text, bool learned) { return TypedByHeart(text) ? 11.0 : learned ? 3.0 : 5.0; }

}  // namespace cyime

#endif  // CYIME_FUZZY_RANK_H_
