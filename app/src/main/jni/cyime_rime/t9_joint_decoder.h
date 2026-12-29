// Nine-key joint decoder (t9/joint_decoder), used in place of Rime's phrase and sentence lookup.
#ifndef CYIME_T9_JOINT_DECODER_H_
#define CYIME_T9_JOINT_DECODER_H_

#include <rime/common.h>

#include "t9_script_query.h"

namespace rime {

class Dictionary;
class PhraseSyllabifier;
class Sentence;
class UserDictionary;
struct T9ScriptOptions;

// Appends the decoded whole-input sentences to `sentences`, best first, and returns whether there are
// any. Results and search frames are cached on the translator (ScriptTranslator::t9_joint_cache).
// `slip_sentences` (t9/touch_joint_weight) also gets the best sentences read through slips, from wider places of their own;
// the typed lines of `sentences` are what they would be without it.
// `is_numeric_input` is Rime's test for a digit-only (nine-key) input.
bool T9DecodeJoint(const T9ScriptQuery& q, const T9ScriptOptions& o, bool (*is_numeric_input)(const string&),
                   Dictionary* dict, UserDictionary* user_dict, deque<an<Sentence>>* sentences,
                   deque<an<Sentence>>* slip_sentences = nullptr);

// Letters (t9_unlisted.h): after a pause, the sentences of two or three characters for the word choice, where a dictionary
// word reads the keys and none were made; one it chose joins `sentences`. Called at the end of Evaluate.
// Sentences with a word typed by its initials, or the last syllable by its initial (t9/shorthand_word, _tail), made in the
// pause over a graph that keeps every initial (Syllabifier::KeepInitials). The translator keeps the last ones: the menu is
// made again for the same keys, by a commit that waits for no search too, and has to show the same first sentence.
struct T9Shorthand {
  string key;  // the keys and what stands before them
  an<PhraseSyllabifier> syllabifier;
  deque<an<Sentence>> sentences;
  vector<double> costs;     // what each paid for its words typed by their initials
  vector<string> searched;  // of these, found by both models together
  // Nine keys (T9PreferShorthand): the sentence they were compared with, and the one that goes before it (null: none).
  string lead;
  an<Sentence> first;
  bool second = false;  // it only follows that sentence
};
void T9ShorthandSentences(const T9ScriptQuery& q, T9ScriptOptions& o, bool (*is_numeric_input)(const string&),
                          Dictionary* dict, UserDictionary* user_dict, T9Shorthand* made);
// They join the sentences T9SearchedSentences names (T9RescoreSentences reads those first).
void T9JoinSearched(const T9Shorthand& made);
// Nine keys: puts the best of `made` first when the engine's score and the sentence model's together are better than the
// first sentence's by t9/sentence_margin; that one follows it.
void T9PreferShorthand(const T9ScriptQuery& q, const T9ScriptOptions& o, T9Shorthand* made,
                       deque<an<Sentence>>* sentences);

void T9PieceSentences(const T9ScriptQuery& q, const T9ScriptOptions& o, bool (*is_numeric_input)(const string&),
                      Dictionary* dict, UserDictionary* user_dict, deque<an<Sentence>>* sentences);

// The sentences of the last decode that the word model and the sentence model found together (t9/search_lines), best
// first; empty when it looked for none. T9RescoreSentences keeps them among the sentences it chooses from: the word
// model alone would leave some of them out again. `beside`: t9/search_beside.
struct T9Searched {
  vector<string> sentences;
  size_t beside = 8;
  // Nine keys, after a pause (T9PreferShorthand): the engine's score of every sentence made, and whether the user's own
  // choices hold the first place.
  map<string, double> weights;
  bool held = false;
  map<string, double> paid;  // T9ShorthandSentences: what each sentence paid for its words typed by their initials
};
const T9Searched& T9SearchedSentences();

// Whether any corrected syllable of the graph was charged by where the finger came down.
bool T9HasTouchCosts(const SyllableGraph& graph);

}  // namespace rime

#endif  // CYIME_T9_JOINT_DECODER_H_
