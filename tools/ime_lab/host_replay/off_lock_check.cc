// The native calls the app makes without holding the engine lock, run beside an engine that types, refines and changes
// schemas: off_lock_check USER SEED SECONDS [REOPEN: every how many schema changes, 6]. Meant for an engine built with build_host.py --sanitize thread (memory_check.sh);
// the thread checker then reports data that two threads touch at once. No JVM: it raises SIGSEGV on purpose and does not
// last under TSan, so the entry points of librime_jni.so are called through the small JNI table below.
//
// Keep `ui`, `editor` and `memory` in step with RimeEngine.kt: every external fun called there outside locked / tryLocked.
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <mutex>
#include <random>
#include <string>
#include <thread>
#include <vector>

namespace {
struct Object { std::string text; std::u16string wide; std::vector<Object*> items; };
thread_local std::deque<Object> objects;  // live until the thread's next Fresh()
Object* New() { objects.emplace_back(); return &objects.back(); }
template <class T> T As(Object* o) { return reinterpret_cast<T>(o); }
Object* Of(jobject o) { return reinterpret_cast<Object*>(o); }

std::u16string Wide(const std::string& s) {
  std::u16string out;
  for (size_t i = 0; i < s.size();) {
    const auto c = static_cast<unsigned char>(s[i]);
    const int more = c < 0x80 ? 0 : c < 0xe0 ? 1 : c < 0xf0 ? 2 : 3;
    uint32_t v = more == 0 ? c : more == 1 ? c & 0x1f : more == 2 ? c & 0xf : c & 7;
    for (int k = 1; k <= more && i + k < s.size(); ++k) v = v << 6 | (static_cast<unsigned char>(s[i + k]) & 0x3f);
    i += more + 1;
    if (v >= 0x10000) { v -= 0x10000; out += static_cast<char16_t>(0xd800 + (v >> 10)); v = 0xdc00 + (v & 0x3ff); }
    out += static_cast<char16_t>(v);
  }
  return out;
}
std::string Narrow(const jchar* s, jsize n) {
  std::string out;
  for (jsize i = 0; i < n; ++i) {
    uint32_t v = s[i];
    if (v >= 0xd800 && v < 0xdc00 && i + 1 < n) v = 0x10000 + ((v - 0xd800) << 10) + (s[++i] - 0xdc00);
    if (v < 0x80) out += static_cast<char>(v);
    else if (v < 0x800) { out += static_cast<char>(0xc0 | v >> 6); out += static_cast<char>(0x80 | (v & 0x3f)); }
    else if (v < 0x10000) { out += static_cast<char>(0xe0 | v >> 12); out += static_cast<char>(0x80 | (v >> 6 & 0x3f)); out += static_cast<char>(0x80 | (v & 0x3f)); }
    else { out += static_cast<char>(0xf0 | v >> 18); out += static_cast<char>(0x80 | (v >> 12 & 0x3f)); out += static_cast<char>(0x80 | (v >> 6 & 0x3f)); out += static_cast<char>(0x80 | (v & 0x3f)); }
  }
  return out;
}

const JNINativeInterface_* Table() {
  static const JNINativeInterface_* table = [] {
    auto* t = new JNINativeInterface_;
    std::memset(static_cast<void*>(t), 0, sizeof *t);  // anything not given below: a null call, seen at once
    t->FindClass = [](JNIEnv*, const char*) { return As<jclass>(New()); };
    t->DeleteLocalRef = [](JNIEnv*, jobject) {};
    t->ExceptionCheck = [](JNIEnv*) -> jboolean { return JNI_FALSE; };
    t->NewGlobalRef = [](JNIEnv*, jobject o) { return o; };
    t->GetStringUTFChars = [](JNIEnv*, jstring s, jboolean* copy) -> const char* { if (copy) *copy = JNI_FALSE; return Of(s)->text.c_str(); };
    t->ReleaseStringUTFChars = [](JNIEnv*, jstring, const char*) {};
    t->GetStringLength = [](JNIEnv*, jstring s) { Of(s)->wide = Wide(Of(s)->text); return static_cast<jsize>(Of(s)->wide.size()); };
    t->GetStringChars = [](JNIEnv*, jstring s, jboolean*) { Of(s)->wide = Wide(Of(s)->text); return reinterpret_cast<const jchar*>(Of(s)->wide.data()); };
    t->ReleaseStringChars = [](JNIEnv*, jstring, const jchar*) {};
    t->NewStringUTF = [](JNIEnv*, const char* s) { auto* o = New(); o->text = s; return As<jstring>(o); };
    t->NewString = [](JNIEnv*, const jchar* s, jsize n) { auto* o = New(); o->text = Narrow(s, n); return As<jstring>(o); };
    t->GetArrayLength = [](JNIEnv*, jarray a) { return static_cast<jsize>(Of(a)->items.size()); };
    t->NewObjectArray = [](JNIEnv*, jsize n, jclass, jobject first) { auto* o = New(); o->items.assign(n, Of(first)); return As<jobjectArray>(o); };
    t->GetObjectArrayElement = [](JNIEnv*, jobjectArray a, jsize i) { return As<jobject>(Of(a)->items.at(i)); };
    t->SetObjectArrayElement = [](JNIEnv*, jobjectArray a, jsize i, jobject o) { Of(a)->items.at(i) = Of(o); };
    return t;
  }();
  return table;
}

JNIEnv* Env() { thread_local JNIEnv env{Table()}; return &env; }
jstring S(const std::string& text) { auto* o = New(); o->text = text; return As<jstring>(o); }
void Fresh() { objects.clear(); }
}  // namespace

#define CALL(name) Java_com_kingzcheung_xime_rime_RimeEngine_##name
extern "C" {
void CALL(nativeInitialize)(JNIEnv*, jobject, jstring, jstring);
jboolean CALL(nativeCreateSession)(JNIEnv*, jobject);
jboolean CALL(nativeEnsureT9SchemaPatches)(JNIEnv*, jobject, jstring);
jboolean CALL(nativeSwitchSchema)(JNIEnv*, jobject, jstring);
jboolean CALL(nativeProcessKey)(JNIEnv*, jobject, jint, jint);
jboolean CALL(nativeSetInput)(JNIEnv*, jobject, jstring);
jstring CALL(nativeCommit)(JNIEnv*, jobject);
void CALL(nativeT9ClearComposition)(JNIEnv*, jobject, jint);
void CALL(nativeT9FlushRimeInput)(JNIEnv*, jobject);
jobjectArray CALL(nativeInspectCandidates)(JNIEnv*, jobject, jint);
jint CALL(nativeT9RefinementState)(JNIEnv*, jobject);
jboolean CALL(nativeRefineT9Sentences)(JNIEnv*, jobject);
jboolean CALL(nativeRefineOmission)(JNIEnv*, jobject);
void CALL(nativeSetRefinementAwaited)(JNIEnv*, jobject, jboolean);
jboolean CALL(nativeT9SelectCandidate)(JNIEnv*, jobject, jstring, jstring, jint);
jboolean CALL(nativeSelectCandidateByGlobalIndex)(JNIEnv*, jobject, jint);
void CALL(nativeSetT9LeftContext)(JNIEnv*, jobject, jstring);
void CALL(nativeSetTextAfter)(JNIEnv*, jobject, jstring);
void CALL(nativeSetTextRemoved)(JNIEnv*, jobject, jstring);
void CALL(nativeSetIncognito)(JNIEnv*, jobject, jboolean);
void CALL(nativeDestroy)(JNIEnv*, jobject);
// Without the lock:
void CALL(nativeKeyWaiting)(JNIEnv*, jobject, jboolean);
void CALL(nativeListWaiting)(JNIEnv*, jobject);
void CALL(nativeNoteTypedText)(JNIEnv*, jobject, jstring);
void CALL(nativeNoteOtherField)(JNIEnv*, jobject, jboolean);
void CALL(nativeRestSecondModel)(JNIEnv*, jobject);
void CALL(nativeReleaseT9ModelPages)(JNIEnv*, jobject);
jstring CALL(nativeOpenccConvert)(JNIEnv*, jobject, jstring, jstring);
jboolean CALL(nativeIsMaintaining)(JNIEnv*, jobject);
jboolean CALL(nativeHasSession)(JNIEnv*, jobject);
jobjectArray CALL(nativeGetAvailableSchemas)(JNIEnv*, jobject);
jobjectArray CALL(nativeGetSchemaList)(JNIEnv*, jobject, jstring, jstring);
jstring CALL(nativeGetSchemaString)(JNIEnv*, jobject, jstring, jstring);
jstring CALL(nativeGetUserConfigString)(JNIEnv*, jobject, jstring);
jboolean CALL(nativeGetUserConfigBool)(JNIEnv*, jobject, jstring);
jboolean CALL(nativeSetUserConfigString)(JNIEnv*, jobject, jstring, jstring);
jboolean CALL(nativeSetUserConfigBool)(JNIEnv*, jobject, jstring, jboolean);
}
#define E(name, ...) CALL(name)(Env(), nullptr __VA_OPT__(,) __VA_ARGS__)

int main(int argc, char** argv) {
  if (argc < 4) { std::fprintf(stderr, "off_lock_check USER SEED SECONDS [REOPEN]\n"); return 2; }
  const std::string user = argv[1];
  const unsigned seed = std::strtoul(argv[2], nullptr, 10);
  const int seconds = std::atoi(argv[3]);
  const int reopen = argc > 4 ? std::max(1, std::atoi(argv[4])) : 6;
  const char* const schemas[] = {"t9_pinyin", "rime_ice", "pinyin_14jian"};
  const char* const before[] = {"我们去", "这家店的", "好的，", "周边有什么酒店呢？", "3", "她说", "妈妈来了\x1d", "\n", "这部电影"};
  E(nativeInitialize, S(user), S(user));
  E(nativeEnsureT9SchemaPatches, S("t9_pinyin"));
  if (!E(nativeCreateSession)) { std::fprintf(stderr, "no session\n"); return 2; }
  std::mutex engine;
  std::atomic<bool> stop{false};
  std::atomic<long> keys{0}, pauses{0}, picks{0}, settings{0}, edits{0}, memory{0}, reopened{0};
  using Random = std::mt19937;
  const auto pick = [](Random& r, int n) { return static_cast<int>(r() % n); };
  const auto nap = [&](Random& r, int most) { std::this_thread::sleep_for(std::chrono::microseconds(1 + pick(r, most))); };
  const auto clear = [](bool nine) {
    if (nine) { E(nativeT9ClearComposition, 1); E(nativeT9FlushRimeInput); }
    E(nativeSetInput, S("")); E(nativeCommit);
  };

  std::thread typing([&] {
    Random r(seed);
    const std::string letters = "aaaeeeiiiinnnoouughhsszzdjxylmwbctqrkfpv";
    for (int turn = 1; !stop; ++turn) {
      if (turn % reopen == 0) {  // restoring a backup closes the engine and opens it again
        std::lock_guard<std::mutex> lock(engine);
        Fresh();
        E(nativeDestroy);
        E(nativeInitialize, S(user), S(user));
        if (!E(nativeCreateSession)) { std::fprintf(stderr, "no session after opening again\n"); std::_Exit(3); }
        ++reopened;
      }
      const char* schema = schemas[pick(r, 3)];
      const bool nine = !std::strncmp(schema, "t9", 2);
      { std::lock_guard<std::mutex> lock(engine); Fresh(); E(nativeSwitchSchema, S(schema)); clear(nine); }
      for (int i = 0; i < (reopen < 3 ? 5 : 40) && !stop; ++i) {
        std::lock_guard<std::mutex> lock(engine);
        Fresh();
        if (i % 14 == 0) { clear(nine); E(nativeSetT9LeftContext, S(before[pick(r, 9)])); E(nativeSetTextAfter, S(before[pick(r, 9)])); E(nativeSetTextRemoved, S(before[pick(r, 9)])); if (pick(r, 6) == 0) E(nativeSetIncognito, pick(r, 2)); }
        E(nativeProcessKey, nine ? '2' + pick(r, 8) : letters[pick(r, letters.size())], 0);
        if (nine) E(nativeT9FlushRimeInput);
        E(nativeInspectCandidates, 20);
        ++keys;
        if (pick(r, 6)) continue;
        const bool awaited = pick(r, 4) == 0;
        if (awaited) E(nativeSetRefinementAwaited, JNI_TRUE);
        if (nine) for (int w = 0; w < 400 && E(nativeT9RefinementState) == 1; ++w) std::this_thread::sleep_for(std::chrono::milliseconds(2));
        if (nine) E(nativeRefineT9Sentences);
        E(nativeRefineOmission);
        if (awaited) E(nativeSetRefinementAwaited, JNI_FALSE);
        ++pauses;
        auto* rows = Of(E(nativeInspectCandidates, 20));
        if (!rows || rows->items.empty() || pick(r, 2)) continue;
        auto* row = rows->items[0];
        if (nine) { E(nativeT9SelectCandidate, As<jstring>(row->items[1]), As<jstring>(row->items[0]), static_cast<jint>(Wide(row->items[0]->text).size())); E(nativeT9FlushRimeInput); }
        else E(nativeSelectCandidateByGlobalIndex, 0);
        E(nativeCommit);
        ++picks;
      }
    }
  });
  std::thread ui([&] {
    Random r(seed + 1);
    while (!stop) {
      Fresh();
      const std::string key = "var/option/probe_" + std::to_string(pick(r, 40));
      E(nativeGetUserConfigBool, S(key));
      E(nativeSetUserConfigBool, S(key), pick(r, 2));
      E(nativeGetUserConfigString, S("var/previously_selected_schema"));
      if (pick(r, 8) == 0) E(nativeSetUserConfigString, S("var/previously_selected_schema"), S(schemas[pick(r, 3)]));
      const char* schema = schemas[pick(r, 3)];
      E(nativeGetSchemaString, S(schema), S("translator/dictionary"));
      E(nativeGetSchemaList, S(schema), S("engine/translators"));
      if (pick(r, 8) == 0) E(nativeGetAvailableSchemas);
      E(nativeIsMaintaining);
      E(nativeHasSession);
      ++settings;
      nap(r, 20000);
    }
  });
  std::thread editor([&] {
    Random r(seed + 2);
    while (!stop) {
      Fresh();
      E(nativeKeyWaiting, pick(r, 5) == 0);
      if (pick(r, 6) == 0) E(nativeListWaiting);
      E(nativeNoteTypedText, S(before[pick(r, 9)]));
      if (pick(r, 10) == 0) E(nativeNoteOtherField, pick(r, 2));
      ++edits;
      nap(r, 60000);
    }
  });
  std::thread trimming([&] {
    Random r(seed + 3);
    const std::string table = user + "/opencc/cyime_tw2s.json";
    while (!stop) {
      Fresh();
      if (pick(r, 400) == 0) E(nativeRestSecondModel);  // it then stays away for three minutes
      if (pick(r, 2)) E(nativeReleaseT9ModelPages);
      E(nativeOpenccConvert, S(table), S("推薦的菜"));
      ++memory;
      nap(r, 400000);
    }
  });
  std::this_thread::sleep_for(std::chrono::seconds(seconds));
  stop = true;
  typing.join(); ui.join(); editor.join(); trimming.join();
  E(nativeDestroy);
  std::printf("按键 %ld，整理 %ld，选词 %ld，关开引擎 %ld；不拿锁的：设置 %ld，输入框 %ld，内存 %ld\n", keys.load(), pauses.load(), picks.load(),
              reopened.load(), settings.load(), edits.load(), memory.load());
  return 0;
}
