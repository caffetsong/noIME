// The joint decoder's word trigram model must read the original (version 2) and the compact
// (version 3) file layouts alike. A tiny model is written in both layouts with the shared
// writer the build tools use, then every probability path is compared against hand values.
#include <gtest/gtest.h>

#include <chrono>
#include <cstring>
#include <fstream>
#include <iterator>
#include <random>
#include <cmath>
#include <filesystem>
#include <string>
#include <vector>

#include "t9_ngram_model.h"
// The writer lives with the model tools, outside the plugin sources.
#include "../../../../../../tools/ime_lab/ngram/ngram_write.h"

namespace {
using cyime_t9_ngram::ModelTables;
using cyime_t9_ngram::WordEntry;

// Words: 0 我, 1 们, 2 的, 3 </s>, 4 <s>.  Bigrams: 我→们 -0.5, 我→的 -2.0, 们→的 -0.25,
// <s>→我 -1.0.  Trigram under (我,们): 的 -0.125; bigram (我,们) backoff -0.75.
ModelTables TinyModel() {
  ModelTables m;
  m.eos = 3; m.bos = 4;
  m.unseen_lower = -12.0f; m.unseen_ml = -13.0f;
  const char* texts[] = {"我", "们", "的"};
  for (const char* t : texts) m.keys.push_back(cyime_t9_ngram::Hash(t, std::char_traits<char>::length(t)));
  m.keys.push_back(0); m.keys.push_back(0);
  m.entries = {WordEntry{-1.5f, -2.5f, -0.3f, 0}, WordEntry{-3.0f, -4.0f, -0.6f, 0},
               WordEntry{-1.0f, -1.25f, -0.9f, 0}, WordEntry{-5.0f, -6.0f, 0.0f, 0},
               WordEntry{-7.0f, -8.0f, -0.1f, 0}};
  m.begin = {0, 2, 3, 3, 3, 4};
  m.next = {1, 2, 2, 0};
  m.logp = {-0.5f, -2.0f, -0.25f, -1.0f};
  m.bigram_backoff = {-0.75f, 0.0f, 0.0f, 0.0f};
  m.tri_begin = {0, 1, 1, 1, 1};
  m.tri_next = {2};
  m.tri_logp = {-0.125f};
  return m;
}

class NgramModelTest : public ::testing::Test {
 protected:
  std::filesystem::path directory;
  void SetUp() override {
    directory = std::filesystem::temp_directory_path() /
        ("cyime-ngram-" + std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
    std::filesystem::create_directories(directory);
  }
  void TearDown() override { std::filesystem::remove_all(directory); }

  void CheckModel(const std::string& path, uint32_t version) {
    auto model = T9NgramModel::Open(path);
    ASSERT_TRUE(model) << path;
    EXPECT_EQ(version, model->Version());
    EXPECT_EQ(5u, model->Words());
    EXPECT_EQ(3, model->Eos());
    EXPECT_EQ(4, model->Bos());
    const int32_t wo = model->Id("我"), men = model->Id("们"), de = model->Id("的");
    EXPECT_EQ(0, wo); EXPECT_EQ(1, men); EXPECT_EQ(2, de);
    EXPECT_EQ(T9NgramModel::kUnseen, model->Id("你"));
    const double tol = 1.5 / cyime_t9_ngram::kLogScale;
    EXPECT_NEAR(-2.5, model->Start(wo, false), tol);          // ln_ml
    EXPECT_NEAR(-1.0, model->Start(wo, true), tol);           // <s>→我 stored
    EXPECT_NEAR(-0.1 + -3.0, model->Start(men, true), tol);   // <s> backoff + lower(们)
    EXPECT_NEAR(-13.0, model->Start(T9NgramModel::kUnseen, false), tol);
    EXPECT_NEAR(-0.5, model->LogProb(wo, men), tol);          // stored bigram
    EXPECT_NEAR(-0.3 + -1.5, model->LogProb(wo, wo), tol);    // backoff(我) + lower(我)
    EXPECT_NEAR(-0.3 + -12.0, model->LogProb(wo, T9NgramModel::kUnseen), tol);
    EXPECT_NEAR(-1.0, model->LogProb(T9NgramModel::kUnseen, de), tol);  // no history: lower
    EXPECT_NEAR(-0.125, model->LogProb3(wo, men, de), tol);   // stored trigram
    EXPECT_NEAR(-0.75 + (-0.6 + -1.5), model->LogProb3(wo, men, wo), tol);  // tri backoff + bigram backoff
    EXPECT_NEAR(-0.25, model->LogProb3(de, men, de), tol);    // (的,们) not a bigram: plain bigram
    std::vector<int32_t> parts;
    model->Decompose("我们的", &parts);
    ASSERT_EQ(3u, parts.size());
    EXPECT_EQ(wo, parts[0]); EXPECT_EQ(men, parts[1]); EXPECT_EQ(de, parts[2]);
    int32_t last2 = 0, last = 0;
    const double chain = model->Chain(T9NgramModel::kUnseen, T9NgramModel::kUnseen, true, false, parts, &last2, &last);
    EXPECT_NEAR(-2.5 + -0.5 + -0.125, chain, 3 * tol);
    EXPECT_EQ(men, last2); EXPECT_EQ(de, last);
    // A listed misspelling pair (们 的) is scored from lower(的) instead of the stored trigram -0.125;
    // the other transitions and the returned histories are unchanged.
    const T9NgramModel::Pairs typo{{men, de}};
    const double typo_chain = model->Chain(T9NgramModel::kUnseen, T9NgramModel::kUnseen, true, false, parts,
                                           &last2, &last, &typo);
    EXPECT_NEAR(-2.5 + -0.5 + -1.0, typo_chain, 3 * tol);
    EXPECT_EQ(men, last2); EXPECT_EQ(de, last);
  }
};

TEST_F(NgramModelTest, OriginalAndCompactLayoutsGiveTheSameProbabilities) {
  const ModelTables m = TinyModel();
  cyime_t9_ngram::WriteStats v2, v3;
  const std::string p2 = (directory / "v2.lm").string(), p3 = (directory / "v3.lm").string();
  ASSERT_TRUE(cyime_t9_ngram::WriteV2(p2, m, &v2));
  ASSERT_TRUE(cyime_t9_ngram::WriteV3(p3, m, &v3));
  EXPECT_EQ(0u, v2.hash_collisions);
  EXPECT_EQ(0u, v3.hash_collisions);
  EXPECT_EQ(0u, v3.clamped);
  EXPECT_LT(v3.bytes, v2.bytes);
  CheckModel(p2, cyime_t9_ngram::kVersion);
  CheckModel(p3, cyime_t9_ngram::kVersion3);
}

TEST_F(NgramModelTest, CompactTrigramIndexSurvivesBlockBoundaries) {
  // 70 histories with one bigram each, trigrams only under bigrams 0 and 69: with block shift 6
  // the second lies in another block, so its begin must come from that block's base.
  ModelTables m;
  m.eos = 70; m.bos = 71; m.unseen_lower = -10; m.unseen_ml = -11;
  for (uint32_t w = 0; w < 70; ++w) {
    const std::string text = "w" + std::to_string(w);
    m.keys.push_back(cyime_t9_ngram::Hash(text.data(), text.size()));
    m.entries.push_back(WordEntry{-3.0f, -4.0f, -0.5f, 0});
    m.begin.push_back(w);
    m.next.push_back((w + 1) % 70);
    m.logp.push_back(-0.01f * static_cast<float>(w + 1));
    m.bigram_backoff.push_back(-0.2f);
  }
  m.keys.push_back(0); m.keys.push_back(0);
  m.entries.push_back(WordEntry{-5, -6, 0, 0}); m.entries.push_back(WordEntry{-7, -8, 0, 0});
  m.begin.push_back(70); m.begin.push_back(70); m.begin.push_back(70);
  m.tri_begin.assign(71, 0);
  for (uint32_t b = 1; b <= 70; ++b) m.tri_begin[b] = b <= 69 ? 1 : 2;
  m.tri_next = {5, 7};
  m.tri_logp = {-0.03f, -0.07f};
  cyime_t9_ngram::WriteStats stats;
  const std::string p3 = (directory / "blocks.lm").string();
  ASSERT_TRUE(cyime_t9_ngram::WriteV3(p3, m, &stats));
  EXPECT_EQ(6u, stats.tri_block_shift);
  auto model = T9NgramModel::Open(p3);
  ASSERT_TRUE(model);
  const double tol = 1.5 / cyime_t9_ngram::kLogScale;
  EXPECT_NEAR(-0.03, model->LogProb3(0, 1, 5), tol);                // trigram under bigram 0
  EXPECT_NEAR(-0.07, model->LogProb3(69, 0, 7), tol);               // trigram under bigram 69
  EXPECT_NEAR(-0.2 + (-0.5 + -3.0), model->LogProb3(69, 0, 8), tol);  // backoff under bigram 69
  EXPECT_NEAR(-0.2 + -0.32, model->LogProb3(30, 31, 32), tol);      // bigram 31→32 stored, no trigram
}
// P0 fault injection (12-13): a broken model file must never crash the keyboard. The installer checks the
// sha256 of every downloaded model, but a file can still be cut short (disk full, killed mid-copy) or have a
// damaged header. Open() must refuse those files, and the decoder then ranks without the model.
TEST_F(NgramModelTest, TruncatedOrDamagedFilesAreRefusedWithoutCrashing) {
  const ModelTables m = TinyModel();
  cyime_t9_ngram::WriteStats v2, v3;
  const std::string p2 = (directory / "v2.lm").string(), p3 = (directory / "v3.lm").string();
  ASSERT_TRUE(cyime_t9_ngram::WriteV2(p2, m, &v2));
  ASSERT_TRUE(cyime_t9_ngram::WriteV3(p3, m, &v3));
  for (const std::string& source : {p2, p3}) {
    std::ifstream in(source, std::ios::binary);
    const std::string full((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    ASSERT_GT(full.size(), 16u);
    // Every shorter length, including an empty file.
    for (size_t length = 0; length < full.size(); ++length) {
      const std::string cut = (directory / ("cut-" + std::to_string(length) + ".lm")).string();
      std::ofstream(cut, std::ios::binary).write(full.data(), static_cast<std::streamsize>(length));
      EXPECT_FALSE(T9NgramModel::Open(cut)) << source << " cut to " << length;
    }
    // Random damage to the header: refused or still answering lookups inside the file.
    std::mt19937 random(1213);
    for (int round = 0; round < 3000; ++round) {
      std::string damaged = full;
      const size_t header = std::min<size_t>(full.size(), 160);
      for (int flips = 1 + round % 4; flips > 0; --flips)
        damaged[random() % header] = static_cast<char>(random() & 0xFF);
      const std::string path = (directory / "damaged.lm").string();
      std::ofstream(path, std::ios::binary | std::ios::trunc).write(damaged.data(), static_cast<std::streamsize>(damaged.size()));
      T9NgramModel::ForgetOpened();
      auto model = T9NgramModel::Open(path);
      if (model) (void)model->Id("我");
    }
  }
}

TEST_F(NgramModelTest, HeaderCountsThatOverflowTheBoundsCheckAreRefused) {
  const ModelTables m = TinyModel();
  cyime_t9_ngram::WriteStats stats;
  const std::string path = (directory / "v2.lm").string();
  ASSERT_TRUE(cyime_t9_ngram::WriteV2(path, m, &stats));
  std::ifstream in(path, std::ios::binary);
  std::string bytes((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
  // hash_capacity = 2^60 is a power of two and 2^60 * sizeof(HashSlot) wraps to 0 in 64 bits:
  // the old check `offset + capacity * 16 <= size` passed it and lookups read far outside the file.
  cyime_t9_ngram::Header header;
  std::memcpy(&header, bytes.data(), sizeof(header));
  header.hash_capacity = uint64_t{1} << 60;
  std::memcpy(&bytes[0], &header, sizeof(header));
  const std::string bad = (directory / "overflow.lm").string();
  std::ofstream(bad, std::ios::binary).write(bytes.data(), static_cast<std::streamsize>(bytes.size()));
  EXPECT_FALSE(T9NgramModel::Open(bad));
  header.hash_capacity = 8;
  header.bigrams = ~uint64_t{0};  // bigrams + 1 wraps to 0
  std::memcpy(&bytes[0], &header, sizeof(header));
  const std::string bad2 = (directory / "overflow2.lm").string();
  std::ofstream(bad2, std::ios::binary).write(bytes.data(), static_cast<std::streamsize>(bytes.size()));
  EXPECT_FALSE(T9NgramModel::Open(bad2));
}

// A learned word that is no model word holds its place against the sentence model as a name does (T9KeepsLearnedNames).
// A word the dictionary has, which the model reads from its parts as likelier than a word it never saw, is no name:
// 2026-12-23, on nine keys two of 650 chat sentences that a fresh install had right stayed wrong with a learned
// dictionary word in the first sentence, though the sentence model preferred the right one by four times the margin.
TEST_F(NgramModelTest, ADictionaryWordTheModelCanReadIsNoName) {
  const std::string path = (directory / "names.lm").string();
  cyime_t9_ngram::WriteStats stats;
  ASSERT_TRUE(cyime_t9_ngram::WriteV3(path, TinyModel(), &stats));
  auto model = T9NgramModel::Open(path);
  ASSERT_TRUE(model);
  // 我们: not a model word, its parts 我 and 们 are; read as a chain it is far above an unseen word (-3.0 against -12).
  EXPECT_TRUE(model->LearnedName("我们", 1, false)) << "a word the dictionary lacks stays a name";
  EXPECT_FALSE(model->LearnedName("我们", 1, true)) << "a dictionary word the model can read is weighed like the others";
  EXPECT_FALSE(model->LearnedName("我们", 30, true)) << "however often it was picked";
  // 你他: both characters outside the model, so the model has nothing to say about it wherever it stands.
  EXPECT_TRUE(model->LearnedName("你他", 1, true));
  EXPECT_TRUE(model->LearnedName("你他", 1, false));
  // Unchanged: never picked, a model word, a single character.
  EXPECT_FALSE(model->LearnedName("我们", 0, false));
  EXPECT_FALSE(model->LearnedName("的", 5, false));
  EXPECT_FALSE(model->LearnedName("你", 5, false));
}

// person_names.h: 我 stands as a surname here, 心怡 and 昊天 are given names the model has never seen.
TEST_F(NgramModelTest, AGivenNameAfterASurnameIsReadAsAName) {
  const std::string path = (directory / "person.lm").string(), table = (directory / "names.txt").string();
  cyime_t9_ngram::WriteStats stats;
  ASSERT_TRUE(cyime_t9_ngram::WriteV3(path, TinyModel(), &stats));
  auto model = T9NgramModel::Open(path);
  ASSERT_TRUE(model);
  EXPECT_EQ(nullptr, model->Names()) << "none before the schema names a table";
  std::ofstream(table, std::ios::binary) << "# 说明\nS\t我\t400\r\nS\t你\t5\nS\t的\t0.1\nS\t们\t0\nT\t老师\t0.000001\nG\t心怡\t3\nG\t昊天\t1\nG\t心怡\t9\n"
                                         << "G\t坏行\nX\t别的\t1\n\n";
  model->UseNames(table);
  const auto* names = model->Names();
  ASSERT_NE(nullptr, names);
  // ln P(我 anywhere) = -2.5: a surname with a given name behind it is kRate x 400% of all words (a made-up share, to.
  // pass kSurnameAtLeast).
  const double tol = 1.5 / cyime_t9_ngram::kLogScale;
  EXPECT_NEAR(std::log(cyime::PersonNames::kRate * 4) + 2.5, names->After(model->Id("我")), tol);
  EXPECT_FALSE(std::isfinite(names->After(model->Id("们")))) << "no share, no surname";
  EXPECT_FALSE(std::isfinite(names->After(T9NgramModel::kUnseen))) << "你 is no model word: nothing is known of it";
  EXPECT_NEAR(std::log(0.75), names->Given("心怡"), 1e-6) << "the first row of a name counts";
  EXPECT_NEAR(std::log(0.25), names->Given("昊天"), 1e-6);
  EXPECT_FALSE(std::isfinite(names->Given("坏行")));
  EXPECT_NEAR(std::log(0.5), cyime::PersonNames::Either(std::log(0.25), std::log(0.25)), 1e-9);
  EXPECT_EQ(-3.0, cyime::PersonNames::Either(-3.0, cyime::PersonNames::Never()));
  EXPECT_EQ(-3.0, cyime::PersonNames::Either(cyime::PersonNames::Never(), -3.0));
  EXPECT_EQ(model->Id("我"), names->SurnameOf("我心怡"));
  EXPECT_NEAR(std::log(0.75), names->GivenAfterSurname("我心怡"), 1e-6);
  for (const char* text : {"我", "心怡", "我们", "们心怡", "我心怡我", "你心怡", ""}) {
    EXPECT_EQ(-1, names->SurnameOf(text)) << text;
    EXPECT_FALSE(std::isfinite(names->GivenAfterSurname(text))) << text;
  }
  // Picked once, a name holds its place as one from then on, though the dictionary has it or the model reads its parts.
  EXPECT_EQ(model->Id("我"), names->PersonsSurname("我心怡"));
  EXPECT_TRUE(model->LearnedName("我心怡", 1, true));
  EXPECT_FALSE(model->LearnedName("我心怡", 0, true));
  // 和老师, 向老师 picked once are phrases that may be a mistake, not somebody known: neither a form of address nor a
  // given name after a character that is hardly ever a surname.
  EXPECT_EQ(model->Id("我"), names->SurnameOf("我老师"));
  EXPECT_EQ(-1, names->PersonsSurname("我老师"));
  EXPECT_EQ(model->Id("的"), names->SurnameOf("的心怡"));
  EXPECT_EQ(-1, names->PersonsSurname("的心怡"));
  model->UseNames((directory / "missing.txt").string());
  EXPECT_EQ(names, model->Names()) << "read once";
}

TEST_F(NgramModelTest, WithoutATableThereAreNoNames) {
  const std::string path = (directory / "nameless.lm").string();
  cyime_t9_ngram::WriteStats stats;
  ASSERT_TRUE(cyime_t9_ngram::WriteV3(path, TinyModel(), &stats));
  auto model = T9NgramModel::Open(path);
  ASSERT_TRUE(model);
  model->UseNames((directory / "missing.txt").string());
  EXPECT_EQ(nullptr, model->Names());
}
}  // namespace
