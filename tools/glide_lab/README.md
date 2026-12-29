# 滑行输入实验

### 2026-12-05 全拼长句实验结论

已实装的是减速、折返复核和滑行备选单击选词。下面三种实验方案均未启用。重试前先检查正确拼音是否进入候选，并同时比较未见日常句的整句首选、误改和抬手耗时。重复难句和内部拼音前五不能替代整句上屏。

本机实验根目录为 `D:/CyIME-Data/eval/`，各目录中的 `README.md` 记录了输入、原型、逐笔表和停止依据。

| 目录 | 实验结果 |
|---|---|
| `glide-rime-rank-1205` | 抬手后预演前三条拼音再重排，独立新句首选 56/67 → 57/67。 |
| `glide-early-1205` | 提前计算词频、邻词与短语，组合方案日常句 76/94 → 75/94。 |
| `glide-history-1205` | 保留不同前文、共用后缀，拼音前五 189/236 → 204/236。加整句重排后首选 163/236 → 172/236，额外调用 Rime 480 次。 |

这些是电脑端模拟轨迹与隔离 Rime 预演结果。若没有新的判断依据或降低预演开销的办法，不再重复调这几组权重。平板同轨迹实测和单击选词另见 `glide-delivery-1205`、`glide-choice-1205`。

### 早期工作

2026-10-30：中文滑行已接入应用。中文词表 `app/src/main/assets/glide_pinyin.txt` 由 `python -B tools/glide_lab/build_pinyin_lexicon.py` 从 `app/data` 的雾凇词频生成（同音合并、取前 30000 个编码并补齐单音节），双拼在应用里按方案逐音节换码；回归见 `app/src/test/.../glide/GlideChineseLexiconTest.kt`。以下为 10-03 原型说明。

2026-11-04：雾凇词频偏低的口语（牛逼 niu bi 在第 68007 名）排不进前 30000，一笔划不出来，双拼划牛逼落到 nabi、nwvi。`glide_pinyin_extra.txt` 列出这类词（网络口语和 B 站评论里常打、原词表缺的词），生成时另外补进词表、排在第 10000 名的位置，原有编码不变。以后发现划不出的常用词，加进这个文件再重新生成。

2026-11-06：英文滑行划不出 fuck（全落到 duck、frederick）。滑行词表原来就是 `english.txt`，那是去掉脏话的网页常用词表，fuck、shit、god、huh、alright、goodbye、kidding 这类聊天常用词都没有，留出对白里 8.1% 的词一笔划不出来。`build_english_bigrams.py` 现在另外生成 `english_glide_words.txt`：对白里出现至少 5 次、网页词频里也有的词（人名、带撇号的写法、goin 这类丢 g 的写法、侮辱性称呼不收），加上 `english_glide_extra.txt` 手写的聊天用词，按词频插进滑行词表（9868 → 16412 个），只给滑行用，英文补全不变；双词表一起重新生成。以后发现划不出的常用英文词，加进 `english_glide_extra.txt` 再重新生成。词表变大后解码器改成先用下界排序、筛掉进不了前几名的词再算 DTW，候选与原来逐条一致，耗时反而更短。

2026-10-31：英文滑行连着划时前后两个词一起选（i 划到 m、n 之间再划 done → I'm done），缩写上屏带撇号。`english_bigrams.txt`、`english_contractions.txt` 当时由 Norvig count_1w/2w 和 Cornell 电影对白生成（2026-12-14 换掉，见下）；加 `--holdout` 留出十分之一对白做回放。留出 1.3 万句、合成轨迹（键位抖动 ±¼/±½/±¾ 键宽）每词首选：各划各的 98.4/94.5/77.6%，按上下文连同前一个词 99.4/98.4/90.8%（SHAPE_SCALE=32）。回归见 `GlidePairCorrectionTest`。

2026-10-03：**仅电脑离线原型，未接入 Android，未验收。** 本目录不在应用 source set 内，不修改键盘、候选、Rime、配置或词库，不运行 Gradle，不打包、不安装、不联系设备，不自动联网或下载依赖。

## 本轮具备什么

- 原创、无 Android 依赖的 Kotlin 轨迹／布局／词表契约，可在以后审查后迁入应用；当前包名 `com.kingzcheung.xime.glidelab` 明确标识实验。
- 按真实传入坐标与键距处理轨迹，弧长重采样、模板预计算、DTW 路径比较、端点代价及有界先验；所有候选返回可解释分项分数，**不是置信度**。
- 拒绝点按、过短轨迹、无效时间／坐标、过量点和明显离开键盘的轨迹；阈值只是未调优的实验参数。
- 英文整词和中文全拼编码两个独立词表／样例；同码不同文字保留为不同条目。
- 固定 Kotlin 检查及 Python 回放，记录目标名次、拒识、误激活、分项分数、电脑耗时和源文件／样例／编译器哈希；可对同样例旧报告做逐条比较。

这不是经过训练的模型，没有上下文语言模型、个性化、真实词频、Rime 汉字解码、输入会话仲裁和生产 UI。逐词全表 DTW 只适合小词表基线，复杂度约为 `词条数 × 重采样点数²`，不能据此承诺大词库实时运行。重复字母折叠后 `of/off`、`to/too` 等轨迹可能一样；拼音 `xian`、同音词也不能靠几何强行区分。

## 运行

需要本地 Python 3.10+、JDK 17+，以及 `gradle/libs.versions.toml` 所列 Kotlin 编译器及其依赖的既有 Gradle 缓存。工具仅读缓存；缺依赖会报未运行，不下载、不调用构建、不改用设备。

在仓库根目录：

```powershell
python -B -m unittest discover -s tools/glide_lab -p test_run.py
python -B tools/glide_lab/run.py --output .codex-artifacts/glide-preparation-20261003
```

每次使用**新目录**，已有目录会拒绝覆盖。产物包括 `compile.log`、`checks.log`、`glide-lab.jar`、中间 TSV 和 `report.json`；均留在指定目录。脚本用独立 Java 进程，不使用 Gradle daemon、应用 build 目录或共享 Kotlin 编译输出。

后续比较（目录名仅示例，应更换为实际新目录）：

```powershell
python -B tools/glide_lab/run.py --output .codex-artifacts/glide-next --baseline .codex-artifacts/glide-preparation-20261003/report.json
```

`--fixture <JSON>` 可重复指定；省略时读取本目录 fixtures 下所有 JSON。`--gradle-cache <目录>` 指向 `caches/modules-2/files-2.1` 层级。返回码：0 为当前固定检查与所有样例断言通过，1 为回放不符合预期，2 为输入／环境／执行失败。Kotlin 检查失败也返回2，具体见 `checks.log`。

## 样例契约 v1

| 字段 | 含义 |
|---|---|
| `schema` / `kind` | `cyime.glide.fixture.v1` / `synthetic`，目前只接收明确标注的合成样例 |
| `id`, `language`, `scheme` | 样例标识及独立语言／编码方案；实验只允许 `en/direct`、`zh/pinyin` |
| `layout.revision` | 该坐标快照的版本；实际接入还需绑定输入会话与配置版本 |
| `layout.key_unit`, `keys` | 正数键距尺度、每个小写拉丁字符的中心坐标；同一坐标系且一字符一个中心 |
| `lexicon` | `id/code/text/prior_cost`；code 为布局支持的字母，prior_cost 在0～1，越小越有利 |
| `cases` | `id/description/expected_ids/points`；点为 `[x,y,单调毫秒]`，空 expected_ids 表示不应产生候选 |

每份文件限4 MiB、1～10,000词条、1～1,000轨迹、每轨迹1～2,048点、编码最长64字符。Python先验证文件边界，Kotlin另验证解码边界；既不信任 TSV 以外的应用输入，也不将样例中的语言字段当成应用能力注册。

`fixtures/english.json`、`fixtures/pinyin.json` 是本轮自写玩具词表与合成路径，包含键中心、轻微偏移、停顿、重复字母、同码歧义、点按、静止、微动和越界。路径按词的键中心生成并做轻微扰动，与模板天然接近，**不是独立测试集**，不可将通过比例称为真实识别率。预期集合允许明确歧义，报告的是集合首个命中排名；这不代表区分了集合内的词。

电脑耗时为3次预热、逐轨迹7次运行的中位数；只含 decode，不含模板加载、触摸、调度、渲染、词库IO或 Rime。小词表和同机复跑的数字只用于诊断，不能换算手机延迟或声称用户体验已达标。基线比较拒绝不同样例字节／报告协议，报告排名和断言变化；旧问题仍然是失败，不因基线相同而算通过。

不采集日常输入、剪贴板或个人词库。将来真实采样应使用单独、明确同意的练习任务，另升级数据协议并区分训练、调参和留出集。

完整调研、生产接入边界和验收矩阵见 [准备报告](../../docs/development/glide-input-preparation.md)。本轮代码与样例为原创，未复制上游源码、外置二进制、训练集或词库；遵循仓库现有许可。

2026-12-14：英文双词表换数据。原来的 Cornell 电影对白没有再分发许可，Norvig count_1w/2w 是 Google Web 1T 的摘录，来源说不清，
改由 Tatoeba 英文例句（CC BY 2.0 FR）加 Taskmaster-1 对话（CC BY 4.0，每句算两次）自己统计：
`python -B tools/glide_lab/build_english_bigrams.py --tatoeba <eng_sentences.tsv> --taskmaster <self-dialogs.json>`（原始语料不进仓库，
只存统计）。评测 `eval_english_next_words.py`，测试句用两套表都没见过的 Taskmaster-2 用户句 82,597 句：下一词前 1/3/5/10 命中
旧表 12.6/23.8/29.6/38.9%，新表 15.1/26.1/32.6/42.7%；滑行连划平均代价 6.16 → 5.71 nat。表 4.3 MB（旧表 4.9 MB）。
