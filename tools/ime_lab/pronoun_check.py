"""他/她/它跟着上一次打的走，单打一个词、一段一段打、整句都一样：26 键、14 键、九键，真引擎，约一分钟。

2026-12-24。以前只有四个字以上的整句跟着走，而且要引擎正好拼出了那一个；「知道｜她」「她的」「它家的」每次都先出「他」，
有的（它家的、都是它）翻到底也没有。看四件事：
  跟着走      打过「她」，后面的 她、她的、知道她、整句都是她；引擎没拼出来的也补得出来
  改得回来    打一次「他」，马上又都是他；换了应用就忘掉
  复数        打过「她」，「他们」还是他们；打过「她们」才跟着她们
  上得了屏    补出来的那一个能选、能学，选过以后接着打不出错

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/pronoun_check.py 工作目录 [-v]
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile

from learning_effect import LAYOUTS
import mixed_word_check as probe

ALL = "26键 14键 九键"
# 一步一步：打 = 打出并上屏；看 = 接着前文打，停一下排第几（应排第一）；换 = 换了应用；选 = 从候选里点它上屏。
STEPS = [
    ("看", "你知道", "tade", "他的", ALL), ("看", "", "tahenhao", "他很好", "26键 九键"),
    ("打", "", "wozuotianjiandaotale", "我昨天见到她了", ALL),
    ("看", "你知道", "tade", "她的", ALL), ("看", "", "ta", "她", ALL), ("看", "", "tade", "她的", ALL),
    ("看", "好的，", "tashuo", "她说", ALL), ("看", "我也", "xihuanta", "喜欢她", ALL),
    ("看", "", "tamingtianlaima", "她明天来吗", ALL), ("看", "", "wogeitadadianhua", "我给她打电话", ALL),
    ("看", "", "tamen", "他们", ALL), ("看", "", "tamenmingtianlaima", "他们明天来吗", ALL),
    ("看", "我们去", "jidian", "几点", "26键"),
    ("打", "", "taxihuanshenme", "他喜欢什么", ALL), ("看", "你知道", "tade", "他的", ALL), ("看", "", "ta", "他", ALL),
    ("打", "", "zhejiadianwozhidaota", "这家店我知道它", ALL),
    ("看", "你知道", "tajia", "它家", ALL), ("看", "你帮我查一下", "tajiade", "它家的", ALL),
    ("看", "附近的餐馆", "doushita", "都是它", "26键 九键"), ("看", "", "tajiazhoubianyoujiudianma", "它家周边有酒店吗", ALL),
    ("选", "你帮我查一下", "tajiade", "它家的", ALL), ("选", "", "tajiazhoubianyoujiudianma", "它家周边有酒店吗", ALL),
    ("看", "你帮我查一下", "tajiade", "它家的", ALL), ("看", "周末去", "tajia", "它家", ALL),
    ("打", "", "tamendouhenhao", "她们都很好", ALL), ("看", "", "tamenmingtianlaima", "她们明天来吗", ALL),
    ("换", "", "", "", ALL), ("看", "你知道", "tade", "他的", ALL), ("看", "", "tahenhao", "他很好", "26键 九键"),
]


def main() -> int:
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    work, bad, count = Path(sys.argv[1]).resolve(), 0, 0
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run_dir = Path(directory)
        (run_dir / "classes").mkdir()
        subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(run_dir / "classes"),
                        str(probe.ROOT / "tools/ime_lab/android_replay/RimeEngine.java"),
                        str(probe.ROOT / "tools/ime_lab/host_replay/LearnScriptProbe.java")], check=True, stderr=subprocess.DEVNULL)
        for name, (schema, keys) in LAYOUTS.items():
            rows = []
            for n, (what, left, reading, text, where) in enumerate(STEPS):
                if name not in where:
                    continue
                if what == "换":
                    rows.append("N\t1")
                    continue
                rows.append(f"C\t{left}")
                if what in "看选":
                    rows.append(f"M\t{n}\t{keys(reading)}\t{text}")
                if what in "打选":
                    rows.append(f"T\t{keys(reading)}\t{text}")
            for row in probe.run(work, run_dir, schema, "\n".join(rows) + "\n"):
                count += 1
                if row[4] != "1":
                    bad += 1
                    print(f"{name} 第 {row[1]} 步 {STEPS[int(row[1])][1]}｜{row[2]} 的「{row[3]}」排第 {row[4]}，应排第一：{row[5]}")
                elif "-v" in sys.argv:
                    print(name, *row[2:], sep="\t")
    print(f"{count - bad} / {count} 条对")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
