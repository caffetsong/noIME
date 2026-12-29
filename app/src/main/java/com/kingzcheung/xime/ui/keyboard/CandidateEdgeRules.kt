package com.kingzcheung.xime.ui.keyboard

import com.kingzcheung.xime.settings.CandidateRightKey

/**
 * 候选栏两端放什么键：[CandidateBar] 画键、新手页「更多配置」决定问不问、门禁测试查生效，都用这一处（12-13 他：
 * 新手页选了取消键没生效——「经典」时取消在右边 ×，左边「‹」不画，新手页却照问「要不要左边的取消键」）。
 */
internal object CandidateEdgeRules {
    /** 「经典」：左右滑展开开着、关闭键在右边。右边那格先取消/关联想，再点收起键盘；左边不放「‹」。 */
    fun rightCloses(swipeExpand: Boolean, closeOnRight: Boolean): Boolean = swipeExpand && closeOnRight

    /** 打字时（没有笔画筛选、没在改局部）左边画不画「‹」：开关开着，并且不是「经典」。 */
    fun typingCancelAtLeft(showCancelButton: Boolean, swipeExpand: Boolean, closeOnRight: Boolean): Boolean =
        showCancelButton && !rightCloses(swipeExpand, closeOnRight)

    /** 同上，按设置页的三种用法说：只有「经典」时左边的取消键开关不起作用。 */
    fun leftCancelSwitchWorks(rightKey: CandidateRightKey): Boolean = rightKey != CandidateRightKey.CLOSE
}
