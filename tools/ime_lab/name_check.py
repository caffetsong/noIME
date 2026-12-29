"""人名、称呼的固定检查：26 键、14 键、九键，真引擎，约一分钟（2026-12-25）。

规则在 librime-t9/src/person_names.h、learned_given_name.h，词在 tools/dictionaries/given_names/。看四件事：
  新装        常见的全名、称呼打得出来（九键同一串键上名字太多，只要在前几个里）；平常的话不变成人名
  挑过全名    写进句子里是首选；只打名也往前靠，但打多少次全名都不压过同音的常用词（见过 / 建国）
  挑过称呼    向老师、和老师 挑一次以后，「像老师一样」「何老师今天没来」照旧
  无痕、退回  无痕时挑名字什么也不记；「删掉刚打的词不学习」连名一起退回

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/name_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile

from learning_effect import LAYOUTS
import mixed_word_check as probe

# 全拼、字、最多排第几（26 键、14 键、九键）；0 = 这种键盘不看。
FRESH = [("zhangjianguo", "张建国", (1, 1, 2)), ("zhangxinyi", "张欣怡", (1, 0, 3)), ("lihaoran", "李浩然", (3, 3, 3)), ("chenzhiqiang", "陈志强", (1, 1, 3)),
         ("xinyi", "心怡", (12, 30, 90)), ("zihan", "梓涵", (6, 20, 60)), ("zhangjie", "张姐", (5, 8, 12)),
         ("chengong", "陈工", (5, 8, 12)), ("liujun", "刘军", (8, 20, 40)),
         # 平常的词、话还是第一。
         ("shijie", "世界", (1, 1, 1)), ("wenhua", "文化", (1, 1, 1)), ("gaoxing", "高兴", (1, 1, 1)),
         ("xianglaoshiyiyang", "像老师一样", (1, 0, 1)), ("mingtianzaishuoba", "明天再说吧", (1, 1, 1))]
LINES = [("wogenzhangxinyishuoguole", "我跟张心怡说过了"), ("bawenjianfageizhangxinyi", "把文件发给张心怡")]
ADDRESS = [("xianglaoshi", "向老师"), ("helaoshi", "和老师"), ("chenglaoshi", "成老师")]
ORDINARY = [("tashuohuaxiangmamayiyangwenrou", "他说话像妈妈一样温柔", (1, 1, 1)), ("helaoshijintianmeilai", "何老师今天没来", (1, 1, 1))]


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
            shot = lambda n: run_dir / f"{schema}-{n}.txt"
            look = lambda most, code, text: f"M\t{most}\t{keys(code)}\t{text}"
            rows = ["C\t"] + [look(most[index], code, text) for code, text, most in FRESH if most[index]]
            rows += ["I\t1", f"T\t{keys('lihaoran')}\t李浩然", "I\t0", f"S\t{shot('incognito')}"]
            rows += [f"T\t{keys('lihaoran')}\t李浩然", f"S\t{shot('picked')}", "U\t李浩然", f"S\t{shot('back')}"]
            rows += [f"T\t{keys('zhangxinyi')}\t张心怡"] + [look(1, *line) for line in LINES]
            rows += [f"T\t{keys(code)}\t{text}" for code, text in ADDRESS]
            rows += [look(most[index], code, text) for code, text, most in ORDINARY if most[index]]
            rows += [f"R\t20\t{keys('wangjianguo')}\t王建国", look(1, "jianguo", "见过"), look(3, "jianguo", "建国")]
            for _, most, code, word, place, first in probe.run(work, run_dir, schema, "\n".join(rows) + "\n"):
                count += 1
                if not 1 <= int(place) <= int(most):
                    bad += 1
                    print(f"{name} {code} 的「{word}」排第 {place}，应在前 {most}：{first}")
            held = lambda n: {line.split("\t")[1] for line in shot(n).read_text(encoding="utf-8").splitlines()
                              if line.count("\t") == 2 and line[0] != "#"}
            for what, right in (("无痕时不记", not {"李浩然", "浩然"} & held("incognito")),
                                ("挑过全名，名也记一笔", {"李浩然", "浩然"} <= held("picked")),
                                ("退回时两个都退", not {"李浩然", "浩然"} & held("back"))):
                count += 1
                if not right:
                    bad += 1
                    print(f"{name} 没过：{what}")
    print(f"{count - bad} / {count} 条对")
    return 1 if bad or not count else 0


if __name__ == "__main__":
    raise SystemExit(main())
