#!/usr/bin/env python3
"""CyIME 自动化约束验证统一入口。

模式：
  audit   校验 verification/invariants/*.yaml 字段契约、枚举合法性、编号唯一性，
          并核对全部声明的测试类与方法在源码中真实存在（防止幽灵测试），输出覆盖摘要。
  fast    普通提交/PR 快速门禁：audit + p0_lint + 全部 ci_tier=fast 的契约/属性/状态机测试。
  full    完整验证：audit + p0_lint + 全部 ci_tier in (fast, full) 的测试（默认放大属性测试迭代数）。
  mutate  第五阶段受控变异测试：按 verification/mutations/rime_pilot_mutants.yaml 逐一注入缺陷、
          运行对应验证测试确认检出（KILLED），并在 finally 中按原始字节与 SHA-256 严格还原。

特性：
  - 仅依赖 Python 标准库与 PyYAML（uv run --no-project python ...）。
  - 自动在 Windows 上规避 Gradle UNIX domain socket 路径长度问题（-Djdk.net.unixdomain.tmpdir=...）。
  - 始终严格区分 test_verified / bounded_model_verified / formal_proof / partially_verified / unverified。
  - 输出结构化 JSON 报告到 app/build/reports/verification/summary-<mode>.json。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any

import yaml

ROOT = Path(__file__).resolve().parent.parent
VERIFICATION_DIR = ROOT / "verification"
INVARIANTS_DIR = VERIFICATION_DIR / "invariants"
SCHEMA_FILE = INVARIANTS_DIR / "schema.yaml"
MUTANTS_FILE = VERIFICATION_DIR / "mutations" / "rime_pilot_mutants.yaml"
TEST_SRC_ROOT = ROOT / "app" / "src" / "test" / "java"
REPORT_DIR = ROOT / "app" / "build" / "reports" / "verification"


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def load_yaml(path: Path) -> dict[str, Any]:
    data = yaml.safe_load(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise ValueError(f"{path} 顶层必须是 YAML 映射")
    return data


def index_test_symbols() -> dict[str, set[str]]:
    """扫描 app/src/test/java 建立全类名 -> 测试方法名集合索引。"""
    index: dict[str, set[str]] = {}
    pkg_re = re.compile(r"^\s*package\s+([A-Za-z0-9_.]+)", re.M)
    cls_re = re.compile(r"\bclass\s+([A-Za-z0-9_]+)")
    fun_re = re.compile(r"\bfun\s+(?:`([^`]+)`|([A-Za-z0-9_]+))\s*\(")

    for kt in TEST_SRC_ROOT.rglob("*.kt"):
        text = kt.read_text(encoding="utf-8", errors="replace")
        pkg_m = pkg_re.search(text)
        if not pkg_m:
            continue
        pkg = pkg_m.group(1)
        funs = {m.group(1) or m.group(2) for m in fun_re.finditer(text)}
        for cls_m in cls_re.finditer(text):
            fqcn = f"{pkg}.{cls_m.group(1)}"
            index.setdefault(fqcn, set()).update(funs)
    return index


def audit_registry() -> tuple[list[dict[str, Any]], list[str], dict[str, Any]]:
    """校验所有不变量 YAML 与测试引用的真实性。"""
    schema = load_yaml(SCHEMA_FILE)
    req_top = schema["required_top_level_fields"]
    req_inv = schema["required_invariant_fields"]
    enums = schema["allowed_enums"]

    test_index = index_test_symbols()
    all_invariants: list[dict[str, Any]] = []
    errors: list[str] = []
    seen_ids: set[str] = set()

    yaml_files = sorted(p for p in INVARIANTS_DIR.glob("*.yaml") if p.name != "schema.yaml")
    if not yaml_files:
        errors.append("verification/invariants/ 下未找到任何约束文件")

    for path in yaml_files:
        rel = path.relative_to(ROOT).as_posix()
        doc = load_yaml(path)
        for field in req_top:
            if field not in doc:
                errors.append(f"{rel}: 缺少顶层字段 '{field}'")
        invs = doc.get("invariants")
        if not isinstance(invs, list) or not invs:
            errors.append(f"{rel}: invariants 必须为非空列表")
            continue

        for item in invs:
            if not isinstance(item, dict):
                errors.append(f"{rel}: invariant 条目不是对象")
                continue
            inv_id = str(item.get("id", "<missing>"))
            for field in req_inv:
                if field not in item:
                    errors.append(f"{rel} [{inv_id}]: 缺少字段 '{field}'")
            if inv_id in seen_ids:
                errors.append(f"{rel}: 重复的约束编号 '{inv_id}'")
            seen_ids.add(inv_id)

            # 枚举校验
            for enum_key in ("normative_status", "priority", "verification_level", "status", "ci_tier"):
                val = item.get(enum_key)
                if val not in enums[enum_key]:
                    errors.append(f"{rel} [{inv_id}]: 非法 {enum_key}='{val}'，允许值={enums[enum_key]}")

            methods = item.get("verification_methods")
            if not isinstance(methods, list) or not methods:
                errors.append(f"{rel} [{inv_id}]: verification_methods 必须为非空列表")
            else:
                for m in methods:
                    if m not in enums["verification_methods"]:
                        errors.append(f"{rel} [{inv_id}]: 非法 verification_method='{m}'")

            # 严禁混淆证据等级：没有测试的条目不得宣称 test_verified 或 bounded_model_verified
            tests = item.get("tests", [])
            if not isinstance(tests, list):
                errors.append(f"{rel} [{inv_id}]: tests 必须是列表")
                tests = []
            level = item.get("verification_level")
            if level in ("test_verified", "bounded_model_verified") and not tests:
                errors.append(f"{rel} [{inv_id}]: 宣称 {level} 但 tests 为空")
            if level == "formal_proof":
                errors.append(f"{rel} [{inv_id}]: 当前仓库无形式化证明器，禁止宣称 formal_proof")

            # 校验每个声明的测试类/方法或脚本真实存在
            for ref in tests:
                if ref.startswith("script:"):
                    script_path = ROOT / ref.removeprefix("script:")
                    if not script_path.is_file():
                        errors.append(f"{rel} [{inv_id}]: 脚本不存在 '{ref}'")
                    continue
                if "#" in ref:
                    cls_name, method_name = ref.split("#", 1)
                    if cls_name not in test_index:
                        errors.append(f"{rel} [{inv_id}]: 测试类不存在 '{cls_name}'")
                    elif method_name not in test_index[cls_name]:
                        errors.append(f"{rel} [{inv_id}]: 测试方法不存在 '{ref}'")
                else:
                    if ref not in test_index:
                        errors.append(f"{rel} [{inv_id}]: 测试类不存在 '{ref}'")

            item_copy = dict(item)
            item_copy["_domain"] = doc.get("domain", path.stem)
            item_copy["_file"] = rel
            all_invariants.append(item_copy)

    # 覆盖率汇总
    by_level: dict[str, int] = {}
    by_status: dict[str, int] = {}
    by_normative: dict[str, int] = {}
    by_domain: dict[str, int] = {}
    for inv in all_invariants:
        by_level[inv["verification_level"]] = by_level.get(inv["verification_level"], 0) + 1
        by_status[inv["status"]] = by_status.get(inv["status"], 0) + 1
        by_normative[inv["normative_status"]] = by_normative.get(inv["normative_status"], 0) + 1
        by_domain[inv["_domain"]] = by_domain.get(inv["_domain"], 0) + 1

    summary = {
        "total_invariants": len(all_invariants),
        "by_domain": by_domain,
        "by_normative_status": by_normative,
        "by_verification_level": by_level,
        "by_status": by_status,
        "errors": errors,
    }
    return all_invariants, errors, summary


def gradle_command(
    tests: list[str],
    seed: int | None = None,
    iterations: int | None = None,
    rerun_tasks: bool = False,
) -> list[str]:
    gradlew = str(ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
    cmd = [gradlew, "--no-daemon", "--max-workers=2", "--console=plain"]
    if os.name == "nt":
        uds_dir = Path(os.environ.get("CYIME_UDS_TMPDIR", r"D:\CyIME-Data\tmp\uds"))
        if not uds_dir.parent.exists():
            uds_dir = Path(tempfile.gettempdir()) / "cyime-uds"
        uds_dir.mkdir(parents=True, exist_ok=True)
        cmd.append(f"-Djdk.net.unixdomain.tmpdir={uds_dir}")
    if seed is not None:
        cmd.append(f"-Dcyime.verify.seed={seed}")
    if iterations is not None:
        cmd.append(f"-Dcyime.verify.iterations={iterations}")
    cmd.append(":app:testDebugUnitTest")
    if rerun_tasks:
        cmd.append("--rerun")
    for t in tests:
        # Gradle --tests 使用点号分隔类与方法，如 pkg.Class.method
        gradle_pattern = t.replace("#", ".")
        cmd.extend(["--tests", gradle_pattern])
    return cmd


def run_step(label: str, cmd: list[str], timeout: int = 1800) -> tuple[bool, float, str]:
    started = time.time()
    print(f"[verify] {label} ...")
    proc = subprocess.run(
        cmd,
        cwd=ROOT,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
    )
    elapsed = round(time.time() - started, 2)
    combined = (proc.stdout + "\n" + proc.stderr).strip()
    ok = proc.returncode == 0
    status = "PASSED" if ok else f"FAILED (exit={proc.returncode})"
    print(f"[verify] {label}: {status} ({elapsed}s)")
    if not ok:
        tail = "\n".join(combined.splitlines()[-40:])
        print(tail)
    return ok, elapsed, combined


def collect_tests_for_tiers(invariants: list[dict[str, Any]], tiers: set[str]) -> tuple[list[str], list[str]]:
    scripts: list[str] = []
    junit_tests: list[str] = []
    for inv in invariants:
        if inv["ci_tier"] not in tiers:
            continue
        for ref in inv["tests"]:
            if ref.startswith("script:"):
                s = ref.removeprefix("script:")
                if s not in scripts:
                    scripts.append(s)
            else:
                # 若同测试类已在列表中（整类），避免重复指定单方法；反之亦然
                cls = ref.split("#", 1)[0]
                if cls in junit_tests or ref in junit_tests:
                    continue
                if "#" not in ref:
                    junit_tests = [x for x in junit_tests if not x.startswith(cls + "#")]
                junit_tests.append(ref)
    return scripts, junit_tests


def run_mutations(selected_ids: list[str] | None = None) -> dict[str, Any]:
    doc = load_yaml(MUTANTS_FILE)
    mutants = doc.get("mutants", [])
    if selected_ids:
        wanted = set(selected_ids)
        mutants = [m for m in mutants if m["id"] in wanted]

    results: list[dict[str, Any]] = []
    killed = 0
    survived = 0

    for m in mutants:
        mid = m["id"]
        rel_file = m["file"]
        target = m["target"]
        replacement = m["replacement"]
        tests = m["tests"]
        path = ROOT / rel_file
        original_bytes = path.read_bytes()
        original_hash = sha256_bytes(original_bytes)
        original_text = original_bytes.decode("utf-8")

        occurrences = original_text.count(target)
        if occurrences != 1:
            results.append({
                "id": mid,
                "invariant_id": m["invariant_id"],
                "status": "INVALID_TARGET",
                "detail": f"期望匹配 1 处，实际匹配 {occurrences} 处",
            })
            survived += 1
            continue

        mutated_text = original_text.replace(target, replacement, 1)
        try:
            path.write_bytes(mutated_text.encode("utf-8"))
            cmd = gradle_command(tests, rerun_tasks=True)
            ok, elapsed, output = run_step(f"mutant {mid} ({m['invariant_id']})", cmd)
            if not ok:
                killed += 1
                # 提取关键失败行作为检出证据
                evidence_lines = [
                    line.strip()
                    for line in output.splitlines()
                    if any(k in line for k in ("AssertionError", "FAILED", "约束违反", "错误", "违背", "篡改", "污染", "悬空"))
                ][:6]
                results.append({
                    "id": mid,
                    "invariant_id": m["invariant_id"],
                    "description": m["description"],
                    "file": rel_file,
                    "status": "KILLED",
                    "seconds": elapsed,
                    "evidence": evidence_lines,
                })
                print(f"  -> {mid} KILLED（验证套件成功拦截缺陷）")
            else:
                survived += 1
                results.append({
                    "id": mid,
                    "invariant_id": m["invariant_id"],
                    "description": m["description"],
                    "file": rel_file,
                    "status": "SURVIVED",
                    "seconds": elapsed,
                })
                print(f"  -> {mid} SURVIVED（警告：验证套件未能拦截此缺陷！）")
        finally:
            path.write_bytes(original_bytes)
            restored_hash = sha256_bytes(path.read_bytes())
            if restored_hash != original_hash:
                raise RuntimeError(f"严重错误：文件 {rel_file} 还原后 SHA-256 不一致！")

    return {
        "total": len(mutants),
        "killed": killed,
        "survived": survived,
        "kill_rate": round((killed / len(mutants)) * 100.0, 1) if mutants else 0.0,
        "mutants": results,
    }


def write_report(mode: str, payload: dict[str, Any]) -> Path:
    REPORT_DIR.mkdir(parents=True, exist_ok=True)
    out = REPORT_DIR / f"summary-{mode}.json"
    out.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="CyIME 自动化约束验证统一入口")
    parser.add_argument("--mode", choices=["audit", "fast", "full", "mutate"], default="fast")
    parser.add_argument("--seed", type=int, default=None, help="覆盖属性测试随机种子以复现反例")
    parser.add_argument("--iterations", type=int, default=None, help="覆盖属性/状态机测试迭代次数")
    parser.add_argument("--mutant", action="append", default=None, help="仅在 --mode mutate 下运行指定变异体 ID")
    args = parser.parse_args(argv)

    invariants, errors, audit_summary = audit_registry()
    print(
        f"[audit] 共 {audit_summary['total_invariants']} 条约束 | "
        f"证据级别={audit_summary['by_verification_level']} | "
        f"规范属性={audit_summary['by_normative_status']}"
    )
    if errors:
        print("[audit] 注册表校验失败：", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        write_report(args.mode, {"mode": args.mode, "passed": False, "audit": audit_summary})
        return 1

    if args.mode == "audit":
        out = write_report("audit", {"mode": "audit", "passed": True, "audit": audit_summary})
        print(f"[audit] 全部校验通过，报告已写入 {out.relative_to(ROOT).as_posix()}")
        return 0

    if args.mode == "mutate":
        mut_report = run_mutations(args.mutant)
        passed = mut_report["survived"] == 0 and mut_report["total"] > 0
        out = write_report("mutate", {"mode": "mutate", "passed": passed, "audit": audit_summary, "mutation": mut_report})
        print(
            f"[mutate] 结束：killed={mut_report['killed']}/{mut_report['total']} "
            f"({mut_report['kill_rate']}%)，报告已写入 {out.relative_to(ROOT).as_posix()}"
        )
        return 0 if passed else 1

    tiers = {"fast"} if args.mode == "fast" else {"fast", "full"}
    scripts, junit_tests = collect_tests_for_tiers(invariants, tiers)
    steps_report: list[dict[str, Any]] = []
    all_passed = True

    for script in scripts:
        ok, elapsed, _ = run_step(f"script {script}", [sys.executable, "-I", script])
        steps_report.append({"kind": "script", "target": script, "passed": ok, "seconds": elapsed})
        if not ok:
            all_passed = False

    iterations = args.iterations
    if iterations is None and args.mode == "full":
        iterations = 150

    if junit_tests:
        cmd = gradle_command(junit_tests, seed=args.seed, iterations=iterations)
        ok, elapsed, _ = run_step(f"gradle ({args.mode}, {len(junit_tests)} targets)", cmd)
        steps_report.append({
            "kind": "gradle",
            "targets": junit_tests,
            "seed": args.seed,
            "iterations": iterations,
            "passed": ok,
            "seconds": elapsed,
        })
        if not ok:
            all_passed = False

    out = write_report(
        args.mode,
        {
            "mode": args.mode,
            "passed": all_passed,
            "audit": audit_summary,
            "steps": steps_report,
        },
    )
    print(f"[{args.mode}] {'PASSED' if all_passed else 'FAILED'}，报告已写入 {out.relative_to(ROOT).as_posix()}")
    return 0 if all_passed else 1


if __name__ == "__main__":
    sys.exit(main())
