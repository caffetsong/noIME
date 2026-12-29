package com.kingzcheung.xime.speech

import com.kingzcheung.xime.model.*

/** Pinned official exports, independently available even if the original market is offline. */
object SpeechModelCatalog {
    const val ZIPFORMER = "zipformer-zh-int8"
    const val ZIPFORMER_JA = "zipformer-ja-reazonspeech-fp32"
    const val ZIPFORMER_JA_INT8 = "zipformer-ja-reazonspeech-int8"
    fun isJapaneseZipformer(id: String) = id == ZIPFORMER_JA || id == ZIPFORMER_JA_INT8
    const val ZIPFORMER_TWO_PASS = "zipformer-sensevoice"
    const val PARAFORMER = "paraformer-zh-en-int8"
    const val SENSEVOICE = "sensevoice-multilingual-int8"
    const val TWO_PASS = "paraformer-sensevoice"
    /**
     * 边说边出字：X-ASR 480 ms 流式 Zipformer（中英、自带标点）。2026-12-15 同录音对 Paraformer：公开 152 段字错率 10.66→6.20%，
     * 他本人 53 段 17.52→7.75%；平板载入 4.0 s 对 1.3 s（zipformer-caption-1215）。下载了就由调度器代替 Paraformer。
     */
    const val XSTREAM = "xasr-480ms-zh-en-punct-int8"
    /** [XSTREAM] 边说边出字 + SenseVoice 停顿后校正。 */
    const val XSTREAM_TWO_PASS = "xstream-sensevoice"
    /** 整句定稿的可选模型：X-ASR 中英 Zipformer（离线、自带标点）；何时代替 SenseVoice 见 [SpeechModelSelection.xasrFinalizes]。 */
    const val XASR = "xasr-zh-en-punct-int8"
    /** 长录音与音视频导入深度精修大模型：Qwen3-ASR 0.6B INT8（上游官方归档，国内走 CyIME 魔搭副本）。 */
    const val QWEN3_ASR_06B = "qwen3-asr-0.6b-int8"
    /** CyIME 自己 Release 里的原样转存（哈希与原站一致）：HuggingFace 和它的国内镜像都下不来时用。 */
    private const val RELEASE = "https://github.com/Cyletix/CyIME/releases/download/models/"
    private const val reazonBase = "https://huggingface.co/reazon-research/reazonspeech-k2-v2/resolve/291488c8151be24d7da4bf7af26e533fad96e407"
    val models = listOf(
        ModelInfo(ZIPFORMER_JA_INT8, "Zipformer · 日语轻量", "约 153 MB，边说边预览，停顿后定稿。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "291488c8151b", size = "153.0 MB", files = listOf(
                ModelFile("encoder-epoch-99-avg-1.int8.onnx", "$reazonBase/encoder-epoch-99-avg-1.int8.onnx", "2c7bd08a8a99f9ddd0d9e458456577b1f6279214e51426f114f9eced44c54e1d", 154670139L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-int8-291488c8151b-encoder-epoch-99-avg-1.int8.onnx")),
                ModelFile("decoder-epoch-99-avg-1.int8.onnx", "$reazonBase/decoder-epoch-99-avg-1.int8.onnx", "8f0bff94d38797b03b762634ed03211a8e303d06cc4603cdd0cf4199d6eb1485", 2959337L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-int8-291488c8151b-decoder-epoch-99-avg-1.int8.onnx")),
                ModelFile("joiner-epoch-99-avg-1.int8.onnx", "$reazonBase/joiner-epoch-99-avg-1.int8.onnx", "49cc7ea1d3d35a40a27442db5e89996da64bf0e683a903dce76e99e57a12e4de", 2696970L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-int8-291488c8151b-joiner-epoch-99-avg-1.int8.onnx")),
                ModelFile("tokens.txt", "$reazonBase/tokens.txt", "2c3ac659818a48a0c04010e0593bbc4d7c8a24a054340b01131499c05fd52def", 45754L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-int8-291488c8151b-tokens.txt"))
            )))),
        ModelInfo(ZIPFORMER_JA, "Zipformer · 日语原版", "约 586 MB，边说边预览，停顿后定稿，加载较慢。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "291488c8151b", size = "586.4 MB", files = listOf(
                ModelFile("encoder-epoch-99-avg-1.onnx", "$reazonBase/encoder-epoch-99-avg-1.onnx", "ecdb0b771e16104aaf8e579cb3c1e32fbd589eb641c5946d82b615bd366c5f96", 592347848L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-fp32-291488c8151b-encoder-epoch-99-avg-1.onnx")),
                ModelFile("decoder-epoch-99-avg-1.onnx", "$reazonBase/decoder-epoch-99-avg-1.onnx", "58b18211ae06265466bfa17172dab574df94f76c8bcb61a3640c28ba860e4124", 11767836L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-fp32-291488c8151b-decoder-epoch-99-avg-1.onnx")),
                ModelFile("joiner-epoch-99-avg-1.onnx", "$reazonBase/joiner-epoch-99-avg-1.onnx", "d38a81d1191c9ed6de6a1719503692e07e3e973e2364adde0abae5eaaded1174", 10720115L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-fp32-291488c8151b-joiner-epoch-99-avg-1.onnx")),
                ModelFile("tokens.txt", "$reazonBase/tokens.txt", "2c3ac659818a48a0c04010e0593bbc4d7c8a24a054340b01131499c05fd52def", 45754L,
                    mirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/zipformer-ja-reazonspeech-fp32-291488c8151b-tokens.txt"))
            )))),
        // Paraformer、SenseVoice 国内原来只有 hf-mirror 一条线路，两百多 MB 常常很慢：加 CyIME 魔搭仓库的同名副本
        // （和 Release `models` 逐字节相同，下载后仍按哈希校验；魔搭上还没有时 404，自动换下一条）。
        ModelInfo("paraformer-zh-en-int8", "Paraformer · 中英", "中英识别，边说边出字。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "8e40c43232a1", size = "226.2 MB", files = listOf(
                ModelFile("decoder.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/8e40c43232a1c5c66c82111efc5820d3accca11b/decoder.int8.onnx", "f3cca9f77bb9d93c8fcbfb63ae617b6b1ee96818df3aa3b151c40658fe38594f", 71664561L,
                    mirrors = listOf(RELEASE + "paraformer-zh-en-int8-8e40c43232a1-decoder.int8.onnx", DownloadMirrors.CYIME_MODELSCOPE + "models/speech/paraformer-zh-en-int8-8e40c43232a1-decoder.int8.onnx")),
                ModelFile("encoder.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/8e40c43232a1c5c66c82111efc5820d3accca11b/encoder.int8.onnx", "81a70226a8934e6ed92aa1d4fc486b428b5398e2f2619ed4897b7294cab90e9a", 165462184L,
                    mirrors = listOf(RELEASE + "paraformer-zh-en-int8-8e40c43232a1-encoder.int8.onnx", DownloadMirrors.CYIME_MODELSCOPE + "models/speech/paraformer-zh-en-int8-8e40c43232a1-encoder.int8.onnx")),
                ModelFile("tokens.txt", "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/8e40c43232a1c5c66c82111efc5820d3accca11b/tokens.txt", "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6", 75756L,
                    mirrors = listOf(RELEASE + "paraformer-zh-en-int8-8e40c43232a1-tokens.txt", DownloadMirrors.CYIME_MODELSCOPE + "models/speech/paraformer-zh-en-int8-8e40c43232a1-tokens.txt"))
            )))),
        // 2026-10-30 回放：公开口语 CER 6.1 %（SenseVoice 整句 7.2 %），平板外放实测与豆包同为 5.6 %；只用于中文整句定稿。
        ModelInfo(XASR, "X-ASR · 中英整句定稿", "可选。中文整句定稿可以改用它，在语音页「说完后」里选。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "2026-06-03", size = "136.4MB",
                archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2", sha256 = "5d02c36d7b44e886b7c8f0d8e051f8713acab96c264bb6ef9e718be39a6a2224",
                archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03.tar.bz2"),
                files = listOf(
                    ModelFile("encoder-epoch-99-avg-1.int8.onnx", "", "", 0L),
                    ModelFile("decoder-epoch-99-avg-1.onnx", "", "", 0L),
                    ModelFile("joiner-epoch-99-avg-1.int8.onnx", "", "", 0L),
                    ModelFile("tokens.txt", "", "", 0L),
                )))),
        // 上游官方归档原样；魔搭上放逐字节副本作国内线路（还没传上去时 404，自动换下一条）。
        ModelInfo(XSTREAM, "X-ASR 流式 · 中英边说边出字", "边说边出字，比 Paraformer 准；下载后中文语音自动改用它。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "2026-06-05", size = "133.9MB",
                archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2",
                sha256 = "fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74",
                archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2"),
                files = listOf(
                    ModelFile("encoder.int8.onnx", "", "908596dcc137a73b95be908ca55e88caa1b3dbbe8027c171615f4b0609c5eb1e", 155278641L),
                    ModelFile("decoder.onnx", "", "a1cbc9eac2d5e3fb6617a218c67ad6daaa7f4e0fd225f08b2c22ab0413c8c257", 11309084L),
                    ModelFile("joiner.int8.onnx", "", "aedb7fa697b2ab43f20499826fff7c997eea7d67db77be97769aeeeb726e63b3", 2581422L),
                    ModelFile("tokens.txt", "", "b818a60878b9aae978cbb8ad594acbd403d76d1af2e31ef4197c84e2dbdba27c", 58806L),
                )))),
        ModelInfo("sensevoice-multilingual-int8", "SenseVoice · 多语言", "支持中英日粤韩，停顿后出字；可独立识别，也可为流式模型二次校正。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "2365baeacb50", size = "228.5 MB", files = listOf(
                ModelFile("model.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx", "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", 239233841L,
                    mirrors = listOf(RELEASE + "sensevoice-multilingual-int8-2365baeacb50-model.int8.onnx", DownloadMirrors.CYIME_MODELSCOPE + "models/speech/sensevoice-multilingual-int8-2365baeacb50-model.int8.onnx")),
                ModelFile("tokens.txt", "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt", "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc", 315894L,
                    mirrors = listOf(RELEASE + "sensevoice-multilingual-int8-2365baeacb50-tokens.txt", DownloadMirrors.CYIME_MODELSCOPE + "models/speech/sensevoice-multilingual-int8-2365baeacb50-tokens.txt"))
            )))),
        // 长录音与音视频导入第三阶段深度精修：原地址是上游 k2-fsa/sherpa-onnx 官方归档，魔搭放逐字节副本作国内线路。
        ModelInfo(QWEN3_ASR_06B, "Qwen3-ASR 0.6B · 录音和字幕精修", "把录音转文字和字幕再听一遍、改掉错字，中英文和专有名词更准。比较慢，平时语音输入不用它。", ModelCategory.ASR,
            versions = listOf(ModelVersion(version = "2026-03-25", size = "838.0 MB",
                archiveUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2",
                sha256 = "393f8a14e2f5fb96746aaab342997a40641001fbd5bf9592a080a8329178ee96",
                // 魔搭上是上游归档的逐字节副本（12-13 上传，sha256 同上）：国内 GitHub 常下不动。
                archiveMirrors = listOf(DownloadMirrors.CYIME_MODELSCOPE + "models/speech/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2"),
                files = listOf(
                    ModelFile("conv_frontend.onnx", "", "d22dc4423e0940e49884e903d2ea2f7e5567c14fc1aed97e4e26d6b8f208ef9e", 44148281L),
                    ModelFile("encoder.int8.onnx", "", "60748d3e6744a57c9c91e1b17424a6c2990567e8adceb0783940c03ed98fa9d9", 182491662L),
                    ModelFile("decoder.int8.onnx", "", "4f6885be5959ae26af3089d38ee7972c5fafbeeb1cf8d5e76eab6d8b61ca5771", 755914231L),
                    ModelFile("tokenizer/vocab.json", "", "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910", 2776833L),
                    ModelFile("tokenizer/merges.txt", "", "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5", 1671853L),
                    ModelFile("tokenizer/tokenizer_config.json", "", "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c", 12487L),
                )))),
    )
}
