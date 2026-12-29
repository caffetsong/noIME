#include "learned_given_name.h"
#include "t9_processor.h"
#include "t9_rail_choice.h"
#include <rime/candidate.h>
#include <rime/common.h>
#include <rime/composition.h>
#include <rime/config.h>
#include <rime/context.h>
#include <rime/engine.h>
#include <rime/key_event.h>
#include <rime/key_table.h>
#include <rime/language.h>
#include <rime/menu.h>
#include <rime/schema.h>
#include <rime/ticket.h>
#include <rime/dict/dictionary.h>
#include <rime/dict/prism.h>
#include <rime/dict/user_dictionary.h>
#include <rime/algo/syllabifier.h>
#include <rime/gear/translator_commons.h>  // Phrase（右选码捕获）
#include <algorithm>
#include <atomic>
#include <set>
#include <unordered_set>

#include "learned_context.h"
#include "t9_log.h"
#include "t9_right_commit_utils.h"  // ParseSyllables
#include "t9_pinyin_map.h"           // NormalizePinyinComment（声调归一化，统一入口）

namespace rime {

// P1（2026-07-19）：全局活跃 T9Processor 指针改用 std::atomic。
//
// 解决的问题：裸指针的多线程读写存在数据竞争（torn read/write），
// std::atomic + acquire/release 内存序保证指针读写的原子性与可见性。
//
// 未解决（use-after-free）的说明：
//   JNI 线程获取指针后、调用方法前，RIME 线程可能析构 T9Processor。
//   完整修复需要 std::shared_mutex（有死锁风险：T9Processor 方法持读锁时
//   调用 RIME Engine 可能触发 schema 切换需要写锁）或 std::shared_ptr
//   （需重构 RIME Component 生命周期管理）。
//   当前由 Kotlin 层 RimeEngine.rimeLock 隐式保护：所有 RIME 操作
//   （destroy/switchSchema/processKey/t9*）均通过 rimeLock 串行化，
//   不会出现 JNI 调用与 T9Processor 析构并发的场景。
//   未来若引入多线程 RIME 操作（如后台词库更新触发 schema 切换），
//   需重新评估并引入 shared_mutex 或 shared_ptr 方案。
static std::atomic<T9Processor*> g_active_t9_processor{nullptr};

T9Processor* T9ProcessorRequire() {
    return g_active_t9_processor.load(std::memory_order_acquire);
}

void T9ProcessorReactivate(T9Processor* processor) {
    if (!processor) return;
    T9Processor* expected = nullptr;
    g_active_t9_processor.compare_exchange_strong(
        expected, processor, std::memory_order_release, std::memory_order_relaxed);
}

// ════════════════════════════════════════
// 构造 / 析构
// ════════════════════════════════════════

T9Processor::T9Processor(const Ticket& ticket) : Processor(ticket) {
    g_active_t9_processor.store(this, std::memory_order_release);

    // 从方案配置读取 speller.delimiter 获取手动分隔符字符
    // delimiter 格式：" '"（空格 + 撇号），第二个字符为手动分隔符
    if (auto* schema = ticket.schema) {
        if (auto* config = schema->config()) {
            std::string delimiter;
            if (config->GetString("speller/delimiter", &delimiter) && delimiter.size() >= 2) {
                manual_delimiter_ = delimiter[1];
            }
            // 左侧候选区模式（英文九键适配 2026-08-07）：
            //   auto（默认）：engine/translators 含 script_translator（拼音方案）
            //     → 拼音音节消歧；否则（英文 table_translator，如 melt_eng_t9）
            //     → 无左栏候选（kNone）。
            //   显式 t9/left_panel_mode: pinyin|none 覆盖 auto 判定。
            std::string panel_mode;
            config->GetString("t9/left_panel_mode", &panel_mode);
            bool has_script_translator = false;
            if (auto translators = config->GetList("engine/translators")) {
                for (auto it = translators->begin(); it != translators->end(); ++it) {
                    auto value = As<ConfigValue>(*it);
                    if (value && value->str() == "script_translator") {
                        has_script_translator = true;
                        break;
                    }
                }
            }
            left_panel_mode_ = t9_panel_state::ResolveLeftPanelMode(
                has_script_translator, panel_mode);
            bool double_pinyin = false;
            config->GetBool("t9/double_pinyin", &double_pinyin);
            full_pinyin_ = has_script_translator && !double_pinyin;
            double_pinyin_ = has_script_translator && double_pinyin;
            if (double_pinyin_) {
                auto algebra = std::make_shared<Projection>();
                if (algebra->Load(config->GetList("speller/algebra"))) double_pinyin_algebra_ = algebra;
            }
        }
    }

    // 用户词典调频（对齐全键盘 Memory::Memorize 机制）：
    // 与主翻译器（script_translator）使用同一 name_space "translator"，
    // 通过组件池共享 Table/Prism/db（dict_name=rime_frost, prism_name=t9）。
    // 仅在右选候选时写入；创建失败（非拼音方案/未部署）时置空，调频自动跳过。
    if (auto dictionary = Dictionary::Require("dictionary")) {
        dict_.reset(dictionary->Create(Ticket(engine_, "translator")));
        if (dict_) dict_->Load();
    }
    if (auto user_dictionary = UserDictionary::Require("user_dictionary")) {
        user_dict_.reset(user_dictionary->Create(Ticket(engine_, "translator")));
        if (user_dict_) {
            user_dict_->Load();
            if (dict_) user_dict_->Attach(dict_->primary_table(), dict_->prism());
            if (auto* schema = ticket.schema)
                if (auto* config = schema->config()) config->GetBool("t9/learned_context", &context_learning_);
            if (context_learning_) user_dict_->set_context_learning(true);
        }
    }
    if (auto dictionary = Dictionary::Require("dictionary")) {
        english_dict_.reset(dictionary->Create(Ticket(engine_, "t9_english")));
        if (english_dict_) english_dict_->Load();
    }
    if (english_dict_ && english_dict_->loaded()) {
        if (auto dictionary = UserDictionary::Require("user_dictionary")) {
            english_user_dict_.reset(dictionary->Create(Ticket(engine_, "t9_english")));
            if (english_user_dict_) {
                english_user_dict_->Load();
                english_user_dict_->Attach(english_dict_->primary_table(), english_dict_->prism());
            }
        }
    }
    T9LOG("T9Processor created (integrated T1-T6), manual_delimiter='%c', leftPanelMode=%d, userDict=%s",
          manual_delimiter_, static_cast<int>(left_panel_mode_),
          (user_dict_ && user_dict_->loaded()) ? "on" : "off");
}

T9Processor::~T9Processor() {
    // compare_exchange_strong 保证仅当当前指针仍指向 this 时才清空，
    // 避免误清新 T9Processor 的指针（极端竞态下可能发生）。
    T9Processor* expected = this;
    g_active_t9_processor.compare_exchange_strong(
        expected, nullptr,
        std::memory_order_release, std::memory_order_relaxed);
    T9LOG("T9Processor destroyed");
}

// ════════════════════════════════════════
// ProcessKeyEvent — 主入口
// ════════════════════════════════════════

ProcessResult T9Processor::ProcessKeyEvent(const KeyEvent& key_event) {
    T9_SCOPED_TIMER_TAG("T9Processor", "ProcessKeyEvent");
    T9_PERF_SCOPED_TIMER("[T9] ProcessKeyEvent");
    if (key_event.release() || key_event.ctrl() || key_event.alt())
        return kNoop;

    int ch = key_event.keycode();
    Context* ctx = engine_->context();
    string cur_input = ctx->input();
    if (context_learning_ && undo_model_.commit_captures().empty())
        commit_before_ = ctx->get_property("cyime_left_context");

    T9LOG("ProcessKeyEvent: ch=%d('%c'), cur_input='%s', buf='%s'",
          ch, (ch >= 32 && ch < 127) ? (char)ch : '?',
          cur_input.c_str(), input_buffer_.ToBufferString().c_str());

    // 状态同步：composition 被外部清空但本地状态仍存在 → 清空本地
    // 异步 flush 模型下，ctx->input() 反映上次 FlushRimeInput 后的引擎状态；
    // 若本地仍有未 flush 的 pending（待发送内容），说明引擎状态将紧随更新，
    // 不视为"外部清空"。仅当无 pending 且引擎输入为空时，才同步清空本地状态。
    if (cur_input.empty() && !input_buffer_.is_empty() &&
        pending_action_ == RimePendingAction::kNone &&
        !undo_model_.HasPendingCommit()) {
        T9LOG("State sync: clearing stale local state");
        EnterIdle();
    }

    // 数字键 2-9
    if (ch >= '2' && ch <= '9') {
        return HandleDigitKey(static_cast<char>(ch));
    }

    // 分词键 1 或 '
    if (ch == '1') {
        return HandleSeparatorKey();
    }
    if (ch == '\'') {
        return HandleApostropheKey();
    }

    // Backspace
    if (ch == 0xff08 || ch == 0x08) {
        return HandleBackspace();
    }

    // Space: 有候选时交给 ExpressEditor 处理
    if (ch == ' ' && ctx->HasMenu()) {
        T9LOG("Space: hasMenu, passing to editor");
        return kNoop;
    }

    // Return: 交给 ExpressEditor commit
    if (ch == 0xff0d) {
        T9LOG("Return: passing to editor");
        return kNoop;
    }

    T9LOG("Key %d not handled, passing through", ch);
    return kNoop;
}

// ════════════════════════════════════════
// 按键处理子流程
// ════════════════════════════════════════

ProcessResult T9Processor::HandleDigitKey(char ch) {
    // 对应 Kotlin onDigitPressed
    T9_SCOPED_TIMER_TAG("T9Processor", "HandleDigitKey");
    T9_PERF_SCOPED_TIMER("[T9] HandleDigitKey");
    // 拂出的字母已在 RIME 里（整句拂动时数字串为空）：先把它们按拂动字母并进数字串，
    // 不能让这个数字把前面的字母顶掉（用户 11-03：单击一下前功尽弃）。
    if (input_buffer_.is_empty() && state_machine_.is_idle()) AdoptLetterInput();
    if (state_machine_.is_idle()) {
        state_machine_.EnterInput();
        original_digit_sequence_.clear();
        T9LOG(">> HandleDigitKey: idle→input, original_digit_sequence_ cleared");
    }
    undo_model_.DigitPressed(ch);  // 段模型双写
    input_buffer_ = input_buffer_.AddDigit(ch);
    // 普通数字键没有字母约束；退格后重打同一位时清掉旧的拂动约束。
    letter_constraints_.erase(static_cast<int>(input_buffer_.digit_sequence.size()) - 1);
    original_digit_sequence_ += ch;
    T9LOG(">> HandleDigitKey: original_digit_sequence_='%s' (after += '%c')",
          original_digit_sequence_.c_str(), ch);
    SendToRime();

    Context* ctx = engine_->context();
    T9LOG("Digit %c: buf='%s', rimeInput='%s', hasMenu=%d",
          ch, input_buffer_.ToBufferString().c_str(),
          ctx->input().c_str(), ctx->HasMenu() ? 1 : 0);
    LogPreeditState();
    return kAccepted;
}

ProcessResult T9Processor::HandleSeparatorKey() {
    // 纯分隔符模型：不推断音节，只记录分隔符位置并同步到 RIME。
    // 支持多个分隔符：每次分词键在 digit_sequence 末尾追加一个分隔符位置
    // （如 "5'43'6" → positions=[1,3]）。
    // 防抖范围：仅当分隔符位置未前进（两次分词键之间无数字输入）时才消费，
    // 保证有 2-9 数字参与的输入序列中每次分词都生效。
    T9_SCOPED_TIMER_TAG("T9Processor", "HandleSeparatorKey");
    T9_PERF_SCOPED_TIMER("[T9] HandleSeparatorKey");
    T9LOG(">> HandleSeparatorKey (pure separator): ENTER, buf='%s', sepPosCount=%zu",
          input_buffer_.ToBufferString().c_str(),
          input_buffer_.separator_positions.size());

    if (input_buffer_.is_empty()) {
        // 无输入序列 → 透传给 speller（'1' 在 alphabet 中，由 speller 处理为数字）
        // 连续按防抖：检查 RIME input 是否已经是 "1"
        if (engine_->context()->input() == "1") {
            T9LOG(">> HandleSeparatorKey: empty+consecutive, consume");
            return kAccepted;
        }
        T9LOG(">> HandleSeparatorKey: empty, pass through to speller");
        return kNoop;
    }

    // 有输入序列 → 追加分隔符。
    // 防抖：新分隔符位置 == 已有最后一个位置（两次分词键之间无数字输入）→ 消费。
    int new_pos = static_cast<int>(input_buffer_.digit_sequence.length());
    if (!input_buffer_.separator_positions.empty() &&
        input_buffer_.separator_positions.back() == new_pos) {
        T9LOG(">> HandleSeparatorKey: separator already at end (pos=%d), consume", new_pos);
        return kAccepted;
    }

    // 追加分隔符位置；后续数字键通过 separator_positions 在 ToRimeInputString 中插入分隔符
    input_buffer_.separator_positions.push_back(new_pos);
    undo_model_.SeparatorPressed(new_pos);  // 段模型双写（kSeparator op，回退按位置删除）
    // 锁定左侧面板为第一个分隔符前的数字段，后续按键不刷新左侧候选区
    separator_consumed_digits_ = input_buffer_.digit_sequence.substr(
        0, input_buffer_.separator_position());
    left_column_locked_ = true;
    // 通过 SendToRime 同步到 RIME 引擎，ToRimeInputString 会在所有 separator_positions 插入分隔符
    SendToRime();

    T9LOG(">> HandleSeparatorKey: set separator at pos %d, sepDigits='%s', locked=1, buf='%s'",
          input_buffer_.separator_position(),
          separator_consumed_digits_.value().c_str(),
          input_buffer_.ToBufferString().c_str());
    LogPreeditState();
    return kAccepted;
}

ProcessResult T9Processor::HandleApostropheKey() {
    // 直接 ' 键：与 HandleSeparatorKey 共用纯分隔符逻辑
    T9_SCOPED_TIMER_TAG("T9Processor", "HandleApostropheKey");
    T9_PERF_SCOPED_TIMER("[T9] HandleApostropheKey");

    if (input_buffer_.is_empty()) {
        // 无输入时 ' 无意义 → 消费按键
        T9LOG(">> HandleApostropheKey: empty, consume");
        return kAccepted;
    }

    // 有输入：与 HandleSeparatorKey 逻辑一致
    int new_pos = static_cast<int>(input_buffer_.digit_sequence.length());
    if (!input_buffer_.separator_positions.empty() &&
        input_buffer_.separator_positions.back() == new_pos) {
        T9LOG(">> HandleApostropheKey: separator already at end (pos=%d), consume", new_pos);
        return kAccepted;
    }

    input_buffer_.separator_positions.push_back(new_pos);
    undo_model_.SeparatorPressed(new_pos);  // 段模型双写（kSeparator op，回退按位置删除）
    // 锁定左侧面板为第一个分隔符前的数字段
    separator_consumed_digits_ = input_buffer_.digit_sequence.substr(
        0, input_buffer_.separator_position());
    left_column_locked_ = true;
    SendToRime();

    T9LOG(">> HandleApostropheKey: set separator at pos %d, sepDigits='%s', locked=1",
          input_buffer_.separator_position(),
          separator_consumed_digits_.value().c_str());
    LogPreeditState();
    return kAccepted;
}

ProcessResult T9Processor::HandleBackspace() {
    T9_SCOPED_TIMER_TAG("T9Processor", "HandleBackspace");
    T9_PERF_SCOPED_TIMER("[T9] HandleBackspace");

    // ── 段模型回退（两阶段状态机：段撤销优先 + 位置删除）──
    // 段模型为回退唯一真相源：Backspace() 统一处理段撤销（LC/RC）、数字删除、
    // 分词键删除（作为位置元素，位置从后往前，设计文档 §5/§7）。
    // 旧 P0（末尾分隔符清除）移除：段模型位置删除天然覆盖（"5'" 删 '，
    // "5'4" 删 '4' 保留 '，位置逻辑决定）。
    bool handled = undo_model_.Backspace();
    // 纯字母输入（整句拂动）选掉的一段：剩下的删光后再退格，把这段的字母还回来。
    if (!handled && UndoLetterCommit()) {
        LogPreeditState();
        return kAccepted;
    }
    if (handled) {
        // 撤销 commit 操作计数累加，供 Kotlin 同步 t9PartialCommitTexts
        const int undone = undo_model_.ConsumeUndoneCommitCount();
        undone_right_commit_count_ += undone;
        for (int i = 0; i < undone; ++i) undo_model_.PopLastCommitCapture();
        if (undone > 0) pending_fullcommit_capture_.reset();
        input_buffer_ = undo_model_.ToBuffer();
        DeriveStateMachineFromUndoModel();
        // 分隔符删空后解锁左侧面板（分词键锁定状态）
        if (input_buffer_.separator_positions.empty()) {
            left_column_locked_ = false;
            separator_consumed_digits_.reset();
        }
        SendToRime();
    }

    LogPreeditState();
    return handled ? kAccepted : kNoop;
}

// ════════════════════════════════════════
// SelectPinyinDirect — LeftChoice 子流程（设计稿 §5.2）
// ════════════════════════════════════════

void T9Processor::SelectPinyinDirect(const std::string& pinyin, int digit_length) {
    // 英文/词级预测方案（kNone）：左侧无音节候选，左选点击是无效操作。
    // 防御性 no-op——UI 在 kNone 时本就不渲染左栏候选，此处兜底防旧状态误触。
    if (left_panel_mode_ == t9_panel_state::LeftPanelMode::kNone) {
        T9LOG("SelectPinyinDirect: left panel disabled (word-based schema), ignore '%s'",
              pinyin.c_str());
        return;
    }
    if (digit_length <= 0 || pinyin.empty()) {
        T9LOG("SelectPinyinDirect: invalid args pinyin='%s' len=%d",
              pinyin.c_str(), digit_length);
        return;
    }
    SyllableOption option(pinyin, digit_length);

    // SELECTION 态 + 无未分配数字 → 替换
    if (state_machine_.is_selection() && input_buffer_.unassigned().empty()) {
        HandleSelectionReplacementChoice(option);
        return;
    }
    HandleLeftSelectChoice(option);
}

void T9Processor::HandleLeftSelectChoice(const SyllableOption& option) {
    // 对应 Kotlin handleLeftSelectChoice
    if (option.digit_length > static_cast<int>(input_buffer_.unassigned().length())) {
        T9LOG("HandleLeftSelectChoice: digit_length %d > unassigned %zu",
              option.digit_length, input_buffer_.unassigned().length());
        return;
    }

    std::string consumed_digits;
    std::string confirmed_pinyin = input_buffer_.selected_pinyin();

    if (left_column_locked_) {
        last_choice_consumed_digits_ = separator_consumed_digits_;
        separator_consumed_digits_.reset();
        if (!input_buffer_.selections.empty()) {
            // 分词键确认拼音后替换
            input_buffer_ = input_buffer_.ReplaceLastSelection(option.pinyin, option.digit_length);
            undo_model_.ReplaceLastSelection(option);  // 段模型双写：替换最后段
        } else {
            // 分词键未确认拼音后首次选字
            // 使用 AddSelection 正常消费 digit（不剥离 digit_seq），保证 backspace undo 可恢复完整序列
            input_buffer_ = input_buffer_.AddSelection(option.pinyin, option.digit_length);
            undo_model_.LeftChoice(option);  // 段模型双写：新增段
        }
        left_column_locked_ = false;
        // digit_seq 保持完整（不再剥离），consumed_count 由 AddSelection 正确追踪
        EnterSelection(option, last_choice_consumed_digits_.value_or(""), "");
    } else {
        // 从 INPUT 态首次选字
        consumed_digits = input_buffer_.unassigned().substr(0, option.digit_length);
        last_choice_consumed_digits_ = consumed_digits;
        separator_consumed_digits_.reset();
        input_buffer_ = input_buffer_.AddSelection(option.pinyin, option.digit_length);
        undo_model_.LeftChoice(option);  // 段模型双写：新增段
        EnterSelection(option, consumed_digits, confirmed_pinyin);
    }

    left_column_locked_ = false;
    input_buffer_.separator_positions.clear();  // 左选后清除分隔符
    last_rime_input_.clear();
    SendToRime();
    T9LOG("HandleLeftSelectChoice: '%s'(%d), buf='%s'",
          option.pinyin.c_str(), option.digit_length,
          input_buffer_.ToBufferString().c_str());
}

void T9Processor::HandleSelectionReplacementChoice(const SyllableOption& option) {
    // 对应 Kotlin handleSelectionReplacementChoice
    if (!state_machine_.is_selection() || !state_machine_.selected_option().has_value()) {
        return;
    }
    std::string candidate_digits = state_machine_.selection_candidate_digits().value_or("");
    if (option.digit_length > static_cast<int>(candidate_digits.length())) {
        T9LOG("HandleSelectionReplacement: digit_length %d > candidate %zu",
              option.digit_length, candidate_digits.length());
        return;
    }

    auto prev_opt = state_machine_.selected_option();

    std::string new_consumed = candidate_digits.substr(0, option.digit_length);
    std::string remaining = candidate_digits.substr(option.digit_length);
    std::string confirmed_prefix = input_buffer_.selected_pinyin();
    if (prev_opt.has_value()) {
        size_t plen = prev_opt->pinyin.length();
        if (confirmed_prefix.length() >= plen) {
            confirmed_prefix = confirmed_prefix.substr(0, confirmed_prefix.length() - plen);
        }
    }

    if (!input_buffer_.selections.empty()) {
        input_buffer_ = input_buffer_.ReplaceLastSelection(option.pinyin, option.digit_length);
    } else {
        input_buffer_ = input_buffer_.AddSelection(option.pinyin, option.digit_length);
    }
    if (!state_machine_.selection_history().empty()) {
        state_machine_.RemoveLastSelectionHistoryEntry();
    }
    EnterSelection(option, new_consumed, confirmed_prefix);

    undo_model_.ReplaceLastSelection(option);  // 段模型双写：替换最后段
    if (!remaining.empty()) {
        last_choice_consumed_digits_ = new_consumed;
    }
    input_buffer_.separator_positions.clear();  // 替换选择后清除分隔符
    last_rime_input_.clear();
    SendToRime();
    T9LOG("HandleSelectionReplacement: '%s'(%d), buf='%s'",
          option.pinyin.c_str(), option.digit_length,
          input_buffer_.ToBufferString().c_str());
}

// ════════════════════════════════════════
// SelectCandidate — 右侧候选选词（委托给 T9RightCommitHandler）
// ════════════════════════════════════════

bool T9Processor::SelectCandidate(const std::string& candidate_pinyin,
                                   const std::string& candidate_text,
                                   int candidate_text_length) {
    if (candidate_pinyin.empty()) {
        // 表情按它对应的那个词的读音用掉数字，剩下的接着选。
        if (const auto source = PartialSource(candidate_text)) {
            const int length = static_cast<int>(std::count_if(source->text.begin(), source->text.end(),
                [](char c) { return (static_cast<unsigned char>(c) & 0xC0) != 0x80; }));
            return ChooseWord(source->reading, source->text, length, source->text == candidate_text);
        }
    }
    return ChooseWord(ReadingOf(candidate_pinyin, candidate_text), candidate_text, candidate_text_length, true);
}

std::string T9Processor::ReadingOf(const std::string& shown, const std::string& text) const {
    static const std::unordered_set<std::string> kSyllables(T9PinyinMap::PinyinList().begin(),
                                                            T9PinyinMap::PinyinList().end());
    const auto spells = [&text](const std::string& comment) {
        const auto syllables = ParseSyllables(NormalizePinyinComment(comment));
        return !syllables.empty() &&
            static_cast<int64_t>(syllables.size()) == std::count_if(text.begin(), text.end(),
                [](char c) { return (static_cast<unsigned char>(c) & 0xC0) != 0x80; }) &&
            std::all_of(syllables.begin(), syllables.end(),
                [](const std::string& s) { return kSyllables.count(s) > 0; });
    };
    if (text.empty() || spells(shown)) return shown;
    for (const auto& entry : phrase_code_cache_)
        if (entry.text == text && spells(entry.comment)) return entry.comment;
    return shown;
}

std::optional<T9Processor::SourceWord> T9Processor::PartialSource(const std::string& candidate_text) const {
    const auto* ctx = engine_->context();
    if (!ctx || candidate_text.empty()) return std::nullopt;
    const std::string& input = ctx->input();
    for (const auto& seg : ctx->composition()) {
        if (!seg.menu) continue;
        // 只看已经列出来的候选，点得到的都在里面（同 QueryRimeConsumedDigits）。
        const size_t n = seg.menu->candidate_count();
        for (size_t i = 0; i < n; ++i) {
            const auto cand = seg.menu->GetCandidateAt(i);
            if (!cand || cand->text() != candidate_text || !cand->comment().empty()) continue;
            if (cand->end() >= input.size() ||
                input.find_first_not_of("' ", cand->end()) == std::string::npos) return std::nullopt;
            const auto word = Candidate::GetGenuineCandidate(cand);
            // 左栏选过音节时靠读音算用掉几位；没有读音就算不出，照旧整段上屏。
            const std::string reading = ReadingOf(word->comment(), word->text());
            if (reading.empty() && !input_buffer_.selections.empty()) return std::nullopt;
            return SourceWord{reading, word->text()};
        }
    }
    return std::nullopt;
}

bool T9Processor::ChooseWord(const std::string& candidate_pinyin,
                             const std::string& candidate_text,
                             int candidate_text_length, bool learn) {
    // ── 诊断日志：入口状态 ──
    T9_SCOPED_TIMER_TAG("T9Processor", "SelectCandidate");
    T9_PERF_SCOPED_TIMER("[T9] SelectCandidate");
    T9LOG(">> SelectCandidate ENTRY: pinyin='%s', text='%s', textLen=%d",
          candidate_pinyin.c_str(), candidate_text.c_str(), candidate_text_length);
    T9LOG(">>   buf: digitSeq='%s', selCount=%zu, consumedCount=%d, unassigned='%s'",
          input_buffer_.digit_sequence.c_str(),
          input_buffer_.selections.size(),
          input_buffer_.consumed_count,
          input_buffer_.unassigned().c_str());
    T9LOG(">>   selPinyin='%s', state=%d, leftLocked=%d",
          input_buffer_.selected_pinyin().c_str(),
          static_cast<int>(state_machine_.state()),
          left_column_locked_ ? 1 : 0);
    if (!input_buffer_.selections.empty()) {
        for (size_t i = 0; i < input_buffer_.selections.size(); ++i) {
            T9LOG(">>   sel[%zu]: '%s'(%d)",
                  i, input_buffer_.selections[i].pinyin.c_str(),
                  input_buffer_.selections[i].digit_length);
        }
    }
    T9LOG(">>   sepConsumed='%s', lastChoiceConsumed='%s'",
          separator_consumed_digits_.has_value() ? separator_consumed_digits_->c_str() : "(null)",
          last_choice_consumed_digits_.has_value() ? last_choice_consumed_digits_->c_str() : "(null)");

    if (input_buffer_.is_empty()) {
        // 整句拂动：字母直接在 RIME input 里，选第一段不能当整句上屏（用户 11-03）。
        if (auto letters = SelectLetterCandidate(candidate_pinyin, candidate_text)) return *letters;
        T9LOG(">> SelectCandidate: buffer empty → return true");
        return true;
    }

    // 全简拼无候选注释 → enterLike 提交
    if (candidate_pinyin.empty() &&
        !state_machine_.selection_history().empty() &&
        std::all_of(state_machine_.selection_history().begin(),
                     state_machine_.selection_history().end(),
                     [](const SyllableOption& o) { return o.digit_length == 1; })) {
        T9LOG(">> SelectCandidate: all-abbrev no comment → EnterIdle");
        EnterIdle();
        return true;
    }

    T9RightCommitHandler::Context ctx;
    BuildHandlerContext(ctx);

    // 方案 A：优先用 RIME 候选 end 换算的消费位数（精确反映 schema 派生编码
    // 的匹配范围），无法确定时用 -1 fallback 到现有 AlignWithBuffer 算法。
    // 顺带捕获候选真实数据（Phrase 文本 + 音节码，含声调真相）供调频使用。
    T9CommitCapture captured;
    // 识别候选是否为 T9 用户词：其 input_digits 与当前 unassigned 完全一致，
    // 右选应全量消费（避免音节对齐不匹配导致 partial commit）。
    bool is_t9_user = false;
    size_t candidate_end = 0;
    int rime_consumed =
        QueryRimeConsumedDigits(candidate_pinyin, candidate_text, &captured,
                                &is_t9_user, &candidate_end);
    CaptureFromReading(candidate_pinyin, candidate_text, &captured);
    if (!learn) captured = {};
    if (rime_consumed >= 0 && !input_buffer_.selections.empty()) {
        // 双拼九键：选中段在 RIME input 里是双拼键位（一个字母一个键），按段换算成键数，
        // 只选了前半段的候选（选 gua、hao 后选「挂」）不能算成全消费。对不上时照旧。
        const int keys = double_pinyin_
            ? T9RightCommitHandler::DoublePinyinConsumedKeys(
                  input_buffer_, engine_->context()->input(), candidate_end)
            : -1;
        ctx.double_pinyin = keys >= 0;
        if (keys >= 0) {
            rime_consumed = keys;
        } else {
            // 左选场景时 RIME input 含左选拼音前缀，需加 consumed_count 得到总消费位数。
            rime_consumed += input_buffer_.consumed_count;
        }
    }
    T9LOG(">> SelectCandidate: rimeConsumedDigits=%d (consumed=%d, isT9User=%d, hasSels=%d)",
          rime_consumed, input_buffer_.consumed_count, is_t9_user ? 1 : 0,
          !input_buffer_.selections.empty() ? 1 : 0);
    // One capture per selected segment, even when its code is unavailable, so undo
    // always removes the matching selection. Missing codes must not be guessed.
    MarkChangedFromOffered(&captured);
    undo_model_.PushCommitCapture(captured);
    pending_fullcommit_capture_.reset();
    bool complete_capture = true;
    for (const auto& capture : undo_model_.commit_captures()) {
        if (!capture.valid()) complete_capture = false;
    }
    if (complete_capture) pending_fullcommit_capture_ = undo_model_.commit_captures();

    // 构建召回索引：剩余数字序列 + 左选标记（场景 C）或纯左选（场景 D）。
    const std::string digit_seq_before_commit = input_buffer_.digit_sequence;
    const std::string unassigned = input_buffer_.unassigned();
    std::string left_select_key = unassigned;
    const bool is_first_select = last_commit_digit_sequence_.empty();
    if (is_first_select && !input_buffer_.selections.empty()) {
        if (!unassigned.empty())
            left_select_key += ":";
        for (const auto& sel : input_buffer_.selections)
            left_select_key += sel.pinyin;
    }
    T9LOG(">> SelectCandidate: buf.digitSeq='%s', unassigned='%s', left_select_key='%s', selections=%zu, is_first=%d",
          digit_seq_before_commit.c_str(),
          unassigned.c_str(),
          left_select_key.c_str(),
          input_buffer_.selections.size(),
          is_first_select ? 1 : 0);

    bool full_commit = right_commit_handler_.HandleRightCommit(
        ctx, candidate_pinyin, candidate_text_length, rime_consumed, is_t9_user);

    // 必须先把 handler 消费结果回写 input_buffer_（consumed/unassigned 更新）。
    ApplyHandlerContext(ctx);

    // 记录召回索引，供 MemorizeEntry 写入用户词典。
    // partial commit 时如果 left_select_key 比已保存的短，保留之前的值不覆盖。
    if (!last_commit_digit_sequence_.empty() &&
        left_select_key.length() < last_commit_digit_sequence_.length()) {
        // 被 partial commit 截断，不覆盖
    } else {
        last_commit_digit_sequence_ = left_select_key;
    }
    T9LOG(">> SelectCandidate: last_commit_digit_sequence_='%s' (left_select_key='%s', full=%d)",
          last_commit_digit_sequence_.c_str(),
          left_select_key.c_str(), full_commit ? 1 : 0);

    // ── 诊断日志：出口状态 ──
    T9LOG(">> SelectCandidate EXIT: full_commit=%d", full_commit ? 1 : 0);
    T9LOG(">>   newBuf: digitSeq='%s', selCount=%zu, consumedCount=%d, unassigned='%s'",
          input_buffer_.digit_sequence.c_str(),
          input_buffer_.selections.size(),
          input_buffer_.consumed_count,
          input_buffer_.unassigned().c_str());
    T9LOG(">>   newBuf.selPinyin='%s', toBufferString='%s', state=%d",
          input_buffer_.selected_pinyin().c_str(),
          input_buffer_.ToBufferString().c_str(),
          static_cast<int>(state_machine_.state()));

    return full_commit;
}

// ════════════════════════════════════════
// MemorizeEntry / ForgetEntry — 用户词典调频（Kotlin 上屏路径为唯一真相源）
// ════════════════════════════════════════
// pinyin 拆音节转原生 Code（key 由 RIME 生成，避免手拼字符串依赖内部格式）；
// 撤销段时 Kotlin 调 ForgetEntry（commits=-1）回滚。

bool T9Processor::BuildEntryForPinyin(const std::string& text,
                                      const std::string& pinyin,
                                      DictEntry* entry) {
    if (!entry || text.empty() || pinyin.empty())
        return false;
    // 惰性构建 音节→SyllableId 映射（与 UserDictionary 的 RecruitEntry 一致：
    // GetSyllabary 返回按 id 排序的音节集合，遍历顺序即 id）。
    if (syllabary_map_.empty() && dict_ && dict_->primary_table()) {
        Syllabary syllabary;
        if (dict_->primary_table()->GetSyllabary(&syllabary)) {
            SyllableId sid = 0;
            for (const auto& s : syllabary)
                syllabary_map_[s] = sid++;
        }
    }
    if (syllabary_map_.empty())
        return false;
    auto syllables = ParseSyllables(pinyin);
    if (syllables.empty())
        return false;
    Code code;
    for (const auto& syl : syllables) {
        // 声调保真：无声调音节（如调频拼音 "ji"）优先选带声调变体（jī/jí/jǐ/jì），
        // 避免命中词库轻声音节（簸箕 ji）导致调频码丢声调（tone_display 失效）。
        if (!HasTone(syl)) {
            EnsureTonedSyllableMap();
            auto toned = toned_syllable_map_.find(syl);
            if (toned != toned_syllable_map_.end()) {
                code.push_back(toned->second);
                continue;
            }
        }
        auto it = syllabary_map_.find(syl);
        if (it == syllabary_map_.end()) {
            // 带声调词典（如带声调方案 běn）与无声调调频拼音（ben）格式差异：
            // 表音节精确匹配失败时，借方案 Prism 解析（含 xlit 声调消除）。
            auto prism_id = ResolveSyllableViaPrism(syl);
            if (!prism_id) {
                T9LOG(">> BuildEntryForPinyin: syllable '%s' not resolvable, skip",
                      syl.c_str());
                return false;  // 音节不在词典（如英文/符号），放弃调频
            }
            code.push_back(*prism_id);
            continue;
        }
        code.push_back(it->second);
    }
    entry->text = text;
    entry->code = code;
    return true;
}

void T9Processor::CaptureFromReading(const std::optional<std::string>& candidate_pinyin,
                                     const std::string& candidate_text, T9CommitCapture* capture) {
    if (!capture || capture->valid() || candidate_text.empty() || !candidate_pinyin) return;
    size_t chars = 0;
    for (size_t i = 0; i < candidate_text.size();) {
        const unsigned char lead = static_cast<unsigned char>(candidate_text[i]);
        const size_t len = lead < 0x80 ? 1 : lead < 0xE0 ? 2 : lead < 0xF0 ? 3 : 4;
        if (len < 3 || i + len > candidate_text.size()) return;  // 汉字都在三、四字节区
        uint32_t cp = len == 3 ? (lead & 0x0F) : (lead & 0x07);
        for (size_t k = 1; k < len; ++k) cp = (cp << 6) | (static_cast<unsigned char>(candidate_text[i + k]) & 0x3F);
        if (!((cp >= 0x3400 && cp <= 0x9FFF) || (cp >= 0x20000 && cp <= 0x323AF))) return;
        ++chars;
        i += len;
    }
    const std::string reading = NormalizePinyinComment(*candidate_pinyin);
    if (ParseSyllables(reading).size() != chars) return;
    DictEntry entry;
    if (!BuildEntryForPinyin(candidate_text, reading, &entry) || entry.code.size() != chars) return;
    *capture = {candidate_text, T9SyllableCode(entry.code.begin(), entry.code.end()), ""};
}

std::optional<SyllableId> T9Processor::ResolveSyllableViaPrism(
    const std::string& syllable) {
    if (!dict_ || !dict_->prism())
        return std::nullopt;
    // 用与查询侧一致的 Syllabifier 建图：Prism 内含方案 speller algebra
    // （带声调方案的 xlit 声调消除、补丁注入的简拼派生），是"拼写→音节"的权威映射。
    // 例：ben → běn 的 SyllableId；ji → 所有带调/轻声音节的任一命中。
    Syllabifier syllabifier(" '");
    SyllableGraph graph;
    if (syllabifier.BuildSyllableGraph(syllable, *dict_->prism(), &graph) <= 0)
        return std::nullopt;
    // 只接受覆盖整个输入的单音节（graph.edges[start][end] 的 SpellingMap）。
    // 多音字（如 xiang 匹配 xiāng/xiáng/xiǎng/xiàng）取任一命中即可：
    // userdb 查询按输入音节图遍历所有声调路径（见 UserDictionary::DfsLookup），
    // 存储任一有效变体都能被对应输入的查询路径命中（声调不影响数字码）。
    auto start_it = graph.edges.find(0);
    if (start_it == graph.edges.end())
        return std::nullopt;
    auto end_it = start_it->second.find(syllable.size());
    if (end_it == start_it->second.end() || end_it->second.empty())
        return std::nullopt;
    return end_it->second.begin()->first;
}

bool T9Processor::HasTone(const std::string& syllable) {
    // 声调字符（ā é ǐ 等）均为 UTF-8 多字节；出现非 ASCII 字节即带声调。
    for (unsigned char c : syllable) {
        if (c >= 0x80) return true;
    }
    return false;
}

void T9Processor::EnsureTonedSyllableMap() {
    // 惰性构建 无声调拼写 → 带声调音节 映射（如 "ji" → jī 系任一，
    // "ben" → běn），供 BuildEntryForPinyin 声调保真选择，避免命中轻声音节。
    if (!toned_syllable_map_.empty() || syllabary_map_.empty())
        return;
    for (const auto& [s, id] : syllabary_map_) {
        if (!HasTone(s)) continue;  // 跳过轻声音节（全 ASCII）
        std::string norm = NormalizePinyinComment(s);
        if (!norm.empty() && !toned_syllable_map_.count(norm)) {
            toned_syllable_map_[norm] = id;  // 每个拼写取首个带调变体
        }
    }
}

void T9Processor::CachePhraseCode(const std::string& text,
                                  const std::string& comment,
                                  const Code& code) {
    phrase_code_cache_.push_back(
        PhraseCodeEntry{text, comment, T9SyllableCode(code.begin(), code.end())});
}

void T9Processor::ClearPhraseCodeCache() {
    phrase_code_cache_.clear();
}

T9SyllableCode T9Processor::FindPhraseCode(
    const std::string& text,
    const std::string& normalized_comment) const {
    for (const auto& e : phrase_code_cache_) {
        if (e.text == text &&
            NormalizePinyinComment(e.comment) == normalized_comment) {
            return e.code;
        }
    }
    return {};
}

// 无痕（用户开关或敏感输入框）：不写用户词典；撤销与捕获清理照常进行，只是跳过落盘。
static bool IncognitoActive(Engine* engine) {
    return engine && engine->context() && engine->context()->get_option("_cyime_incognito");
}

bool T9Processor::WriteDictEntry(const std::string& text,
                                 const Code& code,
                                 int commits) {
    if (IncognitoActive(engine_)) return true;
    if (!user_dict_ || !user_dict_->loaded() || user_dict_->readonly())
        return false;
    if (text.empty() || code.empty())
        return false;
    DictEntry entry;
    entry.text = text;
    entry.code = code;
    // 刷新 tick：与主翻译器的 UserDictionary 共享 db（db_pool_），
    // 但各实例独立缓存 tick_，写前同步防 tick 倒退（UpdateEntry 依赖 tick 计算权重）。
    user_dict_->Load();
    const char* op = commits > 0 ? "Memorize" : "Forget";
    if (user_dict_->UpdateEntry(entry, commits)) {
        if (commits > 0) cyime::LearnGivenName(user_dict_.get(), entry);
        T9LOG(">> %sEntry OK: '%s'", op, text.c_str());
        // learned_evidence.h, 5.: the word was chosen for these keys, so every other learned word the same keys
        // spell (9443: 资格 beside 一个, another reading altogether) gives way by one choice. Full pinyin only: the
        // keys of a syllable are the digits of its letters.
        std::string spelled, keys;
        if (commits > 0 && full_pinyin_ && user_dict_->SpellCode(code, &spelled)) {
            for (char c : spelled) {
                if (c == ' ') continue;
                if (c < 'a' || c > 'z') { keys.clear(); break; }
                keys += "22233344455566677778889999"[c - 'a'];
            }
            if (!keys.empty()) user_dict_->YieldOthers(keys, " '", text, 1.0);
        }
        return true;
    }
    T9LOG(">> %sEntry FAIL: '%s'", op, text.c_str());
    return false;
}

bool T9Processor::UpdateDictEntry(const std::string& text,
                                  const std::string& pinyin,
                                  int commits) {
    if (text.empty() || pinyin.empty())
        return false;
    T9LOG(">> UpdateDictEntry: FALLBACK text='%s' pinyin='%s'", text.c_str(), pinyin.c_str());
    DictEntry entry;
    if (!BuildEntryForPinyin(text, pinyin, &entry))
        return false;
    return WriteDictEntry(text, entry.code, commits);
}

static const char* kDigitOfLetter = "22233344455566677778889999";

void T9Processor::AdoptLetterInput() {
    Context* ctx = engine_->context();
    if (!ctx || pending_action_ != RimePendingAction::kNone) return;
    const std::string input = ctx->input();
    if (input.empty()) return;
    const auto is_delimiter = [this](char c) { return c == manual_delimiter_ || c == '\'' || c == ' '; };
    // 只接纯小写字母（和分隔符）：别的输入（如数字、大写、符号）保持原样。
    for (char c : input) {
        if (!(c >= 'a' && c <= 'z') && !is_delimiter(c)) return;
    }
    state_machine_.EnterInput();
    original_digit_sequence_.clear();
    for (char c : input) {
        const int pos = static_cast<int>(input_buffer_.digit_sequence.size());
        if (is_delimiter(c)) {
            if (pos == 0 || (!input_buffer_.separator_positions.empty() &&
                             input_buffer_.separator_positions.back() == pos)) continue;
            input_buffer_.separator_positions.push_back(pos);
            undo_model_.SeparatorPressed(pos);
            continue;
        }
        const char digit = kDigitOfLetter[c - 'a'];
        undo_model_.DigitPressed(digit);
        input_buffer_ = input_buffer_.AddDigit(digit);
        if (KeepsLetterConstraint(pos, c)) letter_constraints_[pos] = c;
        original_digit_sequence_ += digit;
    }
    if (input_buffer_.has_separator()) {
        separator_consumed_digits_ = input_buffer_.digit_sequence.substr(0, input_buffer_.separator_position());
        left_column_locked_ = true;
    }
    T9LOG(">> AdoptLetterInput: '%s' → digits '%s'", input.c_str(), input_buffer_.digit_sequence.c_str());
}

// 全拼里 i、u、v 不能开头一个音节。拂动出的这三个字母落在开头（或分词符后面）时记成约束，候选就一个不剩，
// 输入框只显示英文候选的字母（如 HK），拂出的字母看不见，还要多按一下删除（11-11 平板复现：
// ghi 右拂出 i 再按 jkl、mno）。这时只当按了所在的数字键，不记约束。双拼九键里 i、u、v 是声母，照记。
bool T9Processor::KeepsLetterConstraint(int pos, char letter) const {
    if (!full_pinyin_ || (letter != 'i' && letter != 'u' && letter != 'v')) return true;
    const bool syllable_start = pos == 0 ||
        std::find(input_buffer_.separator_positions.begin(), input_buffer_.separator_positions.end(), pos) !=
            input_buffer_.separator_positions.end();
    return !syllable_start;
}

bool T9Processor::FixLetter(char letter) {
    if (letter >= 'A' && letter <= 'Z') letter = static_cast<char>(letter - 'A' + 'a');
    if (letter < 'a' || letter > 'z') return false;
    if (input_buffer_.is_empty() || state_machine_.is_idle()) return false;
    const char digit = kDigitOfLetter[letter - 'a'];
    HandleDigitKey(digit);
    const int pos = static_cast<int>(input_buffer_.digit_sequence.size()) - 1;
    if (KeepsLetterConstraint(pos, letter)) letter_constraints_[pos] = letter;
    T9LOG(">> FixLetter: '%c' as digit %c at %zu", letter, digit, input_buffer_.digit_sequence.size() - 1);
    return true;
}

std::optional<bool> T9Processor::SelectLetterCandidate(const std::string& candidate_pinyin,
                                                       const std::string& candidate_text) {
    Context* ctx = engine_->context();
    const std::string input = ctx ? ctx->input() : std::string();
    if (input.empty()) return std::nullopt;
    // 只管全是字母（和分隔符）的输入；数字串由右选三层算法处理。
    for (char c : input) {
        if (c >= '0' && c <= '9') return std::nullopt;
    }
    T9CommitCapture captured;
    size_t end = 0;
    if (QueryRimeConsumedDigits(candidate_pinyin, candidate_text, &captured, nullptr, &end) < 0)
        return std::nullopt;
    CaptureFromReading(candidate_pinyin, candidate_text, &captured);
    size_t rest = std::min(end, input.size());
    size_t code_end = rest;
    while (rest < input.size() && (input[rest] == manual_delimiter_ || input[rest] == ' ' || input[rest] == '\''))
        ++rest;
    // 每段一条调频捕获，整句选完后和数字串一样整句记忆（MemorizeEntry）。
    MarkChangedFromOffered(&captured);
    undo_model_.PushCommitCapture(captured);
    pending_fullcommit_capture_.reset();
    if (rest >= input.size()) {
        bool complete = true;
        for (const auto& capture : undo_model_.commit_captures()) {
            if (!capture.valid()) complete = false;
        }
        if (complete) pending_fullcommit_capture_ = undo_model_.commit_captures();
        T9LOG(">> SelectLetterCandidate: '%s' covers the rest of '%s' → full", candidate_text.c_str(), input.c_str());
        return true;
    }
    letter_commits_.push_back(input.substr(0, code_end));
    last_rime_input_.clear();
    pending_input_ = input.substr(rest);
    pending_action_ = RimePendingAction::kSetInput;
    T9LOG(">> SelectLetterCandidate: '%s' takes '%s', remaining '%s'",
          candidate_text.c_str(), letter_commits_.back().c_str(), pending_input_.c_str());
    return false;
}

bool T9Processor::UndoLetterCommit() {
    if (letter_commits_.empty() || !input_buffer_.is_empty()) return false;
    Context* ctx = engine_->context();
    if (!ctx || !ctx->input().empty() || pending_action_ != RimePendingAction::kNone) return false;
    pending_input_ = std::move(letter_commits_.back());
    letter_commits_.pop_back();
    undo_model_.PopLastCommitCapture();
    pending_fullcommit_capture_.reset();
    ++undone_right_commit_count_;
    last_rime_input_.clear();
    pending_action_ = RimePendingAction::kSetInput;
    T9LOG(">> UndoLetterCommit: restore '%s'", pending_input_.c_str());
    return true;
}

bool T9Processor::MatchesLetterConstraints(size_t rime_start, size_t rime_end, const std::string& comment) const {
    if (letter_constraints_.empty() || comment.empty()) return true;
    // 候选覆盖的是 RIME input 里的未分配数字段；其前面的字符（已选拼音字母、分隔符）不算。
    const std::string rime_input = engine_->context()->input();
    const std::string unassigned = input_buffer_.unassigned();
    const int unassigned_offset = static_cast<int>(input_buffer_.digit_sequence.size() - unassigned.size());
    int digits_before = 0;
    bool in_unassigned = false;
    for (size_t i = 0; i < rime_start && i < rime_input.size(); ++i) {
        if (rime_input[i] >= '0' && rime_input[i] <= '9') { ++digits_before; in_unassigned = true; }
        else if (rime_input[i] != '\'' && rime_input[i] != ' ' && in_unassigned) return true;  // 不覆盖数字段，放行
    }
    if (rime_start < rime_input.size() && !(rime_input[rime_start] >= '0' && rime_input[rime_start] <= '9')) return true;
    if (double_pinyin_) {
        int covered = 0;
        for (size_t i = rime_start; i < rime_end && i < rime_input.size(); ++i)
            if (rime_input[i] >= '0' && rime_input[i] <= '9') ++covered;
        return MatchesDoublePinyinConstraints(unassigned_offset + digits_before, covered, comment);
    }
    // 注释写的是整个读音，简拼的字只占一个键（6687455 出「谋起来了 mou qi lai le」，来、了各按一个 5）。
    // 以前按注释第 j 个字母对第 j 个键，第 7 个键对上 lai 的 a，拂出的 l 就把这类候选全拦掉，
    // 只剩分词前那截短候选，后面打什么都不变（11-18 手机复现）。改成按音节对齐：每个字占整个读音、
    // 只占声母（zh ch sh 可占两个），最后一个字还可以只打了开头；有一种占法让拂出的字母都对上就留下。
    {
        int first = unassigned_offset + digits_before;
        int covered = 0;
        for (size_t i = rime_start; i < rime_end && i < rime_input.size(); ++i)
            if (rime_input[i] >= '0' && rime_input[i] <= '9') ++covered;
        std::vector<std::string> syllables(1);
        for (char c : comment) {
            if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
            if (c >= 'a' && c <= 'z') syllables.back() += c;
            else if (!syllables.back().empty()) syllables.emplace_back();
        }
        if (syllables.back().empty()) syllables.pop_back();
        auto align = [&](bool check) {
            std::vector<char> reach(covered + 1, 0);
            reach[0] = 1;
            for (size_t s = 0; s < syllables.size(); ++s) {
                const std::string& reading = syllables[s];
                const int len = static_cast<int>(reading.size());
                const bool last = s + 1 == syllables.size();
                const bool retroflex = len >= 2 && reading[1] == 'h' &&
                    (reading[0] == 'z' || reading[0] == 'c' || reading[0] == 's');
                std::vector<char> next(covered + 1, 0);
                for (int p = 0; p <= covered; ++p) {
                    if (!reach[p]) continue;
                    for (int k = 1; k <= len && p + k <= covered; ++k) {
                        if (!(k == len || k == 1 || (k == 2 && retroflex) || last)) continue;
                        bool ok = true;
                        for (int t = 0; ok && check && t < k; ++t) {
                            const auto it = letter_constraints_.find(first + p + t);
                            ok = it == letter_constraints_.end() || it->second == reading[t];
                        }
                        if (ok) next[p + k] = 1;
                    }
                }
                reach.swap(next);
            }
            return reach[covered] != 0;
        };
        // 对不齐的注释（模糊音等读音和键数不一致）照旧按字母逐个对。
        if (covered > 0 && !syllables.empty() && align(false)) return align(true);
    }
    int j = 0;
    for (char c : comment) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
        if (c < 'a' || c > 'z') continue;  // 分隔符、声调等
        const auto it = letter_constraints_.find(unassigned_offset + digits_before + j);
        if (it != letter_constraints_.end() && it->second != c) return false;
        ++j;
    }
    return true;
}

// 读音 → 本方案的双拼键（只要全是字母的两键拼写；数字和半字母半数字的派生是给按键用的）。
const std::vector<std::string>& T9Processor::DoublePinyinCodes(const std::string& syllable) const {
    auto cached = double_pinyin_codes_.find(syllable);
    if (cached != double_pinyin_codes_.end()) return cached->second;
    std::vector<std::string> codes;
    if (double_pinyin_algebra_) {
        Script script;
        script.AddSyllable(syllable);
        double_pinyin_algebra_->Apply(&script);
        for (const auto& entry : script) {
            const std::string& code = entry.first;
            if (code.size() != 2) continue;
            bool letters = true;
            for (char c : code) letters = letters && ((c >= 'a' && c <= 'z') || c == ';');
            if (letters) codes.push_back(code);
        }
    }
    return double_pinyin_codes_.emplace(syllable, std::move(codes)).first->second;
}

// 双拼九键：读音每个字占两个键位，分词键前单个键的字（4' 出好）只占一个，最后一个字可以只打了第一个键；
// 拂动固定的字母要对上这个字的某个双拼键。有一种占法全对上就留下。推不出双拼键（不是方案里的读音）的字不拦。
// 以前一律按每字两键数，分词后的简拼字让后面的键位整体错开，拂出的字母对不上，候选被拦光（11-18）。
bool T9Processor::MatchesDoublePinyinConstraints(int first_pos, int covered, const std::string& comment) const {
    std::vector<std::string> readings(1);
    for (char c : comment) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
        if (c >= 'a' && c <= 'z') readings.back() += c;
        else if (!readings.back().empty()) readings.emplace_back();
    }
    if (readings.back().empty()) readings.pop_back();
    if (readings.empty()) return true;
    // 这个字从 pos 起占 keys 个键时，拂出的字母能不能对上它的某个双拼键。
    auto fits = [&](const std::string& reading, int pos, int keys) -> bool {
        const auto first = letter_constraints_.find(pos);
        const auto second = keys == 2 ? letter_constraints_.find(pos + 1) : letter_constraints_.end();
        const bool has_first = first != letter_constraints_.end();
        const bool has_second = second != letter_constraints_.end();
        if (!has_first && !has_second) return true;
        const auto& codes = DoublePinyinCodes(reading);
        if (codes.empty()) return true;
        for (const auto& code : codes) {
            if ((!has_first || code[0] == first->second) && (!has_second || code[1] == second->second)) return true;
        }
        return false;
    };
    if (covered <= 0) covered = 2 * static_cast<int>(readings.size());
    auto align = [&](bool check) {
        std::vector<char> reach(covered + 1, 0);
        reach[0] = 1;
        const auto& separators = input_buffer_.separator_positions;
        for (size_t r = 0; r < readings.size(); ++r) {
            const bool last = r + 1 == readings.size();
            std::vector<char> next(covered + 1, 0);
            for (int p = 0; p <= covered; ++p) {
                if (!reach[p]) continue;
                for (int keys = 1; keys <= 2 && p + keys <= covered; ++keys) {
                    // 一个键的字只在分词符前（或最后一个字没打完）。
                    if (keys == 1 && !last && std::find(separators.begin(), separators.end(), first_pos + p + 1) == separators.end())
                        continue;
                    if (!check || fits(readings[r], first_pos + p, keys)) next[p + keys] = 1;
                }
            }
            reach.swap(next);
        }
        return reach[covered] != 0;
    };
    if (align(false)) return align(true);
    // 键数对不上（模糊音等）时照旧每字两键。
    for (size_t k = 0; k < readings.size(); ++k)
        if (!fits(readings[k], first_pos + 2 * static_cast<int>(k), 2)) return false;
    return true;
}

bool T9Processor::MemorizeEntry(const std::string& text,
                                const std::string& pinyin) {
    // The captured native code includes the actual pronunciation (and tone).
    // Empty pinyin denotes a selected phrase: it requires the complete captured
    // code. Explicit dictionary imports may supply pinyin to build a new entry.
    auto capture = std::move(pending_fullcommit_capture_);
    pending_fullcommit_capture_.reset();
    undo_model_.ClearCommitCaptures();
    if (capture) {
        std::string captured_text;
        for (const auto& part : *capture) captured_text += part.text;
        if (captured_text != text) return false;
        // Validate the entire accepted commit before any dictionary write.
        for (const auto& part : *capture) {
            if (!part.valid()) return false;
            if (!part.table_code.empty() && (!english_user_dict_ ||
                !english_user_dict_->loaded() || english_user_dict_->readonly())) return false;
        }
        // One commit, so that 「删掉刚打的词不学习」 can take all of it back (UserDictionary::Unlearn).
        const bool one_commit = !IncognitoActive(engine_) && user_dict_ && user_dict_->loaded() &&
            !user_dict_->readonly() && user_dict_->Load() && user_dict_->NewTransaction();
        if (one_commit) user_dict_->NoteCommit(text);
        bool result = true;
        std::string chinese_text;
        Code chinese_code;
        auto flush_chinese = [&] {
            if (chinese_text.empty()) return;
            result = WriteDictEntry(chinese_text, chinese_code, 1) && result;
            chinese_text.clear();
            chinese_code.clear();
        };
        for (const auto& part : *capture) {
            if (part.table_code.empty()) {
                chinese_text += part.text;
                chinese_code.insert(chinese_code.end(), part.code.begin(), part.code.end());
            } else {
                flush_chinese();
                DictEntry entry;
                entry.text = part.text;
                entry.custom_code = part.table_code;
                if (IncognitoActive(engine_)) continue;
                english_user_dict_->Load();
                result = english_user_dict_->UpdateEntry(entry, 1) && result;
            }
        }
        flush_chinese();
        if (one_commit) user_dict_->CommitPendingTransaction();
        if (result) LearnContextOfCommit(*capture);
        return result;
    }
    if (pinyin.empty()) return false;
    DictEntry entry;
    if (!BuildEntryForPinyin(text, pinyin, &entry)) return false;
    // Do not report success by writing to the retired digit dictionary: it has
    // no active recall path and cannot affect subsequent candidate ordering.
    return WriteDictEntry(text, entry.code, 1);
}

// A first candidate taken after a part of the sentence was picked: by hand when the candidate that led for all the
// keys, before anything was picked, had other characters where this text now stands (learned_context.h,
// ChangedFromOffered). The letter layouts: ScriptTranslator::ChangedWhatWasOffered.
void T9Processor::MarkChangedFromOffered(T9CommitCapture* captured) const {
    if (captured->by_hand || !captured->valid() || !captured->table_code.empty()) return;
    const auto& captures = undo_model_.commit_captures();
    size_t first = 0;
    while (first < captures.size() && captures[first].led.empty()) ++first;
    if (first == captures.size()) return;
    std::string taken;
    for (size_t i = first; i < captures.size(); ++i) taken += captures[i].text;
    captured->by_hand = cyime::ChangedFromOffered(captures[first].led, taken, captured->text);
}

// learned_context.h: every Chinese word of the commit is counted after the characters before it, a pick past the
// first candidate 1, a first candidate taken as it stood cyime::kAccepted. A word from the English dictionary is not
// counted; it stands in the text before the next word, where a letter starts the text anew.
void T9Processor::LearnContextOfCommit(const std::vector<T9CommitCapture>& capture) {
    if (!context_learning_ || !user_dict_ || IncognitoActive(engine_)) return;
    std::string before = !commit_before_.empty() && commit_before_[0] == '\x1e'
        ? user_dict_->TypedHere(commit_before_.substr(1)) : std::string(1, cyime::kUnknownBefore);
    std::string text;
    for (const auto& part : capture) {
        if (part.table_code.empty()) {
            const double amount = part.by_hand ? 1.0 : cyime::kAccepted;
            if (part.words.empty()) {
                user_dict_->LearnContext(before, part.text, amount);
            } else {
                std::string at = before;
                for (const auto& word : part.words) {
                    user_dict_->LearnContext(at, word, amount);
                    at += word;
                }
            }
        }
        before += part.text;
        text += part.text;
    }
    user_dict_->EndContextCommit(text);
}

bool T9Processor::ForgetEntry(const std::string& text,
                              const std::string& pinyin) {
    // 撤销段：弹出段模型中最右选捕获的 (text, code)（Kotlin 撤销段时驱动，
    // 与段模型生命周期一致）。text + 音节数双重校验：匹配才用捕获码回滚，
    // 否则回退拼音解析（防止写错 key 而无法真正回滚原调频条目）。
    auto capture = undo_model_.PopLastCommitCapture();
    if (capture) {
        auto pinyin_syllables = ParseSyllables(pinyin);
        if (capture->table_code.empty() && capture->text == text && !pinyin_syllables.empty() &&
            capture->code.size() == pinyin_syllables.size()) {
            // T9SyllableCode → rime::Code（同型互转）
            Code code(capture->code.begin(), capture->code.end());
            return WriteDictEntry(text, code, -1);
        }
    }
    return UpdateDictEntry(text, pinyin, -1);
}

int T9Processor::QueryRimeConsumedDigits(
    const std::optional<std::string>& candidate_pinyin,
    const std::string& candidate_text,
    T9CommitCapture* capture,
    bool* out_is_t9_user,
    size_t* out_end) const {
    // 方案 A：右选消费优先采用 RIME 候选的实际匹配范围。
    // RIME 已通过 schema 的 speller/algebra（含 derive/abbrev 派生规则）
    // 精确计算出候选在输入中的匹配结束位置（Candidate::end()），
    // 其坐标基于 RIME 引擎当前 input 字符串（可能含分隔符）。
    // 换算规则：消费数字位数 = input[0:end) 中数字字符的个数。
    // Table/English candidates can have an empty comment. Their real end position
    // is still authoritative when the displayed text identifies the candidate.
    if ((!candidate_pinyin.has_value() || candidate_pinyin->empty()) && candidate_text.empty()) return -1;
    const std::string requested_comment = candidate_pinyin.value_or("");
    auto* ctx = engine_->context();
    if (!ctx) return -1;
    const std::string& rime_input = ctx->input();
    const auto& comp = ctx->composition();
    const bool match_text = !candidate_text.empty();
    for (const auto& seg : comp) {
        if (!seg.menu) continue;
        // 只遍历已生成的候选（candidate_count()），不调用 Prepare(n) 强制扩展——
        // Prepare 会逐候选触发 Translation::Next() 翻译，右选时若强制 64 个候选
        // 将引入毫秒级延迟。被右选候选必在当前显示页（getComposition 已生成），
        // GetCandidateAt(i) 在 i < candidate_count() 时不会触发 Prepare。
        size_t n = seg.menu->candidate_count();
        for (size_t i = 0; i < n; ++i) {
            auto cand = seg.menu->GetCandidateAt(i);
            auto genuine = Candidate::GetGenuineCandidate(cand);
            if (!genuine) continue;
            // 归一化比较（声调保真）：带声调词库的 genuine comment 可能保留声调
            // （"jì huà"），而 UI comment 经方案 lua 处理为无声调（"ji hua"）。
            // 精确比较会漏匹配 → 调频码捕获失败 → fallback 命中轻声音节。
            // 归一化后两者同为 "jihua"；多音字（yínháng/yínxíng）仍可区分。
            // 注释歧义根治：Kotlin 同时传入候选文本，双条件精确定位用户点选
            // 的候选（如 几股/击鼓 同注释 "ji gu"），避免捕获同注释他词的码。
            // text 为空（兼容/异常兜底）时退化为仅按注释匹配的旧行为。
            bool same = NormalizePinyinComment(genuine->comment()) ==
                NormalizePinyinComment(requested_comment) &&
                (!match_text || genuine->text() == candidate_text);
            // 导入的方案会用 Lua 把候选旁的读音换成辅助码、或者去掉（万象），这时按显示的字和它原来的读音认（#820）。
            if (!same && match_text && cand->text() == candidate_text)
                same = NormalizePinyinComment(ReadingOf(cand->comment(), candidate_text)) ==
                    NormalizePinyinComment(requested_comment);
            if (!same) continue;
            // T9 用户词识别：候选 type=="t9_user"（历史遗留类型，
            // t9_user_translator 已移除后正常候选不会再命中；防御性保留）。
            if (out_is_t9_user) *out_is_t9_user = (genuine->type() == "t9_user");
            // 顺带捕获 Phrase 的真实码（含声调真相），供调频保留声调。
            // Table dictionary codes belong to a different syllabary, never memorize
            // them into the Chinese script user dictionary.
            if (capture && (genuine->type() == "table" || genuine->type() == "user_table")) {
                auto phrase = As<Phrase>(genuine);
                if (phrase && phrase->language() && english_dict_ && english_dict_->loaded() &&
                    phrase->language()->name() == english_dict_->name()) {
                    std::string code = phrase->entry().custom_code;
                    if (code.empty()) {
                        vector<string> syllables;
                        if (english_dict_->Decode(phrase->code(), &syllables))
                            for (const auto& syllable : syllables) code += syllable + " ";
                    }
                    if (!code.empty()) *capture = {phrase->text(), {}, code};
                }
            } else if (capture) {
                if (auto phrase = As<Phrase>(genuine)) {
                    *capture = {phrase->text(), T9SyllableCode(phrase->code().begin(), phrase->code().end()), ""};
                } else {
                    // 候选被 lua filter 链重建（非 Phrase）：从 t9_filter 预存的
                    // Phrase 码缓存兜底（filters 最前阶段候选尚为带调 Phrase）。
                    auto cached = FindPhraseCode(
                        genuine->text(), NormalizePinyinComment(requested_comment));
                    if (!cached.empty()) {
                        *capture = {genuine->text(), cached, ""};
                    }
                }
            }
            if (capture && capture->valid() && capture->table_code.empty()) {
                // learned_context.h: past the first candidate is a choice made by hand; a sentence is counted word
                // by word.
                capture->by_hand = i > 0;
                if (i > 0)
                    if (auto first = Candidate::GetGenuineCandidate(seg.menu->GetCandidateAt(0)))
                        if (first->start() == genuine->start() && first->end() > genuine->end())
                            capture->led = first->text();
                if (auto sentence = As<Sentence>(genuine))
                    for (const auto& word : sentence->components()) capture->words.push_back(word.text);
            }
            size_t end = genuine->end();
            if (out_end) *out_end = end;
            int digits = 0;
            size_t limit = std::min(end, rime_input.size());
            for (size_t k = 0; k < limit; ++k) {
                if (rime_input[k] >= '0' && rime_input[k] <= '9') ++digits;
            }
            T9LOG(">> QueryRimeConsumedDigits: pinyin='%s' end=%zu inputLen=%zu -> digits=%d",
                  requested_comment.c_str(), end, rime_input.size(), digits);
            return digits;
        }
    }
    return -1;
}

void T9Processor::BuildHandlerContext(T9RightCommitHandler::Context& out) {
    // 拷贝当前状态到 handler context
    out.input_buffer = input_buffer_;
    out.state_machine = state_machine_;
    out.undo_model = &undo_model_;  // 段模型同步（SyncRightCommit 差异推导）
    out.left_column_locked = left_column_locked_;
    out.separator_consumed_digits = separator_consumed_digits_;
    out.last_choice_consumed_digits = last_choice_consumed_digits_;
    out.manual_delimiter = manual_delimiter_;

    // 回调注入
    out.sync_state = [] {};  // T9Processor 直接持有 state_machine_，无需同步
    out.update_candidates = [](bool) {};  // Kotlin 端会从 RIME composition 读取
    // 对应 Kotlin rimeBridge.setLastRimeInput(it)：仅更新 last_rime_input_ 缓存，
    // 不直接修改 RIME 引擎的 input。RIME input 的真正同步留给 forceSendToRime
    // （即 ReplaceFullPinyin），由服务层在 partial commit 后调用。
    // 若在此处调 SyncRimeInput 修改 RIME input，会破坏后续 rimeEngine.selectCandidate
    // 的调用环境（RIME 候选词列表已变更），导致双重消费/异常上屏。
    out.set_rime_input = [this](const std::optional<std::string>& input) {
        if (input.has_value()) {
            last_rime_input_ = *input;
        } else {
            last_rime_input_.clear();
        }
    };
}

void T9Processor::ApplyHandlerContext(const T9RightCommitHandler::Context& ctx) {
    input_buffer_ = ctx.input_buffer;
    input_buffer_.separator_positions.clear();  // 右选后清除分隔符
    state_machine_ = ctx.state_machine;
    left_column_locked_ = ctx.left_column_locked;
    separator_consumed_digits_ = ctx.separator_consumed_digits;
    last_choice_consumed_digits_ = ctx.last_choice_consumed_digits;
}

// ════════════════════════════════════════
// InferFirstSyllableFromRime — 从 RIME 候选 comment 推断首音节
// ════════════════════════════════════════

std::optional<SyllableOption> T9Processor::InferFirstSyllableFromRime(const std::string& digits) {
    // 对应 Kotlin T9RimeBridge.inferFirstSyllableFromRime
    T9_SCOPED_TIMER_TAG("T9Processor", "InferFirstSyllableFromRime");
    T9_PERF_SCOPED_TIMER("[T9] InferFirstSyllableFromRime");
    Context* ctx = engine_->context();
    if (ctx && ctx->HasMenu()) {
        Menu* menu = ctx->composition().back().menu.get();
        if (menu) {
            size_t prepare_count = menu->Prepare(10);
            for (size_t i = 0; i < prepare_count; ++i) {
                an<Candidate> cand = menu->GetCandidateAt(i);
                if (!cand) continue;
                string comment = Candidate::GetGenuineCandidate(cand)->comment();
                if (comment.empty()) continue;
                // 取首音节
                size_t space_pos = comment.find(' ');
                string first_pinyin = (space_pos != string::npos)
                    ? comment.substr(0, space_pos) : comment;
                if (first_pinyin.empty()) continue;
                auto code = T9PinyinMap::Instance().PinyinToDigitCode(first_pinyin);
                if (code.has_value() &&
                    digits.size() >= code->size() &&
                    digits.compare(0, code->size(), *code) == 0) {
                    return SyllableOption(first_pinyin,
                                           static_cast<int>(code->size()));
                }
            }
        }
    }
    // 回退：本地贪婪最长匹配
    auto options = T9PinyinMap::Instance().FirstSyllableOptions(digits, 1);
    if (options.empty()) return std::nullopt;
    return options.front();
}

// ════════════════════════════════════════
// LogPreeditState — 预编辑状态日志（性能埋点）
// ════════════════════════════════════════

void T9Processor::LogPreeditState() {
    // 异步 flush 模型下，此处引擎 composition 为上次 FlushRimeInput 后的状态，
    // 读取/Prepare 候选意义有限且会引入额外翻译开销（menu->Prepare），
    // 因此仅记录本地 buffer 状态。候选区实际由 JNI 层在 flush 后统一拉取。
    T9_PERFLOG("[T9_PREEDIT] input='%s' buf='%s'",
               input_buffer_.ToBufferString(manual_delimiter_).c_str(),
               input_buffer_.digit_sequence.c_str());
}

// ════════════════════════════════════════
// SendToRime / SyncRimeInput — RIME 交互
// ════════════════════════════════════════

void T9Processor::SendToRime() {
    // 对应 Kotlin sendToRime。
    //
    // 异步 flush 模型（对标 Kotlin 版异步投递）：
    //   本方法只计算"待发送内容"并标记 pending_action_ / pending_input_，
    //   不再直接调用引擎（set_input / Clear 等延迟到 FlushRimeInput 执行，
    //   由应用层在 processKey 之后的后台线程触发）。
    //   埋点范围因此不含引擎 compose 耗时，与 Kotlin 版 t9_send_to_rime 口径一致。
    T9_SCOPED_TIMER_TAG("T9Processor", "SendToRime");
    T9_PERF_SCOPED_TIMER("[T9] SendToRime");
    if (input_buffer_.is_empty()) {
        // 空 buffer：统一 kClear（清 RIME input + composition）。
        // 修复（2026-08-05，设备实证"几4"）：旧逻辑在 pending commit（待撤销右选，
        // 如右选"几"的 TailConsume）时只清 composition 不清 input，回退删空数字后
        // RIME input 残留（partial 文本"几" + 残留 input '4' = "几4"）。
        // pending commit 的 input 恢复由 undo 时的 SendToRime 重新设置，无需保留旧 input。
        last_rime_input_.clear();
        pending_input_.clear();
        pending_action_ = RimePendingAction::kClear;
        return;
    }
    // 僵尸 RC 状态：consumed > 0 且无 unassigned 且无 selections 且有 pending RightCommit。
    // 所有未分配数字已删完，consumed 部分仍存在（来自 RightCommit）。
    // 不向 RIME 发送 digit_sequence，否则 RIME 会生成 preedit（如 "ce"），
    // 导致预编辑文本错误拼接（partialCommit="策" + rimePreedit="ce" = "策ce"）。
    // 正确做法：清 RIME composition 和 input，仅由 partial commit 文本驱动预编辑显示。
    // pending commit 判定用 undo_model_（回退真相源，对应原命令模式 HasPendingRightCommit）；
    // buffer 侧保持 IsZombieRCBufferState。
    if (input_buffer_.IsZombieRCBufferState() && undo_model_.HasPendingCommit()) {
        last_rime_input_.clear();
        pending_input_.clear();
        pending_action_ = RimePendingAction::kZombieClear;
        T9LOG("SendToRime: zombie RC, pending clear (digitSeq='%s')",
              input_buffer_.digit_sequence.c_str());
        return;
    }
    // 关键：RIME t9_pinyin 方案的 spelling_hints 基于数字码生成 comment。
    // 若发纯拼音（如 "gua"），RIME 无法生成 comment，导致右侧候选词
    // 无拼音注释 → C++ SelectCandidate 收到空 pinyin → 误判 full commit。
    //
    // 策略：
    //   - 用 ToPreeditString()（拼音格式）与 last_rime_input_ 比较，
    //     判断 RIME input 是否需要变化。拼音格式对 left choice 敏感
    //     （如 "b" vs "c"），避免 digit_sequence 相同时跳过更新。
    //   - 用 ToRimeInputString()（数字码格式）实际设置 RIME input，
    //     确保 spelling_hints 生成 comment。

    // ═══ 快速路径：无 selections + 无 consumed 时直接用 digit_sequence ═══
    // 跳过 ToPreeditString/ToRimeInputString 的完整字符串构建（含多次 string 拷贝），
    // 直接使用最原始的 digit_sequence。这是用户输入过程中最高频的路径。
    // 修复（2026-08-06）：分隔符越界位置钳制到末尾（与 ToBuffer 一致），
    // 消除"分隔符存在但越界 → 退化发送无分隔符序列"的边界分支。
    if (input_buffer_.selections.empty() && input_buffer_.consumed_count == 0) {
        std::string raw_input = input_buffer_.digit_sequence;
        if (!input_buffer_.separator_positions.empty()) {
            int len = static_cast<int>(raw_input.size());
            // 从后往前插入，避免位置偏移
            for (auto it = input_buffer_.separator_positions.rbegin();
                 it != input_buffer_.separator_positions.rend(); ++it) {
                int pos = std::min(*it, len);  // 越界钳制到末尾
                raw_input.insert(raw_input.begin() + pos, manual_delimiter_);
            }
        }
        if (raw_input == last_rime_input_) return;
        last_rime_input_ = raw_input;
        T9LOG("SendToRime (fast-path): '%s'", raw_input.c_str());
        pending_input_ = std::move(raw_input);
        pending_action_ = RimePendingAction::kSetInput;
        return;
    }

    std::string preedit = input_buffer_.ToPreeditString(manual_delimiter_);
    std::string rime_input = input_buffer_.ToRimeInputString(manual_delimiter_);

    // 分隔符已由 ToRimeInputString/ToPreeditString 通过 separator_positions 处理，
    // 不再需要在此处追加。

    if (preedit == last_rime_input_) return;
    last_rime_input_ = preedit;
    T9LOG("SendToRime: '%s' (preedit='%s', digitSeq='%s')",
          rime_input.c_str(), preedit.c_str(),
          input_buffer_.digit_sequence.c_str());
    pending_input_ = std::move(rime_input);
    pending_action_ = RimePendingAction::kSetInput;
}

void T9Processor::UpdateRailChoice(bool composing) {
    const bool has_choice = composing && !input_buffer_.selections.empty();
    if (!has_choice && !rail_choice_active_) return;
    std::string prefix;
    if (has_choice) {
        for (const auto& selection : input_buffer_.selections) {
            if (!prefix.empty()) prefix += "'";
            prefix += selection.pinyin;
        }
    }
    rail_choice_active_ = has_choice;
    engine_->context()->set_property(cyime::kRailChoice, prefix);
}

void T9Processor::FlushRimeInput() {
    // 异步 flush：执行 SendToRime 标记的待发送动作，真正触发引擎 compose。
    // 由应用层在 processKey 之后的后台线程调用（持有 RimeEngine.rimeLock）。
    // 埋点体现引擎调用本身耗时（含 compose_total），供对比观察。
    T9_SCOPED_TIMER_TAG("T9Processor", "FlushRimeInput");
    T9_PERF_SCOPED_TIMER("[T9] FlushRimeInput");
    // 新 input 的候选集即将生成，作废上一轮 Phrase 码缓存（t9_filter 将重建）。
    ClearPhraseCodeCache();
    if (pending_action_ != RimePendingAction::kNone)
        UpdateRailChoice(pending_action_ == RimePendingAction::kSetInput);
    switch (pending_action_) {
        case RimePendingAction::kNone:
            return;
        case RimePendingAction::kSetInput:
            engine_->context()->set_input(pending_input_);
            break;
        case RimePendingAction::kClear:
            engine_->context()->Clear();
            break;
        case RimePendingAction::kZombieClear:
            engine_->context()->ClearNonConfirmedComposition();
            engine_->context()->set_input("");
            break;
    }
    pending_action_ = RimePendingAction::kNone;
    pending_input_.clear();
}

void T9Processor::SyncRimeInput(const std::optional<std::string>& input) {
    // 对应 Kotlin setRimeInput 回调
    if (input.has_value()) {
        last_rime_input_ = *input;
        if (!input->empty()) {
            UpdateRailChoice(true);
            engine_->context()->set_input(*input);
        }
    } else {
        last_rime_input_.clear();
    }
}

// ════════════════════════════════════════
// 状态转换
// ════════════════════════════════════════

void T9Processor::EnterIdle() {
    // 对应 Kotlin enterIdle
    // 必须在 state_machine_ 之前清空 input_buffer_，否则 state sync 后
    // stale buffer 会导致后续 backspace 等操作在残留数据上处理。
    input_buffer_ = T9Buffer();
    letter_constraints_.clear();
    letter_commits_.clear();
    T9LOG(">> EnterIdle: clearing original_digit_sequence_='%s', last_commit='%s'",
          original_digit_sequence_.c_str(),
          last_commit_digit_sequence_.c_str());
    original_digit_sequence_.clear();
    last_commit_digit_sequence_.clear();
    digit_recall_key_valid_ = true;
    pending_fullcommit_capture_.reset();
    state_machine_.EnterIdle();
    left_column_locked_ = false;
    separator_consumed_digits_.reset();   // 修复（2026-08-06）：外部清空触发的
    last_choice_consumed_digits_.reset(); // EnterIdle 也重置分词键/左选临时状态
    // 段模型为回退唯一真相源：清空全部段状态（含 commit_captures_ 调频捕获）。
    undo_model_.Clear();
}

void T9Processor::EnterSelection(const SyllableOption& option,
                                  const std::string& candidate_digits,
                                  const std::string& confirmed_pinyin) {
    state_machine_.EnterSelection(option, candidate_digits, confirmed_pinyin);
}

void T9Processor::DeriveStateMachineFromUndoModel() {
    // 段模型回退后派生 state_machine_（设计文档 §6 左侧候选规则）：
    //   SELECTION：存在 selected 段 → 高亮最后 selected 段（优先于 INPUT，
    //     实测确认：左选段存在时左侧候选显示最后选中段的候选）
    //   INPUT：无 selected 但存在 unassigned 段/tail → 显示其候选
    //   IDLE：全部 committed 或已删 → 空闲态（产品决策，与主流输入法对齐）
    if (undo_model_.IsEmpty()) {
        state_machine_.EnterIdle();
        left_column_locked_ = false;
        separator_consumed_digits_.reset();
        last_choice_consumed_digits_.reset();
        return;
    }
    if (undo_model_.HasSelectedSegment()) {
        // 重建完整 selection_history（命令模式右选消费依赖它，如 letterBuffer 策略的
        // consumedPinyin 计算）。旧实现只 EnterSelection(最后段)：backspace（undo 右选）后
        // history 残留旧值（如场景32 undo 九宫格 后 history=[t,b,b]），再次右选"九宫格"
        // 时命令模式基于错误 history 走"首字母仅匹配"路径 → 消费 4 段（t 段被误消费，
        // 预编辑"九宫格a"）。修复：ClearSelectionHistory + 逐段 EnterSelection 重建
        // [j,g,g,t,b]（设备实证 2026-08-06）。
        const auto& segs = undo_model_.segments();
        state_machine_.ClearSelectionHistory();
        for (const auto& seg : segs) {
            if (seg.phase == T9Segment::kSelected) {
                state_machine_.EnterSelection(seg.option, seg.digits, "");
            }
        }
        return;
    }
    if (undo_model_.HasSelectableDigits()) {
        // 无 selected 段 → 进入 INPUT 态，必须清空 selection_history。
        // 修复（2026-08-11，设备实证）：退格撤销 LC 后若残留历史（如 [tiao]），
        // 再次左选同一拼音会累积重复条目 [tiao, tiao] → HSLBC 的
        // is_full_commit_without_boundaries（JoinPinyins(history)==selected_pinyin）
        // 判定失败 → 右选错误 partial commit（预编辑"洮条tiao"）。
        // 段模型是唯一真相源：无 selected 段时 history 必须为空。
        state_machine_.ClearSelectionHistory();
        state_machine_.EnterInput();
        return;
    }
    state_machine_.EnterIdle();
}

// ════════════════════════════════════════
// GetRemainingDigits / GetFirstSyllableOptions — 委托 t9_panel_state
// ════════════════════════════════════════

std::string T9Processor::GetRemainingDigits() const {
    return t9_panel_state::GetRemainingDigits(input_buffer_);
}

void T9Processor::GetFirstSyllableOptions(const std::string& digits, int max_results,
                                           std::vector<std::string>& out) const {
    // 英文/词级预测方案（kNone）：不生成拼音音节候选（Kotlin firstOptions 为空）。
    if (left_panel_mode_ == t9_panel_state::LeftPanelMode::kNone) {
        out.clear();
        return;
    }
    t9_panel_state::GetFirstSyllableOptions(digits, max_results, out);
}

// ════════════════════════════════════════
// GetAndConsumeUndoneRightCommitCount — 委托 t9_panel_state
// ════════════════════════════════════════

int T9Processor::GetAndConsumeUndoneRightCommitCount() {
    return t9_panel_state::ConsumeUndoneRightCommitCount(undone_right_commit_count_);
}

// ════════════════════════════════════════
// GetLeftPanelState — 委托 t9_panel_state
// ════════════════════════════════════════

void T9Processor::GetLeftPanelState(LeftPanelStateData& out) const {
    // 英文/词级预测方案（kNone）：左栏直接空闲（Kotlin 落到 "，。？！" 空闲态），
    // 不展示拼音音节候选。
    if (left_panel_mode_ == t9_panel_state::LeftPanelMode::kNone) {
        out = LeftPanelStateData();  // 默认构造：kIdle + 全空
        return;
    }
    T9PanelStateContext ctx(input_buffer_, state_machine_,
                            left_column_locked_, separator_consumed_digits_);
    t9_panel_state::GetLeftPanelState(ctx, out);
}

std::string T9Processor::GetLeftPanelState() const {
    if (left_panel_mode_ == t9_panel_state::LeftPanelMode::kNone) {
        return "IDLE;;;;;0";
    }
    T9PanelStateContext ctx(input_buffer_, state_machine_,
                            left_column_locked_, separator_consumed_digits_);
    return t9_panel_state::GetLeftPanelStateString(ctx);
}

// ════════════════════════════════════════
// T8: ReplaceFullPinyin / ClearComposition
// ════════════════════════════════════════

void T9Processor::ReplaceFullPinyin(const std::string& pinyin) {
    // 对应 Kotlin onT9ReplaceFullPinyin 回调
    // 调用方在 XimeInputMethodService 中根据 pinyin 值判断：
    //   pinyin == CLEAR_COMPOSITION_ONLY → ClearComposition(0)
    //   pinyin == CLEAR_ALL → ClearComposition(1)
    //   pinyin 为空 → ClearComposition(0)
    //   其他 → 直接设置 RIME input
    if (pinyin.empty()) {
        ClearComposition(0);
        return;
    }
    // 清除 RIME context 的残留 composition 状态（selectAndCommit 后
    // composition 处于 [confirmed, phony] 态。直接 set_input 触发 Reset()
    // 时 diff_pos 逻辑无法正确处理残留 segments 与新 input 的差异，
    // 导致 BuildSyllableGraph → CommonPrefixSearch 找不到候选项）。
    engine_->context()->Clear();
    SyncRimeInput(pinyin);
    T9LOG("ReplaceFullPinyin: '%s'", pinyin.c_str());
}

bool T9Processor::ReplaceEditableSuffix(const std::string& pinyin) {
    if (left_panel_mode_ == t9_panel_state::LeftPanelMode::kNone ||
        !undo_model_.ReplaceEditableSuffix(pinyin)) return false;
    input_buffer_ = undo_model_.ToBuffer();
    original_digit_sequence_ = input_buffer_.digit_sequence;
    last_commit_digit_sequence_.clear();
    digit_recall_key_valid_ = false;
    left_column_locked_ = false;
    separator_consumed_digits_.reset();
    last_choice_consumed_digits_.reset();
    DeriveStateMachineFromUndoModel();
    last_rime_input_.clear();
    pending_action_ = RimePendingAction::kNone;
    pending_input_.clear();
    SendToRime();
    return true;
}

T9Processor::ClearUndoState T9Processor::CaptureState() const {
    return ClearUndoState{input_buffer_, letter_constraints_, letter_commits_, state_machine_,
        undo_model_, left_column_locked_, separator_consumed_digits_, last_choice_consumed_digits_,
        last_rime_input_, undone_right_commit_count_, original_digit_sequence_, last_commit_digit_sequence_,
        digit_recall_key_valid_, pending_fullcommit_capture_};
}

void T9Processor::RestoreState(ClearUndoState&& state) {
    input_buffer_ = std::move(state.input);
    letter_constraints_ = std::move(state.constraints);
    letter_commits_ = std::move(state.letter_commits);
    state_machine_ = std::move(state.state);
    undo_model_ = std::move(state.undo);
    left_column_locked_ = state.left_locked;
    separator_consumed_digits_ = std::move(state.separator_digits);
    last_choice_consumed_digits_ = std::move(state.choice_digits);
    last_rime_input_ = std::move(state.last_input);
    undone_right_commit_count_ = state.undone_count;
    original_digit_sequence_ = std::move(state.original_digits);
    last_commit_digit_sequence_ = std::move(state.last_commit_digits);
    digit_recall_key_valid_ = state.recall_valid;
    pending_fullcommit_capture_ = std::move(state.pending_capture);
    pending_action_ = RimePendingAction::kNone;
    pending_input_.clear();
}

void T9Processor::SaveClearUndo() {
    clear_undo_ = CaptureState();
}

bool T9Processor::RestoreClearUndo() {
    if (!clear_undo_) return false;
    auto state = std::move(*clear_undo_);
    clear_undo_.reset();
    RestoreState(std::move(state));
    return true;
}

bool T9Processor::SaveSpeculation() {
    speculation_undo_.reset();
    // 选过音节、消费过数字、拂动固定过字母、有待撤销的右选：这些状态牵涉的东西多，不先算，抬手照常处理。
    if (pending_action_ != RimePendingAction::kNone || state_machine_.is_selection() ||
        !input_buffer_.selections.empty() || input_buffer_.consumed_count != 0 ||
        !letter_constraints_.empty() || !letter_commits_.empty() || undo_model_.HasPendingCommit() ||
        pending_fullcommit_capture_ || rail_choice_active_)
        return false;
    // 整句拂动的字母还在 RIME 里（数字串为空）：这一键会先把它们并进数字串（AdoptLetterInput），不先算。
    if (input_buffer_.is_empty() && !engine_->context()->input().empty()) return false;
    speculation_undo_ = CaptureState();
    return true;
}

bool T9Processor::RestoreSpeculation() {
    if (!speculation_undo_) return false;
    auto state = std::move(*speculation_undo_);
    speculation_undo_.reset();
    RestoreState(std::move(state));
    ClearPhraseCodeCache();
    return true;
}

void T9Processor::DiscardClearUndo() { clear_undo_.reset(); }

void T9Processor::ClearComposition(int mode) {
    // mode=0: CLEAR_COMPOSITION_ONLY — 仅清 RIME composition，保留 local state
    // mode=1: CLEAR_ALL — 清 composition + 重置 local state
    Context* ctx = engine_->context();
    if (mode == 0) {
        // CLEAR_COMPOSITION_ONLY
        ctx->ClearNonConfirmedComposition();
        last_rime_input_.clear();
        // 外部清理优先：作废未 flush 的 pending 内容
        pending_action_ = RimePendingAction::kNone;
        pending_input_.clear();
        T9LOG("ClearComposition: CLEAR_COMPOSITION_ONLY");
    } else {
        // CLEAR_ALL
        EnterIdle();
        input_buffer_ = T9Buffer();
        undo_model_.Clear();  // 段模型同步：清空全部段状态
        separator_consumed_digits_.reset();
        last_choice_consumed_digits_.reset();
        last_rime_input_.clear();
        pending_action_ = RimePendingAction::kNone;
        pending_input_.clear();
        ctx->Clear();
        T9LOG("ClearComposition: CLEAR_ALL");
    }
}

// ════════════════════════════════════════
// 辅助
// ════════════════════════════════════════

}  // namespace rime
