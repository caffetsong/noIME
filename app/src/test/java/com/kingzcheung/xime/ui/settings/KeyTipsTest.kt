package com.kingzcheung.xime.ui.settings

import com.kingzcheung.xime.ui.keyboard.KeyboardInputPreferences
import com.kingzcheung.xime.ui.keyboard.SymbolInputMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「按键技巧」页跟着实际设置写方向和时限，不写死默认值（用户 10-31）。 */
class KeyTipsTest {
    private fun text(settings: KeyboardInputPreferences) =
        keyTipGroups(settings).flatMap { g -> g.tips.map { it.how + "|" + it.what } }.joinToString("\n")

    @Test fun defaultsDescribeShiftCtrlAndDefaultDirections() {
        val t = text(KeyboardInputPreferences())
        assertTrue(t.contains("连点两下 Shift"))
        assertTrue(t.contains("按住 !@#"))
        assertTrue(t.contains("按住 !@# 点回车|发送消息"))
        assertTrue(t.contains("按住 !@# 长按空格拖动|选中文字"))
        assertTrue(t.contains("按住 !@# 拖到数字键上松手|1 关闭、2 刷新、3 重做、4 全选、5 剪切、6 查找、7 撤销、8 复制、9 粘贴"))
        assertTrue(t.contains("1.0 秒内"))
        assertTrue(t.contains("下拉字母键|输入键上方的角标；上拉输入下方的角标。"))
        assertTrue(t.contains("长按数字键|原地松手输入上标"))
        assertTrue(t.contains("长按逗号 / 句号键|弹出常用标点快捷条"))
        assertTrue(t.contains("删除键下拉|"))
        // Z X C V 角标 11-02 并进「按键符号」，不在 Ctrl 技巧里出现。
        assertFalse(t.contains("Z X C V"))
    }

    @Test fun directionsFollowReverseLongPressAndHoldSettings() {
        val reversed = text(KeyboardInputPreferences(reverseSymbolSwipe = true, symbolKeyHoldSeconds = 1.5f))
        assertTrue(reversed.contains("上拉字母键|输入键上方的角标；下拉输入下方的角标。"))
        // 12-18 起删除键只看「删除键单独反向」，和角标方向无关。
        assertTrue(reversed.contains("删除键下拉|"))
        assertTrue(reversed.contains("1.5 秒内"))
        // 删除键单独反向：只对调删除键，角标方向不变。
        val deleteOnly = text(KeyboardInputPreferences(reverseDeleteSwipe = true))
        assertTrue(deleteOnly.contains("删除键上拉|"))
        assertTrue(deleteOnly.contains("下拉字母键|"))
        val both = text(KeyboardInputPreferences(reverseSymbolSwipe = true, reverseDeleteSwipe = true))
        assertTrue(both.contains("删除键上拉|"))
        assertTrue(both.contains("上拉字母键|"))
        val longPress = text(KeyboardInputPreferences(symbolInputMode = SymbolInputMode.LONG_PRESS))
        assertTrue(longPress.contains("长按字母键|"))
    }

    /** 「去掉 0 键，回车加高」开着时没有「下一项」，不写它的技巧，改写回车上打 0（用户 11-15）。 */
    @Test fun mergedZeroKeyDropsNextCandidateTips() {
        val normal = text(KeyboardInputPreferences())
        assertTrue(normal.contains("长按「下一项」|"))
        assertTrue(normal.contains("从「下一项」拖到候选上松手|"))
        assertFalse(normal.contains("回车下拉|"))
        val merged = text(KeyboardInputPreferences(t9MergeZeroIntoEnter = true))
        assertFalse(merged.contains("下一项」|"))
        assertTrue(merged.contains("回车下拉|打 0"))
        assertTrue(text(KeyboardInputPreferences(t9MergeZeroIntoEnter = true, reverseSymbolSwipe = true)).contains("回车上拉|打 0"))
        val noT9Corner = KeyboardInputPreferences(t9MergeZeroIntoEnter = true).let {
            it.copy(keySlides = it.keySlides.set(com.kingzcheung.xime.ui.keyboard.SlideKeyboard.T9, emptySet())) }
        assertFalse(text(noT9Corner).contains("打 0"))
    }
}
