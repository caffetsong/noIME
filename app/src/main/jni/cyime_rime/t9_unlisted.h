// Sentences that read all the keys and are not in the menu, for the word choice after a pause (candidate_policy.cc,
// ChooseWord): it weighs them with the words of the menu. One that wins is listed when the menu is made again, the rest
// never are, so the candidate bar does not fill with sentences. Two or three characters: what people type of a sentence
// at a time. 2026-12-24, implemented in t9_joint_decoder.cc.
//   Nine keys list one sentence of short input and two of longer (t9/more_sentences_min_keys, t9/display_sentences):
//     餐馆吗 behind 参观吗, 例子吗 behind 记忆吗 were made and could be seen by nobody.
//   Letters make no sentence at all where a dictionary word reads the keys: 14 keys had 辅助式 福州市 for 地址是 and
//     评分数 for 评分是. After a pause they are made for the word choice (T9PieceSentences).
#ifndef CYIME_T9_UNLISTED_H_
#define CYIME_T9_UNLISTED_H_

#include <functional>
#include <map>
#include <memory>
#include <rime/common.h>

namespace rime {

class Sentence;

struct T9Unlisted {
  string input, before;  // the keys not picked yet, and the text before them as the models read it (cyime::TextRead)
  vector<an<Sentence>> sentences;  // best first
  // Nine keys: the user's choices on these keys of the lines put together from several words, listed or not (餐馆吗 picked
  // before: the decoder knows it, the words of the line do not).
  std::map<string, double> choices;
  // Gives one that is listed after all its pinyin and its keys, as Rime gives those it lists (ScriptTranslation::Peek):
  // the letters slid out on nine keys are matched against the pinyin.
  std::function<void(const an<Sentence>&)> describe = [](const an<Sentence>&) {};
};
std::shared_ptr<const T9Unlisted> T9UnlistedSentences();

// Drop them: their sentences point at the translator that made them (the syllabifier of a correction reads its
// dictionary), and that one goes when the engine or its schema does (CandidatePolicy's destructor, 2026-12-24 review).
void T9ForgetUnlisted();

// From now on the sentence `text` of these keys after this text is listed too; an empty text: none is.
void T9ListSentence(const string& input, const string& before, const string& text);

// While one lives, letters make the sentences too (the menu made again right before the word choice).
class T9PiecesWanted {
 public:
  T9PiecesWanted();
  ~T9PiecesWanted();
  T9PiecesWanted(const T9PiecesWanted&) = delete;
};

}  // namespace rime

#endif  // CYIME_T9_UNLISTED_H_
