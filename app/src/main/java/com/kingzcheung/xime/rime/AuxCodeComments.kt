package com.kingzcheung.xime.rime

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import com.kingzcheung.xime.settings.CandidateCommentContent
import com.kingzcheung.xime.settings.CandidateCommentMode
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.SpellingPatches
import com.kingzcheung.xime.util.FileLogger
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 候选注释的「辅助码」模式（#910）：
 * - 用户在「辅助码 → 形码表」选了自然码 / 小鹤形码时，仅按需加载对应约 58 KB 形码表并在展示层标注；
 * - 未选内置形码表时保持 Rime 方案原注释（支持第三方方案自带 helpcode / hint / 编码提示）；
 * - 仅改候选显示注释，不改内部候选文本与 Rime 解码热路径。
 */
internal object AuxCodeComments {
    private const val TAG = "AuxCodeComments"
    private const val MAX_WORD_CODEPOINTS = 3

    private val revisionState = mutableIntStateOf(0)
    @Volatile private var table: Map<String, List<String>>? = null
    @Volatile private var loadedSchema: String? = null
    @Volatile private var activeMode = false
    private val loading = AtomicBoolean(false)

    /** 形码表加载或卸载时递增，供候选栏 / 展开页 / 实体键盘浮条重组。 */
    val revision: Int get() = revisionState.intValue

    /** 仅当「候选注释内容 = 辅助码」且内置形码表已加载时由本地形码表接管；未选形码表时保留方案原注释。 */
    val isActive: Boolean get() = activeMode && table != null

    fun prepare(context: Context) {
        val wanted = SettingsPreferences.candidateCommentContent(context) == CandidateCommentContent.AUX_CODE &&
            SettingsPreferences.candidateCommentMode(context) != CandidateCommentMode.HIDE
        val schema = if (wanted) SpellingPatches.auxCode(context)?.schemaId else null
        if (!wanted || schema == null) {
            if (activeMode != wanted || table != null || loadedSchema != null) {
                table = null
                loadedSchema = null
                activeMode = wanted
                revisionState.intValue++
            }
            return
        }
        activeMode = true
        if (loadedSchema == schema && table != null) return
        if (!loading.compareAndSet(false, true)) return
        val app = context.applicationContext
        thread(name = "aux-code-comments", isDaemon = true) {
            try {
                val loaded = AuxCodeTables.loadShapeDict({ app.assets.open(it) }, schema)
                val stillWanted = SettingsPreferences.candidateCommentContent(app) == CandidateCommentContent.AUX_CODE &&
                    SettingsPreferences.candidateCommentMode(app) != CandidateCommentMode.HIDE &&
                    SpellingPatches.auxCode(app)?.schemaId == schema
                if (stillWanted) {
                    table = loaded
                    loadedSchema = schema
                    activeMode = true
                } else {
                    table = null
                    loadedSchema = null
                    activeMode = SettingsPreferences.candidateCommentContent(app) == CandidateCommentContent.AUX_CODE &&
                        SettingsPreferences.candidateCommentMode(app) != CandidateCommentMode.HIDE
                }
                revisionState.intValue++
            } catch (error: Exception) {
                FileLogger.w(TAG, "辅助码注释表加载失败：$schema - ${error.message}")
            } finally {
                loading.set(false)
            }
        }
    }

    fun annotate(texts: List<String>, comments: List<String>): List<String> =
        if (!activeMode) comments else annotate(table, texts, comments)

    fun annotate(text: String, comment: String): String =
        if (!activeMode) comment else annotate(table, listOf(text), listOf(comment)).first()

    internal fun annotate(shapes: Map<String, List<String>>?, texts: List<String>, comments: List<String>): List<String> {
        if (shapes == null) return comments
        return texts.mapIndexed { index, text ->
            val note = comments.getOrNull(index)
            if (note == "时间戳") note else hintFor(shapes, text).orEmpty()
        }
    }

    internal fun hintFor(shapes: Map<String, List<String>>, text: String): String? {
        if (text.isEmpty() || text.any { it.code < 0x80 }) return null
        val count = text.codePointCount(0, text.length)
        if (count == 1) return shapes[text]?.joinToString("/")?.takeIf { it.isNotEmpty() }
        if (count > MAX_WORD_CODEPOINTS) return null
        val parts = ArrayList<String>(count)
        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            val len = Character.charCount(cp)
            val code = shapes[text.substring(offset, offset + len)]?.firstOrNull() ?: return null
            parts += code
            offset += len
        }
        return parts.joinToString(" ")
    }
}
