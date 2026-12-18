package com.kingzcheung.xime.runtime.adaptation

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*

class RuntimePreferencesTest {
    private fun prefs(values: Map<String, Any>): SharedPreferences = mock<SharedPreferences>().also { prefs ->
        whenever(prefs.contains(any())).thenAnswer { values.containsKey(it.getArgument<String>(0)) }
        whenever(prefs.getBoolean(any(), any())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<Boolean>(1) }
        whenever(prefs.getString(any(), anyOrNull())).thenAnswer { values[it.getArgument<String>(0)] ?: it.getArgument<String?>(1) }
    }

    private fun read(settings: Map<String, Any>): RuntimeRequests {
        val context = mock<Context>()
        val settingsPrefs = prefs(settings)
        whenever(context.getSharedPreferences(eq("kime_settings"), any())).thenReturn(settingsPrefs)
        return RuntimePreferences.read(context).also {
            verify(settingsPrefs, never()).edit()
        }
    }

    @Test fun `missing values use current defaults without inventing persisted auto mode`() {
        val requests = read(emptyMap())
        assertEquals(RuntimeRequest(AnimationLevel.OFF, PreferenceOrigin.CURRENT_DEFAULT), requests.animation)
        assertEquals(RuntimeRequest(false, PreferenceOrigin.CURRENT_DEFAULT), requests.keyGlow)
        assertEquals(RuntimeRequest(true, PreferenceOrigin.CURRENT_DEFAULT), requests.neuralPrediction)
        assertEquals(RuntimeRequest(false, PreferenceOrigin.CURRENT_DEFAULT), requests.voiceCorrection)
    }

    @Test fun `motion and glow are read independently with read only legacy fallback`() {
        for (glow in listOf(false, true)) for (animation in listOf(false, true)) {
            val requests = read(mapOf("key_glow_enabled" to glow, "key_animation_enabled" to animation))
            assertEquals(glow, requests.keyGlow.value)
            assertEquals(if (animation) AnimationLevel.STANDARD else AnimationLevel.OFF, requests.animation.value)
            assertEquals(PreferenceOrigin.SAVED_UNATTRIBUTED, requests.animation.origin)
        }
        val legacy = read(mapOf("key_glow_enabled" to true))
        assertEquals(AnimationLevel.STANDARD, legacy.animation.value)
        assertTrue(legacy.keyGlow.value)
    }

    @Test fun `local voice and online correction are always off`() {
        val requests = read(mapOf("stt_enabled" to true, "stt_use_local" to true,
            "stt_online_plugin_id" to "builtin:doubao_ime"))
        assertEquals(RuntimeRequest(false, PreferenceOrigin.CURRENT_DEFAULT), requests.voiceCorrection)
    }
}
