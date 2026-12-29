package com.kingzcheung.xime.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 宿主侧语音文本校正安全门禁回归测试（#919 §6.2 & §8 #14–#15）。
 */
class CorrectionGuardTest {

    @Test
    fun `accepts legitimate homophone and minor typo fixes`() {
        assertTrue(CorrectionGuard.accept("我们采用的是持续学席算法", "我们采用的是持续学习算法"))
        assertTrue(CorrectionGuard.accept("持续学席", "持续学习"))
        assertTrue(CorrectionGuard.accept("明天早上九点开会", "明天早上九点开会"))
        assertTrue(CorrectionGuard.accept("今天的语因实别很准", "今天的语音识别很准"))
        assertTrue(CorrectionGuard.accept("Please check the speech recognishun result", "Please check the speech recognition result"))
    }

    @Test
    fun `rejects empty blank control characters multiline and wrapper artifacts`() {
        assertFalse(CorrectionGuard.accept("持续学席", ""))
        assertFalse(CorrectionGuard.accept("持续学席", "   \n  "))
        assertFalse(CorrectionGuard.accept("持续学席", "持续学习\u0000"))
        assertFalse(CorrectionGuard.accept("持续学席", "持续学习\n说明：已修正同音字"))
        assertFalse(CorrectionGuard.accept("持续学席", "```持续学习```"))
        assertFalse(CorrectionGuard.accept("持续学席", "**持续学习**"))
        assertFalse(CorrectionGuard.accept("持续学席", "- 持续学习"))
        assertFalse(CorrectionGuard.accept("持续学席", "Corrected: 持续学习"))
        assertFalse(CorrectionGuard.accept("持续学席", "修正后：持续学习"))
        assertFalse(CorrectionGuard.accept("持续学席", "抱歉，我无法处理这段文本"))
        assertFalse(CorrectionGuard.accept("持续学席", "\"持续学习\""))
        assertFalse(CorrectionGuard.accept("持续学席", "「持续学习」"))
    }

    @Test
    fun `rejects any change in Arabic or CJK numbers amounts dates and currencies`() {
        assertFalse(CorrectionGuard.accept("转账给王小明五千元", "转账给王小明三千元"))
        assertFalse(CorrectionGuard.accept("转账给王小明五千元", "转账给王小明5000元"))
        assertFalse(CorrectionGuard.accept("明天早上九点开会", "明天早上八点开会"))
        assertFalse(CorrectionGuard.accept("明天早上9点开会", "明天早上8点开会"))
        assertFalse(CorrectionGuard.accept("2026年12月8日提交", "2026年12月9日提交"))
        assertFalse(CorrectionGuard.accept("预算 ¥100", "预算 $100"))
        assertTrue(CorrectionGuard.accept("一会见", "一会儿见"))
    }

    @Test
    fun `rejects any change in Chinese English or Japanese negations`() {
        assertFalse(CorrectionGuard.accept("他不是这个意思", "他是这个意思"))
        assertFalse(CorrectionGuard.accept("我没有收到通知", "我收到通知了"))
        assertFalse(CorrectionGuard.accept("明天去开会", "明天不去开会"))
        assertFalse(CorrectionGuard.accept("别忘了带钥匙", "忘了带钥匙"))
        assertFalse(CorrectionGuard.accept("I do not agree with this plan", "I agree with this plan"))
        assertFalse(CorrectionGuard.accept("We never upload raw audio", "We upload raw audio"))
        assertFalse(CorrectionGuard.accept("明日は行かない", "明日は行く"))
        assertFalse(CorrectionGuard.accept("問題ありません", "問題あります"))
    }

    @Test
    fun `rejects changes in URLs emails and technical code tokens`() {
        assertFalse(
            CorrectionGuard.accept(
                "请访问 https://cyletix.github.io/CyIME/ 查看文档",
                "请访问 https://cyletix.github.io/cyime/ 查看文档",
            )
        )
        assertFalse(
            CorrectionGuard.accept(
                "发邮件到 support@cyletix.dev 确认",
                "发邮件到 help@cyletix.dev 确认",
            )
        )
        assertFalse(
            CorrectionGuard.accept(
                "调用 get_user_id 接口",
                "调用 get_userid 接口",
            )
        )
        assertFalse(
            CorrectionGuard.accept(
                "检查 InputConnection 的选区",
                "检查 inputConnection 的选区",
            )
        )
    }

    @Test
    fun `rejects script drift translation drastic expansion and excessive edit distance`() {
        assertFalse(CorrectionGuard.accept("明天去熊本大学", "明天去熊本大学参加学术会议"))
        assertFalse(CorrectionGuard.accept("持续学席算法", "Continual learning algorithm"))
        assertFalse(CorrectionGuard.accept("speech recognition test", "语音识别测试"))
        assertFalse(CorrectionGuard.accept("我们今天下午一起去图书馆借几本参考书", "我们明天上午各自去体育馆还两本小说书"))
        // Single-character utterance cannot be blindly rewritten 100%
        assertFalse(CorrectionGuard.accept("是", "事"))
    }

    @Test
    fun `protects English model names and rejects shorter dropped or merged forms`() {
        assertFalse(CorrectionGuard.accept("比如说 Gemini Claude", "比如说 Germanymanclo"))
        assertFalse(CorrectionGuard.accept("我在用 Codex 和 Gemini Claude", "我在用 Codex 和 Gemini"))
        assertFalse(CorrectionGuard.accept("用 Codex 写代码", "用 Cex 写代码"))
        // Legitimate ASR spelling/casing repairs stay allowed
        assertTrue(CorrectionGuard.accept("我在用 codeex 写代码", "我在用 Codex 写代码"))
        assertTrue(CorrectionGuard.accept("比如说 geminiclaude 很好", "比如说 Gemini Claude 很好"))
    }
}
