# 显式状态机模型定义

本文档记录 CyIME 自动化验证体系中两个核心状态机的显式抽象模型、状态不变量与验证层级。

> **证据级别边界**：
> - 模型 1（键上手势互斥状态机）的有限子空间（四类键盘 × 全部合法 `SlideSet` × 全部 `CornerMode`）在 `GestureMutualExclusionStatefulTest` 中通过 **穷尽 BFS 有界模型检验（`bounded_model_verified`）**，并叠加随机持久化重启序列测试；仍需通过代码级单测确认 UI 消费端忠实遵循模型（见 `KeyGesturePlanGateTest`）。
> - 模型 2（第三方方案包生命周期状态机）的状态空间因文件内容/包名组合无限，在 `RimePackageLifecycleStatefulTest` 中通过 **随机状态机测试 + Delta-Debugging 反例收缩（`test_verified`）** 检验，而非数学证明。

## 模型 1：键上手势与角标模式状态机（`GESTURE-001`..`GESTURE-004`）

### 状态定义
对每个键盘类 $k \in \{\text{CHINESE\_LETTERS}, \text{MERGED}, \text{T9}, \text{OTHER\_LETTERS}\}$：
- `slides[k]`: `Set<KeySlide>`（当前启用的键上手势集合）
- `storedCornerMode[k]`: `CornerMode` $\in \{\text{SWIPE}, \text{SWIPE\_BUBBLE}, \text{SWIPE\_LONG}, \text{LONG\_ONLY}\}$（持久化角标输入方式）
- `ownLayouts`: `Map<LayoutKey, LayoutGestures>`（按单布局独立覆盖的副本）

派生（非持久化）观测值：
- `occupied(k)`: `GLIDE in slides[k] || HANDWRITING in slides[k] || (k == T9 && KEY_LETTERS in slides[k])`
- `effectiveCornerMode(k)`: `if (occupied(k)) CornerMode.LONG_ONLY else storedCornerMode[k]`

### 抽象转移图（以中文 26 键为例）

```mermaid
stateDiagram-v2
    [*] --> Normal_Corner: 默认 {CORNER}
    Normal_Corner --> Handwriting: 开启键上手写（角标临时仅长按）
    Normal_Corner --> Glide: 开启滑行（角标临时仅长按）
    Normal_Corner --> CursorOrStroke: 开启光标/笔画（不占上下滑）
    Handwriting --> Normal_Corner: 关闭手写（恢复原 CornerMode）
    Glide --> Normal_Corner: 关闭滑行（恢复原 CornerMode）
    Handwriting --> Glide: 切换滑行（自动关闭手写）
    Glide --> Handwriting: 切换手写（自动关闭滑行）
    Handwriting --> Handwriting_Stroke: 开启笔画（允许并存）
    Handwriting_Stroke --> Handwriting: 关闭笔画
```

### 每步必检不变量
1. **互斥合法性**：$\forall k,\, k.\text{legal}(\text{slides}[k])$；$\forall (\ell, g) \in \text{ownLayouts},\, g.\text{keyboard}.\text{legal}(g.\text{slides})$。
2. **临时降级不改写持久化**：任意仅修改 `KeySlide` 的操作，均保持 `storedCornerMode[k]` 不变；当 `occupied(k)` 为真时 `effectiveCornerMode(k) == LONG_ONLY`，为假时 `effectiveCornerMode(k) == storedCornerMode[k]`。
3. **跨键盘/单布局隔离**：针对 $k_1$ 的操作不改动 $k_2 \neq k_1$；单布局操作与所属大类相互隔离。
4. **重启持久化无损**：对任意派生运行副本 `prefs.forSlideKeyboard(k, profile)` 执行 `save()` 再 `read()`，原两层配置完整还原。

---

## 模型 2：第三方 Rime 方案包安装/升级/冲突/卸载状态机（`RIME-001`, `RIME-002`, `RIME-005`, `RIME-006`, `RIME-007`）

### 状态定义
- `protectedFiles`: `{default.yaml, default.custom.yaml, xime.yaml, custom_phrase.txt, *.userdb/*}` 的基线字节快照
- `builtinSchemas`: `builtin.json` 声明拥有的内置方案集合
- `installedPackages`: 有序已安装第三方包集合 `[(pkgId, installedOrder, schemas, hasValidPunctTable, punctContent)]`
- `userCustomPatches`: 用户在 `<schema>.custom.yaml` 块外手写的补丁内容及是否语法损坏
- `spellingBlocks`: `SpellingPatches` 独立块内容

### 转移操作集合
- `InstallNewOrConflict(pkg, replaceConflicts, overwriteUserConfig, punctVariant)`
- `ReinstallSame(pkg, newPunctVariant)`
- `Uninstall(pkg)`（含正常卸载与备份缺失故障注入）
- `UserEditInstalledFile(file)`
- `UserEditCustomYaml(schema, userPatchOrCorrupt)`
- `ToggleSpellingBlock(schema, enabled)`
- `InjectBadArchive(pkg, faultKind)`
- `SyncPackageDefaults()`

### 每步必检不变量
1. `protectedFiles` 字节级快照与初始基线 100% 相等。
2. 所有 `builtinSchemas` 对应的 `<id>.custom.yaml` 不含任何第三方 `cyime_pkgdefault_*` 引用。
3. 若某非内置方案 `<id>.custom.yaml` 包含 `BEGIN CYIME PACKAGE PUNCTUATION`，其引用的 `cyime_pkgdefault_*.yaml` 必真实存在于 `rime/` 且属于当前最新仍已安装的提供包；若无提供包则该块不存在。
4. 若用户对 `<id>.custom.yaml` 块外写入合法 `punctuator` 或 `punctuator/half_shape`，自动补丁不得覆盖用户键；若用户 YAML 损坏，文件内容原样保留。
5. `SpellingPatches` 块与包标点块彼此正交，删改其一不影响另一块。
6. 任何坏包导入或卸载故障后，磁盘文件、`.registry.json` 与 `.manifests/*.json` 均与失败前一致。
