package com.kingzcheung.xime.settings

import com.charleskorn.kaml.DuplicateKeyException
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlException

/**
 * 配置编辑器保存前看一眼 YAML 能不能读（#844）：同一层写了两个 `patch:` 这类重复的键，Rime 部署时会失败或只认其中一块，
 * 以前照样存下去、到部署才出问题。读不了时返回给人看的一句话（带行号），能读返回 null。
 * 只检查，不改写：合并、挑哪一块留给用户。
 */
internal object RimeYamlCheck {
    private val yaml = Yaml(configuration = YamlConfiguration(strictMode = false,
        anchorsAndAliases = com.charleskorn.kaml.AnchorsAndAliases.Permitted(maxAliasCount = UInt.MAX_VALUE)))

    fun problem(text: String): String? {
        if (text.isBlank()) return null
        return try {
            yaml.parseToYamlNode(text.removePrefix("﻿"))
            null
        } catch (e: DuplicateKeyException) {
            "第 ${e.line} 行的「${e.key.removeSurrounding("'")}」重复了：第 ${e.originalLocation.line} 行已经有一个。Rime 只会认其中一块，或者整份读不了。"
        } catch (e: YamlException) {
            "第 ${e.line} 行附近格式不对：${e.message?.lineSequence()?.firstOrNull().orEmpty()}"
        } catch (e: RuntimeException) {
            // 空字符这类控制字符，底层的读取器抛的不是 YamlException；以前没接住，点保存时整个设置页退出。
            val at = text.indexOfFirst { it < ' ' && it !in "\t\n\r" }
            if (at < 0) "读不了：${e.message?.lineSequence()?.firstOrNull().orEmpty()}"
            else "第 ${text.take(at).count { it == '\n' } + 1} 行有看不见的控制字符，Rime 读不了，删掉再存。"
        }
    }
}
