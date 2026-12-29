package com.kingzcheung.xime.ui.render

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kingzcheung.xime.settings.CustomKeyboardLayout
import com.kingzcheung.xime.settings.InputLanguage
import com.kingzcheung.xime.settings.RimeFileCatalog
import com.kingzcheung.xime.settings.RimeFileIndex
import com.kingzcheung.xime.settings.SchemaMeta
import com.kingzcheung.xime.settings.SchemaSource
import com.kingzcheung.xime.ui.i18n.Text
import com.kingzcheung.xime.ui.settings.AddCustomLayoutButton
import com.kingzcheung.xime.ui.settings.CustomLayoutPreviewCard
import com.kingzcheung.xime.ui.settings.DeleteCustomLayoutDialog
import com.kingzcheung.xime.ui.settings.FileEntry
import com.kingzcheung.xime.ui.settings.FileEntryRow
import com.kingzcheung.xime.ui.settings.SchemaDetailContent
import com.kingzcheung.xime.ui.settings.SchemaToggleItem
import com.kingzcheung.xime.ui.settings.SettingsGroupTitle
import com.kingzcheung.xime.ui.theme.DynamicThemes
import com.kingzcheung.xime.ui.theme.KeyboardThemes
import com.kingzcheung.xime.ui.theme.XimeTheme
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 方案与布局管理重做多主题可视化渲染验证：
 * 输出 4 栏并排总览图（自定义布局卡片、干净方案列表、方案详情页、受保护 Rime 文件列表）以及安全删除弹窗特写，
 * 覆盖酒红莫奈深色（用户实机主题）与浅色模式。只在设置 CYIME_RENDER_OUT 时运行。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w1800dp-h980dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SchemaAndLayoutOverhaulRenderTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test
    fun renderOverhaulPanelsInBurgundyDarkAndLight() {
        val out = System.getenv("CYIME_RENDER_OUT")
        assumeTrue(!out.isNullOrEmpty())
        val context = ApplicationProvider.getApplicationContext<Context>()
        KeyboardThemes.initFromConfig(context)
        // 使用酒红莫奈种子色以精确贴合用户截图主题
        val burgundySeed = DynamicThemes.pickWallpaperSeed(0xFF792D34.toInt(), null, null)
        val (burgundyLight, burgundyDark) = DynamicThemes.schemesFromSeed(burgundySeed)

        val layout18 = CustomKeyboardLayout(
            id = "custom_pinyin_18key_demo",
            name = "我的 18 键",
            rows = listOf(
                listOf("qw", "er", "ty", "ui", "op"),
                listOf("as", "df", "gh", "jk", "l"),
                listOf("zx", "cv", "bn", "m"),
            ),
        )
        val layoutCompact = CustomKeyboardLayout(
            id = "custom_pinyin_compact_demo",
            name = "双拼紧凑版",
            rows = CustomKeyboardLayout.BASE.map { it.map(Char::toString) },
        )

        val enabledSchemas = listOf(
            SchemaMeta("rime_ice", "中文26键", "2026-03-08", "Dvel"),
            SchemaMeta("cyime_zhuyin", "注音", "1.0", "CyIME", dependencies = listOf("melt_eng")),
            SchemaMeta("custom_pinyin_18key_demo", "我的 18 键"),
        )
        val disabledSchemas = listOf(
            SchemaMeta("double_pinyin_flypy_t9", "小鹤双拼九键", "1"),
            SchemaMeta("double_pinyin_microsoft_t9", "微软双拼九键", "1"),
            SchemaMeta("double_pinyin_znabc_t9", "智能ABC双拼九键", "1"),
            SchemaMeta("wubi86_trad_pinyin", "拼音混输繁体", "1.0-cyime1", "创始人 王永民先生"),
            SchemaMeta("wubi86_trad", "简入繁出", "1.0-cyime1", "创始人 王永民先生"),
            SchemaMeta("wanxiang_pro", "万象拼音 PRO", "2026.12", "amzxyz", language = InputLanguage.UNSPECIFIED, languageAssignable = true),
        )

        val fileIndex = RimeFileIndex(
            schemaNames = mapOf(
                "cyime_zhuyin" to "注音",
                "wubi86" to "五笔86",
                layout18.id to layout18.name,
            ),
            customLayoutNames = mapOf(layout18.id to layout18.name),
            dictOwners = mapOf("cyime_zhuyin" to listOf("注音")),
        )
        val now = 1797642000000L
        val rimeEntries = listOf(
            FileEntry(File("cyime_zhuyin.schema.yaml"), false, "cyime_zhuyin.schema.yaml", 4200, now, RimeFileCatalog.classify("cyime_zhuyin.schema.yaml", false, fileIndex)),
            FileEntry(File("${layout18.id}.schema.yaml"), false, "${layout18.id}.schema.yaml", 5100, now, RimeFileCatalog.classify("${layout18.id}.schema.yaml", false, fileIndex)),
            FileEntry(File("default.yaml"), false, "default.yaml", 6800, now, RimeFileCatalog.classify("default.yaml", false, fileIndex)),
            FileEntry(File("custom_phrase.txt"), false, "custom_phrase.txt", 75, now, RimeFileCatalog.classify("custom_phrase.txt", false, fileIndex)),
            FileEntry(File("custom_phrase .txt"), false, "custom_phrase .txt", 75, now, RimeFileCatalog.classify("custom_phrase .txt", false, fileIndex)),
            FileEntry(File(".cyime-bundled-manifest"), false, ".cyime-bundled-manifest", 22500, now, RimeFileCatalog.classify(".cyime-bundled-manifest", false, fileIndex)),
            FileEntry(File("wubi86.userdb"), true, "wubi86.userdb", 0, now, RimeFileCatalog.classify("wubi86.userdb", true, fileIndex)),
        )

        val dark = mutableStateOf(true)
        val showDeleteDialog = mutableStateOf(false)

        rule.setContent {
            MaterialTheme(colorScheme = if (dark.value) burgundyDark else burgundyLight) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        // 面板 1：自定义布局可视化卡片
                        Surface(
                            modifier = Modifier.width(420.dp).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                SettingsGroupTitle("我创建的布局")
                                CustomLayoutPreviewCard(
                                    layout = layout18,
                                    usedBy = listOf("拼音"),
                                    isCurrent = true,
                                    onEdit = {}, onRename = {}, onCopy = {}, onViewFiles = {}, onDelete = {},
                                )
                                CustomLayoutPreviewCard(
                                    layout = layoutCompact,
                                    usedBy = emptyList(),
                                    isCurrent = false,
                                    onEdit = {}, onRename = {}, onCopy = {}, onViewFiles = {}, onDelete = {},
                                )
                                AddCustomLayoutButton(enabled = true) {}
                            }
                        }

                        // 面板 2：清理后的方案管理列表（无重复名称、无杂乱版本/作者、无粉色修改语言、无内部依赖）
                        Surface(
                            modifier = Modifier.width(420.dp).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                            ) {
                                SettingsGroupTitle("已启用的方案")
                                enabledSchemas.forEachIndexed { idx, schema ->
                                    SchemaToggleItem(
                                        schema = schema,
                                        enabled = true,
                                        isCompiled = true,
                                        isCurrent = idx == 1,
                                        onToggle = {},
                                        onSelect = {},
                                        onOpenDetail = {},
                                        source = if (schema.schemaId.startsWith("custom_pinyin_")) SchemaSource.CUSTOM else SchemaSource.BUILTIN,
                                        groupIndex = idx,
                                        groupSize = enabledSchemas.size,
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                SettingsGroupTitle("未启用的方案（${disabledSchemas.size}）")
                                disabledSchemas.forEachIndexed { idx, schema ->
                                    SchemaToggleItem(
                                        schema = schema,
                                        enabled = false,
                                        isCompiled = true,
                                        isCurrent = false,
                                        onToggle = {},
                                        onSelect = {},
                                        onOpenDetail = {},
                                        source = if (schema.schemaId == "wanxiang_pro") SchemaSource.IMPORTED else SchemaSource.BUILTIN,
                                        groupIndex = idx,
                                        groupSize = disabledSchemas.size,
                                    )
                                }
                            }
                        }

                        // 面板 3：方案详情抽屉内容（展开高级信息 + 关联文件直达 + 删除/修改语言）
                        Surface(
                            modifier = Modifier.width(420.dp).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Box(Modifier.padding(top = 12.dp)) {
                                SchemaDetailContent(
                                    schema = SchemaMeta(
                                        schemaId = layout18.id,
                                        name = layout18.name,
                                        version = "1.0",
                                        author = "用户自建",
                                        dependencies = listOf("melt_eng", "cyime_layout_eng_${layout18.id}"),
                                    ),
                                    source = SchemaSource.CUSTOM,
                                    enabled = true,
                                    isCurrent = true,
                                    isCompiled = true,
                                    isBuiltInEnglish = false,
                                    relatedFiles = setOf("${layout18.id}.schema.yaml", "${layout18.id}.custom.yaml"),
                                    owningPackageId = null,
                                    onToggleEnabled = {},
                                    onSetCurrent = {},
                                    onChooseLanguage = {},
                                    onEditCustomLayout = {},
                                    onDeleteCustomLayout = {},
                                    onCopyBuiltinLayout = {},
                                    onUninstallPackage = {},
                                    onViewRelatedFiles = {},
                                    initialAdvancedExpanded = true,
                                )
                            }
                        }

                        // 面板 4：受保护且带中文归属的 Rime 文件管理器
                        Surface(
                            modifier = Modifier.width(440.dp).fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                ) {
                                    Text(
                                        text = "Rime 配置文件（含中文归属、空格警示与内部文件锁保护）",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                rimeEntries.forEach { entry ->
                                    FileEntryRow(entry = entry, onView = {}, onDelete = {}, onShare = {})
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 72.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                    )
                                }
                            }
                        }
                    }

                    if (showDeleteDialog.value) {
                        DeleteCustomLayoutDialog(
                            layoutName = layout18.name,
                            usedBy = listOf("拼音"),
                            onConfirm = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        File(out!!).mkdirs()
        for ((label, isDark, dialog) in listOf(
            Triple("overhaul-burgundy-dark", true, false),
            Triple("overhaul-light", false, false),
            Triple("overhaul-delete-dialog-dark", true, true),
        )) {
            rule.runOnIdle {
                dark.value = isDark
                showDeleteDialog.value = dialog
            }
            rule.waitForIdle()
            val targetView = if (dialog) {
                org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView
                    ?: rule.activity.window.decorView
            } else {
                rule.activity.window.decorView
            }
            val bitmap = Bitmap.createBitmap(targetView.width.coerceAtLeast(1), targetView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            rule.runOnIdle { targetView.draw(Canvas(bitmap)) }
            File(out, "$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
