#!/usr/bin/env python3
"""verification/run_verification.py 自检测试（标准库 unittest + PyYAML）。"""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "verification"))

import run_verification as rv  # noqa: E402


class VerificationRunnerSelfTest(unittest.TestCase):
    def test_registry_audit_passes_cleanly(self):
        invariants, errors, summary = rv.audit_registry()
        self.assertEqual([], errors, f"注册表审计存在错误: {errors}")
        self.assertGreaterEqual(summary["total_invariants"], 20)
        self.assertEqual(0, summary["by_verification_level"].get("formal_proof", 0))
        self.assertGreaterEqual(summary["by_verification_level"].get("bounded_model_verified", 0), 1)
        ids = [inv["id"] for inv in invariants]
        self.assertEqual(len(ids), len(set(ids)), "约束 ID 必须全局唯一")
        for required_pilot in ("RIME-001", "RIME-002", "RIME-003", "RIME-004", "RIME-005", "RIME-006", "RIME-007", "RIME-008"):
            self.assertIn(required_pilot, ids)

    def test_fast_and_full_tiers_collect_expected_targets(self):
        invariants, errors, _ = rv.audit_registry()
        self.assertEqual([], errors)
        fast_scripts, fast_tests = rv.collect_tests_for_tiers(invariants, {"fast"})
        full_scripts, full_tests = rv.collect_tests_for_tiers(invariants, {"fast", "full"})
        self.assertIn("scripts/p0_lint.py", fast_scripts)
        self.assertGreaterEqual(len(fast_tests), 10)
        self.assertGreaterEqual(len(full_tests), len(fast_tests))
        self.assertEqual(fast_scripts, full_scripts)

    def test_counterexamples_yaml_references_real_watch_tests(self):
        ce_doc = rv.load_yaml(ROOT / "verification" / "counterexamples.yaml")
        items = ce_doc.get("counterexamples", [])
        self.assertGreaterEqual(len(items), 5)
        index = rv.index_test_symbols()
        for item in items:
            ref = item["watch_test"]
            cls_name, method_name = ref.split("#", 1)
            self.assertIn(cls_name, index, f"{item['id']} 引用的测试类不存在: {cls_name}")
            self.assertIn(method_name, index[cls_name], f"{item['id']} 引用的测试方法不存在: {ref}")

    def test_mutants_manifest_targets_match_uniquely(self):
        doc = rv.load_yaml(rv.MUTANTS_FILE)
        mutants = doc.get("mutants", [])
        self.assertGreaterEqual(len(mutants), 6)
        index = rv.index_test_symbols()
        for m in mutants:
            target_file = ROOT / m["file"]
            self.assertTrue(target_file.is_file(), f"{m['id']} 文件不存在: {m['file']}")
            text = target_file.read_text(encoding="utf-8")
            self.assertEqual(1, text.count(m["target"]), f"{m['id']} 在 {m['file']} 中必须精确匹配 1 处")
            for ref in m["tests"]:
                cls_name, method_name = ref.split("#", 1)
                self.assertIn(method_name, index.get(cls_name, set()), f"{m['id']} 测试不存在: {ref}")


if __name__ == "__main__":
    unittest.main()
