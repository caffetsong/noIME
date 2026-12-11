package com.kingzcheung.xime.model

/** Optional scoring resources; ordinary Chinese dictionaries do not depend on these downloads. */
object CandidateModelCatalog {
    const val GRAMMAR = "t9-grammar"
    const val SENTENCE = "t9-sentence"
    const val NGRAM = "t9-ngram"
    const val NGRAM_SMALL = "t9-ngram-small"
    const val NGRAM_LITE = "t9-ngram-lite"
    /** 整句模型的几档，写同一个 rime/t9_ngram.lm，只用一档。 */
    val NGRAM_TIERS = listOf(NGRAM, NGRAM_SMALL, NGRAM_LITE)
    private const val SOURCE = "https://raw.githubusercontent.com/Cyletix/CyIME/6cc85b1c08a90a68eca0bd8d018fdb33e7e3d791/app/src/main/assets/rime_chinese/"
    val models = listOf(
        // 引擎按方案的 t9/ngram_model 在 rime 用户目录找 t9_ngram.lm；文件名必须保持 .lm。
        // 完整版与精简版写同一个文件名，装哪个九键就用哪个；紧凑格式（c3）内容与原 370 MB 文件相同，旧文件仍可读。
        ModelInfo(NGRAM, "整句模型(完整，181 MB)", "九键、14 键、26 键、双拼都用：按常用说法给整句排序，长句更准。推荐。", ModelCategory.CANDIDATE,
            versions = listOf(
            // 2026-11-05：语料里的「觉的」改成「觉得」（2445 处），其余与 v3-ls-tri-c3 相同；回放候选不变、「就」后 58333 出「觉得」。
            ModelVersion(version = "v3-ls-tri-jue1105-c3", size = "202.9 MB", changelog = "「觉的」改成「觉得」，其余不变。", files = listOf(
                ModelFile("t9_ngram.lm", "https://github.com/Cyletix/CyIME/releases/download/models/t9_ngram-v3-ls-tri-jue1105-c3.lm",
                    "8b2bc59bfeb961afb7f4e2338c64a1d19972f9be3bc8bf43afb3c164765b91bc", 212705538L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "t9_ngram-v3-ls-tri-jue1105-c3.lm")),
            )),
            ModelVersion(version = "v3-ls-tri-c3", retired = true, changelog = "被 v3-ls-tri-jue1105-c3 取代（只修了「觉的」）。", size = "202.9 MB", files = listOf(
                ModelFile("t9_ngram.lm", "https://github.com/Cyletix/CyIME/releases/download/models/t9_ngram-v3-ls-tri-c3.lm",
                    "11cee2cbd87f42cb18ddcd2b38ac2c2ef9e4a778c64da68f8c6f615e4050c867", 212706156L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "t9_ngram-v3-ls-tri-c3.lm")),
            )),
            // 旧版 370 MB 格式：只用来认出老版本留下的文件，让它在模型管理里可见、可删、可被新版替换；不作为下载版本。
            ModelVersion(version = "v3-ls-tri", retired = true, changelog = "旧格式，可删除后改装新版。", size = "350.6 MB", files = listOf(
                ModelFile("t9_ngram.lm", "https://github.com/Cyletix/CyIME/releases/download/models/t9_ngram-v3-ls-tri.lm",
                    "766c21385a6d3e5ad22a0367373531d0c7bed4bc31074a5265da8ad1a3d46f12", 367598664L),
            )))),
        ModelInfo(NGRAM_SMALL, "整句模型(精简，105 MB)", "完整版的一半大小，几乎一样准。几档选一。NoIME 自行训练。", ModelCategory.CANDIDATE,
            versions = listOf(ModelVersion(version = "v4-ls-p5e-8-c3", size = "104.6 MB", files = listOf(
                ModelFile("t9_ngram.lm", "https://github.com/Cyletix/CyIME/releases/download/models/t9_ngram-v4-ls-p5e-8-c3.lm",
                    "7d346a1fa2b332bdd764d1b91bc8002526cb7d563fea091f6b861279be025c4e", 109685894L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "t9_ngram-v4-ls-p5e-8-c3.lm")),
            )))),
        // 2026-12-02 小模型：轻量版不带整句模型（106–109 下载量 46%），推荐配置和设置首页都强烈推荐先下它（他 12-02）。
        // 从 v10d 裁出（ngram_shrink，不用语料：全部单字、x没x、中英混合词和最常用的词共 20 万个，100 万二元、50 万三元，
        // 重算回退权重）。6457 句首选对，不装 / 小 / 精简 / 完整 v10d：26 键 4402 / 4798 / 4931 / 4974，
        // 双拼 4418 / 4817 / 4966 / 5004，九键 3071 / 3880 / 4117 / 4116，14 键 3449 / 3982 / 4088 / 4103。每键只比不装多 0.1–0.5 ms（云端）。
        ModelInfo(NGRAM_LITE, "整句模型(小，17 MB)", "强烈推荐：只有 17 MB，打字一样快，比不装准得多；精简版、完整版再准一些。几档选一。NoIME 自行训练。", ModelCategory.CANDIDATE,
            versions = listOf(ModelVersion(version = "v10d-s1", size = "16.9 MB", files = listOf(
                ModelFile("t9_ngram.lm", "https://github.com/Cyletix/CyIME/releases/download/models/t9_ngram-v10d-s1.lm",
                    "921a684bb6569c343ae897bde7a6e729af3e05756214aa0c4c0a35029417d87b", 17756968L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "t9_ngram-v10d-s1.lm")),
            )))),
        // 九键词组模型在全部回放测试集上都比它准（t9-ngram-handover-20261010.md），体积不到它的三分之一：不再提供下载。
        // 条目保留：认出已下载的文件；没装词组模型的人它仍在起作用，装了词组模型后由 dropSupersededGrammar 删掉。
        ModelInfo(GRAMMAR, "九键语法增强(已停用)", "已停用，请改装整句模型。来源：RIME-LMDG，CC-BY-4.0。", ModelCategory.CANDIDATE,
            versions = listOf(ModelVersion(version = "lts-e34500ab", retired = true, size = "398.7 MB", files = listOf(
                // 上游 2026-10-30 前又替换了 LTS 资产（仍是 Rime::Grammar/1.0 格式，418,078,764 字节），资产 650124920 那份已下不到。
                // 先走上游固定文件名，上游再换文件时哈希对不上，就改用 CyIME Release 里转存的这一份。
                ModelFile("wanxiang-lts-zh-hans.gram", "https://github.com/amzxyz/RIME-LMDG/releases/download/LTS/wanxiang-lts-zh-hans.gram",
                    "e34500ab44626dc039a0641792ecba98ab63307646eb3d29186be56608ffe094", 418078764L,
                    mirrors = listOf("https://github.com/Cyletix/CyIME/releases/download/models/wanxiang-lts-zh-hans-e34500ab.gram")),
            )),
            ModelVersion(version = "lts-650124920", retired = true, size = "380.0 MB", files = listOf(
                // 上游 2026-10-17 替换了 LTS 资产（同为 Rime::Grammar/1.0 格式），旧资产 602588267 已 404。
                ModelFile("wanxiang-lts-zh-hans.gram", "https://api.github.com/repos/amzxyz/RIME-LMDG/releases/assets/650124920",
                    "1849e5e4acbdbfaf41fceeb86b739d5d0c85d574bd8a688562cba1e6beb78488", 398505004L),
            )),
            // 旧版：上游已下架，只用来认出设备上已有的文件并允许删除。
            ModelVersion(version = "lts-602588267", retired = true, size = "390.4 MB", files = listOf(
                ModelFile("wanxiang-lts-zh-hans.gram", "https://api.github.com/repos/amzxyz/RIME-LMDG/releases/assets/602588267",
                    "873cbbb359fcf4df8b200183683ddc8be7b321eac4c864f8d2c7fc3136d4279f", 409412652L),
            )))),
        // 九键方案已不再加载这个模型；条目保留，让已下载的用户能在模型管理里删除它。
        ModelInfo(SENTENCE, "九键长句增强(已停用)", "已停用，可删除。来源：UER-py，Apache-2.0。", ModelCategory.CANDIDATE,
            versions = listOf(ModelVersion(version = "uer-int8-v1", retired = true, size = "33.8 MB", files = listOf(
                ModelFile("t9_sentence.vocab", SOURCE + "t9_sentence.vocab",
                    "45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c", 109540L),
                ModelFile("t9_sentence.onnx", SOURCE + "t9_sentence.onnx",
                    "159576a96e282f929f5726d53bae5322dc41235d3deef40e806297d9e69ca4fc", 35300003L),
            )))),
    )
}
