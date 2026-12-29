"""回头改句子中间的一个词：停一下，首选要看得懂光标后面的字，也不能还是刚删掉的那个。真引擎，约一分钟。

2026-12-26。以前引擎只看光标前面：「我们下午去[餐馆]吃饭」删掉参观重打，首选还是参观。
每条：键盘，光标前，想打的，拼音，光标后，刚删掉的（空的是没删）。删掉的先在同一处照候选上屏一遍，学习开着，和真用时一样。

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/middle_check.py 工作目录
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
NINE, K14, FULL = "t9_pinyin", "pinyin_14jian", "rime_ice"
CASES = [
    ((NINE, K14, FULL), "我们下午去", "餐馆", "can guan", "吃饭", "参观"),
    ((NINE, K14, FULL), "我们下午去", "餐馆", "can guan", "吃饭", ""),
    ((NINE, K14, FULL), "下午去", "参观", "can guan", "博物馆", "餐馆"),
    ((NINE, K14, FULL), "他写的", "经典", "jing dian", "歌曲很好听", ""),
    ((NINE, K14, FULL), "我", "在", "zai", "家等你", ""),
    ((NINE, K14, FULL), "请帮我", "找", "zhao", "一家酒店", ""),
    ((NINE, K14, FULL), "", "我们", "wo men", "明天去哪里", ""),
    ((NINE, K14, FULL), "你好，", "请问", "qing wen", "附近有酒店吗", ""),
    ((NINE, K14, FULL), "这家店的", "评分", "ping fen", "是多少", "平分"),
    ((NINE, K14, FULL), "那里的", "菜", "cai", "好吃吗", "才"),
    ((NINE, K14, FULL), "你想", "吃", "chi", "什么", "迟"),
    ((NINE, K14, FULL), "有没有", "时间", "shi jian", "一起吃饭", "事件"),
    ((NINE, K14, FULL), "我们明天", "去参观", "qu can guan", "", "去餐馆"),
    ((NINE, K14, FULL), "那家", "餐馆不错", "can guan bu cuo", "", "参观不错"),
    ((NINE, K14, FULL), "帮我查一下", "地址", "di zhi", "和电话", "地质"),
    ((NINE, K14, FULL), "这个", "价格", "jia ge", "太贵了", ""),
]


def main() -> int:
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    work, bad = Path(sys.argv[1]).resolve(), 0
    libraries = json.loads((work / "paths.json").read_text(encoding="utf-8"))
    env = {**os.environ, "LC_ALL": "C.UTF-8", "LD_LIBRARY_PATH": ":".join(libraries.values())}
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run = Path(directory)
        classes, user = run / "classes", run / "user"
        classes.mkdir()
        lab = ROOT / "tools/ime_lab"
        subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(classes), str(lab / "android_replay/RimeEngine.java"),
                        str(lab / "host_replay/T9MixedLearnProbe.java"), str(lab / "public_eval/SentenceEvalProbe.java")],
                       check=True, stderr=subprocess.DEVNULL)
        for schema in (NINE, K14, FULL):
            cases = [case for case in CASES if schema in case[0]]
            rows = ["id\ttext\tpinyin\tflypy\tgroup\tcontext"]
            for number, (_, before, text, pinyin, after, removed) in enumerate(cases):
                syllables = pinyin.split()  # 双拼那一列这里用不上，只看长度。
                rows.append(f"{number}\t{text}\t{chr(39).join(syllables)}\t{'xx' * len(syllables)}\t-\t{before}\x1c{after}"
                            + (f"\x1c{removed}" if removed else ""))
            (run / "cases.tsv").write_text("\n".join(rows) + "\n", encoding="utf-8")
            shutil.copytree(work / "tpl", user, symlinks=True)
            result = subprocess.run(["java", "-Xmx1g", "-Dremoved.learned=true", *[a for a in sys.argv[2:] if a.startswith("-D")],
                                     "-Dfile.encoding=UTF-8", "-cp", str(classes),
                                     "SentenceEvalProbe", libraries["engine"], str(user), str(run / "cases.tsv"),
                                     str(run / "out.tsv"), schema, "0/1"], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            shutil.rmtree(user)
            if result.returncode:
                raise SystemExit(result.stdout.decode("utf-8", "replace")[-2000:])
            for line, case in zip((run / "out.tsv").read_text(encoding="utf-8").splitlines(), cases, strict=True):
                row = line.split("\t")
                if row[4] != "1":
                    bad += 1
                if row[4] != "1" or "-v" in sys.argv:
                    print(f"{schema} {case[1]}【{case[2]}】{case[4]}" + (f"，删掉 {case[5]}" if case[5] else "")
                          + f"：排第 {row[4]}，前几个 {row[6]}")
    total = sum(len(case[0]) for case in CASES)
    print(f"{total - bad} / {total} 条对")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
