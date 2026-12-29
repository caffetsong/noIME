#!/usr/bin/env python3
"""边打边学：一个人连着打同一类话、打错了手动改，学习开着，首选比新装好多少（2026-12-23）。

公开对话 CrossWOZ（public_eval/build_set.py 的 cases.tsv）一半里按原来的顺序取 N 句，像一个人连着打：每句打完
停一下看首选，再把对的那句选上屏（整句在候选里就选整句，不在就从左往右一段段选，host_replay/LearnScriptProbe 的 T）。
对照是同样的句子同样的顺序，只看不上屏（M）。两份都在同一个引擎、同一份用户目录模板上跑。

  python3 -I stream.py run WORK OUT [--half tune] [--start 0] [--n 900] [--layouts t9_pinyin,pinyin_14jian,rime_ice]
  python3 -I stream.py compare OUT/base-<layout>.tsv OUT/learn-<layout>.tsv [...更多 learn] [-v]

WORK 是 public_eval/ci_prepare.sh 备好的工作目录（paths.json、tpl4、eval/cases.tsv，编好的 LearnScriptProbe 放在
WORK/lscls，没有就编）。一种布局 900 句两核机器约 7 分钟。只用来量：句子不进词库、训练文本或安装包。
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
K14 = "qwQerEtyTuiUopOasAdfDghGjkJzxZcvCbnB"
sys.path.insert(0, str(HERE.parent / "public_eval"))
from keys import flypy  # noqa: E402  小鹤双拼的键


def merged14(s):
    return "".join(c if K14.find(c) < 0 else K14[K14.find(c) - K14.find(c) % 3 + 2] for c in s)


# 每种布局按的键，从带 ' 的全拼算（双拼要知道音节在哪断）。
LAYOUTS = {
    "t9_pinyin": lambda p: "".join("22233344455566677778889999"[ord(c) - 97] for c in p.replace("'", "")),
    "pinyin_14jian": lambda p: merged14(p.replace("'", "")),
    "rime_ice": lambda p: p.replace("'", ""),
    "double_pinyin_flypy": lambda p: "".join(flypy(x) or x for x in p.split("'")),
    "double_pinyin_flypy_14jian": lambda p: merged14("".join(flypy(x) or x for x in p.split("'"))),
}


def run(args):
    work, out = Path(args.work).resolve(), Path(args.out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    read = lambda name: [line.rstrip("\n").split("\t") for line in open(work / "eval" / name, encoding="utf-8")][1:]
    rows = sorted((r for r in read(args.cases) if r[1] == args.half), key=lambda r: r[0])[args.start:args.start + args.n]
    also = []  # --also：换了话题接着打、接着学
    for name, half, n in (x.split(":") for x in args.also.split(",") if x):
        also.append((half, sorted((r for r in read(name) if r[1] == half), key=lambda r: r[0])[:int(n)]))
    then = []  # --then：学完再看这些句子，只看不上屏
    for name, half, n in (x.split(":") for x in args.then.split(",") if x):
        then += sorted((r for r in read(name) if r[1] == half), key=lambda r: r[0])[:int(n)]
    paths = json.loads((work / "paths.json").read_text(encoding="utf-8"))
    libs = ":".join(paths.values())
    classes = work / "lscls"
    if not (classes / "LearnScriptProbe.class").exists():
        repo = HERE.parents[2]
        javac = next((work / "hostcache/dependencies").glob("javac*"), None) or "javac"
        classes.mkdir(exist_ok=True)
        subprocess.check_call([str(javac), "-d", str(classes), str(repo / "tools/ime_lab/android_replay/RimeEngine.java"),
                               str(repo / "tools/ime_lab/host_replay/LearnScriptProbe.java")])
    env = dict(os.environ, LC_ALL="C.UTF-8", LD_LIBRARY_PATH=libs)
    jobs = []
    for layout in args.layouts.split(","):
        keys = LAYOUTS[layout]
        for kind, line in (("base", lambda r, k: f"M\t{r[0]}\t{k}\t{r[3]}\n"), ("learn", lambda r, k: f"F\t{k}\n" if args.accept else f"T\t{k}\t{r[3]}\n")):
            if kind == "base" and args.learn_only:
                continue
            script = out / f"{kind}-{layout}.txt"
            script.write_text(("O\tcyime_mixed_input\t1\n" if args.mixed else "") + "".join(line(r, keys(r[4])) for r in rows)
                              + "".join(f"# also {half}\n" + "".join(line(r, keys(r[4])) for r in part) for half, part in also)
                              + "".join(f"M\tthen {r[1]}\t{keys(r[4])}\t{r[3]}\n" for r in then), encoding="utf-8")
            user = Path(tempfile.mkdtemp(dir=out)) / "user"
            shutil.copytree(work / "tpl4", user, symlinks=True)
            jobs.append((subprocess.Popen(["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-cp", str(classes), "LearnScriptProbe",
                                           paths["engine"], str(user), layout, str(script), str(out / f"{kind}-{layout}.tsv")],
                                          env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL), user))
            while sum(p.poll() is None for p, _ in jobs) >= (os.cpu_count() or 2):
                jobs[[p.poll() is None for p, _ in jobs].index(True)][0].wait()
    for p, user in jobs:
        p.wait()
        shutil.rmtree(user.parent, ignore_errors=True)


def load(path):
    rows, also = [], ""
    for line in open(path, encoding="utf-8"):
        f = line.rstrip("\n").split("\t")
        if line.startswith("# also "):
            also = "换到 " + line[7:].strip()
        if f[0] == "M":
            rows.append((int(f[4]) == 1, f[5].split(" | ")[0], f[3], "学完以后看 " + f[1][5:] if f[1].startswith("then ") else also))
        elif f[0] == "T":
            rows.append((f[4] == "rank_before=1", f[5].split(" | ")[0], f[2], also))
    return rows


def compare(args):
    runs = [load(p) for p in args.files]
    if any(r[3] for r in runs[-1]):  # --also、--then 的那些另列
        for half in sorted({r[3] for r in runs[-1]} - {""}):
            some = [[r for r in run if r[3] == half] for run in runs]
            report(half, some, args.v)
        runs = [[r for r in run if r[3] == ""] for run in runs]
    report("", runs, args.v)


def report(title, runs, verbose):
    n = min(len(r) for r in runs)
    if not n:
        return
    if title:
        print(title + "：", end="")
    print(f"{n} 句，首选对（各份依次）")
    for lo, hi in ((0, n // 3), (n // 3, 2 * n // 3), (2 * n // 3, n), (0, n)):
        print(f"  第 {lo + 1}–{hi} 句：" + " / ".join(str(sum(r[i][0] for i in range(lo, hi))) for r in runs))
    a, b = runs[-2], runs[-1]
    up = [i for i in range(n) if b[i][0] and not a[i][0]]
    down = [i for i in range(n) if a[i][0] and not b[i][0]]
    print(f"  最后两份：变对 {len(up)}，变错 {len(down)}")
    if verbose:
        for i in sorted(up + down):
            print(("  变对 " if i in up else "  变错 ") + f"{a[i][2]}：{a[i][1]} → {b[i][1]}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("work"), r.add_argument("out")
    r.add_argument("--half", default="tune"), r.add_argument("--start", type=int, default=0), r.add_argument("--n", type=int, default=900)
    r.add_argument("--cases", default="cases.tsv", help="WORK/eval 里的用例文件，如 stream-cases.tsv（--half kd-film、review…）")
    r.add_argument("--accept", action="store_true", help="从不改，对错都照首选上屏（只看 --then 的句子有没有被自己的错带歪）")
    r.add_argument("--also", default="", help="换话题接着打、错了照样改：文件:哪一份:几句，逗号隔开")
    r.add_argument("--then", default="", help="学完再看这些、不上屏：文件:哪一份:几句，逗号隔开，如 stream-cases.tsv:daily:300")
    r.add_argument("--layouts", default="t9_pinyin,pinyin_14jian,rime_ice")
    r.add_argument("--mixed", action="store_true", help="开着中英混输"), r.add_argument("--learn-only", action="store_true", help="不跑对照")
    c = sub.add_parser("compare")
    c.add_argument("files", nargs="+"), c.add_argument("-v", action="store_true")
    args = ap.parse_args()
    {"run": run, "compare": compare}[args.cmd](args)


if __name__ == "__main__":
    sys.exit(main())
