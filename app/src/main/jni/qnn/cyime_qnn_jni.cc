#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <memory>
#include <mutex>
#include <numeric>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#if !defined(_WIN32)
#include <dirent.h>
#include <dlfcn.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

#define LOG_TAG "CyIME-QnnJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#if defined(CYIME_ENABLE_QNN) && CYIME_ENABLE_QNN == 1

#include "QnnInterface.h"
#include "System/QnnSystemInterface.h"

namespace {

using QnnInterfaceGetProvidersFn = Qnn_ErrorHandle_t (*)(
    const QnnInterface_t*** provider_list, uint32_t* num_providers);
using QnnSystemInterfaceGetProvidersFn = Qnn_ErrorHandle_t (*)(
    const QnnSystemInterface_t*** provider_list, uint32_t* num_providers);

struct GraphInfo {
  Qnn_GraphHandle_t graph;
  char* graph_name;
  Qnn_Tensor_t* input_tensors;
  uint32_t num_input_tensors;
  Qnn_Tensor_t* output_tensors;
  uint32_t num_output_tensors;
};

struct GraphConfigInfo {
  char* graph_name;
  const QnnGraph_Config_t** graph_configs;
};

using ComposeGraphsFn = Qnn_ErrorHandle_t (*)(
    Qnn_BackendHandle_t backend_handle, QNN_INTERFACE_VER_TYPE interface,
    Qnn_ContextHandle_t context_handle,
    const GraphConfigInfo** graphs_config_info,
    uint32_t num_graphs_config_info, GraphInfo*** graphs_info,
    uint32_t* num_graphs_info, bool debug, QnnLog_Callback_t log_callback,
    QnnLog_Level_t max_log_level);

using FreeGraphInfoFn = Qnn_ErrorHandle_t (*)(GraphInfo***, uint32_t num_graphs_info);

void QnnLogCallback(const char* fmt, QnnLog_Level_t level, uint64_t /*timestamp*/, va_list args) {
  if (level > QNN_LOG_LEVEL_WARN) return;
  char buf[512];
  vsnprintf(buf, sizeof(buf), fmt, args);
  if (level == QNN_LOG_LEVEL_ERROR) {
    LOGE("QNN: %s", buf);
  } else {
    LOGW("QNN: %s", buf);
  }
}

// Android 14+ W^X dynamic code loading requires app-storage .so files to be non-writable (0444).
void EnsureReadOnlySo(const std::string& path) {
  struct stat st {};
  if (stat(path.c_str(), &st) == 0 && (st.st_mode & 0222) != 0) {
    chmod(path.c_str(), 0444);
  }
}

bool FileExistsNonEmpty(const std::string& path) {
  struct stat st {};
  return !path.empty() && stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0;
}

std::vector<uint8_t> ReadBinaryFile(const std::string& path) {
  FILE* fp = fopen(path.c_str(), "rb");
  if (!fp) return {};
  if (fseek(fp, 0, SEEK_END) != 0) {
    fclose(fp);
    return {};
  }
  const long sz = ftell(fp);
  if (sz <= 0 || fseek(fp, 0, SEEK_SET) != 0) {
    fclose(fp);
    return {};
  }
  std::vector<uint8_t> buf(static_cast<size_t>(sz));
  const size_t n = fread(buf.data(), 1, buf.size(), fp);
  fclose(fp);
  if (n != buf.size()) return {};
  return buf;
}

uint32_t DataTypeBytes(Qnn_DataType_t type) {
  switch (type) {
    case QNN_DATATYPE_INT_8:
    case QNN_DATATYPE_UINT_8:
    case QNN_DATATYPE_SFIXED_POINT_8:
    case QNN_DATATYPE_UFIXED_POINT_8:
    case QNN_DATATYPE_BOOL_8:
      return 1;
    case QNN_DATATYPE_INT_16:
    case QNN_DATATYPE_UINT_16:
    case QNN_DATATYPE_FLOAT_16:
    case QNN_DATATYPE_SFIXED_POINT_16:
    case QNN_DATATYPE_UFIXED_POINT_16:
      return 2;
    case QNN_DATATYPE_INT_32:
    case QNN_DATATYPE_UINT_32:
    case QNN_DATATYPE_FLOAT_32:
    case QNN_DATATYPE_SFIXED_POINT_32:
    case QNN_DATATYPE_UFIXED_POINT_32:
      return 4;
    case QNN_DATATYPE_INT_64:
    case QNN_DATATYPE_UINT_64:
    case QNN_DATATYPE_FLOAT_64:
      return 8;
    default:
      return 0;
  }
}

uint32_t TensorByteSize(const uint32_t* dims, uint32_t rank, Qnn_DataType_t type) {
  if (!dims || rank == 0) return 0;
  uint64_t count = 1;
  for (uint32_t i = 0; i < rank; ++i) count *= dims[i];
  return static_cast<uint32_t>(count * DataTypeBytes(type));
}

void FreeOwnedTensor(Qnn_Tensor_t* t) {
  if (!t) return;
  if (t->version == QNN_TENSOR_VERSION_1) {
    free(const_cast<char*>(t->v1.name));
    delete[] t->v1.dimensions;
  } else if (t->version == QNN_TENSOR_VERSION_2) {
    free(const_cast<char*>(t->v2.name));
    delete[] t->v2.dimensions;
    delete[] t->v2.isDynamicDimensions;
  }
}

using OwnedTensorPtr = std::unique_ptr<Qnn_Tensor_t, void (*)(Qnn_Tensor_t*)>;

void DeleteOwnedTensor(Qnn_Tensor_t* t) {
  if (!t) return;
  FreeOwnedTensor(t);
  delete t;
}

template <typename T>
void CloneArray(const T* src, uint32_t n, T** dst) {
  if (!src || n == 0) {
    *dst = nullptr;
    return;
  }
  *dst = new T[n];
  std::copy(src, src + n, *dst);
}

void CopyQuantParams(const Qnn_QuantizeParams_t& src, Qnn_QuantizeParams_t& dst) {
  dst.encodingDefinition = src.encodingDefinition;
  dst.quantizationEncoding = src.quantizationEncoding;
  if (src.quantizationEncoding == QNN_QUANTIZATION_ENCODING_SCALE_OFFSET) {
    dst.scaleOffsetEncoding = src.scaleOffsetEncoding;
  }
}

bool CloneTensorInfo(const Qnn_Tensor_t& src, Qnn_Tensor_t& dst) {
  dst.version = src.version;
  if (src.version == QNN_TENSOR_VERSION_1) {
    dst.v1.id = src.v1.id;
    dst.v1.name = strdup(src.v1.name ? src.v1.name : "");
    dst.v1.type = src.v1.type;
    dst.v1.dataFormat = src.v1.dataFormat;
    dst.v1.dataType = src.v1.dataType;
    CopyQuantParams(src.v1.quantizeParams, dst.v1.quantizeParams);
    dst.v1.rank = src.v1.rank;
    CloneArray(src.v1.dimensions, src.v1.rank, &dst.v1.dimensions);
    dst.v1.memType = src.v1.memType;
    if (dst.v1.memType != QNN_TENSORMEMTYPE_RAW) return false;
    dst.v1.clientBuf.data = nullptr;
    dst.v1.clientBuf.dataSize = TensorByteSize(dst.v1.dimensions, dst.v1.rank, dst.v1.dataType);
    return dst.v1.clientBuf.dataSize > 0;
  }
  if (src.version == QNN_TENSOR_VERSION_2) {
    dst.v2.id = src.v2.id;
    dst.v2.name = strdup(src.v2.name ? src.v2.name : "");
    dst.v2.type = src.v2.type;
    dst.v2.dataFormat = src.v2.dataFormat;
    dst.v2.dataType = src.v2.dataType;
    CopyQuantParams(src.v2.quantizeParams, dst.v2.quantizeParams);
    dst.v2.rank = src.v2.rank;
    CloneArray(src.v2.dimensions, src.v2.rank, &dst.v2.dimensions);
    dst.v2.memType = src.v2.memType;
    if (dst.v2.memType != QNN_TENSORMEMTYPE_RAW) return false;
    dst.v2.clientBuf.data = nullptr;
    dst.v2.clientBuf.dataSize = TensorByteSize(dst.v2.dimensions, dst.v2.rank, dst.v2.dataType);
    CloneArray(src.v2.isDynamicDimensions, src.v2.rank, &dst.v2.isDynamicDimensions);
    dst.v2.sparseParams = src.v2.sparseParams;
    dst.v2.isProduced = src.v2.isProduced;
    return dst.v2.clientBuf.dataSize > 0;
  }
  return false;
}

uint16_t Float32ToFloat16(float f) {
  uint32_t bits = 0;
  std::memcpy(&bits, &f, sizeof(bits));
  const uint32_t sign = (bits >> 16) & 0x8000u;
  int32_t exp16 = static_cast<int32_t>((bits >> 23) & 0xFFu) - 127 + 15;
  uint32_t mant = bits & 0x7FFFFFu;
  if (exp16 <= 0) {
    if (exp16 < -10) return static_cast<uint16_t>(sign);
    mant = (mant | 0x800000u) >> (1 - exp16);
    return static_cast<uint16_t>(sign | (mant >> 13));
  }
  if (exp16 >= 31) return static_cast<uint16_t>(sign | 0x7C00u);
  return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp16) << 10) | (mant >> 13));
}

float Float16ToFloat32(uint16_t h) {
  const uint32_t sign = static_cast<uint32_t>(h & 0x8000u) << 16;
  uint32_t exp16 = (h >> 10) & 0x1Fu;
  uint32_t mant = h & 0x3FFu;
  uint32_t bits = 0;
  if (exp16 == 0) {
    if (mant == 0) {
      bits = sign;
    } else {
      exp16 = 127 - 15 + 1;
      while ((mant & 0x400u) == 0) {
        mant <<= 1;
        --exp16;
      }
      mant &= 0x3FFu;
      bits = sign | (exp16 << 23) | (mant << 13);
    }
  } else if (exp16 == 31) {
    bits = sign | 0x7F800000u | (mant << 13);
  } else {
    bits = sign | ((exp16 - 15 + 127) << 23) | (mant << 13);
  }
  float out = 0.0f;
  std::memcpy(&out, &bits, sizeof(out));
  return out;
}

// Keep preloaded HTP Stub/Prepare libraries open for process lifetime so FastRPC/HTP
// teardown never calls into an unmapped stub library during dlclose.
std::mutex g_preload_mutex;
std::unordered_map<std::string, void*> g_preloaded_libs;

void PreloadRuntimeStubs(const std::string& runtime_dir, bool need_prepare) {
  std::lock_guard<std::mutex> lock(g_preload_mutex);
  DIR* dir = opendir(runtime_dir.c_str());
  if (!dir) return;
  std::vector<std::string> stubs;
  bool has_ubwcd = false;
  bool has_prepare = false;
  while (dirent* ent = readdir(dir)) {
    std::string name(ent->d_name);
    if (name.size() > 14 && name.rfind("libQnnHtpV", 0) == 0 &&
        name.find("Stub.so") != std::string::npos) {
      stubs.push_back(runtime_dir + "/" + name);
    } else if (name == "libUbwcD.so") {
      has_ubwcd = true;
    } else if (name == "libQnnHtpPrepare.so") {
      has_prepare = true;
    }
  }
  closedir(dir);

  auto load_global = [](const std::string& full) {
    if (g_preloaded_libs.count(full)) return;
    EnsureReadOnlySo(full);
    void* h = dlopen(full.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (h) {
      g_preloaded_libs.emplace(full, h);
    } else {
      LOGW("Optional preload skipped for %s: %s", full.c_str(), dlerror());
    }
  };

  for (const auto& s : stubs) load_global(s);
  if (need_prepare) {
    if (has_ubwcd) load_global(runtime_dir + "/libUbwcD.so");
    if (has_prepare) load_global(runtime_dir + "/libQnnHtpPrepare.so");
  }
}

class QnnSenseVoiceSession {
 public:
  QnnSenseVoiceSession() = default;

  ~QnnSenseVoiceSession() {
    if (backend_initialized_) {
      if (context_handle_ && qnn_interface_.contextFree) {
        qnn_interface_.contextFree(context_handle_, nullptr);
      }
      if (device_handle_ && qnn_interface_.deviceFree) {
        qnn_interface_.deviceFree(device_handle_);
      }
      if (backend_handle_ && qnn_interface_.backendFree) {
        qnn_interface_.backendFree(backend_handle_);
      }
      if (log_handle_ && qnn_interface_.logFree) {
        qnn_interface_.logFree(log_handle_);
      }
    }
    if (model_lib_handle_) dlclose(model_lib_handle_);
    if (system_lib_handle_) dlclose(system_lib_handle_);
    if (backend_lib_handle_) dlclose(backend_lib_handle_);
  }

  bool Init(const std::string& runtime_dir,
            const std::string& model_so_path,
            const std::string& context_bin_path,
            bool save_context_bin) {
    const std::string backend_lib = runtime_dir + "/libQnnHtp.so";
    const std::string system_lib = runtime_dir + "/libQnnSystem.so";
    if (!FileExistsNonEmpty(backend_lib)) {
      LOGE("Missing QNN HTP backend: %s", backend_lib.c_str());
      return false;
    }

    const bool has_context_bin = FileExistsNonEmpty(context_bin_path);
    const bool has_model_so = FileExistsNonEmpty(model_so_path);
    if (!has_context_bin && !has_model_so) {
      LOGE("Neither context binary (%s) nor model lib (%s) exists",
           context_bin_path.c_str(), model_so_path.c_str());
      return false;
    }

    const std::string adsp = runtime_dir +
        ";/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/dsp";
    setenv("ADSP_LIBRARY_PATH", adsp.c_str(), 1);

    PreloadRuntimeStubs(runtime_dir, /*need_prepare=*/!has_context_bin);
    EnsureReadOnlySo(backend_lib);

    backend_lib_handle_ = dlopen(backend_lib.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!backend_lib_handle_) {
      LOGE("dlopen(%s) failed: %s", backend_lib.c_str(), dlerror());
      return false;
    }

    auto get_providers = reinterpret_cast<QnnInterfaceGetProvidersFn>(
        dlsym(backend_lib_handle_, "QnnInterface_getProviders"));
    if (!get_providers) {
      LOGE("dlsym(QnnInterface_getProviders) failed: %s", dlerror());
      return false;
    }

    const QnnInterface_t** providers = nullptr;
    uint32_t num_providers = 0;
    if (get_providers(&providers, &num_providers) != QNN_SUCCESS ||
        !providers || num_providers == 0) {
      LOGE("QnnInterface_getProviders returned 0 providers");
      return false;
    }
    qnn_interface_ = providers[0]->QNN_INTERFACE_VER_NAME;

    if (qnn_interface_.logCreate(QnnLogCallback, QNN_LOG_LEVEL_WARN, &log_handle_) != QNN_SUCCESS) {
      LOGW("QNN logCreate failed; continuing without log handle");
      log_handle_ = nullptr;
    }
    if (qnn_interface_.backendCreate(log_handle_, nullptr, &backend_handle_) != QNN_SUCCESS) {
      LOGE("QNN backendCreate failed");
      return false;
    }
    // Intentionally leave HTP at default DCVS clocks (htp_perf_mode = false):
    // SM8450 benchmark measured 138 mJ/utt (1/8.5 of CPU 1176 mJ) & 41 ms CPU time without CDSP reset risk.
    if (qnn_interface_.deviceCreate &&
        qnn_interface_.deviceCreate(log_handle_, nullptr, &device_handle_) != QNN_SUCCESS) {
      LOGE("QNN deviceCreate failed");
      return false;
    }
    backend_initialized_ = true;

    bool loaded = false;
    if (has_context_bin && FileExistsNonEmpty(system_lib)) {
      loaded = LoadFromContextBinary(context_bin_path, system_lib);
      if (!loaded && has_model_so) {
        LOGW("Context binary load failed; falling back to model lib compilation");
      }
    }
    if (!loaded) {
      if (!has_model_so) return false;
      if (!LoadFromModelSo(model_so_path)) return false;
      if (save_context_bin && !context_bin_path.empty()) {
        SaveContextBinaryAtomically(context_bin_path);
      }
    }

    return ValidateAndAllocateBuffers();
  }

  int32_t expected_frames() const { return expected_frames_; }

  int32_t RunTopK(const float* raw_fbank_80,
                  int32_t num_fbank_frames,
                  int32_t language_id,
                  int32_t text_norm_id,
                  int32_t top_k,
                  int32_t* out_tag_event,
                  int32_t* out_top_ids,
                  float* out_top_log_probs,
                  float* out_blank_log_probs) {
    std::lock_guard<std::mutex> lock(run_mutex_);
    if (num_fbank_frames <= 0 || expected_frames_ <= 0 || top_k <= 0) return -1;

    const int32_t actual_lfr = 1 + (num_fbank_frames - 1) / kWindowShift;
    const int32_t valid_frames = std::min(actual_lfr, expected_frames_);

    // ApplyLfrForFixedShape: window_size = 7, window_shift = 6, left_context = 3, zero-padded to expected_frames_.
    std::fill(lfr_buf_.begin(), lfr_buf_.end(), 0.0f);
    for (int32_t i = 0; i < valid_frames; ++i) {
      float* dst_row = lfr_buf_.data() + static_cast<size_t>(i) * kLfrDim;
      for (int32_t j = 0; j < kWindowSize; ++j) {
        int32_t src_idx = i * kWindowShift + j - 3;
        if (src_idx < 0) src_idx = 0;
        if (src_idx >= num_fbank_frames) src_idx = num_fbank_frames - 1;
        const float* src = raw_fbank_80 + static_cast<size_t>(src_idx) * kInputMels;
        std::memcpy(dst_row + static_cast<size_t>(j) * kInputMels,
                    src, kInputMels * sizeof(float));
      }
    }

    if (!FillFloatInput(tensor_x_, lfr_buf_.data(), static_cast<size_t>(expected_frames_) * kLfrDim)) {
      LOGE("Failed to fill QNN input tensor 'x'");
      return -1;
    }
    const int32_t prompt[4] = {language_id, 1, 2, text_norm_id};
    if (!FillInt32Input(tensor_prompt_, prompt, 4)) {
      LOGE("Failed to fill QNN input tensor 'prompt'");
      return -1;
    }

    std::vector<Qnn_Tensor_t> in_raw;
    std::vector<Qnn_Tensor_t> out_raw;
    in_raw.reserve(inputs_.size());
    out_raw.reserve(outputs_.size());
    for (const auto& p : inputs_) in_raw.push_back(*p);
    for (const auto& p : outputs_) out_raw.push_back(*p);

    const auto ret = qnn_interface_.graphExecute(
        graph_handle_, in_raw.data(), static_cast<uint32_t>(in_raw.size()),
        out_raw.data(), static_cast<uint32_t>(out_raw.size()), nullptr, nullptr);
    if (ret != QNN_SUCCESS) {
      LOGE("QNN graphExecute failed: %d", static_cast<int>(ret));
      return -1;
    }

    // Extract tag (t = 0) and event (t = 2) argmax without decoding unused padding frames.
    if (!DecodeLogitRow(0, row_buf_.data()) || !std::isfinite(row_buf_[0])) return -1;
    out_tag_event[0] = ArgMaxRow(row_buf_.data(), vocab_size_);

    if (!DecodeLogitRow(2, row_buf_.data()) || !std::isfinite(row_buf_[0])) return -1;
    out_tag_event[1] = ArgMaxRow(row_buf_.data(), vocab_size_);

    for (int32_t f = 0; f < valid_frames; ++f) {
      if (!DecodeLogitRow(4 + f, row_buf_.data())) return -1;
      ExtractRowTopK(row_buf_.data(), vocab_size_, top_k,
                     out_top_ids + static_cast<size_t>(f) * top_k,
                     out_top_log_probs + static_cast<size_t>(f) * top_k,
                     &out_blank_log_probs[f]);
    }
    return valid_frames;
  }

 private:
  static constexpr int32_t kInputMels = 80;
  static constexpr int32_t kWindowSize = 7;
  static constexpr int32_t kWindowShift = 6;
  static constexpr int32_t kLfrDim = kInputMels * kWindowSize;  // 560

  static Qnn_TensorV1_t& V1(Qnn_Tensor_t* t) { return t->v1; }
  static const Qnn_TensorV1_t& V1(const Qnn_Tensor_t* t) { return t->v1; }

  bool LoadFromContextBinary(const std::string& context_bin_path, const std::string& system_lib) {
    EnsureReadOnlySo(system_lib);
    system_lib_handle_ = dlopen(system_lib.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!system_lib_handle_) {
      LOGE("dlopen(%s) failed: %s", system_lib.c_str(), dlerror());
      return false;
    }
    auto get_sys = reinterpret_cast<QnnSystemInterfaceGetProvidersFn>(
        dlsym(system_lib_handle_, "QnnSystemInterface_getProviders"));
    if (!get_sys) {
      LOGE("dlsym(QnnSystemInterface_getProviders) failed");
      return false;
    }
    const QnnSystemInterface_t** sys_providers = nullptr;
    uint32_t num_sys = 0;
    if (get_sys(&sys_providers, &num_sys) != QNN_SUCCESS || !sys_providers || num_sys == 0) {
      LOGE("QnnSystemInterface_getProviders failed");
      return false;
    }
    const auto sys_ifc = sys_providers[0]->QNN_SYSTEM_INTERFACE_VER_NAME;

    std::vector<uint8_t> bin = ReadBinaryFile(context_bin_path);
    if (bin.empty()) {
      LOGE("Empty or unreadable context binary: %s", context_bin_path.c_str());
      return false;
    }

    QnnSystemContext_Handle_t sys_ctx = nullptr;
    if (sys_ifc.systemContextCreate(&sys_ctx) != QNN_SUCCESS) {
      LOGE("systemContextCreate failed");
      return false;
    }
    const QnnSystemContext_BinaryInfo_t* bin_info = nullptr;
    Qnn_ContextBinarySize_t bin_info_size = 0;
    const auto info_ret = sys_ifc.systemContextGetBinaryInfo(
        sys_ctx, bin.data(), bin.size(), &bin_info, &bin_info_size);
    if (info_ret != QNN_SUCCESS || !bin_info ||
        bin_info->version != QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_3 ||
        bin_info->contextBinaryInfoV3.numGraphs == 0 ||
        !bin_info->contextBinaryInfoV3.graphs) {
      LOGE("Unsupported or corrupt context binary info (%d)", static_cast<int>(info_ret));
      sys_ifc.systemContextFree(sys_ctx);
      return false;
    }

    const auto& g0 = bin_info->contextBinaryInfoV3.graphs[0];
    if (g0.version != QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3) {
      LOGE("Unsupported graph info version: %d", static_cast<int>(g0.version));
      sys_ifc.systemContextFree(sys_ctx);
      return false;
    }
    const auto& gv3 = g0.graphInfoV3;
    const std::string graph_name = gv3.graphName ? gv3.graphName : "";
    if (!CaptureTensors(gv3.graphInputs, gv3.numGraphInputs,
                        gv3.graphOutputs, gv3.numGraphOutputs)) {
      sys_ifc.systemContextFree(sys_ctx);
      return false;
    }
    sys_ifc.systemContextFree(sys_ctx);

    if (qnn_interface_.contextCreateFromBinary(
            backend_handle_, device_handle_, nullptr,
            bin.data(), bin.size(), &context_handle_, nullptr) != QNN_SUCCESS) {
      LOGE("contextCreateFromBinary failed");
      inputs_.clear();
      outputs_.clear();
      name2tensor_.clear();
      return false;
    }
    if (qnn_interface_.graphRetrieve(context_handle_, graph_name.c_str(), &graph_handle_) != QNN_SUCCESS) {
      LOGE("graphRetrieve(%s) failed", graph_name.c_str());
      return false;
    }
    return true;
  }

  bool LoadFromModelSo(const std::string& model_so_path) {
    if (qnn_interface_.contextCreate(backend_handle_, device_handle_, nullptr, &context_handle_) != QNN_SUCCESS) {
      LOGE("QNN contextCreate failed");
      return false;
    }
    EnsureReadOnlySo(model_so_path);
    model_lib_handle_ = dlopen(model_so_path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!model_lib_handle_) {
      LOGE("dlopen(%s) failed: %s", model_so_path.c_str(), dlerror());
      return false;
    }
    auto compose_fn = reinterpret_cast<ComposeGraphsFn>(
        dlsym(model_lib_handle_, "QnnModel_composeGraphs"));
    auto free_fn = reinterpret_cast<FreeGraphInfoFn>(
        dlsym(model_lib_handle_, "QnnModel_freeGraphsInfo"));
    if (!compose_fn || !free_fn) {
      LOGE("dlsym QnnModel_composeGraphs/freeGraphsInfo failed");
      return false;
    }

    GraphInfo** graphs_info = nullptr;
    uint32_t graphs_count = 0;
    const auto comp_ret = compose_fn(
        backend_handle_, qnn_interface_, context_handle_,
        nullptr, 0, &graphs_info, &graphs_count,
        false, QnnLogCallback, QNN_LOG_LEVEL_WARN);
    if (comp_ret != QNN_SUCCESS || !graphs_info || graphs_count == 0) {
      LOGE("QnnModel_composeGraphs failed: %d", static_cast<int>(comp_ret));
      return false;
    }

    for (uint32_t i = 0; i < graphs_count; ++i) {
      const auto fin_ret = qnn_interface_.graphFinalize(graphs_info[i]->graph, nullptr, nullptr);
      if (fin_ret != QNN_SUCCESS) {
        LOGE("QNN graphFinalize failed: %d", static_cast<int>(fin_ret));
        free_fn(&graphs_info, graphs_count);
        return false;
      }
    }

    graph_handle_ = graphs_info[0]->graph;
    const bool ok = CaptureTensors(graphs_info[0]->input_tensors, graphs_info[0]->num_input_tensors,
                                   graphs_info[0]->output_tensors, graphs_info[0]->num_output_tensors);
    free_fn(&graphs_info, graphs_count);
    return ok;
  }

  void SaveContextBinaryAtomically(const std::string& path) {
    if (!qnn_interface_.contextGetBinarySize || !qnn_interface_.contextGetBinary) return;
    uint64_t req_size = 0;
    if (qnn_interface_.contextGetBinarySize(context_handle_, &req_size) != QNN_SUCCESS || req_size == 0) {
      LOGW("contextGetBinarySize failed");
      return;
    }
    std::vector<uint8_t> buf(static_cast<size_t>(req_size));
    uint64_t written = 0;
    if (qnn_interface_.contextGetBinary(context_handle_, buf.data(), req_size, &written) != QNN_SUCCESS ||
        written == 0 || written > req_size) {
      LOGW("contextGetBinary failed");
      return;
    }
    const std::string tmp = path + ".tmp";
    FILE* fp = fopen(tmp.c_str(), "wb");
    if (!fp) return;
    const size_t n = fwrite(buf.data(), 1, static_cast<size_t>(written), fp);
    fclose(fp);
    if (n == static_cast<size_t>(written)) {
      rename(tmp.c_str(), path.c_str());
      LOGI("Saved QNN context binary (%llu bytes) -> %s",
           static_cast<unsigned long long>(written), path.c_str());
    } else {
      unlink(tmp.c_str());
    }
  }

  bool CaptureTensors(const Qnn_Tensor_t* in_arr, uint32_t num_in,
                      const Qnn_Tensor_t* out_arr, uint32_t num_out) {
    inputs_.clear();
    outputs_.clear();
    name2tensor_.clear();
    if (!in_arr || !out_arr || num_in == 0 || num_out == 0) return false;

    for (uint32_t i = 0; i < num_in; ++i) {
      OwnedTensorPtr p(new Qnn_Tensor_t(QNN_TENSOR_INIT), &DeleteOwnedTensor);
      if (!CloneTensorInfo(in_arr[i], *p)) return false;
      const char* nm = (p->version == QNN_TENSOR_VERSION_2) ? p->v2.name : p->v1.name;
      name2tensor_[nm ? nm : ""] = p.get();
      inputs_.push_back(std::move(p));
    }
    for (uint32_t i = 0; i < num_out; ++i) {
      OwnedTensorPtr p(new Qnn_Tensor_t(QNN_TENSOR_INIT), &DeleteOwnedTensor);
      if (!CloneTensorInfo(out_arr[i], *p)) return false;
      const char* nm = (p->version == QNN_TENSOR_VERSION_2) ? p->v2.name : p->v1.name;
      name2tensor_[nm ? nm : ""] = p.get();
      outputs_.push_back(std::move(p));
    }
    return true;
  }

  static uint32_t RankOf(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.rank : t->v1.rank;
  }
  static const uint32_t* DimsOf(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.dimensions : t->v1.dimensions;
  }
  static Qnn_DataType_t TypeOf(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.dataType : t->v1.dataType;
  }
  static Qnn_QuantizeParams_t QuantOf(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.quantizeParams : t->v1.quantizeParams;
  }
  static Qnn_ClientBuffer_t& ClientBuf(Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.clientBuf : t->v1.clientBuf;
  }
  static const Qnn_ClientBuffer_t& ClientBuf(const Qnn_Tensor_t* t) {
    return (t->version == QNN_TENSOR_VERSION_2) ? t->v2.clientBuf : t->v1.clientBuf;
  }

  bool ValidateAndAllocateBuffers() {
    auto it_x = name2tensor_.find("x");
    auto it_p = name2tensor_.find("prompt");
    auto it_l = name2tensor_.find("logits");
    if (it_x == name2tensor_.end() || it_p == name2tensor_.end() || it_l == name2tensor_.end()) {
      LOGE("Missing expected SenseVoice QNN tensors (x/prompt/logits)");
      return false;
    }
    tensor_x_ = it_x->second;
    tensor_prompt_ = it_p->second;
    tensor_logits_ = it_l->second;

    if (RankOf(tensor_x_) != 3 || DimsOf(tensor_x_)[0] != 1 || DimsOf(tensor_x_)[2] != kLfrDim) {
      LOGE("Unexpected 'x' shape in SenseVoice QNN");
      return false;
    }
    if (RankOf(tensor_prompt_) != 1 || DimsOf(tensor_prompt_)[0] != 4) {
      LOGE("Unexpected 'prompt' shape in SenseVoice QNN");
      return false;
    }
    expected_frames_ = static_cast<int32_t>(DimsOf(tensor_x_)[1]);

    const uint32_t lr = RankOf(tensor_logits_);
    const uint32_t* ld = DimsOf(tensor_logits_);
    int32_t out_frames = 0;
    int32_t out_vocab = 0;
    if (lr == 3 && ld[0] == 1) {
      out_frames = static_cast<int32_t>(ld[1]);
      out_vocab = static_cast<int32_t>(ld[2]);
    } else if (lr == 2) {
      out_frames = static_cast<int32_t>(ld[0]);
      out_vocab = static_cast<int32_t>(ld[1]);
    }
    if (out_frames != expected_frames_ + 4 || out_vocab <= 4) {
      LOGE("Unexpected 'logits' shape (rank=%u, frames=%d, vocab=%d, expected_frames=%d)",
           lr, out_frames, out_vocab, expected_frames_);
      return false;
    }
    vocab_size_ = out_vocab;

    size_t total_bytes = 0;
    for (auto& t : inputs_) total_bytes += ClientBuf(t.get()).dataSize;
    for (auto& t : outputs_) total_bytes += ClientBuf(t.get()).dataSize;
    io_arena_.assign(total_bytes, 0);

    uint8_t* ptr = io_arena_.data();
    for (auto& t : inputs_) {
      auto& cb = ClientBuf(t.get());
      cb.data = ptr;
      ptr += cb.dataSize;
    }
    for (auto& t : outputs_) {
      auto& cb = ClientBuf(t.get());
      cb.data = ptr;
      ptr += cb.dataSize;
    }

    lfr_buf_.assign(static_cast<size_t>(expected_frames_) * kLfrDim, 0.0f);
    row_buf_.assign(static_cast<size_t>(vocab_size_), 0.0f);
    LOGI("SenseVoice QNN HTP ready (expected_frames=%d, vocab=%d, arena=%.2f MB)",
         expected_frames_, vocab_size_, total_bytes / (1024.0 * 1024.0));
    return true;
  }

  static bool FillFloatInput(Qnn_Tensor_t* t, const float* src, size_t n) {
    const auto dtype = TypeOf(t);
    auto& cb = ClientBuf(t);
    if (dtype == QNN_DATATYPE_FLOAT_32) {
      if (cb.dataSize != n * sizeof(float)) return false;
      std::memcpy(cb.data, src, cb.dataSize);
      return true;
    }
    if (dtype == QNN_DATATYPE_FLOAT_16) {
      if (cb.dataSize != n * sizeof(uint16_t)) return false;
      auto* dst = static_cast<uint16_t*>(cb.data);
      for (size_t i = 0; i < n; ++i) dst[i] = Float32ToFloat16(src[i]);
      return true;
    }
    if (dtype == QNN_DATATYPE_UFIXED_POINT_16) {
      const auto qp = QuantOf(t);
      if (qp.quantizationEncoding != QNN_QUANTIZATION_ENCODING_SCALE_OFFSET ||
          cb.dataSize != n * sizeof(uint16_t)) {
        return false;
      }
      const double scale = qp.scaleOffsetEncoding.scale;
      const double offset = qp.scaleOffsetEncoding.offset;
      if (!(scale > 0.0)) return false;
      const double inv_scale = 1.0 / scale;
      auto* dst = static_cast<uint16_t*>(cb.data);
      for (size_t i = 0; i < n; ++i) {
        int32_t q = static_cast<int32_t>(std::lround(src[i] * inv_scale - offset));
        if (q < 0) q = 0;
        else if (q > 65535) q = 65535;
        dst[i] = static_cast<uint16_t>(q);
      }
      return true;
    }
    return false;
  }

  static bool FillInt32Input(Qnn_Tensor_t* t, const int32_t* src, size_t n) {
    if (TypeOf(t) != QNN_DATATYPE_INT_32) return false;
    auto& cb = ClientBuf(t);
    if (cb.dataSize != n * sizeof(int32_t)) return false;
    std::memcpy(cb.data, src, cb.dataSize);
    return true;
  }

  bool DecodeLogitRow(int32_t row_idx, float* dst) const {
    const auto dtype = TypeOf(tensor_logits_);
    const auto& cb = ClientBuf(tensor_logits_);
    const size_t offset_elems = static_cast<size_t>(row_idx) * static_cast<size_t>(vocab_size_);
    if (dtype == QNN_DATATYPE_FLOAT_32) {
      const auto* p = static_cast<const float*>(cb.data) + offset_elems;
      std::memcpy(dst, p, static_cast<size_t>(vocab_size_) * sizeof(float));
      return true;
    }
    if (dtype == QNN_DATATYPE_FLOAT_16) {
      const auto* p = static_cast<const uint16_t*>(cb.data) + offset_elems;
      for (int32_t i = 0; i < vocab_size_; ++i) dst[i] = Float16ToFloat32(p[i]);
      return true;
    }
    if (dtype == QNN_DATATYPE_UFIXED_POINT_16) {
      const auto qp = QuantOf(tensor_logits_);
      if (qp.quantizationEncoding != QNN_QUANTIZATION_ENCODING_SCALE_OFFSET) return false;
      const float scale = qp.scaleOffsetEncoding.scale;
      const float bias = static_cast<float>(qp.scaleOffsetEncoding.offset) * scale;
      const auto* p = static_cast<const uint16_t*>(cb.data) + offset_elems;
      for (int32_t i = 0; i < vocab_size_; ++i) {
        dst[i] = static_cast<float>(p[i]) * scale + bias;
      }
      return true;
    }
    return false;
  }

  static int32_t ArgMaxRow(const float* row, int32_t n) {
    int32_t best = 0;
    float best_val = row[0];
    for (int32_t i = 1; i < n; ++i) {
      if (row[i] > best_val) {
        best_val = row[i];
        best = i;
      }
    }
    return best;
  }

  static void ExtractRowTopK(const float* row,
                             int32_t vocab,
                             int32_t top_k,
                             int32_t* out_ids,
                             float* out_lps,
                             float* out_blank_lp) {
    float max_v = row[0];
    for (int32_t i = 1; i < vocab; ++i) {
      if (row[i] > max_v) max_v = row[i];
    }
    double sum_exp = 0.0;
    for (int32_t i = 0; i < vocab; ++i) {
      sum_exp += std::exp(static_cast<double>(row[i] - max_v));
    }
    const float log_z = static_cast<float>(max_v + std::log(sum_exp));

    std::fill(out_ids, out_ids + top_k, -1);
    std::fill(out_lps, out_lps + top_k, -std::numeric_limits<float>::infinity());
    for (int32_t i = 0; i < vocab; ++i) {
      const float v = row[i];
      if (v <= out_lps[top_k - 1]) continue;
      int32_t k = top_k - 1;
      while (k > 0 && out_lps[k - 1] < v) {
        out_lps[k] = out_lps[k - 1];
        out_ids[k] = out_ids[k - 1];
        --k;
      }
      out_lps[k] = v;
      out_ids[k] = i;
    }
    for (int32_t k = 0; k < top_k; ++k) {
      out_lps[k] -= log_z;
    }
    *out_blank_lp = row[0] - log_z;
  }

  std::mutex run_mutex_;
  void* backend_lib_handle_ = nullptr;
  void* system_lib_handle_ = nullptr;
  void* model_lib_handle_ = nullptr;
  QNN_INTERFACE_VER_TYPE qnn_interface_{};
  Qnn_LogHandle_t log_handle_ = nullptr;
  Qnn_BackendHandle_t backend_handle_ = nullptr;
  Qnn_DeviceHandle_t device_handle_ = nullptr;
  Qnn_ContextHandle_t context_handle_ = nullptr;
  Qnn_GraphHandle_t graph_handle_ = nullptr;
  bool backend_initialized_ = false;

  std::vector<OwnedTensorPtr> inputs_;
  std::vector<OwnedTensorPtr> outputs_;
  std::unordered_map<std::string, Qnn_Tensor_t*> name2tensor_;
  Qnn_Tensor_t* tensor_x_ = nullptr;
  Qnn_Tensor_t* tensor_prompt_ = nullptr;
  Qnn_Tensor_t* tensor_logits_ = nullptr;
  int32_t expected_frames_ = 0;
  int32_t vocab_size_ = 0;
  std::vector<uint8_t> io_arena_;
  std::vector<float> lfr_buf_;
  std::vector<float> row_buf_;
};

}  // namespace

#endif  // CYIME_ENABLE_QNN

extern "C" JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_speech_SenseVoiceQnn_nativeIsCompiled(JNIEnv* /*env*/, jclass /*clazz*/) {
#if defined(CYIME_ENABLE_QNN) && CYIME_ENABLE_QNN == 1
  return JNI_TRUE;
#else
  return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_kingzcheung_xime_speech_SenseVoiceQnn_nativeCreate(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring j_runtime_dir,
    jstring j_model_so,
    jstring j_context_bin,
    jboolean save_context_bin) {
#if defined(CYIME_ENABLE_QNN) && CYIME_ENABLE_QNN == 1
  if (!j_runtime_dir) return 0;
  auto get_str = [env](jstring js) -> std::string {
    if (!js) return {};
    const char* p = env->GetStringUTFChars(js, nullptr);
    if (!p) return {};
    std::string s(p);
    env->ReleaseStringUTFChars(js, p);
    return s;
  };
  const std::string runtime_dir = get_str(j_runtime_dir);
  const std::string model_so = get_str(j_model_so);
  const std::string context_bin = get_str(j_context_bin);

  auto session = std::make_unique<QnnSenseVoiceSession>();
  if (!session->Init(runtime_dir, model_so, context_bin, save_context_bin == JNI_TRUE)) {
    return 0;
  }
  return reinterpret_cast<jlong>(session.release());
#else
  (void)env;
  (void)j_runtime_dir;
  (void)j_model_so;
  (void)j_context_bin;
  (void)save_context_bin;
  return 0;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_speech_SenseVoiceQnn_nativeExpectedFrames(
    JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
#if defined(CYIME_ENABLE_QNN) && CYIME_ENABLE_QNN == 1
  if (handle == 0) return 0;
  return reinterpret_cast<QnnSenseVoiceSession*>(handle)->expected_frames();
#else
  (void)handle;
  return 0;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_speech_SenseVoiceQnn_nativeRunTopK(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jfloatArray j_raw_fbank,
    jint num_fbank_frames,
    jint language_id,
    jint text_norm_id,
    jint top_k,
    jintArray j_out_tag_event,
    jintArray j_out_top_ids,
    jfloatArray j_out_top_lps,
    jfloatArray j_out_blank_lps) {
#if defined(CYIME_ENABLE_QNN) && CYIME_ENABLE_QNN == 1
  if (handle == 0 || !j_raw_fbank || !j_out_tag_event ||
      !j_out_top_ids || !j_out_top_lps || !j_out_blank_lps) {
    return -1;
  }
  auto* session = reinterpret_cast<QnnSenseVoiceSession*>(handle);
  jfloat* fbank_ptr = env->GetFloatArrayElements(j_raw_fbank, nullptr);
  if (!fbank_ptr) return -1;

  const int32_t max_out = session->expected_frames();
  std::array<int32_t, 2> tag_event{0, 0};
  std::vector<int32_t> top_ids(static_cast<size_t>(max_out) * top_k, -1);
  std::vector<float> top_lps(static_cast<size_t>(max_out) * top_k, 0.0f);
  std::vector<float> blank_lps(static_cast<size_t>(max_out), 0.0f);

  const int32_t valid = session->RunTopK(
      fbank_ptr, num_fbank_frames, language_id, text_norm_id, top_k,
      tag_event.data(), top_ids.data(), top_lps.data(), blank_lps.data());
  env->ReleaseFloatArrayElements(j_raw_fbank, fbank_ptr, JNI_ABORT);

  if (valid <= 0) return -1;
  if (env->GetArrayLength(j_out_tag_event) < 2 ||
      env->GetArrayLength(j_out_top_ids) < valid * top_k ||
      env->GetArrayLength(j_out_top_lps) < valid * top_k ||
      env->GetArrayLength(j_out_blank_lps) < valid) {
    return -1;
  }
  env->SetIntArrayRegion(j_out_tag_event, 0, 2, tag_event.data());
  env->SetIntArrayRegion(j_out_top_ids, 0, valid * top_k, top_ids.data());
  env->SetFloatArrayRegion(j_out_top_lps, 0, valid * top_k, top_lps.data());
  env->SetFloatArrayRegion(j_out_blank_lps, 0, valid, blank_lps.data());
  return valid;
#else
  (void)env;
  (void)handle;
  (void)j_raw_fbank;
  (void)num_fbank_frames;
  (void)language_id;
  (void)text_norm_id;
  (void)top_k;
  (void)j_out_tag_event;
  (void)j_out_top_ids;
  (void)j_out_top_lps;
  (void)j_out_blank_lps;
  return -1;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_speech_SenseVoiceQnn_nativeDestroy(
    JNIEnv* /*env*/, jclass /*clazz*/, jlong handle) {
#if defined(CYIME_ENABLE_QNN) && CYIME_ENABLE_QNN == 1
  if (handle != 0) {
    delete reinterpret_cast<QnnSenseVoiceSession*>(handle);
  }
#else
  (void)handle;
#endif
}
