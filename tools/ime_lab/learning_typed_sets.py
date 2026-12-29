#!/usr/bin/env python3
"""一个词一个词打的两种学习评测脚本（2026-12-20，待办 A126/A127）：生成 LearnScriptProbe 的脚本，汇总它的输出。

人是一截一截上屏的（「没有」上屏，再打 yiyi），整句评测量不到这种打法。这里前文先当作已经上屏（C 行），词单独打。

  换句   split-gen SET.json CASES.jsonl 键盘 OUT目录        -> OUT/split0..3.txt（四份，各用一个用户目录）
         split-sum SET.json CASES.jsonl out*.tsv
         SET.json 同 learning_effect.py 的句子集。每组先量一遍（k0），教 1 处再量（k1），再教 2 处再量（k3）。
         same = 教过的那几处；hold = 没教过的（holdTwo / holdOne / holdNone：前两个字 / 前一个字教过 / 都没教过）；
         counter = 另一个词才对的地方，broken = 原来对、教完不对了。
  连着打 stream-gen CASES.jsonl 来源 句数 OUT前缀 [键盘]     -> OUT.txt（T 行，边打边学）和 OUT.m.txt（M 行，不学）
         stream-sum 名字=out.tsv ...                         第一个当对照：每份首选数、前 4 名加权分、比对照多对多错
         一个来源的句子按文档顺序、切成 1–5 个字的一截一截打，相当于一个人连着打这么多句。

键盘：26键 / 14键 / 九键（同 learning_effect.py）。CASES.jsonl 每行 {"id","src","doc","text","pinyin":[...]}，不进仓库。
跑法（一份脚本一个用户目录，目录从部署好的模板复制）：
  java -cp CLASSES LearnScriptProbe LIB USER_DIR SCHEMA 脚本 输出.tsv

2026-12-20 结果（云端，0ff900359 + 第 1 步 → 加第 2 步；62 组同音词，教 3 处后）：
  26 键 same 84 → 158 /186，hold 128 → 156 /273（holdTwo 22 → 36 /51），counter broken 61 → 17 /240
  14 键 same 72 → 166，hold 121 → 157（holdTwo 20 → 37），counter broken 42 → 14
"""
import collections
import importlib.util
import json
import random
import sys
from pathlib import Path

_spec = importlib.util.spec_from_file_location("learning_effect", Path(__file__).with_name("learning_effect.py"))
le = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(le)
SHARDS = 4
RANK_WEIGHT = {1: 1.0, 2: 0.5, 3: 0.25, 4: 0.125}


def load_cases(path):
    return {row["id"]: row for row in map(json.loads, open(path, encoding="utf-8"))}


def split_gen(set_path, cases_path, layout, out):
    groups_all = json.load(open(set_path, encoding="utf-8"))["groups"]
    cases = load_cases(cases_path)
    keys = le.LAYOUTS[layout][1]
    Path(out).mkdir(parents=True, exist_ok=True)
    for shard in range(SHARDS):
        groups = [(gi, g) for gi, g in enumerate(groups_all) if gi % SHARDS == shard]
        lines = []

        def item(cmd, label, cid, start, end):
            case = cases[cid]
            lines.append("C\t" + case["text"][:start] if start else "C\t")
            typed = keys("".join(case["pinyin"][start:end]))
            lines.append(f"{cmd}\t{label}\t{typed}\t{case['text'][start:end]}" if label else f"{cmd}\t{typed}\t{case['text'][start:end]}")

        def measure(stage, taught):
            for gi, g in groups:
                for kind, items in (("same", g["teach"][:taught]), ("hold", g["hold"]), ("counter", g["counter"])):
                    for cid, start, end in items:
                        item("M", f"{stage}.{kind}.{gi}.{cid}", cid, start, end)

        measure("k0", 0)
        for gi, g in groups:
            item("T", "", *g["teach"][0])
        measure("k1", 1)
        for gi, g in groups:
            for taught in g["teach"][1:3]:
                item("T", "", *taught)
        measure("k3", 3)
        Path(out, f"split{shard}.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")


def split_sum(set_path, cases_path, paths):
    groups = json.load(open(set_path, encoding="utf-8"))["groups"]
    cases = load_cases(cases_path)

    def before(cid, start, width):
        return ("^" * width + cases[cid]["text"][:start])[-width:]

    count = collections.defaultdict(lambda: [0, 0])
    first, moved = {}, collections.Counter()
    for path in paths:
        for line in open(path, encoding="utf-8"):
            c = line.rstrip("\n").split("\t")
            if c[0] != "M":
                continue
            stage, kind, gi, cid = c[1].split(".")
            ok = c[4] == "1"
            names = [kind]
            if kind == "hold":
                g = groups[int(gi)]
                start = next(x[1] for x in g["hold"] if x[0] == cid)
                taught = g["teach"][:1 if stage == "k1" else 3]
                two = any(before(t[0], t[1], 2) == before(cid, start, 2) for t in taught)
                one = any(before(t[0], t[1], 1) == before(cid, start, 1) for t in taught)
                names.append("holdTwo" if two else "holdOne" if one else "holdNone")
            for name in names:
                count[(stage, name)][0] += ok
                count[(stage, name)][1] += 1
            if stage == "k0":
                first[(kind, gi, cid)] = ok
            elif kind == "counter" and first.get((kind, gi, cid)) != ok:
                moved[(stage, "fixed" if ok else "broken")] += 1
    for stage in ("k0", "k1", "k3"):
        print(stage + ": " + " ".join(f"{n} {count[(stage, n)][0]}/{count[(stage, n)][1]}" for n in
                                      ("same", "hold", "holdTwo", "holdOne", "holdNone", "counter") if count[(stage, n)][1])
              + f" | counter broken {moved[(stage, 'broken')]} fixed {moved[(stage, 'fixed')]}")


def units(text, rng, cut):
    out, cur = [], ""
    for word in cut(text):
        if not cur:
            cur = word
        elif (len(cur) < 2 and rng.random() < 0.85) or (len(cur) + len(word) <= 4 and rng.random() < 0.5):
            cur += word
        else:
            out.append(cur)
            cur = word
    if cur:
        if out and len(cur) < 2 and len(out[-1]) + len(cur) <= 5 and rng.random() < 0.85:
            out[-1] += cur
        else:
            out.append(cur)
    return out


def stream_gen(cases_path, src, count, prefix, layout="26键"):
    try:
        import rjieba
        cut = rjieba.cut
    except ImportError:
        import jieba
        cut = jieba.lcut
    keys = le.LAYOUTS[layout][1]
    rows = [row for row in map(json.loads, open(cases_path, encoding="utf-8")) if row["src"] == src]
    order = {}
    for row in rows:
        order.setdefault(row["doc"], len(order))
    rows.sort(key=lambda row: order[row["doc"]])
    rng = random.Random(20261220)
    teach, measure, n = [], [], 0
    for row in rows[:count]:
        at = 0
        for unit in units(row["text"], rng, cut):
            typed = keys("".join(row["pinyin"][at:at + len(unit)]))
            left = "C\t" + row["text"][:at]
            teach += [left, f"T\t{typed}\t{unit}"]
            measure += [left, f"M\tu{n}\t{typed}\t{unit}"]
            at += len(unit)
            n += 1
    Path(prefix + ".txt").write_text("\n".join(teach) + "\n", encoding="utf-8")
    Path(prefix + ".m.txt").write_text("\n".join(measure) + "\n", encoding="utf-8")
    print(src, "句", min(count, len(rows)), "截", n)


def stream_sum(args):
    def load(path):
        rows = []
        for line in open(path, encoding="utf-8"):
            c = line.rstrip("\n").split("\t")
            if c[0] == "T" and len(c) >= 5:
                rows.append((c[1], c[2], int(c[4].split("=")[1])))
            elif c[0] == "M" and len(c) >= 5:
                rows.append((c[2], c[3], int(c[4]) if c[4].isdigit() else 0))
        return rows

    arms = {a.split("=")[0]: load(a.split("=", 1)[1]) for a in args}
    n = min(len(rows) for rows in arms.values())
    names = list(arms)
    base = arms[names[0]]
    for name in names:
        assert all(arms[name][i][:2] == base[i][:2] for i in range(n)), name
    print("截", n)
    for name in names:
        rows = arms[name][:n]
        first = sum(row[2] == 1 for row in rows)
        score = sum(RANK_WEIGHT.get(row[2], 0) for row in rows)
        line = f"{name:10s} 首选 {first} ({100 * first / n:.2f}%) 前4加权 {100 * score / n:.2f} 没列出 {sum(row[2] == 0 for row in rows)}"
        if name != names[0]:
            won = sum(1 for i in range(n) if base[i][2] != 1 and rows[i][2] == 1)
            lost = sum(1 for i in range(n) if base[i][2] == 1 and rows[i][2] != 1)
            line += f" | 比 {names[0]} 多对 {won} 多错 {lost}"
        print(line)


def main():
    cmd, args = sys.argv[1], sys.argv[2:]
    if cmd == "split-gen":
        split_gen(*args)
    elif cmd == "split-sum":
        split_sum(args[0], args[1], args[2:])
    elif cmd == "stream-gen":
        stream_gen(args[0], args[1], int(args[2]), args[3], *args[4:])
    elif cmd == "stream-sum":
        stream_sum(args)
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
