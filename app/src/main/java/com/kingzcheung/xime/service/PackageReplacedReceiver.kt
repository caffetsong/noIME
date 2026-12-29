package com.kingzcheung.xime.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kingzcheung.xime.util.FileLogger

/**
 * 应用更新后系统发来 MY_PACKAGE_REPLACED：拉起进程即可，XimeApplication.onCreate 会在后台
 * 复制内置词库并编译。这样换了词库的新版本装完就开始编译，用户第一次弹键盘时不必再等
 * 整段“正在加载词库”（平板上全量编译约 40 秒）。
 * 更新多半在熄屏时装完：后台进程只能用小核，机器还会休眠，也最先被系统收走内存。12-14 手机熄屏更新编译了 164 秒
 * （其中约 41 秒在休眠），平板那次还被系统以内存不够收掉、从头再来。所以和首次准备一样开前台服务、拿唤醒锁，编完就停。
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        FileLogger.i("PackageReplaced", "App updated, dictionary preparation started in background")
        com.kingzcheung.xime.rime.PreparationService.startAfterUpdate(context)
    }
}
