package com.kingzcheung.xime.rime

import android.content.Context
import androidx.annotation.VisibleForTesting
import java.io.File

/**
 * 引擎数据按用途分成四处。现在四处都落在 files/rime 里（成品在它的 build/），位置和以前完全一样；
 * 分开写是为了以后能在别处编好一整份再换上，重建词库时不动正在打字用的那份。
 *
 * - [edit] 编辑区：方案、词典、补丁、脚本的源文件。安装、设置、导入都写这里。
 * - [user] 用户数据：学习记录、置顶、屏蔽等。换成品时不碰。
 * - [active] 正在用的成品：引擎和键盘读，**不许写也不许删**。脚本、opencc、词表在它下面，编好的索引在 [activeBuild]。
 * - [candidate] 正在编的成品：只有部署和清理写它，编好的索引在 [candidateBuild]。
 *
 * 要删、要改编译结果用 candidate，问「现在能不能打、键盘里有什么」用 active，找方案文件用 edit。
 */
internal object RimePaths {
    fun edit(filesDir: File): File = File(filesDir, "rime")
    fun user(filesDir: File): File = File(filesDir, "rime")
    fun active(filesDir: File): File = activeSet(filesDir)
    fun candidate(filesDir: File): File = candidateSet(filesDir)

    // 测试把两份放到不同的文件夹，检查清理和部署没有碰到正在用的那份。
    @VisibleForTesting internal var activeSet: (File) -> File = ::edit
    @VisibleForTesting internal var candidateSet: (File) -> File = ::edit

    /** 一份成品里编好的索引和方案。和引擎的 staging_dir、prebuilt_data_dir 是同一个文件夹。 */
    fun build(set: File): File = File(set, "build")

    fun edit(context: Context): File = edit(context.filesDir)
    fun user(context: Context): File = user(context.filesDir)
    fun active(context: Context): File = active(context.filesDir)
    fun activeBuild(context: Context): File = build(active(context))
    fun candidateBuild(context: Context): File = build(candidate(context.filesDir))
}
