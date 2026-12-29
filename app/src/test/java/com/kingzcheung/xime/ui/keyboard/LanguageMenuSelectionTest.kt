package com.kingzcheung.xime.ui.keyboard

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.kingzcheung.xime.settings.SchemaInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageMenuSelectionTest {
    private val schemas = (0..9).map { SchemaInfo("schema_$it", "同名方案", "", "", "") }
    private val viewport = Rect(100f, 200f, 300f, 400f)

    @Test
    fun `same display names select distinct schema ids`() {
        assertEquals("schema_0", languageMenuSelection(schemas, Offset(150f, 220f), viewport, 0, 50f))
        assertEquals("schema_1", languageMenuSelection(schemas, Offset(150f, 270f), viewport, 0, 50f))
    }

    @Test
    fun `scrolled menu can reach schemas beyond the initially visible rows`() {
        assertEquals("schema_7", languageMenuSelection(schemas, Offset(150f, 270f), viewport, 300, 50f))
    }

    @Test
    fun `outside before entering the menu does not select`() {
        for (point in listOf(Offset(99f, 220f), Offset(301f, 220f), Offset(150f, 199f), Offset(150f, 401f))) {
            assertNull(languageMenuSelection(schemas, point, viewport, 0, 50f))
        }
    }

    @Test
    fun `empty or unmeasured menu cannot switch schemas`() {
        assertNull(languageMenuSelection(emptyList(), Offset(150f, 220f), viewport, 0, 50f))
        assertNull(languageMenuSelection(schemas, Offset(150f, 220f), viewport, 0, 0f))
        assertNull(languageMenuSelection(schemas, Offset.Zero, Rect.Zero, 0, 50f))
    }
    /**
     * 12-14：滑出列表（上下左右哪边都一样）就什么都不指，松手 = 取消。
     * 原来进过列表后竖着滑出去算第一/最后一行、横着滑出去留着上一行，松手就换了语言，没法反悔。
     */
    @Test fun `sliding out of the menu on any side points at nothing`() {
        for (point in listOf(Offset(150f, -10000f), Offset(150f, 199f), Offset(150f, 400f), Offset(150f, 10000f),
            Offset(-500f, -100f), Offset(1000f, 500f), Offset(99f, 270f), Offset(300f, 270f))) {
            assertNull("$point", languageMenuSelection(schemas, point, viewport, 0, 50f))
            assertNull("$point", languageMenuSelection(schemas, point, viewport, 300, 50f))
        }
    }

    @Test fun `returning into the menu follows the pointer again`() {
        assertNull(languageMenuSelection(schemas, Offset(1000f, 500f), viewport, 0, 50f))
        assertEquals("schema_2", languageMenuSelection(schemas, Offset(150f, 320f), viewport, 0, 50f))
    }

    /** 长列表往下翻：手指停在列表下边以内那一条，滚到底能指到最后一种语言。 */
    @Test fun `edge band inside the menu reaches rows beyond the first screen`() {
        assertEquals("schema_3", languageMenuSelection(schemas, Offset(150f, 399f), viewport, 0, 50f))
        assertEquals("schema_9", languageMenuSelection(schemas, Offset(150f, 399f), viewport, 300, 50f))
        assertEquals("schema_0", languageMenuSelection(schemas, Offset(150f, 200f), viewport, 0, 50f))
    }

    @Test fun `release outcome`() {
        assertEquals(LanguageMenuRelease.Choose("schema_1"), languageMenuRelease("schema_1", entered = true))
        assertEquals(LanguageMenuRelease.Choose("schema_1"), languageMenuRelease("schema_1", entered = false))
        // 进过列表又滑出去松手：取消，菜单关掉，不换语言。
        assertEquals(LanguageMenuRelease.Cancel, languageMenuRelease(null, entered = true))
        // 弹出后还没进过列表就松手：菜单留着再点一项（用户 10-24 定），点外面/按返回能关。
        assertEquals(LanguageMenuRelease.KeepOpen, languageMenuRelease(null, entered = false))
    }

    @Test fun `invalid pointer and stale selection cannot trigger a switch`() {
        assertNull(languageMenuSelection(schemas, Offset.Unspecified, viewport, 0, 50f))
        assertNull(languageMenuSelection(schemas, Offset(150f, -10f), viewport, 0, 50f))
    }}
