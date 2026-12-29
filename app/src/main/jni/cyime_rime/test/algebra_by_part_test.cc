// Host test, linked with librime's algo sources: algebra_by_part.cc, algo/{algebra,calculus,spelling}.cc.
// 部件拆字的读音是 ri'fei 这样一整串：规则用在每个音节上再拼起来，每个音节的多种拼法各自组合。
#include "../algebra_by_part.h"

#include <rime/config.h>

#include <cstdio>

using rime::Projection;
using rime::Script;
using rime::string;

namespace {
int failures = 0;

void Check(bool ok, const char* what) {
  if (!ok) {
    ++failures;
    std::printf("FAILED %s\n", what);
  }
}

bool Types(const Script& script, const string& typed, const string& syllable) {
  auto found = script.find(typed);
  if (found == script.end())
    return false;
  for (const auto& spelling : found->second) {
    if (spelling.str == syllable)
      return true;
  }
  return false;
}

rime::an<rime::ConfigList> Rules(std::initializer_list<const char*> rules) {
  auto list = rime::New<rime::ConfigList>();
  for (const char* rule : rules)
    list->Append(rime::New<rime::ConfigValue>(string(rule)));
  return list;
}
}  // namespace

int main() {
  const std::set<string> syllables = {"ri'fei", "ju'zhong'ju", "ju", "e'ri"};
  {
    Projection p;
    Check(p.Load(Rules({"derive/^([jqxy])u$/$1v/", "xform/^zhong$/vs/", "xform/^fei$/fw/"})), "load");
    Script script;
    Check(cyime::ApplyAlgebraByPart(p, syllables, "'", &script), "apply");
    Check(Types(script, "rifw", "ri'fei"), "each reading is spelled");
    for (const char* typed : {"juvsju", "jvvsju", "juvsjv", "jvvsjv"})
      Check(Types(script, typed, "ju'zhong'ju"), typed);
    Check(Types(script, "ju", "ju") && Types(script, "jv", "ju"), "a single reading");
    Check(Types(script, "eri", "e'ri"), "untouched readings are joined");
    Check(script.size() == 8, "nothing else");
    for (const auto& entry : script)
      Check(entry.first.find('\'') == string::npos, "no delimiter left");
  }
  {
    Projection p;
    p.Load(Rules({"erase/^e$/", "xform/^fei$/fw/"}));
    Script script;
    Check(cyime::ApplyAlgebraByPart(p, syllables, "'", &script), "apply with erase");
    Check(!Types(script, "ri", "e'ri") && !Types(script, "eri", "e'ri"), "an erased reading cannot be typed");
  }
  {
    Projection p;
    p.Load(Rules({"xform/^zzz$/y/"}));
    Script script;
    Check(!cyime::ApplyAlgebraByPart(p, syllables, "'", &script) && script.empty(), "no rule matches");
  }
  std::printf(failures ? "%d failed\n" : "all passed\n", failures);
  return failures != 0;
}
