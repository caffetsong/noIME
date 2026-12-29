package com.kingzcheung.xime.model

/** Versioned local catalog: downloads go directly to model publishers, without a market request. */
object BuiltinModelCatalog {
    /** CyIME 自己 Release 里的原样转存（许可见该 Release 的 NOTICE-models.txt），海外线路优先。 */
    private const val RELEASE = "https://github.com/Cyletix/CyIME/releases/download/models/"
    // Firefox Translations (MPL-2.0). Files pinned to Mozilla Remote Settings translations-models-v2
    // decompressedHash/decompressedSize. DownloadMirrors also provides the domestic hf-mirror.com route.
    private const val FIREFOX = "https://huggingface.co/midudev/firefox-translations/resolve/6f6acd72c26975a06a8e61b72d1fbacbd184c23f/"
    const val SPEAKER_MODEL = "speaker-campplus-zh"
    const val SPEAKER_MODEL_FILE = "3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx"
    /** 拍照识别（PP-OCRv5 mobile）。轻量版不带，第一次拍照识别时下载；带模型的安装包仍内置在 assets/ocr/ppocr-v5。 */
    const val OCR_MODEL = "ocr-ppocr-v5"
    /** 拍照识别引擎（OpenCV 原生库）。轻量版不带，和拍照识别模型一起下载（ocr/OcrEngine.kt）。 */
    const val OCR_ENGINE = "ocr-engine"
    /** 手写生僻字模板、日语手写模板（assets/handwriting 里的几份大文件）。轻量版不带，和手写模型、开日语时一起下载（handwriting/HandwritingAssets.kt）。 */
    const val HANDWRITING_RARE = "handwriting-rare"
    const val JAPANESE_HANDWRITING = "japanese-handwriting"
    /** 日语词库（azooKey 词典 zip）和日语转换引擎（libCyAzooKey.so）。轻量版不带，在「语言与方案」打开日语时下载（settings/JapanesePack.kt）。 */
    const val JAPANESE_DICTIONARY = "japanese-dictionary"
    const val JAPANESE_ENGINE = "japanese-engine"

    val models = com.kingzcheung.xime.speech.SpeechModelCatalog.models + CandidateModelCatalog.models + listOf(
        ModelInfo("ochwpro", "手写模型", "本地手写识别模型。", ModelCategory.HANDWRITING,
            // v1.1、v1.2：在 v1.0 上用用户贡献的手写样本微调（只改贡献题里常用字的输出层：v1.1 3 人 100 字，v1.2 45 人 180 字），
            // 字表不变。最新的放第一个。
            versions = listOf(ModelVersion(version = "v1.2", size = "6.7 MB",
                files = listOf(
                    ModelFile("ochwpro.onnx", DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/ochwpro-v1.2-ochwpro.onnx", "8a6095f9ccd222fa391d4e98e2795f478d3d88daaa62d4844677fac18c7acb02", 7001270L, mirrors = listOf(RELEASE + "ochwpro-v1.2-ochwpro.onnx")),
                    ModelFile("char_index.json", "https://www.modelscope.cn/models/bikeand/ochwpro/resolve/master/char_index.json", "171cf2ac23731428ac9dd28f64be82dece5f66a0ca3d674ffb3b567b51532176", 51317L, mirrors = listOf(RELEASE + "ochwpro-v1.0-char_index.json")),
                )),
                ModelVersion(version = "v1.1", size = "6.7 MB",
                files = listOf(
                    ModelFile("ochwpro.onnx", DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/ochwpro-v1.1-ochwpro.onnx", "d625e6b6fa0dc39499bc15a8ac960249fcea9e71e34334522d32524557d1136d", 7001270L, mirrors = listOf(RELEASE + "ochwpro-v1.1-ochwpro.onnx")),
                    ModelFile("char_index.json", "https://www.modelscope.cn/models/bikeand/ochwpro/resolve/master/char_index.json", "171cf2ac23731428ac9dd28f64be82dece5f66a0ca3d674ffb3b567b51532176", 51317L, mirrors = listOf(RELEASE + "ochwpro-v1.0-char_index.json")),
                )),
                ModelVersion(version = "v1.0", size = "6.7 MB",
                files = listOf(
                    ModelFile("ochwpro.onnx", "https://www.modelscope.cn/models/bikeand/ochwpro/resolve/master/ochwpro.onnx", "eb04d62a314c7d7bac4e34d6ce0c24137474d30ff94b929115a621385420ce13", 7001270L, mirrors = listOf(RELEASE + "ochwpro-v1.0-ochwpro.onnx")),
                    ModelFile("char_index.json", "https://www.modelscope.cn/models/bikeand/ochwpro/resolve/master/char_index.json", "171cf2ac23731428ac9dd28f64be82dece5f66a0ca3d674ffb3b567b51532176", 51317L, mirrors = listOf(RELEASE + "ochwpro-v1.0-char_index.json")),
                )))),
        // 中文神经手写增强（可选下载，不替换默认 ochwpro）：CyInk-Zh v3.1 2D 笔顺无关骨干 + 轻量边界切分网络 + 8,555 字/13 万双字词频元数据。
        // 训练来源见 NOTICE.txt（Make Me a Hanzi、AnimCJK、CyIME CC0 社区贡献与 ochwpro MIT 蒸馏，零非商用数据）。
        ModelInfo("handwriting-chinese-neural", "中文手写增强模型（CyInk-Zh）",
            "可选增强：免疫倒笔顺并强化双字连写与 8,105 规范字识别；安装后自动启用，删除后回退默认手写模型。", ModelCategory.HANDWRITING,
            versions = listOf(ModelVersion(version = "v3.1", size = "13.2 MB",
                changelog = "空间条带金字塔 2D 骨干（8,555 类笔顺无关）配双字切分边界网络，倒笔顺与双字连写识别更准。",
                files = listOf(
                    ModelFile("cyink_zh_2d.onnx", RELEASE + "cyink-zh-v3.1-2d.onnx",
                        "8944fdf2d21d591a72f94aa532fefb6994a97bc0c0f56c4e83b3c3c201df2b9e", 12694839L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/cyink-zh-v3.1-2d.onnx")),
                    ModelFile("cyink_zh_boundary.onnx", RELEASE + "cyink-zh-v3.1-boundary.onnx",
                        "1b039719171f79bc8845ec54234794a50f77d9cc0832a553fdbecef7e3bad0b8", 377789L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/cyink-zh-v3.1-boundary.onnx")),
                    ModelFile("cyink_zh_meta.bin", RELEASE + "cyink-zh-v3.1-meta.bin",
                        "34f1fb5821776578c99d1089261f25f5bc2b3dcc7659d3a16d67049e825145ff", 718539L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/cyink-zh-v3.1-meta.bin")),
                )))),
        // 拍照识别：PP-OCRv5 mobile 检测和识别模型（PaddlePaddle，RapidAI/RapidOCR v3.9.2 的 ONNX，Apache-2.0，未改动）；
        // 字符表从识别模型元数据原样取出。国内走魔搭（RapidAI 原仓库、CyIME 仓库），海外走 CyIME Release 转存。
        ModelInfo(OCR_MODEL, "拍照识别模型", "拍照识字用。轻量版第一次用时下载，完整版已内置。", ModelCategory.OTHER,
            versions = listOf(ModelVersion(version = "v5-mobile", size = "20.5 MB",
                files = listOf(
                    ModelFile("ch_PP-OCRv5_det_mobile.onnx", "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.9.2/onnx/PP-OCRv5/det/ch_PP-OCRv5_det_mobile.onnx", "4d97c44a20d30a81aad087d6a396b08f786c4635742afc391f6621f5c6ae78ae", 4819576L,
                        mirrors = listOf(RELEASE + "ocr-ppocr-v5-det-mobile.onnx", DownloadMirrors.CYIME_MODELSCOPE + "models/ocr/ocr-ppocr-v5-det-mobile.onnx")),
                    ModelFile("ch_PP-OCRv5_rec_mobile.onnx", "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.9.2/onnx/PP-OCRv5/rec/ch_PP-OCRv5_rec_mobile.onnx", "5825fc7ebf84ae7a412be049820b4d86d77620f204a041697b0494669b1742c5", 16631306L,
                        mirrors = listOf(RELEASE + "ocr-ppocr-v5-rec-mobile.onnx", DownloadMirrors.CYIME_MODELSCOPE + "models/ocr/ocr-ppocr-v5-rec-mobile.onnx")),
                    // 识别模型自带的字符表，RapidAI 同一版本里有原样的一份 (2026-11-03 核对哈希一致)。
                    ModelFile("ppocrv5-characters.txt", "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.9.2/paddle/PP-OCRv5/rec/ch_PP-OCRv5_rec_mobile/ppocrv5_dict.txt", "d1979e9f794c464c0d2e0b70a7fe14dd978e9dc644c0e71f14158cdf8342af1b", 74012L,
                        mirrors = listOf(RELEASE + "ocr-ppocr-v5-characters.txt", DownloadMirrors.CYIME_MODELSCOPE + "models/ocr/ocr-ppocr-v5-characters.txt")),
                )))),
        // 拍照识别引擎：OpenCV 4.12.0 的 libopencv_java4.so，原样取自 Maven 上 org.opencv:opencv:4.12.0 的 AAR（Apache-2.0），
        // 每个 ABI 打成一个 tar.bz2 传到 Release `models` 和魔搭。轻量版不带，第一次拍照识别时和识别模型一起下载；
        // 完整版、离线包仍在安装包里（app/build.gradle.kts）。按这台手机跑的 ABI 选一份（[NativeAbi]）。
        ModelInfo(OCR_ENGINE, "拍照识别引擎", "拍照识字时处理图片（OpenCV）。轻量版第一次用时下载，完整版已内置。", ModelCategory.OTHER,
            versions = listOf(when (NativeAbi.current) {
                "armeabi-v7a" -> ModelVersion(version = "4.12.0", size = "7.4 MB",
                    archiveUrl = RELEASE + "ocr-engine-opencv-4.12.0-armeabi-v7a.tar.bz2", sha256 = "004ac5715c05070d44c3878cedc4b66cc1c32a783eb338c3bb4fbf7e0e1bd3f2",
                    archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/ocr/ocr-engine-opencv-4.12.0-armeabi-v7a.tar.bz2"),
                    files = listOf(ModelFile("libopencv_java4.so", "", "933fe7879c07fe603ce5e0f6a04298fa4b07e553c6dc83744a2779161d47e773", 15622192L)))
                "x86_64" -> ModelVersion(version = "4.12.0", size = "19.7 MB",
                    archiveUrl = RELEASE + "ocr-engine-opencv-4.12.0-x86_64.tar.bz2", sha256 = "e197526bf6b11fa273f2e2c729b46813cb816c76c436fb89e35093e4cf658e3c",
                    archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/ocr/ocr-engine-opencv-4.12.0-x86_64.tar.bz2"),
                    files = listOf(ModelFile("libopencv_java4.so", "", "373e5a25a92bf6a683fecf4d9c73adaf478c04efad10171d865dcf78b242709a", 55830920L)))
                "x86" -> ModelVersion(version = "4.12.0", size = "14.0 MB",
                    archiveUrl = RELEASE + "ocr-engine-opencv-4.12.0-x86.tar.bz2", sha256 = "2d1699a1f7ea8f56e5f9b8602b2cf8fa0f0929bc3058a26aaf73a41c4248fb3c",
                    archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/ocr/ocr-engine-opencv-4.12.0-x86.tar.bz2"),
                    files = listOf(ModelFile("libopencv_java4.so", "", "d906a2c418230a79689922000e962a6c1cea95925f430183abf331ab3669bfcc", 41727236L)))
                else -> ModelVersion(version = "4.12.0", size = "8.5 MB",
                    archiveUrl = RELEASE + "ocr-engine-opencv-4.12.0-arm64-v8a.tar.bz2", sha256 = "6a9571b82d6f7fae849a230a0db44e009e8681b611791e00ef3d0c2975ac9eb1",
                    archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/ocr/ocr-engine-opencv-4.12.0-arm64-v8a.tar.bz2"),
                    files = listOf(ModelFile("libopencv_java4.so", "", "144bbc9ad0b0bac4ba58f7d53198aead64379e5314f68200968c703d2c1c14ab", 23465088L)))
            })),
        // 手写生僻字模板、日语手写模板：app/src/main/assets/handwriting 里的原文件（scripts/packs/make_packs.py 打包，
        // 换了文件重跑它并改这里，HandwritingPackCatalogTest 对得上才过）。轻量版不带，完整版、离线包仍在安装包里。
        ModelInfo(HANDWRITING_RARE, "手写生僻字", "手写认生僻字用。轻量版随手写模型下载，完整版已内置。", ModelCategory.OTHER,
            versions = listOf(ModelVersion(version = "c2f28f4e", size = "3.8 MB",
                archiveUrl = RELEASE + "handwriting-rare-c2f28f4e.tar.bz2", sha256 = "c2f28f4eefede9b70f844d2db84083b26ddbd76e9ec3f85525d559e98826438d",
                archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/handwriting-rare-c2f28f4e.tar.bz2"),
                files = listOf(
                    ModelFile("hanzi_rare_och.bin", "", "b901f5d89eedcd6614adb606a08926af2c035281e384964376e79595ac6dc26c", 4797590L),
                    ModelFile("hanzi_rare_och.json", "", "f31e0a2396092aea18d0440f5911d8cce2e64cdbbb13f44c94dd74e221f2356b", 60370L),
                )))),
        ModelInfo(JAPANESE_HANDWRITING, "日语手写", "日语手写认假名和汉字用。轻量版开日语时下载，完整版已内置。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "ae50e784", size = "3.0 MB",
                archiveUrl = RELEASE + "japanese-handwriting-ae50e784.tar.bz2", sha256 = "ae50e7840fead3b94733f5fd9f50fedf682d9a342799dda510de979cc4b76150",
                archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/japanese-handwriting-ae50e784.tar.bz2"),
                files = listOf(
                    ModelFile("kana_default_strokes.json", "", "2b82e9b4ee2c463909e385904f604709af411a02463bda0e46cfd66c801870ab", 1087267L),
                    ModelFile("kana_default_och.bin", "", "d906eab4c82fed3450496a155b1e007429946dcc4e850f0493b97db32485fa4c", 2027520L),
                    ModelFile("kana_default_och.json", "", "24396db84969ea66e4d3338e9872dd99ed2badb5f52dcc35d01d89fe5057bb8b", 9606L),
                    ModelFile("japanese_kanji_strokes.json", "", "d3fd183315af5e4e9f5b6c171acbc3e0d31f3689c94870c092fe934ecc71529b", 1450736L),
                    ModelFile("japanese_kanji_och.bin", "", "5cd4ec8bb303905c767d819f0afefb725e135e7c38f88f5dbadc27847dedc6a9", 1013760L),
                    ModelFile("japanese_kanji_och.json", "", "0bac23cf96a695c4b5af96a19ad0058c55c55f3933348c21cf3d1b5a7744e390", 4863L),
                )))),
        // 日语词库：tasks-japanese.gradle.kts 生成的 azooKey 词典 zip（上游固定提交 + Mozc 名词，内容哈希 7776faa0…，
        // 和以前打进安装包的 assets/azookey/dictionary.zip 逐字节相同），原样传到 Release `models` 和魔搭。
        // 轻量版开日语时下载，解到 rime/azookey/dictionary；完整版、离线包仍在安装包里。
        ModelInfo(JAPANESE_DICTIONARY, "日语词库", "日语转换用的 azooKey 词库（含 Mozc 的人名地名）。轻量版开日语时下载，完整版已内置。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "7776faa0", size = "18.3 MB",
                files = listOf(
                    ModelFile("dictionary.zip", RELEASE + "japanese-dictionary-7776faa0.zip", "0fd3bb8689ee4fde6519d0d12ad4fbc7e000d112be566ddae80499c6cbc7c486", 19213569L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/japanese-dictionary-7776faa0.zip")),
                )))),
        // 公式手写（LaTeX）：tools/handwriting_training 训练，只用公开的 MathWriting 2024，不含用户样本；
        // 日语、英文手写的“边写边学”也用它算特征。
        ModelInfo("handwriting-formula", "公式手写模型", "手写数学公式，识别成 LaTeX；日语、英文手写的边写边学也需要它。", ModelCategory.HANDWRITING,
            versions = listOf(ModelVersion(version = "v1", size = "32.4 MB",
                files = listOf(
                    ModelFile("formula_encoder.onnx", RELEASE + "formula-handwriting-v1-encoder.onnx", "c2c55f14e8d3bc892c7f86ec9b237e54f46997300550a5c76501c54b7344b6dd", 21137800L, mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/formula-handwriting-v1-encoder.onnx")),
                    ModelFile("formula_decoder.onnx", RELEASE + "formula-handwriting-v1-decoder.onnx", "ab11c1ceb4cb58b044be89b77c71eb32fcbc53ff1ddfc136c51444b002bdb2a9", 13346580L, mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/formula-handwriting-v1-decoder.onnx")),
                    ModelFile("formula_vocab.json", RELEASE + "formula-handwriting-v1-vocab.json", "73653abb6993d5f2451501c804fb66671c05f86b4165bbe10cb3ef6ef96ec92c", 2003L, mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/formula-handwriting-v1-vocab.json")),
                    ModelFile("formula_meta.json", RELEASE + "formula-handwriting-v1-meta.json", "2ad149afaa9f3872f872e1d4bf9560dfb67be21d08d69ec1a0fa05441cff7541", 205L, mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/handwriting/formula-handwriting-v1-meta.json")),
                )))),
        // 候选注释“释义”用的词典（tools/dictionaries/glossary/build_glossary.py 生成）；id 与 CandidateGlossary.MODEL_ID 一致。
        ModelInfo("candidate-gloss", "候选中英释义词典", "候选注释选「释义」时用：中文候选旁显示英文，英文候选旁显示中文。英→中取自 ECDICT，中→英取自 CC-CEDICT（MDBG）。", ModelCategory.OTHER,
            // v8：去掉俚语／粗口义项，多音字按 Rime 常用读音、义项按英文反查来选（v1 有 几号 → heroin）；补齐常用单字和词组；
            // 常见的说话用短语用电脑上离线翻译翻好、且译回中文一致的才收，不收带地名人名的（带 “+”，只显示）。
            // v10：单字只给常用且意思明确的（公开语料最常用约 870 字人工看过），生僻字不显示；公开聊天语料最常用的词组人工补齐、改正错义项；v11 常用实词不再被过严的筛子挡掉，补“X的”形容词；v12 不用截断的长释义，常用动词加“了”给过去式。
            versions = listOf(ModelVersion(version = "v12", size = "2.7 MB",
                files = listOf(
                    ModelFile("cyime_gloss-v12.tsv", "https://github.com/Cyletix/CyIME/releases/download/models/cyime_gloss-v12.tsv", "46ad175c5ea63cf1d9de5999aa615dbaf09a5689e71dc7d20c17e177fd22e761", 2747059L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime_gloss-v12.tsv")),
                )))),
        // 字幕模式分说话人用的声纹模型（3D-Speaker CAM++ 中文，sherpa-onnx 导出，Apache-2.0）；不是语音识别模型。
        ModelInfo(SPEAKER_MODEL, "声纹模型 · 中文", "字幕模式用来区分不同说话人。", ModelCategory.SPEAKER,
            versions = listOf(ModelVersion(version = "v1.0", size = "27.0 MB",
                files = listOf(
                    // 上游 Release 标签就拼作 recongition；字面量写全，打包脚本按文本解析目录。
                    ModelFile("3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx", "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx", "f682b514c05d947ee3fa91cd6ec6c5c7543479a128373fa29b1faedccd21fd11", 28281138L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/3dspeaker_speech_campplus_sv_zh-cn_16k-common.onnx")),
                )))),
        // 2026-11-03 起不再提供下载：中文边说边出字用 Paraformer，定稿用 SenseVoice / X-ASR（效果更好）。
        // 已经下载、正在用的照旧能用；条目留着，模型管理里可以删。
        ModelInfo("zipformer-zh-int8", "Zipformer · 中文", "中文语音识别，边说边出字。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "v1.0", size = "132.63MB", retired = true,
                archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30.tar.bz2", sha256 = "5a2832047ea1f97dd0dc595b816c230c4bafad65cfc0341fa57517cadc50afd0",
                // 魔搭上的同一归档（2026-10-12 核对哈希一致），国内线路优先用它。
                archiveMirrors = listOf("https://www.modelscope.cn/models/bikeand/asr/resolve/master/sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30.tar.bz2"),
                files = listOf(
                    ModelFile("encoder.int8.onnx", "", "", 0L),
                    ModelFile("decoder.onnx", "", "", 0L),
                    ModelFile("joiner.int8.onnx", "", "", 0L),
                    ModelFile("tokens.txt", "", "", 0L),
                )))),
        // 离线翻译（翻译插件没填 API 时用，translate/OfflineTranslation.kt；引擎 libcytranslate.so 在安装包里）。
        // Mozilla Firefox 翻译模型，取自 storage.googleapis.com/moz-fx-translations-data--303e-prod-translations-data
        // 的 db/models.json（2026-11-08），解压后原样转存到 Release `models` 和魔搭，文件名前加 translate-<方向>-v1-。
        // 中译英：Firefox「Release Android」版 models/zh-en/cjk_retrain_base-memory_cNY_yaJCStGwnTeXgW8A5w，两边共用一个词表。
        ModelInfo("translate-zh-en", "离线翻译 · 中译英", "不联网把中文翻成英文。Mozilla Firefox 的翻译模型。", ModelCategory.OTHER,
            versions = listOf(ModelVersion(version = "v1", size = "52.0 MB",
                files = listOf(
                    ModelFile("model.zhen.intgemm.alphas.bin", RELEASE + "translate-zh-en-v1-model.zhen.intgemm.alphas.bin", "5cd149601802fc8a18124a1c1306144dbbedc058630c4ddb2d53aa76fa9c7c06", 43977787L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/translate/translate-zh-en-v1-model.zhen.intgemm.alphas.bin")),
                    ModelFile("vocab.zhen.spm", RELEASE + "translate-zh-en-v1-vocab.zhen.spm", "dff594318ab7d8b7b60b844ab98ebe6b932ae8045fab15235404c787715965b3", 1359697L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/translate/translate-zh-en-v1-vocab.zhen.spm")),
                    ModelFile("lex.50.50.zhen.s2t.bin", RELEASE + "translate-zh-en-v1-lex.50.50.zhen.s2t.bin", "8524dd4c93ffd7f0ae7be32f77a7c14fea7cdbbebe34ea6ad0ec368d5ddd8b13", 9219192L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/translate/translate-zh-en-v1-lex.50.50.zhen.s2t.bin")),
                )))),
        // 英译中：Firefox「Release」版 models/en-zh/llmaat_finetune10M_qe8_f2_ByQcSxGXQRqGi-UTxYE43g，源、目标各一个词表。
        ModelInfo("translate-en-zh", "离线翻译 · 英译中", "不联网把英文翻成中文。Mozilla Firefox 的翻译模型。", ModelCategory.OTHER,
            versions = listOf(ModelVersion(version = "v1", size = "48.7 MB",
                files = listOf(
                    ModelFile("model.enzh.intgemm.alphas.bin", RELEASE + "translate-en-zh-v1-model.enzh.intgemm.alphas.bin", "ce4486f728641a36269a245248dcb53405e76d96d9eba68dcb4172f29521e092", 42992955L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/translate/translate-en-zh-v1-model.enzh.intgemm.alphas.bin")),
                    ModelFile("srcvocab.enzh.spm", RELEASE + "translate-en-zh-v1-srcvocab.enzh.spm", "bd9b65504acc6d9726dd281f7defc2adb7c2c22d0688fe2f84697de25197c8c5", 806952L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/translate/translate-en-zh-v1-srcvocab.enzh.spm")),
                    ModelFile("trgvocab.enzh.spm", RELEASE + "translate-en-zh-v1-trgvocab.enzh.spm", "aded6993c36e440284d11cec3f6b8aef9c0e43188a772d80be342a713adf223d", 772004L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/translate/translate-en-zh-v1-trgvocab.enzh.spm")),
                    ModelFile("lex.50.50.enzh.s2t.bin", RELEASE + "translate-en-zh-v1-lex.50.50.enzh.s2t.bin", "4a5e5827788060f1d718a8132b69440929387514a045796e9b77f935db68c055", 6506248L,
                        mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/translate/translate-en-zh-v1-lex.50.50.enzh.s2t.bin")),
                )))),
        // 中日互译在本机经英语中转，复用上面的中英文件。日译英使用 Mozilla Android 版本。
        ModelInfo("translate-en-ja", "离线翻译 · 英译日", "中译日需要中译英和英译日两个模型，全程在本机翻译。", ModelCategory.OTHER,
            versions = listOf(ModelVersion(version = "v3.0", size = "47.3 MB", files = listOf(
                ModelFile("model.enja.intgemm.alphas.bin", FIREFOX + "en-ja/model.enja.intgemm.alphas.bin", "59ae659f9bb63e4f81f474fe3c03d3f4499434b5f9e779fab7c12a45f31fd562", 43849787L),
                ModelFile("srcvocab.enja.spm", FIREFOX + "en-ja/srcvocab.enja.spm", "970c98d174fc01e0339fbabbf45af36a4be3f26f819ec1a5ea1189f71e091889", 796275L),
                ModelFile("trgvocab.enja.spm", FIREFOX + "en-ja/trgvocab.enja.spm", "3b3d9f8f3a034d98d0a476f1794fa79c01e4e98a967ceb6777a66ba2d03ec1e1", 827144L),
                ModelFile("lex.50.50.enja.s2t.bin", FIREFOX + "en-ja/lex.50.50.enja.s2t.bin", "edfb7eb47b98a2689b804ab3614c31b24f1257aa54b1154da3d85e1ae8152d9f", 4128360L),
            )))),
        ModelInfo("translate-ja-en", "离线翻译 · 日译英", "日译中需要日译英和英译中两个模型，全程在本机翻译。", ModelCategory.OTHER,
            versions = listOf(ModelVersion(version = "v3.1", size = "52.2 MB", files = listOf(
                ModelFile("model.jaen.intgemm.alphas.bin", FIREFOX + "ja-en/model.jaen.intgemm.alphas.bin", "3a603e20bfe1be86071913f9e23ab5129075bc0a8490151020ac4821e4f17302", 43977787L),
                ModelFile("vocab.jaen.spm", FIREFOX + "ja-en/vocab.jaen.spm", "5cb217758bae05877bb3f0c2f612e4e7c1e4cb03c10db11f4a47098d7ae62919", 1443222L),
                ModelFile("lex.50.50.jaen.s2t.bin", FIREFOX + "ja-en/lex.50.50.jaen.s2t.bin", "525f412f0d210536c2933c78ae395fa0bf2b5ee6cc5dda61ebc2e79410ebaee4", 9348172L),
            )))),
        // 字母逐字上屏的语言（LetterLanguage）的补全词表：不进安装包，开启语言时下载。
        // 源文件在 tools/wordlists（build_words.py 生成，来源见 NOTICE），原样传到 Release `models` 和魔搭。
        ModelInfo("words-es", "西班牙语补全词表", "西班牙语键盘的单词补全，约 4 万个常用词。不打重音也能补全：cancion → canción、ano → año。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.34 MB",
                files = listOf(ModelFile("cyime-words-es-v1.txt", RELEASE + "cyime-words-es-v1.txt", "883f448de2eb617dd1e8269d8b3ce6c63a253c08c2b4e7ec9df27cfc606be9cf", 351490L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-es-v1.txt")))))),
        ModelInfo("words-de", "德语补全词表", "德语键盘的单词补全，约 4 万个常用词。不打变音也能补全：uber → über、strasse → Straße。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.35 MB",
                files = listOf(ModelFile("cyime-words-de-v1.txt", RELEASE + "cyime-words-de-v1.txt", "0b72230518bd82fe1e19b28f54154b2fdf91d4513c4c87cdec700ed051b2203a", 365973L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-de-v1.txt")))))),
        ModelInfo("words-fr", "法语补全词表", "法语键盘的单词补全，约 4 万个常用词。不打重音也能补全：tres → très、francais → français。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.32 MB",
                files = listOf(ModelFile("cyime-words-fr-v1.txt", RELEASE + "cyime-words-fr-v1.txt", "5ed4378b44aecce3afba69f312bbb802f53ede4b8f8c3a941370a9a791b95a19", 339957L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-fr-v1.txt")))))),
        ModelInfo("words-it", "意大利语补全词表", "意大利语键盘的单词补全，约 4 万个常用词。不打重音也能补全：perche → perché、citta → città。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.34 MB",
                files = listOf(ModelFile("cyime-words-it-v1.txt", RELEASE + "cyime-words-it-v1.txt", "a746aaaea5d3142fe22dc940cf8f390709242bddbc7a71d4dca67124cfc1d5a2", 356137L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-it-v1.txt")))))),
        ModelInfo("words-pt", "葡萄牙语（巴西）补全词表", "巴西葡萄牙语键盘的单词补全，约 3.8 万个常用词。不打重音也能补全：nao → não、voce → você、coracao → coração。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.33 MB",
                files = listOf(ModelFile("cyime-words-pt-v1.txt", RELEASE + "cyime-words-pt-v1.txt", "d3d0d57fde7eed01f474a13029d15f05aaaccb23ab6cd84762cbca1e607133a3", 345846L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-pt-v1.txt")))))),
        ModelInfo("words-ru", "俄语补全词表", "俄语键盘的单词补全，约 4 万个常用词。不打 ё 也能补全：еще → ещё。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.62 MB",
                files = listOf(ModelFile("cyime-words-ru-v1.txt", RELEASE + "cyime-words-ru-v1.txt", "7a818abbe5e85670b76cdac369453848c664540122cf33112365eae749728177", 654612L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-ru-v1.txt")))))),
        ModelInfo("words-ko", "韩语补全词表", "韩语键盘的单词补全，约 4 万个常用词。按键比，打到一半也能补全：안녕핫 → 안녕하세요。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.41 MB",
                files = listOf(ModelFile("cyime-words-ko-v1.txt", RELEASE + "cyime-words-ko-v1.txt", "b5150d38746139db8d8af66704d7c94ef4da4335b77d38224c9bc0be9a708a7f", 425080L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-ko-v1.txt")))))),
        ModelInfo("words-vi", "越南语补全词表", "越南语键盘的音节补全，约 6 千个常用音节。不打声调也能补全：nguoi → người、duoc → được。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.03 MB",
                files = listOf(ModelFile("cyime-words-vi-v1.txt", RELEASE + "cyime-words-vi-v1.txt", "ba0b904e941d1f60826b54a36b8b272aa866bfeec97cd1b2b836636a36b0aa22", 35000L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-vi-v1.txt")))))),
        ModelInfo("words-ms", "马来语补全词表", "马来语键盘的单词补全，约 2 万个常用词。叠词打 kanak- 就补 kanak-kanak，马来语词不够时补英文词。", ModelCategory.LANGUAGE,
            versions = listOf(ModelVersion(version = "v1", size = "0.20 MB",
                files = listOf(ModelFile("cyime-words-ms-v1.txt", RELEASE + "cyime-words-ms-v1.txt", "df3794541aa76d58bdd9bf5cd3e1534b355c6c9eb091bb63879ceb09ed510e64", 199430L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/cyime-words-ms-v1.txt")))))),
        // 日语转换引擎：tools/azookey/build-android.sh 编译的 libCyAzooKey.so（和 tasks-japanese.gradle.kts 登记的哈希相同），
        // 每个 ABI 一个 tar.bz2。Swift 不支持 32 位 x86，那里没有这一项（日语照旧只显示罗马字）。
        // 日语翻译器（jni/cyime_azookey）先找安装包里的，再找这里下载的 files/models/japanese-engine。
    ) + listOfNotNull(if (NativeAbi.current == "x86") null else
        ModelInfo(JAPANESE_ENGINE, "日语转换引擎", "把假名转换成汉字（azooKey）。轻量版开日语时下载，完整版已内置。", ModelCategory.LANGUAGE,
            versions = listOf(when (NativeAbi.current) {
                "armeabi-v7a" -> ModelVersion(version = "01f5b76a", size = "5.8 MB",
                    archiveUrl = RELEASE + "japanese-engine-azookey-01f5b76a-armeabi-v7a.tar.bz2", sha256 = "67508e978a5f5344fd2df0f729342aa0b364b06ab765052a38ebcf55a53af4c7",
                    archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/japanese-engine-azookey-01f5b76a-armeabi-v7a.tar.bz2"),
                    files = listOf(ModelFile("libCyAzooKey.so", "", "01f5b76a443b22993de965aa3c4d0eeca67afb1b087451ca9b7bc585cd318f19", 15919728L)))
                "x86_64" -> ModelVersion(version = "6589da41", size = "5.6 MB",
                    archiveUrl = RELEASE + "japanese-engine-azookey-6589da41-x86_64.tar.bz2", sha256 = "ca4dce56918c5b9dfaa289b7a21c8bc71adefc642e7f3b5323a9993ad4b46b6d",
                    archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/japanese-engine-azookey-6589da41-x86_64.tar.bz2"),
                    files = listOf(ModelFile("libCyAzooKey.so", "", "6589da4104294f49b430b1a65000b6e6a064841298bad6ef9303ebc3518287dc", 17043248L)))
                else -> ModelVersion(version = "16907c1a", size = "5.3 MB",
                    archiveUrl = RELEASE + "japanese-engine-azookey-16907c1a-arm64-v8a.tar.bz2", sha256 = "344037fa37a2cd65cc3005201bcf7e2ca23a51c039f3c7cfc1232590c16180d0",
                    archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/words/japanese-engine-azookey-16907c1a-arm64-v8a.tar.bz2"),
                    files = listOf(ModelFile("libCyAzooKey.so", "", "16907c1acf748d8b0b731106fcc65c07d70f72eb04d6a5430718b39604b53b50", 15978288L)))
            })),
    )
}
