// The rerank model computed by cyime::T9RerankModel against the same network written out plainly, on a small model with
// random weights that this test writes in the exported file's format.
#include "t9_rerank_model.h"

#include <gtest/gtest.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <map>
#include <random>
#include <string>
#include <vector>

namespace {

constexpr int kVocabulary = 64, kPlaces = 40, kWidth = 128, kLayers = 2, kHeads = kWidth / 64;

std::string Varint(uint64_t v) {
  std::string out;
  do { out += static_cast<char>((v & 0x7F) | (v > 0x7F ? 0x80 : 0)); v >>= 7; } while (v);
  return out;
}
std::string Field(int number, const std::string& bytes) { return Varint(static_cast<uint64_t>(number) << 3 | 2) + Varint(bytes.size()) + bytes; }
std::string Number(int number, uint64_t v) { return Varint(static_cast<uint64_t>(number) << 3) + Varint(v); }

struct Table { std::vector<int8_t> q; float scale; int rows, columns; float At(int r, int c) const { return static_cast<float>(q[static_cast<size_t>(r * columns + c)]) * scale; } };

struct Model {
  std::map<std::string, Table> tables;
  std::map<std::string, std::vector<float>> floats;
  std::map<std::string, int> operations{{"LayerNormalization", 2 * kLayers + 1}, {"Erf", kLayers}, {"Softmax", kLayers},
                                        {"LogSoftmax", 1}, {"MatMulInteger", 4 * kLayers + 1}, {"MatMul", 2 * kLayers}, {"Add", 9}};
  std::mt19937 random{20261222};
  uint64_t heads = kHeads, head_width = 64;
  float epsilon = 1e-5f;

  void Quantized(const std::string& name, int rows, int columns, float size) {
    std::normal_distribution<float> d(0, 30);
    Table t{{}, size / 30, rows, columns};
    for (int i = 0; i < rows * columns; ++i) t.q.push_back(static_cast<int8_t>(std::max(-127.0f, std::min(127.0f, d(random)))));
    tables[name] = t;
  }
  void Floats(const std::string& name, int n, float mean, float size) {
    std::normal_distribution<float> d(mean, size);
    for (int i = 0; i < n; ++i) floats[name].push_back(d(random));
  }
  Model() {
    Quantized("lm.emb.weight", kVocabulary, kWidth, 0.5f);
    Quantized("lm.pos.weight", kPlaces, kWidth, 0.2f);
    for (int i = 0; i < kLayers; ++i) {
      const std::string p = "lm.blocks." + std::to_string(i) + ".";
      for (const char* norm : {"ln1", "ln2"}) { Floats(p + norm + ".weight", kWidth, 1, 0.1f); Floats(p + norm + ".bias", kWidth, 0, 0.1f); }
      Quantized(p + "qkv.weight", kWidth, 3 * kWidth, 0.09f); Floats(p + "qkv.bias", 3 * kWidth, 0, 0.1f);
      Quantized(p + "proj.weight", kWidth, kWidth, 0.09f); Floats(p + "proj.bias", kWidth, 0, 0.1f);
      Quantized(p + "ff.0.weight", kWidth, 4 * kWidth, 0.09f); Floats(p + "ff.0.bias", 4 * kWidth, 0, 0.1f);
      Quantized(p + "ff.2.weight", 4 * kWidth, kWidth, 0.05f); Floats(p + "ff.2.bias", kWidth, 0, 0.1f);
    }
    Floats("lm.ln.weight", kWidth, 1, 0.1f);
    Floats("lm.ln.bias", kWidth, 0, 0.1f);
    Quantized("onnx::MatMul_9", kWidth, kVocabulary, 0.1f);
  }

  // The matrices in the order the network multiplies by them.
  static std::vector<std::string> Matrices() {
    std::vector<std::string> names;
    for (int i = 0; i < kLayers; ++i)
      for (const char* name : {"qkv", "proj", "ff.0", "ff.2"}) names.push_back("lm.blocks." + std::to_string(i) + "." + name + ".weight");
    names.push_back("onnx::MatMul_9");
    return names;
  }

  // `numbered`: the matrices have numbers for names, as another exporter gives them (t9_rerank-r6-pt1).
  std::string File(bool raw_zero = true, bool numbered = false) const {
    std::string graph;
    const auto matrices = Matrices();
    const auto named = [&](const std::string& name) {
      const auto at = std::find(matrices.begin(), matrices.end(), name);
      return numbered && at != matrices.end() ? "onnx::MatMul_" + std::to_string(95 + 7 * (at - matrices.begin())) : name;
    };
    for (const auto& op : operations)
      for (int i = 0; i < op.second; ++i) graph += Field(1, Field(1, "x") + (op.first == "MatMulInteger" && i < static_cast<int>(matrices.size())
            ? Field(1, named(matrices[static_cast<size_t>(i)]) + "_quantized") : std::string()) + Field(4, op.first) + (op.first == "LayerNormalization"
            ? Field(5, Field(1, "axis") + Number(3, ~uint64_t{0})) +
              Field(5, Field(1, "epsilon") + Varint(2 << 3 | 5) + std::string(reinterpret_cast<const char*>(&epsilon), 4)) : std::string()));
    const std::string shape = Field(1, Number(1, kLayers)) + Field(1, Number(1, heads)) + Field(1, Field(2, "p")) + Field(1, Number(1, head_width));
    graph += Field(11, Field(1, "past_k") + Field(2, Field(1, Number(1, 1) + Field(2, shape))));
    const auto tensor = [&](const std::string& name, std::vector<int> dims, int kind, const void* data, size_t size) {
      std::string t;
      for (int d : dims) t += Number(1, static_cast<uint64_t>(d));
      graph += Field(5, t + Number(2, static_cast<uint64_t>(kind)) + Field(8, name) + Field(9, std::string(static_cast<const char*>(data), size)));
    };
    for (const auto& f : floats) tensor(f.first, {static_cast<int>(f.second.size())}, 1, f.second.data(), f.second.size() * 4);
    for (const auto& t : tables) {
      const bool shifted = t.first == "lm.emb.weight" || t.first == "lm.pos.weight";  // these two are uint8 in the released files
      std::string bytes(t.second.q.begin(), t.second.q.end());
      if (shifted) for (char& b : bytes) b = static_cast<char>(b + 128);
      tensor(named(t.first) + "_quantized", {t.second.rows, t.second.columns}, shifted ? 2 : 3, bytes.data(), bytes.size());
      tensor(named(t.first) + "_scale", {}, 1, &t.second.scale, 4);
      const char zero = static_cast<char>(shifted ? 128 : 0);
      if (raw_zero) tensor(named(t.first) + "_zero_point", {}, shifted ? 2 : 3, &zero, 1);
      else graph += Field(5, Number(2, shifted ? 2 : 3) + Field(8, named(t.first) + "_zero_point") + Number(5, shifted ? 128 : 0));
    }
    return Number(1, 8) + Field(7, graph) + Field(8, Number(2, 17));
  }

  // ln P of the text after the context, in the plainest way there is.
  double Plain(const std::vector<int32_t>& context, const std::vector<int32_t>& text) const {
    std::vector<int32_t> tokens{1};
    tokens.insert(tokens.end(), context.begin(), context.end());
    tokens.insert(tokens.end(), text.begin(), text.end());
    const size_t n = tokens.size() - 1, d = kWidth;
    using Rows = std::vector<std::vector<double>>;
    Rows x(n, std::vector<double>(d));
    const auto& emb = tables.at("lm.emb.weight");
    const auto& pos = tables.at("lm.pos.weight");
    for (size_t i = 0; i < n; ++i)
      for (size_t k = 0; k < d; ++k) x[i][k] = emb.At(tokens[i], static_cast<int>(k)) + pos.At(static_cast<int>(i), static_cast<int>(k));
    const auto norm = [&](const Rows& in, const std::string& name) {
      Rows out = in;
      for (auto& row : out) {
        double mean = 0, var = 0;
        for (double v : row) mean += v / static_cast<double>(d);
        for (double v : row) var += (v - mean) * (v - mean) / static_cast<double>(d);
        for (size_t k = 0; k < d; ++k) row[k] = (row[k] - mean) / std::sqrt(var + 1e-5) * floats.at(name + ".weight")[k] + floats.at(name + ".bias")[k];
      }
      return out;
    };
    const auto times = [&](const Rows& in, const std::string& name, const std::string& bias) {
      const Table& t = tables.at(name);
      Rows out(in.size(), std::vector<double>(static_cast<size_t>(t.columns)));
      for (size_t i = 0; i < in.size(); ++i)
        for (int o = 0; o < t.columns; ++o) {
          double sum = bias.empty() ? 0 : floats.at(bias)[static_cast<size_t>(o)];
          for (int k = 0; k < t.rows; ++k) sum += in[i][static_cast<size_t>(k)] * t.At(k, o);
          out[i][static_cast<size_t>(o)] = sum;
        }
      return out;
    };
    const auto add = [&](const Rows& more) { for (size_t i = 0; i < n; ++i) for (size_t k = 0; k < d; ++k) x[i][k] += more[i][k]; };
    for (int layer = 0; layer < kLayers; ++layer) {
      const std::string p = "lm.blocks." + std::to_string(layer) + ".";
      const Rows look = times(norm(x, p + "ln1"), p + "qkv.weight", p + "qkv.bias");
      Rows found(n, std::vector<double>(d, 0.0));
      for (size_t i = 0; i < n; ++i)
        for (size_t h = 0; h < kHeads; ++h) {
          std::vector<double> w(i + 1);
          double sum = 0;
          for (size_t j = 0; j <= i; ++j) {
            double dot = 0;
            for (size_t k = 0; k < 64; ++k) dot += look[i][h * 64 + k] * look[j][d + h * 64 + k];
            sum += w[j] = std::exp(dot / 8);
          }
          for (size_t j = 0; j <= i; ++j)
            for (size_t k = 0; k < 64; ++k) found[i][h * 64 + k] += w[j] / sum * look[j][2 * d + h * 64 + k];
        }
      add(times(found, p + "proj.weight", p + "proj.bias"));
      Rows up = times(norm(x, p + "ln2"), p + "ff.0.weight", p + "ff.0.bias");
      for (auto& row : up) for (double& v : row) v *= 0.5 * (1 + std::erf(v / std::sqrt(2.0)));
      add(times(up, p + "ff.2.weight", p + "ff.2.bias"));
    }
    const Rows last = times(norm(x, "lm.ln"), "onnx::MatMul_9", "");
    double total = 0;
    for (size_t i = context.size(); i < n; ++i) {
      double whole = 0;
      for (double v : last[i]) whole += std::exp(v);
      total += last[i][static_cast<size_t>(tokens[i + 1])] - std::log(whole);
    }
    return total;
  }
};

class RerankModelTest : public ::testing::Test {
 protected:
  std::string Write(const std::string& bytes) {
    const std::string name = ::testing::TempDir() + "t9_rerank_model_test.onnx";
    std::ofstream(name, std::ios::binary).write(bytes.data(), static_cast<std::streamsize>(bytes.size()));
    return name;
  }
  std::vector<int32_t> Some(size_t n) {
    std::vector<int32_t> out;
    for (size_t i = 0; i < n; ++i) out.push_back(static_cast<int32_t>(4 + random_() % (kVocabulary - 4)));
    return out;
  }
  void TearDown() override { std::remove((::testing::TempDir() + "t9_rerank_model_test.onnx").c_str()); }
  const Model model_;
  std::mt19937 random_{7};
};

TEST_F(RerankModelTest, GivesTheNumbersOfTheNetworkWrittenOutPlainly) {
  for (const bool numbered : {false, true}) for (const bool raw : {true, false}) {
    const auto own = cyime::T9RerankModel::Load(Write(model_.File(raw, numbered)));
    ASSERT_TRUE(own);
    EXPECT_EQ(own->vocabulary(), static_cast<size_t>(kVocabulary));
    EXPECT_EQ(own->places(), static_cast<size_t>(kPlaces));
    for (size_t before : {0u, 5u}) {
      const auto context = Some(before);
      std::vector<std::vector<int32_t>> texts;
      for (size_t i = 0; i < 9; ++i) {
        auto text = i ? texts[i / 2] : Some(6);
        text.resize(4 + i / 2);
        for (size_t k = i % 5; k < text.size(); ++k) text[k] = Some(1)[0];
        texts.push_back(text);
      }
      const auto scores = own->Score(context, texts);
      for (size_t i = 0; i < texts.size(); ++i) {
        const double want = model_.Plain(context, texts[i]);
        EXPECT_LT(want, -4.0);  // the network says something
        EXPECT_NEAR(scores[i], want, 0.02 * static_cast<double>(texts[i].size())) << i << " after " << before;
      }
    }
  }
}

// Half a byte holds -7..7 as they are: every matrix, output and input at its place, the head's own row included.
TEST_F(RerankModelTest, InHalfTheRoomSmallWeightsGiveTheSameNumbers) {
  Model small;
  for (const auto& name : Model::Matrices()) {
    Table& t = small.tables.at(name);
    for (int8_t& q : t.q) q = static_cast<int8_t>(std::max(-7, std::min(7, q / 6)));
    t.scale *= 6;
  }
  const auto whole = cyime::T9RerankModel::Load(Write(small.File()));
  const auto half = cyime::T9RerankModel::Load(Write(small.File()), true);
  ASSERT_TRUE(whole && half);
  for (size_t before : {0u, 5u}) {
    const auto context = Some(before);
    std::vector<std::vector<int32_t>> texts;
    for (size_t i = 0; i < 9; ++i) texts.push_back(Some(1 + i));
    EXPECT_EQ(whole->Score(context, texts), half->Score(context, texts));
  }
}

// The largest weights there are stay on their side: 7 steps of 19 would wrap round in a signed byte. 126 beside multiples of
// 18 fits as it is; 127 beside multiples of 19 looks as if 19 were the step (it gave -123 until 2026-12-26).
TEST_F(RerankModelTest, InHalfTheRoomTheLargestWeightsDoNotWrapRound) {
  for (const int top : {126, 127}) {
    Model large;
    for (const auto& name : Model::Matrices()) {
      Table& t = large.tables.at(name);
      // Steps differ from one share to the next, and from one output to the next: 18 where there is a largest one, 1 elsewhere.
      for (int r = 0; r < t.rows; ++r)
        for (int c = 0; c < t.columns; ++c) {
          int8_t& q = t.q[static_cast<size_t>(r * t.columns + c)];
          const bool wide = (r / 32 + c) % 3 == 0;
          const int seventh = std::max(-7, std::min(7, q / 9));
          q = static_cast<int8_t>(wide ? (r % 32 == 5 ? (c % 2 ? top : -top) : (top == 127 ? 19 : 18) * (seventh / 2)) : seventh);
        }
      t.scale *= 0.7f;
    }
    const auto whole = cyime::T9RerankModel::Load(Write(large.File()));
    const auto half = cyime::T9RerankModel::Load(Write(large.File()), true);
    ASSERT_TRUE(whole && half);
    const std::vector<std::vector<int32_t>> texts{Some(9), Some(6), Some(3)};
    const auto a = whole->Score({}, texts), b = half->Score({}, texts);
    for (size_t i = 0; i < texts.size(); ++i) {
      if (top == 126) EXPECT_EQ(a[i], b[i]);
      else EXPECT_NEAR(a[i], b[i], 0.1 * static_cast<double>(texts[i].size()));  // 127 becomes 126, not -123
    }
  }
}

// Larger ones are cut to sixteen steps for each 32: a little off, and the same whatever was read before.
TEST_F(RerankModelTest, InHalfTheRoomLargeWeightsAreCloseToTheNetwork) {
  const auto own = cyime::T9RerankModel::Load(Write(model_.File()), true);
  const auto fresh = cyime::T9RerankModel::Load(Write(model_.File()), true);
  ASSERT_TRUE(own && fresh);
  double off = 0, all = 0;
  for (int turn = 0; turn < 20; ++turn) {
    const auto context = Some(static_cast<size_t>(turn % 3 * 4));
    const std::vector<std::vector<int32_t>> texts{Some(9), Some(9), Some(4)};
    const auto scores = own->Score(context, texts);
    for (size_t i = 0; i < texts.size(); ++i) {
      const double want = model_.Plain(context, texts[i]);
      off += std::abs(scores[i] - want);
      all += static_cast<double>(texts[i].size());
      fresh->Forget();
      EXPECT_EQ(scores[i], fresh->Score(context, {texts[i]})[0]);
    }
  }
  EXPECT_LT(off / all, 0.12);  // ln, a character
  EXPECT_GT(off / all, 0.002);  // it was cut
}

TEST_F(RerankModelTest, WhatWasReadBeforeChangesNoNumber) {
  const auto own = cyime::T9RerankModel::Load(Write(model_.File()));
  const auto fresh = cyime::T9RerankModel::Load(Write(model_.File()));
  ASSERT_TRUE(own && fresh);
  auto typed = Some(3);
  for (int key = 0; key < 90; ++key) {  // typing on: the memory fills up and is dropped along the way
    if (typed.size() > 25) typed = Some(3);
    typed.push_back(Some(1)[0]);
    std::vector<std::vector<int32_t>> texts;
    for (int i = 0; i < 7; ++i) {
      texts.push_back(typed);
      texts.back()[typed.size() - 1 - static_cast<size_t>(i) % 3] = Some(1)[0];
    }
    const auto context = key % 30 < 15 ? std::vector<int32_t>() : std::vector<int32_t>{9, 8, 7};
    const auto together = own->Score(context, texts);
    for (size_t i = 0; i < texts.size(); ++i) {
      fresh->Forget();
      EXPECT_EQ(together[i], fresh->Score(context, {texts[i]})[0]);
    }
  }
}

TEST_F(RerankModelTest, ReadsWhatIsSharedOnce) {
  const auto own = cyime::T9RerankModel::Load(Write(model_.File()));
  ASSERT_TRUE(own);
  own->Score({}, {{10, 11, 12, 13}, {10, 11, 12, 14}});
  EXPECT_EQ(own->last_read(), 4u);  // <s> 10 11 12: the last character is asked for, not read
  own->Score({}, {{10, 11, 12, 13}, {10, 11, 12, 14}});
  EXPECT_EQ(own->last_read(), 0u);
  own->Score({}, {{10, 11, 12, 13, 15}, {10, 11, 12, 14, 15}});
  EXPECT_EQ(own->last_read(), 2u);
}

TEST_F(RerankModelTest, StoppedHalfWayKeepsNothingHalfRead) {
  const auto own = cyime::T9RerankModel::Load(Write(model_.File()));
  const auto fresh = cyime::T9RerankModel::Load(Write(model_.File()));
  ASSERT_TRUE(own && fresh);
  const std::vector<int32_t> context{9, 8, 7};
  const std::vector<std::vector<int32_t>> texts{{10, 11, 12, 13}, {10, 11, 12, 14, 15}, {16, 17, 18, 19}};
  for (int asked = 0; asked <= kLayers; ++asked) {  // stopped before the first layer, before the next ones, before the head
    own->Forget();
    own->Score(context, {{10, 11, 20, 21}});  // something read before, which a stop must not spoil either
    int times = 0;
    const auto stopped = own->Score(context, texts, [&] { return times++ >= asked; });
    for (double v : stopped) EXPECT_TRUE(std::isnan(v)) << asked;
    EXPECT_GT(times, 0);
    const auto again = own->Score(context, texts);
    for (size_t i = 0; i < texts.size(); ++i) EXPECT_EQ(again[i], fresh->Score(context, {texts[i]})[0]) << asked;
  }
  own->Forget();
  int asked = 0;
  const auto whole = own->Score(context, texts, [&] { ++asked; return false; });  // never stopping: the same numbers
  EXPECT_GT(asked, 1);
  for (size_t i = 0; i < texts.size(); ++i) EXPECT_EQ(whole[i], fresh->Score(context, {texts[i]})[0]);
}

TEST_F(RerankModelTest, LeavesOutWhatItCannotRead) {
  const auto own = cyime::T9RerankModel::Load(Write(model_.File()));
  ASSERT_TRUE(own);
  const auto scores = own->Score({}, {{}, Some(kPlaces + 1), Some(kPlaces), {10, kVocabulary, 11}, {10, -1, 11}, {10, 11}});
  EXPECT_TRUE(std::isnan(scores[0]) && std::isnan(scores[1]) && std::isnan(scores[3]) && std::isnan(scores[4]));
  EXPECT_TRUE(std::isfinite(scores[2]) && std::isfinite(scores[5]));
}

TEST_F(RerankModelTest, NumbersOutOfRangeGiveNoScore) {
  Model huge;
  huge.tables["lm.blocks.0.proj.weight"].scale = 1e38f;
  const auto own = cyime::T9RerankModel::Load(Write(huge.File()));
  ASSERT_TRUE(own);
  EXPECT_FALSE(std::isfinite(own->Score({}, {{10, 11, 12, 13}})[0]));
}

TEST_F(RerankModelTest, AnyOtherFileIsLeftToOnnxRuntime) {
  EXPECT_FALSE(cyime::T9RerankModel::Load(::testing::TempDir() + "t9_rerank_model_test_missing.onnx"));
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write("")));
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write("not a model")));
  const std::string whole = model_.File();
  for (size_t cut = 1; cut < 24; ++cut) EXPECT_FALSE(cyime::T9RerankModel::Load(Write(whole.substr(0, whole.size() * cut / 24))));
  for (const char* op : {"Erf", "Softmax", "MatMulInteger", "LayerNormalization"}) {
    Model other;
    ++other.operations[op];
    EXPECT_FALSE(cyime::T9RerankModel::Load(Write(other.File()))) << op;
  }
  Model relu;
  relu.operations["Relu"] = 1;
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write(relu.File())));
  Model missing;
  missing.floats.erase("lm.blocks.1.ln2.bias");
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write(missing.File())));
  Model wrong;
  wrong.tables["lm.blocks.0.ff.0.weight"].rows /= 2;
  wrong.tables["lm.blocks.0.ff.0.weight"].columns *= 2;
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write(wrong.File())));
  Model narrow;  // the same tables read by four heads of 32
  narrow.heads = 4;
  narrow.head_width = 32;
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write(narrow.File())));
  Model norm;
  norm.epsilon = 1e-6f;
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write(norm.File())));
  Model broken;
  broken.floats["lm.ln.weight"][3] = NAN;
  EXPECT_FALSE(cyime::T9RerankModel::Load(Write(broken.File())));
}

}  // namespace
