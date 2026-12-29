#!/usr/bin/env python3
"""人名题在真引擎上跑一遍（题目见 build_names.py）：刚装上、挑过一次以后各看一遍。

  python3 -I run_names.py run WORK CASES OUT [--layouts ...] [--half tune] [--engine 目录] [--procs 2] [--block 60]
  python3 -I run_names.py show OUT [OUT2 ...]                    一份的数；两份以上再和第一份逐条比

WORK 是 host_replay/cloud_setup.sh 备好的工作目录。每 --block 个名字用一份新的用户词库，像一个人的联系人。每一份里：
  fresh   名字单打、句子里各看一遍，什么都不上屏
  again   每个名字打一遍、挑对上屏（整个在候选里就选整个，不在就从左往右一段段挑）以后，再单打一遍
  line    带名字的句子（挑过名字，没打过这句）
  given   只打名、不带姓（三个字的）
结果一行：阶段、名字编号、种类、要的字、排第几（0 = 前 200 个里没有）、前五个。
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "learning_stream"))
from stream import LAYOUTS  # noqa: E402


def read(path):
    return [line.split("\t") for line in Path(path).read_text(encoding="utf-8").splitlines()]


def run(a):
    work, cases, out = (Path(x).resolve() for x in (a.work, a.cases, a.out))
    out.mkdir(parents=True, exist_ok=True)
    names = [r for r in read(cases / "names.tsv") if a.half in ("all", r[1])]
    lines = defaultdict(list)
    for r in read(cases / "lines.tsv"):
        lines[r[1]].append(r)
    paths = json.loads((work / "paths.json").read_text(encoding="utf-8"))
    if a.engine:
        paths["engine"] = str(Path(a.engine).resolve())
    classes = work / "namescls"
    classes.mkdir(exist_ok=True)
    root = HERE.parents[2]
    subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(classes), str(root / "tools/ime_lab/android_replay/RimeEngine.java"),
                    str(root / "tools/ime_lab/host_replay/LearnScriptProbe.java")], check=True, stderr=subprocess.DEVNULL)

    def job(task):
        layout, index, block = task
        keys, script, kinds = LAYOUTS[layout], [], {}
        look = lambda stage, r, text, code: script.append(f"M\t{stage}:{r[0]}:{r[2]}\t{keys(code)}\t{text}")
        given = lambda r: "'".join(r[4].split("'")[-len(r[5]):])
        script.append("C\t")
        for r in block:
            look("fresh", r, r[3], r[4])
            for line in lines[r[0]]:
                look("fresh-line", r, line[2], line[3])
            if r[2] == "three":
                look("fresh-given", r, r[5], given(r))
        for r in block:
            script.append(f"T\t{keys(r[4])}\t{r[3]}")
        for r in block:
            look("again", r, r[3], r[4])
            for line in lines[r[0]]:
                look("line", r, line[2], line[3])
            if r[2] == "three":
                look("given", r, r[5], given(r))
        with tempfile.TemporaryDirectory(dir=work) as d:
            d = Path(d)
            shutil.copytree(work / a.template, d / "user", symlinks=True)
            (d / "script").write_text("\n".join(script) + "\n", encoding="utf-8")
            env = {**os.environ, "LC_ALL": "C.UTF-8", "LD_LIBRARY_PATH": ":".join(paths.values())}
            got = subprocess.run(["java", "-Xmx1g", "-Dfile.encoding=UTF-8", "-cp", str(classes), "LearnScriptProbe", paths["engine"],
                                  str(d / "user"), layout, str(d / "script"), str(d / "out")], env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            if got.returncode:
                raise SystemExit(got.stdout.decode("utf-8", "replace")[-2000:])
            rows = []
            for line in (d / "out").read_text(encoding="utf-8").splitlines():
                c = line.split("\t")
                if c[0] == "M":
                    stage, who, kind = c[1].split(":")
                    rows.append((stage, who, kind, c[3], c[4], c[5] if len(c) > 5 else ""))
                elif c[0] == "T":
                    rows.append(("pick", c[2], "", c[2], c[4].split("=")[1], c[3]))
        return layout, index, rows

    tasks = [(layout, i, names[i:i + a.block]) for layout in a.layouts.split(",") for i in range(0, len(names), a.block)]
    done = defaultdict(dict)
    with ThreadPoolExecutor(a.procs) as pool:
        for layout, index, rows in pool.map(job, tasks):
            done[layout][index] = rows
            parts = done[layout]
            (out / f"{layout}.tsv").write_text("".join("\t".join(r) + "\n" for i in sorted(parts) for r in parts[i]), encoding="utf-8")


def show(a):
    for file in sorted(Path(a.outs[0]).glob("*.tsv")):
        sets = [read(Path(o) / file.name) for o in a.outs if (Path(o) / file.name).is_file()]
        print(f"== {file.stem}")
        for stage in ("fresh", "again", "fresh-given", "given", "fresh-line", "line"):
            for kind in ("three", "two", "called"):
                cells = []
                for rows in sets:
                    at = [int(r[4]) for r in rows if r[0] == stage and r[2] == kind]
                    if not at:
                        continue
                    n = len(at)
                    cells.append(f"首选 {sum(x == 1 for x in at):4} 前5 {sum(0 < x <= 5 for x in at):4} 没有 {sum(x == 0 for x in at):4} / {n}")
                if cells:
                    print(f"  {stage:12}{kind:7}" + "   |   ".join(cells))
        for k, rows in enumerate(sets[1:], 1):
            worse = [(x, y) for x, y in zip(sets[0], rows) if x[0] != "pick" and x[4] == "1" and y[4] != "1"]
            better = [(x, y) for x, y in zip(sets[0], rows) if x[0] != "pick" and x[4] != "1" and y[4] == "1"]
            print(f"  第 {k + 1} 份比第 1 份：变对 {len(better)}、变错 {len(worse)}")
            for x, y in worse[:a.list]:
                print("    变错", x[0], x[3], "→", y[5][:60])


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    s = p.add_subparsers(dest="what", required=True)
    r = s.add_parser("run")
    for x in ("work", "cases", "out"):
        r.add_argument(x)
    r.add_argument("--layouts", default="t9_pinyin,pinyin_14jian,rime_ice")
    r.add_argument("--half", default="tune")
    r.add_argument("--engine", default="")
    r.add_argument("--template", default="tpl")
    r.add_argument("--procs", type=int, default=2)
    r.add_argument("--block", type=int, default=60)
    r.set_defaults(go=run)
    w = s.add_parser("show")
    w.add_argument("outs", nargs="+")
    w.add_argument("--list", type=int, default=15)
    w.set_defaults(go=show)
    a = p.parse_args()
    a.go(a)
