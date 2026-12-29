package com.kingzcheung.xime.settings

import com.kingzcheung.xime.model.BuiltinModelCatalog
import com.kingzcheung.xime.model.ModelCategory
import com.kingzcheung.xime.model.NativeAbi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 语言放在哪的门禁（他 12-14：西班牙语等补全词表在模型页、日语却在插件页，找不到）。
 * 规则见 [LanguagePacks]：语言只在「语言与方案」开关；语言要下载的数据只在「扩展 › 模型 › 语言」；插件市场不放语言。
 * 新加语言或语言数据放错地方，这里失败，并写出该改哪里。
 */
class LanguagePackPlacementTest {
    private val catalog = BuiltinModelCatalog.models
    private val languageNames = InputLanguage.entries.filter { it != InputLanguage.UNSPECIFIED }.map { it.displayName }

    @Test fun `登记的语言数据都在模型页「语言」一栏`() {
        val wrong = LanguagePacks.models.flatMap { (language, ids) ->
            ids.mapNotNull { id ->
                val model = catalog.firstOrNull { it.id == id }
                when {
                    // Swift 不支持 32 位 x86，那里没有日语转换引擎（BuiltinModelCatalog 里说明了）。
                    model == null && id == BuiltinModelCatalog.JAPANESE_ENGINE && NativeAbi.current == "x86" -> null
                    model == null -> "${language.displayName} 登记了 $id，模型目录里没有"
                    model.category != ModelCategory.LANGUAGE -> "${model.name}（$id）是${language.displayName}的数据，分类要用 ModelCategory.LANGUAGE，现在是 ${model.category}"
                    else -> null
                }
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun `「语言」一栏里每一项都登记了是哪种语言`() {
        val orphans = catalog.filter { it.category == ModelCategory.LANGUAGE && LanguagePacks.languageOf(it.id) == null }
            .map { "${it.name}（${it.id}）在「语言」一栏，但 LanguagePacks.models 没登记它是哪种语言" }
        assertTrue(orphans.joinToString("\n"), orphans.isEmpty())
    }

    @Test fun `名字以语言名开头的下载项都放在「语言」一栏`() {
        val misplaced = catalog.filter { model -> languageNames.any { model.name.startsWith(it) } && model.category != ModelCategory.LANGUAGE }
            .map { "${it.name}（${it.id}）是语言数据，分类要用 ModelCategory.LANGUAGE 并登记进 LanguagePacks，现在是 ${it.category}" }
        assertTrue(misplaced.joinToString("\n"), misplaced.isEmpty())
    }

    @Test fun `有补全词表的语言都登记了`() {
        LetterLanguage.entries.forEach { letter ->
            letter.wordsModel?.let { id ->
                assertEquals("${letter.language.displayName}的补全词表 $id", letter.language, LanguagePacks.languageOf(id))
            }
        }
    }

    @Test fun `插件市场不放语言`() {
        val index = repoFile("store/plugins/index.yaml").readText()
        val names = Regex("""(?m)^  name: (.+)$""").findAll(index).map { it.groupValues[1].trim().trim('\'', '"') }.toList()
        assertTrue("插件市场目录读不到插件名，门禁失效", names.isNotEmpty())
        val languages = names.filter { it in languageNames }
        assertTrue("插件市场里有语言：$languages。语言在「语言与方案」开关，数据放模型目录（LanguagePacks）", languages.isEmpty())
        assertTrue("日语插件已下架，插件市场目录不能再列", JapanesePlugin.ID !in index)
    }

    @Test fun `插件源码里没有只是语言开关的插件`() {
        val manifests = repoFile("plugins").listFiles().orEmpty().mapNotNull { File(it, "manifest.yaml").takeIf(File::isFile) }
        assertTrue("找不到 plugins/*/manifest.yaml，门禁失效", manifests.isNotEmpty())
        val wrong = manifests.filter { file ->
            val text = file.readText()
            val name = Regex("""(?m)^name: (.+)$""").find(text)?.groupValues?.get(1)?.trim()?.trim('\'', '"')
            name in languageNames || Regex("""(?m)^\s+japanese:\s*true""").containsMatchIn(text)
        }.map { it.parentFile.name }
        assertTrue("这些插件是语言开关，语言不能做成插件：$wrong", wrong.isEmpty())
    }

    @Test fun `装过的日语插件按已下架处理`() {
        assertTrue(XimeIndexSource.isRetiredPlugin(JapanesePlugin.ID))
        assertTrue(!XimeIndexSource.mayAutoPlaceButtons(JapanesePlugin.ID))
    }

    /** Gradle 跑单元测试时工作目录是 app/；直接在仓库根跑也认。 */
    private fun repoFile(path: String): File =
        listOf(File("../$path"), File(path)).firstOrNull { it.exists() } ?: error("找不到 $path")
}
