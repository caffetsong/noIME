"""九键在左栏点过读音，停一下后面的整句、词仍要是想打的那个：真引擎，约半分钟。

2026-12-25。以前点了读音编码里就有了字母（qing'426789），拼句那一步当成不是九键：两个模型不挑整句，也不看前文，
本来对的长句点一下就变错（请告诉我这个景点的评分 → 这个经典的……）。
  M  打完、点前 N 个字的读音、停一下，排第一

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/rail_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
# 点几个读音，前面的字（没有写 -），想打的，拼音。
CASES = [
    (1, "", "请告诉我这个景点的评分是多少", "qing gao su wo zhe ge jing dian de ping fen shi duo shao"),
    (1, "", "明天女儿放学有点时间", "ming tian nv er fang xue you dian shi jian"),
    (1, "", "家里来人了", "jia li lai ren le"),
    (1, "", "价格是多少", "jia ge shi duo shao"),
    (1, "", "能不能帮我找个酒店住宿", "neng bu neng bang wo zhao ge jiu dian zhu su"),
    (3, "", "之间的景点游玩", "zhi jian de jing dian you wan"),
    (3, "", "我跟男朋友想出去游玩", "wo gen nan peng you xiang chu qu you wan"),
    (1, "可以游玩的", "时间是", "shi jian shi"),
    (1, "这家", "店还", "dian hai"),
    (1, "倒是", "有呢", "you ne"),
    (1, "推荐一家餐馆", "用餐", "yong can"),
]


def main() -> int:
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    work, bad = Path(sys.argv[1]).resolve(), 0
    libraries = json.loads((work / "paths.json").read_text(encoding="utf-8"))
    env = {**os.environ, "LC_ALL": "C.UTF-8", "LD_LIBRARY_PATH": ":".join(libraries.values())}
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run = Path(directory)
        classes = run / "classes"
        classes.mkdir()
        lab = ROOT / "tools/ime_lab"
        subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(classes), str(lab / "android_replay/RimeEngine.java"),
                        str(lab / "host_replay/T9MixedLearnProbe.java"), str(lab / "public_eval/SentenceEvalProbe.java")],
                       check=True, stderr=subprocess.DEVNULL)
        for count in sorted({case[0] for case in CASES}):
            cases = [case for case in CASES if case[0] == count]
            rows = ["id\ttext\tpinyin\tflypy\tgroup\tcontext"]
            for number, (_, before, text, pinyin) in enumerate(cases):
                syllables = pinyin.split()  # 双拼那一列九键用不上，只看长度。
                rows.append(f"{number}\t{text}\t{chr(39).join(syllables)}\t{'xx' * len(syllables)}\t-\t{before}")
            (run / "cases.tsv").write_text("\n".join(rows) + "\n", encoding="utf-8")
            user = run / "user"
            shutil.copytree(work / "tpl", user, symlinks=True)
            result = subprocess.run(["java", "-Xmx1g", f"-Drail.count={count}", "-Dfile.encoding=UTF-8", "-cp", str(classes),
                                     "SentenceEvalProbe", libraries["engine"], str(user), str(run / "cases.tsv"),
                                     str(run / "out.tsv"), "t9_pinyin", "0/1"], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            shutil.rmtree(user)
            if result.returncode:
                raise SystemExit(result.stdout.decode("utf-8", "replace")[-2000:])
            for line, case in zip((run / "out.tsv").read_text(encoding="utf-8").splitlines(), cases, strict=True):
                row = line.split("\t")
                if row[10] != "1":
                    bad += 1
                    print(f"{case[1]}｜{case[2]}：点了 {count} 个读音，排第 {row[10]}，首选 {row[11]}（{row[12]}）")
                elif "-v" in sys.argv:
                    print(count, case[1], case[2], row[12], sep="\t")
    print(f"{len(CASES) - bad} / {len(CASES)} 条对")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
