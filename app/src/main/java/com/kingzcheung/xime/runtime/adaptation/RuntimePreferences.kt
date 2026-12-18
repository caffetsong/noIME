package com.kingzcheung.xime.runtime.adaptation

import android.content.Context
import android.content.SharedPreferences
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.KeyEffectPreferences

/** Read-only bridge. P1 neither migrates defaults nor guesses which legacy values were manual. */
object RuntimePreferences {
    fun read(context: Context): RuntimeRequests {
        val prefs = SettingsPreferences.getPrefsPublic(context)
        fun origin(store: SharedPreferences, vararg keys: String) =
            if (keys.any(store::contains)) PreferenceOrigin.SAVED_UNATTRIBUTED else PreferenceOrigin.CURRENT_DEFAULT
        return RuntimeRequests(
            animation = RuntimeRequest(if (KeyEffectPreferences.animationEnabled(prefs)) AnimationLevel.STANDARD
                else AnimationLevel.OFF, origin(prefs, KeyEffectPreferences.ANIMATION, KeyEffectPreferences.GLOW)),
            neuralPrediction = RuntimeRequest(SettingsPreferences.isSmartPredictionEnabled(context),
                origin(prefs, SettingsPreferences.KEY_CHINESE_PREDICTION, SettingsPreferences.KEY_SMART_PREDICTION_ENABLED)),
            // 语音转文本已不再使用本地模型，也不再做在线文本校正。
            voiceCorrection = RuntimeRequest(false, PreferenceOrigin.CURRENT_DEFAULT),
            keyGlow = RuntimeRequest(KeyEffectPreferences.glowEnabled(prefs), origin(prefs, KeyEffectPreferences.GLOW)),
        )
    }
}
