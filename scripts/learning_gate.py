"""学习门禁：带真实学习记录回放，首选不能比新装差。

2026-12-14 P0「学了以后越打越差」：以前所有评测都用空的学习记录，学习把整句带偏（26 键 650 句首选 544 → 507）
一直没人看见。这个门禁把「带学习 ≥ 新装」变成发版前必须有的回执。

两步，分开跑：

1. score（Linux 本地引擎，见 tools/ime_lab/host_replay/README.md）：同一份语料、同一个引擎，每种布局各回放两遍
   （空学习记录、真实学习记录），把两份 ChatReplay 输出交给本脚本打分，写回执 scripts/learning_gate_receipt.json：

     python scripts/learning_gate.py score --corpus corpus.json --user-dict-sha <学习记录的 sha256> \
         --layout 26键=fresh26.jsonl,learned26.jsonl --layout 14键=fresh14.jsonl,learned14.jsonl \
         --layout 九键=fresh9.jsonl,learned9.jsonl \
         --seed-dict seed.userdb.txt --seed 26键=seedfresh26.jsonl,seeded26.jsonl \
         --seed 14键=seedfresh14.jsonl,seeded14.jsonl --seed 九键=seedfresh9.jsonl,seeded9.jsonl \
         --effect effect.json

   学习记录是私人数据：只在回放时读，回执里只记它的 sha256 和汇总数字，丢掉的句子只记公开语料里的原句。

   --seed 是第二种回放（2026-12-15 起必须有）：预置用户词库（tools/ime_lab/make_user_dict_seed.py --seed 20261009
   生成，随机选的词和次数，不含任何人的数据），语料用 tools/ime_lab/fixtures/daily_chat_20261003.json，
   ChatReplay --modes continuous，每种布局各回放两遍（空学习记录、预置词库）。真实学习记录里常用字自己也被选过很多次，
   看不出「选过一两次的词压过常用词」；预置词库里常用字一次都没选过，正好查这个。九键第一版学习补丁就是这样漏过去的：
   选过两次的「照」压过了「小」（9426），PC 的引擎门禁带预置词库回放才发现。

2. check（任何系统，p0_gate.py 的 learning 一步调它）：回执必须存在、通过、三种布局都在，而且回执记下的引擎指纹
   和现在的源码一致。排序相关的源码或方案配置一改，指纹就变，必须重新回放。

通过条件（每种布局）：带学习的首选句数 ≥ 新装 − ALLOWED_LOST，前 4 名加权分 ≥ 新装 − ALLOWED_SCORE。
留这点余量是因为单字同音会跟着本人的习惯走，那不是学坏。
预置词库回放：每打完一个音节和每句停稳时，新装首选对、带预置词库首选不对的地方，顶上来的首选如果是预置词库里
选过不超过 FEW_PICKS 次的词，就不过（选过几次的词不该顶掉常用词）。被选过更多次的词顶掉的只记数，不拦。

3. 学了有没有变好（2026-12-20 起必须有，--effect）：上面两种回放只拦「学了变差」。学歪了回不回得来、选错一次
   首选变不变、常用的会不会被几次选择顶掉，由 tools/ime_lab/learning_effect.py 在同一个引擎上教一遍量出来，
   它写的 effect.json 交给 score --effect，数字记进回执。每种布局：把第二个词连选 30 次以后，反选原来的首选不超过
   EFFECT_BACK_MAX["30"] 次要回到第一（100 次同理）；选错一次，首选变了的读音不超过 EFFECT_ONE_PICK_FLIPS 个；
   首选连选 40 次以后选别的 2 次，首选一个都不能变。给了句子集时「换一句也对」的数字一并记下，对照句、普通句、
   直接上屏一遍以后的普通句，被带坏的不能比修好的多出 EFFECT_BROKEN_MARGIN 句以上。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys
from pathlib import Path

RECEIPT = "scripts/learning_gate_receipt.json"
GATE_VERSION = 3
REQUIRED_LAYOUTS = ("26键", "14键", "九键")
ALLOWED_LOST = 3        # 句
ALLOWED_SCORE = 0.5     # 前 4 名加权分（百分制）
RANK_WEIGHT = {1: 1.0, 2: 0.5, 3: 0.25, 4: 0.125}
FEW_PICKS = 3           # 预置词库回放：选过这么多次以内的词不许顶掉新装打对的首选
SEED_MIN_EVENTS = 200   # 预置词库回放至少要比这么多处
EFFECT_BACK_MAX = {"30": 16, "100": 20}   # 选偏这么多次以后，反选不超过这么多次要回到第一
EFFECT_ONE_PICK_FLIPS = 1                 # 选错一次，首选变了的读音最多这么多个
EFFECT_MIN_READINGS = 8                   # 每种布局至少量这么多个读音
EFFECT_BROKEN_MARGIN = 2                  # 换一句：被带坏的最多比修好的多这么多句

# 决定「学过的词怎么排」的源码和配置：改了任何一个，旧回执作废。
FINGERPRINT_GLOBS = (
    "app/src/main/jni/cmake/RimeDictionary.patch",
    "app/src/main/jni/cyime_rime/*.cc",
    "app/src/main/jni/cyime_rime/*.h",
    "app/src/main/jni/librime-t9/src/learned_*.h",
    "app/src/main/jni/librime-t9/src/menu_likelihood.h",
    "app/src/main/jni/librime_jni/candidate_policy.cc",
    "app/build-logic/tasks-chinese.gradle.kts",
    "app/src/main/assets/rime_chinese/*.schema.yaml",
)


class GateError(Exception):
    pass


def fingerprint(root: Path) -> str:
    digest = hashlib.sha256()
    files = sorted({p for pattern in FINGERPRINT_GLOBS for p in root.glob(pattern) if p.is_file()})
    if not files:
        raise GateError("找不到引擎源码，指纹算不出来")
    for path in files:
        digest.update(path.relative_to(root).as_posix().encode("utf-8") + b"\0")
        digest.update(path.read_bytes().replace(b"\r\n", b"\n") + b"\0")  # Windows 检出的换行不算改动
    return digest.hexdigest()


def load_ranks(path: Path) -> dict[str, int]:
    """每句停稳后的目标名次（ChatReplay 的 clause_settled 行）；不在候选里记 99。"""
    ranks = {}
    with path.open(encoding="utf-8") as stream:
        for line in stream:
            row = json.loads(line)
            if row.get("stage") != "clause_settled":
                continue
            rank = row.get("target_prefix_rank")
            ranks[row["id"]] = rank if isinstance(rank, int) and rank > 0 else 99
    return ranks


def score_layout(cases: dict[str, dict], fresh: dict[str, int], learned: dict[str, int]) -> dict:
    missing = [i for i in cases if i not in fresh or i not in learned]
    if missing:
        raise GateError(f"{len(missing)} 句没回放完（如 {missing[0]}），不能打分")

    def summary(ranks):
        return {"first": sum(ranks[i] == 1 for i in cases),
                "score4": round(100.0 * sum(RANK_WEIGHT.get(ranks[i], 0.0) for i in cases) / len(cases), 2)}

    lost = [cases[i]["text"] for i in cases if fresh[i] == 1 and learned[i] != 1]
    won = [cases[i]["text"] for i in cases if fresh[i] != 1 and learned[i] == 1]
    f, l = summary(fresh), summary(learned)
    passed = l["first"] >= f["first"] - ALLOWED_LOST and l["score4"] >= f["score4"] - ALLOWED_SCORE
    return {"sentences": len(cases), "fresh": f, "learned": l, "lost": lost, "won": won, "passed": passed}


def load_seed_picks(path: Path) -> dict[str, int]:
    """预置用户词库（Rime 导出的文本：编码、词、c=次数 …）里每个词被选过几次。"""
    picks: dict[str, int] = {}
    with path.open(encoding="utf-8") as stream:
        for line in stream:
            parts = line.rstrip("\n").split("\t")
            if line.startswith("#") or len(parts) < 3:
                continue
            for field in parts[2].split():
                if field.startswith("c="):
                    picks[parts[1]] = max(picks.get(parts[1], 0), int(field[2:]))
    if not picks:
        raise GateError(f"预置用户词库 {path.name} 里没有词")
    return picks


def load_first_choices(path: Path) -> dict[tuple, tuple]:
    """每打完一个音节（key_immediate 且 syllable_boundary）和每句停稳时：(目标名次, 要打的字, 首选)。"""
    events = {}
    with path.open(encoding="utf-8") as stream:
        for line in stream:
            row = json.loads(line)
            stage = row.get("stage")
            if stage != "clause_settled" and not (stage == "key_immediate" and row.get("syllable_boundary")):
                continue
            rank = row.get("target_prefix_rank")
            rows = row.get("rows") or []
            first = rows[0].get("text", "") if isinstance(rows, list) and rows else ""
            events[(row["id"], stage, row.get("sent_keys", ""))] = (
                rank if isinstance(rank, int) and rank > 0 else 99, row.get("expected_prefix", ""), first)
    return events


def score_seed(fresh: dict[tuple, tuple], seeded: dict[tuple, tuple], picks: dict[str, int]) -> dict:
    missing = [key for key in fresh if key not in seeded]
    if missing or len(fresh) < SEED_MIN_EVENTS:
        raise GateError(f"预置词库回放没跑完或太少（新装 {len(fresh)} 处，带词库缺 {len(missing)} 处），不能打分")
    lost: dict[str, int] = {}
    few: dict[str, int] = {}
    for key, (rank, wanted, _) in fresh.items():
        seeded_rank, _, first = seeded[key]
        if rank != 1 or seeded_rank == 1:
            continue
        count = picks.get(first)
        label = f"{wanted}→{first}（{'选过 %d 次' % count if count is not None else '不是预置词库里的词'}）"
        lost[label] = lost.get(label, 0) + 1
        if count is not None and count <= FEW_PICKS:
            few[label] = few.get(label, 0) + 1
    won = sum(1 for key, (rank, _, _) in fresh.items() if rank != 1 and seeded[key][0] == 1)
    return {"events": len(fresh), "lost": sum(lost.values()), "won": won, "lostTo": lost, "lostToFewPicks": few,
            "passed": not few}


def effect_problems(name: str, effect: dict | None) -> list[str]:
    """学习效果（learning_effect.py 的一种布局）哪里不过；空表 = 过。"""
    if not effect:
        return [f"{name} 没有学习效果的数字（learning_effect.py run，再 score --effect）"]
    problems = []
    for picks, most in EFFECT_BACK_MAX.items():
        back = effect.get("comeback", {}).get(picks)
        if not back or back["readings"] < EFFECT_MIN_READINGS:
            problems.append(f"{name} 选偏 {picks} 次的情形没量够 {EFFECT_MIN_READINGS} 个读音")
        elif back["notBack"] or back["max"] > most:
            problems.append(f"{name} 选偏 {picks} 次以后学歪了回不来：反选最多 {back['max']} 次"
                            + (f"，{back['notBack']} 个读音一直没回来" if back["notBack"] else "") + f"（上限 {most} 次）")
    once = effect.get("comeback", {}).get("1")
    if not once or once["flipped"] > EFFECT_ONE_PICK_FLIPS:
        problems.append(f"{name} 选错一次，{once['flipped'] if once else '?'} 个读音的首选就变了")
    habit = effect.get("habit")
    if not habit or habit["readings"] < EFFECT_MIN_READINGS or habit["flipped"]:
        problems.append(f"{name} 常用的词被两次选择顶掉了 {habit['flipped'] if habit else '?'} 个")
    if "transfer" in effect:
        k3 = effect["transfer"]["k3"]
        for kind, label in (("counter", "对照句"), ("guard", "普通句")):
            if k3[kind + "Broken"] > k3[kind + "Fixed"] + EFFECT_BROKEN_MARGIN:
                problems.append(f"{name} 教 3 句后{label}被带坏 {k3[kind + 'Broken']} 句、修好 {k3[kind + 'Fixed']} 句")
        accept = effect["accept"]
        if accept["broken"] > accept["fixed"] + EFFECT_BROKEN_MARGIN:
            problems.append(f"{name} 直接上屏一遍后普通句被带坏 {accept['broken']} 句、修好 {accept['fixed']} 句")
    return problems


def score(root: Path, corpus: Path, layouts: dict[str, tuple[Path, Path]], user_dict_sha: str, out: Path,
          seeds: dict[str, tuple[Path, Path]] | None = None, seed_dict: Path | None = None,
          effect: Path | None = None) -> dict:
    cases = {c["id"]: c for c in json.loads(corpus.read_text(encoding="utf-8"))["cases"]}
    if len(cases) < 200:
        raise GateError(f"语料只有 {len(cases)} 句，至少 200 句才算数")
    if not user_dict_sha or len(user_dict_sha) != 64:
        raise GateError("要给学习记录的 sha256（--user-dict-sha），回执靠它说明用的是哪份真实记录")
    if not seeds or not seed_dict:
        raise GateError("要有预置词库回放（--seed-dict 和每种布局的 --seed），见本文件开头")
    if not effect:
        raise GateError("要有学习效果的数字（--effect，tools/ime_lab/learning_effect.py 写的 effect.json），见本文件开头")
    effects = json.loads(effect.read_text(encoding="utf-8")).get("layouts", {})
    results = {name: score_layout(cases, load_ranks(fresh), load_ranks(learned))
               for name, (fresh, learned) in layouts.items()}
    picks = load_seed_picks(seed_dict)
    for name, (fresh, seeded) in seeds.items():
        if name in results:
            results[name]["seed"] = score_seed(load_first_choices(fresh), load_first_choices(seeded), picks)
            results[name]["passed"] = results[name]["passed"] and results[name]["seed"]["passed"]
    for name in results:
        results[name]["effect"] = effects.get(name)
        results[name]["effectProblems"] = effect_problems(name, effects.get(name))
        results[name]["passed"] = results[name]["passed"] and not results[name]["effectProblems"]
    absent = [name for name in REQUIRED_LAYOUTS if name not in results or "seed" not in results[name]]
    receipt = {"gateVersion": GATE_VERSION, "fingerprint": fingerprint(root),
               "corpusSha256": hashlib.sha256(corpus.read_bytes()).hexdigest(), "userDictSha256": user_dict_sha,
               "seedDictSha256": hashlib.sha256(seed_dict.read_bytes()).hexdigest(),
               "allowedLost": ALLOWED_LOST, "allowedScore": ALLOWED_SCORE, "fewPicks": FEW_PICKS, "layouts": results,
               "passed": not absent and all(r["passed"] for r in results.values())}
    out.write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if absent:
        raise GateError("缺布局：" + "、".join(absent))
    return receipt


def check(root: Path) -> dict:
    path = root / RECEIPT
    if not path.is_file():
        raise GateError(f"没有学习回放回执（{RECEIPT}）：带真实学习记录回放后用 learning_gate.py score 生成")
    receipt = json.loads(path.read_text(encoding="utf-8"))
    if receipt.get("gateVersion") != GATE_VERSION:
        raise GateError("学习回放回执是旧版门禁出的，重新回放")
    if receipt.get("fingerprint") != fingerprint(root):
        raise GateError("排序相关的源码或方案配置在上次学习回放之后改过：带真实学习记录重新回放，更新回执")
    layouts = receipt.get("layouts", {})
    absent = [name for name in REQUIRED_LAYOUTS if name not in layouts]
    if absent:
        raise GateError("学习回放回执缺布局：" + "、".join(absent))
    for name, r in layouts.items():
        if r["learned"]["first"] < r["fresh"]["first"] - ALLOWED_LOST:
            raise GateError(f"{name} 带学习首选 {r['learned']['first']} 句，新装 {r['fresh']['first']} 句：学习把打字带差了")
        if r["learned"]["score4"] < r["fresh"]["score4"] - ALLOWED_SCORE:
            raise GateError(f"{name} 带学习前 4 名加权分 {r['learned']['score4']}，新装 {r['fresh']['score4']}")
        seed = r.get("seed")
        if not seed:
            raise GateError(f"学习回放回执缺 {name} 的预置词库回放")
        if seed["lostToFewPicks"]:
            raise GateError(f"{name} 预置词库回放：选过不超过 {FEW_PICKS} 次的词顶掉了新装打对的首选，"
                            + "、".join(seed["lostToFewPicks"]))
        problems = effect_problems(name, r.get("effect"))
        if problems:
            raise GateError("；".join(problems))
    if receipt.get("passed") is not True:
        raise GateError("学习回放回执没过")
    return receipt


def describe(receipt: dict) -> str:
    return "；".join(f"{name} 新装 {r['fresh']['first']} 带学习 {r['learned']['first']}/{r['sentences']}"
                    + (f"，预置词库顶掉首选 {r['seed']['lost']} 处（其中只选过几次的词 "
                       f"{sum(r['seed']['lostToFewPicks'].values())} 处）" if r.get("seed") else "")
                    + (f"，选偏 30 次反选最多 {r['effect']['comeback']['30']['max']} 次回来" if r.get("effect") else "")
                    for name, r in receipt["layouts"].items())


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parent.parent)
    sub = parser.add_subparsers(dest="command", required=True)
    s = sub.add_parser("score")
    s.add_argument("--corpus", type=Path, required=True)
    s.add_argument("--layout", action="append", default=[], metavar="名字=新装.jsonl,带学习.jsonl")
    s.add_argument("--user-dict-sha", required=True)
    s.add_argument("--seed", action="append", default=[], metavar="名字=新装.jsonl,带预置词库.jsonl")
    s.add_argument("--seed-dict", type=Path)
    s.add_argument("--effect", type=Path, help="tools/ime_lab/learning_effect.py 写的 effect.json")
    s.add_argument("--out", type=Path)
    sub.add_parser("check")
    sub.add_parser("fingerprint")
    args = parser.parse_args(argv)
    try:
        if args.command == "fingerprint":
            print(fingerprint(args.root))
            return 0
        if args.command == "score":
            layouts, seeds = {}, {}
            for option, items, pairs in (("--layout", args.layout, layouts), ("--seed", args.seed, seeds)):
                for item in items:
                    name, _, files = item.partition("=")
                    fresh, _, learned = files.partition(",")
                    if not name or not fresh or not learned:
                        raise GateError(f"{option} 写法不对：{item}")
                    pairs[name] = (Path(fresh), Path(learned))
            receipt = score(args.root, args.corpus, layouts, args.user_dict_sha, args.out or args.root / RECEIPT,
                            seeds, args.seed_dict, args.effect)
        else:
            receipt = check(args.root)
    except GateError as exc:
        print(f"[学习门禁] 没过：{exc}", file=sys.stderr)
        return 1
    print(f"[学习门禁] {'通过' if receipt['passed'] else '没过'}：{describe(receipt)}")
    return 0 if receipt["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
