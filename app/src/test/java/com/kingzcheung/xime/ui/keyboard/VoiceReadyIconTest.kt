package com.kingzcheung.xime.ui.keyboard

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicNone
import com.kingzcheung.xime.keyboard.ToolbarButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class VoiceReadyIconTest {
    @Test fun `unloaded voice uses hollow mic and ready or active uses matching solid mic`() {
        assertEquals(Icons.Outlined.MicNone, ToolbarButton.VOICE.icon)
        assertEquals(Icons.Outlined.MicNone, builtinStateIcon(ToolbarButton.VOICE, active = false, voiceReady = false))
        assertEquals(Icons.Outlined.Mic, builtinStateIcon(ToolbarButton.VOICE, active = false, voiceReady = true))
        assertEquals(Icons.Outlined.Mic, builtinStateIcon(ToolbarButton.VOICE, active = true, voiceReady = false))
        assertEquals(Icons.Outlined.Mic, builtinStateIcon(ToolbarButton.VOICE, active = true, voiceReady = true))
        assertNotEquals(VoiceMicUnloadedIcon, VoiceMicLoadedIcon)
    }

    @Test fun `hollow and solid mic share identical viewport and intrinsic dimensions`() {
        assertEquals(VoiceMicUnloadedIcon.defaultWidth, VoiceMicLoadedIcon.defaultWidth)
        assertEquals(VoiceMicUnloadedIcon.defaultHeight, VoiceMicLoadedIcon.defaultHeight)
        assertEquals(VoiceMicUnloadedIcon.viewportWidth, VoiceMicLoadedIcon.viewportWidth, 0f)
        assertEquals(VoiceMicUnloadedIcon.viewportHeight, VoiceMicLoadedIcon.viewportHeight, 0f)
    }

    @Test fun `voiceReady flag never alters non-voice toolbar buttons`() {
        for (button in ToolbarButton.entries) {
            if (button == ToolbarButton.VOICE) continue
            assertEquals(button.name, builtinStateIcon(button, active = false, voiceReady = false),
                builtinStateIcon(button, active = false, voiceReady = true))
        }
    }
}
