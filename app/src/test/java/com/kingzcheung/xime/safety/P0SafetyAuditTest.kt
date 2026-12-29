package com.kingzcheung.xime.safety

import com.kingzcheung.xime.clipboard.ClipboardManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 全项目事前 P0 安全门禁（每次单测与发版前强制执行）：
 * 1. 禁止在 Compose 过渡动画块（AnimatedVisibility / AnimatedContent / Crossfade）内部使用非空断言 `!!`（防退出帧 NPE，R04）；
 * 2. 禁止在生产代码中对未列入白名单的目录调用 `deleteRecursively()`（防排除名单误删用户外部目录文件，R03）；
 * 3. 禁止把原始 `maxWidth` / `maxHeight` 直接作为 `coerceIn(min, maxWidth)` 上界而不做 `coerceAtLeast` 保护（防首帧 0 宽崩溃，#963/#975）；
 * 4. 锁定 Rime 引擎初始化有限重试与损坏方案自动降级契约（R02），以及剪贴板面板主动打开时的补读契约。
 */
class P0SafetyAuditTest {

    private fun mainJavaRoot(): File {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到 app/src/main/java 源码目录（pwd=${File(".").absolutePath}）")
    }

    @Test
    fun `no non-null bang assertions inside AnimatedVisibility or AnimatedContent blocks`() {
        val root = mainJavaRoot()
        val violations = mutableListOf<String>()
        val animHeader = Regex("""\b(AnimatedVisibility|AnimatedContent|Crossfade)\s*\(""")

        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val lines = file.readLines(Charsets.UTF_8)
            var idx = 0
            while (idx < lines.size) {
                val line = lines[idx]
                if (animHeader.containsMatchIn(line)) {
                    // 扫描该动画调用及其直接尾随 lambda 块（按花括号配平，上限 80 行）
                    var braceDepth = 0
                    var enteredBody = false
                    var cursor = idx
                    val limit = minOf(lines.size, idx + 80)
                    while (cursor < limit) {
                        val raw = lines[cursor].substringBefore("//")
                        for (ch in raw) {
                            if (ch == '{') {
                                braceDepth++
                                enteredBody = true
                            } else if (ch == '}') {
                                braceDepth--
                            }
                        }
                        if (enteredBody && raw.contains("!!")) {
                            val rel = file.relativeTo(root).path.replace('\\', '/')
                            violations += "$rel:${cursor + 1}: ${lines[cursor].trim()}"
                        }
                        cursor++
                        if (enteredBody && braceDepth <= 0) break
                    }
                }
                idx++
            }
        }
        assertTrue(
            "Compose 动画退出帧内严禁使用 !! 非空断言（退出动画期间外部可空回调可能已置 null）：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `all deleteRecursively call sites are restricted to audited cache staging or explicit user action files`() {
        val root = mainJavaRoot()
        // 明确审计通过的递归删除调用位置（文件相对路径 -> 允许的接收者变量/表达式特征）
        val approvedReceivers = mapOf(
            "com/kingzcheung/xime/feedback/Feedbacks.kt" to listOf("recordingDir(", "it.deleteRecursively()"),
            "com/kingzcheung/xime/model/ModelDownloader.kt" to listOf("staging.deleteRecursively()"),
            "com/kingzcheung/xime/model/ModelImporter.kt" to listOf("work.deleteRecursively()"),
            "com/kingzcheung/xime/model/ModelInstallation.kt" to listOf("backup.deleteRecursively()"),
            "com/kingzcheung/xime/model/ModelManager.kt" to listOf("staging.deleteRecursively()", "dir.deleteRecursively()"),
            "com/kingzcheung/xime/rime/RimeConfigHelper.kt" to listOf("buildDir.deleteRecursively()"),
            "com/kingzcheung/xime/service/DevLearningReceiver.kt" to listOf("dir.deleteRecursively()"),
            "com/kingzcheung/xime/settings/BackupRestoreTransaction.kt" to listOf("staging.deleteRecursively()"),
            "com/kingzcheung/xime/settings/BundledRimeSync.kt" to listOf("it.deleteRecursively()"),
            "com/kingzcheung/xime/settings/ImportManager.kt" to listOf("SchemaManager.getMarketDir(context, packageId).deleteRecursively()"),
            "com/kingzcheung/xime/settings/JapanesePack.kt" to listOf("\"azookey/dictionary\").deleteRecursively()"),
            "com/kingzcheung/xime/settings/JapaneseSchemas.kt" to listOf("staging.deleteRecursively()", "retired.deleteRecursively()"),
            "com/kingzcheung/xime/settings/SchemaManager.kt" to listOf("dir.deleteRecursively()", "staged.deleteRecursively()", "pkgDir.deleteRecursively()"),
            "com/kingzcheung/xime/settings/SchemaManifestManager.kt" to listOf("oldManifests.deleteRecursively()"),
            "com/kingzcheung/xime/settings/StorageHousekeeping.kt" to listOf("file.deleteRecursively()"),
            "com/kingzcheung/xime/settings/StorageStats.kt" to listOf("dir.deleteRecursively()", "legacyAsrModelsDir(context).deleteRecursively()", "f.deleteRecursively()",
                // 「导出快照与临时数据」只删 DEV_EXPORT_ENTRIES 写明的几样（P0 0002，取代 exportTarget 那一版）
                "target.deleteRecursively()"),
            "com/kingzcheung/xime/settings/XimeIndexSource.kt" to listOf("schemeDir.deleteRecursively()"),
            "com/kingzcheung/xime/speech/AsrModelManager.kt" to listOf("ModelStorage.getModelDir(context, it).deleteRecursively()"),
            "com/kingzcheung/xime/speech/OptimizedEncoder.kt" to listOf("cacheDir(context, modelId).deleteRecursively()"),
            "com/kingzcheung/xime/ui/settings/RimeFileBrowserScreen.kt" to listOf("file.deleteRecursively()"),
            "com/kingzcheung/xime/viewmodel/SchemaLocalViewModel.kt" to listOf("dir.deleteRecursively()"),
        )

        val unapproved = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            file.readLines(Charsets.UTF_8).forEachIndexed { index, rawLine ->
                val code = rawLine.substringBefore("//").trim()
                if ("deleteRecursively(" in code) {
                    val allowed = approvedReceivers[rel].orEmpty()
                    if (allowed.none { it in code }) {
                        unapproved += "$rel:${index + 1}: $code"
                    }
                }
            }
        }
        assertTrue(
            "发现未经白名单审计的 deleteRecursively() 调用（严禁使用排除名单递归删除外部/用户根目录）：\n" +
                unapproved.joinToString("\n"),
            unapproved.isEmpty(),
        )
    }

    @Test
    fun `no raw maxWidth or maxHeight used as unguarded upper bound of positive-lower-bound coerceIn`() {
        val root = mainJavaRoot()
        // 拦截类似 .coerceIn(1.dp, maxWidth) / .coerceIn(1, roomPx) 但上界未经过 coerceAtLeast 保护的崩溃模式
        val rawMaxBound = Regex("""\.coerceIn\(\s*([1-9]\d*(?:\.\d+)?(?:\.dp|\.sp|f)?)\s*,\s*(maxWidth|maxHeight|size\.width|size\.height)\s*\)""")
        val violations = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            file.readLines(Charsets.UTF_8).forEachIndexed { idx, rawLine ->
                val code = rawLine.substringBefore("//")
                if (rawMaxBound.containsMatchIn(code)) {
                    violations += "$rel:${idx + 1}: ${code.trim()}"
                }
            }
        }
        assertTrue(
            "发现首帧 0 尺寸时会导致 IllegalArgumentException 空区间崩溃的裸 coerceIn 调用：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `clipboard read on open stays quiet after 30s on casual popup but reads when user opens clipboard board`() {
        val copiedAt = 1_000_000L
        val after45s = copiedAt + 45_000L
        // 普通弹起键盘：超过 30 秒且非监听期漏读时保持不读，避免国产系统无故弹出剪贴板隐私提示（#341）
        assertFalse(
            ClipboardManager.shouldReadOnOpen(
                timestamp = copiedAt,
                lastRead = -1L,
                now = after45s,
                smsCode = false,
                plainText = true,
                missed = false,
                boardOpened = false,
            )
        )
        // 用户主动点开 CyIME 剪贴板面板：必须放行补读未读过的当前系统剪贴板，解决「长按能粘贴但面板不保存」
        assertTrue(
            ClipboardManager.shouldReadOnOpen(
                timestamp = copiedAt,
                lastRead = -1L,
                now = after45s,
                smsCode = false,
                plainText = true,
                missed = false,
                boardOpened = true,
            )
        )
        // 已读过的同一时间戳绝不重复读取
        assertFalse(
            ClipboardManager.shouldReadOnOpen(
                timestamp = copiedAt,
                lastRead = copiedAt,
                now = after45s,
                smsCode = false,
                plainText = true,
                missed = false,
                boardOpened = true,
            )
        )
    }

    @Test
    fun `inputMethodService declares directBootAware while application keeps CE components gated`() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile } ?: error("找不到 AndroidManifest.xml")

        val androidNs = "http://schemas.android.com/apk/res/android"
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }.newDocumentBuilder().parse(manifestFile)

        val appNodes = doc.getElementsByTagName("application")
        assertTrue("AndroidManifest.xml 缺少 <application>", appNodes.length == 1)
        val appEl = appNodes.item(0) as org.w3c.dom.Element
        assertFalse(
            "<application> 不得全局开启 directBootAware=true，防止未适配凭据加密锁定的后台组件在首次解锁前被拉起崩溃",
            appEl.getAttributeNS(androidNs, "directBootAware") == "true",
        )

        val services = doc.getElementsByTagName("service")
        var imeDirectBootAware = false
        for (i in 0 until services.length) {
            val svc = services.item(i) as org.w3c.dom.Element
            if (svc.getAttributeNS(androidNs, "name") == "com.kingzcheung.xime.service.XimeInputMethodService") {
                imeDirectBootAware = svc.getAttributeNS(androidNs, "directBootAware") == "true"
            }
        }
        assertTrue(
            "XimeInputMethodService 必须声明 android:directBootAware=\"true\"，否则单输入法+复杂锁屏密码设备重启后无法弹出键盘解锁（P0-AND-09）",
            imeDirectBootAware,
        )
    }
}
