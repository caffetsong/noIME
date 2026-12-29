package com.kingzcheung.xime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 所有布局 × 所有功能跑一遍（12-07 他：不能每个功能、每个自定义布局一个一个地加，要从结构上保证）。
 *
 * 会失败的情况，以及该怎么办：
 * - 加了新的布局种类（[LayoutKind]）或 xime.yaml 里加了新键盘段，样例里没有 → 在 [samples] / [builtInSections] 里加上。
 * - 加了新功能、改了例外或能力，矩阵变了 → 看 build/layout-feature-matrix.txt 里的新表，确认每个「不开」都有真实原因，
 *   再把它抄到 src/test/resources/layout-feature-matrix.txt（这张表就是给人看的总表）。
 * - 一条例外再没有布局用得上 → 删掉那条例外（多半是功能已经做完了）。
 * - 登记了功能却没有代码用它 → 功能的开关处要调 LayoutFeatures.supports(LayoutFeature.X, …)。
 */
class LayoutFeatureMatrixTest {
    private class Sample(val name: String, val layout: InputLayout, val tapsLowercase: Boolean = false, val merged: Boolean = false)

    private val customId = "custom_pinyin_" + "0123456789abcdef".repeat(2)

    /** 每种布局一个代表，内置、自建、合并键、导入的都在里面。 */
    private val samples = listOf(
        Sample("26键", InputLayout.QWERTY),
        Sample("各语言字母键盘(AZERTY 等)", InputLayout("azerty_french", "AZERTY", LayoutKind.ALPHABETIC)),
        Sample("自建单字母排列", InputLayout(customId, "自建", LayoutKind.ALPHABETIC)),
        Sample("九键", InputLayout.T9),
        Sample("14键", InputLayout.MERGED14),
        Sample("17键", InputLayout("qwerty_17", "17键", LayoutKind.MERGED), tapsLowercase = true, merged = true),
        Sample("18键", InputLayout("qwerty_18", "18键", LayoutKind.MERGED), tapsLowercase = true, merged = true),
        Sample("乱序十七", InputLayout("qwerty_lxsq17", "乱序17键", LayoutKind.MERGED), tapsLowercase = true),
        Sample("自建合并键(十八键等)", InputLayout(customId, "自建十八键", LayoutKind.MERGED), tapsLowercase = true, merged = true),
        Sample("导入合并键(键送大写/符号)", InputLayout("imported_merged", "导入", LayoutKind.MERGED), merged = true),
        Sample("注音", InputLayout.ZHUYIN),
        Sample("假名九键", InputLayout.KANA),
        Sample("笔画", InputLayout.STROKE),
        Sample("手写", InputLayout.HANDWRITING),
        Sample("数字键盘", InputLayout.NUMBER),
    )

    /** xime.yaml 里每个键盘段归哪个样例。新加的段不在这里，测试失败。 */
    private val builtInSections = mapOf(
        "qwerty" to "26键", "qwerty_en" to "26键", "qwerty_cangjie" to "26键",
        "qwerty_japanese" to "各语言字母键盘(AZERTY 等)", "qwerty_spanish" to "各语言字母键盘(AZERTY 等)",
        "qwerty_german" to "各语言字母键盘(AZERTY 等)", "qwerty_french" to "各语言字母键盘(AZERTY 等)",
        "azerty_french" to "各语言字母键盘(AZERTY 等)", "qwerty_italian" to "各语言字母键盘(AZERTY 等)",
        "qwerty_portuguese" to "各语言字母键盘(AZERTY 等)",
        "qwerty_vietnamese" to "各语言字母键盘(AZERTY 等)", "qwerty_malay" to "各语言字母键盘(AZERTY 等)",
        "jcuken_russian" to "各语言字母键盘(AZERTY 等)", "dubeolsik_korean" to "各语言字母键盘(AZERTY 等)",
        "qwerty_14" to "14键", "qwerty_17" to "17键", "qwerty_18" to "18键", "qwerty_lxsq17" to "乱序十七",
        "zhuyin" to "注音", "japanese_kana" to "假名九键", "t9" to "九键", "stroke" to "笔画", "handwriting" to "手写",
    )

    private fun traits(sample: Sample) = LayoutTraits.of(sample.layout, object : LayoutKeyProbe {
        override fun tapsLowercaseLetters(layoutId: String) = sample.tapsLowercase
        override fun hasMergedKeys(layoutId: String) = sample.merged
        override fun slidesOutLetters(layoutId: String) = sample.merged && layoutId == customId
    })

    @Test fun everyLayoutKindHasASample() {
        val missing = LayoutKind.entries.filter { kind -> samples.none { it.layout.kind == kind } }
        assertTrue("新的布局种类没有样例，在 samples 里加一个：$missing", missing.isEmpty())
    }

    @Test fun everyBuiltInKeyboardSectionIsCovered() {
        val yaml = File("src/main/assets/xime.yaml").readLines()
        val sections = yaml.indices.filter { i ->
            Regex("""^  [a-z][a-z0-9_]*:\s*$""").matches(yaml[i]) &&
                yaml.drop(i + 1).takeWhile { !Regex("""^ {0,2}\S""").containsMatchIn(it) }.any { it.trim().startsWith("schemas:") }
        }.map { yaml[it].trim().removeSuffix(":") }
        assertTrue("没读到 xime.yaml 的键盘段", sections.size > 10)
        val missing = sections.filterNot { it in builtInSections }
        assertTrue("xime.yaml 新加的键盘段没进布局矩阵（在 builtInSections 里写它归哪个样例）：$missing", missing.isEmpty())
        val unknownSamples = builtInSections.values.toSet() - samples.map { it.name }.toSet()
        assertTrue("builtInSections 指向不存在的样例：$unknownSamples", unknownSamples.isEmpty())
    }

    /** 每个「不开」都有原因；整张表和登记的一样。 */
    @Test fun matrixMatchesTheReviewedTable() {
        val actual = render()
        File("build").mkdirs()
        File("build/layout-feature-matrix.txt").writeText(actual)
        val expected = File("src/test/resources/layout-feature-matrix.txt").takeIf { it.isFile }?.readText()
        assertEquals("功能 × 布局的表变了：看 build/layout-feature-matrix.txt，每个「不开」都有真实原因再抄到 " +
            "src/test/resources/layout-feature-matrix.txt", expected, actual)
    }

    @Test fun everyExceptionIsStillNeeded() {
        val unused = LayoutFeatures.exceptions.filter { exception ->
            samples.none { sample -> exception.feature.schemes.any { scheme -> exception.applies(traits(sample), scheme) } }
        }
        assertTrue("这些例外已经没有布局用得上，删掉：" + unused.joinToString { "${it.feature.title}/${it.layouts}" }, unused.isEmpty())
        val blank = LayoutFeatures.exceptions.filter { it.reason.isBlank() || it.layouts.isBlank() }
        assertTrue("例外要写清楚哪些布局、为什么", blank.isEmpty())
    }

    /** 登记的功能都真的在用：功能的开关处调 LayoutFeatures.supports(LayoutFeature.X, …)，不另写布局判断。 */
    @Test fun everyFeatureIsWiredInTheApp() {
        val root = File("src/main/java")
        val owner = File(root, "com/kingzcheung/xime/settings/LayoutFeatures.kt").canonicalFile
        val code = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.canonicalFile != owner }
            .joinToString("\n") { it.readText() }
        val unused = LayoutFeature.entries.filter { "LayoutFeature.${it.name}" !in code }
        assertTrue("这些功能登记了但没接到代码里：$unused", unused.isEmpty())
    }

    /** 12-07 群友报的那个：自建十八键和 14 键一样有局部修改，全拼、双拼都有。 */
    @Test fun customMergedLayoutHasPartialEdit() {
        // 自建十八键和 14 键一样有局部修改（12-07 群友报的那个）。
        val custom = traits(samples.single { it.name == "自建合并键(十八键等)" })
        assertTrue(LayoutFeatures.decide(LayoutFeature.SENTENCE_DRAG_EDIT, InputScheme.PINYIN, custom).supported)
        assertTrue(LayoutFeatures.decide(LayoutFeature.SENTENCE_DRAG_EDIT, InputScheme.DOUBLE_PINYIN, custom).supported)
    }

    private fun render(): String = buildString {
        appendLine("# 功能 × 布局（LayoutFeatureMatrixTest 生成；改了功能、能力或例外后照 build/layout-feature-matrix.txt 更新）")
        appendLine("# ✓ = 开；✗ = 不开，后面是原因；方案不归这个功能管的不列。")
        for (feature in LayoutFeature.entries) {
            appendLine()
            appendLine("## ${feature.title}（${feature.name}）")
            for (sample in samples) {
                val t = traits(sample)
                val cells = feature.schemes.sortedBy { it.ordinal }.map { scheme ->
                    val d = LayoutFeatures.decide(feature, scheme, t)
                    scheme.displayName + (if (d.supported) " ✓" else " ✗ " + d.reason)
                }
                appendLine("- ${sample.name}：" + cells.joinToString("；"))
            }
        }
    }
}
