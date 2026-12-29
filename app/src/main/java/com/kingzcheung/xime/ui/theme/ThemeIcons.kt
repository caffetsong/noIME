package com.kingzcheung.xime.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.keyboard.ToolbarButton
import com.kingzcheung.xime.viewmodel.ShiftMode

/**
 * 设计主题独立矢量图标集（全量惰性单例缓存，渲染期零分配）：
 * - [ThemeIconStyle.ROUNDED_THICK]：柔光·鼠尾草的圆润粗线条轮廓图标（线宽 2.2f，圆头圆角，统一 ~15×15 光学视框）；
 * - [ThemeIconStyle.GEO_THIN]：几何·琥珀的等宽细线条几何图标（线宽 1.75f，利落几何圆弧折角，统一 ~15×15 光学视框）。
 */
internal object ThemeIcons {
    private val ink = SolidColor(Color.Black)
    private const val SAGE_STROKE = 2.2f
    private const val AMBER_STROKE = 1.75f

    private fun vec(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    private fun strokeVec(name: String, width: Float, join: StrokeJoin = StrokeJoin.Round, block: PathBuilder.() -> Unit): ImageVector =
        vec(name) {
            path(
                stroke = ink,
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = join,
                pathBuilder = block,
            )
        }

    private fun PathBuilder.circlePath(cx: Float, cy: Float, r: Float) {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, true, true, cx - r, cy)
        arcTo(r, r, 0f, true, true, cx + r, cy)
    }

    private fun PathBuilder.roundRectPath(l: Float, t: Float, r: Float, b: Float, cr: Float) {
        moveTo(l + cr, t)
        lineTo(r - cr, t)
        quadTo(r, t, r, t + cr)
        lineTo(r, b - cr)
        quadTo(r, b, r - cr, b)
        lineTo(l + cr, b)
        quadTo(l, b, l, b - cr)
        lineTo(l, t + cr)
        quadTo(l, t, l + cr, t)
        close()
    }

    // ── 核心按键动作图标（退格、回车、搜索、发送、完成、下一步、Shift、地球、箭头、刷新、空格、锁） ──

    private val sageBackspace by lazy {
        // 圆润五边形退格标签 + 柔和圆角 ×（光学高宽与重输/回车严格平衡）
        strokeVec("SageBackspace", SAGE_STROKE) {
            moveTo(4.8f, 12.0f)
            lineTo(8.5f, 7.3f)
            quadTo(9.3f, 6.5f, 10.5f, 6.5f)
            lineTo(17.4f, 6.5f)
            quadTo(19.4f, 6.5f, 19.4f, 8.5f)
            lineTo(19.4f, 15.5f)
            quadTo(19.4f, 17.5f, 17.4f, 17.5f)
            lineTo(10.5f, 17.5f)
            quadTo(9.3f, 17.5f, 8.5f, 16.7f)
            close()
            moveTo(11.8f, 10.0f); lineTo(15.8f, 14.0f)
            moveTo(15.8f, 10.0f); lineTo(11.8f, 14.0f)
        }
    }

    private val amberBackspace by lazy {
        strokeVec("AmberBackspace", AMBER_STROKE) {
            moveTo(4.6f, 12.0f)
            lineTo(8.6f, 7.2f)
            quadTo(9.2f, 6.6f, 10.2f, 6.6f)
            lineTo(18.0f, 6.6f)
            quadTo(19.6f, 6.6f, 19.6f, 8.2f)
            lineTo(19.6f, 15.8f)
            quadTo(19.6f, 17.4f, 18.0f, 17.4f)
            lineTo(10.2f, 17.4f)
            quadTo(9.2f, 17.4f, 8.6f, 16.8f)
            close()
            moveTo(11.6f, 9.8f); lineTo(16.0f, 14.2f)
            moveTo(16.0f, 9.8f); lineTo(11.6f, 14.2f)
        }
    }

    private val sageReturn by lazy {
        strokeVec("SageReturn", 2.3f) {
            moveTo(18.0f, 7.6f)
            lineTo(18.0f, 11.4f)
            quadTo(18.0f, 14.2f, 15.2f, 14.2f)
            lineTo(6.6f, 14.2f)
            moveTo(10.2f, 10.6f)
            lineTo(6.4f, 14.2f)
            lineTo(10.2f, 17.8f)
        }
    }

    private val amberReturn by lazy {
        strokeVec("AmberReturn", 1.95f) {
            moveTo(17.8f, 7.8f)
            lineTo(17.8f, 11.4f)
            quadTo(17.8f, 14.0f, 15.2f, 14.0f)
            lineTo(6.8f, 14.0f)
            moveTo(10.2f, 10.6f)
            lineTo(6.6f, 14.0f)
            lineTo(10.2f, 17.4f)
        }
    }

    private fun buildSearch(name: String, w: Float) = strokeVec(name, w) {
        circlePath(10.8f, 10.8f, 5.2f)
        moveTo(14.6f, 14.6f)
        lineTo(19.0f, 19.0f)
    }
    private val sageSearch by lazy { buildSearch("SageSearch", SAGE_STROKE) }
    private val amberSearch by lazy { buildSearch("AmberSearch", AMBER_STROKE) }

    private fun buildSend(name: String, w: Float) = strokeVec(name, w) {
        moveTo(4.6f, 11.5f)
        lineTo(19.2f, 5.4f)
        lineTo(13.8f, 19.2f)
        lineTo(10.7f, 13.3f)
        close()
    }
    private val sageSend by lazy { buildSend("SageSend", SAGE_STROKE) }
    private val amberSend by lazy { buildSend("AmberSend", AMBER_STROKE) }

    private fun buildCheck(name: String, w: Float) = strokeVec(name, w) {
        moveTo(5.2f, 12.6f)
        lineTo(9.8f, 17.2f)
        lineTo(19.0f, 7.4f)
    }
    private val sageCheck by lazy { buildCheck("SageCheck", 2.35f) }
    private val amberCheck by lazy { buildCheck("AmberCheck", 1.95f) }

    private fun buildNext(name: String, w: Float) = strokeVec(name, w) {
        moveTo(5.4f, 12.0f)
        lineTo(18.2f, 12.0f)
        moveTo(13.4f, 7.2f)
        lineTo(18.4f, 12.0f)
        lineTo(13.4f, 16.8f)
    }
    private val sageNext by lazy { buildNext("SageNext", 2.3f) }
    private val amberNext by lazy { buildNext("AmberNext", 1.9f) }

    private fun buildArrowLeft(name: String, w: Float) = strokeVec(name, w) {
        moveTo(14.8f, 6.8f)
        lineTo(9.4f, 12.0f)
        lineTo(14.8f, 17.2f)
    }
    private val sageArrowLeft by lazy { buildArrowLeft("SageArrowLeft", 2.3f) }
    private val amberArrowLeft by lazy { buildArrowLeft("AmberArrowLeft", 1.9f) }

    private fun buildArrowRight(name: String, w: Float) = strokeVec(name, w) {
        moveTo(9.2f, 6.8f)
        lineTo(14.6f, 12.0f)
        lineTo(9.2f, 17.2f)
    }
    private val sageArrowRight by lazy { buildArrowRight("SageArrowRight", 2.3f) }
    private val amberArrowRight by lazy { buildArrowRight("AmberArrowRight", 1.9f) }

    private fun buildRefresh(name: String, w: Float) = strokeVec(name, w) {
        moveTo(18.2f, 10.2f)
        arcTo(6.6f, 6.6f, 0f, true, false, 17.4f, 15.8f)
        moveTo(18.6f, 6.0f)
        lineTo(18.4f, 10.4f)
        lineTo(14.0f, 10.2f)
    }
    private val sageRefresh by lazy { buildRefresh("SageRefresh", SAGE_STROKE) }
    private val amberRefresh by lazy { buildRefresh("AmberRefresh", AMBER_STROKE) }

    private fun buildClose(name: String, w: Float) = strokeVec(name, w) {
        moveTo(6.8f, 6.8f); lineTo(17.2f, 17.2f)
        moveTo(17.2f, 6.8f); lineTo(6.8f, 17.2f)
    }
    private val sageClose by lazy { buildClose("SageClose", 2.25f) }
    private val amberClose by lazy { buildClose("AmberClose", 1.85f) }

    private fun buildHideChevron(name: String, w: Float, doubleArrow: Boolean) = strokeVec(name, w) {
        if (doubleArrow) {
            moveTo(6.8f, 7.6f); lineTo(12.0f, 12.4f); lineTo(17.2f, 7.6f)
            moveTo(6.8f, 12.6f); lineTo(12.0f, 17.4f); lineTo(17.2f, 12.6f)
        } else {
            moveTo(6.6f, 9.6f)
            lineTo(12.0f, 14.8f)
            lineTo(17.4f, 9.6f)
        }
    }
    private val sageHide by lazy { buildHideChevron("SageHide", 2.3f, false) }
    private val sageHideDouble by lazy { buildHideChevron("SageHideDouble", 2.2f, true) }
    private val amberHide by lazy { buildHideChevron("AmberHide", 1.9f, false) }
    private val amberHideDouble by lazy { buildHideChevron("AmberHideDouble", 1.8f, true) }

    private fun buildLock(name: String, w: Float, open: Boolean) = strokeVec(name, w) {
        roundRectPath(6.2f, 11.0f, 17.8f, 19.2f, 2.6f)
        if (open) {
            moveTo(8.6f, 11.0f)
            lineTo(8.6f, 8.2f)
            arcTo(3.4f, 3.4f, 0f, false, true, 15.2f, 7.2f)
        } else {
            moveTo(8.6f, 11.0f)
            lineTo(8.6f, 8.2f)
            arcTo(3.4f, 3.4f, 0f, false, true, 15.4f, 8.2f)
            lineTo(15.4f, 11.0f)
        }
        moveTo(12.0f, 14.4f); lineTo(12.0f, 16.0f)
    }
    private val sageLock by lazy { buildLock("SageLock", SAGE_STROKE, false) }
    private val sageLockOpen by lazy { buildLock("SageLockOpen", SAGE_STROKE, true) }
    private val amberLock by lazy { buildLock("AmberLock", AMBER_STROKE, false) }
    private val amberLockOpen by lazy { buildLock("AmberLockOpen", AMBER_STROKE, true) }

    private fun buildSpaceBar(name: String, w: Float) = strokeVec(name, w) {
        moveTo(5.2f, 10.2f)
        lineTo(5.2f, 13.8f)
        quadTo(5.2f, 15.4f, 6.8f, 15.4f)
        lineTo(17.2f, 15.4f)
        quadTo(18.8f, 15.4f, 18.8f, 13.8f)
        lineTo(18.8f, 10.2f)
    }
    private val sageSpaceBar by lazy { buildSpaceBar("SageSpaceBar", 2.3f) }
    private val amberSpaceBar by lazy { buildSpaceBar("AmberSpaceBar", 1.9f) }

    private val sageShiftOff by lazy {
        vec("SageShiftOff") {
            path(stroke = ink, strokeLineWidth = 2.28f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5.8f, 11.5f)
                lineTo(10.45f, 6.85f)
                quadTo(12.0f, 5.3f, 13.55f, 6.85f)
                lineTo(18.2f, 11.5f)
            }
            path(stroke = ink, strokeLineWidth = 2.32f, strokeLineCap = StrokeCap.Round) {
                moveTo(12.0f, 13.35f)
                lineTo(12.0f, 17.85f)
            }
        }
    }

    private val sageShiftSingle by lazy {
        vec("SageShiftSingle") {
            path(fill = ink, stroke = ink, strokeLineWidth = 2.15f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6.2f, 11.0f)
                lineTo(10.55f, 6.65f)
                quadTo(12.0f, 5.2f, 13.45f, 6.65f)
                lineTo(17.8f, 11.0f)
                close()
            }
            path(stroke = ink, strokeLineWidth = 2.4f, strokeLineCap = StrokeCap.Round) {
                moveTo(12.0f, 13.55f)
                lineTo(12.0f, 18.0f)
            }
        }
    }

    private val sageShiftLocked by lazy {
        vec("SageShiftLocked") {
            path(fill = ink, stroke = ink, strokeLineWidth = 2.05f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6.6f, 10.2f)
                lineTo(10.6f, 6.2f)
                quadTo(12.0f, 4.8f, 13.4f, 6.2f)
                lineTo(17.4f, 10.2f)
                close()
            }
            path(stroke = ink, strokeLineWidth = 2.35f, strokeLineCap = StrokeCap.Round) {
                moveTo(12.0f, 12.65f)
                lineTo(12.0f, 15.85f)
                moveTo(7.8f, 19.0f)
                lineTo(16.2f, 19.0f)
            }
        }
    }

    private val amberShiftOff by lazy {
        strokeVec("AmberShiftOff", 1.8f) {
            moveTo(12.0f, 5.2f)
            lineTo(18.2f, 11.6f)
            lineTo(14.6f, 11.6f)
            lineTo(14.6f, 17.2f)
            quadTo(14.6f, 18.4f, 13.4f, 18.4f)
            lineTo(10.6f, 18.4f)
            quadTo(9.4f, 18.4f, 9.4f, 17.2f)
            lineTo(9.4f, 11.6f)
            lineTo(5.8f, 11.6f)
            close()
        }
    }

    private val amberShiftSingle by lazy {
        vec("AmberShiftSingle") {
            path(fill = ink, stroke = ink, strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12.0f, 5.2f)
                lineTo(18.2f, 11.6f)
                lineTo(14.6f, 11.6f)
                lineTo(14.6f, 18.2f)
                lineTo(9.4f, 18.2f)
                lineTo(9.4f, 11.6f)
                lineTo(5.8f, 11.6f)
                close()
            }
        }
    }

    private val amberShiftLocked by lazy {
        vec("AmberShiftLocked") {
            path(fill = ink, stroke = ink, strokeLineWidth = 1.6f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12.0f, 4.8f)
                lineTo(18.0f, 11.0f)
                lineTo(14.6f, 11.0f)
                lineTo(14.6f, 15.8f)
                lineTo(9.4f, 15.8f)
                lineTo(9.4f, 11.0f)
                lineTo(6.0f, 11.0f)
                close()
            }
            path(stroke = ink, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(8.2f, 19.0f)
                lineTo(15.8f, 19.0f)
            }
        }
    }

    private val sageSymbolMode by lazy {
        vec("SageSymbolMode") {
            path(fill = ink, fillAlpha = 0.11f) {
                moveTo(5.25f, 10.75f); lineTo(5.13f, 11.31f); lineTo(5.17f, 11.71f); lineTo(5.42f, 12.27f)
                lineTo(7.90f, 15.03f); lineTo(8.27f, 15.27f); lineTo(8.90f, 15.42f); lineTo(9.33f, 15.37f)
                lineTo(9.73f, 15.22f); lineTo(10.08f, 14.96f); lineTo(10.35f, 14.62f); lineTo(14.75f, 7.07f)
                lineTo(14.96f, 6.47f); lineTo(14.96f, 6.04f); lineTo(14.85f, 5.65f); lineTo(10.35f, 13.42f)
                lineTo(10.08f, 13.76f); lineTo(9.73f, 14.02f); lineTo(9.33f, 14.17f); lineTo(8.90f, 14.22f)
                lineTo(8.47f, 14.15f); lineTo(8.08f, 13.96f); lineTo(7.74f, 13.68f); lineTo(5.54f, 11.23f)
                close()
            }
            path(fill = ink, fillAlpha = 0.10f) {
                moveTo(18.24f, 16.33f); lineTo(18.53f, 16.04f); lineTo(18.81f, 15.50f); lineTo(18.86f, 14.89f)
                lineTo(18.75f, 14.45f); lineTo(18.53f, 14.84f); lineTo(18.24f, 15.13f); lineTo(11.46f, 20.35f)
                lineTo(11.07f, 20.51f); lineTo(10.65f, 20.57f); lineTo(10.03f, 20.45f); lineTo(9.50f, 20.09f)
                lineTo(9.15f, 19.55f); lineTo(9.04f, 19.93f); lineTo(9.04f, 20.36f); lineTo(9.25f, 20.96f)
                lineTo(9.66f, 21.44f); lineTo(10.23f, 21.72f); lineTo(10.86f, 21.76f); lineTo(11.46f, 21.55f)
                close()
            }
            path(fill = ink, fillAlpha = 0.96f) {
                moveTo(12.36f, 3.77f)
                arcTo(1.62f, 1.62f, 0f, false, true, 14.75f, 5.87f)
                lineTo(10.35f, 13.42f)
                arcTo(1.62f, 1.62f, 0f, false, true, 7.74f, 13.68f)
                lineTo(5.54f, 11.23f)
                arcTo(1.62f, 1.62f, 0f, false, true, 5.76f, 8.87f)
                close()
            }
            path(fill = ink, fillAlpha = 0.40f) {
                moveTo(11.64f, 20.23f)
                arcTo(1.62f, 1.62f, 0f, false, true, 9.25f, 18.13f)
                lineTo(13.65f, 10.58f)
                arcTo(1.62f, 1.62f, 0f, false, true, 16.26f, 10.32f)
                lineTo(18.46f, 12.77f)
                arcTo(1.62f, 1.62f, 0f, false, true, 18.24f, 15.13f)
                close()
            }
        }
    }

    private val sageSpaceChevron by lazy {
        strokeVec("SageSpaceChevron", 2.7f) {
            moveTo(9.6f, 7.3f)
            lineTo(14.3f, 12.0f)
            lineTo(9.6f, 16.7f)
        }
    }

    private fun buildGlobe(name: String, w: Float) = strokeVec(name, w) {
        circlePath(12f, 12f, 7.5f)
        moveTo(4.7f, 12f); lineTo(19.3f, 12f)
        moveTo(12f, 4.5f); curveTo(15.1f, 7.4f, 15.1f, 16.6f, 12f, 19.5f)
        moveTo(12f, 4.5f); curveTo(8.9f, 7.4f, 8.9f, 16.6f, 12f, 19.5f)
    }
    private val sageGlobe by lazy { buildGlobe("SageGlobe", 2.1f) }
    private val amberGlobe by lazy { buildGlobe("AmberGlobe", 1.7f) }

    private val sageExpandChevron by lazy {
        strokeVec("SageExpand", 2.3f) {
            moveTo(6.8f, 9.8f)
            lineTo(12.0f, 14.8f)
            lineTo(17.2f, 9.8f)
        }
    }

    private val amberExpandChevron by lazy {
        strokeVec("AmberExpand", 1.9f, StrokeJoin.Miter) {
            moveTo(7.0f, 9.8f)
            lineTo(12.0f, 14.6f)
            lineTo(17.0f, 9.8f)
        }
    }

    // ── 工具栏与快捷菜单全量图标（统一 14.6~15.2 光学框，无回退 Material 风格割裂） ──

    private val sageEmoji by lazy {
        strokeVec("SageEmoji", SAGE_STROKE) {
            circlePath(12f, 12f, 7.4f)
            moveTo(9.4f, 9.6f); lineTo(9.4f, 11.4f)
            moveTo(14.6f, 9.6f); lineTo(14.6f, 11.4f)
            moveTo(9.0f, 14.3f); quadTo(12f, 16.7f, 15.0f, 14.3f)
        }
    }
    private val amberEmoji by lazy {
        strokeVec("AmberEmoji", AMBER_STROKE) {
            circlePath(12f, 12f, 7.5f)
            moveTo(9.4f, 9.8f); lineTo(9.4f, 10.8f)
            moveTo(14.6f, 9.8f); lineTo(14.6f, 10.8f)
            moveTo(8.8f, 14.2f); quadTo(12f, 16.6f, 15.2f, 14.2f)
        }
    }

    private fun buildSchema(name: String, w: Float, r: Float) = strokeVec(name, w) {
        roundRectPath(4.5f, 5.8f, 19.5f, 18.2f, r)
        moveTo(8.0f, 10.0f); lineTo(9.0f, 10.0f)
        moveTo(11.5f, 10.0f); lineTo(12.5f, 10.0f)
        moveTo(15.0f, 10.0f); lineTo(16.0f, 10.0f)
        moveTo(8.6f, 14.2f); lineTo(15.4f, 14.2f)
    }
    private val sageSchema by lazy { buildSchema("SageSchema", SAGE_STROKE, 3.2f) }
    private val amberSchema by lazy { buildSchema("AmberSchema", AMBER_STROKE, 2.0f) }

    private fun buildClipboard(name: String, w: Float, r: Float) = strokeVec(name, w) {
        moveTo(9.0f, 6.2f)
        lineTo(7.4f, 6.2f)
        quadTo(5.6f, 6.2f, 5.6f, 8.0f)
        lineTo(5.6f, 17.4f)
        quadTo(5.6f, 19.2f, 7.4f, 19.2f)
        lineTo(16.6f, 19.2f)
        quadTo(18.4f, 19.2f, 18.4f, 17.4f)
        lineTo(18.4f, 8.0f)
        quadTo(18.4f, 6.2f, 16.6f, 6.2f)
        lineTo(15.0f, 6.2f)
        roundRectPath(9.0f, 4.6f, 15.0f, 7.6f, r)
        moveTo(8.8f, 11.6f); lineTo(15.2f, 11.6f)
        moveTo(8.8f, 15.0f); lineTo(13.6f, 15.0f)
    }
    private val sageClipboard by lazy { buildClipboard("SageClipboard", SAGE_STROKE, 1.4f) }
    private val amberClipboard by lazy { buildClipboard("AmberClipboard", AMBER_STROKE, 1.0f) }

    private fun buildPhrases(name: String, w: Float, r: Float) = strokeVec(name, w) {
        moveTo(6.4f, 5.0f)
        quadTo(6.4f, 4.6f, 8.2f, 4.6f)
        lineTo(15.8f, 4.6f)
        quadTo(17.6f, 4.6f, 17.6f, 6.4f)
        lineTo(17.6f, 19.2f)
        lineTo(12.0f, 15.4f)
        lineTo(6.4f, 19.2f)
        lineTo(6.4f, 6.4f)
        quadTo(6.4f, 4.6f, 8.2f, 4.6f)
        moveTo(9.4f, 9.2f); lineTo(14.6f, 9.2f)
    }
    private val sagePhrases by lazy { buildPhrases("SagePhrases", SAGE_STROKE, 2.2f) }
    private val amberPhrases by lazy { buildPhrases("AmberPhrases", AMBER_STROKE, 1.4f) }

    private fun buildEditCursor(name: String, w: Float) = strokeVec(name, w) {
        moveTo(12f, 4.8f); lineTo(12f, 19.2f)
        moveTo(4.8f, 12f); lineTo(19.2f, 12f)
        moveTo(9.5f, 7.3f); lineTo(12f, 4.8f); lineTo(14.5f, 7.3f)
        moveTo(9.5f, 16.7f); lineTo(12f, 19.2f); lineTo(14.5f, 16.7f)
        moveTo(7.3f, 9.5f); lineTo(4.8f, 12f); lineTo(7.3f, 14.5f)
        moveTo(16.7f, 9.5f); lineTo(19.2f, 12f); lineTo(16.7f, 14.5f)
    }
    private val sageEdit by lazy { buildEditCursor("SageEdit", 2.1f) }
    private val amberEdit by lazy { buildEditCursor("AmberEdit", 1.7f) }

    private fun buildPencil(name: String, w: Float, withLine: Boolean) = strokeVec(name, w) {
        moveTo(5.4f, 18.6f)
        lineTo(9.4f, 17.8f)
        lineTo(18.2f, 9.0f)
        quadTo(19.0f, 8.2f, 18.2f, 7.4f)
        lineTo(16.6f, 5.8f)
        quadTo(15.8f, 5.0f, 15.0f, 5.8f)
        lineTo(6.2f, 14.6f)
        close()
        if (withLine) {
            moveTo(12.6f, 18.6f); lineTo(18.8f, 18.6f)
        }
    }
    private val sageHandwriting by lazy { buildPencil("SageHandwriting", SAGE_STROKE, true) }
    private val amberHandwriting by lazy { buildPencil("AmberHandwriting", AMBER_STROKE, true) }
    private val sageRailPencil by lazy { buildPencil("SageRailPencil", SAGE_STROKE, false) }
    private val amberRailPencil by lazy { buildPencil("AmberRailPencil", AMBER_STROKE, false) }

    private fun buildVoice(name: String, w: Float, filled: Boolean) = vec(name) {
        if (filled) {
            path(fill = ink) {
                moveTo(9.3f, 7.5f)
                arcTo(2.7f, 2.7f, 0f, false, true, 14.7f, 7.5f)
                lineTo(14.7f, 11.4f)
                arcTo(2.7f, 2.7f, 0f, false, true, 9.3f, 11.4f)
                close()
            }
        } else {
            path(stroke = ink, strokeLineWidth = w, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9.5f, 7.5f)
                arcTo(2.5f, 2.5f, 0f, false, true, 14.5f, 7.5f)
                lineTo(14.5f, 11.4f)
                arcTo(2.5f, 2.5f, 0f, false, true, 9.5f, 11.4f)
                close()
            }
        }
        path(stroke = ink, strokeLineWidth = w, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(6.4f, 11.4f)
            arcTo(5.6f, 5.6f, 0f, false, false, 17.6f, 11.4f)
            moveTo(12.0f, 17.0f); lineTo(12.0f, 19.4f)
            moveTo(9.2f, 19.4f); lineTo(14.8f, 19.4f)
        }
    }
    private val sageVoice by lazy { buildVoice("SageVoice", SAGE_STROKE, false) }
    private val sageVoiceReady by lazy { buildVoice("SageVoiceReady", SAGE_STROKE, true) }
    private val amberVoice by lazy { buildVoice("AmberVoice", AMBER_STROKE, false) }
    private val amberVoiceReady by lazy { buildVoice("AmberVoiceReady", AMBER_STROKE, true) }

    private fun buildSettings(name: String, w: Float) = strokeVec(name, w) {
        circlePath(12f, 12f, 3.2f)
        moveTo(12f, 4.6f); lineTo(12f, 6.5f)
        moveTo(12f, 17.5f); lineTo(12f, 19.4f)
        moveTo(4.6f, 12f); lineTo(6.5f, 12f)
        moveTo(17.5f, 12f); lineTo(19.4f, 12f)
        moveTo(6.8f, 6.8f); lineTo(8.1f, 8.1f)
        moveTo(15.9f, 15.9f); lineTo(17.2f, 17.2f)
        moveTo(17.2f, 6.8f); lineTo(15.9f, 8.1f)
        moveTo(8.1f, 15.9f); lineTo(6.8f, 17.2f)
    }
    private val sageSettings by lazy { buildSettings("SageSettings", SAGE_STROKE) }
    private val amberSettings by lazy { buildSettings("AmberSettings", AMBER_STROKE) }

    private fun buildTune(name: String, w: Float) = strokeVec(name, w) {
        moveTo(4.8f, 8.2f); lineTo(19.2f, 8.2f)
        moveTo(4.8f, 15.8f); lineTo(19.2f, 15.8f)
        moveTo(9.4f, 5.6f); lineTo(9.4f, 10.8f)
        moveTo(14.6f, 13.2f); lineTo(14.6f, 18.4f)
    }
    private val sageTune by lazy { buildTune("SageTune", SAGE_STROKE) }
    private val amberTune by lazy { buildTune("AmberTune", AMBER_STROKE) }

    private fun buildOcr(name: String, w: Float) = strokeVec(name, w) {
        moveTo(4.8f, 8.8f); lineTo(4.8f, 6.6f); quadTo(4.8f, 4.8f, 6.6f, 4.8f); lineTo(8.8f, 4.8f)
        moveTo(15.2f, 4.8f); lineTo(17.4f, 4.8f); quadTo(19.2f, 4.8f, 19.2f, 6.6f); lineTo(19.2f, 8.8f)
        moveTo(19.2f, 15.2f); lineTo(19.2f, 17.4f); quadTo(19.2f, 19.2f, 17.4f, 19.2f); lineTo(15.2f, 19.2f)
        moveTo(8.8f, 19.2f); lineTo(6.6f, 19.2f); quadTo(4.8f, 19.2f, 4.8f, 17.4f); lineTo(4.8f, 15.2f)
        circlePath(12.0f, 12.0f, 3.0f)
    }
    private val sageOcr by lazy { buildOcr("SageOcr", SAGE_STROKE) }
    private val amberOcr by lazy { buildOcr("AmberOcr", AMBER_STROKE) }

    private fun buildSymbol(name: String, w: Float) = strokeVec(name, w) {
        circlePath(12.0f, 12.0f, 7.4f)
        moveTo(9.4f, 9.8f); lineTo(14.6f, 9.8f)
        moveTo(9.4f, 14.2f); lineTo(14.6f, 14.2f)
        moveTo(10.4f, 7.8f); lineTo(9.6f, 16.2f)
        moveTo(14.4f, 7.8f); lineTo(13.6f, 16.2f)
    }
    private val sageSymbol by lazy { buildSymbol("SageSymbol", 2.0f) }
    private val amberSymbol by lazy { buildSymbol("AmberSymbol", 1.65f) }

    private fun buildCaption(name: String, w: Float, r: Float) = strokeVec(name, w) {
        roundRectPath(4.5f, 5.8f, 19.5f, 18.2f, r)
        moveTo(8.0f, 11.0f); lineTo(11.4f, 11.0f)
        moveTo(13.8f, 11.0f); lineTo(16.0f, 11.0f)
        moveTo(8.0f, 14.4f); lineTo(14.2f, 14.4f)
    }
    private val sageCaption by lazy { buildCaption("SageCaption", SAGE_STROKE, 3.0f) }
    private val amberCaption by lazy { buildCaption("AmberCaption", AMBER_STROKE, 2.0f) }

    private fun buildTranscribe(name: String, w: Float) = strokeVec(name, w) {
        moveTo(5.4f, 10.2f); lineTo(5.4f, 13.8f)
        moveTo(8.7f, 7.2f); lineTo(8.7f, 16.8f)
        moveTo(12.0f, 4.8f); lineTo(12.0f, 19.2f)
        moveTo(15.3f, 8.0f); lineTo(15.3f, 16.0f)
        moveTo(18.6f, 10.2f); lineTo(18.6f, 13.8f)
    }
    private val sageTranscribe by lazy { buildTranscribe("SageTranscribe", 2.25f) }
    private val amberTranscribe by lazy { buildTranscribe("AmberTranscribe", 1.85f) }

    private fun buildSound(name: String, w: Float) = strokeVec(name, w) {
        moveTo(5.2f, 9.6f)
        lineTo(8.4f, 9.6f)
        lineTo(12.8f, 5.8f)
        lineTo(12.8f, 18.2f)
        lineTo(8.4f, 14.4f)
        lineTo(5.2f, 14.4f)
        close()
        moveTo(15.8f, 9.2f); arcTo(4.0f, 4.0f, 0f, false, true, 15.8f, 14.8f)
        moveTo(17.8f, 6.8f); arcTo(7.2f, 7.2f, 0f, false, true, 17.8f, 17.2f)
    }
    private val sageSound by lazy { buildSound("SageSound", 2.1f) }
    private val amberSound by lazy { buildSound("AmberSound", 1.7f) }

    private fun buildFloating(name: String, w: Float, r: Float) = strokeVec(name, w) {
        roundRectPath(4.5f, 5.6f, 19.5f, 18.4f, r)
        roundRectPath(11.4f, 11.2f, 17.0f, 15.8f, 1.4f)
    }
    private val sageFloating by lazy { buildFloating("SageFloating", SAGE_STROKE, 3.0f) }
    private val amberFloating by lazy { buildFloating("AmberFloating", AMBER_STROKE, 2.0f) }

    private fun buildOneHanded(name: String, w: Float, r: Float) = strokeVec(name, w) {
        roundRectPath(6.6f, 4.6f, 17.4f, 19.4f, r)
        roundRectPath(9.4f, 11.6f, 15.2f, 16.4f, 1.2f)
    }
    private val sageOneHanded by lazy { buildOneHanded("SageOneHanded", SAGE_STROKE, 2.6f) }
    private val amberOneHanded by lazy { buildOneHanded("AmberOneHanded", AMBER_STROKE, 1.8f) }

    private fun buildGlass(name: String, w: Float) = strokeVec(name, w) {
        circlePath(10.2f, 10.6f, 4.8f)
        circlePath(14.2f, 13.8f, 4.4f)
    }
    private val sageGlass by lazy { buildGlass("SageGlass", 2.1f) }
    private val amberGlass by lazy { buildGlass("AmberGlass", 1.7f) }

    private fun buildIncognito(name: String, w: Float) = strokeVec(name, w) {
        moveTo(4.6f, 12.0f)
        quadTo(12.0f, 5.8f, 19.4f, 12.0f)
        quadTo(12.0f, 18.2f, 4.6f, 12.0f)
        circlePath(12.0f, 12.0f, 2.3f)
        moveTo(5.6f, 18.4f); lineTo(18.4f, 5.6f)
    }
    private val sageIncognito by lazy { buildIncognito("SageIncognito", 2.1f) }
    private val amberIncognito by lazy { buildIncognito("AmberIncognito", 1.7f) }

    private fun buildFullShape(name: String, w: Float, full: Boolean) = vec(name) {
        if (full) {
            path(fill = ink, stroke = ink, strokeLineWidth = w) {
                circlePath(12.0f, 12.0f, 6.6f)
            }
        } else {
            path(stroke = ink, strokeLineWidth = w, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(14.6f, 5.4f)
                arcTo(7.0f, 7.0f, 0f, true, false, 14.6f, 18.6f)
                arcTo(5.2f, 5.2f, 0f, true, true, 14.6f, 5.4f)
                close()
            }
        }
    }
    private val sageFullWidth by lazy { buildFullShape("SageFullWidth", SAGE_STROKE, true) }
    private val sageHalfWidth by lazy { buildFullShape("SageHalfWidth", SAGE_STROKE, false) }
    private val amberFullWidth by lazy { buildFullShape("AmberFullWidth", AMBER_STROKE, true) }
    private val amberHalfWidth by lazy { buildFullShape("AmberHalfWidth", AMBER_STROKE, false) }

    private fun buildDayNight(name: String, w: Float, dark: Boolean) = strokeVec(name, w) {
        if (dark) {
            moveTo(15.6f, 5.4f)
            arcTo(7.2f, 7.2f, 0f, true, false, 18.6f, 15.6f)
            arcTo(5.6f, 5.6f, 0f, false, true, 15.6f, 5.4f)
            close()
        } else {
            circlePath(12.0f, 12.0f, 3.8f)
            moveTo(12f, 4.6f); lineTo(12f, 6.2f)
            moveTo(12f, 17.8f); lineTo(12f, 19.4f)
            moveTo(4.6f, 12f); lineTo(6.2f, 12f)
            moveTo(17.8f, 12f); lineTo(19.4f, 12f)
            moveTo(6.8f, 6.8f); lineTo(8.0f, 8.0f)
            moveTo(16.0f, 16.0f); lineTo(17.2f, 17.2f)
            moveTo(17.2f, 6.8f); lineTo(16.0f, 8.0f)
            moveTo(8.0f, 16.0f); lineTo(6.8f, 17.2f)
        }
    }
    private val sageDarkMode by lazy { buildDayNight("SageDarkMode", SAGE_STROKE, true) }
    private val sageLightMode by lazy { buildDayNight("SageLightMode", SAGE_STROKE, false) }
    private val amberDarkMode by lazy { buildDayNight("AmberDarkMode", AMBER_STROKE, true) }
    private val amberLightMode by lazy { buildDayNight("AmberLightMode", AMBER_STROKE, false) }

    private fun buildArrange(name: String, w: Float, r: Float) = strokeVec(name, w) {
        roundRectPath(4.8f, 4.8f, 10.6f, 10.6f, r)
        roundRectPath(13.4f, 4.8f, 19.2f, 10.6f, r)
        roundRectPath(4.8f, 13.4f, 10.6f, 19.2f, r)
        roundRectPath(13.4f, 13.4f, 19.2f, 19.2f, r)
    }
    private val sageArrange by lazy { buildArrange("SageArrange", 2.1f, 1.8f) }
    private val amberArrange by lazy { buildArrange("AmberArrange", 1.7f, 1.2f) }

    private fun buildGlide(name: String, w: Float) = strokeVec(name, w) {
        moveTo(5.2f, 16.8f)
        curveTo(5.2f, 10.4f, 13.6f, 14.6f, 12.6f, 8.8f)
        curveTo(12.0f, 5.4f, 17.8f, 5.8f, 18.8f, 9.6f)
        circlePath(18.2f, 16.6f, 1.5f)
    }
    private val sageGlide by lazy { buildGlide("SageGlide", SAGE_STROKE) }
    private val amberGlide by lazy { buildGlide("AmberGlide", AMBER_STROKE) }

    private fun buildSwipeKey(name: String, w: Float, r: Float) = strokeVec(name, w) {
        roundRectPath(4.8f, 6.4f, 15.2f, 17.6f, r)
        moveTo(11.4f, 12.0f); lineTo(19.2f, 12.0f)
        moveTo(16.2f, 9.0f); lineTo(19.4f, 12.0f); lineTo(16.2f, 15.0f)
    }
    private val sageSwipeKey by lazy { buildSwipeKey("SageSwipeKey", 2.1f, 2.4f) }
    private val amberSwipeKey by lazy { buildSwipeKey("AmberSwipeKey", 1.7f, 1.6f) }

    private fun buildTranslate(name: String, w: Float) = strokeVec(name, w) {
        moveTo(4.6f, 7.2f); lineTo(13.8f, 7.2f)
        moveTo(9.2f, 4.8f); lineTo(9.2f, 7.2f)
        moveTo(6.4f, 7.2f); quadTo(7.4f, 12.2f, 12.6f, 14.6f)
        moveTo(12.0f, 7.2f); quadTo(10.6f, 12.2f, 5.4f, 14.6f)
        moveTo(12.8f, 19.2f); lineTo(16.0f, 11.2f); lineTo(19.2f, 19.2f)
        moveTo(13.9f, 16.8f); lineTo(18.1f, 16.8f)
    }
    private val sageTranslate by lazy { buildTranslate("SageTranslate", 2.05f) }
    private val amberTranslate by lazy { buildTranslate("AmberTranslate", 1.65f) }

    private fun buildFlickDisc(name: String, w: Float) = strokeVec(name, w) {
        circlePath(12.0f, 12.0f, 7.4f)
        circlePath(12.0f, 12.0f, 2.0f)
        moveTo(12.0f, 4.6f); lineTo(12.0f, 7.2f)
        moveTo(12.0f, 16.8f); lineTo(12.0f, 19.4f)
        moveTo(4.6f, 12.0f); lineTo(7.2f, 12.0f)
        moveTo(16.8f, 12.0f); lineTo(19.4f, 12.0f)
    }
    private val sageFlickDisc by lazy { buildFlickDisc("SageFlickDisc", 2.1f) }
    private val amberFlickDisc by lazy { buildFlickDisc("AmberFlickDisc", 1.7f) }

    private fun buildTypoReport(name: String, w: Float) = strokeVec(name, w) {
        moveTo(12.0f, 5.0f)
        lineTo(19.4f, 18.4f)
        lineTo(4.6f, 18.4f)
        close()
        moveTo(12.0f, 10.0f); lineTo(12.0f, 13.4f)
        moveTo(12.0f, 16.0f); lineTo(12.0f, 16.2f)
    }
    private val sageTypoReport by lazy { buildTypoReport("SageTypoReport", 2.15f) }
    private val amberTypoReport by lazy { buildTypoReport("AmberTypoReport", 1.75f) }

    private fun buildFeedbackLog(name: String, w: Float) = strokeVec(name, w) {
        roundRectPath(7.6f, 8.2f, 16.4f, 18.6f, 4.2f)
        moveTo(9.6f, 8.0f); arcTo(2.4f, 2.4f, 0f, false, true, 14.4f, 8.0f)
        moveTo(5.0f, 11.0f); lineTo(7.6f, 11.0f)
        moveTo(16.4f, 11.0f); lineTo(19.0f, 11.0f)
        moveTo(4.8f, 15.0f); lineTo(7.6f, 15.0f)
        moveTo(16.4f, 15.0f); lineTo(19.2f, 15.0f)
    }
    private val sageFeedbackLog by lazy { buildFeedbackLog("SageFeedbackLog", 2.1f) }
    private val amberFeedbackLog by lazy { buildFeedbackLog("AmberFeedbackLog", 1.7f) }

    private fun buildAiReply(name: String, w: Float, r: Float) = strokeVec(name, w) {
        moveTo(6.8f, 5.4f)
        lineTo(17.2f, 5.4f)
        quadTo(19.2f, 5.4f, 19.2f, 7.4f)
        lineTo(19.2f, 14.2f)
        quadTo(19.2f, 16.2f, 17.2f, 16.2f)
        lineTo(10.6f, 16.2f)
        lineTo(6.4f, 19.2f)
        lineTo(6.4f, 16.2f)
        quadTo(4.8f, 16.2f, 4.8f, 14.2f)
        lineTo(4.8f, 7.4f)
        quadTo(4.8f, 5.4f, 6.8f, 5.4f)
        moveTo(12.6f, 8.2f); lineTo(10.4f, 11.2f); lineTo(13.4f, 11.2f); lineTo(11.4f, 14.0f)
    }
    private val sageAiReply by lazy { buildAiReply("SageAiReply", 2.05f, 2.4f) }
    private val amberAiReply by lazy { buildAiReply("AmberAiReply", 1.65f, 1.8f) }

    private fun buildAiRewrite(name: String, w: Float) = strokeVec(name, w) {
        moveTo(5.2f, 18.8f); lineTo(15.2f, 8.8f)
        moveTo(13.0f, 11.0f); lineTo(15.0f, 9.0f)
        moveTo(17.0f, 4.6f); lineTo(17.0f, 8.6f)
        moveTo(15.0f, 6.6f); lineTo(19.0f, 6.6f)
        moveTo(8.0f, 5.4f); lineTo(8.0f, 8.2f)
        moveTo(6.6f, 6.8f); lineTo(9.4f, 6.8f)
        moveTo(17.4f, 13.8f); lineTo(17.4f, 16.6f)
        moveTo(16.0f, 15.2f); lineTo(18.8f, 15.2f)
    }
    private val sageAiRewrite by lazy { buildAiRewrite("SageAiRewrite", 2.1f) }
    private val amberAiRewrite by lazy { buildAiRewrite("AmberAiRewrite", 1.7f) }

    // ── 对外查询入口 ────────────────────────────────────────────────────────

    fun backspace(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageBackspace
        ThemeIconStyle.GEO_THIN -> amberBackspace
        null -> null
    }

    fun shift(mode: ShiftMode, style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> when (mode) {
            ShiftMode.OFF -> sageShiftOff
            ShiftMode.CAPS -> sageShiftLocked
            else -> sageShiftSingle
        }
        ThemeIconStyle.GEO_THIN -> when (mode) {
            ShiftMode.OFF -> amberShiftOff
            ShiftMode.CAPS -> amberShiftLocked
            else -> amberShiftSingle
        }
        null -> null
    }

    fun action(text: String, style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> when (text) {
            "删除" -> sageBackspace
            "搜索" -> sageSearch
            "发送" -> sageSend
            "下一步", "下一个" -> sageNext
            "确定", "完成", "前往" -> sageCheck
            else -> sageReturn
        }
        ThemeIconStyle.GEO_THIN -> when (text) {
            "删除" -> amberBackspace
            "搜索" -> amberSearch
            "发送" -> amberSend
            "下一步", "下一个" -> amberNext
            "确定", "完成", "前往" -> amberCheck
            else -> amberReturn
        }
        null -> null
    }

    fun globe(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageGlobe
        ThemeIconStyle.GEO_THIN -> amberGlobe
        null -> null
    }

    fun expandChevron(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageExpandChevron
        ThemeIconStyle.GEO_THIN -> amberExpandChevron
        null -> null
    }

    fun hideKeyboard(voiceSticky: Boolean, style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> if (voiceSticky) sageHideDouble else sageHide
        ThemeIconStyle.GEO_THIN -> if (voiceSticky) amberHideDouble else amberHide
        null -> null
    }

    fun back(style: ThemeIconStyle?): ImageVector? = arrowLeft(style)

    fun arrowLeft(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageArrowLeft
        ThemeIconStyle.GEO_THIN -> amberArrowLeft
        null -> null
    }

    fun arrowRight(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageArrowRight
        ThemeIconStyle.GEO_THIN -> amberArrowRight
        null -> null
    }

    fun close(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageClose
        ThemeIconStyle.GEO_THIN -> amberClose
        null -> null
    }

    fun check(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageCheck
        ThemeIconStyle.GEO_THIN -> amberCheck
        null -> null
    }

    fun search(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageSearch
        ThemeIconStyle.GEO_THIN -> amberSearch
        null -> null
    }

    fun railEdit(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageRailPencil
        ThemeIconStyle.GEO_THIN -> amberRailPencil
        null -> null
    }

    fun lock(open: Boolean, style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> if (open) sageLockOpen else sageLock
        ThemeIconStyle.GEO_THIN -> if (open) amberLockOpen else amberLock
        null -> null
    }

    fun spaceBar(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageSpaceBar
        ThemeIconStyle.GEO_THIN -> amberSpaceBar
        null -> null
    }

    fun refresh(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageRefresh
        ThemeIconStyle.GEO_THIN -> amberRefresh
        null -> null
    }

    fun symbolMode(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageSymbolMode
        ThemeIconStyle.GEO_THIN, null -> null
    }

    fun spaceChevron(style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> sageSpaceChevron
        ThemeIconStyle.GEO_THIN, null -> null
    }

    fun ownPlugin(buttonId: String, style: ThemeIconStyle?): ImageVector? = when (style) {
        ThemeIconStyle.ROUNDED_THICK -> when (buttonId) {
            "com.kingzcheung.xime.plugin.ai_reply:open" -> sageAiReply
            "com.kingzcheung.xime.plugin.ai_rewrite:open" -> sageAiRewrite
            "com.kingzcheung.xime.plugin.translate:open" -> sageTranslate
            else -> null
        }
        ThemeIconStyle.GEO_THIN -> when (buttonId) {
            "com.kingzcheung.xime.plugin.ai_reply:open" -> amberAiReply
            "com.kingzcheung.xime.plugin.ai_rewrite:open" -> amberAiRewrite
            "com.kingzcheung.xime.plugin.translate:open" -> amberTranslate
            else -> null
        }
        null -> null
    }

    fun toolbar(button: ToolbarButton, active: Boolean, voiceReady: Boolean, style: ThemeIconStyle?): ImageVector? =
        when (style) {
            ThemeIconStyle.ROUNDED_THICK -> when (button) {
                ToolbarButton.EMOJI -> sageEmoji
                ToolbarButton.CLIPBOARD -> sageClipboard
                ToolbarButton.OCR -> sageOcr
                ToolbarButton.SCHEMA -> sageSchema
                ToolbarButton.SYMBOL -> sageSymbol
                ToolbarButton.FLOAT -> sageTune
                ToolbarButton.HANDWRITING_LOOKUP -> sageHandwriting
                ToolbarButton.EDIT -> sageEdit
                ToolbarButton.VOICE -> if (active || voiceReady) sageVoiceReady else sageVoice
                ToolbarButton.SETTINGS -> sageSettings
                ToolbarButton.CAPTION -> sageCaption
                ToolbarButton.TRANSCRIBE -> sageTranscribe
                ToolbarButton.SOUND -> sageSound
                ToolbarButton.FLOATING -> sageFloating
                ToolbarButton.ONE_HANDED -> sageOneHanded
                ToolbarButton.GLASS -> sageGlass
                ToolbarButton.INCOGNITO -> sageIncognito
                ToolbarButton.FULL_SHAPE -> if (active) sageFullWidth else sageHalfWidth
                ToolbarButton.TRADITIONAL -> null
                ToolbarButton.GLIDE -> sageGlide
                ToolbarButton.T9_FLICK, ToolbarButton.FOURTEEN_SWIPE -> sageSwipeKey
                ToolbarButton.KANA_HINTS -> sageTranslate
                ToolbarButton.FLICK_DISC -> sageFlickDisc
                ToolbarButton.TYPO_REPORT -> sageTypoReport
                ToolbarButton.FEEDBACK_LOG -> sageFeedbackLog
                ToolbarButton.PHRASES -> sagePhrases
                ToolbarButton.DAY_NIGHT -> if (active) sageDarkMode else sageLightMode
                ToolbarButton.ARRANGE -> sageArrange
            }
            ThemeIconStyle.GEO_THIN -> when (button) {
                ToolbarButton.EMOJI -> amberEmoji
                ToolbarButton.CLIPBOARD -> amberClipboard
                ToolbarButton.OCR -> amberOcr
                ToolbarButton.SCHEMA -> amberSchema
                ToolbarButton.SYMBOL -> amberSymbol
                ToolbarButton.FLOAT -> amberTune
                ToolbarButton.HANDWRITING_LOOKUP -> amberHandwriting
                ToolbarButton.EDIT -> amberEdit
                ToolbarButton.VOICE -> if (active || voiceReady) amberVoiceReady else amberVoice
                ToolbarButton.SETTINGS -> amberSettings
                ToolbarButton.CAPTION -> amberCaption
                ToolbarButton.TRANSCRIBE -> amberTranscribe
                ToolbarButton.SOUND -> amberSound
                ToolbarButton.FLOATING -> amberFloating
                ToolbarButton.ONE_HANDED -> amberOneHanded
                ToolbarButton.GLASS -> amberGlass
                ToolbarButton.INCOGNITO -> amberIncognito
                ToolbarButton.FULL_SHAPE -> if (active) amberFullWidth else amberHalfWidth
                ToolbarButton.TRADITIONAL -> null
                ToolbarButton.GLIDE -> amberGlide
                ToolbarButton.T9_FLICK, ToolbarButton.FOURTEEN_SWIPE -> amberSwipeKey
                ToolbarButton.KANA_HINTS -> amberTranslate
                ToolbarButton.FLICK_DISC -> amberFlickDisc
                ToolbarButton.TYPO_REPORT -> amberTypoReport
                ToolbarButton.FEEDBACK_LOG -> amberFeedbackLog
                ToolbarButton.PHRASES -> amberPhrases
                ToolbarButton.DAY_NIGHT -> if (active) amberDarkMode else amberLightMode
                ToolbarButton.ARRANGE -> amberArrange
            }
            null -> null
        }
}
