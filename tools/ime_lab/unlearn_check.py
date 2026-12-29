"""打了又马上删掉的词（「删掉刚打的词不学习」），选词记录要和没打过一样：九键、14 键、26 键，真引擎，约半分钟。

2026-12-23：以前只把选中的词减回一次，同一串键上别的学过的词让掉的 5%、整句里每个词加的一点都不退，没学过的词留一条空记录；
错几次以后，学好的顺序就磨掉了。现在一次上屏写过的每一条都放回原样（UserDictionary::Unlearn）。

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/unlearn_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile

from learning_effect import LAYOUTS
import mixed_word_check as probe

# 先学好的（读音、词、次数），再打错又删掉的（都和学好的同一串键，或者是几个词的一句）。
LEARNED = [("zige", "资格", 4), ("yige", "一个", 4), ("zhengshi", "正式", 6)]
REJECTED = [("zige", "资格"), ("yige", "一个"), ("zhengshi", "正是"), ("zhengshi", "正式"), ("women", "我们"),
            ("mingtianxiawuyiqichifan", "明天下午一起吃饭")]
TIMES = 6


def entries(file: Path) -> dict[str, str]:
    """选词记录逐条；不比计数用的表头。「#+ 」接着上一条。"""
    found, last = {}, None
    for line in file.read_text(encoding="utf-8").splitlines():
        if line.startswith("#+ ") and last:
            found[last] += line[2:]
        elif line and not line.startswith("#"):
            last, value = line.rsplit("\t", 1)
            found[last] = value
    return found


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
        for name, (schema, keys) in LAYOUTS.items():  # 26 键、14 键、九键
            shot = lambda n: run_dir / f"{schema}-{n}.txt"
            rows = [f"R\t{times}\t{keys(code)}\t{text}" for code, text, times in LEARNED] + [f"S\t{shot('before')}"]
            for n, (code, text) in enumerate(REJECTED):
                rows += [f"T\t{keys(code)}\t{text}", f"S\t{shot(f'{n}-typed')}", f"U\t{text}"]
                rows += [f"R\t1\t{keys(code)}\t{text}", f"U\t{text}"] * (TIMES - 1) + [f"S\t{shot(n)}"]
            probe.run(work, run_dir, schema, "\n".join(rows) + "\n")
            done = [line.split("\t") for line in (run_dir / f"{schema}.out").read_text(encoding="utf-8").splitlines()]
            typed = {row[2]: row[3] for row in done if row[0] == "T"}
            before = entries(shot("before"))
            for n, (code, text) in enumerate(REJECTED):
                count += 1
                now, wrote = entries(shot(n)), entries(shot(f"{n}-typed"))
                changed = sorted(key for key in before.keys() | now.keys() if before.get(key) != now.get(key))
                if not typed.get(text) or wrote == before or changed:
                    bad += 1
                    print(f"{name} 打了又删「{text}」{TIMES} 次：" + ("没打出来或没记下" if not typed.get(text) or wrote == before else "变了"))
                    for key in changed:
                        print(f"    {key!r}：{before.get(key)} → {now.get(key)}")
    print(f"{count - bad} / {count} 条对")
    return 1 if bad or count != len(LAYOUTS) * len(REJECTED) else 0


if __name__ == "__main__":
    raise SystemExit(main())
