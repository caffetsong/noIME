package com.kingzcheung.xime.ui.keyboard

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeProviderCompat

/**
 * 读屏用户打字（#1217）：按键标成安卓的「打字键」，抬手就上屏还是要双击，由读屏软件自己的「打字偏好」决定。
 * 只在读屏的触摸浏览开着时标；别的无障碍服务（跳广告、密码管理器）来读节点时照旧，不多花时间。
 *
 * Compose 没有对应的标注，所以在它的无障碍节点外面包一层：按键区（[keyArea]）里能点的都标上；候选、工具栏、菜单不标，
 * 仍然双击才选。
 */
private val KeyArea = SemanticsPropertyKey<Unit>("CyimeKeyArea")

/** 读屏的触摸浏览开着没有，见 [rememberTouchExploration]。 */
internal val LocalScreenReader = staticCompositionLocalOf { false }

/**
 * 自己认手势的键在读屏里的样子：整个键念一次 [label]（不再一个个念角标；null 时念键里图标的说明），能点，[onClick] 是点一下做的事。
 * 平时不加，免得每个键多一份标注。有 [label] 时把键里的字和角标都清掉：写在外层的说明不会盖住里面的字，读屏会两样都念。
 */
@Composable
internal fun Modifier.screenReaderKey(label: String?, onClick: () -> Unit): Modifier {
    if (!LocalScreenReader.current) return this
    val click by rememberUpdatedState(onClick)
    return if (label == null) semantics(mergeDescendants = true) { onClick { click(); true } }
    else clearAndSetSemantics {
        contentDescription = label
        onClick { click(); true }
    }
}

/** 标在按键区最外面一层。 */
internal fun Modifier.keyArea(): Modifier = semantics { this[KeyArea] = Unit }

/** 给 [composeView] 里 Compose 自己建的那个 View 套上标注；它在第一次组合时才加进来。 */
internal fun markTextEntryKeys(composeView: ViewGroup) {
    for (index in 0 until composeView.childCount) wrapNodeProvider(composeView.getChildAt(index))
    composeView.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
        override fun onChildViewAdded(parent: View?, child: View?) { child?.let(::wrapNodeProvider) }
        override fun onChildViewRemoved(parent: View?, child: View?) = Unit
    })
}

private fun wrapNodeProvider(view: View) {
    val root = view as? RootForTest ?: return
    val compose = ViewCompat.getAccessibilityDelegate(view) ?: return
    if (compose !is TextEntryKeyDelegate) ViewCompat.setAccessibilityDelegate(view, TextEntryKeyDelegate(compose, root))
}

private class TextEntryKeyDelegate(private val inner: AccessibilityDelegateCompat, private val root: RootForTest) :
    AccessibilityDelegateCompat() {
    private var wrapped: AccessibilityNodeProviderCompat? = null
    private var provider: AccessibilityNodeProviderCompat? = null

    override fun getAccessibilityNodeProvider(host: View): AccessibilityNodeProviderCompat? {
        val current = inner.getAccessibilityNodeProvider(host) ?: return null
        if (current !== wrapped) {
            wrapped = current
            provider = TextEntryKeyProvider(current, root,
                host.context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)
        }
        return provider
    }

    override fun sendAccessibilityEvent(host: View, eventType: Int) = inner.sendAccessibilityEvent(host, eventType)
    override fun sendAccessibilityEventUnchecked(host: View, event: AccessibilityEvent) = inner.sendAccessibilityEventUnchecked(host, event)
    override fun dispatchPopulateAccessibilityEvent(host: View, event: AccessibilityEvent) = inner.dispatchPopulateAccessibilityEvent(host, event)
    override fun onPopulateAccessibilityEvent(host: View, event: AccessibilityEvent) = inner.onPopulateAccessibilityEvent(host, event)
    override fun onInitializeAccessibilityEvent(host: View, event: AccessibilityEvent) = inner.onInitializeAccessibilityEvent(host, event)
    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) = inner.onInitializeAccessibilityNodeInfo(host, info)
    override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: AccessibilityEvent) =
        inner.onRequestSendAccessibilityEvent(host, child, event)
    override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?) = inner.performAccessibilityAction(host, action, args)
}

private class TextEntryKeyProvider(private val inner: AccessibilityNodeProviderCompat, private val root: RootForTest,
    private val manager: AccessibilityManager?) :
    AccessibilityNodeProviderCompat() {
    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfoCompat? =
        inner.createAccessibilityNodeInfo(virtualViewId)?.also { info ->
            if (info.isClickable && manager?.isTouchExplorationEnabled == true && virtualViewId in keyIds()) info.isTextEntryKey = true
        }

    /** 读屏一次把整屏的节点都要一遍：按键区里有哪些节点只算一次，马上再问用同一份。 */
    private var ids: Set<Int> = emptySet()
    private var idsAt = 0L

    private fun keyIds(): Set<Int> {
        val now = android.os.SystemClock.uptimeMillis()
        if (ids.isEmpty() || now - idsAt > 100) {
            val found = HashSet<Int>()
            fun collect(node: SemanticsNode) { found += node.id; node.children.forEach(::collect) }
            root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).filter { KeyArea in it.config }.forEach(::collect)
            ids = found
            idsAt = now
        }
        return ids
    }

    override fun performAction(virtualViewId: Int, action: Int, arguments: android.os.Bundle?): Boolean =
        inner.performAction(virtualViewId, action, arguments)
    override fun findAccessibilityNodeInfosByText(text: String, virtualViewId: Int): List<AccessibilityNodeInfoCompat>? =
        inner.findAccessibilityNodeInfosByText(text, virtualViewId)
    override fun findFocus(focus: Int): AccessibilityNodeInfoCompat? = inner.findFocus(focus)
    override fun addExtraDataToAccessibilityNodeInfo(virtualViewId: Int, info: AccessibilityNodeInfoCompat, extraDataKey: String,
        arguments: android.os.Bundle?) = inner.addExtraDataToAccessibilityNodeInfo(virtualViewId, info, extraDataKey, arguments)
}
