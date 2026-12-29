#!/usr/bin/env python3
"""按键延迟门禁的判定部分（12-14）：读平板上录的 CyIMELatency 日志，按预算和上一版基线判过不过。

为什么要有它：按下先算 12-02 做好、12-11 被一处辅助码改动每键撤掉；九键先算 12-08 起一次没算过；
拼音气泡每帧叫醒主线程从没人量过。单元测试全过，平板上没人核对，坏了也不知道。这里把「平板上真的生效」变成发版的硬条件。

用法（PC，录制由 p0_gate 的 latency 步骤驱动平板完成，每种方案一份日志）：
  python -I scripts/latency_gate.py --budget scripts/latency_budget.json \
      --run 26键=logs/26.txt --run 14键=logs/14.txt --run 小鹤=logs/flypy.txt --run 九键=logs/t9.txt \
      [--baseline app/build/reports/latency-gate/<上一个发布提交>.json] --out app/build/reports/latency-gate/<提交>.json

日志就是 `adb logcat -v brief -s CyIMELatency` 的输出，一行一键（KeyLatencyProbe）。驱动可以用注释行
`# group=long` / `# group=word` 分开长句和「打词、上屏、接着打」两组（回执里各列一份）；首字母 = len=1 的键，两组合起来算。
--meta 方案名=meta.json（驱动写的，{"busy": [{"name": 进程, "cpu_ms_per_key": 数}]}）：录制时别的进程每键吃 CPU 超过
BUSY_LIMIT_MS（如 CySync 在后台同步，会把小核频率顶高、延迟数偏好看），这一份不作数，要重测。
判定（任何一条不过，退出码 1）：
  - 每种方案键数 >= min_keys（录少了不算数）；
  - 先算命中率 spec=hit 占比 >= min_hit（先算没生效、被撤掉都会掉下来）；
  - 合计中位 / p90 <= 预算上限；每个词第一个字母（len=1）单独一组，有自己的上限；
  - 给了 --baseline 时：中位比上一版慢 > 2 ms、p90 慢 > 5 ms 就挡（项目延迟规则）。
合计 = KeyLatencyProbe 的 total：松手到候选那一帧画好交给系统（不含系统合成上屏）。
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

FIELD = re.compile(r"(\w+)=(\S+)")
MEDIAN_SLACK_MS = 2.0
BUSY_LIMIT_MS = 50.0
P90_SLACK_MS = 5.0


def parse(lines):
    """每行一键：返回 [{total_ms, len, spec, engine_ms, recompose_ms, render_ms}]，没有触摸归因（total=-1）的行跳过。"""
    keys = []
    group = "long"
    for line in lines:
        marker = re.match(r"\s*#\s*group=(\w+)", line)
        if marker:
            group = marker.group(1)
            continue
        if "CyIMELatency" not in line or "total=" not in line:
            continue
        fields = dict(FIELD.findall(line))
        try:
            total = int(fields["total"])
        except (KeyError, ValueError):
            continue
        if total < 0:
            continue
        def ms(name):
            try:
                return int(fields[name]) / 1000.0
            except (KeyError, ValueError):
                return None
        keys.append({
            "group": group,
            "total_ms": total / 1000.0,
            "len": int(fields.get("len", "0") or 0),
            "spec": fields.get("spec", "none"),
            "engine_ms": ms("engine"),
            "recompose_ms": ms("recompose"),
            "render_ms": ms("render"),
        })
    return keys


def percentile(values, q):
    if not values:
        return None
    ordered = sorted(values)
    # 最近秩：p90 取第 ceil(0.9 n) 个，和录制汇总表一致。
    rank = max(1, -(-len(ordered) * q // 100))
    return ordered[int(rank) - 1]


def summarize(keys):
    def group(items):
        totals = [k["total_ms"] for k in items]
        specs = [k["spec"] for k in items]
        hit = sum(1 for s in specs if s == "hit")
        reverted = {}
        for s in specs:
            if s.startswith("reverted"):
                reverted[s] = reverted.get(s, 0) + 1
        return {
            "keys": len(items),
            "median_ms": percentile(totals, 50),
            "p90_ms": percentile(totals, 90),
            "hit_ratio": hit / len(items) if items else 0.0,
            "spec": {s: specs.count(s) for s in sorted(set(specs))},
            "reverted_by": reverted,
            "engine_median_ms": percentile([k["engine_ms"] for k in items if k["engine_ms"] is not None], 50),
            "recompose_median_ms": percentile([k["recompose_ms"] for k in items if k["recompose_ms"] is not None], 50),
            "render_median_ms": percentile([k["render_ms"] for k in items if k["render_ms"] is not None], 50),
        }
    return {"all": group(keys), "first": group([k for k in keys if k["len"] == 1]),
            "groups": {name: group([k for k in keys if k["group"] == name]) for name in sorted({k["group"] for k in keys})}}


def judge(name, summary, budget, baseline):
    """返回不过的原因列表（空 = 过）。"""
    failures = []
    rule = budget.get(name)
    if rule is None:
        return [f"{name}: latency_budget.json 里没有这种方案的预算"]
    whole, first = summary["all"], summary["first"]
    if whole["keys"] < rule["min_keys"]:
        failures.append(f"{name}: 只录到 {whole['keys']} 键，少于 {rule['min_keys']}")
        return failures
    if whole["hit_ratio"] < rule["min_hit"]:
        failures.append(f"{name}: 先算命中 {whole['hit_ratio']:.0%} < {rule['min_hit']:.0%}，"
                        f"spec={whole['spec']} 撤回={whole['reverted_by']}")
    for group, label, keys in (("all", "全部键", whole), ("first", "首字母", first)):
        limits = rule.get(group)
        # 首字母在长句里很少（约 2%）：不到 min_first_keys 个不判，靠「打词、上屏、接着打」那份录制。
        if not limits or keys["keys"] < (rule.get("min_first_keys", 10) if group == "first" else 1):
            continue
        if keys["median_ms"] > limits["median_ms"]:
            failures.append(f"{name} {label}: 中位 {keys['median_ms']:.1f} ms > 上限 {limits['median_ms']}")
        if keys["p90_ms"] > limits["p90_ms"]:
            failures.append(f"{name} {label}: p90 {keys['p90_ms']:.1f} ms > 上限 {limits['p90_ms']}")
        before = (baseline or {}).get(name, {}).get(group)
        if before and before.get("keys"):
            if keys["median_ms"] > before["median_ms"] + MEDIAN_SLACK_MS:
                failures.append(f"{name} {label}: 中位 {keys['median_ms']:.1f} 比上一版 {before['median_ms']:.1f} 慢超过 {MEDIAN_SLACK_MS} ms")
            if keys["p90_ms"] > before["p90_ms"] + P90_SLACK_MS:
                failures.append(f"{name} {label}: p90 {keys['p90_ms']:.1f} 比上一版 {before['p90_ms']:.1f} 慢超过 {P90_SLACK_MS} ms")
    return failures


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--budget", required=True, type=Path)
    parser.add_argument("--run", action="append", required=True, help="方案名=日志文件")
    parser.add_argument("--meta", action="append", default=[], help="方案名=驱动写的 meta.json（后台占用）")
    parser.add_argument("--baseline", type=Path, help="上一个发布版的回执（同一台平板、同一套句子）")
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args(argv)

    budget = json.loads(args.budget.read_text(encoding="utf-8"))
    baseline = None
    if args.baseline:
        baseline = json.loads(args.baseline.read_text(encoding="utf-8")).get("runs")
    metas = {}
    for item in args.meta:
        name, _, path = item.partition("=")
        metas[name] = json.loads(Path(path).read_text(encoding="utf-8"))
    runs, failures = {}, []
    for name, meta in metas.items():
        busy = [b for b in meta.get("busy", []) if b.get("cpu_ms_per_key", 0) > BUSY_LIMIT_MS]
        if busy:
            names = ", ".join("%s %.0f ms/键" % (b["name"], b["cpu_ms_per_key"]) for b in busy)
            failures.append(f"{name}: 录制时后台忙（{names}），这份不作数，等它停了重测")
    for item in args.run:
        name, _, path = item.partition("=")
        if not path:
            parser.error(f"--run 要写成 方案名=日志文件：{item}")
        summary = summarize(parse(Path(path).read_text(encoding="utf-8", errors="replace").splitlines()))
        runs[name] = summary
        failures += judge(name, summary, budget, baseline)
    missing = sorted(n for n in set(budget) - set(runs) if not n.startswith("_"))
    failures += [f"{name}: 没录（预算里要求的方案都要录）" for name in missing]
    receipt = {"passed": not failures, "failures": failures, "runs": runs}
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(receipt, ensure_ascii=False, indent=2), encoding="utf-8")
    for name, summary in runs.items():
        whole, first = summary["all"], summary["first"]
        print(f"{name}: {whole['keys']} 键 命中 {whole['hit_ratio']:.0%} 中位 {whole['median_ms']} p90 {whole['p90_ms']}"
              f" | 首字母 {first['keys']} 键 中位 {first['median_ms']} p90 {first['p90_ms']}")
    for failure in failures:
        print("不过：" + failure)
    return 0 if not failures else 1


if __name__ == "__main__":
    sys.exit(main())
