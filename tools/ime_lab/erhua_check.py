"""儿化只打一个 r 的固定检查：26 键、14 键、九键，真引擎，约一分钟（2026-12-26）。

词在 tools/dictionaries/erhua/。看两件事：
  打得出      这儿 zher、一会儿 yihuir、有点儿 youdianr 排在前几个；写进句子里是首选
  不碍事      打全的（这人、那人、玩儿命的 wanrenmi）和常用词的简拼（视频 ship、晚上 wans）照旧

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/erhua_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile

from learning_effect import LAYOUTS
import mixed_word_check as probe

# 打的拼音、字、最多排第几（26 键、14 键、九键；0 不看）。
WORDS = [("zher", "这儿", (1, 1, 2)), ("nar", "哪儿", (1, 1, 5)), ("nar", "那儿", (3, 3, 0)), ("yihuir", "一会儿", (1, 1, 2)), ("youdianr", "有点儿", (1, 1, 2)),
         ("wanr", "玩儿", (2, 3, 0)), ("daihuir", "待会儿", (2, 2, 5)), ("meishir", "没事儿", (1, 2, 5)), ("wanyir", "玩意儿", (1, 2, 5)), ("yikuair", "一块儿", (1, 2, 3))]
LINES = [("woyihuirqu", "我一会儿去"), ("nazainarne", "那在哪儿呢"), ("zaizherdengwo", "在这儿等我"), ("mingtianqunarwan", "明天去哪儿玩"), ("youshirgenwoshuo", "有事儿跟我说"),
         ("nijinrbuqushangban", "你今儿不去上班")]
KEPT = [("zheren", "这人", (1, 1, 1)), ("naren", "那人", (1, 1, 1)), ("zheshi", "这是", (1, 1, 1)), ("wanshang", "晚上", (1, 1, 1)), ("shiren", "诗人", (0, 0, 1)),
        ("wans", "晚上", (0, 0, 1)), ("ship", "视频", (0, 0, 1)), ("jinr", "进入", (1, 0, 0)), ("nashihou", "那时候", (1, 1, 1)), ("jinru", "进入", (1, 1, 0))]


def main() -> int:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    work, bad, count = Path(sys.argv[1]).resolve(), 0, 0
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run_dir = Path(directory)
        (run_dir / "classes").mkdir()
        subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(run_dir / "classes"),
                        str(probe.ROOT / "tools/ime_lab/android_replay/RimeEngine.java"),
                        str(probe.ROOT / "tools/ime_lab/host_replay/LearnScriptProbe.java")], check=True, stderr=subprocess.DEVNULL)
        for index, (name, (schema, keys)) in enumerate(LAYOUTS.items()):
            rows = ["C\t"] + [f"M\t{most[index]}\t{keys(code)}\t{text}" for code, text, most in WORDS + KEPT if most[index]]
            rows += [f"M\t1\t{keys(code)}\t{text}" for code, text in LINES]
            for _, most, code, word, place, first in probe.run(work, run_dir, schema, "\n".join(rows) + "\n"):
                count += 1
                if not 1 <= int(place) <= int(most):
                    bad += 1
                    print(f"{name} {code} 的「{word}」排第 {place}，应在前 {most}：{first}")
    print(f"{count - bad} / {count} 条对")
    return 1 if bad or not count else 0


if __name__ == "__main__":
    raise SystemExit(main())
