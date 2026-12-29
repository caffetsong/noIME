"""latency_gate.py 的判定：用平板 1.16.12 出过的真实情况造日志（先算全没命中、首字母整张键盘重组）。"""
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import latency_gate  # noqa: E402

BUDGET = {"_说明": "注释键不算方案", "26键": {"min_keys": 20, "min_hit": 0.95, "min_first_keys": 3,
                   "all": {"median_ms": 30, "p90_ms": 40}, "first": {"median_ms": 40, "p90_ms": 60}}}


def line(total_ms, spec="hit", length=3):
    return (f"D/CyIMELatency( 123): layout=qwerty len={length} inflight=0 trigger=up at=1 hold=30000 "
            f"dispatch=2000 main=800 queue=600 bg=1500 engine=400 bgcpu=900 minflt=0 majflt=0 handoff=700 "
            f"apply=700 vsyncwait=2600 recompose=6000 layoutdraw=1200 render=9000 gpu=2800 "
            f"total={int(total_ms * 1000)} spec={spec} dropped=0 downAt=1 downTotal=60000 submitTotal=20000")


class LatencyGateTest(unittest.TestCase):
    def run_gate(self, lines, baseline=None, meta=None):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            (tmp / "b.json").write_text(json.dumps(BUDGET), encoding="utf-8")
            (tmp / "26.txt").write_text("\n".join(lines), encoding="utf-8")
            argv = ["--budget", str(tmp / "b.json"), "--run", f"26键={tmp / '26.txt'}", "--out", str(tmp / "r.json")]
            if meta:
                (tmp / "meta.json").write_text(json.dumps(meta), encoding="utf-8")
                argv += ["--meta", f"26键={tmp / 'meta.json'}"]
            if baseline:
                (tmp / "base.json").write_text(json.dumps({"runs": baseline}), encoding="utf-8")
                argv += ["--baseline", str(tmp / "base.json")]
            code = latency_gate.main(argv)
            return code, json.loads((tmp / "r.json").read_text(encoding="utf-8"))

    def test_fast_hitting_run_passes(self):
        code, receipt = self.run_gate([line(25)] * 30 + [line(35, length=1)] * 5)
        self.assertEqual(0, code, receipt["failures"])

    def test_speculation_never_taken_blocks(self):
        # 1.16.12 原样：四种布局 spec 全是 none。
        code, receipt = self.run_gate([line(25, spec="none")] * 30)
        self.assertEqual(1, code)
        self.assertTrue(any("先算命中" in f for f in receipt["failures"]))

    def test_reverted_caller_is_reported(self):
        code, receipt = self.run_gate([line(25, spec="reverted:worker@AuxCodeController.handle:321")] * 30)
        self.assertEqual(1, code)
        self.assertIn("AuxCodeController", " ".join(receipt["failures"]))

    def test_slow_first_letters_block(self):
        # 首字母整张键盘重组：55–73 ms。
        code, receipt = self.run_gate([line(25)] * 30 + [line(65, length=1)] * 5)
        self.assertEqual(1, code)
        self.assertTrue(any("首字母" in f for f in receipt["failures"]))

    def test_regression_against_previous_release_blocks(self):
        baseline = {"26键": {"all": {"keys": 30, "median_ms": 22.0, "p90_ms": 26.0}}}
        code, receipt = self.run_gate([line(25)] * 30, baseline=baseline)
        self.assertEqual(1, code)
        self.assertTrue(any("上一版" in f for f in receipt["failures"]))

    def test_too_few_keys_or_missing_layout_blocks(self):
        code, receipt = self.run_gate([line(25)] * 5)
        self.assertEqual(1, code)
        self.assertTrue(any("只录到" in f for f in receipt["failures"]))


    def test_groups_split_by_driver_comments(self):
        code, receipt = self.run_gate(["# group=long"] + [line(25)] * 30 + ["# group=word"] + [line(30, length=1)] * 5)
        self.assertEqual(0, code, receipt["failures"])
        groups = receipt["runs"]["26键"]["groups"]
        self.assertEqual(30, groups["long"]["keys"])
        self.assertEqual(5, groups["word"]["keys"])

    def test_busy_background_makes_the_run_invalid(self):
        # 12-14：录 20 时 CySync 后台每键吃 177–195 ms CPU，小核频率被顶高。
        code, receipt = self.run_gate([line(25)] * 30, meta={"busy": [{"name": "CySync", "cpu_ms_per_key": 180}]})
        self.assertEqual(1, code)
        self.assertTrue(any("重测" in f for f in receipt["failures"]))


if __name__ == "__main__":
    unittest.main()
