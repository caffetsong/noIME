package com.kingzcheung.xime.ocr

import android.app.Application
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** #721：读相册图片时系统弹窗把键盘挤掉，点完允许要能接着用刚选的图片；别的收键盘照旧清掉。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class OcrGalleryWaitTest {
    @After fun clear() {
        OcrGallerySelection.uri.value = null
        OcrGallerySelection.unreadSince = null
    }

    @Test fun waitsOnlyWhileAnotherWindowInterruptsAnUnreadImage() {
        assertFalse("没选图片", OcrGallerySelection.waitsForReturn(1_000, hostFocused = false))
        OcrGallerySelection.uri.value = Uri.parse("content://media/1")
        OcrGallerySelection.unreadSince = 1_000
        assertTrue("弹窗抢走焦点", OcrGallerySelection.waitsForReturn(2_000, hostFocused = false))
        assertFalse("用户自己收键盘", OcrGallerySelection.waitsForReturn(2_000, hostFocused = true))
        assertFalse("过了很久没回来", OcrGallerySelection.waitsForReturn(120_000, hostFocused = false))
        OcrGallerySelection.unreadSince = null
        assertFalse("图片已经读出来", OcrGallerySelection.waitsForReturn(2_000, hostFocused = false))
    }
}
