package com.kingzcheung.xime.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.kingzcheung.xime.settings.IncognitoState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PersonalKaomojiTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Test fun strictValidationAcceptsKaomojiAndRejectsProseLinksNumbersAndPureEmoji() {
        val validSamples = listOf(
            "( ᗜ ˬ ᗜ )",
            "（ ᗜ ‸ ᗜ ）",
            "( ˘ ᵕ ˘ )",
            "ᐢ. .ᐢ",
            "ʕ •ᴥ• ʔ",
            "૮ • ﻌ • ა",
            "(ʘ‿ʘ)ノ🌙",
            ":-)",
            ";-)",
            "8-)",
            "QAQ",
            "QwQ",
            "OwO",
            "orz",
            "(个_个)",
            "m(_ _)m",
            "(－ω－) zzZ",
        )
        for (face in validSamples) {
            val res = PersonalKaomoji.validate(face)
            assertTrue("Expected valid kaomoji: $face, got $res", res is PersonalKaomoji.ValidationResult.Valid)
        }

        val proseAndInvalid = listOf(
            "反馈，中英翻译是错的",
            "今天天气真好！",
            "（测试）",
            "（好）",
            "【通知】",
            "我！",
            "Hello, world!",
            "(ok)",
            "ok!",
            "v1.16.11",
            "a_b",
            "こんにちは、元気ですか？",
            "https://github.com/Cyletix/CyIME",
            "www.example.com",
            "test@example.com",
            "123456",
            "2026-12-12",
            "12:30",
            "$99.99",
            "(123)",
            "1 + 1 = 2",
            "???",
            "...",
            "()",
            "😀",
            "😀😂",
            "delete",
        )
        for (invalid in proseAndInvalid) {
            val res = PersonalKaomoji.validate(invalid)
            assertEquals(
                "Expected NOT_KAOMOJI for '$invalid', got $res",
                PersonalKaomoji.ValidationResult.Invalid(PersonalKaomoji.RejectReason.NOT_KAOMOJI),
                res,
            )
            assertTrue(PersonalKaomoji.add(app, invalid).isEmpty())
        }

        assertEquals(
            PersonalKaomoji.ValidationResult.Invalid(PersonalKaomoji.RejectReason.EMPTY),
            PersonalKaomoji.validate("   "),
        )
        assertEquals(
            PersonalKaomoji.ValidationResult.Invalid(PersonalKaomoji.RejectReason.MULTILINE),
            PersonalKaomoji.validate("( ᗜ ˬ ᗜ )\n( ˘ ᵕ ˘ )"),
        )
        assertEquals(
            PersonalKaomoji.ValidationResult.Invalid(PersonalKaomoji.RejectReason.TOO_LONG),
            PersonalKaomoji.validate("☆".repeat(49)),
        )

        val face = "( ᗜ ˬ ᗜ )☆"
        try {
            IncognitoState.manual = true
            assertEquals(
                PersonalKaomoji.ValidationResult.Invalid(PersonalKaomoji.RejectReason.PRIVATE_MODE),
                PersonalKaomoji.validate(app, face),
            )
            assertTrue(PersonalKaomoji.add(app, face).isEmpty())
        } finally {
            IncognitoState.manual = false
        }
    }

    @Test fun userEntriesAreIndependentOfRecentsAndBuiltIns() {
        val face = "(ʘ‿ʘ)ノ🌙"
        val builtin = KaomojiData.categories.first().faces.first()
        val key = RecentUsageStore.KEY_RECENT_KAOMOJI
        PersonalKaomoji.add(app, face)
        assertEquals(
            PersonalKaomoji.ValidationResult.Invalid(PersonalKaomoji.RejectReason.DUPLICATE),
            PersonalKaomoji.validate(app, face),
        )
        PersonalKaomoji.add(app, face)
        PersonalKaomoji.add(app, builtin)
        assertEquals(listOf(builtin, face), PersonalKaomoji.get(app))
        assertTrue(RecentUsageStore.get(app, key).isEmpty())
        RecentUsageStore.record(app, key, builtin)
        RecentUsageStore.record(app, key, face)
        PersonalKaomoji.remove(app, face)
        PersonalKaomoji.remove(app, builtin)
        assertEquals(listOf(builtin), RecentUsageStore.get(app, key))
        assertTrue(PersonalKaomoji.get(app).isEmpty())
    }
}
