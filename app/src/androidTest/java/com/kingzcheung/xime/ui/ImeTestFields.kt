package com.kingzcheung.xime.ui

import android.app.Instrumentation
import android.os.ParcelFileDescriptor

/**
 * 测试期间关掉设备的自动填充服务，返回原来的服务（原本没开时为 null），测完交给 [restoreAutofillService] 放回。
 *
 * 设备上装着给每个输入框都出建议的自动填充服务时（12-15 的模拟器装了 t.fill/t.FakeFill，每个框给 3 个建议，
 * 平板上的 Samsung Pass 之类也可能），键盘照规矩把候选栏让给自动填充建议，工具栏（键盘调节、手写、菜单）就不在了，
 * 点它们的测试全部报「找不到节点」（Compose 把它写成 "Failed to inject touch input"）。
 * 只给输入框设 importantForAutofill=NO 不够：26 上照样收到建议（Compose 的界面自己也向自动填充报节点），所以关服务本身。
 * 测自动填充建议栏本身的用例不要用这个。
 */
internal fun Instrumentation.suspendAutofillService(): String? {
    val previous = runShell("settings get secure autofill_service").trim().takeUnless { it.isEmpty() || it == "null" }
    if (previous != null) {
        runShell("settings delete secure autofill_service")
        check(runShell("settings get secure autofill_service").trim().let { it.isEmpty() || it == "null" }) {
            "autofill service $previous is still on"
        }
    }
    return previous
}

internal fun Instrumentation.restoreAutofillService(previous: String?) {
    if (previous != null) runShell("settings put secure autofill_service $previous")
}

private fun Instrumentation.runShell(command: String): String =
    ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
