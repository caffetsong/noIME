// Xime Rime JNI 接口
// 基于 trime 的实现

#include <rime_api.h>
#include <rime/setup.h>
#include <rime/dict/reverse_lookup_dictionary.h>
#include <rime/dict/dictionary.h>
#include <rime/dict/user_dictionary.h>
#include <rime/ticket.h>
#include <rime/service.h>
#include <rime/schema.h>
#include <rime/config/config_data.h>
#include <rime/context.h>
#include <rime/key_event.h>
#include <rime/candidate.h>
#include <rime/menu.h>
#include <rime/language.h>
#include <rime/gear/translator_commons.h>
#include <opencc/Config.hpp>
#include <opencc/Converter.hpp>
#include "candidate_learning.h"
#include "candidate_policy.h"
#include "candidate_pins.h"
#include "emoji_limit.h"
#include "portable_user_db.h"
#include "jni_text.h"
#include "pinyin_syllable_selection.h"
#include "t9_processor.h"
#include "t9_decode_cache.h"
#include "context_brought.h"
#include "t9_patch_utils.h"
#include "t9_suppression.h"
#include "t9_sentence_scorer.h"
#include "t9_ngram_model.h"
#include "t9_pinyin_map.h"
#include <jni.h>
namespace rime {
// cyime_rime/t9_cylm_sentence.h (in rime-static; that header needs cylm.h, not on this target's include path).
int T9CylmForget(const std::string& text, int wait_ms);
}
#include <android/log.h>
#include <algorithm>
#include <map>
#include <memory>
#include <atomic>
#include <mutex>
#include <shared_mutex>
#include <set>
#include <sstream>
#include <string>
#include <vector>
#include <unistd.h>  // for usleep
#include <cstring>   // for strcmp
#include <utility>   // for std::pair
#include <ctime>     // for time
#include <signal.h>  // native crash 捕获
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unwind.h>  // 信号安全的 native 调用栈采集

#define LOG_TAG "XimeRime"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// 打字/输入高频路径的 LOGI/LOGD 写 logcat 会产生大量格式化+IPC 开销，
// 是前台耗电偏高的主因。
// 两级控制：
//   1) 编译期：RIME_JNI_VERBOSE_LOGGING 由 CMake 按构建类型定义
//      （Debug=1, Release=0）。Release 下宏展开为空语句，零开销。
//   2) 运行时：Debug 构建保留运行时开关 g_rime_jni_verbose_logging，
//      Kotlin 可通过 nativeSetVerboseLogging 手动切换，开发时不用重编。
#ifndef RIME_JNI_VERBOSE_LOGGING
#define RIME_JNI_VERBOSE_LOGGING 0
#endif
#if RIME_JNI_VERBOSE_LOGGING == 1
static volatile bool g_rime_jni_verbose_logging = false;
#define LOGI(...) do { if (g_rime_jni_verbose_logging) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__); } while (0)
#define LOGD(...) do { if (g_rime_jni_verbose_logging) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__); } while (0)
#else
#define LOGI(...) ((void)0)
#define LOGD(...) ((void)0)
#endif

extern void rime_require_module_lua();
extern void rime_require_module_octagram();
extern void rime_require_module_predict();
extern void rime_require_module_t9();
extern void rime_require_module_cyime_azookey();

static void declare_librime_module_dependencies() {
  rime_require_module_lua();
  rime_require_module_octagram();
  rime_require_module_predict();
  rime_require_module_t9();
  rime_require_module_cyime_azookey();
}

struct ProcessResult {
    bool processed = false;
    std::string committedText;
    std::string inputText;
    std::string preeditText;
    std::vector<std::pair<std::string, std::string>> candidates;
    // 与 candidates 同序：该候选是用户以前打过的词（候选栏右上角标记）。
    std::vector<bool> learned;
    // 与 candidates 同序：纠错候选逐音节的“实际敲的=正确拼音”，非纠错候选为空。
    std::vector<std::string> corrections;
    // 与 candidates 同序：同类多余的扩展候选（如第 2 个起的时间/日期格式），仅在展开页显示。
    std::vector<bool> expandedOnly;
    bool isAsciiMode = false;
    bool hasNextPage = false;
    bool hasPrevPage = false;
    // T9 快照（仅 T9 会话活跃时填充）：左侧面板状态 + 首音节候选（"pinyin|len,..."）。
    // 合并进 getProcessResult 一次返回，避免 Kotlin 侧重复 JNI 取数（每键 5→3 次）。
    std::string t9PanelState;
    std::string t9SyllableOptions;
};

struct CompositionResult {
    std::string input;
    std::string preedit;
    std::string committedText;
    std::vector<std::pair<std::string, std::string>> candidates;
    std::vector<bool> learned;
    // 与 candidates 同序：纠错候选逐音节的“实际敲的=正确拼音”，非纠错候选为空。
    std::vector<std::string> corrections;
    // 与 candidates 同序：同类多余的扩展候选（如第 2 个起的时间/日期格式），仅在展开页显示。
    std::vector<bool> expandedOnly;
    bool isAsciiMode = false;
    bool hasNextPage = false;
    bool hasPrevPage = false;
};

// Rime 单例类
// Keeps the proven source positions when a revised sentence becomes a selected
// Rime segment. It also allows another range to be edited before committing.
class SentenceEditSyllabifier : public rime::PhraseSyllabifier {
public:
    explicit SentenceEditSyllabifier(rime::Spans spans) : spans_(std::move(spans)) {}
    rime::Spans Syllabify(const rime::Phrase*) override { return spans_; }
private:
    rime::Spans spans_;
};

// Rime 单例类
class Rime {
public:
    Rime() : rime(rime_get_api()) {}
    Rime(Rime const&) = delete;
    void operator=(Rime const&) = delete;

    static Rime& Instance() {
        static Rime instance;
        return instance;
    }

    // 应用的版本号（versionName），nativeInitialize 之前由 RimeEngine 设；没设时（电脑上的回放工具）写 dev。
    std::string distribution_version_ = "dev";
    void setDistributionVersion(const char* version) {
        if (version && *version) distribution_version_ = version;
    }

    void startup(const char* user_data_dir, const char* shared_data_dir) {
        if (!rime) {  // p0-ok: startup 本身负责 setup/initialize
            LOGE("Rime API not available");
            return;
        }

        declare_librime_module_dependencies();

        user_data_dir_ = user_data_dir;
        shared_data_dir_ = shared_data_dir;

        std::string log_dir = std::string(user_data_dir) + "/logs";
        
        RIME_STRUCT(RimeTraits, traits);
        traits.shared_data_dir = shared_data_dir;
        traits.user_data_dir = user_data_dir;
        traits.log_dir = log_dir.c_str();
        traits.min_log_level = 1;
        traits.app_name = "rime.kime";  // 只用来给 glog 日志文件起名（FileLogger、日志页按 rime.kime 认），不改
        // 方案里的 Lua 读得到（rime_api.get_distribution_code_name/version），万象的输入统计就显示「平台：…」：
        // 以前是上游留下的 Xime / kime 1.0.0（11-26 他：「这个kime是什么? 我不是CyIME吗?」）。版本号由应用传进来。
        traits.distribution_name = "CyIME";
        traits.distribution_code_name = "CyIME";
        traits.distribution_version = distribution_version_.c_str();

        LOGI("Setting up Rime with shared_data_dir=%s, user_data_dir=%s, log_dir=%s", 
             shared_data_dir, user_data_dir, log_dir.c_str());
        
        rime->setup(&traits);
        LOGI("Rime setup completed");
        
        rime->initialize(&traits);
        // 部署用的组件现在就登记好：librime 第一次部署时才往同一张表里加，那时别的线程可能正在查（settings_users_）。
        rime::LoadModules(rime::kDeployerModules);
        cyime::InitializeCandidatePolicy(user_data_dir_, shared_data_dir_);
        LOGI("Rime initialize completed");
        initialized_ = true;
        
        // NOTE: start_maintenance 不再在 startup 中调用。
        // 从 Kotlin 侧根据词库文件是否已存在，按需调用 startMaintenance()。
        // 避免每次切换输入法时都触发 librime 的部署流程。
    }

    Bool startMaintenance(bool full) {
        if (!rime || !initialized_) {
            LOGE("startMaintenance: rime not available");
            return false;
        }
        LOGI("Starting maintenance (full=%s)...", full ? "true" : "false");
        Bool result = rime->start_maintenance(full);
        if (!result) {
            LOGE("startMaintenance FAILED: rime->start_maintenance() returned false");
        }
        return result;
    }

    bool createSession() {
        if (!rime || !initialized_) return false;
        if (session_id_ != 0) {
            releaseSessionBoundState();
            rime->destroy_session(session_id_);
            session_id_ = 0;
        }
        session_id_ = rime->create_session();
        if (session_id_ != 0) {
            LOGI("Session created: %lu", (unsigned long)session_id_);
            ensureCandidateComments();
            // 会话重建后的初始 Schema 可能读到部署产物里的旧 page_size
            //（方案自带/第三方为 PC 默认 5），重新对齐到 app 覆盖值
            reapplyPageSizeIfNeeded();
        } else {
            LOGD("Session creation failed (engine may be maintaining)");
        }
        return session_id_ != 0;
    }

    bool hasSession() {
        return session_id_ != 0;
    }

    bool isMaintaining() {
        if (!rime || !initialized_) return false;
        // librime API 使用 is_maintenance_mode
        return rime->is_maintenance_mode();
    }

    std::string getCurrentSchema() {
        if (!rime || !session_id_) return "";
        
        // get_current_schema 需要 buffer 和 buffer_size 参数
        char buffer[256];
        if (rime->get_current_schema(session_id_, buffer, sizeof(buffer))) {
            return std::string(buffer);
        }
        return "";
    }

    // A derived prism spelling constrains the selected key without changing
    // Context::input(), English capitals, Shift or the user's dictionary keys.
    bool processMarkedKey(int keycode, int mask) {
        namespace exact = cyime::exact_letter;
        if (keycode < (exact::kFlag | 'a') || keycode > (exact::kFlag | 'z'))
            return rime->process_key(session_id_, keycode, mask);
        const char letter = static_cast<char>(keycode & ~exact::kFlag);
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        auto* ctx = session ? session->context() : nullptr;
        std::string pairs;
        if (mask || !ctx || ctx->get_option("ascii_mode") || !session->schema() ||
            !session->schema()->config()->GetString(exact::kAliases, &pairs))
            return rime->process_key(session_id_, letter, mask);
        const auto previous = ctx->get_property(exact::kProperty);
        const auto pending = exact::Insert(previous, ctx->input(), ctx->caret_pos(), letter,
                                           exact::Alias(pairs, letter));
        if (pending.empty()) return rime->process_key(session_id_, letter, mask);
        const auto original = ctx->input();
        ctx->set_property(exact::kProperty, pending);
        const bool processed = rime->process_key(session_id_, letter, mask);
        // A processor can eat a key without inserting it. Do not leave a lock
        // for a later tap of that same letter.
        if (ctx->input() == original && ctx->get_property(exact::kProperty) == pending)
            ctx->set_property(exact::kProperty, previous);
        return processed;
    }

    bool processKey(int keycode, int mask) {
        if (!rime || !session_id_) {
            LOGE("processKey: rime or session not available");
            return false;
        }
        LOGD("processKey: keycode=%d, mask=%d", keycode, mask);
        ensureCandidateComments();
        // Stop obsolete inference before decoding the next soft-key edit,
        // rather than letting it compete until the new candidate batch exists.
        if (mask == 0 && ((keycode >= '2' && keycode <= '9') || keycode == 0xff08))
            rime::T9CancelSentenceScores();
        bool result = processMarkedKey(keycode, mask);
        LOGD("processKey result: %d", result);
        return result;
    }

    ProcessResult processKeyAndGetResult(int keycode, int mask) {
        ProcessResult result;
        result.processed = false;
        result.isAsciiMode = false;
        result.hasNextPage = false;
        result.hasPrevPage = false;

        if (!rime || !session_id_) {
            LOGE("processKeyAndGetResult: rime or session not available");
            return result;
        }

        ensureCandidateComments();
        result.processed = processMarkedKey(keycode, mask);
        readCurrentState(result);
        return result;
    }

    // Both the legacy key entry and the batched key/snapshot entry must request
    // annotations before decoding. UI visibility never changes engine output.
    void ensureCandidateComments() {
        if (!rime->get_option(session_id_, "_cyime_candidate_comments")) {
            rime->set_option(session_id_, "_cyime_candidate_comments", true);
        }
        // Incognito is a transient option: a recreated session must regain it here too.
        if ((rime->get_option(session_id_, "_cyime_incognito") != 0) != incognito_) {
            rime->set_option(session_id_, "_cyime_incognito", incognito_ ? True : False);
        }
        syncAuxAuto();  // 双拼辅助码自动识别的形码表：会话重建后补上（关着时只看一个空串）
    }

    void setIncognito(bool on) {
        incognito_ = on;
        if (on) cyime::TypedText::Here().OtherField(true);
        if (rime && session_id_) rime->set_option(session_id_, "_cyime_incognito", on ? True : False);
    }

    ProcessResult readResult(bool processed) {
        ProcessResult result;
        result.processed = processed;
        result.isAsciiMode = false;
        result.hasNextPage = false;
        result.hasPrevPage = false;
        if (!rime || !session_id_) {
            LOGE("readResult: rime or session not available");
            return result;
        }
        readCurrentState(result);
        return result;
    }

    void readCurrentState(ProcessResult& result) {
        RIME_STRUCT(RimeCommit, commit);
        if (rime->get_commit(session_id_, &commit)) {
            result.committedText = commit.text ? commit.text : "";
            rime->free_commit(&commit);
        }

    RIME_STRUCT(RimeContext, context);
    if (rime->get_context(session_id_, &context)) {
        const char* input = rime->get_input(session_id_);
        result.inputText = input ? input : "";
        result.preeditText = context.composition.preedit ?
            context.composition.preedit : "";
        LOGI("readCurrentState: input='%s' preedit='%s' num_candidates=%d", result.inputText.c_str(), result.preeditText.c_str(), context.menu.num_candidates);
        if (context.menu.num_candidates > 0) {
            for (int i = 0; i < context.menu.num_candidates; ++i) {
                const char* text = context.menu.candidates[i].text;
                const char* comment = context.menu.candidates[i].comment;
                LOGI("Candidate[%d]: text='%s' comment='%s'", i, text ? text : "", comment ? comment : "");
                result.candidates.push_back(std::make_pair(
                    text ? text : "",
                    comment ? comment : ""
                ));
            }
            result.learned = learnedMarks(context.menu.page_no * context.menu.page_size, context.menu.num_candidates);
            result.corrections = correctionMarks(context.menu.page_no * context.menu.page_size, context.menu.num_candidates);
            result.expandedOnly = expandedOnlyMarks(context.menu.page_no * context.menu.page_size, context.menu.num_candidates);
        }
        result.hasNextPage = !context.menu.is_last_page;
        result.hasPrevPage = context.menu.page_no > 0;
        rime->free_context(&context);
    } else {
        const char* input = rime->get_input(session_id_);
        result.inputText = input ? input : "";
        result.preeditText = "";
    }

        RIME_STRUCT(RimeStatus, status);
        if (rime->get_status(session_id_, &status)) {
            result.isAsciiMode = status.is_ascii_mode;
            rime->free_status(&status);
        }

        // ── T9 快照（一次 JNI 返回左栏状态 + 首音节候选）──
        // 仅在 T9 处理器活跃时填充；非 T9 场景保持空字符串，Kotlin 侧用默认值兜底。
        rime::T9Processor* t9proc = rime::T9ProcessorRequire();
        if (t9proc) {
            result.t9PanelState = t9proc->GetLeftPanelState();
            // 从面板状态解析当前数字段（第 5 段，已内含分词键锁定/unassigned/选择回退），
            // 为空时回退到 input 中的纯数字（无分隔符的常规输入）。
            std::string panelDigits;
            {
                const std::string& s = result.t9PanelState;
                size_t p = 0;
                for (int i = 0; i < 4 && p != std::string::npos; ++i) {
                    p = s.find(';', p + 1);
                }
                if (p != std::string::npos) {
                    size_t end = s.find(';', p + 1);
                    panelDigits = s.substr(p + 1, end - p - 1);
                }
            }
            if (panelDigits.empty()) {
                for (char c : result.inputText) {
                    if (c >= '0' && c <= '9') panelDigits += c;
                }
            }
            result.t9SyllableOptions = t9FirstSyllableOptionsJoined(
                t9proc, panelDigits, 20, result.t9PanelState, &result.candidates);
        }
    }

    std::string t9FirstSyllableOptionsJoined(
        rime::T9Processor* t9proc,
        const std::string& panelDigits,
        int maxResults,
        const std::string& panelState,
        const std::vector<std::pair<std::string, std::string>>* knownCandidates
    ) {
        if (!t9proc) return "";
        std::vector<std::string> options;
        t9proc->GetFirstSyllableOptions(panelDigits, maxResults, options);
        if (!panelDigits.empty() && panelState.rfind("INPUT;", 0) == 0) {
            std::vector<std::pair<std::string, std::string>> fetched;
            const auto* cands = knownCandidates;
            if (!cands && rime && session_id_) {
                RIME_STRUCT(RimeContext, ctx);
                if (rime->get_context(session_id_, &ctx)) {
                    for (int i = 0; i < ctx.menu.num_candidates; ++i) {
                        fetched.emplace_back(
                            ctx.menu.candidates[i].text ? ctx.menu.candidates[i].text : "",
                            ctx.menu.candidates[i].comment ? ctx.menu.candidates[i].comment : "");
                    }
                    rime->free_context(&ctx);
                }
                cands = &fetched;
            }
            if (cands && !cands->empty()) {
                static const std::set<std::string> kValidSyllables(
                    rime::T9PinyinMap::PinyinList().begin(), rime::T9PinyinMap::PinyinList().end());
                auto option_len = [](const std::string& item) -> size_t {
                    const size_t bar = item.find('|');
                    return bar == std::string::npos ? 0 : static_cast<size_t>(std::atoi(item.c_str() + bar + 1));
                };
                auto has_pinyin = [&](const std::string& py) {
                    const std::string prefix = py + "|";
                    return std::any_of(options.begin(), options.end(), [&](const std::string& item) {
                        return item.compare(0, prefix.size(), prefix) == 0;
                    });
                };
                const size_t limit = std::min<size_t>(cands->size(), 10);
                for (size_t ci = 0; ci < limit; ++ci) {
                    const std::string norm = rime::NormalizePinyinComment((*cands)[ci].second);
                    if (norm.empty()) continue;
                    const size_t sp = norm.find(' ');
                    const std::string first_py = sp == std::string::npos ? norm : norm.substr(0, sp);
                    if (first_py.empty() || !kValidSyllables.count(first_py) || has_pinyin(first_py)) continue;
                    const auto code = rime::T9PinyinMap::Instance().PinyinToDigitCode(first_py);
                    if (!code || code->empty() || code->size() > panelDigits.size()) continue;
                    const std::string entry = first_py + "|" + std::to_string(code->size());
                    auto pos = ci == 0 ? options.begin()
                        : std::find_if(options.begin(), options.end(), [&](const std::string& item) {
                              return option_len(item) < code->size();
                          });
                    options.insert(pos, entry);
                }
            }
        }
        std::string joined;
        for (size_t i = 0; i < options.size(); ++i) {
            if (i > 0) joined += ",";
            joined += options[i];
        }
        return joined;
    }

    std::string conversionPreview() {
        if (!rime || !session_id_) return "";
        RIME_STRUCT(RimeContext, context);
        if (!rime->get_context(session_id_, &context)) return "";
        std::string text = context.commit_text_preview ? context.commit_text_preview : "";
        rime->free_context(&context);
        return text;
    }

    bool highlightCandidate(int index) {
        return rime && session_id_ && index >= 0 && rime->highlight_candidate(session_id_, index);
    }

    // 辅助码条件（每行“输入位置\t允许的字”，或“^\t允许的字”= 候选首字）。由各端按自己的字表算好允许的字，
    // 引擎只在造句、词、单字里查是否在集合中。空串 = 没有辅助码，引擎不做任何额外工作。
    // 第一行“=\t当时的输入”：退格删过了条件所在的位置、或换了一段新的输入，引擎就不再用那条条件。
    // 输入清空（上屏、清除）时这里把条件一起清掉。
    // 去掉已经不成立的条件：输入短到够不着它的位置、或它前面的输入改了；“^”只在输入原样不变时成立。
    // 输入空了或一条都不剩时返回空串。
    static std::string PruneAuxSpec(const std::string& spec, const std::string& input) {
        if (input.empty() || spec.compare(0, 2, "=\t") != 0) return {};
        const size_t first_end = spec.find('\n');
        if (first_end == std::string::npos) return {};
        const std::string snapshot = spec.substr(2, first_end - 2);
        std::string kept;
        size_t at = first_end + 1;
        while (at < spec.size()) {
            size_t end = spec.find('\n', at);
            if (end == std::string::npos) end = spec.size();
            const std::string line = spec.substr(at, end - at);
            at = end + 1;
            const size_t tab = line.find('\t');
            if (tab == std::string::npos || tab == 0) continue;
            const std::string key = line.substr(0, tab);
            bool holds;
            if (key == "^") {
                holds = input == snapshot;
            } else {
                if (key.size() > 6 || key.find_first_not_of("0123456789") != std::string::npos) continue;
                const size_t offset = static_cast<size_t>(std::stoul(key));
                holds = offset <= input.size() && offset <= snapshot.size() &&
                        input.compare(0, offset, snapshot, 0, offset) == 0;
            }
            if (holds) kept += (kept.empty() ? "" : "\n") + line;
        }
        return kept.empty() ? std::string() : spec.substr(0, first_end + 1) + kept;
    }

    // 当前还成立的条件（不带“=”那行），键盘据此同步自己记的辅助码；没有时为空串。
    std::string getAuxCode() {
        if (!rime || !session_id_) return {};
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return {};
        const std::string& spec = session->context()->get_property("cyime_aux");
        const size_t first_end = spec.find('\n');
        return first_end == std::string::npos ? std::string() : spec.substr(first_end + 1);
    }

    bool setAuxCode(const std::string& conditions) {
        if (!rime || !session_id_) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return false;
        auto ctx = session->context();
        const std::string spec = conditions.empty() || ctx->input().empty() ? std::string()
            : "=\t" + ctx->input() + "\n" + conditions;
        if (aux_session_ != session_id_ || !aux_connection_.connected()) {
            aux_connection_.disconnect();
            aux_connection_ = ctx->update_notifier().connect([](rime::Context* c) {
                const std::string& current = c->get_property("cyime_aux");
                if (current.empty()) return;
                const std::string pruned = PruneAuxSpec(current, c->input());
                if (pruned != current) c->set_property("cyime_aux", pruned);
            });
            aux_session_ = session_id_;
        }
        if (ctx->get_property("cyime_aux") == spec) return false;
        ctx->set_property("cyime_aux", spec);
        if (ctx->input().empty()) return false;
        ctx->RefreshNonConfirmedComposition();
        return true;
    }

    // 双拼辅助码自动识别（开关默认关）：形码表（“码\t字”每行）放进上下文属性 cyime_aux_auto，引擎把最后一两个字母
    // 也当成前一个字的形码再出一组候选。表只传一次，会话重建后按键时自动补上；关掉传空串。
    void syncAuxAuto() {
        if (aux_auto_table_.empty() && !aux_auto_dirty_) return;
        if (!rime || !session_id_) return;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return;
        auto ctx = session->context();
        const std::string& current = ctx->get_property("cyime_aux_auto");
        if (current.size() != aux_auto_table_.size() || (aux_auto_dirty_ && current != aux_auto_table_))
            ctx->set_property("cyime_aux_auto", aux_auto_table_);
        aux_auto_dirty_ = false;
    }

    void setAuxAuto(std::string table) {
        if (table == aux_auto_table_) return;
        aux_auto_table_ = std::move(table);
        aux_auto_dirty_ = true;
        syncAuxAuto();
    }

    bool saveClearUndo() {
        discardClearUndo();
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return false;
        auto ctx = session->context();
        auto t9 = rime::T9ProcessorRequire();
        if (ctx->input().empty() && !t9) return false;
        if (t9) t9->SaveClearUndo();
        clear_undo_ = ClearUndo{session_id_, getCurrentSchema(), ctx->input(), ctx->caret_pos(),
                                ctx->composition(), t9};
        return true;
    }

    bool restoreClearUndo() {
        if (!clear_undo_ || clear_undo_->session != session_id_ || clear_undo_->schema != getCurrentSchema()) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context() || !session->context()->input().empty() ||
            (clear_undo_->t9 && rime::T9ProcessorRequire() != clear_undo_->t9)) return false;
        auto saved = std::move(*clear_undo_);
        clear_undo_.reset();
        auto ctx = session->context();
        ctx->set_input(saved.input);
        ctx->set_composition(std::move(saved.composition));
        ctx->set_caret_pos(saved.caret);
        return !saved.t9 || saved.t9->RestoreClearUndo();
    }

    // 按下就开始算（KeySpeculation）撤回用：按下前的整个组合原样存着（含候选菜单，停顿后补算过的也在里面），
    // 撤回时直接放回，不按编码重新组词，所以撤回后引擎里的候选和界面上那份完全一样；九键另存处理器自己的状态。
    // set_input 会照常组一次词（撤回只在没成点按时发生，少见），随后放回原来的组合。光标在末尾才会先算，
    // 不再 set_caret_pos（它会再组一次词，把放回的组合冲掉）。
    bool saveKeySpeculation() {
        spec_undo_.reset();
        if (!rime || !session_id_) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return false;
        auto ctx = session->context();
        if (ctx->caret_pos() != ctx->input().size()) return false;
        auto t9 = rime::T9ProcessorRequire();
        if (t9 && !t9->SaveSpeculation()) return false;
        namespace exact = cyime::exact_letter;
        spec_undo_ = KeySpecUndo{session_id_, getCurrentSchema(), ctx->input(), ctx->composition(),
                                 ctx->get_property(exact::kProperty), t9};
        return true;
    }

    bool restoreKeySpeculation() {
        if (!spec_undo_) return false;
        auto saved = std::move(*spec_undo_);
        spec_undo_.reset();
        if (saved.session != session_id_ || saved.schema != getCurrentSchema()) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return false;
        if (saved.t9 && (rime::T9ProcessorRequire() != saved.t9 || !saved.t9->RestoreSpeculation())) return false;
        auto ctx = session->context();
        if (saved.input.empty()) {
            ctx->Clear();
        } else {
            ctx->set_input(saved.input);
            ctx->set_composition(std::move(saved.composition));
        }
        namespace exact = cyime::exact_letter;
        if (ctx->get_property(exact::kProperty) != saved.exact) ctx->set_property(exact::kProperty, saved.exact);
        return ctx->input() == saved.input;
    }

    void dropKeySpeculation() {
        if (spec_undo_ && spec_undo_->t9 && rime::T9ProcessorRequire() == spec_undo_->t9)
            spec_undo_->t9->DropSpeculation();
        spec_undo_.reset();
    }

    // 九键数字键按下先算：存状态 → 照常处理这个键 → 立刻 flush（同抬手时 processQueuedT9Key 的两步）。
    bool speculateT9Digit(int keycode) {
        if (keycode < '2' || keycode > '9') return false;
        auto t9 = rime::T9ProcessorRequire();
        if (!t9 || !saveKeySpeculation()) return false;
        if (!processKey(keycode, 0)) {
            restoreKeySpeculation();
            return false;
        }
        t9->FlushRimeInput();
        return true;
    }

    void discardClearUndo() {
        if (clear_undo_ && clear_undo_->t9 && rime::T9ProcessorRequire() == clear_undo_->t9)
            clear_undo_->t9->DiscardClearUndo();
        clear_undo_.reset();
    }

    // 切换方案或销毁会话/引擎前释放绑定在旧引擎（Lua lua_State*、T9Processor*、词典迭代器）上的组合快照，防止悬垂析构崩溃。
    void clearSchemaBoundSnapshots() {
        discardClearUndo();
        dropKeySpeculation();
        speculation_bindings_.reset();
        speculation_bound_keys_.clear();
    }

    void releaseSessionBoundState() {
        clearSchemaBoundSnapshots();
        aux_connection_.disconnect();
        aux_session_ = 0;
    }

    // Editable suffix only: confirmed segments stay owned by Rime and are never replayed.
    // Only expose mappings which Rime can prove: one BMP Chinese character for
    // each exact syllable of the complete first candidate. Ambiguous mappings
    // must leave the live composition untouched.
    std::vector<std::string> sentenceEditSnapshot() {
        if (!rime || !session_id_) return {};
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return {};
        auto ctx = session->context();
        const auto& composition = ctx->composition();
        if (composition.size() != 1) return {};
        const auto& segment = composition.back();
        if (!segment.menu || segment.start != 0 || segment.end != ctx->input().size()) return {};
        auto candidate = segment.menu->GetCandidateAt(0);
        if (!candidate) return {};
        if (composition.GetConfirmedPosition() != 0 && candidate->type() != "cyime_sentence_edit") return {};
        auto phrase = rime::As<rime::Phrase>(rime::Candidate::GetGenuineCandidate(candidate));
        if (!phrase || !phrase->is_exact_match() || phrase->text() != candidate->text()) return {};
        const auto* t9 = rime::T9ProcessorRequire();
        const auto* dict = t9 ? t9->SentenceDictionary(session->engine(), ctx->input()) : nullptr;
        if (t9 && (!dict || !dict->loaded() || !phrase->language() ||
                   phrase->language()->name() != dict->name() || candidate->comment().empty() ||
                   segment.selected_index != 0 || ctx->caret_pos() != ctx->input().size() ||
                   ctx->get_option("traditionalization") || ctx->get_option("ascii_mode") ||
                   !ctx->get_property("cyime_aux").empty())) return {};
        const auto& text = phrase->text();
        size_t characters = 0;
        for (size_t i = 0; i < text.size();) {
            const auto c = static_cast<unsigned char>(text[i]);
            if (c < 0xe4 || c > 0xe9 || i + 2 >= text.size() ||
                (static_cast<unsigned char>(text[i + 1]) & 0xc0) != 0x80 ||
                (static_cast<unsigned char>(text[i + 2]) & 0xc0) != 0x80) return {};
            i += 3;
            ++characters;
        }
        auto spans = phrase->spans();
        if (characters < 2 || spans.Count() != characters || phrase->code().size() != characters ||
            spans.start() != 0 || spans.end() != ctx->input().size()) return {};
        std::vector<std::string> result{ctx->input(), text, "0"};
        size_t offset = 0;
        for (size_t i = 0; i < characters; ++i) {
            const auto next = spans.NextStop(offset);
            if (next <= offset || next > ctx->input().size()) return {};
            if (t9) {
                // The span, dictionary reading and physical keys must agree.
                // Neither a comment nor a completion proves the boundaries.
                const auto reading = dict->primary_table()->GetSyllableById(phrase->code()[i]);
                const auto digits = rime::T9PinyinMap::Instance().PinyinToDigitCode(reading);
                if (!digits || *digits != ctx->input().substr(offset, next - offset)) return {};
            }
            result.push_back(std::to_string(next));
            offset = next;
        }
        return result;
    }

    // Called only for a confirmed local edit, before the menu is consumed.
    std::vector<std::string> editedReadings() {
        if (!rime || !session_id_) return {};
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->schema() || !session->context()) return {};
        auto* ctx = session->context();
        if (ctx->get_option("_cyime_incognito") || ctx->composition().size() != 1) return {};
        const auto& segment = ctx->composition().back();
        if (!segment.menu || segment.start != 0 || segment.end != ctx->input().size()) return {};
        auto candidate = segment.menu->GetCandidateAt(0);
        if (!candidate || candidate->type() != "cyime_sentence_edit") return {};
        auto phrase = rime::As<rime::Phrase>(candidate);
        auto* component = rime::Dictionary::Require("dictionary");
        if (!phrase || !phrase->language() || !component) return {};
        rime::the<rime::Dictionary> dict(component->Create(rime::Ticket(session->schema(), "translator")));
        if (!dict || !dict->Load() || !dict->primary_table() || dict->name() != phrase->language()->name()) return {};
        std::vector<std::string> result{phrase->text()};
        for (const auto id : phrase->code()) result.push_back(dict->primary_table()->GetSyllableById(id));
        return result;
    }

    // Read single characters with the exact syllable ID of the original word.
    // Look up and revalidate against the very same live table on confirmation.
    std::vector<std::string> t9SentenceCharacters(const std::vector<std::string>& snapshot,
            const std::string& code, size_t begin, size_t end) {
        if (snapshot.size() < 5 || begin >= snapshot.size() - 3 || end != begin + 1) return {};
        const auto start = std::stoul(snapshot[begin + 2]);
        if (snapshot[0].substr(start, std::stoul(snapshot[end + 2]) - start) != code) return {};
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        auto t9 = rime::T9ProcessorRequire();
        const auto* dict = session && t9 ? t9->SentenceDictionary(session->engine(), snapshot[0]) : nullptr;
        if (!dict || !dict->loaded()) return {};
        auto candidate = session->context()->composition().back().menu->GetCandidateAt(0);
        auto phrase = rime::As<rime::Phrase>(rime::Candidate::GetGenuineCandidate(candidate));
        if (!phrase || begin >= phrase->code().size()) return {};
        const auto& table = dict->primary_table();
        auto words = table->QueryWords(phrase->code()[begin]);
        std::vector<std::string> result;
        for (; !words.exhausted() && result.size() < 500; words.Next()) {
            const auto* entry = words.entry();
            if (!entry) continue;
            const auto text = table->GetEntryText(*entry);
            if (text.size() == 3 && text >= "\xe4\xb8\x80" && text <= "\xe9\xbf\xbf")
                result.push_back(std::to_string(code.size()) + "\t" + text);
        }
        return result;
    }

    std::vector<std::string> sentenceEditCandidates(const std::string& code, const std::vector<int>& selections,
                                                    int originalBegin, int originalEnd) {
        if (!rime || !session_id_ || code.empty()) return {};
        if (rime::T9ProcessorRequire()) {
            if (originalBegin < 0 || originalEnd <= originalBegin || !selections.empty()) return {};
            return t9SentenceCharacters(sentenceEditSnapshot(), code, originalBegin, originalEnd);
        }
        auto source = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!source || !source->context()) return {};
        const auto schema = getCurrentSchema();
        if (schema.empty()) return {};
        const auto id = rime->create_session();
        if (!id) return {};
        struct Guard { RimeApi* api; RimeSessionId id; ~Guard() { api->destroy_session(id); } } guard{rime, id};
        if (!rime->select_schema(id, schema.c_str())) return {};
        auto isolated = rime::Service::instance().GetSession(static_cast<rime::SessionId>(id));
        if (!isolated || !isolated->context()) return {};
        auto ctx = isolated->context();
        for (const auto& option : source->context()->options()) ctx->set_option(option.first, option.second);
        for (const auto& property : source->context()->properties()) ctx->set_property(property.first, property.second);
        ctx->set_property("cyime_aux", "");  // 辅助码按主会话的输入位置记，隔离会话不用
        ctx->set_property("cyime_aux_auto", "");
        ctx->set_property(cyime::pinyin_selection::kProperty, "");
        ctx->set_property(cyime::pinyin_selection::kAppliedProperty, "");
        ctx->set_property(cyime::pinyin_selection::kAllowAbbreviationProperty, "1");
        ctx->set_input(code);
        for (size_t i = 0; i + 2 < selections.size(); i += 3) {
            if (!cyime::pinyin_selection::Select(ctx, isolated->schema(), isolated->engine(), code, schema,
                    selections[i + 1], selections[i + 2], selections[i])) break;
        }
        if (ctx->composition().empty() || !ctx->composition().back().menu) return {};
        std::vector<std::string> result;
        auto dictionary = cyime::pinyin_selection::OpenDictionary(isolated->schema());
        if (dictionary) {
            auto options = cyime::pinyin_selection::Options(ctx, isolated->schema(), isolated->engine(), dictionary.get());
            // Prefer the original sentence's reading at the current rail position,
            // but only while the remaining input still matches its original span.
            const auto& composition = source->context()->composition();
            if (!options.empty() && originalBegin >= 0 && originalEnd > originalBegin &&
                composition.size() == 1 && composition.back().menu) {
                auto candidate = composition.back().menu->GetCandidateAt(0);
                auto phrase = candidate ? rime::As<rime::Phrase>(rime::Candidate::GetGenuineCandidate(candidate)) : nullptr;
                if (phrase && static_cast<size_t>(originalEnd) <= phrase->code().size()) {
                    const auto spans = phrase->spans();
                    std::vector<size_t> bounds{spans.start()};
                    for (int i = 0; i < originalEnd; ++i) {
                        const auto next = spans.NextStop(bounds.back());
                        if (next <= bounds.back()) { bounds.clear(); break; }
                        bounds.push_back(next);
                    }
                    const auto& input = source->context()->input();
                    const auto keys = [](const std::string& value, size_t begin, size_t end) {
                        std::string result;
                        for (size_t i = begin; i < end; ++i) {
                            const char c = value[i];
                            if (c != '\'' && c != ' ' && c != '\t' && c != '\n' && c != '\r') result.push_back(c);
                        }
                        return result;
                    };
                    if (!bounds.empty() && bounds.back() <= input.size() && options.front().start <= code.size() &&
                        keys(input, bounds[originalBegin], bounds[originalEnd]) == keys(code, 0, code.size())) {
                        const auto railPrefix = keys(code, 0, options.front().start);
                        for (int i = originalBegin; i < originalEnd; ++i) {
                            if (keys(input, bounds[originalBegin], bounds[i]) != railPrefix) continue;
                            const auto endPrefix = keys(input, bounds[originalBegin], bounds[i + 1]);
                            const auto reading = phrase->code()[i];
                            const auto preferred = std::find_if(options.begin(), options.end(), [&](const auto& option) {
                                return option.start <= code.size() && option.end <= code.size() &&
                                    keys(code, 0, option.start) == railPrefix && keys(code, 0, option.end) == endPrefix &&
                                    option.syllable == reading;
                            });
                            if (preferred != options.end()) std::rotate(options.begin(), preferred, preferred + 1);
                            break;
                        }
                    }
                }
            }
            for (const auto& option : options) {
                result.push_back("\x1f" + std::to_string(option.syllable) + "\t" + option.pinyin + "\t" +
                    std::to_string(option.start) + "\t" + std::to_string(option.end) + "\t" +
                    (option.selected ? "1" : "0"));
            }
        }
        auto appendCandidates = [&](const std::string& query) {
            if (ctx->composition().empty() || !ctx->composition().back().menu) return;
            auto menu = ctx->composition().back().menu;
            menu->Prepare(500);
            for (size_t i = 0; i < menu->candidate_count(); ++i) {
                auto candidate = menu->GetCandidateAt(i);
                if (!candidate) continue;
                auto phrase = rime::As<rime::Phrase>(rime::Candidate::GetGenuineCandidate(candidate));
                if (!phrase || !phrase->is_exact_match() || phrase->start() != 0 || phrase->end() == 0 ||
                    phrase->end() > query.size() || phrase->text() != candidate->text()) continue;
                const auto& text = phrase->text();
                size_t characters = 0;
                bool valid = true;
                for (size_t p = 0; p < text.size(); p += 3, ++characters) {
                    if (static_cast<unsigned char>(text[p]) < 0xe4 || static_cast<unsigned char>(text[p]) > 0xe9 ||
                        p + 2 >= text.size() || (static_cast<unsigned char>(text[p + 1]) & 0xc0) != 0x80 ||
                        (static_cast<unsigned char>(text[p + 2]) & 0xc0) != 0x80) { valid = false; break; }
                }
                const auto spans = phrase->spans();
                if (valid && characters > 0 && phrase->code().size() == characters && spans.Count() == characters &&
                    spans.start() == 0 && spans.end() == phrase->end())
                    result.push_back(std::to_string(phrase->end()) + "\t" + text);
            }
        };
        const auto firstWord = result.size();
        appendCandidates(code);
        const auto fullEnd = result.size();
        // Ask the same engine for each selected prefix as well: full-sentence
        // ranking can otherwise push single-character choices beyond the menu limit.
        for (size_t i = 0; i + 2 < selections.size(); i += 3) {
            const int end = selections[i + 2];
            if (end <= 0 || static_cast<size_t>(end) >= code.size()) continue;
            const auto prefix = code.substr(0, end);
            ctx->set_property(cyime::pinyin_selection::kProperty, "");
            ctx->set_property(cyime::pinyin_selection::kAppliedProperty, "");
            ctx->set_input(prefix);
            bool valid = true;
            for (size_t j = 0; j <= i; j += 3) {
                if (!cyime::pinyin_selection::Select(ctx, isolated->schema(), isolated->engine(), prefix, schema,
                        selections[j + 1], selections[j + 2], selections[j])) { valid = false; break; }
            }
            if (valid) appendCandidates(prefix);
        }
        // Keep the best full-code result first, followed by the selected
        // syllable's alternatives, before the remaining full-code results.
        std::rotate(result.begin() + std::min(firstWord + 1, fullEnd), result.begin() + fullEnd, result.end());
        return result;
    }

    // 改完的整句原来没有注释（读音）和编码分段：编码条只能照原样显示输入，14 键就是大写内部码 MUBG…，
    // 回车也把这串上屏（12-06 平板）。按字典补回每个字的读音（和翻译器给整句的注释一样，空格分开），
    // 编码按字的边界分开。补不出来就照旧留空。
    void fillSentenceEditReading(const rime::an<rime::Session>& session, const rime::an<rime::Phrase>& original,
                                 rime::DictEntry& entry, const std::string& input, const rime::Spans& spans) {
        auto* component = rime::Dictionary::Require("dictionary");
        if (!session || !session->schema() || !component || !original->language() || entry.code.empty()) return;
        rime::the<rime::Dictionary> dict(component->Create(rime::Ticket(session->schema(), "translator")));
        if (!dict || !dict->Load() || !dict->primary_table() || dict->name() != original->language()->name()) return;
        std::string comment;
        for (const auto id : entry.code) {
            const auto syllable = dict->primary_table()->GetSyllableById(id);
            if (syllable.empty()) return;
            if (!comment.empty()) comment += ' ';
            comment += syllable;
        }
        const auto& before = original->preedit();
        const char delimiter = before.find('\'') != std::string::npos && before.find(' ') == std::string::npos ? '\'' : ' ';
        std::string preedit;
        size_t offset = 0;
        for (size_t i = 0; i < entry.code.size(); ++i) {
            const auto next = spans.NextStop(offset);
            if (next <= offset || next > input.size()) return;
            const auto part = input.substr(offset, next - offset);
            if (!preedit.empty() && preedit.back() != '\'' && preedit.back() != ' ' &&
                part.front() != '\'' && part.front() != ' ') preedit += delimiter;
            preedit += part;
            offset = next;
        }
        if (offset != input.size()) return;
        entry.comment = std::move(comment);
        entry.preedit = std::move(preedit);
    }

    bool applySentenceEdit(const std::string& input, const std::string& sentence,
                           size_t begin, size_t end, const std::string& code,
                           const std::string& replacement, const std::vector<int>& lengths,
                           const std::vector<int>& selections) {
        const auto snapshot = sentenceEditSnapshot();
        if (snapshot.size() < 5 || snapshot[0] != input || snapshot[1] != sentence ||
            begin >= end || end + 2 >= snapshot.size() || code.empty() != replacement.empty()) return false;
        auto source = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        auto ctx = source->context();
        auto original = rime::As<rime::Phrase>(rime::Candidate::GetGenuineCandidate(
            ctx->composition().back().menu->GetCandidateAt(0)));
        if (!original || !original->language()) return false;
        const size_t start = std::stoul(snapshot[begin + 2]);
        const size_t finish = std::stoul(snapshot[end + 2]);
        if (rime::T9ProcessorRequire()) {
            if (code.empty() || lengths != std::vector<int>{static_cast<int>(code.size()), 1} ||
                selections != std::vector<int>{0} || replacement.size() != 3) return false;
            const auto words = t9SentenceCharacters(snapshot, code, begin, end);
            const auto record = std::to_string(code.size()) + "\t" + replacement;
            if (std::find(words.begin(), words.end(), record) == words.end()) return false;

            // Same keys and same syllable IDs. Keep both sides verbatim. Never
            // select the prefix: re-decoding the rest can turn 民共和国 into 您共和国.
            auto& segment = ctx->composition().back();
            auto entry = rime::New<rime::DictEntry>(original->entry());
            entry->text.replace(begin * 3, 3, replacement);
            entry->comment = segment.menu->GetCandidateAt(0)->comment();
            auto revised = rime::New<rime::Phrase>(original->language(), "cyime_sentence_edit", 0, input.size(), entry);
            revised->set_syllabifier(rime::New<SentenceEditSyllabifier>(original->spans()));
            auto menu = rime::New<rime::Menu>();
            menu->AddTranslation(rime::New<rime::UniqueTranslation>(revised));
            menu->Prepare(1);
            if (!menu->candidate_count()) return false;
            segment.menu = std::move(menu);
            return true;
        }
        if (code.empty()) {
            const auto next = input.substr(0, start) + input.substr(finish);
            if (next.empty()) {
                ctx->set_input("");
                return true;
            }
            auto entry = original->entry();
            entry.text = sentence.substr(0, begin * 3) + sentence.substr(end * 3);
            entry.code.erase(entry.code.begin() + begin, entry.code.begin() + end);
            entry.comment.clear(); entry.preedit.clear(); entry.custom_code.clear(); entry.matching_code_size = 0;
            rime::Spans spans;
            for (size_t i = 0; i <= begin; ++i) spans.AddVertex(std::stoul(snapshot[i + 2]));
            for (size_t i = end + 1; i + 2 < snapshot.size(); ++i)
                spans.AddVertex(start + std::stoul(snapshot[i + 2]) - finish);
            fillSentenceEditReading(source, original, entry, next, spans);
            auto phrase = rime::New<rime::Phrase>(original->language(), "cyime_sentence_edit", 0, next.size(),
                                                  rime::New<rime::DictEntry>(entry));
            phrase->set_syllabifier(rime::New<SentenceEditSyllabifier>(std::move(spans)));
            rime::Segment segment(0, next.size());
            segment.status = rime::Segment::kSelected;
            segment.menu = rime::New<rime::Menu>();
            segment.menu->AddTranslation(rime::New<rime::UniqueTranslation>(phrase));
            segment.menu->Prepare(1);
            rime::Composition combined;
            combined.Reset(next);
            combined.push_back(std::move(segment));
            ctx->set_input(next);
            ctx->set_composition(std::move(combined));
            ctx->BeginEditing();
            return true;
        }
        const auto id = rime->create_session();
        if (!id) return false;
        struct Guard { RimeApi* api; RimeSessionId id; ~Guard() { api->destroy_session(id); } } guard{rime, id};
        const auto schema = getCurrentSchema();
        if (schema.empty() || !rime->select_schema(id, schema.c_str())) return false;
        auto isolated = rime::Service::instance().GetSession(static_cast<rime::SessionId>(id));
        if (!isolated || !isolated->context()) return false;
        auto local = isolated->context();
        for (const auto& option : ctx->options()) local->set_option(option.first, option.second);
        for (const auto& property : ctx->properties()) local->set_property(property.first, property.second);
        local->set_property("cyime_aux", "");  // 辅助码按主会话的输入位置记，隔离会话不用
        local->set_property("cyime_aux_auto", "");
        if (lengths.empty() || lengths.size() % 2 != 0) return false;
        rime::DictEntry middle = original->entry();
        middle.text.clear();
        middle.code.clear();
        middle.comment.clear(); middle.preedit.clear(); middle.custom_code.clear(); middle.matching_code_size = 0;
        rime::Spans localSpans;
        localSpans.AddVertex(0);
        size_t codeOffset = 0, textOffset = 0, localCharacters = 0, selectionOffset = 0;
        local->set_property(cyime::pinyin_selection::kAllowAbbreviationProperty, "1");
        for (size_t partIndex = 0; partIndex < lengths.size(); partIndex += 2) {
            const int codeLength = lengths[partIndex], chars = lengths[partIndex + 1];
            if (codeLength <= 0 || chars <= 0 || codeOffset + codeLength > code.size() ||
                textOffset + static_cast<size_t>(chars) * 3 > replacement.size()) return false;
            const auto partCode = code.substr(codeOffset, codeLength);
            const auto partText = replacement.substr(textOffset, chars * 3);
            local->set_property(cyime::pinyin_selection::kProperty, "");
            local->set_property(cyime::pinyin_selection::kAppliedProperty, "");
            local->set_input(partCode);
            if (selectionOffset >= selections.size() || selections[selectionOffset] < 0) return false;
            const auto count = static_cast<size_t>(selections[selectionOffset++]);
            if (count > (selections.size() - selectionOffset) / 3) return false;
            for (size_t i = 0; i < count; ++i, selectionOffset += 3) {
                if (!cyime::pinyin_selection::Select(local, isolated->schema(), isolated->engine(), partCode, schema,
                        selections[selectionOffset + 1], selections[selectionOffset + 2], selections[selectionOffset])) return false;
            }
            if (local->composition().empty() || !local->composition().back().menu) return false;
            auto menu = local->composition().back().menu;
            menu->Prepare(500);
            rime::an<rime::Phrase> chosen;
            for (size_t i = 0; i < menu->candidate_count(); ++i) {
                auto candidate = menu->GetCandidateAt(i);
                if (!candidate || candidate->text() != partText) continue;
                auto phrase = rime::As<rime::Phrase>(rime::Candidate::GetGenuineCandidate(candidate));
                if (phrase && phrase->text() == partText && phrase->is_exact_match() &&
                    phrase->start() == 0 && phrase->end() == partCode.size()) { chosen = phrase; break; }
            }
            if (!chosen) return false;
            const auto chosenSpans = chosen->spans();
            if (chosen->code().size() != static_cast<size_t>(chars) || chosenSpans.Count() != static_cast<size_t>(chars) ||
                chosenSpans.start() != 0 || chosenSpans.end() != partCode.size()) return false;
            size_t offset = 0;
            for (int i = 0; i < chars; ++i) {
                const auto next = chosenSpans.NextStop(offset);
                if (next <= offset) return false;
                localSpans.AddVertex(codeOffset + next);
                offset = next;
            }
            middle.text += partText;
            const auto chosenCode = chosen->code();
            middle.code.insert(middle.code.end(), chosenCode.begin(), chosenCode.end());
            codeOffset += codeLength;
            textOffset += static_cast<size_t>(chars) * 3;
            localCharacters += chars;
        }
        if (codeOffset != code.size() || textOffset != replacement.size() || selectionOffset != selections.size()) return false;
        auto part = [&](size_t first, size_t last) {
            auto value = original->entry();
            value.text = sentence.substr(first * 3, (last - first) * 3);
            value.code = rime::Code(original->code().begin() + first, original->code().begin() + last);
            value.comment.clear(); value.preedit.clear(); value.custom_code.clear(); value.matching_code_size = 0;
            return value;
        };
        const auto prefix = part(0, begin);
        const auto suffix = part(end, original->code().size());
        const auto language = original->language();
        const auto next = input.substr(0, start) + code + input.substr(finish);
        rime::Composition combined;
        combined.Reset(next);
        rime::DictEntry entry = prefix;
        entry.text += middle.text + suffix.text;
        entry.code.insert(entry.code.end(), middle.code.begin(), middle.code.end());
        entry.code.insert(entry.code.end(), suffix.code.begin(), suffix.code.end());
        rime::Spans spans;
        for (size_t i = 0; i <= begin; ++i) spans.AddVertex(std::stoul(snapshot[i + 2]));
        size_t localOffset = 0;
        for (size_t i = 0; i < localCharacters; ++i) {
            const auto nextOffset = localSpans.NextStop(localOffset);
            if (nextOffset <= localOffset) return false;
            spans.AddVertex(start + nextOffset);
            localOffset = nextOffset;
        }
        for (size_t i = end + 1; i + 2 < snapshot.size(); ++i)
            spans.AddVertex(start + code.size() + std::stoul(snapshot[i + 2]) - finish);
        fillSentenceEditReading(source, original, entry, next, spans);
        auto phrase = rime::New<rime::Phrase>(language, "cyime_sentence_edit", 0, next.size(), rime::New<rime::DictEntry>(entry));
        phrase->set_syllabifier(rime::New<SentenceEditSyllabifier>(std::move(spans)));
        rime::Segment segment(0, next.size());
        segment.status = rime::Segment::kSelected;
        segment.menu = rime::New<rime::Menu>();
        segment.menu->AddTranslation(rime::New<rime::UniqueTranslation>(phrase));
        segment.menu->Prepare(1);
        combined.push_back(std::move(segment));
        ctx->set_input(next);
        ctx->set_composition(std::move(combined));
        ctx->BeginEditing();
        return true;
    }

    // A transient session keeps preview edits and candidate generation out of the live session.
    // T9 uses a process-global active processor; do not create another session while it is active.
    // A cancelled press can restore raw input only from an unselected, unpaged spelling.
    bool canSpeculatePinyinKey(int keycode) {
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context() || !session->schema()) return false;
        auto ctx = session->context();
        const auto& composition = ctx->composition();
        if (ctx->caret_pos() != ctx->input().size() || composition.GetConfirmedPosition() != 0) return false;
        for (const auto& segment : composition) {
            if (segment.selected_index != 0 || segment.HasTag("paging")) return false;
        }
        // A Rime binding can move the highlight or submit text without appending to input.
        // Retain the list identity so that switching schemas or replacing the config refreshes this cache.
        const auto bindings = session->schema()->config()->GetList("key_binder/bindings");
        if (bindings != speculation_bindings_) {
            speculation_bindings_ = bindings;
            speculation_bound_keys_.clear();
            if (bindings) {
                for (const auto& entry : *bindings) {
                    const auto map = rime::As<rime::ConfigMap>(entry);
                    const auto accept = map ? map->GetValue("accept") : nullptr;
                    rime::KeyEvent key;
                    if (accept && key.Parse(accept->str()) && key.modifier() == 0) {
                        speculation_bound_keys_.insert(key.keycode());
                    }
                }
            }
        }
        return speculation_bound_keys_.count(keycode) == 0;
    }

    std::vector<std::string> pinyinEditSnapshot() {
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return {};
        auto ctx = session->context();
        auto confirmed = ctx->composition().GetConfirmedPosition();
        std::string confirmed_text;
        for (const auto& segment : ctx->composition()) {
            if (segment.end > confirmed || segment.status < rime::Segment::kSelected) break;
            if (auto candidate = segment.GetSelectedCandidate()) confirmed_text += candidate->text();
        }
        return {ctx->input(), std::to_string(ctx->caret_pos()), std::to_string(confirmed),
                confirmed_text, ctx->GetPreedit().text};
    }

    void setCaret(int caret) {
        if (rime && session_id_) rime->set_caret_pos(session_id_, static_cast<size_t>(std::max(0, caret)));
    }

    std::vector<std::string> pinyinSyllableOptions() {
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->context()) return {};
        auto dictionary = cyime::pinyin_selection::OpenDictionary(session->schema());
        if (!dictionary) return {};
        const auto options = cyime::pinyin_selection::Options(
            session->context(), session->schema(), session->engine(), dictionary.get());
        std::vector<std::string> result;
        result.reserve(options.size());
        for (const auto& option : options) {
            result.push_back(std::to_string(option.syllable) + "\t" + option.pinyin + "\t" +
                std::to_string(option.start) + "\t" + std::to_string(option.end) + "\t" +
                (option.selected ? "1" : "0"));
        }
        return result;
    }

    bool selectPinyinSyllable(const std::string& expectedInput, const std::string& expectedSchema,
                              int start, int end, int syllable) {
        if (start < 0 || end <= start || syllable < 0) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        return session && cyime::pinyin_selection::Select(session->context(), session->schema(), session->engine(),
            expectedInput, expectedSchema, static_cast<size_t>(start),
            static_cast<size_t>(end), static_cast<rime::SyllableId>(syllable), /* keep_fuzzy = */ true);
    }

    int pinyinSyllablesChosen() {
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        return session ? static_cast<int>(cyime::pinyin_selection::ChosenCount(
            session->context(), session->schema())) : 0;
    }

    bool undoPinyinSyllable(const std::string& expectedInput, const std::string& expectedSchema) {
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        return session && cyime::pinyin_selection::Undo(session->context(), session->schema(),
            expectedInput, expectedSchema);
    }

    bool setInput(const char* input) {
        if (!rime || !session_id_) {
            LOGE("setInput: rime or session not available");
            return false;
        }
        if (!input || strlen(input) == 0) {
            LOGD("setInput: empty input, clearing composition");
            rime->clear_composition(session_id_);
            return true;
        }
        LOGD("setInput: '%s'", input);
        ensureCandidateComments();
        return rime->set_input(session_id_, input);
    }

    // A transient session keeps preview edits and candidate generation out of the live session.
    // T9 uses a process-global active processor; do not create another session while it is active.
    std::vector<std::string> glidePreview(const std::string& code) {
        if (!rime || !session_id_ || code.empty() || rime::T9ProcessorRequire()) return {};
        auto source = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!source || !source->context()) return {};
        auto original = source->context();
        const std::string input = original->input();
        const size_t caret = std::min(original->caret_pos(), input.size());
        if (caret < original->composition().GetConfirmedPosition()) return {};
        const std::string schema = getCurrentSchema();
        if (schema.empty()) return {};
        const RimeSessionId id = rime->create_session();
        if (!id) return {};
        struct Guard {
            RimeApi* api; RimeSessionId id;
            ~Guard() { api->destroy_session(id); }
        } guard{rime, id};
        if (!rime->select_schema(id, schema.c_str())) return {};
        auto isolated = rime::Service::instance().GetSession(static_cast<rime::SessionId>(id));
        if (!isolated || !isolated->context()) return {};
        auto ctx = isolated->context();
        for (const auto& option : original->options()) ctx->set_option(option.first, option.second);
        for (const auto& property : original->properties()) ctx->set_property(property.first, property.second);
        ctx->set_property("cyime_aux", "");  // 辅助码按主会话的输入位置记，隔离会话不用
        ctx->set_property("cyime_aux_auto", "");
        ctx->set_input(input);
        auto composition = original->composition();
        ctx->set_composition(std::move(composition));
        const std::string separator = !input.empty() && input.back() != '\'' ? "'" : "";
        const std::string inserted = separator + code;
        const std::string next = input.substr(0, caret) + inserted + input.substr(caret);
        ctx->set_input(next);
        rime->set_caret_pos(id, caret + inserted.size());
        RIME_STRUCT(RimeContext, result);
        if (!rime->get_context(id, &result)) return {};
        std::vector<std::string> values = {next, result.composition.preedit ? result.composition.preedit : "",
                                           result.menu.is_last_page ? "0" : "1"};
        for (int i = 0; i < result.menu.num_candidates; ++i) {
            values.emplace_back(result.menu.candidates[i].text ? result.menu.candidates[i].text : "");
            values.emplace_back(result.menu.candidates[i].comment ? result.menu.candidates[i].comment : "");
        }
        rime->free_context(&result);
        return values;
    }

    CompositionResult getComposition() {
        CompositionResult result;
        if (!rime || !session_id_) {
            LOGE("getComposition: rime or session not available");
            return result;
        }

        // 1. raw input
        const char* input = rime->get_input(session_id_);
        result.input = input ? input : "";

        // 2. context: preedit + candidates + pagination
        RIME_STRUCT(RimeContext, context);
        if (rime->get_context(session_id_, &context)) {
            if (context.composition.preedit) {
                result.preedit = context.composition.preedit;
            }
            LOGI("getComposition: input='%s' num_candidates=%d", result.input.c_str(), context.menu.num_candidates);
            for (int i = 0; i < context.menu.num_candidates; ++i) {
                const char* text = context.menu.candidates[i].text;
                const char* comment = context.menu.candidates[i].comment;
                LOGI("Candidate[%d]: text='%s' comment='%s'", i, text ? text : "", comment ? comment : "");
                result.candidates.push_back(std::make_pair(
                    text ? text : "",
                    comment ? comment : ""
                ));
            }
            result.learned = learnedMarks(context.menu.page_no * context.menu.page_size, context.menu.num_candidates);
            result.corrections = correctionMarks(context.menu.page_no * context.menu.page_size, context.menu.num_candidates);
            result.expandedOnly = expandedOnlyMarks(context.menu.page_no * context.menu.page_size, context.menu.num_candidates);
            result.hasNextPage = !context.menu.is_last_page;
            result.hasPrevPage = context.menu.page_no > 0;
            rime->free_context(&context);
        }

        // Snapshot reads never consume commit effects. Only command results / commit() do.

        // 4. status: ascii mode
        RIME_STRUCT(RimeStatus, status);
        if (rime->get_status(session_id_, &status)) {
            result.isAsciiMode = status.is_ascii_mode;
            rime->free_status(&status);
        }

        return result;
    }

    const char* getInput() {
        if (!rime || !session_id_) return "";
        const char* input = rime->get_input(session_id_);
        LOGD("getInput: '%s'", input ? input : "(null)");
        return input ? input : "";
    }

    void getCandidates(std::vector<std::string>& candidates) {
        if (!rime || !session_id_) return;
        
        RIME_STRUCT(RimeContext, context);
        if (rime->get_context(session_id_, &context)) {
            LOGD("getCandidates: num_candidates=%d", context.menu.num_candidates);
            if (context.menu.num_candidates > 0) {
                for (int i = 0; i < context.menu.num_candidates; ++i) {
                    const char* text = context.menu.candidates[i].text;
                    LOGD("Candidate %d: '%s'", i, text ? text : "(null)");
                    candidates.push_back(text ? text : "");
                }
            }
            rime->free_context(&context);
        } else {
            LOGD("getCandidates: no context available");
        }
    }

    void getCandidatesWithComments(std::vector<std::pair<std::string, std::string>>& candidates) {
        if (!rime || !session_id_) return;
        
        RIME_STRUCT(RimeContext, context);
        if (rime->get_context(session_id_, &context)) {
            LOGD("getCandidatesWithComments: num_candidates=%d", context.menu.num_candidates);
            if (context.menu.num_candidates > 0) {
                for (int i = 0; i < context.menu.num_candidates; ++i) {
                    const char* text = context.menu.candidates[i].text;
                    const char* comment = context.menu.candidates[i].comment;
                    candidates.push_back(std::make_pair(
                        text ? text : "",
                        comment ? comment : ""
                    ));
                }
            }
            rime->free_context(&context);
        }
    }

    // A candidate the user typed before: a whole dictionary entry (not a sentence assembled from
    // several words) of two or more characters that the user dictionary has committed.
    std::vector<bool> learnedMarks(size_t offset, size_t count) {
        std::vector<bool> marks(count, false);
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || session->context()->composition().empty()) return marks;
        auto menu = session->context()->composition().back().menu;
        if (!menu) return marks;
        for (size_t i = 0; i < count && offset + i < menu->candidate_count(); ++i) {
            auto cand = menu->GetCandidateAt(offset + i);
            if (!cand || (cand->type() == "simplified" && cyime::emoji_limit::IsEmoji(cand->text()))) continue;
            auto genuine = rime::Candidate::GetGenuineCandidate(cand);
            const rime::DictEntry* entry = nullptr;
            if (auto sentence = rime::As<rime::Sentence>(genuine)) {
                if (sentence->components().size() == 1) entry = &sentence->components().front();
            } else if (auto phrase = rime::As<rime::Phrase>(genuine)) {
                entry = &phrase->entry();
            }
            size_t chars = 0;
            if (entry) for (unsigned char c : entry->text) chars += (c & 0xC0) != 0x80;
            // Only the user's own words: a learned word the schema's dictionary already has is an
            // ordinary word with a usage count, and marking those covered most common words (2026-10-30).
            marks[i] = entry && entry->commit_count > 0 && chars >= 2 && !inSystemDictionary(entry->text);
        }
        return marks;
    }

    // 同类多余的扩展候选（cyime_datetime_extra / cyime_greek_extra）：不占候选栏顶条，只在展开页显示。
    std::vector<bool> expandedOnlyMarks(size_t offset, size_t count) {
        std::vector<bool> marks(count, false);
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || session->context()->composition().empty()) return marks;
        auto menu = session->context()->composition().back().menu;
        if (!menu) return marks;
        for (size_t i = 0; i < count && offset + i < menu->candidate_count(); ++i) {
            auto cand = menu->GetCandidateAt(offset + i);
            marks[i] = cand && cyime::emoji_limit::IsExpandedExtraType(cand->type());
        }
        return marks;
    }

    // Whether the current schema's translator dictionary has this text (its reverse lookup table).
    bool inSystemDictionary(const std::string& text) {
        char schema_id[256] = {0};
        if (!rime || !session_id_ || !rime->get_current_schema(session_id_, schema_id, sizeof(schema_id))) return false;
        if (system_dict_schema_ != schema_id) {
            system_dict_schema_ = schema_id;
            system_dict_.reset();
            RimeConfig config = {0};
            if (rime->schema_open(schema_id, &config)) {
                const char* dict = rime->config_get_cstring(&config, "translator/dictionary");
                auto* rldc = dynamic_cast<rime::ReverseLookupDictionaryComponent*>(
                    rime::ReverseLookupDictionary::Require("reverse_lookup_dictionary"));
                if (dict && rldc) {
                    system_dict_.reset(rldc->Create(dict));
                    if (system_dict_ && !system_dict_->Load()) system_dict_.reset();
                }
                rime->config_close(&config);
            }
        }
        std::string code;
        return system_dict_ && system_dict_->ReverseLookup(text, &code);
    }
    std::string system_dict_schema_;
    std::unique_ptr<rime::ReverseLookupDictionary> system_dict_;

    // A candidate reached through spelling correction: its syllables as "typed=correct" for the
    // corrected ones and "typed" for the rest, so the candidate bar can show how it was fixed.
    std::vector<std::string> correctionMarks(size_t offset, size_t count) {
        std::vector<std::string> marks(count);
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || session->context()->composition().empty()) return marks;
        auto menu = session->context()->composition().back().menu;
        if (!menu) return marks;
        for (size_t i = 0; i < count && offset + i < menu->candidate_count(); ++i) {
            auto displayed = menu->GetCandidateAt(offset + i);
            auto genuine = rime::Candidate::GetGenuineCandidate(displayed);
            if (auto phrase = rime::As<rime::Phrase>(genuine)) {
                marks[i] = phrase->correction_marks();
                if (displayed->type() == "cyime_omission") {
                    // Keep the corrected syllables highlighted without repeating the whole sentence.
                    std::istringstream syllables(marks[i]);
                    marks[i].clear();
                    for (std::string syllable; syllables >> syllable;) {
                        if (syllable.find('=') == std::string::npos) continue;
                        if (!marks[i].empty()) marks[i] += ' ';
                        marks[i] += syllable;
                    }
                }
            }
        }
        return marks;
    }

    // Diagnostic snapshot: preserve actual engine order, type and score, never infer from text.
    std::vector<std::vector<std::string>> inspectCandidates(size_t limit) {
        return inspectSession(session_id_, limit);
    }

    // 查词页（他 11-30「查词页改版」、12-07「照做」）：在一个临时会话里按 [schema] 打 [code]，读前 [limit] 个候选，
    // 列同 inspectCandidates。不提交、不学习（无痕），不碰正在打字的那个会话；九键临时会话顶掉的 T9Processor 指针用完放回。
    std::vector<std::vector<std::string>> lookupCandidates(const std::string& schema, const std::string& code, size_t limit) {
        std::vector<std::vector<std::string>> rows;
        if (!rime || !initialized_ || schema.empty() || code.empty()) return rows;
        rime::T9Processor* live_t9 = rime::T9ProcessorRequire();
        const RimeSessionId id = rime->create_session();
        if (!id) return rows;
        if (rime->select_schema(id, schema.c_str())) {
            copyLiveOptions(id);
            rime->set_option(id, "ascii_mode", False);
            rime->set_option(id, "_cyime_incognito", True);
            rime->set_option(id, "_cyime_candidate_comments", True);
            if (rime->simulate_key_sequence(id, code.c_str())) rows = inspectSession(id, limit);
        }
        rime->destroy_session(id);
        rime::T9ProcessorReactivate(live_t9);
        return rows;
    }

    // 查词页「添加」查不到的词：和打字时选过一次一样（他 11-30「不另开一套」）。临时会话里打 [code]，
    // 从左到右每次选能接上 [word] 的最长候选，选完整个词上屏，引擎照常记进用户词库。上屏的正好是 [word] 才算成功。
    bool learnWord(const std::string& schema, const std::string& code, const std::string& word) {
        if (!rime || !initialized_ || schema.empty() || code.empty() || word.empty()) return false;
        rime::T9Processor* live_t9 = rime::T9ProcessorRequire();
        const RimeSessionId id = rime->create_session();
        if (!id) return false;
        bool learned = false;
        if (rime->select_schema(id, schema.c_str())) {
            copyLiveOptions(id);
            rime->set_option(id, "ascii_mode", False);
            rime->set_option(id, "_cyime_incognito", False);
            if (rime->simulate_key_sequence(id, code.c_str())) {
                std::string left = word;
                for (int step = 0; !left.empty() && step < 32; ++step) {
                    auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(id));
                    auto* ctx = session ? session->context() : nullptr;
                    if (!ctx || ctx->composition().empty() || !ctx->composition().back().menu) break;
                    auto menu = ctx->composition().back().menu;
                    menu->Prepare(300);
                    int pick = -1;
                    size_t best = 0;
                    for (size_t i = 0; i < menu->candidate_count(); ++i) {
                        auto c = menu->GetCandidateAt(i);
                        if (!c) break;
                        const auto& text = c->text();
                        if (text.size() > best && left.compare(0, text.size(), text) == 0) { best = text.size(); pick = static_cast<int>(i); }
                    }
                    if (pick < 0 || !rime->select_candidate(id, static_cast<size_t>(pick))) break;
                    left.erase(0, best);
                }
                RIME_STRUCT(RimeCommit, commit);
                if (left.empty() && rime->get_commit(id, &commit)) {
                    learned = commit.text && word == commit.text;
                    rime->free_commit(&commit);
                }
            }
        }
        rime->destroy_session(id);
        rime::T9ProcessorReactivate(live_t9);
        return learned;
    }

    // 临时会话照正在打字那个会话的开关（简繁、候选注释等），查到的候选才和平时打字一样。
    void copyLiveOptions(RimeSessionId id) {
        auto live = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        auto temp = rime::Service::instance().GetSession(static_cast<rime::SessionId>(id));
        if (!live || !live->context() || !temp || !temp->context()) return;
        for (const auto& option : live->context()->options()) temp->context()->set_option(option.first, option.second);
    }

    std::vector<std::vector<std::string>> inspectSession(RimeSessionId id, size_t limit) {
        std::vector<std::vector<std::string>> rows;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(id));
        if (!session || session->context()->composition().empty()) return rows;
        auto menu = session->context()->composition().back().menu;
        if (!menu) return rows;
        menu->Prepare(limit);
        for (size_t i = 0; i < limit && i < menu->candidate_count(); ++i) {
            auto c = menu->GetCandidateAt(i);
            if (!c) break;
            auto genuine = rime::Candidate::GetGenuineCandidate(c);
            auto phrase = rime::As<rime::Phrase>(genuine);
            std::string components;
            if (auto sentence = rime::As<rime::Sentence>(genuine)) {
                for (const auto& entry : sentence->components()) {
                    components += entry.text + ":" + std::to_string(entry.weight) + ":" +
                        std::to_string(entry.quality_len) + ";";
                }
            }
            rows.push_back({c->text(), c->comment(), genuine->type(), std::to_string(c->quality()),
                            std::to_string(i), std::to_string(c->start()), std::to_string(c->end()),
                            phrase ? std::to_string(phrase->weight()) : "",
                            phrase ? phrase->code().ToString() : "", components});
        }
        return rows;
    }

    bool selectCandidate(int index) {
        if (!rime || !session_id_) return false;
        return rime->select_candidate_on_current_page(session_id_, index);
    }

    // 跨页遍历整个候选列表（librime candidate_list 迭代器，与引擎分页无关），
    // 供候选展开页本地分页使用；maxCount 防御超大列表。
    bool getAllCandidates(std::vector<std::pair<std::string, std::string>>& candidates,
                          size_t maxCount, int offset = 0,
                          std::vector<bool>* expandedOnly = nullptr) {
        if (!rime || !session_id_) return false;
        RimeCandidateListIterator iterator;
        if (!rime->candidate_list_from_index(session_id_, &iterator, offset)) return false;
        while (candidates.size() < maxCount && rime->candidate_list_next(&iterator)) {
            const char* text = iterator.candidate.text;
            const char* comment = iterator.candidate.comment;
            candidates.push_back(std::make_pair(
                text ? text : "",
                comment ? comment : ""
            ));
        }
        rime->candidate_list_end(&iterator);
        if (expandedOnly) {
            const size_t start = offset > 0 ? static_cast<size_t>(offset) : 0;
            *expandedOnly = expandedOnlyMarks(start, candidates.size());
        }
        LOGD("getAllCandidates: collected=%zu (max=%zu)", candidates.size(), maxCount);
        return true;
    }

    // 按候选列表全局索引选词（跨页，与 candidate_list 遍历顺序一致）
    bool selectCandidateByGlobalIndex(int index) {
        if (!rime || !session_id_ || index < 0) {
            LOGD("selectCandidateByGlobalIndex: invalid state, index=%d", index);
            return false;
        }
        bool result = rime->select_candidate(session_id_, static_cast<size_t>(index));
        LOGD("selectCandidateByGlobalIndex: index=%d -> %d", index, result ? 1 : 0);
        return result;
    }

    // 删除当前页候选（标准 C API delete_candidate_on_current_page）：
    // librime 对 Phrase 候选执行 userdb tombstone（UpdateEntry -1），
    // 即自造词/调频词删除；非用户词由 rime 侧自行判定，无副作用。
    bool deleteCandidateOnCurrentPage(int index) {
        if (!rime || !session_id_ || index < 0) return false;
        auto session = rime::Service::instance().GetSession(session_id_);
        if (session && session->context() && !session->context()->composition().empty()) {
            int size = 5;
            session->schema()->config()->GetInt("menu/page_size", &size);
            auto& segment = session->context()->composition().back();
            return deleteCandidateByGlobalIndex(
                (segment.selected_index / std::max(1, size)) * std::max(1, size) + index);
        }
        return rime->delete_candidate_on_current_page(session_id_, index);
    }

    // 按候选列表全局索引删除（跨页，与 candidate_list 遍历顺序一致），
    // 供候选展开页本地分页长按删除自造词。
    bool deleteCandidateByGlobalIndex(int index) {
        if (!rime || !session_id_ || index < 0) {
            LOGD("deleteCandidateByGlobalIndex: invalid state, index=%d", index);
            return false;
        }
        auto session = rime::Service::instance().GetSession(session_id_);
        bool policy = false;
        if (session) session->schema()->config()->GetBool("cyime/candidate_policy", &policy);
        if (policy && session->context() && !session->context()->composition().empty()) {
            auto* context = session->context();
            auto menu = context->composition().back().menu;
            auto candidate = menu ? menu->GetCandidateAt(static_cast<size_t>(index)) : nullptr;
            if (!candidate || !cyime::HideCandidate(candidate->text())) return false;
            // Persist first. Never report success on failed storage, and do not
            // erase unrelated learning entries when the action means "hide".
            context->RefreshNonConfirmedComposition();
            return true;
        }
        bool result = rime->delete_candidate(session_id_, static_cast<size_t>(index));
        LOGD("deleteCandidateByGlobalIndex: index=%d -> %d", index, result ? 1 : 0);
        return result;
    }
    
    // 长按删除 = 忘掉这条候选的学习记录：用户词库里删掉它的记录（次数和权重都不留），
    // 词库里本来就有的词回到原来的位置，自造词消失；以后再选它从头学起。
    // 整句按文字和完整读音忘掉，保留单独选过的组成词。所有方案一致，不再屏蔽文字。
    // 返回 0 失败、1 已忘掉（词还在候选里）、2 没有学习记录（排序不变）、3 已忘掉且不再出现（自造词）。
    // Developer tool: takes back what automated typing taught the user dictionary of the current schema
    // (rows "text<TAB>commits"); returns the number of commits taken back, or -1.
    int unlearn(const std::string& rows) {
        if (!rime || !session_id_) return -1;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->schema()) return -1;
        auto* dictionaries = rime::Dictionary::Require("dictionary");
        auto* userDictionaries = rime::UserDictionary::Require("user_dictionary");
        if (!dictionaries || !userDictionaries) return -1;
        const rime::Ticket ticket(session->schema(), "translator");
        rime::the<rime::Dictionary> dictionary(dictionaries->Create(ticket));
        rime::the<rime::UserDictionary> userDictionary(userDictionaries->Create(ticket));
        if (!dictionary || !userDictionary || !dictionary->Load() || !userDictionary->Load() ||
            userDictionary->readonly()) return -1;
        userDictionary->set_context_learning(KeepsPlaces(session->schema()));
        // A just-accepted script candidate can still be in the shared DB's
        // write batch. Unlearn scans persisted entries, so flush that batch
        // before looking up the word, without waiting for the next key.
        userDictionary->CommitPendingTransaction();
        int taken = 0;
        size_t start = 0;
        while (start < rows.size()) {
            size_t end = rows.find('\n', start);
            if (end == std::string::npos) end = rows.size();
            const std::string line = rows.substr(start, end - start);
            start = end + 1;
            const auto tab = line.find('\t');
            if (tab == std::string::npos) continue;
            const int n = std::atoi(line.c_str() + tab + 1);
            const int got = userDictionary->Unlearn(line.substr(0, tab), n);
            taken += got;
        }
        if (auto* context = session->context()) context->RefreshNonConfirmedComposition();
        return taken;
    }

    // Developer tool: teaches the current schema's user dictionary words the user wrote elsewhere (his own
    // messages), as if each was picked that many times. Rows "text<TAB>pin yin<TAB>commits"; returns the
    // number of words taught, or -1.
    int learn(const std::string& rows) {
        if (!rime || !session_id_) return -1;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->schema()) return -1;
        auto* userDictionaries = rime::UserDictionary::Require("user_dictionary");
        if (!userDictionaries) return -1;
        const rime::Ticket ticket(session->schema(), "translator");
        rime::the<rime::UserDictionary> userDictionary(userDictionaries->Create(ticket));
        if (!userDictionary || !userDictionary->Load() || userDictionary->readonly()) return -1;
        // The commit just made may still be open (Rime writes it on the next key): what is taught here is not part of
        // it, and deleting that commit must not take it back (Unlearn).
        userDictionary->CommitPendingTransaction();
        int taught = 0;
        size_t start = 0;
        while (start < rows.size()) {
            size_t end = rows.find('\n', start);
            if (end == std::string::npos) end = rows.size();
            const std::string line = rows.substr(start, end - start);
            start = end + 1;
            const auto tab = line.find('\t');
            const auto tab2 = tab == std::string::npos ? std::string::npos : line.find('\t', tab + 1);
            if (tab2 == std::string::npos) continue;
            const int n = std::atoi(line.c_str() + tab2 + 1);
            if (n <= 0) continue;
            rime::DictEntry entry;
            entry.text = line.substr(0, tab);
            entry.custom_code = line.substr(tab + 1, tab2 - tab - 1) + " ";  // the user db's own key form
            if (userDictionary->UpdateEntry(entry, n)) ++taught;
        }
        if (auto* context = session->context()) context->RefreshNonConfirmedComposition();
        return taught;
    }

    // What was typed before typing counted a word by the characters before it (context_brought.h): rows of
    // before \t word \t times from the association's record, most typed first, counted once (the app keeps the
    // mark). Returns the rows counted (a row that would open places past kContextBrought is left out); -1 when
    // nothing can be counted now (no session, the schema keeps no places, the dictionary cannot be written).
    int learnContext(const std::string& rows) {
        if (!rime || !session_id_) return -1;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->schema()) return -1;
        const bool on = KeepsPlaces(session->schema());
        auto* userDictionaries = rime::UserDictionary::Require("user_dictionary");
        if (!on || !userDictionaries) return -1;
        const rime::Ticket ticket(session->schema(), "translator");
        rime::the<rime::UserDictionary> userDictionary(userDictionaries->Create(ticket));
        if (!userDictionary || !userDictionary->Load() || userDictionary->readonly()) return -1;
        userDictionary->set_context_learning(true);
        const cyime::LearnedContext* places = userDictionary->learned_context();
        if (!places) return -1;
        int counted = 0;
        size_t start = 0;
        while (start < rows.size()) {
            size_t end = rows.find('\n', start);
            if (end == std::string::npos) end = rows.size();
            const std::string line = rows.substr(start, end - start);
            start = end + 1;
            const auto tab = line.find('\t');
            const auto tab2 = tab == std::string::npos ? std::string::npos : line.find('\t', tab + 1);
            if (tab2 == std::string::npos) continue;
            const int times = std::atoi(line.c_str() + tab2 + 1);
            if (times <= 0) continue;
            const std::string before = line.substr(0, tab);
            if (!cyime::ContextBrings(*places, before)) continue;
            userDictionary->BringContext(before, line.substr(tab + 1, tab2 - tab - 1), times * cyime::kAccepted);
            ++counted;
        }
        // Not a commit: no text of a later "take back" may match it.
        userDictionary->EndContextCommit(std::string());
        rime::T9InvalidateUserDictionary();
        if (auto* context = session->context()) context->RefreshNonConfirmedComposition();
        return counted;
    }

    // Developer tool: the current schema's user dictionary as a text snapshot at `file`.
    // commitPending：先把翻译器还没写进去的上一次学习写进去（长按删除候选的撤销用，12-07）。不写的话快照里少了
    // 它，删除时 forgetLearning 又会把它写进去，撤销按快照放回时就把这次学习抹掉了。别的导出照旧不碰，
    // 免得提前写进去后，刚上屏马上按删除退回学习（Rime 自己的撤销）失效。
    bool exportUserDict(const std::string& file, bool commitPending = false) {
        if (!rime || !session_id_) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->schema()) return false;
        auto* dictionaries = rime::Dictionary::Require("dictionary");
        auto* userDictionaries = rime::UserDictionary::Require("user_dictionary");
        if (!dictionaries || !userDictionaries) return false;
        const rime::Ticket ticket(session->schema(), "translator");
        rime::the<rime::UserDictionary> userDictionary(userDictionaries->Create(ticket));
        if (!userDictionary || !userDictionary->Load()) return false;
        if (commitPending && !userDictionary->readonly()) userDictionary->CommitPendingTransaction();
        return userDictionary->Export(rime::path(file));
    }

    // Developer tool: puts the current schema's user dictionary back to the snapshot at `file` (made by exportUserDict).
    int restoreUserDict(const std::string& file) {
        if (!rime || !session_id_) return -1;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || !session->schema()) return -1;
        auto* userDictionaries = rime::UserDictionary::Require("user_dictionary");
        if (!userDictionaries) return -1;
        const rime::Ticket ticket(session->schema(), "translator");
        rime::the<rime::UserDictionary> userDictionary(userDictionaries->Create(ticket));
        if (!userDictionary || !userDictionary->Load()) return -1;
        return userDictionary->RestoreExact(rime::path(file));
    }

    // 长按删除：忘掉学习记录（forgetLearning），这个词在当前编码下固定过的也一起取消（11-24：固定的词删了还排在
    // 原位，看着像删不掉）。返回值同 forgetLearning；取消了固定时至少是 1（仍在候选里）或 3（不再出现）。
    int forgetCandidate(int index, bool global) {
        if (!rime || !session_id_ || index < 0) return 0;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        auto* context = session ? session->context() : nullptr;
        if (!context || context->composition().empty() || !context->composition().back().menu) return 0;
        const auto& seg = context->composition().back();
        const auto pageSize = std::max(1, session->schema()->page_size());
        const size_t nativeIndex = global ? static_cast<size_t>(index) : seg.selected_index / pageSize * pageSize + index;
        const auto shown = seg.menu->GetCandidateAt(nativeIndex);
        if (!shown || shown->text().empty()) return 0;
        const std::string text = shown->text();
        const std::string code = cyime::pins::ActiveCode(context);
        const bool pinned = !code.empty() && cyime::pins::IsPinned(code, text);
        const int result = forgetLearning(index, global);
        if (!pinned || result == 0) return result;
        if (!cyime::pins::UnpinCode(code, text)) return 0;
        context->RefreshNonConfirmedComposition();
        return stillOffered(context, text) ? 1 : 3;
    }

    int forgetLearning(int index, bool global) {
        if (!rime || !session_id_ || index < 0) return 0;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session) return 0;
        auto* context = session->context();
        if (!context || context->composition().empty()) return 0;
        auto& segment = context->composition().back();
        if (!segment.menu) return 0;
        const auto pageSize = std::max(1, session->schema()->page_size());
        const size_t nativeIndex = global ? static_cast<size_t>(index) :
            segment.selected_index / pageSize * pageSize + index;
        auto candidate = segment.menu->GetCandidateAt(nativeIndex);
        if (!candidate) return 0;
        auto genuine = rime::Candidate::GetGenuineCandidate(candidate);
        if (!genuine) return 0;
        const auto phrase = rime::As<rime::Phrase>(genuine);
        const auto sentence = rime::As<rime::Sentence>(genuine);
        // A positive count on a *part* is not evidence of a learned sentence.
        const bool learned = sentence ?
            sentence->size() == 1 && sentence->components().front().commit_count > 0 :
            phrase && phrase->entry().commit_count > 0;
        rime::DictEntry rebuilt;
        if (!phrase) {
            // Mirror T9Processor::QueryRimeConsumedDigits when a Lua filter
            // reconstructed a phrase. Never infer a syllable from the digits.
            const auto* t9 = rime::T9ProcessorRequire();
            if (!t9 || genuine->text() != candidate->text()) return 2;
            const auto reading = rime::NormalizePinyinComment(genuine->comment());
            if (reading.empty()) return 2;
            const auto code = t9->FindPhraseCode(genuine->text(), reading);
            if (code.empty()) return 2;
            rebuilt.text = genuine->text();
            rebuilt.code.assign(code.begin(), code.end());
        }
        // The same user dictionary the translator learns into (shared through the component pool).
        // Its records are erased, so picking the word again learns from the start. Records that are not
        // there are left alone: nothing is written for a word never learned (a deletion mark would make
        // the next pick count twice).
        auto* dictionaries = rime::Dictionary::Require("dictionary");
        auto* userDictionaries = rime::UserDictionary::Require("user_dictionary");
        const rime::Ticket ticket(session->schema(), "translator");
        rime::the<rime::Dictionary> dictionary(dictionaries ? dictionaries->Create(ticket) : nullptr);
        rime::the<rime::UserDictionary> userDictionary(userDictionaries ? userDictionaries->Create(ticket) : nullptr);
        const std::string text = candidate->text();
        // CyLM (九键长句) learns every commit too: without this the forgotten sentence came back first from CyLM's
        // learned layer even after the user dictionary forgot it, since its components then had no commits.
        const int cylmForgot = rime::T9CylmForget(text, 300);
        if (cylmForgot < 0) return 0;  // Busy: leave Rime and pins intact for a retry.
        cyime::DropWordChoice(context);
        bool forgotten = false;
        if (dictionary && userDictionary && dictionary->Load() && userDictionary->Load() &&
            !userDictionary->readonly()) {
            userDictionary->Attach(dictionary->primary_table(), dictionary->prism());
            // Fetch/Erase must see the previous commit, including a pending
            // write batch shared with the translator (as in unlearn above).
            userDictionary->CommitPendingTransaction();
            // Forgotten after every character it was typed after, too.
            userDictionary->set_context_learning(KeepsPlaces(session->schema()));
            forgotten = phrase ? cyime::learning::ForgetPhrase(*userDictionary, *dictionary, *phrase)
                               : userDictionary->Forget(rebuilt);
            // Committing a phrase also credits each of its words (records without commits of their own).
            // Those rank the words up and build the same sentence again in its place, so the forget looked
            // like it did nothing (11-02: 妁双侧 came back after forgetting it). Forget them as well.
            if (forgotten && phrase && !sentence && !phrase->code().empty()) {
                context->RefreshNonConfirmedComposition();
                const auto menu = context->composition().empty() ? nullptr : context->composition().back().menu;
                const auto again = menu ? menu->GetCandidateAt(nativeIndex) : nullptr;
                const auto split = again && again->text() == text ?
                    rime::As<rime::Sentence>(rime::Candidate::GetGenuineCandidate(again)) : nullptr;
                if (split && split->text() == phrase->text() && split->code() == phrase->code())
                    cyime::learning::ForgetCredits(*userDictionary, *dictionary, *split);
            }
        }
        if (forgotten) {
            context->RefreshNonConfirmedComposition();
        } else {
            if (!learned && cylmForgot) {
                context->RefreshNonConfirmedComposition();
                return stillOffered(context, text) ? 1 : 3;
            }
            if (!learned) return 2;
            // Not in that dictionary (another translator's word): Rime's own deletion by the owning translator.
            if (sentence && sentence->components().size() > 1) return 0;
            if (!context->DeleteCandidate(nativeIndex)) return 0;
            // DeleteCandidate 只通知词典：词典不认这个词时（别的翻译器的词）它不刷新，候选栏要再按一个键才变（11-26 appoint）。
            context->RefreshNonConfirmedComposition();
        }
        return stillOffered(context, text) ? 1 : 3;
    }

    // 候选来源的文件改了（cyime_en_memory.txt、cyime_en_demoted.txt）：同一个输入重新出候选。
    // set_input 同一串编码不会重翻（Segmentation::Reset 只丢变了的段，没变的段带着旧候选留着），要先清掉没确认的段。
    bool refreshComposition() {
        if (!rime || !session_id_) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        auto* context = session ? session->context() : nullptr;
        return context && context->RefreshNonConfirmedComposition();
    }

    // 长按「固定」：这个编码下排第一，固定多个按先后排（candidate_pins.cc，Windows 版同一份）。
    // 返回 -1 不能固定（没有在组词）、0 没固定、1 已固定。
    int candidatePinState(const std::string& text) {
        if (!rime || !session_id_ || text.empty()) return -1;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session) return -1;
        const auto code = cyime::pins::ActiveCode(session->context());
        if (code.empty()) return -1;
        return cyime::pins::IsPinned(code, text) ? 1 : 0;
    }

    // The schema counts a word by the characters before it (learned_context.h).
    static bool KeepsPlaces(rime::Schema* schema) {
        bool on = false;
        if (schema && schema->config()) schema->config()->GetBool("t9/learned_context", &on);
        return on;
    }

    static std::string SessionSchemaId(rime::Session* session) {
        return session && session->schema() ? session->schema()->schema_id() : std::string();
    }

    bool setCandidatePinned(const std::string& text, bool pinned) {
        if (!rime || !session_id_ || text.empty()) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        return session && cyime::pins::SetPinned(session->context(), text, pinned, SessionSchemaId(session.get()));
    }

    // 长按卡片：{固定状态（-1 不能固定、0 没固定、1 已固定）, 固定在第几位（0 排第一）, 现在排第几（0 没找到）}。
    std::vector<int> candidatePinInfo(const std::string& text) {
        const int state = candidatePinState(text);
        if (state < 0) return {state, 0, 0};
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session) return {-1, 0, 0};
        const auto code = cyime::pins::ActiveCode(session->context());
        return {state, std::max(0, cyime::pins::PinnedPlace(code, text)), cyime::pins::MenuPlace(session->context(), text)};
    }

    // 长按「固定在第 N 位」：这个编码下锁在第 [place] 位，没固定的词照常学习、排在空出来的位置。
    bool setCandidatePinnedAt(const std::string& text, int place) {
        if (!rime || !session_id_ || text.empty()) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        return session && cyime::pins::SetPinnedAt(session->context(), text, place, SessionSchemaId(session.get()));
    }

    // Whether `text` is still a candidate of the refreshed menu: a dictionary word stays, a self-made word is gone.
    static bool stillOffered(rime::Context* context, const std::string& text) {
        if (context->composition().empty() || !context->composition().back().menu) return false;
        const auto& menu = context->composition().back().menu;
        for (size_t i = 0; i < 300; ++i) {
            const auto candidate = menu->GetCandidateAt(i);
            if (!candidate) return false;
            if (candidate->text() == text) return true;
        }
        return false;
    }

    // librime's workspace update reads the schema list through the shared config cache, and a live
    // session's switcher keeps the old "default" config there: an incremental pass started under a live
    // session compiles the list from before the change, so a schema just turned on is not built.
    // Close the session first; reloadSessionAfterMaintenance reopens it on the same schema.
    void releaseSessionForMaintenance() {
        if (!rime || !session_id_) return;
        schema_before_maintenance_ = getCurrentSchema();
        releaseSessionBoundState();
        rime->destroy_session(session_id_);
        session_id_ = 0;
    }

    bool reloadSessionAfterMaintenance() {
        if (!rime || !initialized_ || rime->is_maintenance_mode()) return false;
        const auto schema = session_id_ ? getCurrentSchema() : schema_before_maintenance_;
        schema_before_maintenance_.clear();
        releaseSessionBoundState();
        if (session_id_) rime->destroy_session(session_id_);
        session_id_ = 0;
        if (!createSession()) return false;
        if (!schema.empty() && schema != getCurrentSchema()) {
            clearSchemaBoundSnapshots();
            rime->select_schema(session_id_, schema.c_str());
        }
        reapplyPageSizeIfNeeded();
        return true;
    }

    bool refineOmission() {
        if (!rime || !session_id_) return false;
        auto session = rime::Service::instance().GetSession(session_id_);
        if (!session) return false;
        // The word first: making the menu again for it would drop the readings the look-up of slips adds, while the
        // look-up keeps the word chosen here in front.
        const bool chosen = cyime::RefineWordChoice(session->context());
        // CandidatePolicy 已按自身是否启用了纠错或停顿整句重排自主注册；不再用 cyime_omission_schema 哨兵挡门（F3）。
        const bool refined = cyime::RefineOmission(session->context());
        return cyime::RefinePronoun(session->context()) || refined || chosen;
    }

    bool refineWords() {
        if (!rime || !session_id_) return false;
        auto session = rime::Service::instance().GetSession(session_id_);
        if (!session) return false;
        const bool chosen = cyime::RefineWordChoice(session->context());
        return cyime::RefinePronoun(session->context()) || chosen;
    }

    bool refineT9Sentences() {
        if (!rime || !session_id_ || rime::T9SentenceRefinementState() != 2) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session || session->context()->input().empty() || session->schema()->schema_id() != "t9_pinyin") return false;
        struct RefinementScope {
            RefinementScope() { rime::T9SetRefiningSentences(true); }
            ~RefinementScope() { rime::T9SetRefiningSentences(false); }
        } scope;
        session->context()->RefreshNonConfirmedComposition();
        return true;
    }

    bool restoreSuppressedCandidate(const std::string& text) {
        if (!rime || !session_id_) return false;
        auto session = rime::Service::instance().GetSession(static_cast<rime::SessionId>(session_id_));
        if (!session) return false;
        if (!rime::GetT9SuppressionStore()->Set("t9_pinyin", text, false)) return false;
        if (session->schema()->schema_id() == "t9_pinyin")
            session->context()->RefreshNonConfirmedComposition();
        return true;
    }

    bool pageDown() {
        if (!rime || !session_id_) return false;
        return rime->process_key(session_id_, 0xFF56, 0);
    }
    
    bool pageUp() {
        if (!rime || !session_id_) return false;
        return rime->process_key(session_id_, 0xFF55, 0);
    }
    
    bool hasNextPage() {
        if (!rime || !session_id_) return false;
        RIME_STRUCT(RimeContext, context);
        if (rime->get_context(session_id_, &context)) {
            bool result = !context.menu.is_last_page;
            rime->free_context(&context);
            return result;
        }
        return false;
    }
    
    bool hasPrevPage() {
        if (!rime || !session_id_) return false;
        RIME_STRUCT(RimeContext, context);
        if (rime->get_context(session_id_, &context)) {
            bool result = context.menu.page_no > 0;
            rime->free_context(&context);
            return result;
        }
        return false;
    }

    std::string commit() {
        std::string result;
        if (!rime || !session_id_) return result;
        
        RIME_STRUCT(RimeCommit, commit);
        if (rime->get_commit(session_id_, &commit)) {
            result = commit.text ? commit.text : "";
            LOGD("commit: '%s'", result.c_str());
            rime->free_commit(&commit);
        }
        return result;
    }

    void clearComposition() {
        if (!rime || !session_id_) return;
        rime::T9CancelSentenceScores();
        rime->clear_composition(session_id_);
    }

    bool toggleAsciiMode() {
        if (!rime || !session_id_) {
            LOGE("toggleAsciiMode: rime or session not available");
            return false;
        }
        
        // 获取当前 ascii_mode 状态
        RIME_STRUCT(RimeStatus, status);
        if (!rime->get_status(session_id_, &status)) {
            LOGE("toggleAsciiMode: failed to get status");
            return false;
        }
        
        bool current_ascii_mode = status.is_ascii_mode;
        rime->free_status(&status);
        
        LOGI("toggleAsciiMode: current ascii_mode=%s", current_ascii_mode ? "true" : "false");
        
        // 切换状态
        bool new_ascii_mode = !current_ascii_mode;
        
        // 使用 set_option 来设置 ascii_mode
        rime->set_option(session_id_, "ascii_mode", new_ascii_mode);
        
        // 验证是否设置成功
        RIME_STRUCT(RimeStatus, new_status);
        if (rime->get_status(session_id_, &new_status)) {
            bool result = new_status.is_ascii_mode == new_ascii_mode;
            LOGI("toggleAsciiMode: new ascii_mode=%s, result=%s",
                 new_status.is_ascii_mode ? "true" : "false",
                 result ? "success" : "failed");
            rime->free_status(&new_status);
            return result;
        }
        
        return true;
    }

    bool isAsciiMode() {
        if (!rime || !session_id_) return false;
        
        RIME_STRUCT(RimeStatus, status);
        if (rime->get_status(session_id_, &status)) {
            bool result = status.is_ascii_mode;
            rime->free_status(&status);
            return result;
        }
        return false;
    }

    bool switchSchema(const char* schema_id) {
        if (!rime || !session_id_) {
            LOGE("switchSchema: rime or session not available");
            return false;
        }
        
        LOGI("switchSchema: switching to '%s'", schema_id);
        clearSchemaBoundSnapshots();

        // 直接切换方案，不验证方案是否存在（get_schema_list 不读 default.custom.yaml 的 patch）
        bool result = rime->select_schema(session_id_, schema_id);
        LOGI("select_schema result: %s", result ? "true" : "false");
        
        if (result) {
            // Non-current schema configs are weakly cached. Apply to the new live schema
            // after select_schema, otherwise its bundled menu/page_size (often 5) wins.
            reapplyPageSizeIfNeeded();
            ensureCandidateComments();
            // 验证切换是否成功
            char current_schema[256];
            if (rime->get_current_schema(session_id_, current_schema, sizeof(current_schema))) {
                LOGI("Current schema after switch: %s", current_schema);
                return strcmp(current_schema, schema_id) == 0;
            }
        }
        
        return result;
    }

    void getAvailableSchemas(std::vector<std::pair<std::string, std::string>>& schemas) {
        std::shared_lock<std::shared_mutex> using_settings(settings_users_);
        if (!rime || !initialized_) return;
        
        RimeSchemaList schema_list = {0};
        if (rime->get_schema_list(&schema_list)) {
            LOGI("Available schemas: %zu", schema_list.size);
            for (size_t i = 0; i < schema_list.size; i++) {
                std::string id = schema_list.list[i].schema_id ? schema_list.list[i].schema_id : "";
                std::string name = schema_list.list[i].name ? schema_list.list[i].name : "";
                schemas.push_back(std::make_pair(id, name));
                LOGI("  Schema %zu: %s (%s)", i, id.c_str(), name.c_str());
            }
            rime->free_schema_list(&schema_list);
        } else {
            LOGD("No schemas available yet (deployment may still be running)");
        }
    }
    
    // 查找词汇的编码
    // 使用 reverse_lookup_dictionary API 反查字符编码
    bool lookupText(const char* text, std::string& outCode, bool primary_only) {
        if (!rime || !initialized_ || !text) return false;
        LOGD("lookupText: word='%s'", text);
        
        auto* component = rime::ReverseLookupDictionary::Require("reverse_lookup_dictionary");
        if (!component) { LOGD("lookupText: component not available"); return false; }
        auto* rldc = dynamic_cast<rime::ReverseLookupDictionaryComponent*>(component);
        if (!rldc) { LOGD("lookupText: not ReverseLookupDictionaryComponent"); return false; }
        
        // 先查当前 schema 使用的字典
        if (session_id_) {
            char schema_id[256] = {0};
            if (rime->get_current_schema(session_id_, schema_id, sizeof(schema_id))) {
                RimeConfig config = {0};
                if (rime->schema_open(schema_id, &config)) {
                    const char* dict = rime->config_get_cstring(&config, "translator/dictionary");
                    if (dict) {
                        LOGD("lookupText: schema '%s' uses dict '%s'", schema_id, dict);
                        auto d = rldc->Create(dict);
                        if (d && d->Load()) {
                            std::string r;
                            if (d->ReverseLookup(text, &r)) { outCode = r; delete d; rime->config_close(&config); return true; }
                        }
                        delete d;
                    }
                    if (primary_only) { rime->config_close(&config); return false; }
                    // 也查 reverse_lookup 字典
                    const char* rev = rime->config_get_cstring(&config, "reverse_lookup/dictionary");
                    if (rev) {
                        LOGD("lookupText: schema '%s' reverse_lookup dict '%s'", schema_id, rev);
                        auto d = rldc->Create(rev);
                        if (d && d->Load()) {
                            std::string r;
                            if (d->ReverseLookup(text, &r)) { outCode = r; delete d; rime->config_close(&config); return true; }
                        }
                        delete d;
                    }
                    rime->config_close(&config);
                }
            }
        }
        
        if (primary_only) return false;
        // fallback: 依次尝试已知编码字典
        const char* fallbacks[] = {"wubi86", "pinyin_simp", nullptr};
        for (int i = 0; fallbacks[i]; i++) {
            auto d = rldc->Create(fallbacks[i]);
            if (!d) continue;
            if (d->Load()) {
                std::string r;
                if (d->ReverseLookup(text, &r)) { outCode = r; delete d; return true; }
            }
            delete d;
        }
        
        return false;
    }
    
    bool deploy() {
        if (!rime || !initialized_) {
            LOGE("deploy: rime not available");
            return false;
        }
        
        LOGI("Starting deployment...");
        
        // 先销毁旧session
        if (session_id_) {
            LOGI("Destroying old session before deployment");
            releaseSessionBoundState();
            rime->destroy_session(session_id_);
            session_id_ = 0;
        }
        
        // 删除 installation.yaml 以强制触发完整编译
        // librime 的 RimeStartMaintenance 中 installation_update 任务在
        // 检测到 installation.yaml 已存在且版本匹配时会返回 false，
        // 导致不调度任何编译任务直接返回
        std::string install_yaml(user_data_dir_ + "/installation.yaml");
        if (access(install_yaml.c_str(), F_OK) == 0) {
            LOGI("Removing existing installation.yaml to force full deployment");
            remove(install_yaml.c_str());
        }
        
        rime->start_maintenance(true);
        
        // 等待部署完成（不设超时，大词库编译可能很久）
        int wait_count = 0;
        while (rime->is_maintenance_mode()) {
            usleep(100000);  // 100ms
            wait_count++;
            if (wait_count % 10 == 0) {
                LOGI("Waiting for deployment... (%d seconds)", wait_count / 10);
            }
        }
        
        if (rime->is_maintenance_mode()) {
            LOGE("Deployment timeout!");
            return false;
        }
        
        // 重新创建session
        LOGI("Creating new session after deployment");
        session_id_ = rime->create_session();
        if (!session_id_) {
            LOGE("Failed to create session after deployment");
            return false;
        }
        LOGI("New session created: %lu", (unsigned long)session_id_);
        reapplyPageSizeIfNeeded();

        LOGI("Deployment completed successfully");
        return true;
    }
    
    // 只启停了方案、或只改了留着的方案自己的文件（其他部署输入都没变，Kotlin 侧 RimeConfigHelper.schemaListChange 判定）：不进维护状态、
    // 不把列表里每个方案的词典都读一遍算校验和（11-23 平板实测那样要 19–21 秒），只重编方案列表和新开的方案。
    // 编译会原地改写 build 里的文件（mapped_file.cc Resize），所以照旧先关会话、编完再开。任何一步失败返回 false，
    // 由调用方退回原来的维护部署。
    bool deploySchemaListChange(const std::vector<std::string>& added) {
        if (!rime || !initialized_ || rime->is_maintenance_mode()) return false;
        rime::LoadModules(rime::kDeployerModules);
        std::vector<std::string> sources;
        for (const auto& id : added) {
            const std::string user = user_data_dir_ + "/" + id + ".schema.yaml";
            const std::string shared = shared_data_dir_ + "/" + id + ".schema.yaml";
            if (access(user.c_str(), F_OK) == 0) sources.push_back(user);
            else if (access(shared.c_str(), F_OK) == 0) sources.push_back(shared);
            else {
                LOGE("deploySchemaListChange: no source for %s", id.c_str());
                return false;
            }
        }
        releaseSessionForMaintenance();
        // 方案列表按秒级修改时间判断要不要重编（11-15 首道双拼一直不在列表里）：删掉编出的列表，保证重编。
        const std::string staging = rime::Service::instance().deployer().staging_dir.string();
        const std::string compiled_list = staging + "/default.yaml";
        remove(compiled_list.c_str());
        bool ok = rime->deploy_config_file("default.yaml", "config_version");
        if (!ok) LOGE("deploySchemaListChange: default.yaml failed");
        for (size_t i = 0; i < sources.size() && ok; ++i) {
            // 改了补丁的方案也走这里（12-04）：librime 按秒级修改时间判断要不要重编方案，同一秒里改两次会漏，删掉编出的方案保证重编。
            const std::string compiled = staging + "/" + added[i] + ".schema.yaml";
            remove(compiled.c_str());
            ok = rime->deploy_schema(sources[i].c_str());
            if (!ok) LOGE("deploySchemaListChange: %s failed", sources[i].c_str());
        }
        const bool reloaded = reloadSessionAfterMaintenance();
        return ok && reloaded;
    }

    bool deploySchema(const char* schemaId) {
        if (!rime || !initialized_) {
            LOGE("deploySchema: rime not available");
            return false;
        }
        
        // 确保部署模块已加载（schema_update 等任务注册在 levers 模块中）
        rime::LoadModules(rime::kDeployerModules);
        
        // 构造 .schema.yaml 文件名
        std::string schemaFile(schemaId);
        if (schemaFile.find(".schema.yaml") == std::string::npos) {
            schemaFile += ".schema.yaml";
        }
        
        // 在 user_data_dir 和 shared_data_dir 中查找 schema 文件
        std::string schemaPath;
        std::string userPath = user_data_dir_ + "/" + schemaFile;
        std::string sharedPath = shared_data_dir_ + "/" + schemaFile;
        if (access(userPath.c_str(), F_OK) == 0) {
            schemaPath = userPath;
        } else if (access(sharedPath.c_str(), F_OK) == 0) {
            schemaPath = sharedPath;
        } else {
            LOGE("deploySchema: schema file not found at %s or %s",
                 userPath.c_str(), sharedPath.c_str());
            return false;
        }
        
        LOGI("Deploying single schema: %s", schemaPath.c_str());
        
        // 先销毁旧session
        if (session_id_) {
            releaseSessionBoundState();
            rime->destroy_session(session_id_);
            session_id_ = 0;
        }
        
        Bool result = rime->deploy_schema(schemaPath.c_str());
        if (!result) {
            LOGE("deploy_schema failed for: %s", schemaPath.c_str());
            // 回退：启动完整维护等待完成
            rime->start_maintenance(true);
            while (rime->is_maintenance_mode()) {
                usleep(100000);
            }
        }
        
        // 重新创建session
        session_id_ = rime->create_session();
        reapplyPageSizeIfNeeded();
        LOGI("Deploy schema completed: %s", schemaId);
        return true;
    }

    void updateLastBuildTime() {
        if (!rime || !initialized_) return;
        RimeConfig config;
        if (rime->config_open("user", &config)) {
            int now = (int)(time(nullptr));
            rime->config_set_int(&config, "var/last_build_time", now);
            LOGI("Updated last_build_time to %d", now);
            rime->config_close(&config);
        }
    }

    // 把记住的每页候选数覆盖值注入引擎（值来自 app 设置页，非 cpp 写死）：
    // 1) 修改方案配置缓存：schema_open 打开的 ConfigData 由组件按 id 弱引用共享，
    //    此处写入后，之后构造的所有 Schema 都会读到覆盖值；
    // 2) 当前会话正在使用该方案时，幂等重构造 Schema 立即生效——Schema 仅在
    //    构造时读取 menu/page_size（FetchUsefulConfigItems），只改配置对已构造的
    //    Schema 无效。旧实现只有第 1 步，部署/会话重建后无人再调 setPageSize 时
    //    候选数漂移回方案自带值（内置/第三方方案多为 PC 默认 5，不适配手机）。
    void applyPageSizeOverride(const char* schema_id) {
        if (!rime || !initialized_ || page_size_override_ <= 0 || !schema_id) return;
        // The caller may pass a pointer owned by the schema that ApplySchema replaces.
        const std::string target_schema_id(schema_id);
        schema_id = target_schema_id.c_str();
        RimeConfig config;
        if (rime->schema_open(schema_id, &config)) {
            rime->config_set_int(&config, "menu/page_size", page_size_override_);
            rime->config_close(&config);
        } else {
            LOGE("applyPageSizeOverride: schema_open failed for '%s'", schema_id);
        }
        if (!session_id_) return;
        auto session = rime::Service::instance().GetSession(
            static_cast<rime::SessionId>(session_id_));
        if (!session) return;
        auto schema = session->schema();
        // 仅当会话正用该方案时幂等刷新（重构造 Schema 读到覆盖值）；
        // 目标方案与当前不同时只写缓存，随后的 switchSchema 自然生效
        if (!schema || schema->schema_id() != schema_id) return;
        // Restarting an editor must not rebuild the same schema, clear its composition,
        // or reload all dictionaries when the effective page size already matches.
        if (schema->page_size() == page_size_override_) return;
        session->ApplySchema(new rime::Schema(target_schema_id));
        LOGI("applyPageSizeOverride: re-applied schema '%s' (menu/page_size=%d)",
             schema_id, page_size_override_);
    }

    // 会话重建（创建/部署）后重新对齐覆盖值；无覆盖值时为空操作
    void reapplyPageSizeIfNeeded() {
        if (page_size_override_ <= 0 || !session_id_ || !rime) return;
        auto session = rime::Service::instance().GetSession(
            static_cast<rime::SessionId>(session_id_));
        if (!session) return;
        auto schema = session->schema();
        if (!schema) return;
        applyPageSizeOverride(schema->schema_id().c_str());
    }

    void setPageSize(const char* schema_id, int page_size) {
        if (!rime || !initialized_) {
            LOGE("setPageSize: rime not available");
            return;
        }
        if (page_size <= 0) return;
        page_size_override_ = page_size;
        applyPageSizeOverride(schema_id);
    }

    void setOption(const char* option, Bool value) {
        if (!rime || !session_id_) {
            LOGE("setOption: rime or session not available");
            return;
        }
        rime->set_option(session_id_, option, value);
        LOGI("setOption: %s = %s", option, value ? "true" : "false");
    }

    void setNeighborMap(const char* value) {
        if (!rime || !session_id_) return;
        char existing[512] = {};
        rime->get_property(session_id_, "cyime_neighbors", existing, sizeof(existing));
        if (std::string(existing) != value) rime->set_property(session_id_, "cyime_neighbors", value);
    }

    // 每个字母的落点（librime NearSearchCorrector::RefreshTouch 的格式）：按到的字母，后跟手指可能想按的字母和代价（十分之一奈特）。
    // 空串 = 没有落点，纠错照旧按邻键表、固定代价。下一个按键前设好。
    void setTouchCosts(const char* value) {
        if (!rime || !session_id_) return;
        rime->set_property(session_id_, "cyime_touch", value);
    }

    // 组词前已上屏的文字（"\x1e" + 文字），九键词组模型用作第一个词的上文；空串表示未知。
    void setT9LeftContext(const std::string& value) {
        if (!rime || !session_id_) return;
        rime->set_property(session_id_, "cyime_left_context", value.c_str());
    }

    void setTextRemoved(const std::string& value) {
        if (value.empty() || !rime || !session_id_) return rime::T9SetTextRemoved(std::string(), std::string());
        const auto session = rime::Service::instance().GetSession(session_id_);
        rime::T9SetTextRemoved(value, session && session->context() ? session->context()->get_property("cyime_left_context") : std::string());
    }

    Bool getOption(const char* option) {
        if (!rime || !session_id_) {
            LOGE("getOption: rime or session not available");
            return false;
        }
        Bool result = rime->get_option(session_id_, option);
        LOGD("getOption: %s = %s", option, result ? "true" : "false");
        return result;
    }

    void destroy() {
        // 先说已经关了，再等正在读写设置的线程出来，然后才拆组件：以前先拆后说，界面线程读设置撞上恢复备份会用到拆掉的组件。
        initialized_ = false;
        { std::unique_lock<std::shared_mutex> wait_for_them(settings_users_); }
        releaseSessionBoundState();
        if (rime) {
            if (session_id_) {
                rime->destroy_session(session_id_);
                session_id_ = 0;
            }
            rime->finalize();
        }
    }

    // 读取方案配置中的字符串项（schema + custom.yaml patch 合并后的最终值）
    std::string getSchemaString(const char* schema_id, const char* key) {
        std::shared_lock<std::shared_mutex> using_settings(settings_users_);
        if (!rime || !initialized_) {
            LOGE("getSchemaString: rime not initialized");
            return "";
        }
        RimeConfig config;
        if (!rime->schema_open(schema_id, &config)) {
            return "";
        }
        std::string value;
        const char* str = rime->config_get_cstring(&config, key);
        if (str) {
            value = str;
        }
        rime->config_close(&config);
        return value;
    }

    // 读取方案配置中的列表项（schema + custom.yaml patch 合并后的最终值）
    std::vector<std::string> getSchemaList(const char* schema_id, const char* key) {
        std::shared_lock<std::shared_mutex> using_settings(settings_users_);
        std::vector<std::string> items;
        if (!rime || !initialized_) {
            LOGE("getSchemaList: rime not initialized");
            return items;
        }
        RimeConfig config;
        if (!rime->schema_open(schema_id, &config)) {
            return items;
        }
        RimeConfigIterator iter;
        if (rime->config_begin_list(&iter, &config, key)) {
            while (rime->config_next(&iter)) {
                const char* value = rime->config_get_cstring(&config, iter.path);
                if (value) {
                    items.emplace_back(value);
                }
            }
            rime->config_end(&iter);
        }
        rime->config_close(&config);
        return items;
    }

    // 读取 user.yaml 用户状态字符串（user_config 组件 auto_save=true）
    std::string getUserConfigString(const char* key) {
        std::shared_lock<std::shared_mutex> using_settings(settings_users_);
        if (!rime || !initialized_) {
            LOGE("getUserConfigString: rime not initialized");
            return "";
        }
        RimeConfig config;
        if (!rime->user_config_open("user", &config)) {
            return "";
        }
        // 不用 config_get_cstring：它给的指针指着配置里的字，别的线程（换方案）这时改了设置，那段内存就放掉了。
        std::string value;
        static_cast<rime::Config*>(config.ptr)->GetString(key, &value);
        rime->config_close(&config);
        return value;
    }

    // 读取 user.yaml 用户状态布尔值
    bool getUserConfigBool(const char* key) {
        std::shared_lock<std::shared_mutex> using_settings(settings_users_);
        if (!rime || !initialized_) return false;
        RimeConfig config;
        if (!rime->user_config_open("user", &config)) return false;
        Bool value = False;
        rime->config_get_bool(&config, key, &value);
        rime->config_close(&config);
        return value == True;
    }

    // 写 user.yaml 用户状态字符串。当场写盘：auto_save 要等最后一个用着它的人放手才写，而会话一直用着它，
    // 系统把进程收掉（安卓上天天有）时，上次换方案以后改的开关就都没了。
    bool setUserConfigString(const char* key, const char* value) {
        std::shared_lock<std::shared_mutex> using_settings(settings_users_);
        if (!rime || !initialized_) {
            LOGE("setUserConfigString: rime not initialized");
            return false;
        }
        RimeConfig config;
        if (!rime->user_config_open("user", &config)) return false;
        auto* user = static_cast<rime::Config*>(config.ptr);
        std::string before;
        // 和现在一样就不写：换一次语言会原样写好几遍，有的在主线程上。
        bool result = user->GetString(key, &before) && before == value;
        if (!result && (result = rime->config_set_string(&config, key, value))) user->Save();
        rime->config_close(&config);
        return result;
    }

    // 写 user.yaml 用户状态布尔值
    bool setUserConfigBool(const char* key, bool value) {
        std::shared_lock<std::shared_mutex> using_settings(settings_users_);
        if (!rime || !initialized_) return false;
        RimeConfig config;
        if (!rime->user_config_open("user", &config)) return false;
        auto* user = static_cast<rime::Config*>(config.ptr);
        bool before = false;
        bool result = user->GetBool(key, &before) && before == value;
        if (!result && (result = rime->config_set_bool(&config, key, value ? True : False))) user->Save();
        rime->config_close(&config);
        return result;
    }

    // 数据目录访问器（供 T9 schema 补丁注入等 JNI 逻辑读取 schema/custom.yaml）
    const std::string& get_user_data_dir() const { return user_data_dir_; }
    const std::string& get_shared_data_dir() const { return shared_data_dir_; }

private:
    struct ClearUndo {
        RimeSessionId session;
        std::string schema;
        std::string input;
        size_t caret;
        rime::Composition composition;
        rime::T9Processor* t9;
    };
    std::optional<ClearUndo> clear_undo_;
    struct KeySpecUndo {
        RimeSessionId session;
        std::string schema;
        std::string input;
        rime::Composition composition;
        std::string exact;
        rime::T9Processor* t9;
    };
    std::optional<KeySpecUndo> spec_undo_;
    RimeApi* rime;
    std::atomic<RimeSessionId> session_id_{0};  // hasSession() 不拿锁就读
    RimeSessionId aux_session_ = 0;          // 辅助码：清空输入时清条件的回调接在哪个会话上
    rime::connection aux_connection_;
    std::string aux_auto_table_;             // 双拼辅助码自动识别的形码表（开关关着时为空）
    bool aux_auto_dirty_ = false;
    rime::an<rime::ConfigList> speculation_bindings_;
    std::set<int> speculation_bound_keys_;
    std::string schema_before_maintenance_;
    bool incognito_ = false;
    std::string user_data_dir_;
    std::string shared_data_dir_;
    std::atomic<bool> initialized_{false};
    // 方案和 user.yaml 的设置不拿引擎锁就能读写（RimeEngine.kt）：读写时共享着它，关引擎（destroy）等它们都出来。
    std::shared_mutex settings_users_;
    // app 设置的每页候选数覆盖值（<=0 表示未设置）；会话重建后由
    // reapplyPageSizeIfNeeded 重新对齐，保证不被方案自带值（PC 默认 5）漂移
    int page_size_override_ = 0;
};

extern "C" {

static jclass gRimeProcessResultClass = nullptr;
static jmethodID gRimeProcessResultCtor = nullptr;
static jclass gRimeCompositionClass = nullptr;
static jmethodID gRimeCompositionCtor = nullptr;
static jclass gRimeCandidateClass = nullptr;
static jmethodID gRimeCandidateCtor = nullptr;

static void ensureJniCache(JNIEnv* env) {
    if (!gRimeCandidateClass) {
        jclass cls = env->FindClass("com/kingzcheung/xime/rime/RimeCandidate");
        gRimeCandidateClass = (jclass)env->NewGlobalRef(cls);
        gRimeCandidateCtor = env->GetMethodID(gRimeCandidateClass, "<init>",
            "(Ljava/lang/String;Ljava/lang/String;ZLjava/lang/String;Z)V");
        env->DeleteLocalRef(cls);
    }
    if (!gRimeProcessResultClass) {
        jclass cls = env->FindClass("com/kingzcheung/xime/rime/RimeProcessResult");
        gRimeProcessResultClass = (jclass)env->NewGlobalRef(cls);
        gRimeProcessResultCtor = env->GetMethodID(gRimeProcessResultClass, "<init>",
            "(ZLjava/lang/String;Ljava/lang/String;Ljava/lang/String;[Lcom/kingzcheung/xime/rime/RimeCandidate;ZZZLjava/lang/String;Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
    }
    if (!gRimeCompositionClass) {
        jclass cls = env->FindClass("com/kingzcheung/xime/rime/RimeComposition");
        gRimeCompositionClass = (jclass)env->NewGlobalRef(cls);
        gRimeCompositionCtor = env->GetMethodID(gRimeCompositionClass, "<init>",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Lcom/kingzcheung/xime/rime/RimeCandidate;ZZZ)V");
        env->DeleteLocalRef(cls);
    }
}

// 运行时切换 verbose 日志（仅 Debug 构建生效，Release 下为空操作）
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetVerboseLogging(
    JNIEnv* env,
    jobject thiz,
    jboolean enabled
) {
#if RIME_JNI_VERBOSE_LOGGING == 1
    g_rime_jni_verbose_logging = enabled;
#else
    (void)env;
    (void)thiz;
    (void)enabled;
#endif
}

// 预读词库和词组模型：引擎按页读这些映射文件，冷页要等存储读入（平板九键慢键多在等这个）。
// 只把还不在内存里的页交给内核异步读入；已在内存的页不再读，所以热的时候几乎不花时间。
// 返回交给内核去读的 KB 数，打不开返回 -1。
JNIEXPORT jlong JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativePrefetchFile(
    JNIEnv* env,
    jobject thiz,
    jstring path
) {
    (void)thiz;
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (!p) return -1;
    const int fd = open(p, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, p);
    if (fd < 0) return -1;
    struct stat st;
    if (fstat(fd, &st) != 0) { close(fd); return -1; }
    if (st.st_size <= 0) { close(fd); return 0; }
    const size_t size = static_cast<size_t>(st.st_size);
    const size_t page = static_cast<size_t>(sysconf(_SC_PAGESIZE));
    const size_t pages = (size + page - 1) / page;
    void* map = mmap(nullptr, size, PROT_READ, MAP_SHARED, fd, 0);
    std::vector<unsigned char> resident(pages, 0);
    const bool known = map != MAP_FAILED && mincore(map, size, resident.data()) == 0;
    if (map != MAP_FAILED) munmap(map, size);
    // WILLNEED may silently truncate a range. On SM-S9180 a 2 MiB stride left
    // every other MiB cold even 250 ms later. Keep each hint within 128 KiB.
    static constexpr size_t kChunk = 128 << 10;
    auto willneed = [fd](size_t offset, size_t length) {
        for (size_t at = offset; at < offset + length; at += kChunk)
            posix_fadvise(fd, static_cast<off_t>(at), static_cast<off_t>(std::min(kChunk, offset + length - at)),
                          POSIX_FADV_WILLNEED);
    };
    if (!known) {
        // Residency unknown: ask for the whole file, the kernel skips what is cached.
        willneed(0, size);
        close(fd);
        return static_cast<jlong>(size / 1024);
    }
    // Runs of missing pages, joined across short resident gaps to keep the calls few.
    constexpr size_t kJoinGap = 32;
    size_t requested = 0;
    size_t i = 0;
    while (i < pages) {
        if (resident[i] & 1) { ++i; continue; }
        size_t end = i + 1, gap = 0;
        for (size_t j = end; j < pages && gap <= kJoinGap; ++j) {
            if (resident[j] & 1) { ++gap; continue; }
            end = j + 1;
            gap = 0;
        }
        willneed(i * page, (end - i) * page);
        requested += end - i;
        i = end;
    }
    close(fd);
    return static_cast<jlong>(requested * page / 1024);
}

// 当前方案不用九键词组模型时（九键换回 26 键后收起键盘），把模型已读进本进程的页放掉。
// 文件页仍在系统缓存，下次九键打字时取回；映射本身不动，别的线程正在读也安全。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeReleaseT9ModelPages(
    JNIEnv* env,
    jobject thiz
) {
    (void)env;
    (void)thiz;
    T9NgramModel::ReleaseResidentPages();
}

// 设置里装上、换档或删掉词组模型以后：忘掉已打开的模型和解析过的路径，重开会话时按现在的文件加载（2026-11-27）。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeForgetT9Models(
    JNIEnv* env,
    jobject thiz
) {
    (void)env;
    (void)thiz;
    T9NgramModel::ForgetOpened();
}

// 抽查文件有多少页在内存里：每 stride 页查一页，返回 0~1，打不开返回 -1。
JNIEXPORT jfloat JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeResidentFraction(
    JNIEnv* env,
    jobject thiz,
    jstring path,
    jint stride
) {
    (void)thiz;
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (!p) return -1;
    const int fd = open(p, O_RDONLY | O_CLOEXEC);
    env->ReleaseStringUTFChars(path, p);
    if (fd < 0) return -1;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) { close(fd); return -1; }
    const size_t size = static_cast<size_t>(st.st_size);
    const size_t page = static_cast<size_t>(sysconf(_SC_PAGESIZE));
    void* map = mmap(nullptr, size, PROT_READ, MAP_SHARED, fd, 0);
    close(fd);
    if (map == MAP_FAILED) return -1;
    // mincore returns one byte per page without faulting the file into RAM.
    // A full model check needs one syscall, not tens of thousands of them.
    const size_t pages = (size + page - 1) / page;
    std::vector<unsigned char> state(pages);
    const bool ok = mincore(map, size, state.data()) == 0;
    munmap(map, size);
    if (!ok) return -1;
    const size_t step = static_cast<size_t>(std::max(1, static_cast<int>(stride)));
    size_t sampled = 0, resident = 0;
    for (size_t i = 0; i < pages; i += step) {
        ++sampled;
        resident += state[i] & 1;
    }
    return static_cast<jfloat>(resident) / static_cast<jfloat>(sampled);
}

// 初始化 Rime 引擎
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeInitialize(
    JNIEnv* env,
    jobject thiz,
    jstring user_data_dir,
    jstring shared_data_dir
) {
    const char* user_dir = env->GetStringUTFChars(user_data_dir, nullptr);
    const char* shared_dir = env->GetStringUTFChars(shared_data_dir, nullptr);
    
    LOGI("Initializing Rime engine with user_dir=%s, shared_dir=%s", user_dir, shared_dir);
    Rime::Instance().startup(user_dir, shared_dir);

    env->ReleaseStringUTFChars(user_data_dir, user_dir);
    env->ReleaseStringUTFChars(shared_data_dir, shared_dir);
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetDistributionVersion(JNIEnv* env, jobject, jstring version) {
    if (!version) return;
    const char* value = env->GetStringUTFChars(version, nullptr);
    if (!value) return;
    Rime::Instance().setDistributionVersion(value);
    env->ReleaseStringUTFChars(version, value);
}

// 创建会话（startup 只初始化引擎，session 延迟创建）
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeCreateSession(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().createSession() ? JNI_TRUE : JNI_FALSE;
}

// 检查会话是否存在
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeHasSession(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().hasSession() ? JNI_TRUE : JNI_FALSE;
}

// 检查是否正在维护
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeIsMaintaining(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().isMaintaining() ? JNI_TRUE : JNI_FALSE;
}

// 获取当前方案
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetCurrentSchema(
    JNIEnv* env,
    jobject thiz
) {
    std::string schema = Rime::Instance().getCurrentSchema();
    return env->NewStringUTF(schema.c_str());
}

// 处理按键输入
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeProcessKey(
    JNIEnv* env,
    jobject thiz,
    jint keycode,
    jint mask
) {
    return Rime::Instance().processKey(keycode, mask) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobject JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeProcessKeyAndGetResult(
    JNIEnv* env,
    jobject thiz,
    jint keycode,
    jint mask
) {
    ensureJniCache(env);

    ProcessResult result = Rime::Instance().processKeyAndGetResult(keycode, mask);

    jobjectArray candidateArray = env->NewObjectArray(
        result.candidates.size(), gRimeCandidateClass, nullptr);

    for (size_t i = 0; i < result.candidates.size(); ++i) {
        jstring text = CandidateString(env, result.candidates[i].first);
        jstring comment = CandidateString(env, result.candidates[i].second);
        jstring correction = env->NewStringUTF(
            i < result.corrections.size() ? result.corrections[i].c_str() : "");
        jobject candidate = env->NewObject(gRimeCandidateClass, gRimeCandidateCtor, text, comment,
            static_cast<jboolean>(i < result.learned.size() && result.learned[i]), correction,
            static_cast<jboolean>(i < result.expandedOnly.size() && result.expandedOnly[i]));
        env->SetObjectArrayElement(candidateArray, i, candidate);
        env->DeleteLocalRef(text);
        env->DeleteLocalRef(comment);
        env->DeleteLocalRef(correction);
        env->DeleteLocalRef(candidate);
    }

    jstring jCommitted = CandidateString(env, result.committedText);
    jstring jInput = CandidateString(env, result.inputText);
    jstring jPreedit = CandidateString(env, result.preeditText);
    jstring jT9Panel = env->NewStringUTF(result.t9PanelState.c_str());
    jstring jT9Options = env->NewStringUTF(result.t9SyllableOptions.c_str());

    jobject jResult = env->NewObject(gRimeProcessResultClass, gRimeProcessResultCtor,
        result.processed ? JNI_TRUE : JNI_FALSE,
        jCommitted,
        jInput,
        jPreedit,
        candidateArray,
        result.isAsciiMode ? JNI_TRUE : JNI_FALSE,
        result.hasNextPage ? JNI_TRUE : JNI_FALSE,
        result.hasPrevPage ? JNI_TRUE : JNI_FALSE,
        jT9Panel,
        jT9Options);

    env->DeleteLocalRef(jCommitted);
    env->DeleteLocalRef(jInput);
    env->DeleteLocalRef(jPreedit);
    env->DeleteLocalRef(jT9Panel);
    env->DeleteLocalRef(jT9Options);
    env->DeleteLocalRef(candidateArray);

    return jResult;
}

JNIEXPORT jobject JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetProcessResult(
    JNIEnv* env,
    jobject thiz,
    jboolean processed
) {
    ensureJniCache(env);

    ProcessResult result = Rime::Instance().readResult(processed);

    jobjectArray candidateArray = env->NewObjectArray(
        result.candidates.size(), gRimeCandidateClass, nullptr);

    for (size_t i = 0; i < result.candidates.size(); ++i) {
        jstring text = CandidateString(env, result.candidates[i].first);
        jstring comment = CandidateString(env, result.candidates[i].second);
        jstring correction = env->NewStringUTF(
            i < result.corrections.size() ? result.corrections[i].c_str() : "");
        jobject candidate = env->NewObject(gRimeCandidateClass, gRimeCandidateCtor, text, comment,
            static_cast<jboolean>(i < result.learned.size() && result.learned[i]), correction,
            static_cast<jboolean>(i < result.expandedOnly.size() && result.expandedOnly[i]));
        env->SetObjectArrayElement(candidateArray, i, candidate);
        env->DeleteLocalRef(text);
        env->DeleteLocalRef(comment);
        env->DeleteLocalRef(correction);
        env->DeleteLocalRef(candidate);
    }

    jstring jCommitted = CandidateString(env, result.committedText);
    jstring jInput = CandidateString(env, result.inputText);
    jstring jPreedit = CandidateString(env, result.preeditText);
    jstring jT9Panel = env->NewStringUTF(result.t9PanelState.c_str());
    jstring jT9Options = env->NewStringUTF(result.t9SyllableOptions.c_str());

    jobject jResult = env->NewObject(gRimeProcessResultClass, gRimeProcessResultCtor,
        result.processed ? JNI_TRUE : JNI_FALSE,
        jCommitted,
        jInput,
        jPreedit,
        candidateArray,
        result.isAsciiMode ? JNI_TRUE : JNI_FALSE,
        result.hasNextPage ? JNI_TRUE : JNI_FALSE,
        result.hasPrevPage ? JNI_TRUE : JNI_FALSE,
        jT9Panel,
        jT9Options);

    env->DeleteLocalRef(jCommitted);
    env->DeleteLocalRef(jInput);
    env->DeleteLocalRef(jPreedit);
    env->DeleteLocalRef(jT9Panel);
    env->DeleteLocalRef(jT9Options);
    env->DeleteLocalRef(candidateArray);

    return jResult;
}

JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeConversionPreview(JNIEnv* env, jobject) {
    return CandidateString(env, Rime::Instance().conversionPreview());
}
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeHighlightCandidate(JNIEnv*, jobject, jint index) {
    return Rime::Instance().highlightCandidate(index) ? JNI_TRUE : JNI_FALSE;
}

// 用字节数组传 UTF-8，避免 GetStringUTFChars 的“改良 UTF-8”把扩展区汉字拆成代理对。
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetAuxCode(JNIEnv* env, jobject, jbyteArray spec) {
    std::string value;
    if (spec) {
        const jsize length = env->GetArrayLength(spec);
        value.resize(static_cast<size_t>(length));
        if (length > 0) env->GetByteArrayRegion(spec, 0, length, reinterpret_cast<jbyte*>(&value[0]));
    }
    return Rime::Instance().setAuxCode(value) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetAuxAuto(JNIEnv* env, jobject, jbyteArray table) {
    std::string value;
    if (table) {
        const jsize length = env->GetArrayLength(table);
        value.resize(static_cast<size_t>(length));
        if (length > 0) env->GetByteArrayRegion(table, 0, length, reinterpret_cast<jbyte*>(&value[0]));
    }
    Rime::Instance().setAuxAuto(std::move(value));
}

JNIEXPORT jbyteArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetAuxCode(JNIEnv* env, jobject) {
    const std::string value = Rime::Instance().getAuxCode();
    jbyteArray out = env->NewByteArray(static_cast<jsize>(value.size()));
    if (out && !value.empty())
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(value.size()), reinterpret_cast<const jbyte*>(value.data()));
    return out;
}

static jobjectArray EditStrings(JNIEnv* env, const std::vector<std::string>& values) {
    jclass stringClass = env->FindClass("java/lang/String");
    auto result = env->NewObjectArray(values.size(), stringClass, nullptr);
    for (size_t i = 0; i < values.size(); ++i) {
        auto value = CandidateString(env, values[i]);
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    env->DeleteLocalRef(stringClass);
    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSentenceEditSnapshot(JNIEnv* env, jobject) {
    return EditStrings(env, Rime::Instance().sentenceEditSnapshot());
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeEditedReadings(JNIEnv* env, jobject) {
    return EditStrings(env, Rime::Instance().editedReadings());
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSentenceEditCandidates(JNIEnv* env, jobject, jstring code, jintArray selected,
    jint originalBegin, jint originalEnd) {
    const char* raw = code ? env->GetStringUTFChars(code, nullptr) : nullptr;
    std::vector<int> selections;
    if (selected) {
        const auto count = env->GetArrayLength(selected);
        selections.resize(count);
        env->GetIntArrayRegion(selected, 0, count, selections.data());
    }
    const auto values = raw ? Rime::Instance().sentenceEditCandidates(raw, selections, originalBegin, originalEnd) : std::vector<std::string>{};
    if (raw) env->ReleaseStringUTFChars(code, raw);
    jclass stringClass = env->FindClass("java/lang/String");
    auto result = env->NewObjectArray(values.size(), stringClass, nullptr);
    for (size_t i = 0; i < values.size(); ++i) {
        auto value = CandidateString(env, values[i]);
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    env->DeleteLocalRef(stringClass);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeApplySentenceEdit(JNIEnv* env, jobject,
    jstring input, jstring sentence, jint begin, jint end, jstring code, jstring replacement, jintArray sizes, jintArray choices) {
    if (!input || !sentence || !code || !replacement || !sizes || !choices || begin < 0 || end < 0) return JNI_FALSE;
    const auto count = env->GetArrayLength(sizes);
    std::vector<int> lengths(count);
    if (count) env->GetIntArrayRegion(sizes, 0, count, lengths.data());
    const auto choiceCount = env->GetArrayLength(choices);
    std::vector<int> selections(choiceCount);
    if (choiceCount) env->GetIntArrayRegion(choices, 0, choiceCount, selections.data());
    const char* rawInput = env->GetStringUTFChars(input, nullptr);
    const char* rawSentence = env->GetStringUTFChars(sentence, nullptr);
    const char* rawCode = env->GetStringUTFChars(code, nullptr);
    const char* rawReplacement = env->GetStringUTFChars(replacement, nullptr);
    const bool success = rawInput && rawSentence && rawCode && rawReplacement &&
        Rime::Instance().applySentenceEdit(rawInput, rawSentence, begin, end, rawCode, rawReplacement, lengths, selections);
    if (rawInput) env->ReleaseStringUTFChars(input, rawInput);
    if (rawSentence) env->ReleaseStringUTFChars(sentence, rawSentence);
    if (rawCode) env->ReleaseStringUTFChars(code, rawCode);
    if (rawReplacement) env->ReleaseStringUTFChars(replacement, rawReplacement);
    return success ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSaveKeySpeculation(JNIEnv*, jobject) {
    return Rime::Instance().saveKeySpeculation() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRestoreKeySpeculation(JNIEnv*, jobject) {
    return Rime::Instance().restoreKeySpeculation() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDropKeySpeculation(JNIEnv*, jobject) {
    Rime::Instance().dropKeySpeculation();
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9SpeculateDigit(JNIEnv*, jobject, jint keycode) {
    return Rime::Instance().speculateT9Digit(keycode) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeCanSpeculatePinyinKey(JNIEnv*, jobject, jint keycode) {
    return Rime::Instance().canSpeculatePinyinKey(keycode) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativePinyinEditSnapshot(JNIEnv* env, jobject) {
    auto values = Rime::Instance().pinyinEditSnapshot();
    jclass stringClass = env->FindClass("java/lang/String");
    auto result = env->NewObjectArray(values.size(), stringClass, nullptr);
    for (size_t i = 0; i < values.size(); ++i) {
        auto value = CandidateString(env, values[i]);
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    env->DeleteLocalRef(stringClass);
    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGlidePreview(JNIEnv* env, jobject, jstring code) {
    if (!code) return nullptr;
    const char* raw = env->GetStringUTFChars(code, nullptr);
    if (!raw) return nullptr;
    const auto values = Rime::Instance().glidePreview(raw);
    env->ReleaseStringUTFChars(code, raw);
    jclass stringClass = env->FindClass("java/lang/String");
    auto result = env->NewObjectArray(values.size(), stringClass, nullptr);
    for (size_t i = 0; i < values.size(); ++i) {
        auto value = CandidateString(env, values[i]);
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    env->DeleteLocalRef(stringClass);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSaveClearUndo(JNIEnv*, jobject) {
    return Rime::Instance().saveClearUndo() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRestoreClearUndo(JNIEnv*, jobject) {
    return Rime::Instance().restoreClearUndo() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDiscardClearUndo(JNIEnv*, jobject) {
    Rime::Instance().discardClearUndo();
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetCaret(JNIEnv*, jobject, jint caret) {
    Rime::Instance().setCaret(caret);
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativePinyinSyllableOptions(JNIEnv* env, jobject) {
    const auto values = Rime::Instance().pinyinSyllableOptions();
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;
    auto result = env->NewObjectArray(values.size(), stringClass, nullptr);
    if (result) {
        for (size_t i = 0; i < values.size(); ++i) {
            auto value = CandidateString(env, values[i]);
            if (!value) break;
            env->SetObjectArrayElement(result, i, value);
            env->DeleteLocalRef(value);
            if (env->ExceptionCheck()) break;
        }
    }
    env->DeleteLocalRef(stringClass);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSelectPinyinSyllable(
        JNIEnv* env, jobject, jstring expectedInput, jstring expectedSchema,
        jint start, jint end, jint syllableId) {
    if (!expectedInput || !expectedSchema) return JNI_FALSE;
    const char* input = env->GetStringUTFChars(expectedInput, nullptr);
    if (!input) return JNI_FALSE;
    const char* schema = env->GetStringUTFChars(expectedSchema, nullptr);
    if (!schema) {
        env->ReleaseStringUTFChars(expectedInput, input);
        return JNI_FALSE;
    }
    const bool selected = Rime::Instance().selectPinyinSyllable(input, schema, start, end, syllableId);
    env->ReleaseStringUTFChars(expectedSchema, schema);
    env->ReleaseStringUTFChars(expectedInput, input);
    return selected ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativePinyinSyllablesChosen(JNIEnv*, jobject) {
    return Rime::Instance().pinyinSyllablesChosen();
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeUndoPinyinSyllable(
        JNIEnv* env, jobject, jstring expectedInput, jstring expectedSchema) {
    if (!expectedInput || !expectedSchema) return JNI_FALSE;
    const char* input = env->GetStringUTFChars(expectedInput, nullptr);
    if (!input) return JNI_FALSE;
    const char* schema = env->GetStringUTFChars(expectedSchema, nullptr);
    if (!schema) {
        env->ReleaseStringUTFChars(expectedInput, input);
        return JNI_FALSE;
    }
    const bool undone = Rime::Instance().undoPinyinSyllable(input, schema);
    env->ReleaseStringUTFChars(expectedSchema, schema);
    env->ReleaseStringUTFChars(expectedInput, input);
    return undone ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9ReplaceEditableSuffix(JNIEnv* env, jobject, jstring input) {
    auto processor = rime::T9ProcessorRequire();
    if (!processor || !input) return JNI_FALSE;
    const char* value = env->GetStringUTFChars(input, nullptr);
    if (!value) return JNI_FALSE;
    const bool replaced = processor->ReplaceEditableSuffix(value);
    env->ReleaseStringUTFChars(input, value);
    return replaced ? JNI_TRUE : JNI_FALSE;
}

// 设置输入字符串（替代逐字符 processKey，减少 JNI 调用次数）
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetInput(
    JNIEnv* env,
    jobject thiz,
    jstring input
) {
    const char* input_str = env->GetStringUTFChars(input, nullptr);
    if (!input_str) {
        LOGE("nativeSetInput: null input");
        return JNI_FALSE;
    }
    bool result = Rime::Instance().setInput(input_str);
    env->ReleaseStringUTFChars(input, input_str);
    return result ? JNI_TRUE : JNI_FALSE;
}

// 一次性获取当前 composition 全部信息：input/preedit/commit/candidates/paging/ascii_mode
// 将 updateUI 所需的多次 JNI 查询合并为一次，减少 JNI 往返开销。
JNIEXPORT jobject JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetComposition(
    JNIEnv* env,
    jobject thiz
) {
    ensureJniCache(env);

    CompositionResult result = Rime::Instance().getComposition();

    jobjectArray candidateArray = env->NewObjectArray(
        result.candidates.size(), gRimeCandidateClass, nullptr);

    for (size_t i = 0; i < result.candidates.size(); ++i) {
        jstring text = CandidateString(env, result.candidates[i].first);
        jstring comment = CandidateString(env, result.candidates[i].second);
        jstring correction = env->NewStringUTF(
            i < result.corrections.size() ? result.corrections[i].c_str() : "");
        jobject candidate = env->NewObject(gRimeCandidateClass, gRimeCandidateCtor, text, comment,
            static_cast<jboolean>(i < result.learned.size() && result.learned[i]), correction,
            static_cast<jboolean>(i < result.expandedOnly.size() && result.expandedOnly[i]));
        env->SetObjectArrayElement(candidateArray, i, candidate);
        env->DeleteLocalRef(text);
        env->DeleteLocalRef(comment);
        env->DeleteLocalRef(correction);
        env->DeleteLocalRef(candidate);
    }

    jstring jInput = CandidateString(env, result.input);
    jstring jPreedit = CandidateString(env, result.preedit);
    jstring jCommitted = CandidateString(env, result.committedText);

    jobject jComposition = env->NewObject(gRimeCompositionClass, gRimeCompositionCtor,
        jInput,
        jPreedit,
        jCommitted,
        candidateArray,
        result.hasNextPage ? JNI_TRUE : JNI_FALSE,
        result.hasPrevPage ? JNI_TRUE : JNI_FALSE,
        result.isAsciiMode ? JNI_TRUE : JNI_FALSE);

    env->DeleteLocalRef(jInput);
    env->DeleteLocalRef(jPreedit);
    env->DeleteLocalRef(jCommitted);
    env->DeleteLocalRef(candidateArray);

    return jComposition;
}

// 获取候选词列表
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetCandidates(
    JNIEnv* env,
    jobject thiz
) {
    std::vector<std::string> candidates;
    Rime::Instance().getCandidates(candidates);
    
    jclass stringClass = env->FindClass("java/lang/String");
    jobjectArray result = env->NewObjectArray(candidates.size(), stringClass, nullptr);
    
    for (size_t i = 0; i < candidates.size(); ++i) {
        jstring str = CandidateString(env, candidates[i]);
        env->SetObjectArrayElement(result, i, str);
        env->DeleteLocalRef(str);
    }
    
    return result;
}

// 获取候选词列表（包含编码注释）
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetCandidatesWithComments(
    JNIEnv* env,
    jobject thiz
) {
    std::vector<std::pair<std::string, std::string>> candidates;
    Rime::Instance().getCandidatesWithComments(candidates);
    
    jclass stringClass = env->FindClass("java/lang/String");
    jclass stringArrayClass = env->FindClass("[Ljava/lang/String;");
    
    jobjectArray result = env->NewObjectArray(candidates.size(), stringArrayClass, nullptr);
    
    for (size_t i = 0; i < candidates.size(); ++i) {
        jobjectArray pair = env->NewObjectArray(2, stringClass, nullptr);
        jstring text = CandidateString(env, candidates[i].first);
        jstring comment = CandidateString(env, candidates[i].second);
        env->SetObjectArrayElement(pair, 0, text);
        env->SetObjectArrayElement(pair, 1, comment);
        env->SetObjectArrayElement(result, i, pair);
        env->DeleteLocalRef(text);
        env->DeleteLocalRef(comment);
        env->DeleteLocalRef(pair);
    }
    
    return result;
}

// 获取输入文本
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetInput(
    JNIEnv* env,
    jobject thiz
) {
    return env->NewStringUTF(Rime::Instance().getInput());
}

// 选择候选词
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSelectCandidate(
    JNIEnv* env,
    jobject thiz,
    jint index
) {
    return Rime::Instance().selectCandidate(index) ? JNI_TRUE : JNI_FALSE;
}

// 获取全量候选列表（跨页遍历，含编码注释），maxCount 为收集上限
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetAllCandidates(
    JNIEnv* env,
    jobject thiz,
    jint maxCount
) {
    std::vector<std::pair<std::string, std::string>> candidates;
    std::vector<bool> expandedOnly;
    Rime::Instance().getAllCandidates(candidates, static_cast<size_t>(maxCount), 0, &expandedOnly);

    jclass stringClass = env->FindClass("java/lang/String");
    jclass stringArrayClass = env->FindClass("[Ljava/lang/String;");

    jobjectArray result = env->NewObjectArray(candidates.size(), stringArrayClass, nullptr);

    for (size_t i = 0; i < candidates.size(); ++i) {
        jobjectArray triple = env->NewObjectArray(3, stringClass, nullptr);
        jstring text = CandidateString(env, candidates[i].first);
        jstring comment = CandidateString(env, candidates[i].second);
        jstring expanded = env->NewStringUTF(i < expandedOnly.size() && expandedOnly[i] ? "1" : "");
        env->SetObjectArrayElement(triple, 0, text);
        env->SetObjectArrayElement(triple, 1, comment);
        env->SetObjectArrayElement(triple, 2, expanded);
        env->SetObjectArrayElement(result, i, triple);
        env->DeleteLocalRef(text);
        env->DeleteLocalRef(comment);
        env->DeleteLocalRef(expanded);
        env->DeleteLocalRef(triple);
    }

    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetCandidateBatch(
    JNIEnv* env,
    jobject thiz,
    jint offset,
    jint maxCount
) {
    std::vector<std::pair<std::string, std::string>> candidates;
    std::vector<bool> expandedOnly;
    Rime::Instance().getAllCandidates(candidates, static_cast<size_t>(maxCount), offset, &expandedOnly);

    jclass stringClass = env->FindClass("java/lang/String");
    jclass stringArrayClass = env->FindClass("[Ljava/lang/String;");

    jobjectArray result = env->NewObjectArray(candidates.size(), stringArrayClass, nullptr);

    for (size_t i = 0; i < candidates.size(); ++i) {
        jobjectArray triple = env->NewObjectArray(3, stringClass, nullptr);
        jstring text = CandidateString(env, candidates[i].first);
        jstring comment = CandidateString(env, candidates[i].second);
        jstring expanded = env->NewStringUTF(i < expandedOnly.size() && expandedOnly[i] ? "1" : "");
        env->SetObjectArrayElement(triple, 0, text);
        env->SetObjectArrayElement(triple, 1, comment);
        env->SetObjectArrayElement(triple, 2, expanded);
        env->SetObjectArrayElement(result, i, triple);
        env->DeleteLocalRef(text);
        env->DeleteLocalRef(comment);
        env->DeleteLocalRef(expanded);
        env->DeleteLocalRef(triple);
    }

    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeInspectCandidates(JNIEnv* env, jobject, jint limit) {
    auto rows = Rime::Instance().inspectCandidates(static_cast<size_t>(std::max(0, std::min(500, (int)limit))));
    auto strings = env->FindClass("java/lang/String");
    auto arrays = env->FindClass("[Ljava/lang/String;");
    auto result = env->NewObjectArray(rows.size(), arrays, nullptr);
    for (size_t i = 0; i < rows.size(); ++i) {
        auto row = env->NewObjectArray(rows[i].size(), strings, nullptr);
        for (size_t j = 0; j < rows[i].size(); ++j) {
            auto value = CandidateString(env, rows[i][j]);
            env->SetObjectArrayElement(row, j, value);
            env->DeleteLocalRef(value);
        }
        env->SetObjectArrayElement(result, i, row);
        env->DeleteLocalRef(row);
    }
    return result;
}

static jobjectArray StringRows(JNIEnv* env, const std::vector<std::vector<std::string>>& rows) {
    auto strings = env->FindClass("java/lang/String");
    auto arrays = env->FindClass("[Ljava/lang/String;");
    auto result = env->NewObjectArray(rows.size(), arrays, nullptr);
    for (size_t i = 0; i < rows.size(); ++i) {
        auto row = env->NewObjectArray(rows[i].size(), strings, nullptr);
        for (size_t j = 0; j < rows[i].size(); ++j) {
            auto value = CandidateString(env, rows[i][j]);
            env->SetObjectArrayElement(row, j, value);
            env->DeleteLocalRef(value);
        }
        env->SetObjectArrayElement(result, i, row);
        env->DeleteLocalRef(row);
    }
    return result;
}

// 查词页：某个键盘（方案）打某串码时的候选，临时会话里查，不动正在打字的会话。
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeLookupCandidates(JNIEnv* env, jobject, jstring schema, jstring code, jint limit) {
    if (!schema || !code) return StringRows(env, {});
    const auto rows = Rime::Instance().lookupCandidates(CandidateUtf8(env, schema), CandidateUtf8(env, code),
        static_cast<size_t>(std::max(1, std::min(200, (int)limit))));
    return StringRows(env, rows);
}

// 查词页「添加」：在临时会话里把这个词按读音选出来上屏一次（= 打字时选过一次）。
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeLearnWord(JNIEnv* env, jobject, jstring schema, jstring code, jstring word) {
    if (!schema || !code || !word) return JNI_FALSE;
    return Rime::Instance().learnWord(CandidateUtf8(env, schema), CandidateUtf8(env, code), CandidateUtf8(env, word))
        ? JNI_TRUE : JNI_FALSE;
}

// 查词页「删除」：放进「删掉的候选」名单（cyime-hidden-candidates.txt，所有键盘都不再出），设置页能恢复。
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeHideCandidateText(JNIEnv* env, jobject, jstring text) {
    if (!text) return JNI_FALSE;
    return cyime::HideCandidate(CandidateUtf8(env, text)) ? JNI_TRUE : JNI_FALSE;
}

// 按候选列表全局索引选词（跨页，供展开页本地分页点选）
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSelectCandidateByGlobalIndex(
    JNIEnv* env,
    jobject thiz,
    jint index
) {
    return Rime::Instance().selectCandidateByGlobalIndex(index) ? JNI_TRUE : JNI_FALSE;
}

// 删除当前页候选（长按候选栏删除自造词）：标准 C API
// delete_candidate_on_current_page，index 为当前页内索引。
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDeleteCandidateOnCurrentPage(
    JNIEnv* env,
    jobject thiz,
    jint index
) {
    return Rime::Instance().deleteCandidateOnCurrentPage(index) ? JNI_TRUE : JNI_FALSE;
}

// 按候选列表全局索引删除（跨页，供候选展开页长按删除自造词）
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDeleteCandidateByGlobalIndex(
    JNIEnv* env,
    jobject thiz,
    jint index
) {
    return Rime::Instance().deleteCandidateByGlobalIndex(index) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeForgetCandidate(
    JNIEnv*, jobject, jint index, jboolean global) {
    return Rime::Instance().forgetCandidate(index, global);
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRefreshComposition(JNIEnv*, jobject) {
    return Rime::Instance().refreshComposition() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeCandidatePinState(JNIEnv* env, jobject, jstring text) {
    if (!text) return -1;
    return Rime::Instance().candidatePinState(CandidateUtf8(env, text));
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetCandidatePinned(
    JNIEnv* env, jobject, jstring text, jboolean pinned) {
    if (!text) return JNI_FALSE;
    return Rime::Instance().setCandidatePinned(CandidateUtf8(env, text), pinned == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeCandidatePinInfo(JNIEnv* env, jobject, jstring text) {
    const auto info = text ? Rime::Instance().candidatePinInfo(CandidateUtf8(env, text)) : std::vector<int>{-1, 0, 0};
    auto result = env->NewIntArray(static_cast<jsize>(info.size()));
    if (!result) return nullptr;
    std::vector<jint> values(info.begin(), info.end());
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetCandidatePinnedAt(JNIEnv* env, jobject, jstring text, jint place) {
    if (!text) return JNI_FALSE;
    return Rime::Instance().setCandidatePinnedAt(CandidateUtf8(env, text), place) ? JNI_TRUE : JNI_FALSE;
}

// 设置页（我的短语）：按编码固定或取消固定，不需要正在组词。place 0 排第一，1… 第几位。
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativePinCode(JNIEnv* env, jobject, jstring code, jstring text, jint place) {
    if (!code || !text) return JNI_FALSE;
    return cyime::pins::PinCode(CandidateUtf8(env, code), CandidateUtf8(env, text), place) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeUnpinCode(JNIEnv* env, jobject, jstring code, jstring text) {
    if (!code || !text) return JNI_FALSE;
    return cyime::pins::UnpinCode(CandidateUtf8(env, code), CandidateUtf8(env, text)) ? JNI_TRUE : JNI_FALSE;
}

// 所有固定，一条一行："编码<TAB>词<TAB>第几位（0 排第一）<TAB>方案（旧固定为空）"。
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeListPins(JNIEnv* env, jobject) {
    const auto pins = cyime::pins::All();
    auto strings = env->FindClass("java/lang/String");
    auto result = env->NewObjectArray(pins.size(), strings, nullptr);
    for (size_t i = 0; i < pins.size(); ++i) {
        auto line = CandidateString(env, pins[i].code + "\t" + pins[i].text + "\t" + std::to_string(pins[i].place) + "\t" + pins[i].schema);
        env->SetObjectArrayElement(result, i, line);
        env->DeleteLocalRef(line);
    }
    env->DeleteLocalRef(strings);
    return result;
}

// 旧版本 26 键长按“屏蔽”的候选（cyime-hidden-candidates.txt），只供设置页恢复。
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetHiddenCandidates(JNIEnv* env, jobject) {
    const auto words = cyime::HiddenCandidates();
    auto strings = env->FindClass("java/lang/String");
    auto result = env->NewObjectArray(words.size(), strings, nullptr);
    for (size_t i = 0; i < words.size(); ++i) {
        auto text = CandidateString(env, words[i]);
        env->SetObjectArrayElement(result, i, text);
        env->DeleteLocalRef(text);
    }
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRestoreHiddenCandidate(JNIEnv* env, jobject, jstring text) {
    if (!text) return JNI_FALSE;
    return cyime::RestoreCandidate(CandidateUtf8(env, text)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRestoreSuppressedCandidate(
    JNIEnv* env, jobject, jstring text) {
    if (!text) return JNI_FALSE;
    return Rime::Instance().restoreSuppressedCandidate(CandidateUtf8(env, text)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetSuppressedCandidates(JNIEnv* env, jobject) {
    const auto words = rime::GetT9SuppressionStore()->List("t9_pinyin");
    auto strings = env->FindClass("java/lang/String");
    auto result = env->NewObjectArray(words.size(), strings, nullptr);
    for (size_t i = 0; i < words.size(); ++i) {
        auto text = CandidateString(env, words[i]);
        env->SetObjectArrayElement(result, i, text);
        env->DeleteLocalRef(text);
    }
    env->DeleteLocalRef(strings);
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9ScoringStatus(JNIEnv* env, jobject) {
    return env->NewStringUTF(rime::T9ScoringStatus().c_str());
}

// 翻页 - 下一页
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativePageDown(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().pageDown() ? JNI_TRUE : JNI_FALSE;
}

// 翻页 - 上一页
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativePageUp(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().pageUp() ? JNI_TRUE : JNI_FALSE;
}

// 是否有下一页
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeHasNextPage(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().hasNextPage() ? JNI_TRUE : JNI_FALSE;
}

// 是否有上一页
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeHasPrevPage(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().hasPrevPage() ? JNI_TRUE : JNI_FALSE;
}

// 提交文本
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeCommit(
    JNIEnv* env,
    jobject thiz
) {
    std::string text = Rime::Instance().commit();
    return CandidateString(env, text);
}

// 清除组合
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeClearComposition(
    JNIEnv* env,
    jobject thiz
) {
    Rime::Instance().clearComposition();
}

// 切换中英文模式（ascii_mode）
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeToggleAsciiMode(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().toggleAsciiMode() ? JNI_TRUE : JNI_FALSE;
}

// 获取当前是否为英文模式
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeIsAsciiMode(
    JNIEnv* env,
    jobject thiz
) {
    return Rime::Instance().isAsciiMode() ? JNI_TRUE : JNI_FALSE;
}

// 切换输入方案
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSwitchSchema(
    JNIEnv* env,
    jobject thiz,
    jstring schema_id
) {
    const char* schema = env->GetStringUTFChars(schema_id, nullptr);
    bool result = Rime::Instance().switchSchema(schema);
    env->ReleaseStringUTFChars(schema_id, schema);
    return result ? JNI_TRUE : JNI_FALSE;
}

// 确保个人词库源文件存在（pack_name 形如 user_t9 → user_t9.dict.yaml）。
// 与 Kotlin PersonalDictManager.DEFAULT_HEADER 的 dict 头保持一致，
// 供 librime 编译 translator/packs 引用的用户词典。
static void EnsureT9PackDictFile(const std::string& user_data_dir,
                                 const std::string& pack_name) {
    if (pack_name.empty()) return;
    std::string path = user_data_dir + "/" + pack_name + ".dict.yaml";
    FILE* f = fopen(path.c_str(), "r");
    if (f) {
        fclose(f);
        return;
    }
    f = fopen(path.c_str(), "w");
    if (!f) {
        LOGE("T9Patches: failed to create pack dict file '%s'", path.c_str());
        return;
    }
    const std::string header =
        "# Rime dict\n"
        "---\n"
        "name: " + pack_name + "\n"
        "version: '1.0'\n"
        "sort: original\n"
        "use_preset_vocabulary: false\n"
        "...\n";
    fwrite(header.c_str(), 1, header.size(), f);
    fclose(f);
    LOGI("T9Patches: created pack dict file '%s'", path.c_str());
}

// 判断个人词库是否尚未编译（编译目录里没有 <pack_name>.table.bin）。
// 用于「补丁写入后词库未编译 → 需要部署」的幂等判定：
// 编译完成后 table.bin 存在，后续不再触发部署。
static bool T9PackTableBinMissing(const std::string& pack_name) {
    if (pack_name.empty()) return false;
    const std::string path =
        (rime::Service::instance().deployer().staging_dir / (pack_name + ".table.bin")).string();
    FILE* f = fopen(path.c_str(), "r");
    if (f) {
        fclose(f);
        return false;
    }
    return true;
}

// 读取文件全文到 out（文件不存在或读取失败返回 false）。
static bool ReadFileToString(const std::string& path, std::string& out) {
    FILE* f = fopen(path.c_str(), "r");
    if (!f) return false;
    char buf[8192];
    size_t n;
    while ((n = fread(buf, 1, sizeof(buf), f)) > 0) {
        out.append(buf, n);
    }
    fclose(f);
    return true;
}

// 从文本中剔除含任一 needle 的行。
static std::string StripLinesContaining(const std::string& text,
                                        const std::vector<std::string>& needles) {
    std::string result;
    size_t start = 0;
    while (start < text.size()) {
        size_t nl = text.find('\n', start);
        if (nl == std::string::npos) nl = text.size();
        std::string line = text.substr(start, nl - start);
        bool drop = false;
        for (const auto& needle : needles) {
            if (line.find(needle) != std::string::npos) {
                drop = true;
                break;
            }
        }
        if (!drop) {
            result += line;
            result += '\n';
        }
        if (nl == text.size()) break;
        start = nl + 1;
    }
    return result;
}

// A dictionary pack is a Rime resource, not necessarily a generated user_* pack.
// Parse the YAML list before applying the legacy malformed-name migration, so
// ordinary named packs, block lists and an explicit empty list remain untouched.
static std::optional<std::vector<std::string>> ConfiguredDictionaryPacks(
    const std::string& yaml) {
    rime::ConfigData config;
    std::istringstream input(yaml);
    if (!config.LoadFromStream(input)) return std::nullopt;
    auto root = rime::As<rime::ConfigMap>(config.root);
    auto patch = root ? rime::As<rime::ConfigMap>(root->Get("patch")) : nullptr;
    auto packs = patch ? rime::As<rime::ConfigList>(patch->Get("translator/packs")) : nullptr;
    if (!packs) return std::nullopt;
    std::vector<std::string> names;
    for (const auto& item : *packs) {
        auto value = rime::As<rime::ConfigValue>(item);
        if (!value || value->str().empty()) return std::nullopt;
        const auto& name = value->str();
        // Only the known broken legacy user_ token is eligible for migration.
        if (name == "user_" || name.find('"') != std::string::npos) return std::nullopt;
        names.push_back(name);
    }
    return names;
}

// 确保 T9 方案 schema 补丁已注入到 custom.yaml（幂等）。
//   - 判定 T9 方案：schema_id 含 "t9"，或 schema.yaml 的 schema_id 字段含 "t9"。
//   - 补齐缺失组件：t9_processor / t9_filter / t9_date_translator /
//     t9/isDisplayOriginalPreedit / t9/enable_date_translator（schema 已有则尊重）。
//   - 修复畸形 translator/packs（个人词库），合法补丁尊重、缺失交由 PersonalDictManager。
// 返回 true 表示写入后词库/补丁尚未编译，调用方可据此触发部署。
static jboolean DoEnsureT9SchemaPatches(
    JNIEnv* env,
    const char* schema,
    const std::string& user_data_dir,
    const std::string& shared_data_dir) {
    // 读 schema.yaml（先 user_data_dir 后 shared_data_dir，兼容 .schema.yaml/.yaml）。
    std::string schema_content;
    for (const auto& ext : {".schema.yaml", ".yaml"}) {
        if (ReadFileToString(user_data_dir + "/" + schema + ext, schema_content) ||
            ReadFileToString(shared_data_dir + "/" + schema + ext, schema_content)) {
            break;
        }
        schema_content.clear();
    }

    // 判定 T9 方案：JNI schema_id 含 "t9"，或 schema.yaml 的 schema_id 字段含 "t9"。
    bool is_t9_schema = false;
    std::string sid(schema);
    for (auto& c : sid) c = static_cast<char>(tolower(c));
    if (sid.find("t9") != std::string::npos) {
        is_t9_schema = true;
    }
    if (!is_t9_schema && !schema_content.empty()) {
        auto pos = schema_content.find("schema_id:");
        if (pos != std::string::npos) {
            auto line_end = schema_content.find('\n', pos);
            auto line = schema_content.substr(
                pos, line_end == std::string::npos ? line_end : line_end - pos);
            for (auto& c : line) c = static_cast<char>(tolower(c));
            if (line.find("t9") != std::string::npos) {
                is_t9_schema = true;
            }
        }
    }
    if (!is_t9_schema) {
        return JNI_FALSE;
    }
    // 未找到 schema 文件 → 方案可能已卸载，不写补丁。
    if (schema_content.empty()) {
        LOGI("T9Patches: schema file for '%s' not found on disk, skip", schema);
        return JNI_FALSE;
    }

    // 读 custom.yaml 已有补丁。
    std::string custom_path = user_data_dir + "/" + schema + ".custom.yaml";
    std::string existing_content;
    ReadFileToString(custom_path, existing_content);

    // 收集需要追加的补丁行（幂等：schema 或 custom 已含该组件则跳过）。
    std::vector<std::string> patch_lines;

    // 方案自带 preedit 管理型 lua filter（如带声调方案的 super_comment_preedit，
    // HasPreeditLuaFilter 判定）→ 默认 isDisplayOriginalPreedit: true（透传，
    // 让方案 lua 管理 preedit）；否则（t9_pinyin 无声调方案）默认 false。
    // schema/custom 显式声明的 isDisplayOriginalPreedit 始终优先（下方补丁跳过）。
    const bool has_schema_preedit_filter =
        rime::t9_patch_utils::HasPreeditLuaFilter(schema_content) ||
        rime::t9_patch_utils::HasPreeditLuaFilter(existing_content);
    if (schema_content.find("t9_processor") == std::string::npos &&
        existing_content.find("t9_processor") == std::string::npos) {
        patch_lines.push_back("  \"engine/processors/@before 0\": t9_processor");
    }
    if (schema_content.find("t9_filter") == std::string::npos &&
        existing_content.find("t9_filter") == std::string::npos) {
        patch_lines.push_back("  \"engine/filters/@before 0\": t9_filter");
    }
    if (schema_content.find("isDisplayOriginalPreedit") == std::string::npos &&
        existing_content.find("isDisplayOriginalPreedit") == std::string::npos) {
        // 透传 true：避免 t9_filter 转换与方案 lua 的 preedit 管理冲突；
        // 默认 false：t9_filter 管理 preedit（无声调方案）。
        const char* preedit_default = has_schema_preedit_filter ? "true" : "false";
        patch_lines.push_back(
            std::string("  \"t9/isDisplayOriginalPreedit\": ") + preedit_default);
    }
    // t9_user_translator 已废弃（自造词调频/召回统一走 librime userdb，
    // 召回由 script_translator 的 UserDictionary 查询承担）：
    // 不再注入新补丁；老设备 custom.yaml 中的历史注入行必须清除，
    // 否则运行时每次会话都报 "error creating translator" 并跳过该组件。
    const bool has_user_translator_patch =
        existing_content.find("t9_user_translator") != std::string::npos;
    // 旧版 t9_date_translator 注入在 @before 0（曾与 user translator 抢占
    // 首位冲突，迁移到 @after 0）。
    const bool legacy_date_before0 =
        existing_content.find("\"engine/translators/@before 0\": t9_date_translator") != std::string::npos;
    if (schema_content.find("t9_date_translator") == std::string::npos &&
        (existing_content.find("t9_date_translator") == std::string::npos ||
         legacy_date_before0)) {
        patch_lines.push_back("  \"engine/translators/@after 0\": t9_date_translator");
    }
    if (schema_content.find("t9/enable_date_translator") == std::string::npos &&
        existing_content.find("t9/enable_date_translator") == std::string::npos) {
        patch_lines.push_back("  \"t9/enable_date_translator\": true");
    }

    // 清理已废弃的 enable_abbrev_recall 产物
    const bool has_derive = existing_content.find("derive/^([a-z])") != std::string::npos;
    const bool has_abbrev_custom = existing_content.find("enable_abbrev_recall") != std::string::npos;
    bool need_remove_derive = has_derive || has_abbrev_custom;

    // translator/packs 个人词库：合法保留 / 畸形修复 / 缺失交由 PersonalDictManager。
    const std::string packs_name = "user_" + rime::t9_patch_utils::SanitizePackName(schema);
    bool need_packs_patch = false;
    std::string actual_pack_name;  // 实际生效的个人词库名（用于词库编译判定）
    const auto configured_packs = ConfiguredDictionaryPacks(existing_content);
    if (configured_packs) {
        if (!configured_packs->empty()) actual_pack_name = configured_packs->front();
    } else if (!packs_name.empty()) {
        switch (rime::t9_patch_utils::EvaluatePacksState(existing_content, &actual_pack_name)) {
          case rime::t9_patch_utils::PacksState::kKeep:
          case rime::t9_patch_utils::PacksState::kMissing:
            break;
          case rime::t9_patch_utils::PacksState::kRepair:
            existing_content = rime::t9_patch_utils::StripPacksLines(existing_content);
            need_packs_patch = true;
            break;
        }
    }
    if (need_packs_patch) {
        patch_lines.push_back("  \"translator/packs\": [\"" + packs_name + "\"]");
    }

    // 无改动 → 仅判断词库是否仍需编译。
    if (patch_lines.empty() && !need_remove_derive && !has_user_translator_patch) {
        const bool need_deploy = T9PackTableBinMissing(actual_pack_name);
        return need_deploy ? JNI_TRUE : JNI_FALSE;
    }

    // 清理废弃的 enable_abbrev_recall 产物：移除 derive 简拼行和开关行。
    std::string base = existing_content;
    if (need_remove_derive) {
        base = StripLinesContaining(base, {"derive/^([a-z])", "derive/^([zcs]h)", "enable_abbrev_recall"});
    }
    // 迁移旧版 translators/@before 0 的 date 行（与 user 冲突）
    if (legacy_date_before0) {
        base = StripLinesContaining(base, {"engine/translators/@before 0"});
    }
    // 迁移：清除已废弃 t9_user_translator 的历史注入行（组件已从模块移除）。
    if (has_user_translator_patch) {
        base = StripLinesContaining(base, {"t9_user_translator"});
    }

    // 剥离末尾 "..." 与空白，使追加的 patch 被 RIME 正常解析。
    while (!base.empty() && (base.back() == '\n' || base.back() == '\r' || base.back() == ' ')) {
        base.pop_back();
    }
    if (base.size() >= 3 && base.substr(base.size() - 3) == "...") {
        base.resize(base.size() - 3);
        while (!base.empty() && (base.back() == '\n' || base.back() == '\r' || base.back() == ' ')) {
            base.pop_back();
        }
    }

    std::string patch_content;
    for (const auto& line : patch_lines) {
        patch_content += line;
        patch_content += '\n';
    }

    std::string new_content;
    if (base.empty()) {
        new_content = "patch:\n" + patch_content;
    } else if (base.find("\npatch:") != std::string::npos || base.find("patch:") == 0) {
        new_content = base;
        if (new_content.back() != '\n') new_content += '\n';
        new_content += patch_content;
    } else {
        new_content = base;
        if (new_content.back() != '\n') new_content += '\n';
        new_content += "\n\npatch:\n" + patch_content;
    }

    FILE* f = fopen(custom_path.c_str(), "w");
    if (!f) {
        LOGE("T9Patches: failed to write custom.yaml '%s'", custom_path.c_str());
        return JNI_FALSE;
    }
    fwrite(new_content.c_str(), 1, new_content.size(), f);
    fclose(f);

    // 写入合法 packs 补丁后，确保对应个人词库文件存在（否则 librime 编译时 pack 源缺失）。
    if (need_packs_patch) {
        EnsureT9PackDictFile(user_data_dir, packs_name);
        actual_pack_name = packs_name;
    }

    LOGI("T9Patches: applied '%s' (packs=%s)", schema,
         actual_pack_name.c_str());

    // 返回 true 表示词库/补丁尚未编译，调用方可据此触发部署。
    const bool need_deploy =
        T9PackTableBinMissing(actual_pack_name);
    return need_deploy ? JNI_TRUE : JNI_FALSE;
}

// 引擎已初始化路径：目录取自 Rime::Instance()
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeEnsureT9SchemaPatches(
    JNIEnv* env,
    jobject thiz,
    jstring schema_id
) {
    const char* schema = env->GetStringUTFChars(schema_id, nullptr);
    jboolean result = DoEnsureT9SchemaPatches(env, schema,
        Rime::Instance().get_user_data_dir(),
        Rime::Instance().get_shared_data_dir());
    env->ReleaseStringUTFChars(schema_id, schema);
    return result;
}

// 获取可用方案列表
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetAvailableSchemas(
    JNIEnv* env,
    jobject thiz
) {
    std::vector<std::pair<std::string, std::string>> schemas;
    Rime::Instance().getAvailableSchemas(schemas);
    
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;
    
    jobjectArray result = env->NewObjectArray(schemas.size(), stringClass, nullptr);
    if (!result) return nullptr;
    
    for (size_t i = 0; i < schemas.size(); ++i) {
        jstring str = env->NewStringUTF(schemas[i].first.c_str());
        env->SetObjectArrayElement(result, i, str);
        env->DeleteLocalRef(str);
    }
    
    return result;
}

// 读取方案配置列表项（schema + custom.yaml patch 合并后的最终值）
JNIEXPORT jobjectArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetSchemaList(
    JNIEnv* env,
    jobject thiz,
    jstring schema_id,
    jstring key
) {
    const char* schema = env->GetStringUTFChars(schema_id, nullptr);
    if (!schema) return nullptr;
    const char* key_ptr = env->GetStringUTFChars(key, nullptr);
    if (!key_ptr) {
        env->ReleaseStringUTFChars(schema_id, schema);
        return nullptr;
    }
    std::vector<std::string> items = Rime::Instance().getSchemaList(schema, key_ptr);
    env->ReleaseStringUTFChars(schema_id, schema);
    env->ReleaseStringUTFChars(key, key_ptr);

    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;

    jobjectArray result = env->NewObjectArray(items.size(), stringClass, nullptr);
    if (!result) return nullptr;

    for (size_t i = 0; i < items.size(); ++i) {
        jstring str = env->NewStringUTF(items[i].c_str());
        env->SetObjectArrayElement(result, i, str);
        env->DeleteLocalRef(str);
    }
    return result;
}

// 读取方案配置字符串项（schema + custom.yaml patch 合并后的最终值）
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetSchemaString(
    JNIEnv* env,
    jobject thiz,
    jstring schema_id,
    jstring key
) {
    const char* schema = env->GetStringUTFChars(schema_id, nullptr);
    if (!schema) return nullptr;
    const char* key_ptr = env->GetStringUTFChars(key, nullptr);
    if (!key_ptr) {
        env->ReleaseStringUTFChars(schema_id, schema);
        return nullptr;
    }
    std::string value = Rime::Instance().getSchemaString(schema, key_ptr);
    env->ReleaseStringUTFChars(schema_id, schema);
    env->ReleaseStringUTFChars(key, key_ptr);
    return value.empty() ? nullptr : env->NewStringUTF(value.c_str());
}

// 读取 user.yaml 用户状态字符串
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetUserConfigString(
    JNIEnv* env,
    jobject thiz,
    jstring key
) {
    const char* key_ptr = env->GetStringUTFChars(key, nullptr);
    if (!key_ptr) return nullptr;
    std::string value = Rime::Instance().getUserConfigString(key_ptr);
    env->ReleaseStringUTFChars(key, key_ptr);
    return value.empty() ? nullptr : env->NewStringUTF(value.c_str());
}

// 读取 user.yaml 用户状态布尔值
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetUserConfigBool(
    JNIEnv* env,
    jobject thiz,
    jstring key
) {
    const char* key_ptr = env->GetStringUTFChars(key, nullptr);
    if (!key_ptr) return JNI_FALSE;
    bool value = Rime::Instance().getUserConfigBool(key_ptr);
    env->ReleaseStringUTFChars(key, key_ptr);
    return value ? JNI_TRUE : JNI_FALSE;
}

// 写 user.yaml 用户状态字符串
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetUserConfigString(
    JNIEnv* env,
    jobject thiz,
    jstring key,
    jstring value
) {
    const char* key_ptr = env->GetStringUTFChars(key, nullptr);
    if (!key_ptr) return JNI_FALSE;
    const char* value_ptr = env->GetStringUTFChars(value, nullptr);
    if (!value_ptr) {
        env->ReleaseStringUTFChars(key, key_ptr);
        return JNI_FALSE;
    }
    bool result = Rime::Instance().setUserConfigString(key_ptr, value_ptr);
    env->ReleaseStringUTFChars(key, key_ptr);
    env->ReleaseStringUTFChars(value, value_ptr);
    return result ? JNI_TRUE : JNI_FALSE;
}

// 写 user.yaml 用户状态布尔值
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetUserConfigBool(
    JNIEnv* env,
    jobject thiz,
    jstring key,
    jboolean value
) {
    const char* key_ptr = env->GetStringUTFChars(key, nullptr);
    if (!key_ptr) return JNI_FALSE;
    bool result = Rime::Instance().setUserConfigBool(key_ptr, value == JNI_TRUE);
    env->ReleaseStringUTFChars(key, key_ptr);
    return result ? JNI_TRUE : JNI_FALSE;
}

// 设置 Rime 选项
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetOption(
    JNIEnv* env,
    jobject thiz,
    jstring option,
    jboolean value
) {
    const char* option_ptr = env->GetStringUTFChars(option, nullptr);
    if (!option_ptr) return;
    Rime::Instance().setOption(option_ptr, value == JNI_TRUE);
    env->ReleaseStringUTFChars(option, option_ptr);
}

// 无痕：不从上屏学习（主翻译器与九键用户词典），已有词库照常使用
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetIncognito(
    JNIEnv* env,
    jobject thiz,
    jboolean on
) {
    Rime::Instance().setIncognito(on == JNI_TRUE);
}

// 键盘刚往输入框里上屏的字（可以学习时），照输入框里的样子（繁体就是繁体）：选词记录里「前面的字」只认在这里打过的，
// 见 learned_context.h 的 TypedText。只记在内存里，不碰引擎，任何线程都能调。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeNoteTypedText(JNIEnv* env, jobject, jstring text) {
    if (!text) return;
    // Real UTF-8 (CandidateUtf8), not Java's modified UTF-8: an emoji before the cursor was stored as two surrogates.
    cyime::TypedText::Here().Shown(CandidateUtf8(env, text));
}

// 键盘换到另一个输入框（可能是另一个聊天）；[forget]：换了应用，之前打的「他/她/它」不再作数（recent_pronoun.h）。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeNoteOtherField(JNIEnv*, jobject, jboolean forget) {
    cyime::TypedText::Here().OtherField(forget == JNI_TRUE);
}

// 读取 Rime 选项
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetNeighborMap(JNIEnv* env, jobject, jstring value) {
    const char* encoded = env->GetStringUTFChars(value, nullptr);
    if (!encoded) return;
    Rime::Instance().setNeighborMap(encoded);
    env->ReleaseStringUTFChars(value, encoded);
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetTouchCosts(JNIEnv* env, jobject, jstring value) {
    const char* encoded = env->GetStringUTFChars(value, nullptr);
    if (!encoded) return;
    Rime::Instance().setTouchCosts(encoded);
    env->ReleaseStringUTFChars(value, encoded);
}

// 组词前已上屏的文字；null 表示未知（不提供上文）。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetT9LeftContext(JNIEnv* env, jobject, jstring text) {
    std::string value;
    if (text) {
        // Standard UTF-8: JNI's own writes an emoji, or half of one, as bytes that are none. A NUL would end the property.
        const std::string before = CandidateUtf8(env, text);
        const size_t nul = before.rfind('\0');
        value = "\x1e" + (nul == std::string::npos ? before : before.substr(nul + 1));
    }
    Rime::Instance().setT9LeftContext(value);
}

// 光标后面的字（没有、不知道传 null）：回头改一个词时，停一下的整理连它一起读（t9_sentence_scorer.h T9SetTextAfter）。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetTextAfter(JNIEnv* env, jobject, jstring text) {
    rime::T9SetTextAfter(text ? CandidateUtf8(env, text) : std::string());
}

// 刚在光标前删掉的字（没有传 null），在 nativeSetT9LeftContext 之后调：原样再打一遍，想要的多半不是它（t9_sentence_scorer.h T9SetTextRemoved）。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetTextRemoved(JNIEnv* env, jobject, jstring text) {
    Rime::Instance().setTextRemoved(text ? CandidateUtf8(env, text) : std::string());
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeGetOption(
    JNIEnv* env,
    jobject thiz,
    jstring option
) {
    const char* option_ptr = env->GetStringUTFChars(option, nullptr);
    if (!option_ptr) return JNI_FALSE;
    Bool result = Rime::Instance().getOption(option_ptr);
    env->ReleaseStringUTFChars(option, option_ptr);
    return result ? JNI_TRUE : JNI_FALSE;
}

// 销毁引擎
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDestroy(
    JNIEnv* env,
    jobject thiz
) {
    LOGI("Destroying Rime engine");
    Rime::Instance().destroy();
}

// 部署
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeReleaseSessionForMaintenance(JNIEnv*, jobject) {
    Rime::Instance().releaseSessionForMaintenance();
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeReloadSessionAfterMaintenance(JNIEnv*, jobject) {
    return Rime::Instance().reloadSessionAfterMaintenance() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9RefinementState(JNIEnv*, jobject) {
    return rime::T9SentenceRefinementState();
}
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRefineOmission(JNIEnv*, jobject) {
    return Rime::Instance().refineOmission() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRefineWords(JNIEnv*, jobject) {
    return Rime::Instance().refineWords() ? JNI_TRUE : JNI_FALSE;
}

// Any thread, no engine lock: see T9KeyWaiting.
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeKeyWaiting(JNIEnv*, jobject, jboolean commit) {
    rime::T9KeyWaiting(commit == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRefinementGaveWay(JNIEnv*, jobject) {
    return cyime::TakeRefineOmissionGaveWay() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeListWaiting(JNIEnv*, jobject) {
    rime::T9ListWaiting();
}

// 系统缺内存：放掉停顿时帮着挑整句的第二个模型，三分钟后停下来打字再读回。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRestSecondModel(JNIEnv*, jobject) {
    rime::T9RestSecondModel();
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetRefinementAwaited(JNIEnv*, jobject, jboolean awaited) {
    rime::T9SetRefinementAwaited(awaited == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRefineT9Sentences(JNIEnv*, jobject) {
    return Rime::Instance().refineT9Sentences() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDeploy(
    JNIEnv* env,
    jobject thiz
) {
    LOGI("Deploying Rime engine");
    return Rime::Instance().deploy() ? JNI_TRUE : JNI_FALSE;
}

// 启动维护（词库编译/刷新），返回是否成功启动部署
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeStartMaintenance(
    JNIEnv* env,
    jobject thiz,
    jboolean full
) {
    Bool result = Rime::Instance().startMaintenance(full == JNI_TRUE);
    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeJoinMaintenance(JNIEnv*, jobject) {
    rime_get_api()->join_maintenance_thread();
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDeploySchemaListChange(JNIEnv* env, jobject, jobjectArray added) {
    std::vector<std::string> ids;
    const jsize count = added ? env->GetArrayLength(added) : 0;
    for (jsize i = 0; i < count; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(added, i));
        if (!item) continue;
        const char* chars = env->GetStringUTFChars(item, nullptr);
        if (chars) {
            ids.emplace_back(chars);
            env->ReleaseStringUTFChars(item, chars);
        }
        env->DeleteLocalRef(item);
    }
    return Rime::Instance().deploySchemaListChange(ids) ? JNI_TRUE : JNI_FALSE;
}

// 更新 last_build_time 为当前时间，避免下次增量检测误判
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeUpdateLastBuildTime(
    JNIEnv* env,
    jobject thiz
) {
    Rime::Instance().updateLastBuildTime();
}

// 部署单个方案
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeDeploySchema(
    JNIEnv* env,
    jobject thiz,
    jstring schema_id
) {
    const char* schema_id_ptr = env->GetStringUTFChars(schema_id, nullptr);
    if (!schema_id_ptr) return JNI_FALSE;
    
    LOGI("Deploying schema: %s", schema_id_ptr);
    
    // 构建 schema 文件路径
    Rime::Instance().deploySchema(schema_id_ptr);
    
    env->ReleaseStringUTFChars(schema_id, schema_id_ptr);
    return JNI_TRUE;
}

// 查询词汇编码
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeLookupText(
    JNIEnv* env,
    jobject thiz,
    jstring text, jboolean primary_only
) {
    const char* text_ptr = env->GetStringUTFChars(text, nullptr);
    std::string code;
    bool found = Rime::Instance().lookupText(text_ptr, code, primary_only == JNI_TRUE);
    env->ReleaseStringUTFChars(text, text_ptr);
    
    if (found && !code.empty()) {
        return env->NewStringUTF(code.c_str());
    }
    return env->NewStringUTF("");
}

// 语音等不经 Rime 候选的文字跟「繁体输出」走：用方案 traditionalization 同一份 OpenCC 配置整句转换，
// 和打字出的字是同一张表。与 Rime 会话无关，不占 rimeLock，单独一把锁；转换器第一次用时加载，之后常驻。
// 繁体联想要简转繁、繁转简两份配置来回用，按路径各留一个转换器，不互相挤掉重载。
// 配置加载失败时记住失败的路径，原样返回，不每个临时结果都重试。
static std::mutex g_openccMutex;
static std::map<std::string, opencc::ConverterPtr> g_openccConverters;
static std::set<std::string> g_openccFailed;

JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeOpenccConvert(
    JNIEnv* env,
    jobject thiz,
    jstring config_path, jstring text
) {
    const std::string path = CandidateUtf8(env, config_path);
    const std::string input = CandidateUtf8(env, text);
    if (path.empty() || input.empty()) return text;
    std::lock_guard<std::mutex> lock(g_openccMutex);
    if (g_openccFailed.count(path)) return text;
    try {
        opencc::ConverterPtr& converter = g_openccConverters[path];
        if (!converter) {
            opencc::Config config;
            converter = config.NewFromFile(path);
        }
        return CandidateString(env, converter->Convert(input));
    } catch (const std::exception& e) {
        LOGE("opencc convert failed (%s): %s", path.c_str(), e.what());
    } catch (...) {
        LOGE("opencc convert failed (%s)", path.c_str());
    }
    g_openccFailed.insert(path);
    g_openccConverters.erase(path);
    return text;
}

// 设置候选词每页数量
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeSetPageSize(
    JNIEnv* env,
    jobject thiz,
    jstring schema_id,
    jint page_size
) {
    const char* schema = env->GetStringUTFChars(schema_id, nullptr);
    if (!schema) return;
    Rime::Instance().setPageSize(schema, page_size);
    env->ReleaseStringUTFChars(schema_id, schema);
}

// 检查 Rime 模块是否已注册（用于测试插件集成）
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeIsModuleRegistered(
    JNIEnv* env,
    jobject thiz,
    jstring module_name
) {
    const char* name = env->GetStringUTFChars(module_name, nullptr);
    if (!name) return JNI_FALSE;
    
    bool found = false;
    RimeApi* api = rime_get_api();
    if (api && RIME_API_AVAILABLE(api, find_module)) {
        RimeModule* m = api->find_module(name);
        found = (m != nullptr);
    } else {
        RimeModule* m = RimeFindModule(name);
        found = (m != nullptr);
    }
    
    LOGI("Module check: '%s' -> %s", name, found ? "FOUND" : "NOT FOUND");
    env->ReleaseStringUTFChars(module_name, name);
    return found ? JNI_TRUE : JNI_FALSE;
  }

// ═══════════════════════════════════════════════════════════
// T9 Processor JNI 接口
// ═══════════════════════════════════════════════════════════

// 右选候选：根据候选拼音与文本长度执行右侧选词（消费计算）。
// 委托给 T9RightCommitHandler 三层消费算法（设计稿 §6.2）。
// 注：传入候选拼音注释（comment）、候选文本与候选词字数，而非索引，避免翻页后索引错位。
// 用户词典调频不在此处进行——由 Kotlin 在 full commit 上屏后经 nativeT9Memorize 单独调用。
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9SelectCandidate(
    JNIEnv* env,
    jobject thiz,
    jstring pinyin,
    jstring text,
    jint text_length
) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) {
        LOGE("nativeT9SelectCandidate: no active T9Processor");
        return JNI_FALSE;
    }
    const char* p = env->GetStringUTFChars(pinyin, nullptr);
    if (!p) return JNI_FALSE;
    const auto candidate_text = CandidateUtf8(env, text);
    bool result = proc->SelectCandidate(std::string(p), candidate_text, text_length);
    env->ReleaseStringUTFChars(pinyin, p);
    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9LeavesDigits(JNIEnv* env, jobject, jstring text) {
    const auto* proc = rime::T9ProcessorRequire();
    return proc && proc->LeavesDigits(CandidateUtf8(env, text)) ? JNI_TRUE : JNI_FALSE;
}

// T9 用户词典写入/回滚公共实现（memorize=true → commits=+1；false → commits=-1）。
// 调频文本与拼音由 Kotlin 在 full commit 上屏后传入（Kotlin 上屏路径为唯一真相源）。
static jboolean T9DictUpdate(JNIEnv* env, jstring text, jstring pinyin, bool memorize) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) {
        LOGE("T9DictUpdate: no active T9Processor");
        return JNI_FALSE;
    }
    const auto t = CandidateUtf8(env, text);
    if (t.empty()) return JNI_FALSE;
    std::string p;
    if (pinyin) {
        const char* pp = env->GetStringUTFChars(pinyin, nullptr);
        if (pp) {
            p.assign(pp);
            env->ReleaseStringUTFChars(pinyin, pp);
        }
    }
    bool result = memorize ? proc->MemorizeEntry(t, p)
                           : proc->ForgetEntry(t, p);
    return result ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9Memorize(
    JNIEnv* env,
    jobject thiz,
    jstring text,
    jstring pinyin
) {
    return T9DictUpdate(env, text, pinyin, true);
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_settings_PortableUserDbBridge_merge(
    JNIEnv* env, jobject, jstring root, jstring local, jstring snapshot) {
    try {
        auto text = CandidateUtf8(env, snapshot);
        auto dir = CandidateUtf8(env, root);
        auto name = CandidateUtf8(env, local);
        if (env->ExceptionCheck() || dir.empty() || name.empty() || text.empty()) return JNI_FALSE;
        return cyime::portable::Merge(dir, name, text) ? JNI_TRUE : JNI_FALSE;
    } catch (...) { return JNI_FALSE; }
}

JNIEXPORT jbyteArray JNICALL
Java_com_kingzcheung_xime_settings_PortableUserDbBridge_read(
    JNIEnv* env, jobject, jstring root, jstring local, jstring wire, jint limit) {
    try {
        std::string text;
        auto dir = CandidateUtf8(env, root);
        auto name = CandidateUtf8(env, local);
        auto target = CandidateUtf8(env, wire);
        if (env->ExceptionCheck() || dir.empty() || name.empty() || target.empty() || limit <= 0 ||
            !cyime::portable::Read(dir, name, target, static_cast<size_t>(limit), &text)) return nullptr;
        auto bytes = env->NewByteArray(static_cast<jsize>(text.size()));
        if (bytes) env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(text.size()),
                                           reinterpret_cast<const jbyte*>(text.data()));
        return bytes;
    } catch (...) { return nullptr; }
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeExportUserDict(JNIEnv* env, jobject, jstring file) {
    const char* text = env->GetStringUTFChars(file, nullptr);
    const std::string copy(text ? text : "");
    if (text) env->ReleaseStringUTFChars(file, text);
    return Rime::Instance().exportUserDict(copy) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeExportUserDictForUndo(JNIEnv* env, jobject, jstring file) {
    const char* text = env->GetStringUTFChars(file, nullptr);
    const std::string copy(text ? text : "");
    if (text) env->ReleaseStringUTFChars(file, text);
    return Rime::Instance().exportUserDict(copy, true) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeRestoreUserDict(JNIEnv* env, jobject, jstring file) {
    const char* text = env->GetStringUTFChars(file, nullptr);
    const std::string copy(text ? text : "");
    if (text) env->ReleaseStringUTFChars(file, text);
    return Rime::Instance().restoreUserDict(copy);
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeUnlearn(JNIEnv* env, jobject, jstring rows) {
    const char* text = env->GetStringUTFChars(rows, nullptr);
    const std::string copy(text ? text : "");
    if (text) env->ReleaseStringUTFChars(rows, text);
    return Rime::Instance().unlearn(copy);
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeLearnContext(JNIEnv* env, jobject, jstring rows) {
    const char* text = env->GetStringUTFChars(rows, nullptr);
    const std::string copy(text ? text : "");
    if (text) env->ReleaseStringUTFChars(rows, text);
    return Rime::Instance().learnContext(copy);
}

JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeLearn(JNIEnv* env, jobject, jstring rows) {
    const char* text = env->GetStringUTFChars(rows, nullptr);
    const std::string copy(text ? text : "");
    if (text) env->ReleaseStringUTFChars(rows, text);
    return Rime::Instance().learn(copy);
}

JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9Forget(
    JNIEnv* env,
    jobject thiz,
    jstring text,
    jstring pinyin
) {
    return T9DictUpdate(env, text, pinyin, false);
}

// 拂动固定字母：并入当前数字串并记住该位置的字母；数字串为空返回 false。
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9FixLetter(JNIEnv* env, jobject, jstring letter) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc || !letter) return JNI_FALSE;
    const char* chars = env->GetStringUTFChars(letter, nullptr);
    if (!chars) return JNI_FALSE;
    const bool result = chars[0] != '\0' && proc->FixLetter(chars[0]);
    env->ReleaseStringUTFChars(letter, chars);
    return result ? JNI_TRUE : JNI_FALSE;
}

// 直接选择拼音（替代 SelectSyllable 的候选索引方式）
JNIEXPORT jboolean JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9SelectPinyinDirect(
    JNIEnv* env,
    jobject thiz,
    jstring pinyin,
    jint digit_length
) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) return JNI_FALSE;
    const char* p = env->GetStringUTFChars(pinyin, nullptr);
    if (!p) return JNI_FALSE;
    proc->SelectPinyinDirect(std::string(p), digit_length);
    env->ReleaseStringUTFChars(pinyin, p);
    return JNI_TRUE;
}

// 清空 T9Processor 全部状态（buffer + undo + state machine）+ RIME composition。
// mode=0: 仅清 RIME composition（保留 local state）
// mode=1: 清 composition + 重置 local state（clearAll 场景）
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9ClearComposition(
    JNIEnv* env,
    jobject thiz,
    jint mode
) {
    rime::T9CancelSentenceScores();
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) return;
    proc->ClearComposition(mode);
}

// 执行 T9Processor 累积的待发送引擎动作（set_input → compose / clear 等）。
// 异步 flush 模型：T9 处理器在 processKey 内只标记 pending（SendToRime），
// 真正触发引擎的调用延迟到此处执行，由应用层在 processKey 之后的
// 后台线程调用，避免引擎 compose 阻塞 UI 线程。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9FlushRimeInput(
    JNIEnv* env,
    jobject thiz
) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) return;
    proc->FlushRimeInput();
}

// 获取并消费 P1 撤销 RightCommit 的计数。
// 每次 P1 撤销自增 1，Kotlin 层每次查询后自减，避免重复消费。
JNIEXPORT jint JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9GetAndConsumeUndoneRightCommitCount(
    JNIEnv* env,
    jobject thiz
) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) return 0;
    return proc->GetAndConsumeUndoneRightCommitCount();
}

// 获取 t9_processor 中的剩余数字（partial commit 后重新发送到 RIME）
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9GetRemainingDigits(
    JNIEnv* env,
    jobject thiz
) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) return env->NewStringUTF("");
    std::string digits = proc->GetRemainingDigits();
    return env->NewStringUTF(digits.c_str());
}

JNIEXPORT jintArray JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9ManualSeparators(JNIEnv* env, jobject) {
    const auto* proc = rime::T9ProcessorRequire();
    if (!proc) return nullptr;
    const auto positions = proc->ManualSeparatorPositions();
    if (positions.empty()) return nullptr;
    const auto size = static_cast<jsize>(positions.size());
    auto result = env->NewIntArray(size);
    if (!result) return nullptr;
    const std::vector<jint> values(positions.begin(), positions.end());
    env->SetIntArrayRegion(result, 0, size, values.data());
    return result;
}

// 获取左侧面板状态（格式：STATE;PINYIN;DIGIT_LEN;SEL_DIGITS;PANEL_DIGITS;LEFT_LOCKED）
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9GetLeftPanelState(
    JNIEnv* env,
    jobject thiz
) {
    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) return env->NewStringUTF("IDLE;;;;;0");
    std::string state = proc->GetLeftPanelState();
    return env->NewStringUTF(state.c_str());
}

// 获取首音节候选列表（P3 方案 A：替代 Kotlin T9PinyinMap.firstSyllableOptions）
// 返回格式 "pinyin|digitLength" 逗号分隔，如 "ji|2,li|2,j|1,k|1,l|1"
JNIEXPORT jstring JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeT9GetFirstSyllableOptions(
    JNIEnv* env,
    jobject thiz,
    jstring j_digits,
    jint j_max_results
) {
    const char* digits = env->GetStringUTFChars(j_digits, nullptr);
    if (!digits) return env->NewStringUTF("");

    rime::T9Processor* proc = rime::T9ProcessorRequire();
    if (!proc) {
        env->ReleaseStringUTFChars(j_digits, digits);
        return env->NewStringUTF("");
    }

    std::string digit_str(digits);
    env->ReleaseStringUTFChars(j_digits, digits);
    std::string result = Rime::Instance().t9FirstSyllableOptionsJoined(
        proc, digit_str, j_max_results, proc->GetLeftPanelState(), nullptr);
    return env->NewStringUTF(result.c_str());
}

// ===== Native 崩溃捕获 =====
// librime 部署/编译发生在 native 层，SIGSEGV 等信号崩溃不经过 Java 的
// UncaughtExceptionHandler，日志文件里不会留下任何痕迹。这里在进程内注册
// 信号处理器，把信号号、出错地址和 native 调用栈写入预打开的文件描述符。
// 信号处理函数内只使用异步信号安全的调用（write / _Unwind_Backtrace /
// 手工格式化），不触碰 Java（JNI/ART 均非信号安全）、不调用 malloc。
// 写入后恢复默认处理器并 re-raise，保证系统 tombstone 照常生成。

static int g_native_crash_fd = -1;
static bool g_signal_handler_installed = false;

static void xime_safe_write(const char* s) {
    if (g_native_crash_fd < 0 || !s) return;
    size_t len = strlen(s);
    size_t off = 0;
    while (off < len) {
        ssize_t n = write(g_native_crash_fd, s + off, len - off);
        if (n <= 0) return;
        off += (size_t)n;
    }
}

static void xime_safe_write_hex(uintptr_t v) {
    char buf[2 + sizeof(uintptr_t) * 2 + 1];
    size_t n = 0;
    buf[n++] = '0';
    buf[n++] = 'x';
    if (v == 0) buf[n++] = '0';
    char tmp[sizeof(uintptr_t) * 2];
    int t = 0;
    while (v) {
        int d = v & 0xf;
        tmp[t++] = d < 10 ? ('0' + d) : ('a' + d - 10);
        v >>= 4;
    }
    while (t) buf[n++] = tmp[--t];
    buf[n] = '\0';
    xime_safe_write(buf);
}

struct XimeBacktraceState {
    uintptr_t frames[32];
    int count;
};

static _Unwind_Reason_Code xime_trace_fn(struct _Unwind_Context* ctx, void* data) {
    XimeBacktraceState* state = (XimeBacktraceState*)data;
    if (state->count >= 32) return _URC_END_OF_STACK;
    uintptr_t pc = _Unwind_GetIP(ctx);
    if (pc) state->frames[state->count++] = pc;
    return _URC_NO_REASON;
}

static void xime_native_crash_handler(int sig, siginfo_t* info, void* /*uctx*/) {
    if (g_native_crash_fd >= 0) {
        xime_safe_write("\n==== NATIVE CRASH ====\nsignal=");
        xime_safe_write_hex((uintptr_t)sig);
        xime_safe_write(" fault_addr=");
        xime_safe_write_hex((uintptr_t)info->si_addr);
        xime_safe_write("\nbacktrace:\n");
        XimeBacktraceState bt;
        bt.count = 0;
        _Unwind_Backtrace(xime_trace_fn, &bt);
        for (int i = 0; i < bt.count; i++) {
            xime_safe_write("  #");
            xime_safe_write_hex((uintptr_t)i);
            xime_safe_write(" ");
            xime_safe_write_hex(bt.frames[i]);
            xime_safe_write("\n");
        }
        xime_safe_write("==== END ====\n");
        fsync(g_native_crash_fd);
    }
    // 恢复默认处理器后重发信号，交还系统生成 tombstone
    signal(sig, SIG_DFL);
    raise(sig);
}

// 预打开崩溃日志文件并注册信号处理器。fd 在初始化期打开（而非 handler 内），
// 避免 signal-unsafe 的 open 调用。
JNIEXPORT void JNICALL
Java_com_kingzcheung_xime_rime_RimeEngine_nativeInstallSignalHandler(
    JNIEnv* env,
    jobject thiz,
    jstring user_data_dir
) {
    if (g_signal_handler_installed) return;
    const char* user_dir = env->GetStringUTFChars(user_data_dir, nullptr);
    if (!user_dir) return;

    // 崩溃日志与 FileLogger 同放 {filesDir}/logs/（rime 目录的上一级）
    std::string logs_dir = std::string(user_dir) + "/../logs";
    mkdir(logs_dir.c_str(), 0755);
    std::string log_path = logs_dir + "/native_crash.log";
    struct stat st;
    if (stat(log_path.c_str(), &st) == 0 && st.st_size > 1024 * 1024) {
        unlink(log_path.c_str());
    }
    g_native_crash_fd = open(log_path.c_str(), O_WRONLY | O_CREAT | O_APPEND, 0644);

    // 预热 unwinder，避免信号处理函数内首次执行触发惰性初始化分配内存
    {
        XimeBacktraceState warmup;
        warmup.count = 0;
        _Unwind_Backtrace(xime_trace_fn, &warmup);
    }

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = xime_native_crash_handler;
    sa.sa_flags = SA_SIGINFO;
    sigaction(SIGSEGV, &sa, nullptr);
    sigaction(SIGABRT, &sa, nullptr);
    sigaction(SIGBUS, &sa, nullptr);
    sigaction(SIGFPE, &sa, nullptr);
    sigaction(SIGILL, &sa, nullptr);

    g_signal_handler_installed = true;
    LOGI("native crash signal handler installed, log: %s", log_path.c_str());
    env->ReleaseStringUTFChars(user_data_dir, user_dir);
}

} // extern "C"
