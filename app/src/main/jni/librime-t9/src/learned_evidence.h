#pragma once
// CyIME (2026-12-14, P0 "学了以后越打越差"): what a learned word weighs.
//
// Before, a learned word had a weight of its own (librime's formula_p: commit share plus a recency term) that was
// never on the dictionary's scale, and three rules stood in for the comparison the two scales could not make: a
// learned word took the dictionary word's place in the sentence graph (ScriptTranslation::EnrollEntries), came before
// every dictionary word of the same letters (PrepareCandidate), and kept its sentence away from the sentence model
// (T9RescoreSentences kv_ok). With his own user dictionary the 650 public chat sentences lost 37 first choices on 26
// keys (544 -> 507): 的 weighed -3.70 as a learned word against -0.34 in the dictionary, and 是 -5.14 against -1.33.
//
// Now the picks are evidence added to the dictionary's own estimate, in the dictionary's units. evidence is the
// word's long-run use (UserDbValue::LongEvidence: each pick 1, fading by e every 4,000 commits; since 2026-12-19 the
// words of one set of keys go by the choices made on those keys instead, 5. below). A pick says two things, and
// each is counted where it applies:
//
// 1. "These letters, typed alone, were this word." Among the words of the same letters the dictionary's shares are
//    worth `code_prior` commits (t9/learned_code_prior) and each pick adds one:
//      P(word | letters) = (code_prior * P_dictionary(word) / Z + evidence) / (code_prior + all evidence)
//    with Z the dictionary's sum over the words of these letters; in the dictionary's units that is
//      P(word) = P_dictionary(word) + evidence * Z / code_prior            (LearnedCodeWeight)
//    This weighs the word in the list of the words of its letters (DictEntry::weight).
// 2. "This word is used." Inside a sentence the letters are only part of the input and the words around decide, so
//    the pick counts as one use among all the user's commits, against a dictionary worth `prior` commits
//    (t9/learned_evidence_prior):
//      P(word) = P_dictionary(word) + evidence / prior                     (LearnedWeight)
//    This weighs the word in the sentence graph (DictEntry::sentence_weight).
//
// A learned word is then never below the same dictionary word, a word picked once moves a little and a word picked
// often moves a lot, picking the other word back the same number of times restores the order, and both weights are
// compared with dictionary weights like any other. Nothing else is given to a learned word.
//
// Two more places count the same picks (2026-12-15, nine keys):
//
// 3. The word model scores a text and knows no readings, so what the picks add to its score is measured from the
//    likelier of the dictionary's weight for this reading and the model's own ln P(text) (LearnedTextBonus). Measured
//    from the reading alone, a rare reading of a common character picked a few times (呢 read ni) gained e^4 on top
//    of the model's score for the character, and on nine keys, where 64 also ends every -ing and -ong, whole words
//    of two syllables came out as a shorter word and 呢.
// 4. Nine keys spell several readings with the same keys (2464: bing, ai ni), so 1. is taken over everything the
//    keys can be: among the sentences and words of the whole input their scores are worth `code_prior` picks and a
//    pick of a word that reads all the keys adds one (LearnedKeysScore). This takes the place of the nine-key
//    decoder's own rules for learned words (the word picked most took t9/ngram_user_input_weight of the other
//    words' probability, a word picked once waited behind a word twenty times as frequent), which read the old
//    weights. His dictionary, cloud replay of d22d6713b: 650 chat sentences fresh 485, old rules 483, now 486; his
//    own later commits (2,500, the dictionary of 10-30 predicting what he committed after) fresh 71.1%, old rules
//    73.1%, now 76.9% first, top-four score 79.1 / 81.7 / 83.6.
//
// How much one pick is worth (`code_prior`, the same number on every layout): 10, so a pick is a tenth of what its
// letters or keys can be and a word picked once or twice does not pass a word that is clearly more usual. It was 3
// at first, a third for each pick, which is "picked once, first from then on" for all but the commonest word of the
// letters: with a seed user dictionary (tools/ime_lab/make_user_dict_seed.py --seed 20261009) on the daily-chat
// fixture, nine keys gave a word picked twice (9426) the place of a word the model finds many times likelier, and 27
// first choices that a new install has were lost (26 keys 6, 14 keys 7). With 10: 4, 1 and 1, each to a word picked
// four times or more. His own later commits, first choice by 3 / 10 / 30 / 100: nine keys 77.6 / 76.9 / 76.8 /
// 73.9%, 26 keys 89.1 / 89.1 / 89.1 / 87.8%, 14 keys 80.2 / 80.2 / 78.6 / 77.4%; 10 is the largest that costs him
// nothing on the layout he types on (14 keys). scripts/learning_gate.py replays the seed dictionary too and fails
// when a word picked three times or fewer takes a first choice from a new install.
//
// 5. Two amounts (2026-12-19, a user whose nine keys 9443 gave 资格 before 一个 whatever he picked). Until now one
//    amount served 1. and 2.: the long-run use, which only grows (it fades by e every 4,000 commits of anything,
//    which a habit of 30 outlasts). A word stored N times then needed about N picks of the other word to yield:
//    cloud replay of 12 readings on three layouts, 30 picks of the second word took 21 to 32 picks of the first to
//    undo, 100 took more than 40. Every fix before read the stored counts in a new way and none asked whether they
//    still held.
//    Now 1. reads its own amount, "the choices made on these keys" (UserDbValue::Choices, DictEntry::choices): a
//    choice is counted against everything learned for the keys it was made on. The chosen word keeps kEvidenceKept
//    of what it had and gains the choice, every other learned word that reads the same keys keeps kEvidenceKept of
//    its own (UserDictionary::YieldOthers). What is learned for one set of keys is then the last
//    1 / (1 - kEvidenceKept) = 20 choices made on them, weighted by how recent, and no word holds more than 20
//    (EvidenceMost). A count from before is read as that many picks in a row (EvidenceOfPicks: 3 -> 2.9, 30 -> 15.7,
//    300 -> 20), so the order among old words is kept, nothing stored is deleted, and any old count yields after
//    about a dozen picks of the other word. Typing other words takes nothing from a word but the old fade.
//    2. (and 3.) keep the long-run use as it was: inside a sentence "how much this user uses the word" is what
//    helps, most of all where merged keys leave several readings open.
//    Cloud replay (three layouts, 10 to 12 readings each): 30 picks of the second word are undone by 4 to 14 picks
//    of the first (21 to 32 before), nine keys' 9443 by 4 to 5, and stored 100 times by 6 to 10 (more than 40); one
//    wrong pick no longer changes the first word (a new word's first pick was counted twice). His dictionary on 650
//    chat sentences: 542 / 438 / 486 right on 26 / 14 / nine keys, the same sentences as before. Two simpler rules
//    were replayed and dropped: without the old fade, words picked a few times long ago came first again (14 keys
//    431); with one amount capped at 20 for sentences too, his much-used words lost their weight there (14 keys
//    436, nine keys 484).
//
// Header only, no Rime types: unit tested in t9_test (test/learned_evidence_test.cc), which the native P0 gate runs.
#include <algorithm>
#include <cmath>
#include <limits>

namespace cyime {

// A dictionary weight this low or lower stands for "the dictionary does not know the word" when a bonus is taken
// (ln 1e-6, a count of 100 in 1e8: the level under which t9_sentence_rescore.cc does not trust a dictionary word).
constexpr double kUnknownWordWeight = -13.815510557964274;

// ln(exp(dictionary_weight) + user), never below dictionary_weight (not even by rounding).
inline double AddEvidence(double dictionary_weight, double user) {
  if (!(user > 0)) return dictionary_weight;
  if (!std::isfinite(dictionary_weight)) return std::log(user);
  const double ratio = user * std::exp(-dictionary_weight);
  return std::isfinite(ratio) ? dictionary_weight + std::log1p(ratio) : std::log(user);
}

// ln P(word) with the evidence added (2. above). `dictionary_weight` is the dictionary's ln P (not finite: not a
// dictionary word, and without a pick the result is not finite either), `evidence` >= 0, `prior_commits` > 0.
inline double LearnedWeight(double dictionary_weight, double evidence, double prior_commits) {
  return AddEvidence(dictionary_weight, std::max(0.0, evidence) / prior_commits);
}

// ln P(word) among the words of its letters (1. above). `code_sum` is the dictionary's summed P over the words of the
// same letters (0: it has none), `code_prior` > 0. Never below LearnedWeight: a pick of the letters is also a use.
inline double CodePickWorth(double code_sum, double code_prior, double prior_commits) {
  return std::max(code_sum > 0 ? code_sum / code_prior : 0.0, 1.0 / prior_commits);
}
inline double LearnedCodeWeight(double dictionary_weight, double evidence, double code_sum, double code_prior,
                                double prior_commits) {
  return AddEvidence(dictionary_weight, std::max(0.0, evidence) * CodePickWorth(code_sum, code_prior, prior_commits));
}

// 6. (2026-12-22, GitHub #1262: words picked by typing them in full stayed far down when typed by their initials,
// 炖汤 23rd for dt after three picks.) 1. counts a pick as a share of the words of the word's own code (dun tang),
// which is right when those are the letters typed. Typed as initials (or by a fuzzy spelling) the letters read
// every word of d- t-, and the pick was worth a tenth of 炖汤's few homophones against the whole of d- t-: nothing.
// There the pick is worth a share of what the typed letters read, as on nine keys (4.): `letters_sum` is the
// dictionary's summed P over the words the letters read at this length, in the same units as `weight` (the
// spelling's credibility included), `worth` what one choice already added in those units (CodePickWorth times the
// credibility). The weight is raised by what is missing, never lowered; spelt in full the two are the same and
// nothing changes.
inline double LettersPickWeight(double weight, double choices, double letters_sum, double code_prior, double worth) {
  if (!(choices > 0) || !(code_prior > 0) || !(letters_sum > 0) || !std::isfinite(letters_sum)) return weight;
  const double missing = choices * (letters_sum / code_prior - std::max(0.0, worth));
  if (!(missing > 0)) return weight;
  return std::isfinite(weight) ? AddEvidence(weight, missing) : std::log(missing);
}

// How much the evidence raised the word over what the dictionary alone gave it (>= 0, ln units): the share of the
// learned weight a scorer that has its own estimate of the word (the word model) adds on top of that estimate.
inline double LearnedBonus(double dictionary_weight, double learned_weight) {
  const double base = std::isfinite(dictionary_weight) ? std::max(dictionary_weight, kUnknownWordWeight)
                                                        : kUnknownWordWeight;
  return std::isfinite(learned_weight) ? std::max(0.0, learned_weight - base) : 0.0;
}

// Whether the dictionary itself has a learned word, at a weight a bonus is measured from (above an unknown word's):
// what is left of its sentence weight without what the picks added. False where no evidence was worked out for it.
inline bool DictionaryKnows(double evidence, double sentence_weight, double evidence_bonus) {
  return evidence > 0 && sentence_weight - evidence_bonus > kUnknownWordWeight + 1e-9;
}

// 3. above: `bonus` is LearnedBonus of a word whose picks came to `user` = evidence / prior_commits (a probability),
// `model_weight` the scorer's own ln P of the text (not finite: it has none). The bonus measured from the likelier of
// the two estimates; never above `bonus`, never below 0.
inline double LearnedTextBonus(double bonus, double user, double model_weight) {
  if (!(bonus > 0) || !(user > 0)) return std::max(0.0, bonus);
  const double measured_from = std::log(user) - std::log(std::expm1(bonus));
  if (!(model_weight > measured_from)) return bonus;
  return std::log1p(user * std::exp(-model_weight));
}

// 4. above: the score (ln P) of a sentence or word that reads all the keys, with its picks added. `keys_sum` is ln of
// the summed P of everything these keys were decoded as, `code_prior` what that sum is worth in picks. Never below
// `score`. A word then needs code_prior * (the share of the line before it less its own) picks to pass that line.
inline double LearnedKeysScore(double score, double evidence, double keys_sum, double code_prior) {
  if (!(evidence > 0) || !(code_prior > 0) || !std::isfinite(keys_sum)) return score;
  const double picked = std::log(evidence / code_prior) + keys_sum;
  if (!std::isfinite(score)) return picked;
  return std::max(score, picked) + std::log1p(std::exp(-std::fabs(score - picked)));
}

// 5. above. What each choice made on some keys leaves of what the earlier choices on them had left.
constexpr double kEvidenceKept = 0.95;

// The most a word can hold: what choosing it every time comes to.
inline double EvidenceMost() { return 1.0 / (1.0 - kEvidenceKept); }

// What `picks` choices in a row leave (a count stored before the choices were kept apart is read so).
inline double EvidenceOfPicks(double picks) {
  return picks > 0 ? EvidenceMost() * (1.0 - std::pow(kEvidenceKept, picks)) : 0.0;
}

// What a word holds after a choice worth `amount` (1 a pick, 0.1 a word inside a longer commit) was made on its
// keys: `chosen` true for the word taken, false for every other learned word of the same keys.
inline double EvidenceAfterChoice(double evidence, double amount, bool chosen) {
  if (!(amount > 0)) return std::min(std::max(0.0, evidence), EvidenceMost());
  const double kept = std::min(std::max(0.0, evidence), EvidenceMost()) * std::pow(kEvidenceKept, amount);
  return chosen ? std::min(kept + amount, EvidenceMost()) : kept;
}

}  // namespace cyime
