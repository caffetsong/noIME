#!/usr/bin/env python3
"""学了有没有变好：在本地引擎上教一遍，量四样（2026-12-19，待办 A124）。

学习门禁（scripts/learning_gate.py）原来只拦「带学习比新装差」。这里量的是另一半：
  学歪了回得来   同一组按键把第二个词连选 1 / 10 / 30 / 100 次，再反过来选原来的首选，几次回到第一
  选错一次       选错一次首选变不变
  常用的顶不掉   首选连选 40 次以后，选别的 2 次，首选变不变
  连着打         在一个输入框里连着打（每次上屏的词留在光标前）：选偏 30 次、选回来以后再选错一次，反选一次回不回来；
                 同样两个字后面把一个词动手选两次、或者整句教两句，整句打另一句对不对，别的字后面的句子变不变
  换一句也对     （给了句子集才量）同一处错在几句话里各纠正一次，没教过的句子对了多少；
                 对照句（同音对手本来对的）和普通句被带坏多少；直接上屏一遍后普通句变了多少

用法（引擎和探针按 host_replay/README.md 编好；每种键盘给一份部署好的用户目录模板，只读，每个情形复制一份用）：
  python tools/ime_lab/learning_effect.py run --lib LIB --classes CP --out OUT \
      --user 26键=DIR --user 14键=DIR --user 九键=DIR [--set SET.json --cases CASES.jsonl] [--jobs 3]
  -> OUT/effect.json，交给 learning_gate.py score --effect
  python tools/ime_lab/learning_effect.py summarize OUT   # 只重新汇总

句子集不进仓库（来自评测语料）：SET.json = {"groups": [{"teach": [[id, 起, 止]...], "hold": [...], "counter": [...]}],
"guard": [id...]}，CASES.jsonl 每行 {"id", "text", "pinyin": [...]}。起止是那处同音词在句子里的字位置。
"""
from __future__ import annotations

import argparse
import collections
import concurrent.futures
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

# 每个读音：键 + 新装时排在后面的那个词（被「选偏」的词）。新装时它已经第一或者没列出来的读音自动跳过。
READINGS = [("shijie", "师姐"), ("yiyi", "异议"), ("quanli", "权力"), ("shiyan", "试验"), ("youyu", "忧郁"),
            ("baofu", "包袱"), ("gongshi", "共识"), ("jishi", "记事"), ("zige", "资格"), ("xingshi", "形势"),
            ("zhidu", "制度"), ("lianxi", "练习")]
PICKS = (1, 10, 30, 100)
MAX_BACK = 45           # 反选最多试这么多次
HABIT = (40, 2)         # 首选连选 40 次，再选别的 2 次
BOX_BACK = 10           # 连着打：选偏 30 次以后反选这么多次，再选错一次
BOX_SEEN = 12           # 光标前给引擎看的字数
# 连着打的句子：打完这两句（都以「这个」结尾；要真的打，光标前的字不是在这里打的不记，2026-12-23）时各把那个词选一次，再整句打第三句；别的字后面的一句作对照
# （应该还是原来的首选）。教的时候是在候选栏里动手选的词，不是照首选上屏（照首选上屏只算 0.1 次）。
PLACE_TEACH = (("tashuozhege", "他说这个"), ("nikanzhege", "你看这个"))
# 整句教：这两句整句打出来、把带那个词的一句选上屏（平板上就是这么教的），再量第三句。
PLACE_SENTENCES = (("niyouzhege", "你有这个"), ("tayouzhege", "他有这个"))
PLACE_SAME = ("womenmeiyouzhege", "我们没有这个")
PLACE_OTHER = ("dajiadoushuo", "大家都说")
_K14 = "qwQerEtyTuiUopOasAdfDghGjkJzxZcvCbnB"
LAYOUTS = {
    "26键": ("rime_ice", lambda s: s),
    "14键": ("pinyin_14jian", lambda s: "".join(c if _K14.find(c) < 0 else _K14[_K14.find(c) - _K14.find(c) % 3 + 2]
                                               for c in s)),
    "九键": ("t9_pinyin", lambda s: "".join("22233344455566677778889999"[ord(c) - 97] for c in s)),
}
RANK_WEIGHT = {1: 1.0, 2: 0.5, 3: 0.25, 4: 0.125}


def run_script(args, layout: str, tag: str, lines: list[str]) -> Path:
    """一个情形：复制一份用户目录，跑一遍脚本，返回输出文件。"""
    schema = LAYOUTS[layout][0]
    out = Path(args.out)
    script, result, user = out / f"{tag}.txt", out / f"{tag}.tsv", out / f"user-{tag}"
    script.write_text("\n".join(lines) + "\n", encoding="utf-8")
    shutil.rmtree(user, ignore_errors=True)
    shutil.copytree(args.user[layout], user)
    env = dict(os.environ, LD_LIBRARY_PATH=str(args.lib))
    done = subprocess.run(["java", "-Xmx1g", "-cp", args.classes, "LearnScriptProbe", str(args.lib), str(user), schema,
                           str(script), str(result)], env=env, capture_output=True, text=True)
    (out / f"{tag}.log").write_text(done.stdout + done.stderr, encoding="utf-8")
    shutil.rmtree(user, ignore_errors=True)
    if done.returncode != 0:
        raise SystemExit(f"{tag}: 探针退出 {done.returncode}，看 {out / (tag + '.log')}")
    return result


def rows(path: Path):
    for line in path.read_text(encoding="utf-8").splitlines():
        cells = line.split("\t")
        if cells and cells[0] in ("M", "T", "R", "F"):
            yield cells


def comeback_scripts(layout: str, scan: Path) -> dict[str, list[str]]:
    keys = LAYOUTS[layout][1]
    fresh = {}
    for c in rows(scan):
        if c[0] == "M" and c[1].startswith("scan."):
            fresh[c[1][5:]] = (c[5].split(" | ")[0], c[4])
    use = [(py, low, fresh[py][0]) for py, low in READINGS
           if py in fresh and fresh[py][0] != low and fresh[py][1] not in ("0", "1")]
    scripts = {}
    for n in PICKS:
        lines = []
        for py, low, first in use:
            k = keys(py)
            lines += [f"R\t{n}\t{k}\t{low}", f"M\tafter.{py}.0\t{k}\t{first}"]
            for i in range(1, MAX_BACK + 1):
                lines += [f"T\t{k}\t{first}", f"M\tback.{py}.{i}\t{k}\t{first}"]
        scripts[f"back{n}"] = lines
    lines = []
    for py, low, first in use:
        k = keys(py)
        lines += [f"R\t{HABIT[0]}\t{k}\t{first}", f"R\t{HABIT[1]}\t{k}\t{low}", f"M\thabit.{py}.0\t{k}\t{first}"]
    scripts["habit"] = lines
    return scripts


def place_scripts(layout: str, scan: Path) -> dict[str, list[str]]:
    """连着打：光标前的字跟着上屏的词走（真机上的输入框就是这样，2026-12-22 平板上九键在这里学歪了回不来）。"""
    keys = LAYOUTS[layout][1]
    fresh = {}
    for c in rows(scan):
        if c[0] == "M" and c[1].startswith("scan."):
            fresh[c[1][5:]] = (c[5].split(" | ")[0], c[4])
    use = [(py, low, fresh[py][0]) for py, low in READINGS
           if py in fresh and fresh[py][0] != low and fresh[py][1] not in ("0", "1")]
    lines = []
    for py, low, first in use:
        k, box = keys(py), ""

        def pick(word):
            nonlocal box
            lines.extend([f"C\t{box[-BOX_SEEN:]}", f"T\t{k}\t{word}"])
            box += word

        def measure(tag):
            lines.extend([f"C\t{box[-BOX_SEEN:]}", f"M\t{tag}.{py}\t{k}\t{first}"])

        for _ in range(30):
            pick(low)
        for _ in range(BOX_BACK):
            pick(first)
        measure("box.back")
        pick(low)
        pick(first)
        measure("box.again")
    scripts = {"box": lines}
    lines = []  # 另起一份用户目录：上面选过的次数不带过来
    for py, low, first in use:
        same = f"M\t%s.{py}\t{keys(PLACE_SAME[0] + py)}\t{PLACE_SAME[1]}{low}"
        other = f"M\t%s.{py}\t{keys(PLACE_OTHER[0] + py)}\t{PLACE_OTHER[1]}{first}"
        lines += ["C\t", same % "two.same0", "C\t", other % "two.other0"]
        for teach_py, teach in PLACE_TEACH:
            lines += ["C\t", f"T\t{keys(teach_py)}\t{teach}", f"C\t{teach}", f"T\t{keys(py)}\t{low}"]
        lines += ["C\t", same % "two.same2", "C\t", other % "two.other2"]
    scripts["two"] = lines
    lines = []
    for py, low, first in use:
        same = f"M\t%s.{py}\t{keys(PLACE_SAME[0] + py)}\t{PLACE_SAME[1]}{low}"
        other = f"M\t%s.{py}\t{keys(PLACE_OTHER[0] + py)}\t{PLACE_OTHER[1]}{first}"
        lines += ["C\t", same % "sent.same0", "C\t", other % "sent.other0"]
        for teach_py, teach in PLACE_SENTENCES:
            lines += ["C\t", f"T\t{keys(teach_py + py)}\t{teach}{low}"]
        lines += ["C\t", same % "sent.same2", "C\t", other % "sent.other2"]
    scripts["sent"] = lines
    return scripts


def summarize_place(out: Path, tag: str) -> dict:
    seen = collections.defaultdict(dict)
    for name in ("box", "two", "sent"):
        for c in rows(out / f"{tag}-{name}.tsv"):
            if c[0] == "M":
                test, stage, py = c[1].split(".")
                seen[f"{test}.{stage}"][py] = c[4] == "1"
    box, two = seen["box.back"], seen["two.same0"]
    return {
        "readings": len(box),
        # 选偏 30 次以后反选 BOX_BACK 次：回到第一的；再选错一次、反选一次：回到第一的
        "back": sum(box.values()), "againBack": sum(seen["box.again"].values()),
        # 同样两个字后面选两次：第三句对的（教之前 / 之后）；别的字后面那句还是原来首选的（教之前 / 之后）
        "sameBefore": sum(two.values()), "sameAfter": sum(seen["two.same2"].values()),
        "otherBefore": sum(seen["two.other0"].values()), "otherAfter": sum(seen["two.other2"].values()),
        "otherBroken": sum(1 for py, ok in seen["two.other0"].items() if ok and not seen["two.other2"].get(py)),
        # 整句教两句（同样两个字后面）：第三句对的（教之前 / 之后）；别的字后面那句被带坏的
        "sentenceBefore": sum(seen["sent.same0"].values()), "sentenceAfter": sum(seen["sent.same2"].values()),
        "sentenceOtherBroken": sum(1 for py, ok in seen["sent.other0"].items()
                                   if ok and not seen["sent.other2"].get(py)),
    }


def transfer_scripts(layout: str, group_set: dict, cases: dict, shards: int) -> dict[str, list[str]]:
    keys = LAYOUTS[layout][1]

    def k(case_id):
        return keys("".join(cases[case_id]["pinyin"]))

    scripts = {}
    for shard in range(shards):
        groups = [(gi, g) for gi, g in enumerate(group_set["groups"]) if gi % shards == shard]
        guard = group_set["guard"][shard::shards]
        lines = []

        def measure(stage, taught):
            # 量的是记下来的学习：这些句子互不相干，当作换了应用再打。刚打过的「他/她/它」只在同一段聊天里跟着走
            # （recent_pronoun.h，只在内存里），不清掉的话教完带「她」的句子，后面不相干的「他」句都算被带坏（2026-12-23）。
            lines.append("N\t1")
            for gi, g in groups:
                for kind, items in (("same", g["teach"][:taught]), ("hold", g["hold"]), ("counter", g["counter"])):
                    for case_id, _, _ in items:
                        lines.append(f"M\t{stage}.{kind}.{gi}.{case_id}\t{k(case_id)}\t{cases[case_id]['text']}")
            for case_id in guard:
                lines.append(f"M\t{stage}.guard.x.{case_id}\t{k(case_id)}\t{cases[case_id]['text']}")

        measure("k0", 0)
        for gi, g in groups:
            lines.append(f"T\t{k(g['teach'][0][0])}\t{cases[g['teach'][0][0]]['text']}")
        measure("k1", 1)
        for gi, g in groups:
            for case_id, _, _ in g["teach"][1:3]:
                lines.append(f"T\t{k(case_id)}\t{cases[case_id]['text']}")
        measure("k3", 3)
        scripts[f"xfer{shard}"] = lines
        # 直接上屏：普通句量一遍，每句照首选上屏一次，再量一遍。
        lines = [f"M\ta0.guard.x.{c}\t{k(c)}\t{cases[c]['text']}" for c in guard]
        # 每句当成单独一段聊天来上屏（2026-12-26）：这些句子互不相干，连着上屏时前一句的「它」带着后一句也出「它」
        # （recent_pronoun.h，本来就是给同一段聊天用的），照着上屏以后引擎记住的是这一整句，再量同一句就算「带坏」。
        # 实测只有这一整句变，换别的句子不变；这里量的是照引擎平常的首选上屏会不会把自己带歪。
        for c in guard:
            lines += ["N\t1", f"F\t{k(c)}"]
        lines.append("N\t1")  # 同上：量记下来的学习，不量刚打过的那个字
        lines += [f"M\ta1.guard.x.{c}\t{k(c)}\t{cases[c]['text']}" for c in guard]
        scripts[f"accept{shard}"] = lines
    return scripts


def summarize(out: Path, group_set: dict | None, cases: dict | None) -> dict:
    result = {"version": 1, "picks": list(PICKS), "maxBack": MAX_BACK, "layouts": {}}
    for layout in LAYOUTS:
        tag = {"26键": "26", "14键": "14", "九键": "9"}[layout]
        if not (out / f"{tag}-scan.tsv").exists():
            continue
        entry = {"comeback": {}}
        for n in PICKS:
            flipped, back = {}, {}
            for c in rows(out / f"{tag}-back{n}.tsv"):
                if c[0] != "M":
                    continue
                kind, py, i = c[1].split(".")
                if kind == "after":
                    flipped[py] = c[4] != "1"
                elif kind == "back" and py not in back and c[4] == "1":
                    back[py] = int(i)
            came = [back[py] for py in flipped if flipped[py] and py in back]
            entry["comeback"][str(n)] = {
                "readings": len(flipped), "flipped": sum(flipped.values()),
                "notBack": sum(1 for py in flipped if flipped[py] and py not in back),
                "min": min(came) if came else 0, "max": max(came) if came else 0}
        habit = [c[4] != "1" for c in rows(out / f"{tag}-habit.tsv") if c[0] == "M"]
        entry["habit"] = {"readings": len(habit), "flipped": sum(habit)}
        if all((out / f"{tag}-{name}.tsv").exists() for name in ("box", "two", "sent")):
            entry["place"] = summarize_place(out, tag)
        if group_set and (out / f"{tag}-xfer0.tsv").exists():
            entry.update(summarize_transfer(out, tag, group_set, cases))
        result["layouts"][layout] = entry
    return result


def summarize_transfer(out: Path, tag: str, group_set: dict, cases: dict) -> dict:
    count = collections.defaultdict(lambda: [0, 0])
    score = collections.defaultdict(lambda: [0.0, 0])
    first, moved = {}, collections.Counter()

    def before(case_id, start, width):
        text = cases[case_id]["text"]
        return ("^" * width + text[:start])[-width:]

    for path in sorted(out.glob(f"{tag}-xfer*.tsv")):
        for c in rows(path):
            if c[0] != "M":
                continue
            stage, kind, gi, case_id = c[1].split(".")
            ok = c[4] == "1"
            rank = int(c[4]) if c[4].isdigit() else 0
            names = [kind]
            if kind == "hold":
                g = group_set["groups"][int(gi)]
                start = next(x[1] for x in g["hold"] if x[0] == case_id)
                taught = g["teach"][:1 if stage == "k1" else 3]
                two = any(before(t[0], t[1], 2) == before(case_id, start, 2) for t in taught)
                one = any(before(t[0], t[1], 1) == before(case_id, start, 1) for t in taught)
                names.append("holdTwo" if two else "holdOne" if one else "holdNone")
            for name in names:
                count[(stage, name)][0] += ok
                count[(stage, name)][1] += 1
            score[(stage, kind)][0] += RANK_WEIGHT.get(rank, 0)
            score[(stage, kind)][1] += 1
            if stage == "k0":
                first[(kind, gi, case_id)] = ok
            elif kind in ("counter", "guard") and first.get((kind, gi, case_id)) != ok:
                moved[(stage, kind + ("Fixed" if ok else "Broken"))] += 1
    transfer = {}
    for stage in ("k0", "k1", "k3"):
        block = {name: count[(stage, name)] for name in ("same", "hold", "holdTwo", "holdOne", "holdNone", "counter",
                                                          "guard") if count[(stage, name)][1]}
        block["holdScore4"] = round(100 * score[(stage, "hold")][0] / max(1, score[(stage, "hold")][1]), 2)
        for name in ("counterBroken", "counterFixed", "guardBroken", "guardFixed"):
            block[name] = moved[(stage, name)]
        transfer[stage] = block
    was, broken, fixed = {}, 0, 0
    for path in sorted(out.glob(f"{tag}-accept*.tsv")):
        for c in rows(path):
            if c[0] != "M":
                continue
            stage, _, _, case_id = c[1].split(".")
            if stage == "a0":
                was[case_id] = c[4] == "1"
            elif was.get(case_id) != (c[4] == "1"):
                broken, fixed = broken + was[case_id], fixed + (not was[case_id])
    return {"transfer": transfer, "accept": {"sentences": len(was), "broken": broken, "fixed": fixed}}


def load_set(args):
    if not args.set:
        return None, None
    if not args.cases:
        raise SystemExit("--set 要和 --cases 一起给")
    group_set = json.loads(Path(args.set).read_text(encoding="utf-8"))
    cases = {}
    for line in Path(args.cases).read_text(encoding="utf-8").splitlines():
        row = json.loads(line)
        cases[row["id"]] = row
    return group_set, cases


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    run = sub.add_parser("run")
    run.add_argument("--lib", required=True, type=Path)
    run.add_argument("--classes", required=True, help="LearnScriptProbe 和 RimeEngine 的类路径")
    run.add_argument("--user", action="append", default=[], metavar="名字=部署好的用户目录")
    run.add_argument("--out", required=True, type=Path)
    run.add_argument("--set")
    run.add_argument("--cases")
    run.add_argument("--jobs", type=int, default=3)
    run.add_argument("--shards", type=int, default=4, help="句子集分几份跑，每份一个用户目录")
    again = sub.add_parser("summarize")
    again.add_argument("out", type=Path)
    again.add_argument("--set")
    again.add_argument("--cases")
    args = parser.parse_args(argv)
    group_set, cases = load_set(args)
    if args.command == "run":
        args.user = dict(item.split("=", 1) for item in args.user)
        unknown = set(args.user) - set(LAYOUTS)
        if unknown or not args.user:
            raise SystemExit(f"--user 的名字只能是 {' / '.join(LAYOUTS)}")
        args.out.mkdir(parents=True, exist_ok=True)
        short = {"26键": "26", "14键": "14", "九键": "9"}
        with concurrent.futures.ThreadPoolExecutor(max(1, args.jobs)) as pool:
            scans = {layout: pool.submit(run_script, args, layout, f"{short[layout]}-scan",
                                         [f"M\tscan.{py}\t{LAYOUTS[layout][1](py)}\t{low}" for py, low in READINGS])
                     for layout in args.user}
            jobs = []
            for layout, scan in scans.items():
                scripts = comeback_scripts(layout, scan.result())
                scripts.update(place_scripts(layout, scan.result()))
                if group_set:
                    scripts.update(transfer_scripts(layout, group_set, cases, args.shards))
                jobs += [pool.submit(run_script, args, layout, f"{short[layout]}-{name}", lines)
                         for name, lines in scripts.items()]
            for job in jobs:
                job.result()
    result = summarize(args.out, group_set, cases)
    (args.out / "effect.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    for layout, entry in result["layouts"].items():
        back = "；".join(f"选偏 {n} 次：{c['flipped']}/{c['readings']} 个读音翻了，反选 {c['min']}–{c['max']} 次回来"
                        + (f"，{c['notBack']} 个没回来" if c["notBack"] else "") for n, c in entry["comeback"].items())
        print(f"[学习效果] {layout}：{back}；常用的被顶掉 {entry['habit']['flipped']}/{entry['habit']['readings']}")
        if "place" in entry:
            at = entry["place"]
            print(f"  连着打：选偏 30 次后反选 {BOX_BACK} 次回来 {at['back']}/{at['readings']}；再选错一次、"
                  f"反选一次回来 {at['againBack']}/{at['readings']}；同样两个字后面选两次，另一句对 "
                  f"{at['sameBefore']} -> {at['sameAfter']}/{at['readings']}，别的字后面的句子坏 {at['otherBroken']}；"
                  f"整句教两句，第三句对 {at['sentenceBefore']} -> {at['sentenceAfter']}/{at['readings']}，"
                  f"别的字后面的句子坏 {at['sentenceOtherBroken']}")
        if "transfer" in entry:
            k3 = entry["transfer"]["k3"]
            print(f"  换一句（教 3 句后）：{k3['hold'][0]}/{k3['hold'][1]}，对照句坏 {k3['counterBroken']} 好 "
                  f"{k3['counterFixed']}，普通句坏 {k3['guardBroken']} 好 {k3['guardFixed']}；直接上屏一遍 "
                  f"{entry['accept']['sentences']} 句：坏 {entry['accept']['broken']} 好 {entry['accept']['fixed']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
