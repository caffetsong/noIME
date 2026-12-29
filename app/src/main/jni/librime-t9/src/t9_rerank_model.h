// The sentence rerank model (t9_rerank.onnx, a small character transformer) computed here instead of by ONNX Runtime.
// The refinement scores 20 to 30 sentences that share most of their beginnings; ONNX Runtime reads every character once
// for each character that may follow it, attends over the whole table of characters although each one only looks back at
// its own sentence, and starts over at every pause. This class reads each beginning once and keeps it for the next call.
#pragma once
#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <functional>
#include <memory>
#include <vector>

namespace cyime {

class T9RerankModel {
 public:
  // The weights come from the exported model file itself (int8 matrices, float norms and biases). Null when the file is
  // anything else than that network, down to the count of its operations, and on x86 without AVX2, where it would be ten
  // times slower: the caller then uses ONNX Runtime.
  // `half`: the matrices in half a byte a weight instead of one, opened as they are needed. A little over half the memory
  // (a 55 MB file: 32 MB) for about the same time and slightly other numbers, see DEVELOPMENT.md「第二个整句模型在内存里只占一半」.
  static std::unique_ptr<T9RerankModel> Load(const std::filesystem::path& onnx_file, bool half = false);
  ~T9RerankModel();

  // ln P of each text after `context` (both as token numbers, without <s>); the characters added up. NaN for an empty
  // text and for one longer than the model has places for. The same numbers whatever was scored before and beside it.
  // `stop`, asked between layers: true gives up at once, every text NaN, and nothing half read is kept (the second
  // model takes a layer of its six where a key would otherwise wait for all of them).
  std::vector<double> Score(const std::vector<int32_t>& context, const std::vector<std::vector<int32_t>>& texts,
                            const std::function<bool()>& stop = {});

  size_t vocabulary() const { return vocabulary_; }
  size_t places() const { return places_; }
  // Characters read by the last call (the rest was remembered).
  size_t last_read() const { return last_read_; }
  // Forgets what earlier calls read.
  void Forget();
  // How many characters may be remembered from one call to the next (a search from left to right asks for more than the
  // usual number while it runs); 0 is the usual number, and what is over it is forgotten at once.
  void Remember(size_t characters);

 private:
  struct Matrix;
  struct Layer;
  struct Tree;
  T9RerankModel();
  std::vector<double> ReadAndWeigh(const std::vector<int32_t>& context, const std::vector<std::vector<int32_t>>& texts,
                                   const std::function<bool()>& stop);
  bool Read(size_t from, const std::function<bool()>& stop);  // false: stopped
  void Weigh(const std::vector<int32_t>& nodes);
  size_t vocabulary_ = 0, places_ = 0, width_ = 0, last_read_ = 0, kept_ = 0;
  std::vector<float> embedding_scale_;
  std::vector<int8_t> embedding_;
  std::vector<float> place_;
  std::vector<Layer> layers_;
  std::vector<float> last_gain_, last_bias_;
  std::unique_ptr<Matrix> head_;
  std::unique_ptr<Tree> tree_;
};

}  // namespace cyime
