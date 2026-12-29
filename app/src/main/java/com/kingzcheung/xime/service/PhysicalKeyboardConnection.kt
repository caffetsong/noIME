package com.kingzcheung.xime.service

import android.view.InputDevice
import android.view.KeyEvent

/** Configuration.keyboard can describe virtual/OEM keys and can lag hot-plug events. */
internal fun isTextKeyboardCandidate(device: InputDevice): Boolean =
    device.isEnabled && !device.isVirtual && device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
        device.supportsSource(InputDevice.SOURCE_KEYBOARD)

/**
 * 接着的设备里有没有能打字的实体键盘。系统说的「字母键盘」只看设备声明有没有 Q 键：
 * 通用蓝牙 HID 描述符一口气声明全部按键，所以车（用户 11-25「电动车被当成实体键盘」）、方向盘按键、
 * 蓝牙遥控器、带宏键的鼠标和无线鼠标的接收器都会被算进来，屏幕键盘就缩成了浮条。
 * 所以只认真从它打出过字母、数字或空格的设备（[typed] 是记下来的 [InputDevice.getDescriptor]，重连不变）。
 */
internal fun hasPhysicalTextKeyboard(devices: Iterable<InputDevice>, typed: Set<String>): Boolean = devices.any {
    isTextKeyboardCandidate(it) && it.descriptor in typed
}

/** 只有这些键能证明设备是真键盘；方向、媒体、音量、返回这类车和遥控器也有。 */
internal fun isTypingKey(keyCode: Int): Boolean =
    keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z || keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ||
        keyCode == KeyEvent.KEYCODE_SPACE

/**
 * 方案选单的热键（Rime 默认 F4）只认键盘上按出来的，或软件发来的（投屏、手势工具：没有设备，或虚拟键盘）。
 * 熄屏手势也是用 F4 报的：OPPO、一加、真我的触摸屏驱动把黑屏时划到的手势发成 F4。打电话时屏幕贴脸熄灭，脸碰到就来一下，
 * 1.16.12 加了这个热键后，微信语音通话里会自己弹出键盘（#1238，按代码和机型推断，没有那台手机）。
 */
internal fun mayOpenSchemaMenu(event: KeyEvent): Boolean {
    if (event.deviceId == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) return true
    val device = event.device ?: return true
    return device.isVirtual || isTextKeyboardCandidate(device)
}
