# 第一阶段审计报告：CyIME 现有验证基线与规范边界

审计日期：2026-12-19（JST）
试点仓库：`CyIME`（Android，Kotlin 2.4.20 / AGP 9.1.0 / JUnit 4.13.2 / Robolectric 4.14.1）

## 1. 现有测试、门禁与 CI 盘点

### 1.1 已有资产
- **单元测试规模**：`app/src/test` 共 1,152 个 Kotlin 测试文件（`keyboard` 240、`settings` 195、`render` 182、`service` 164、`rime` 45 等）；`:plugin-core` 具备独立单测。
- **已有局部性质/安全测试**：
  - `KeyboardSizePropertyTest`：对宿主尺寸、密度、动画中间帧与微负回弹做矩阵枚举（已接入 `scripts/p0_tests.txt`）。
  - `PureLogicPropertyTest`：手写固定种子 3,000 次随机测试，覆盖双拼单射/光标吸附/映射、14 键编码条、纠错对齐、短语换行（**未接入** `scripts/p0_tests.txt`，无 delta-debugging 收缩，无反例落盘）。
  - `SchemaPackageSafetyTest`、`PackageDefaultsTest`、`DefaultCustomYamlTest`、`SchemaManagerImportTest`：示例驱动的单元测试，覆盖近期 `#1122`、`#1139`、`#1121`、`#884` 回归点。
  - `KeyGesturePlanGateTest`、`LayoutGesturesTest`：覆盖设置页预测与真键盘手势一致性及单布局设置。
  - `BackupP0SafetyTest`、`StorageStatsTest`：覆盖备份事务回滚、解压上限、存储白名单清理。
- **已有发版门禁**：
  - `scripts/p0_lint.py` + `scripts/p0_lint_baseline.json`：Kotlin/JNI 高危写法棘轮检查（`empty-range`、`var-range`、`not-null`、`throwing`、`remember-cond`、`remember-elvis`、`div-size`、`jni-unready`）。
  - `scripts/p0_gate.py` + `scripts/p0_tests.txt` + `scripts/latency_gate.py` + `scripts/learning_gate.py`：本地发版门禁（含设备冒烟与延迟预算）。
- **现有 CI**：
  - `.github/workflows/build.yml`：`push` (`main`, `dev*`) 与 `pull_request` 运行 `:app:testDebugUnitTest :plugin-core:testDebugUnitTest` + `assembleDebug` + `build-plugins.sh`。
  - `.github/workflows/test.yml`：仅 `workflow_dispatch` 手动触发。

### 1.2 审计识别的关键缺口
1. **缺少机器可读的永久不变量注册表**：历史规则散落在 `AGENTS.md`、测试注释、提交日志与发布说明中，AI 修改时无法被工具统一索引和核对。
2. **第三方 Rime 导入与标点隔离缺少随机属性/状态机/故障注入验证**：
   - `SchemaPackageSafetyTest` 与 `PackageDefaultsTest` 均只测手工构造的少数固定样例；
   - 未对随机多包安装/升级/卸载/用户手改/坏包穿插序列做 Stateful 状态机检验；
   - 未对 YAML 抽出/补丁/冲突检测入口做 Fuzz 变异测试；
   - `scripts/p0_tests.txt` 尚未纳入 `SchemaPackageSafetyTest`、`PackageDefaultsTest`、`DefaultCustomYamlTest`、`PureLogicPropertyTest` 与本次试点契约套件。
3. **CI 缺少快速约束门禁与注册表一致性检查**：`.github/workflows/build.yml` 未运行 `scripts/p0_lint.py` 与约束验证入口，且普通提交与完整深度验证未分层。
4. **未做测试有效性校验（变异测试）**：尚无受控变异测试证明验证套件能真实拦截被破坏的隔离逻辑。

## 2. 规范边界分类（已确认需求 / 现有实现行为 / 待确认假设）

> 原则：严禁直接将现有代码行为等同于正确规范。以下按出处严格区分三类。

### 2.1 已确认需求（`confirmed_requirement`）
| 编号 | 规则摘要 | 规范来源 |
|---|---|---|
| `RIME-001` | 第三方方案导入不得静默覆盖用户已有个人配置（`default.custom.yaml`、`xime.custom.yaml`、`<schema>.custom.yaml`、`themes/`、`custom_phrase.txt`、`.userdb/`），差异必须先列冲突确认，用户手写补丁优先于自动补丁。 | `#1122`, `#1139`, `docs/1.16.13.md`, `SchemaPackageSafetyTest` |
| `RIME-002` | 第三方方案包自带 `default.yaml` 标点表须隔离另存为 `cyime_pkgdefault_<pkg>.yaml`，仅对该包独有方案生效；不得改写共享 `default.yaml` / `default.custom.yaml`，内置方案标点照旧（`/` 仍出 `、`）。 | `#1139`, `docs/1.16.13.md`, `PackageDefaults` |
| `RIME-003` | 切换方案或中英日模式后不得残留上一方案的标点宽度状态（`ascii_punct`、`full_shape`、`cyime_full_shape_ascii`）；中文全半角以用户持久化选择为唯一权威来源，英文固定半角且不污染中文选择，日文全角英数切离即清。 | `#460`, `ImeSessionController.applyPunctuationWidth` |
| `RIME-004` | 中文屏幕键盘角标直接上屏（非外部方案编码键）原样上屏，不经 Rime `punctuator` 转换，也不被宽度策略改写。 | `InputTextPolicy.keyboardLiteralWidth`, `ImeKeyboardCallbacks.onCommitText` |
| `RIME-005` | 导入或卸载失败（损坏归档、schema 校验失败、越界路径、未确认冲突、恢复备份缺失）时必须原子中止或回滚，原有方案、配置、清单与注册表必须保持可用且一致。 | `SchemaManifestManager`, `SchemaPackageSafetyTest` |
| `RIME-006` | 两包对同一第三方方案提供不同标点表时不得静默替换，必须列入冲突确认；卸载新包后自动恢复指向仍在的旧包，全部卸载后清理补丁段不留悬空引用。 | `#1139`, `docs/1.16.13.md` |
| `RIME-007` | 第三方包标点表与模糊音/纠错拼写补丁分块维护，相互切换开关或卸载互不破坏；内容未变不写盘，避免触发无谓重部署。 | `#1139`, `PackageDefaults`, `SpellingPatches` |
| `GESTURE-001..005` | 四类键盘键上手势独立；不冲突可并存（角标与任意项可并存）；上下滑被滑行/键上手写/九键拂动占用时，角标临时按「仅长按」执行但不改持久化 `CornerMode`，解除后自动恢复；重启应用与键盘运行副本存盘不破坏两层设置。 | `docs/1.16.13.md`, `KeySlides.kt`, `LayoutGesturesTest` |

### 2.2 现有实现行为（`observed_implementation`，记录现状以便回归对比，不自动视为不可变更需求）
- **多方案包部分坏文件策略**（`SchemaManager.kt:356`）：若压缩包同时包含有效方案 A 与损坏方案 B，且 `rime/` 下尚未存在 B，当前实现会跳过 B 并继续安装 A（把 B 记入 `parseFailures`）；若 `rime/` 下已存在 B，则整包拒绝。
- **外部方案编码键直通机制**（`ImeKeyRouter.kt:1573`, `#87/#118`）：仅当当前方案为外部方案（`InputScheme.EXTERNAL`）且字符命中其 `speller/alphabet` 或未组词时命中其 `recognizer` 首字符时，屏幕角标/符号才送入 Rime 引擎。
- **非 ASCII/超 256 KB 的包 `default.yaml` 截断上限**（`SchemaManager.kt:448,1735`）：读取包内 `default.yaml` 上限为 256 KiB，抽出 `punctuator` 段上限为 64 KiB。
- **单包多方案标点冲突后装胜出顺序**（`PackageDefaults.kt:85`）：按清单 `installedAt`、清单文件 `lastModified`、清单文件名排序，后装者生效。

### 2.3 审计发现的待确认假设与潜在边界风险（`open_assumption` —— 本次不改产品行为，须显式汇报给用户）
1. **`ASSUMP-RIME-01`（`RIME-004` 与外部方案 `recognizer` 交集）**：
   - 实证位置：`ImeKeyboardCallbacks.kt:209` → `ImeKeyRouter.kt:1573-1584` → `SchemaManager.kt:903-932`。
   - 现象：若第三方完整方案在 `recognizer/patterns` 中声明了以 `/` 开头的规则（如 `punct: "^/([0-9]+|[a-zA-Z]+)$"`，雾凇/猞猁常见写法），且该规则与 `default.yaml` 不完全同键同值，则空闲状态下长按/滑动角标 `/` 会命中 `schemeLeadKey('/')` 并送进 Rime，从而经过 Rime 处理器（而非绕过 Rime 直接上屏）。
   - 待确认：这是按 `#87/#118` 有意允许（方便在手机上触发 `/rq`、`/sj` 等快捷符号码），还是长按角标 `/` 应当无条件绕过 `schemeLeadKey` 直接上屏？
2. **`ASSUMP-RIME-02`（`PackageDefaults.fileName` 包 ID 归一化碰撞）**：
   - 实证位置：`PackageDefaults.kt:42`（`PREFIX + packageId.replace(Regex("[^A-Za-z0-9_]"), "_") + ".yaml"`）。
   - 现象：不同 `packageId` 若仅差在连字符/点号等非单词字符（如 `rime-ice` 与 `rime_ice`），会映射到完全相同的 `cyime_pkgdefault_rime_ice.yaml` 文件名，造成两包标点文件共享/覆写冲突。
   - 待确认：是否需要给 `fileName(packageId)` 附加原始 `packageId` 的短哈希后缀消除碰撞（改动涉及旧已装包的迁移兼容性，本次试点不改产品代码，先登记为已知边界）。
3. **`ASSUMP-RIME-03`（`PackageDefaults.inspect` 正则扫描未剥离 YAML 注释）**：
   - 实证位置：`PackageDefaults.kt:59`（`REFERENCE.containsMatchIn(section)`）。
   - 现象：若第三方 `default.yaml` 的 `punctuator` 段内**注释行**出现 `__include` 或 `import_preset`（例如 `# 不再使用 __include`），正则会命中并拒绝该标点表。
   - 待确认：保持保守拒绝策略，还是仅检查解析后的 YAML 键/值节点？
4. **`ASSUMP-RIME-04`（冷启动 `default.custom.yaml` 尚未创建时的导入窗口）**：
   - 实证位置：`SchemaManifestManager.kt:223`（`isUserDataFile(name) && dest.exists() && ...`）。
   - 现象：当 `rime/default.custom.yaml` 已存在时，第三方包携带的 `default.custom.yaml` 绝不会覆盖它；但如果在一个尚未生成 `default.custom.yaml` 的空目录直接调用 `installPackageFromMarketDir`，`dest.exists()` 为 `false` 会允许写入包内的 `default.custom.yaml`（虽然正常应用启动时 `RimeConfigHelper` 已预先创建）。
   - 待确认：`default.custom.yaml` 是否应直接加入 `isProtectedSystemFile` / `isProtectedImportName` 无条件屏蔽？

## 3. 试点自动化验证实际发现的反例（见 `verification/counterexamples.yaml`）

本次试点严格遵守「不改变现有产品行为」，属性测试、状态机测试与 Fuzz 测试在真实源码上共发现 **5 条可稳定复现的反例**（均已锁定最小反例与复现种子，并由 `KnownCounterexamplesWatchTest` 持续监测）：

| 编号 | 对应约束 | 发现手段 | 源码位置 | 核心现象 |
|---|---|---|---|---|
| `CE-001` | `GESTURE-004` | Stateful + Delta-Debugging（20 步缩至 1 步） | `KeySlides.kt:675-709` | `forSlideKeyboard()` 未置 `slideView=true`，直接对其结果调用 `save()` 会把 `keySlides.merged` 中的 `KEY_LETTERS` 静默抹除（**2026-12-26 已修**） |
| `CE-002` | `RIME-008` | Fuzz 测试（第 0 次迭代） | `RimeYamlCheck.kt:17-27` | 含 `\u0000` 非法控制字符的 YAML 触发底层 `ReaderException` 未捕获崩溃（漏 catch `snakeyaml-engine-kmp` 异常；**2026-12-25 已修**） |
| `CE-003` | `RIME-004` | Property-based Testing（第 4 次迭代） | `ImeTextCommit.kt:196-205` | 未绑定语言的第三方方案（`language=UNSPECIFIED`）在半角模式下，屏幕角标全角符号（如 `』`）被改写为半角 `"`（**2026-12-26 已修**） |
| `CE-004` | `RIME-007` | Property-based Testing（第 1 次迭代） | `SpellingPatches.kt:618-639` | `SpellingPatches.patch` 与 `PackageDefaults.sync` 互相将补丁块插回 `patch:` 顶部，交替调用导致无内容变化时反复重写文件（**2026-12-25 已修**） |
| `CE-005` | `RIME-005` | Stateful + Delta-Debugging（15 步缩至 2 步） | `SchemaManager.kt:364-428` | `installStagedFiles` 提交后若后置步骤抛异常，`installPackageFromMarketDir` 返回 `success=false` 但不回滚已落盘文件与清单（**2026-12-26 已修**） |

## 4. 第五阶段受控变异测试结果（验证测试有效性）

在真实源码上逐一注入 8 个受控变异体（`verification/mutations/rime_pilot_mutants.yaml`），全部自动按原始字节与 SHA-256 还原：
- **首轮发现并修复测试盲区**：`MUT-RIME-001`（解除第一道防线 `SchemaManager.isProtectedImportName` 对 `default.yaml` 保护）首轮 `SURVIVED`，因第二道防线 `SchemaManifestManager.isProtectedSystemFile` 兜底掩盖了第一道防线失效；补充第一道防线独立断言后成功 `KILLED`。
- **最终检出率**：**8/8 KILLED（100%）**，覆盖 `RIME-001`、`RIME-002`、`RIME-004`、`RIME-005`、`RIME-006`、`GESTURE-002`。

