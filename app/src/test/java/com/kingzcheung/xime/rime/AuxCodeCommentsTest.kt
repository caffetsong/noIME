package com.kingzcheung.xime.rime

import com.kingzcheung.xime.settings.CandidateCommentContent
import com.kingzcheung.xime.settings.PortablePreferences
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** #910：双拼 + 辅助码候选注释支持显示内置形码表或保留方案原编码提示。 */
class AuxCodeCommentsTest {
    private val sampleShapes = mapOf(
        "你" to listOf("nr"),
        "好" to listOf("nz"),
        "我" to listOf("pd"),
        "们" to listOf("rm"),
        "天" to listOf("yd"),
        "重" to listOf("ql", "pl"),
    )

    @Test fun annotatesSingleCharsAndShortWordsWithAuxShapeCodes() {
        val annotated = AuxCodeComments.annotate(
            shapes = sampleShapes,
            texts = listOf("好", "重", "你好", "我们好", "今天天气", "bug", "2026"),
            comments = listOf("hǎo", "chóng", "nǐ hǎo", "wǒ men hǎo", "jīn tiān tiān qì", "", "时间戳"),
        )
        assertEquals("nz", annotated[0])
        assertEquals("ql/pl", annotated[1])
        assertEquals("nr nz", annotated[2])
        assertEquals("pd rm nz", annotated[3])
        assertEquals("", annotated[4])
        assertEquals("", annotated[5])
        assertEquals("时间戳", annotated[6])
    }

    @Test fun preservesNativeSchemaCommentWhenNoBuiltinShapeTableSelected() {
        val raw = listOf("u·nz", "hǎo [help]")
        assertEquals(raw, AuxCodeComments.annotate(null, listOf("好", "好"), raw))
    }

    @Test fun loadsRealFlypyAndZrmShapeTablesFromAssets() {
        // Gradle 跑单测时工作目录是 app/，IDE 里可能是仓库根目录（#986：以前写死了作者电脑的 D:/GitHub/CyIME）。
        val assetsRoot = sequenceOf(
            File("src/main/assets"),
            File("app/src/main/assets"),
        ).first { File(it, "rime_chinese").isDirectory }
        val flypy = AuxCodeTables.loadShapeDict({ File(assetsRoot, it).inputStream() }, "cyime_aux_flypy")
        val zrm = AuxCodeTables.loadShapeDict({ File(assetsRoot, it).inputStream() }, "cyime_aux_zrm")
        assertTrue(flypy.size > 5000)
        assertTrue(zrm.size > 5000)
        assertEquals("nz", AuxCodeComments.hintFor(flypy, "好"))
        assertEquals("pd", AuxCodeComments.hintFor(flypy, "我"))
        assertEquals("nz", AuxCodeComments.hintFor(zrm, "好"))
    }

    @Test fun portablePreferencesAcceptsAuxCodeCommentContent() {
        val parsed = PortablePreferences.read(
            buildJsonObject { put("CandidateCommentContent", CandidateCommentContent.AUX_CODE.name.lowercase()) },
            allowPartialTyping = true,
        )
        assertEquals("aux_code", parsed.display["CandidateCommentContent"]?.toString()?.trim('"'))
    }
}
