"""python -m unittest tools/feedback/test_unpack_feedback.py（假数据，不联网）"""
import gzip
import json
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import unpack_feedback  # noqa: E402


def report(code, sent, writer="0123456789abcdef", **kw):
    o = {"format": "cyime-feedback", "v": 1, "writer": writer, "app": "1.16.0", "id": code, "sent": sent,
         "problem": "微信里九键打着打着候选栏不见了", "steps": "打了三四句以后",
         "device": {"机型": "samsung SM-S9180（dm3q / dm3qzcx）", "系统": "Android 15 (API 35)"},
         "settings": {"keyboard_theme": "auto"},
         "logs": [{"id": "abcdef123456", "mode": "manual", "start": "2026-11-26T09:00:00Z", "end": "2026-11-26T09:02:00Z",
                   "crash": "", "text": "2026-11-26 17:00:01.100 I/InputLifecycle: start app=com.tencent.mm\n"}]}
    o.update(kw)
    return o


class UnpackTest(unittest.TestCase):
    def test_unpacks_once_and_indexes_newest_first(self):
        tmp = pathlib.Path(tempfile.mkdtemp())
        d = tmp / "cloud/v1/0123456789abcdef"
        d.mkdir(parents=True)
        for code, sent in (("K3F9QX", "2026-11-26T09:12:00Z"), ("M7P2RT", "2026-11-27T01:00:00Z")):
            (d / f"x-{code}.json.gz").write_bytes(gzip.compress(json.dumps(report(code, sent), ensure_ascii=False).encode()))
        out = tmp / "out"
        unpack_feedback.main(["--cloud", str(tmp / "cloud"), "--out", str(out)])
        folder = out / "20261126-K3F9QX"
        self.assertIn("候选栏不见了", (folder / "report.md").read_text(encoding="utf-8"))
        self.assertIn("start app=com.tencent.mm", (folder / "log-1.txt").read_text(encoding="utf-8"))
        self.assertEqual((folder / "settings.tsv").read_text(encoding="utf-8"), "keyboard_theme\tauto\n")
        index = (out / "index.md").read_text(encoding="utf-8")
        self.assertLess(index.index("M7P2RT"), index.index("K3F9QX"))
        self.assertIn("| 2 / 2 |", index)
        # 再跑一次不重写已经拆过的（用户可能在里面记了笔记）。
        (folder / "report.md").write_text("我的笔记", encoding="utf-8")
        unpack_feedback.main(["--cloud", str(tmp / "cloud"), "--out", str(out)])
        self.assertEqual((folder / "report.md").read_text(encoding="utf-8"), "我的笔记")

    def test_bad_id_or_date_never_leaves_out_dir(self):
        tmp = pathlib.Path(tempfile.mkdtemp())
        d = tmp / "cloud/v1/0123456789abcdef"
        d.mkdir(parents=True)
        bad = [("../../../evil", "2026-11-26T09:12:00Z"), ("A/B", "2026-11-26T09:12:00Z"),
               ("K3F9QX", "../../x/..T00"), ("k3f9qx", "2026-11-26T09:12:00Z")]
        for i, (code, sent) in enumerate(bad):
            (d / f"x{i}.json.gz").write_bytes(gzip.compress(json.dumps(report(code, sent), ensure_ascii=False).encode()))
        out = tmp / "deep/out"
        unpack_feedback.main(["--cloud", str(tmp / "cloud"), "--out", str(out)])
        made = sorted(p.name for p in out.iterdir())
        self.assertEqual(made, ["00000000-K3F9QX", "index.md"])
        self.assertEqual(sorted(p.name for p in tmp.iterdir()), ["cloud", "deep"])

    def test_missing_cloud_is_fine(self):
        self.assertEqual(unpack_feedback.main(["--cloud", "/nonexistent/x", "--out", tempfile.mkdtemp()]), 0)


if __name__ == "__main__":
    unittest.main()
