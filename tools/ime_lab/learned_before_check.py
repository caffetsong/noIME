"""选词记录里「前面的字」只能是在这里打的：26 键、14 键、九键，真引擎，约半分钟。

2026-12-23（只看代码先发现，再在真引擎上复现）。选过的词还按前面一两个字各记一份（learned_context.h）。那一两个字原来直接取自
光标前的文字，所以别人写的话、无痕时打的字，会当成记录的名字存进选词记录，也会跟着备份和同步走。看四件事：
  别人写的    光标前是没在这里打过的字，选一个词：记录里不能有那几个字；接着打自己的话照常记
  无痕        开着无痕打一个词，关掉无痕接着打：记录里不能有无痕时打的那个词
  自己打的    自己刚打过的字在光标前：照旧按前面两个字记（不能为了上面两条就什么都不记）
  标点        标点由 Rime 自己上屏时，这一次的词当时就记，不和下一次的词连成一个词（电脑版有过「我们，世界」记成「我们世界」；
              安卓这边复现不了，留着防回归）

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/learned_before_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile

from learning_effect import LAYOUTS
import mixed_word_check as probe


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
        for name, (schema, keys) in LAYOUTS.items():
            shot = lambda n: run_dir / f"{schema}-{n}.txt"
            typed = lambda code, text: f"T\t{keys(code)}\t{text}"
            rows = ["C\t隔壁老王", typed("women", "我们"), f"S\t{shot('others')}",
                    "C\t隔壁老王我们", typed("mingtian", "明天"), f"S\t{shot('own')}",
                    "C", "I\t1", typed("mimi", "秘密"), "I\t0",
                    "C\t秘密", typed("henduo", "很多"), f"S\t{shot('incognito')}"]
            if schema != "t9_pinyin":  # 九键的标点不经过 Rime 上屏
                rows += ["C", f"K\t{keys('jintian')}\t,", "C\t今天，", typed("shijie", "世界"), f"S\t{shot('mark')}"]
            probe.run(work, run_dir, schema, "\n".join(rows) + "\n")
            done = (run_dir / f"{schema}.out").read_text(encoding="utf-8")
            read = lambda n: shot(n).read_text(encoding="utf-8")
            places = lambda n: {line.split("\t")[0][5:]: line for line in read(n).splitlines() if line.startswith("#@/x/")}
            words = lambda n: {line.split("\t")[1] for line in read(n).splitlines() if line.count("\t") == 2 and line[0] != "#"}
            checks = [("打得出来", all(line.split("\t")[3] for line in done.splitlines() if line[0] == "T")),
                      ("别人写的字不进记录", "老" not in read("others") and "王" not in read("others") and "我们" in words("others")),
                      ("自己打的照旧按前面两个字记", "明天" in places("own").get("2我们", "") and "明天" in places("own").get("1们", "")),
                      ("无痕时打的字不进记录", "秘" not in read("incognito") and "密" not in read("incognito") and "很多" in words("incognito"))]
            if schema != "t9_pinyin":
                checks += [("标点上屏的词当时就记", {"今天", "世界"} <= words("mark") and "今天世界" not in words("mark")),
                           ("标点后面是新的一句", "世界" in places("mark").get("1^", "") and "1天" not in places("mark"))]
            for what, right in checks:
                count += 1
                if not right:
                    bad += 1
                    print(f"{name} 没过：{what}")
                    if "-v" in sys.argv: print(done)
    print(f"{count - bad} / {count} 条对")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
