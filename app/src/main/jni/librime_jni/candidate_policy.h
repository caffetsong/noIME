#pragma once
#include <string>
#include <vector>

namespace rime { class Context; }

namespace cyime {
bool RefineOmission(rime::Context* context);
// The last RefineOmission stopped half way for a key and left the menu as it was: it is worth doing again. Asked once: the next
// pause may be of a scheme that has no such look-up.
bool TakeRefineOmissionGaveWay();
// After a pause: which of the words that read all the keys fits what is typed before them (t9/word_choice_weight).
// True when another word leads the menu now.
bool RefineWordChoice(rime::Context* context);
// After the sentences are weighed: 他, 她 or 它 in the first one as typed here last (recent_pronoun.h), also where the engine
// made it with another one only. True when another sentence leads the menu now.
bool RefinePronoun(rime::Context* context);
// The word it chose for what is being typed no longer comes first (the user has it forgotten).
void DropWordChoice(rime::Context* context);
// Called under the engine lock, before any schema/session is created.
// user_dir: what the user hid or pinned. shared_dir: the deployed set in use (RimePaths.active).
void InitializeCandidatePolicy(const std::string& user_dir, const std::string& shared_dir);
bool HideCandidate(const std::string& text);
bool RestoreCandidate(const std::string& text);
// Texts hidden by the former long-press "delete"; kept only so they can be restored.
std::vector<std::string> HiddenCandidates();
}
