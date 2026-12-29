#ifndef CYIME_T9_SENTENCE_SCORER_H_
#define CYIME_T9_SENTENCE_SCORER_H_
#include <string>
#include <vector>
namespace rime {
// Explicit opt-in only. The retired masked model uses a different vocabulary and graph.
inline bool T9UsesKvScorer(const std::string& model) {
  return model == "t9_rerank" ||
      (model.size() > 10 && model.compare(model.size() - 10, 10, "/t9_rerank") == 0);
}
// Fast cached file-existence check (<50 ns after first lookup; auto-invalidates on model reload).
bool T9SentenceModelAvailable(const std::string& model);
// Ends the context of an empty text box that the app filled with the message the keyboard committed there just
// before (PreviousMessage.kt). A mark, so the user dictionary's places (learned_context.h) and the word model's first
// word (T9DecodeJoint) read the start of a sentence, as for an empty box; the sentence model reads the characters
// before it (ExtractTrailingHanContext reads on over marks), for whole sentences and, since 2026-12-24, for the first
// word of two or three characters (ChooseWord, as after a comma).
constexpr char kPreviousMessageEnd = '\x1d';
// The longest sentence the sentence model reads, in characters: with 64 characters of a previous message before it 124 of
// the 126 places the model has. Until 2026-12-26 it was 36, and the pause took no more than 80 letters (some 27 characters of
// full pinyin): one key more, and nothing of the whole input was refined, so that what the pause had put right before
// went back to what the word model alone makes of it.
constexpr size_t kT9MostCharacters = 60;
#if defined(CYIME_T9_WORK_COUNTERS)
size_t T9MostCharacters();  // host comparisons: CYIME_MOST_CHARACTERS
#else
constexpr size_t T9MostCharacters() { return kT9MostCharacters; }
#endif
// The text right after the cursor (what the app reports, as it stands; empty: none, or not known), for a word put right or
// put in in the middle of a sentence (2026-12-26). The models read what is typed together with the Han characters that
// follow it: 「我们下午去 | 吃饭」 canguan is 餐馆, not the 参观 just deleted. For what is typed up to the last key only: the
// beginnings of a search (T9ScoreBeginnings) are read without it. Any thread.
void T9SetTextAfter(const std::string& raw);
// The characters of it that are read; empty: none. Part of what a choice made earlier was made for.
std::string T9TextAfter();
// What the user has just deleted right before the cursor, nothing typed or moved since; empty: nothing. Typed again with the
// same keys it is not what is wanted, or why delete it: what the sentence model makes of it counts for less (WeighRemoved),
// and what was learned from it when it went in counts for nothing. `left_context`: the text before the cursor there.
void T9SetTextRemoved(const std::string& raw, const std::string& left_context);
std::string T9TextRemoved();
// The same for what is typed right after `left_context`: empty where that is another place (part of the input was picked).
std::string T9TextRemovedAt(const std::string& left_context);
// Whether `text` is, or begins with, what was removed there.
inline bool T9BeginsWith(const std::string& text, const std::string& removed) {
  return !removed.empty() && text.size() >= removed.size() && !text.compare(0, removed.size(), removed);
}
// While one lives, this thread's sentences are pieces of the input that do not reach its end: neither counts.
struct T9PieceOnly {
  T9PieceOnly();
  ~T9PieceOnly();
};
// Inference owns no Rime objects. Requests coalesce to the latest text batch.
bool T9RequestSentenceScores(const std::string& model, const std::string& left_context,
                             const std::vector<std::string>& texts, std::vector<double>* scores);
inline bool T9RequestSentenceScores(const std::string& model, const std::vector<std::string>& texts,
                                    std::vector<double>* scores) {
  return T9RequestSentenceScores(model, std::string(), texts, scores);
}
// Synchronous Tree-Attention KV scoring used inside post-pause RefineOmission on letter layouts.
// Texts shorter than min_characters get no score (NaN).
bool T9ScoreSentencesSync(const std::string& model, const std::string& left_context,
                          const std::vector<std::string>& texts, std::vector<double>* scores,
                          int min_characters = 4);
// The same for the beginnings of sentences, of any length from one character on, in a search from the first key to the
// last: T9BeginSentenceSearch, then a T9ScoreBeginnings at every place. What one call reads is there for the next, so a
// beginning costs its last characters only; it is given back when the refinement ends (T9SetRefiningSentences(false)).
// Begin says whether to search at all: not where ONNX Runtime computes the model (it would read all of it every time),
// not once a key waits, and not for a commit that waits for the result when input of `keys` keys would take too long.
bool T9BeginSentenceSearch(const std::string& model, size_t keys, bool further = false);
// Whether there is time in this pause for one more look (nobody waits, less than three quarters of its time gone).
bool T9SearchMayAdd();
// False: no more of this search (a key waits, or its time is up); take what there is without it.
bool T9ScoreBeginnings(const std::string& model, const std::string& left_context,
                       const std::vector<std::string>& texts, std::vector<double>* scores);
// The search reached the last key.
void T9SentenceSearchDone();
// Whether a second, wider pass may follow: nobody waits for the result, and there is time left.
bool T9SearchMayGoOn();
// The same for a short one where what the first pass found makes little sense: until the wider pass would have to end.
bool T9SearchHasTime();
// Any thread, no lock. A key was queued behind the refinement: it stops at the next place, with what it has. With
// `commit` the queued action puts the first candidate into the text (space, a punctuation mark): it is worth a moment.
void T9KeyWaiting(bool commit);
// The same for somebody who reads on in the list of candidates (the opened page): the second, wider pass of a search stops,
// the first goes on, since what it finds leads that list too.
void T9ListWaiting();
// Before a refinement that a commit waits for already: later keys do not stop it, and it has less time.
void T9SetRefinementAwaited(bool awaited);
bool T9RefinementAwaited();
// Around the pause's choice of a single word (RefineWordChoice), which is no sentence refinement: a key queued meanwhile
// stops the second model there too (T9SecondScores), where it used to read to the end.
void T9SetChoosingWords(bool active);
// Whether the model can score right now. Not read yet: it is read in the background and this says false, so that the
// first word after the keyboard starts does not hold up the next key.
bool T9SentenceModelLoaded(const std::string& model);
// The second opinion (second_opinion in tools/ime_lab, 2026-12-24): where the pause chooses among whole sentences, the best few
// of today's choice are read once more by another public language model, t9_second.onnx beside t9_rerank.onnx (the same
// characters, t9_rerank.vocab, and the same network, so T9RerankModel reads it), which learnt from other text than t9_rerank
// did. `gains`: what today's choice gives each of `texts` (comparable among them, NaN: may not lead), `today` the one it
// chose; `learned`: the sentence has a word the user chose (those are left as they are). Returns the one to put first:
// `today` when there is no such file, it is not read yet (it is read in the background the first time it is asked for, and
// on the host at once), or a key waits.
size_t T9ChooseWithSecond(const std::string& model, const std::string& left_context, const std::vector<std::string>& texts,
                          const std::vector<double>& gains, const std::vector<char>& learned, size_t today);
// The ones T9ChooseWithSecond reads again, best first: of `gains`, the best few as close as it looks to `today`'s.
std::vector<size_t> T9SecondNear(const std::vector<double>& gains, size_t today);
// Whether T9ChooseWithSecond may be asked at all: the file is there (it may not be read yet). For the work before it.
bool T9SecondWanted(const std::string& model);
// What the second model makes of each of `texts` after `left_context` (log probability, as T9ChooseWithSecond reads it), for
// the words weighed one at a time (CandidatePolicy::ChooseWord, 2026-12-25). False, and nothing to go by, where
// T9ChooseWithSecond would keep today's choice: no such file, not read yet, a key waits.
bool T9SecondScores(const std::string& model, const std::string& left_context, const std::vector<std::string>& texts,
                    std::vector<double>* scores);
// Nine keys, no scores asked for: the pause is still to look at these keys (T9SentenceRefinementState 2), for words
// typed by their initials (T9ShorthandSentences). The sentences as typed stay as they are then, T9RefiningSentences is
// false: this may be a pause in the middle of typing.
void T9WantRefinement();
void T9ForgetWanted();  // another layout: its pause is one of its own
// A refinement of either kind is under way.
bool T9InPause();
// A key, or a commit nobody waited with, was queued since it began.
bool T9KeyCame();
// While one lives, a refinement of the second kind counts as one of the first (T9RefiningSentences).
struct T9WholePause {
  T9WholePause();
  ~T9WholePause();
};
// The system is short of memory: gives back what the second model takes (about 60 MB) and leaves it for three minutes; then
// the next pause reads it again. Meanwhile the choice is the one without the file. Any thread but the interface's: waits
// for a sentence being read.
void T9RestSecondModel();
int T9SentenceRefinementState();
void T9CancelSentenceScores();
bool T9RefiningSentences();
// During a refinement (T9SetRefiningSentences) somebody's key waits, and this candidate list is gone in a moment: what has
// not begun need not begin. False for a commit, which takes what the refinement makes.
bool T9KeyWaitsForRefinement();
// The refinement that ended last left something out for a key. What it made is half done: not shown, and to be made again
// when the key turns out to change nothing, or when a space queued before that key wants it.
bool T9RefinementGaveWay();
void T9SetRefiningSentences(bool active);
void T9ReleaseSentenceScorer();
void T9SetGrammarStatus(bool loaded);
std::string T9ScoringStatus();
bool T9SentenceScorerReady();
}
#endif
