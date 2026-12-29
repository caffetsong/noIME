#pragma once
// 删掉的现算整句不再排第一（2026-12-12「实体键盘错长句删不掉」）。引擎现拼的整句（rime::Sentence，两个词以上）不在词库、
// 也没有学习记录，「忘记」什么都删不掉，同一串编码再打还是它排第一。用户删它时安卓端把「编码<TAB>整句」记进 Rime 用户目录的
// cyime_sentence_block.txt（SentenceBlockList.kt，只有它写），这里只读：同一串编码下这条整句若排在前 kKeep 位，挪到第 kKeep
// 个别的候选后面（不够就放最后），不删，用户仍能手选；手选上屏一次安卓端就把这一行去掉。词库词、用户词、固定的词不动。
// 编码是候选盖住的那段输入去掉 ' 和空格（和 cyime_pins 一样，九键就是数字）。
// Shared by CyIME Android (app/src/main/jni/librime_jni) and CyIME Windows (third_party/cyime-engine/policy); keep both
// copies identical. No librime types here, so the rules can be tested without the engine (test/sentence_block_test.cc).
#include <cstddef>
#include <filesystem>
#include <fstream>
#include <map>
#include <mutex>
#include <set>
#include <sstream>
#include <string>
#include <vector>

namespace cyime::sentence_block {

// A blocked sentence goes after this many other candidates (it shows at place kKeep + 1 at the earliest).
constexpr std::size_t kKeep = 6;

// The code of a candidate: its span of the input without the ' and space delimiters.
inline std::string NormalizeCode(const std::string& input) {
  std::string code;
  for (const char c : input)
    if (c != '\'' && c != ' ') code.push_back(c);
  return code;
}

// The file as SentenceBlockList.kt writes it: "code<TAB>text" lines; # comments, blank and malformed lines skipped.
inline std::map<std::string, std::set<std::string>> Parse(const std::string& content) {
  std::map<std::string, std::set<std::string>> blocked;
  std::size_t begin = 0;
  while (begin < content.size()) {
    auto end = content.find('\n', begin);
    if (end == std::string::npos) end = content.size();
    std::string line = content.substr(begin, end - begin);
    begin = end + 1;
    if (!line.empty() && line.back() == '\r') line.pop_back();
    if (line.empty() || line.front() == '#') continue;
    const auto tab = line.find('\t');
    if (tab == std::string::npos || tab == 0 || tab + 1 >= line.size()) continue;
    const auto text = line.substr(tab + 1);
    if (text.find('\t') != std::string::npos) continue;
    blocked[NormalizeCode(line.substr(0, tab))].insert(text);
  }
  return blocked;
}

// The new order of the candidates read so far: indexes, every candidate that is not blocked in its order, then the
// blocked ones. The reader stops after kKeep candidates that are not blocked (or at the end of the menu), so a blocked
// sentence lands right after the kKeep-th other candidate, or last when the menu has fewer.
inline std::vector<std::size_t> Demote(const std::vector<bool>& blocked) {
  std::vector<std::size_t> order;
  for (std::size_t i = 0; i < blocked.size(); ++i)
    if (!blocked[i]) order.push_back(i);
  for (std::size_t i = 0; i < blocked.size(); ++i)
    if (blocked[i]) order.push_back(i);
  return order;
}

// The file's name in the Rime user directory, the same name SentenceBlockList.FILE_NAME writes.
constexpr char kFileName[] = "cyime_sentence_block.txt";

// <user_dir>/cyime_sentence_block.txt; user_dir is the Rime user directory the engine was started with
// (RimeEngine.userDataDir, the directory SentenceBlockList.kt is given).
inline std::filesystem::path FilePath(const std::string& user_dir) {
  return std::filesystem::u8path(user_dir) / kFileName;
}

// The file read through a cache: read again only when its modification time or size changed; no file, nothing
// blocked. Nothing is read before Open (the engine calls it once with the user directory, candidate_pins.cc).
class BlockFile {
 public:
  void Open(const std::string& user_dir) {
    std::lock_guard<std::mutex> lock(mutex_);
    path_ = FilePath(user_dir);
    loaded_ = false;
    blocked_.clear();
  }
  // The sentences/candidates blocked for `code` (empty when none).
  std::set<std::string> For(const std::string& code) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!RefreshLocked() || code.empty()) return {};
    const auto found = blocked_.find(code);
    return found == blocked_.end() ? std::set<std::string>() : found->second;
  }
  bool HasAny() {
    std::lock_guard<std::mutex> lock(mutex_);
    return RefreshLocked() && !blocked_.empty();
  }
  bool Contains(const std::string& code, const std::string& text) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!RefreshLocked() || code.empty() || text.empty()) return false;
    const auto found = blocked_.find(code);
    return found != blocked_.end() && found->second.count(text) > 0;
  }

 private:
  bool RefreshLocked() {
    if (path_.empty()) return false;
    std::error_code error;
    const auto time = std::filesystem::last_write_time(path_, error);
    if (error) {  // no file: nothing blocked
      blocked_.clear();
      loaded_ = false;
      return false;
    }
    const auto size = std::filesystem::file_size(path_, error);
    if (!loaded_ || time != time_ || (!error && size != size_)) {
      std::ifstream in(path_, std::ios::binary);
      std::stringstream content;
      content << in.rdbuf();
      blocked_ = Parse(content.str());
      time_ = time;
      size_ = error ? 0 : size;
      loaded_ = true;
    }
    return true;
  }
  std::mutex mutex_;
  std::filesystem::path path_;
  std::filesystem::file_time_type time_{};
  std::uintmax_t size_ = 0;
  bool loaded_ = false;
  std::map<std::string, std::set<std::string>> blocked_;
};
}  // namespace cyime::sentence_block
