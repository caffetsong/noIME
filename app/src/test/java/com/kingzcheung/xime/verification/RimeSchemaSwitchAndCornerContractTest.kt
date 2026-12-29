package com.kingzcheung.xime.verification

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.service.CandidateState
import com.kingzcheung.xime.service.EditorSessionInputPolicy
import com.kingzcheung.xime.service.ImeKeyRouter
import com.kingzcheung.xime.service.ImeTextCommit
import com.kingzcheung.xime.service.InputUIState
import com.kingzcheung.xime.service.XimeInputMethodService
import com.kingzcheung.xime.service.keyboardLiteralWidth
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.InputModes
import com.kingzcheung.xime.settings.SchemaManager
import com.kingzcheung.xime.settings.SettingsPreferences
import com.kingzcheung.xime.settings.isPunctuationWidthSwitch
import com.kingzcheung.xime.ui.keyboard.commitLongPressChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.annotation.Config
import java.io.File

/**
 * 方案切换标点状态隔离（RIME-003）与角标直接上屏绕过 Rime 标点转换（RIME-004）契约测试。
 *
 * 说明（覆盖边界诚实声明）：
 * - RimeEngine 在伴生对象 init 块中直接调用 System.loadLibrary("rime_jni")，JVM 测试无法直接实例化 RimeEngine。
 * - 本测试直接驱动所有无 JNI 依赖的真实生产类：SettingsPreferences、SchemaManager.getSchemaSwitches /
 *   parseRecognizerLeads、isPunctuationWidthSwitch、InputLanguage.forSchema、ImeTextCommit、ImeKeyRouter、
 *   keyboardLiteralWidth、commitLongPressChoice，并对 ImeSessionController / ImeSchemaController 的关键写回链路做结构护栏。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class RimeSchemaSwitchAndCornerContractTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun buildServiceFor(schemaId: String, asciiMode: Boolean, composing: Boolean): Pair<XimeInputMethodService, ImeKeyRouter> {
        val service = mock<XimeInputMethodService>()
        val uiState = mutableStateOf(InputUIState(currentSchemaId = schemaId, isAsciiMode = asciiMode))
        val candidateState = mutableStateOf(CandidateState(isComposing = composing))
        val policy = EditorSessionInputPolicy()
        val router = ImeKeyRouter(service)

        doReturn(app.filesDir).`when`(service).filesDir
        doReturn(app.cacheDir).`when`(service).cacheDir
        doReturn(app.assets).`when`(service).assets
        doReturn(uiState).`when`(service).uiState
        doReturn(candidateState).`when`(service).candidateState
        doReturn(policy).`when`(service).editorInputPolicy
        doReturn(router).`when`(service).keyRouter
        doAnswer { inv -> app.getSharedPreferences(inv.getArgument(0), inv.getArgument(1)) }
            .`when`(service).getSharedPreferences(org.mockito.kotlin.any(), org.mockito.kotlin.any())

        mapOf(
            "uiState" to uiState,
            "candidateState" to candidateState,
            "editorInputPolicy" to policy,
            "keyRouter" to router,
        ).forEach { (fieldName, value) ->
            XimeInputMethodService::class.java.getDeclaredField(fieldName).apply {
                isAccessible = true
                set(service, value)
            }
        }
        SettingsPreferences.getPrefsPublic(app)
        return service to router
    }

    private sealed interface SwitchAction {
        data class SwitchTo(val schemaId: String, val asciiMode: Boolean) : SwitchAction
        data class SetUserFullWidth(val full: Boolean) : SwitchAction
        data object ClearUserWidthPref : SwitchAction
    }

    @Test
    fun rime003_punctuationWidthPreferenceAndSwitchFilteringAcrossRandomSchemas() {
        val rimeDir = File(app.filesDir, "rime").apply { mkdirs() }
        val customSchemaIds = listOf("third_lince", "third_wanxiang", "third_fly")

        // 在真实磁盘创建带多种标点宽度开关写法（单名 full_shape / ascii_punct、二选一 options）的第三方方案文件
        val switchTemplates = listOf(
            """
            schema:
              schema_id: third_lince
              name: 猞猁
            switches:
              - name: ascii_mode
                states: [ 中文, 西文 ]
              - name: full_shape
                states: [ 半角, 全角 ]
              - name: ascii_punct
                states: [ 。，, ．， ]
              - name: pro_char
                reset: 1
                states: [ 词组, 单字 ]
            """.trimIndent(),
            """
            schema:
              schema_id: third_wanxiang
              name: 万象
            switches:
              - options: [ half_shape, full_shape ]
                states: [ 半角, 全角 ]
              - name: traditionalization
                states: [ 简, 繁 ]
            """.trimIndent(),
            """
            schema:
              schema_id: third_fly
              name: 第三方双拼
            switches:
              - options: [ ascii_punct, zh_punct ]
                states: [ 半角标点, 中文标点 ]
              - name: emoji
                reset: 1
                states: [ 关, 开 ]
            """.trimIndent(),
        )
        customSchemaIds.zip(switchTemplates).forEach { (id, yaml) ->
            File(rimeDir, "$id.schema.yaml").writeText(yaml)
        }

        val allSchemas = listOf(
            "rime_ice",
            "t9_pinyin",
            "pinyin_14jian",
            "double_pinyin_flypy",
            "stroke",
            InputModes.ENGLISH_WORDS,
            "japanese_kana",
            "japanese",
        ) + customSchemaIds

        // 1. 验证全部第三方方案声明的标点宽度开关都被 isPunctuationWidthSwitch 精确识别（不会被 user.yaml 历史状态回写）
        for (id in customSchemaIds) {
            val switches = SchemaManager.getSchemaSwitches(app, id)
            assertTrue("$id 应解析出 switches", switches.isNotEmpty())
            val punctSwitches = switches.filter(::isPunctuationWidthSwitch)
            assertTrue("$id 的标点宽度开关未被识别: $switches", punctSwitches.isNotEmpty())
            val nonPunctNames = switches.filterNot(::isPunctuationWidthSwitch).map { it.name }
            assertFalse("$id 的 full_shape/ascii_punct 漏网: $nonPunctNames", "full_shape" in nonPunctNames || "ascii_punct" in nonPunctNames)
        }

        // 2. 随机方案切换与全半角偏好序列：验证英文/日语切换绝不污染用户持久化的中文全半角选择，
        // 且 ImeTextCommit.punctuationWidthChoice 与 InputLanguage.forSchema 始终精确一致。
        ContractProperty.stateful(
            invariantId = "RIME-003",
            propertyName = "punctuationWidthPreferenceNeverLeaksAcrossSchemaSwitches",
            defaultSeed = 2026121911L,
            defaultSequences = 30,
            minSteps = 6,
            maxSteps = 16,
            generateStep = { r ->
                when (r.nextInt(6)) {
                    0 -> SwitchAction.SetUserFullWidth(r.nextBoolean())
                    1 -> SwitchAction.ClearUserWidthPref
                    else -> {
                        val s = allSchemas[r.nextInt(allSchemas.size)]
                        SwitchAction.SwitchTo(s, asciiMode = s == InputModes.ENGLISH_WORDS || r.nextInt(4) == 0)
                    }
                }
            },
        ) { seq ->
            SettingsPreferences.getPrefsPublic(app).edit().clear().commit()
            var expectedUserPref: Boolean? = null

            for (act in seq) {
                when (act) {
                    is SwitchAction.SetUserFullWidth -> {
                        SettingsPreferences.setPunctuationFullWidth(app, act.full)
                        expectedUserPref = act.full
                    }
                    SwitchAction.ClearUserWidthPref -> {
                        SettingsPreferences.getPrefsPublic(app).edit()
                            .remove(SettingsPreferences.KEY_PUNCTUATION_FULL_WIDTH)
                            .commit()
                        expectedUserPref = null
                    }
                    is SwitchAction.SwitchTo -> {
                        val (service, _) = buildServiceFor(act.schemaId, act.asciiMode, composing = false)
                        val textCommit = ImeTextCommit(service)
                        val lang = InputLanguage.forSchema(act.schemaId)

                        // 用户全半角选择本身绝不因切入英文或日语而被篡改
                        assertEquals(expectedUserPref != null, SettingsPreferences.hasPunctuationFullWidth(app))
                        assertEquals(expectedUserPref ?: true, textCommit.punctuationWidthChoice())

                        // 语言判定边界：日文、英文单词方案、内置中文、未绑定语言外部方案互不混淆
                        when (act.schemaId) {
                            "japanese_kana", "japanese" -> assertEquals(InputLanguage.JAPANESE, lang)
                            InputModes.ENGLISH_WORDS -> assertEquals(InputLanguage.ENGLISH, lang)
                            in customSchemaIds -> assertEquals(InputLanguage.UNSPECIFIED, lang)
                            else -> assertEquals(InputLanguage.CHINESE, lang)
                        }

                        // 实体键盘/非中文模式标点宽度跟随权威状态；英文态强制半角，中文屏幕键盘恒为固定字面
                        if (act.asciiMode || lang == InputLanguage.ENGLISH) {
                            assertEquals(",", textCommit.keyboardLiteral(",", hardware = true))
                        } else if (lang == InputLanguage.CHINESE) {
                            // 中文屏幕键盘（非实体）始终原样上屏
                            assertEquals("/", textCommit.keyboardLiteral("/", hardware = false))
                            // 实体键盘中文模式按用户全半角偏好输出
                            val expectComma = if (expectedUserPref ?: true) "，" else ","
                            assertEquals(expectComma, textCommit.keyboardLiteral(",", hardware = true))
                        }
                    }
                }
            }
        }

        // 3. 源码结构契约护栏：确认 ImeSessionController 与 ImeSchemaController 的关键写回不变量未被回归删除
        val sessionSrc = File("src/main/java/com/kingzcheung/xime/service/ImeSessionController.kt").readText()
        assertTrue("restorePersistedSchemaOptions 必须跳过标点宽度开关", sessionSrc.contains("if (isPunctuationWidthSwitch(def)) continue"))
        assertTrue("applyPunctuationWidth 必须对非日语清 FULL_SHAPE_ASCII_OPTION", sessionSrc.contains("setOption(FULL_SHAPE_ASCII_OPTION, japanese)"))
        assertTrue("applyPunctuationWidth 必须在英文/英文单词方案清 full_shape", sessionSrc.contains("if (asciiMode || language == InputLanguage.ENGLISH)"))
        assertTrue("restorePersistedSchemaOptions 末尾必须回写 applyPunctuationWidth", sessionSrc.contains("applyPunctuationWidth(service.rimeEngine.isAsciiMode())"))

        val schemaCtrlSrc = File("src/main/java/com/kingzcheung/xime/service/ImeSchemaController.kt").readText()
        assertTrue("switchSchema 必须回写 applyPunctuationWidth", schemaCtrlSrc.contains("applyPunctuationWidth(asciiMode = false)"))
        assertTrue("switchInputMethod 必须回写 applyPunctuationWidth", schemaCtrlSrc.contains("applyPunctuationWidth(service.rimeEngine.isAsciiMode())"))
    }

    private data class CornerCase(
        val schemaId: String,
        val symbol: String,
        val fullWidth: Boolean,
        val composing: Boolean,
    )

    @Test
    fun rime004_cornerLiteralCommitBypassesRimePunctuationForAllBuiltinAndNonCodeExternalSymbols() {
        val builtinSchemas = listOf("rime_ice", "t9_pinyin", "pinyin_14jian", "double_pinyin_flypy", "wubi86", "cyime_cangjie", "pinyin_simp")
        val asciiCornerSymbols = listOf("/", "\\", ",", ".", ";", ":", "?", "!", "(", ")", "[", "]", "<", ">", "-", "_", "@", "#", "$", "%", "^", "&", "+", "=", "~", "'", "\"")
        val fullCornerSymbols = listOf("、", "，", "。", "？", "！", "；", "：", "（", "）", "【", "】", "《", "》", "￥", "…", "—", "·", "～", "÷", "／")
        val allBuiltinSymbols = asciiCornerSymbols + fullCornerSymbols

        ContractProperty.forAll(
            invariantId = "RIME-004",
            propertyName = "cornerLiteralCommitBypassesRimePunctuationForAllBuiltinAndNonCodeExternalSymbols",
            defaultSeed = 2026121912L,
            defaultIterations = 240,
            edgeCases = listOf(
                CornerCase("rime_ice", "/", true, false),
                CornerCase("rime_ice", "/", false, false),
                CornerCase("rime_ice", "/", true, true),
                CornerCase("t9_pinyin", "/", true, false),
                CornerCase("pinyin_14jian", "/", true, false),
                CornerCase("double_pinyin_flypy", "/", true, true),
                CornerCase("external_lince", "、", true, false),
                CornerCase("external_lince", "÷", false, false),
            ),
            generate = { r ->
                val isExternal = r.nextInt(5) == 0
                if (isExternal) {
                    // 外部未绑定语言方案也是印什么上屏什么，全角、半角都一样（CE-003，2026-12-26 修）；
                    // 半角符号可能是方案自己的编码键，这里不测。内置中文方案覆盖全部全/半角符号。
                    val nonAscii = listOf("、", "…", "—", "·", "￥", "÷", "「", "」", "『", "』", "《", "》", "【", "】")
                    CornerCase("external_lince", nonAscii[r.nextInt(nonAscii.size)], fullWidth = r.nextBoolean(), composing = r.nextBoolean())
                } else {
                    CornerCase(
                        builtinSchemas[r.nextInt(builtinSchemas.size)],
                        allBuiltinSymbols[r.nextInt(allBuiltinSymbols.size)],
                        r.nextBoolean(),
                        r.nextBoolean(),
                    )
                }
            },
        ) { c ->
            SettingsPreferences.setPunctuationFullWidth(app, c.fullWidth)
            val (service, router) = buildServiceFor(c.schemaId, asciiMode = false, composing = c.composing)
            val textCommit = ImeTextCommit(service)

            // 1. 内置方案（及外部非 ASCII 角标）的角标符号绝不路由为 Rime 方案编码键
            assertNull("角标符号 '${c.symbol}' 在方案 ${c.schemaId} 下误判为编码键", router.schemeCodeKey(c.symbol))

            // 2. 中文屏幕键盘角标原样上屏，不受全半角宽度重写影响
            assertEquals(
                "keyboardLiteralWidth 改写了中文屏幕键盘角标 '${c.symbol}'",
                c.symbol,
                keyboardLiteralWidth(c.symbol, full = c.fullWidth, japanese = false, chineseKeyboard = true),
            )
            assertEquals(
                "ImeTextCommit.keyboardLiteral 改写了角标 '${c.symbol}'",
                c.symbol,
                textCommit.keyboardLiteral(c.symbol, numberPanel = false, preserveWidth = false, hardware = false),
            )

            // 3. 长按气泡选中角标符号时必须走 onCommitText（直接上屏）而非 onKeyPress（引擎按键路径）
            var committedDirect: String? = null
            var sentToKeyPress: String? = null
            commitLongPressChoice(
                label = c.symbol,
                onCommitText = { committedDirect = it },
                onKeyPress = { sentToKeyPress = it },
            )
            assertEquals("长按角标 '${c.symbol}' 未走直接上屏回调", c.symbol, committedDirect)
            assertNull("长按角标 '${c.symbol}' 不得走 onKeyPress 引擎按键路径", sentToKeyPress)
        }
    }

    @Test
    fun rime004_externalRecognizerLeadCharBoundaryIsExplicitlyCharacterized() {
        val defaultYaml = """
            recognizer:
              patterns:
                email: "^[A-Za-z][-_.0-9A-Za-z]*@.*$"
                url: "^(www[.]|https?:|ftp[.:]|mailto:|file:).*$"
                punct: "^/([0-9]+[a-z]*|[a-z]+)$"
        """.trimIndent()

        // 1. 与 default.yaml 同名同值的通用规则（含默认 punct: "^/..."）在编译展开结果中会被过滤，不误触发
        val sameAsDefaultLeads = SchemaManager.parseRecognizerLeads(
            schemaText = "schema:\n  schema_id: third_clean\n",
            customText = "",
            buildText = defaultYaml,
            defaultText = defaultYaml,
        )
        assertFalse("与 default 相同的通用 punct 规则不应被当作外部方案独有首字符", '/' in sameAsDefaultLeads)

        // 2. 若外部方案自身在 schema.yaml 里显式定义了独有 recognizer 规则（例如万象的 ^` 部件组字），其首字符会被解析出来
        val customLeadChars = listOf('`', ';', '/', '=', '\\')
        ContractProperty.forAll(
            invariantId = "RIME-004",
            propertyName = "externalRecognizerLeadCharBoundaryIsExplicitlyCharacterized",
            defaultSeed = 2026121913L,
            defaultIterations = 40,
            generate = { r -> customLeadChars[r.nextInt(customLeadChars.size)] },
        ) { lead ->
            // YAML 双引号内：\\ 解码为单反斜杠；正则字面反斜杠本身需要两个反斜杠，故双引号内写四个反斜杠
            val escaped = when (lead) {
                '\\' -> "\\\\\\\\"
                '^', '$', '.', '|', '?', '*', '+', '(', ')', '[', ']' -> "\\\\$lead"
                else -> "$lead"
            }
            val schemaText = """
                schema:
                  schema_id: third_custom_lead
                recognizer:
                  patterns:
                    custom_rule: "^$escaped[a-z]+$"
            """.trimIndent()
            val leads = SchemaManager.parseRecognizerLeads(schemaText, "", "", defaultYaml)
            assertTrue("显式自定义 recognizer 规则首字符 '$lead' 应被解析: $leads", lead in leads)
        }
    }
}
