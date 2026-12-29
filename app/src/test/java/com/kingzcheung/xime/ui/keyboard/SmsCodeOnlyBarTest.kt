package com.kingzcheung.xime.ui.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手写页、语音常驻时候选栏只出刚到的短信验证码，别的复制内容不出（12-08）。 */
class SmsCodeOnlyBarTest {
    @Test fun keepsOnlyTheSmsCode() {
        val display = CandidateBarState.ClipboardDisplay(candidates = listOf("482913", "刚复制的一段话"), smsVerificationCode = "482913",
            extractedCount = 1)
        assertEquals(CandidateBarState.ClipboardDisplay(candidates = listOf("482913"), smsVerificationCode = "482913"),
            CandidateBarState.smsCodeOnly(display))
    }

    @Test fun copiedTextAloneLeavesTheBarEmpty() {
        val display = CandidateBarState.ClipboardDisplay(candidates = listOf("刚复制的一段话"))
        assertEquals(CandidateBarState.Idle, CandidateBarState.smsCodeOnly(display))
    }

    /** 12-12：密码管理器的账号建议不再盖住刚到 / 刚复制的验证码；普通复制内容照旧让位给账号建议（#834）。 */
    @Test fun verificationCodeOutranksAutofillButPlainCopiesDoNot() {
        assertTrue(CandidateBarState.verificationCodeFirst(
            CandidateBarState.ClipboardDisplay(candidates = listOf("482913"), smsVerificationCode = "482913")))
        assertTrue("刚复制的纯数字验证码", CandidateBarState.verificationCodeFirst(
            CandidateBarState.ClipboardDisplay(candidates = listOf(" 3906 "))))
        assertTrue("从短信原文提取出来的验证码胶囊", CandidateBarState.verificationCodeFirst(
            CandidateBarState.ClipboardDisplay(candidates = listOf("775120", "您的验证码是775120，5分钟内有效"), extractedCount = 1)))
        assertFalse(CandidateBarState.verificationCodeFirst(
            CandidateBarState.ClipboardDisplay(candidates = listOf("刚复制的一段话"))))
        assertFalse("电话号码不是验证码", CandidateBarState.verificationCodeFirst(
            CandidateBarState.ClipboardDisplay(candidates = listOf("13800138000"))))
        assertFalse(CandidateBarState.verificationCodeFirst(CandidateBarState.Idle))
    }
}
