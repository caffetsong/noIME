package com.kingzcheung.xime.settings

import android.content.SharedPreferences

/** 键面光效只有一个选择。旧版允许单独开炫光，读取时不改写原来的底色设置。 */
enum class KeyFaceLight(val highlight: Boolean, val glow: Boolean) {
    OFF(false, false), HIGHLIGHT(true, false), GLOW(true, true);

    companion object {
        fun from(highlight: Boolean, glow: Boolean) = when {
            glow -> GLOW
            highlight -> HIGHLIGHT
            else -> OFF
        }
    }
}

/** Independent effects, with a read-only fallback for the former combined switch. */
object KeyEffectPreferences {
    // 旧版本总是画按压底色。老用户未选新档位时保持原来的显示。
    const val HIGHLIGHT = "key_press_highlight"
    fun highlightEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(HIGHLIGHT, true)

    const val GLOW = "key_glow_enabled"
    const val ANIMATION = "key_animation_enabled"

    fun glowEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(GLOW, false)

    fun animationEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(ANIMATION, glowEnabled(prefs))

    fun setFaceLight(prefs: SharedPreferences, light: KeyFaceLight) {
        // 老版回弹跟随炫光，先记住当前回弹值，切换光效才不会改变键帽动作。
        prefs.edit().putBoolean(ANIMATION, animationEnabled(prefs))
            .putBoolean(HIGHLIGHT, light.highlight)
            .putBoolean(GLOW, light.glow).apply()
    }

    fun setGlowEnabled(prefs: SharedPreferences, enabled: Boolean) {
        // Freeze the old animation value before changing the legacy combined switch.
        prefs.edit().putBoolean(ANIMATION, animationEnabled(prefs))
            .putBoolean(GLOW, enabled).apply()
    }

    fun setAnimationEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(ANIMATION, enabled).apply()
    }

    /**
     * 候选出现动效（默认关，他 12-13「打字出来候选之后的晃动…默认关掉」）：工具栏和候选互换、实体键盘候选条换一批时，
     * 新内容从下方 8dp 滑上来并淡入（1.16.10 起 cySwapFadeIn 加了位移），连续打字看着像在晃。关着时直接换，不动。
     */
    const val CANDIDATE_MOTION = "candidate_motion_enabled"
    fun candidateMotionEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(CANDIDATE_MOTION, false)
    fun setCandidateMotionEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(CANDIDATE_MOTION, enabled).apply()
    }
}
