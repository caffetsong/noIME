// cylm_forget reversibility: forgetting one sentence takes back exactly its own learning.
#ifndef CYLM_LIBRARY
#define CYLM_LIBRARY
#endif
#include "cylm.cpp"
#include <cassert>
#include <cmath>
#include <cstdio>
static std::map<uint64_t, float> Snapshot(const Adapt& a) { std::map<uint64_t, float> m; a.c3.Each([&](uint64_t k, float c) { m[k] = c; }); return m; }
static double P(const Adapt& a, const char* x, const char* y, const char* z) {
  return a.P(a.Lookup(x), a.Lookup(y), a.Lookup(z));
}
int main() {
  Adapt a;
  const std::vector<std::string> s1 = {"我", "明天", "去", "北京"}, s2 = {"我", "明天", "去", "上海"}, s3 = {"北京", "天气", "好"};
  for (int i = 0; i < 5; ++i) a.Add(s1, 1, 0);
  for (int i = 0; i < 3; ++i) a.Add(s2, 1, 0);
  a.Add(s3, 1, 0);
  // Reference: a layer that never learned s1.
  Adapt ref;
  for (int i = 0; i < 3; ++i) ref.Add(s2, 1, 0);
  ref.Add(s3, 1, 0);
  // Old rule: every trigram with 明天 or 北京 goes (s2 and s3 lose their learning too).
  size_t before = a.c3.Size();
  const size_t n = ForgetRuns(a, {s1});
  auto got = Snapshot(a), want = Snapshot(ref);
  // compare by names (ids differ between the two layers)
  auto named = [](const Adapt& x) { std::map<std::string, float> m; x.c3.Each([&](uint64_t k, float c) {
      m[x.names[int32_t(k >> 42)] + "|" + x.names[int32_t((k >> 21) & 0x1FFFFF)] + "|" + x.names[int32_t(k & 0x1FFFFF)]] = c; }); return m; };
  auto g = named(a), w = named(ref);
  std::printf("trigram types before %zu, changed %zu, after %zu, never-learned layer %zu\n", before, n, a.c3.Size(), ref.c3.Size());
  bool same = g == w;
  if (!same) for (auto& [k, c] : g) if (!w.count(k) || w[k] != c) std::printf("  diff %s %.2f vs %.2f\n", k.c_str(), c, w.count(k) ? w[k] : 0.f);
  std::printf("after forgetting s1 the layer equals one that never learned s1: %s\n", same ? "yes" : "NO");
  std::printf("P(上海|我 明天 去) after %.4f, never-learned %.4f\n", P(a, "明天", "去", "上海"), P(ref, "明天", "去", "上海"));
  // One word: every trigram with it goes.
  const size_t m = ForgetRuns(a, {{"北京"}});
  bool gone = true; a.c3.Each([&](uint64_t k, float) { int32_t id = a.Lookup("北京"); if (int32_t(k >> 42) == id || int32_t((k >> 21) & 0x1FFFFF) == id || int32_t(k & 0x1FFFFF) == id) gone = false; });
  std::printf("forget word 北京: %zu trigram types out, none left: %s\n", m, gone ? "yes" : "NO");
  // Forgetting a sentence never learned changes nothing.
  auto before2 = named(a);
  const size_t z = ForgetRuns(a, {{"我", "明天", "去", "广州"}});
  std::printf("forget never-learned sentence: %zu changed, layer unchanged: %s\n", z, named(a) == before2 ? "yes" : "NO");
  // Part of a sentence that was never learned as itself (PC review 12-14): typed 我明天去北京, forgets the candidate
  // 明天去. What ties 明天 to 去 goes, so 去 after 明天 is no likelier than 去 anywhere; other sentences keep theirs.
  Adapt b;
  for (int i = 0; i < 5; ++i) b.Add(s1, 1, 0);
  b.Add(s3, 1, 0);
  const std::vector<std::string> s4 = {"我", "想", "去", "上海"};
  for (int i = 0; i < 2; ++i) b.Add(s4, 1, 0);
  auto want_b = named(b);
  want_b.erase("我|明天|去"); want_b.erase("明天|去|北京");
  const double tie_before = P(b, "我", "明天", "去");
  const size_t nb = ForgetRuns(b, {{"明天", "去"}});
  const double tie_after = P(b, "我", "明天", "去"), anywhere = b.P(-1, -1, b.Lookup("去"));
  const bool part_ok = named(b) == want_b && nb == 2 && std::abs(tie_after - anywhere) < 1e-12 && tie_before > 5 * tie_after;
  std::printf("forget part 明天去: %zu out (want 2), rest unchanged: %s, P(去|我 明天) %.4f -> %.4f, 去 anywhere %.4f: %s\n",
              nb, named(b) == want_b ? "yes" : "NO", tie_before, tie_after, anywhere, part_ok ? "ok" : "NO");
  // Three words of it, never learned as itself: only trigrams that are three of its words in a row go. 我明天去上海
  // shares 我 明天 去 and keeps it.
  Adapt c;
  for (int i = 0; i < 5; ++i) c.Add(s1, 1, 0);
  for (int i = 0; i < 3; ++i) c.Add(s2, 1, 0);
  auto want_c = named(c);
  want_c.erase("明天|去|北京");
  const size_t nc = ForgetRuns(c, {{"明天", "去", "北京"}});
  const bool part3_ok = named(c) == want_c && nc == 1;
  std::printf("forget part 明天去北京: %zu out (want 1), 我明天去上海 keeps 我|明天|去 = %.1f: %s\n", nc,
              named(c)["我|明天|去"], part3_ok ? "ok" : "NO");
  return (same && gone && z == 0 && part_ok && part3_ok) ? 0 : 1;
}
