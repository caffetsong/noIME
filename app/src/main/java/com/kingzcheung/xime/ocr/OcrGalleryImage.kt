package com.kingzcheung.xime.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow

/** URI only: the IME owns the bounded decoded image, not an Activity or a global bitmap. */
internal object OcrGallerySelection {
    val uri = MutableStateFlow<Uri?>(null)

    /** 选好图片、还没读出来的时刻（开机后的毫秒）；读出来或读不了以后是 null。 */
    @Volatile var unreadSince: Long? = null

    private const val WAIT_MS = 60_000L

    /**
     * 键盘收起时要不要留着选好的图片等键盘回来（#721）：读图片时有的系统（HyperOS 的「安全访问」）会弹窗问一句，
     * 弹窗拿走焦点，键盘跟着收起，以前图片就此清掉，点完允许再打开什么都没有。
     * 只认这一种：图片还没读出来，焦点不在我们这个透明页上（用户自己收键盘时焦点还在），而且刚选不久。
     */
    fun waitsForReturn(now: Long, hostFocused: Boolean): Boolean =
        !hostFocused && uri.value != null && unreadSince?.let { now - it in 0..WAIT_MS } == true
}

internal fun loadOcrGalleryImage(context: Context, uri: Uri): Bitmap {
    val resolver = context.contentResolver
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        val maxSide = maxOf(info.size.width, info.size.height)
        val ratio = minOf(1f, 2048f / maxSide)
        decoder.setTargetSize((info.size.width * ratio).toInt().coerceAtLeast(1), (info.size.height * ratio).toInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
}

internal fun cropGalleryStrip(image: Bitmap, vw: Int, vh: Int, transform: OcrImageTransform,
                              frame: OcrScanFrame = OcrScanGeometry.TEXT): Bitmap {
    val output = OcrImageGeometry.output(image.width, image.height, vw, vh, transform, frame)
    return Bitmap.createBitmap(output.width, output.height, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val matrix = Matrix().apply { setScale(output.scale, output.scale); postTranslate(output.left, output.top) }
        canvas.drawBitmap(image, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }
}
