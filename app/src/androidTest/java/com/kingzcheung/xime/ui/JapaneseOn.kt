package com.kingzcheung.xime.ui

import android.content.Context
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.JapaneseSchemas
import com.kingzcheung.xime.settings.LanguagePreferences
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences

/**
 * 日语专用的设置项（日语语音、假名方向提示、长音键）只在开了日语时显示（用户 11-22）。
 * 测这些项时先打开日语，测完还原；本来就开着时不写，免得键盘跟着重新准备。
 * 只改语言开关，够设置页用；要在真实键盘上切到日语方案，用 [turnJapaneseOn]。
 */
internal fun <T> withJapaneseOn(context: Context, block: () -> T): T {
    val restore = turnJapaneseLanguageOn(context)
    try {
        return block()
    } finally {
        restore()
    }
}

/**
 * 给真实输入法测试用（主体是挂起函数、自己写 try/finally）：像设置页打开日语那样，把语言开关和日语方案一起打开，
 * 返回还原的函数。要在起输入法、部署之前调。
 *
 * 设置页走 [LanguagePreferences.save]：它除了改语言开关，还把 [JapaneseSchemas.ids] 加进启用方案。
 * 只改语言开关时方案列表里没有 japanese/japanese_kana（26ui4b 日志 availableSchemas 里没有），切过去会被换回中文。
 * 这里不直接调 save：它还会在后台下载日语模型（JapanesePack.request），测试不该连网下东西。
 */
internal fun turnJapaneseOn(context: Context): () -> Unit {
    val schemasBefore = SchemaManager.getEnabledSchemas(context)
    val restoreLanguage = turnJapaneseLanguageOn(context)
    val missing = JapaneseSchemas.ids.filterNot { it in schemasBefore }
    if (missing.isNotEmpty()) SchemaManager.setEnabledSchemas(context, schemasBefore + missing)
    return {
        if (missing.isNotEmpty()) SchemaManager.setEnabledSchemas(context, schemasBefore)
        restoreLanguage()
    }
}

private fun turnJapaneseLanguageOn(context: Context): () -> Unit {
    val prefs = SettingsPreferences.getPrefsPublic(context)
    val saved = prefs.getStringSet(LanguagePreferences.KEY, null)?.toSet()
    val already = saved != null && InputLanguage.JAPANESE.id in saved
    if (!already) prefs.edit().putStringSet(LanguagePreferences.KEY,
        (saved ?: setOf(InputLanguage.CHINESE.id, InputLanguage.ENGLISH.id)) + InputLanguage.JAPANESE.id).commit()
    return {
        if (!already) prefs.edit().apply {
            if (saved == null) remove(LanguagePreferences.KEY) else putStringSet(LanguagePreferences.KEY, saved)
        }.commit()
    }
}
