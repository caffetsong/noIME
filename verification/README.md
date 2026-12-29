# CyIME 自动化约束验证体系（Contract-based Verification）

本目录将 CyIME 已确认的业务规则沉淀为**机器可检查、独立于具体 AI 模型的永久约束**，降低持续迭代引入回归的风险。

## 目录结构

```
verification/
├── README.md                          # 体系说明、证据分级与日常工作流
├── audit.md                           # 现状审计：现有测试/CI 盘点与需求/实现/假设边界
├── invariants/
│   ├── schema.yaml                    # 约束条目字段契约
│   ├── rime.yaml                      # P0 试点：第三方 Rime 方案导入、配置隔离、标点、方案切换、角标上屏
│   ├── gesture.yaml                   # P1：手写/滑行/角标/长按互斥状态机与持久化恢复
│   ├── input.yaml                     # P0：双拼光标、14 键编码条、纠错对齐、短语换行、编码位置
│   ├── storage.yaml                   # P0：备份事务回滚、解压上限、个人数据与学习记录保护
│   └── performance.yaml               # P1：延迟预算、先算门禁、首帧零尺寸与防整键重组
├── models/
│   └── gesture_and_package_fsm.md     # 方案包生命周期与手势互斥的有限状态机模型定义
├── mutations/
│   └── rime_pilot_mutants.yaml        # 受控代码变异体清单（验证测试套件本身具备检错能力）
└── run_verification.py                # 统一验证入口（fast / full / audit / mutate / ci）
```

## 证据分级（严禁混淆）

每条约束的 `verification_level` 必须如实标注，禁止用弱证据冒充强证明：

1. `test_verified`（测试通过）：经由单元测试、随机属性测试（PBT）、随机状态机测试（Stateful）、故障注入或 Fuzz 测试验证。可发现反例并防止已知回归，但对无限输入空间不构成穷尽证明。
2. `bounded_model_verified`（有限状态模型验证通过）：在显式声明的有限状态空间内（例如四类键盘 × 合法手势组合 × 角标模式）对全部可达状态与转移执行穷尽 BFS 检验。仍需结合代码级测试确认真实实现忠实于模型。
3. `formal_proof`（数学证明完成）：通过形式化定理证明器（如 Lean / Verus）在公理与语义模型下完成机器可核查证明。当前 CyIME 尚未引入此级别，注册表中不得宣称任何约束达到此级别。
4. `partially_verified` / `unverified`：仅覆盖部分场景、依赖真机回放或尚未落地可执行检查。

## 常用命令

```powershell
# 仅审计注册表格式、字段完整性，并核对全部声明的测试类/方法真实存在
uv run --no-project python verification/run_verification.py --mode audit

# 快速验证（普通提交/PR：注册表审计 + P0 静态检查 + 试点属性/状态机/回归测试）
uv run --no-project python verification/run_verification.py --mode fast

# 完整验证（更多 PBT 迭代次数 + 状态机探索 + 全部已登记约束对应的 JVM 套件）
uv run --no-project python verification/run_verification.py --mode full

# 复现某次属性测试失败（指定随机种子与迭代次数）
uv run --no-project python verification/run_verification.py --mode fast --seed 20261219 --iterations 300

# 受控变异测试（逐一注入真实代码缺陷，确认试点套件全部检出并自动还原源码）
uv run --no-project python verification/run_verification.py --mode mutate
```

## AI 协作门禁规则

1. 发现新 Bug 或新增明确业务规则时，先在 `verification/invariants/*.yaml` 登记不变量与对应可执行验证，确认验证能抓到问题，再改业务代码。
2. 禁止为通过测试而弱化或删除既有不变量；若业务规则确需变更，必须经人工确认后再同步更新规范与 `normative_status`。
3. 禁止使用全套 Mock 替代核心实现来伪造通过；属性测试失败时必须保留种子与最小反例输出（默认落盘在 `app/build/reports/verification/counterexamples/`）。
4. 本体系所有代码位于 `verification/` 与 `app/src/test/`，不增加正式版 APK 的任何运行时开销或包体积。
