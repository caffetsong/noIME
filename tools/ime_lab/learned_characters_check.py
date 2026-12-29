"""学过的字在整句里用不用得上（librime-t9/src/learned_characters.h），主机版真引擎，约一分钟（2026-12-24）。

先照平常那样打几句、错了改对，再打没打过的句子，停一下看首选。两类：换一句该用上的；本来就对、不该被带歪的。
用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/learned_characters_check.py 工作目录 [-v]
环境变量 CYIME_LEARNED_CHARACTERS=0 是没有这条规则的引擎，有 4 条不过。用例只留了加这条规则时过得了的，防以后变差；
教六句还不够的（告诉我景点电话 → 告诉我经典电话）没放进来。退出码 0 = 全对。
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/ime_lab/learning_stream"))
from stream import LAYOUTS  # noqa: E402

TAUGHT = [("我想找一个景点玩一下", "wo xiang zhao yi ge jing dian wan yi xia"), ("这个景点的评分是多少", "zhe ge jing dian de ping fen shi duo shao"),
          ("请当当给我一个解释", "qing dang dang gei wo yi ge jie shi"), ("当当的书签很好看", "dang dang de shu qian hen hao kan"),
          ("附近有没有好的景点", "fu jin you mei you hao de jing dian"), ("评分高一点的景点", "ping fen gao yi dian de jing dian")]
CASES = json.loads((Path(__file__).resolve().parent / "fixtures/learned_characters_20261224.json").read_text(encoding="utf-8"))


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    work = Path(sys.argv[1]).resolve()
    paths = json.loads((work / "paths.json").read_text(encoding="utf-8"))
    env = {**os.environ, "LC_ALL": "C.UTF-8", "LD_LIBRARY_PATH": ":".join(paths.values())}
    good = total = 0
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run = Path(directory)
        subprocess.check_call([str(work / "hostcache/dependencies/javac"), "-d", str(run / "classes"),
                               str(ROOT / "tools/ime_lab/android_replay/RimeEngine.java"),
                               str(ROOT / "tools/ime_lab/host_replay/LearnScriptProbe.java")], stderr=subprocess.DEVNULL)
        for layout, keys in LAYOUTS.items():
            cases = [c for c in CASES if layout in c["layouts"]]
            script = run / "script.txt"
            script.write_text("".join(f"T\t{keys(p.replace(' ', ''))}\t{t}\n" for t, p in TAUGHT)
                              + "".join(f"M\t{k}\t{keys(c['pinyin'].replace(' ', ''))}\t{c['text']}\n" for k, c in enumerate(cases)), encoding="utf-8")
            user = run / "user"
            shutil.copytree(work / "tpl", user, symlinks=True)
            subprocess.check_call(["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-cp", str(run / "classes"), "LearnScriptProbe", paths["engine"],
                                   str(user), layout, str(script), str(run / "out.tsv")], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            shutil.rmtree(user)
            for line in open(run / "out.tsv", encoding="utf-8"):
                f = line.rstrip("\n").split("\t")
                if f[0] != "M":
                    continue
                total += 1
                good += f[4] == "1"
                if f[4] != "1" or "-v" in sys.argv:
                    print("  " + ("对" if f[4] == "1" else "错"), layout, f[3], "→", f[5].split(" | ")[0])
    print(f"{good} / {total} 条对")
    return 0 if good == total else 1


if __name__ == "__main__":
    sys.exit(main())
