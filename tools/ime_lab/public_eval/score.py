"""Summarize SentenceEvalProbe output, or compare two runs case by case.

    python3 -I score.py summary KEYS.tsv OUT.tsv [OUT2.tsv ...]        (shards of one run may be given together)
    python3 -I score.py compare KEYS.tsv BASE.tsv[,BASE2...] NEW.tsv[,NEW2...] [--list N]

Per layout: cases, first candidate right (after the pause), the same right after the last key,
in the first 5, and the rank-weighted score 1/0.5/0.25/0.125 for ranks 1-4 (rank_score.py's
default, 0-100); how long the pause took, and a key (each sentence's mean). compare adds paired changes: cases that became right, that became wrong,
and an exact sign-test p for the two.
Where a sentence comes several times, with other text before it, the line below counts each sentence once: go by that one.
"宽" counts a first candidate that differs from the target only in 他/她/它/祂 as right: the keys cannot tell
them apart and every keyboard puts 他 first, so strict top-1 understates every layout alike.
"""
import math
import sys
from collections import defaultdict

NAMES = {"t9_pinyin": "九键", "pinyin_14jian": "14 键", "rime_ice": "26 键全拼", "double_pinyin_flypy": "小鹤双拼", "double_pinyin_flypy_14jian": "14 键小鹤双拼",
         "eval_layout": "自建 18 键全拼", "eval_layout_flypy": "自建 18 键小鹤双拼", "eval_semicolon": "小鹤双拼，ing 在分号上"}


def load(paths):
    rows = {}
    for path in paths:
        for line in open(path, encoding="utf-8"):
            f = line.rstrip("\n").split("\t")
            if len(f) >= 9:
                rows[(f[0], f[1])] = dict(keys=f[2], now=int(f[3]), rank=int(f[4]), first=f[5], top=f[6],
                                          type_us=int(f[7]), wait_us=int(f[8]))
    return rows


SAME = str.maketrans("她它祂", "他他他")


def loose(text):
    return text.translate(SAME)


def weight(rank):
    return 0.5 ** (rank - 1) if 1 <= rank <= 4 else 0.0


def summary(rows, text):
    by = defaultdict(list)
    for (schema, cid), r in rows.items():
        r["loose1"] = r["rank"] == 1 or loose(r["first"]) == loose(text.get(cid, ""))
        by[schema].append(r)
    out = []
    for schema in NAMES:
        rs = by.get(schema)
        if not rs:
            continue
        n = len(rs)
        waits = sorted(r["wait_us"] for r in rs)
        keys = sorted(r["type_us"] / max(1, len(r["keys"])) for r in rs)
        out.append(dict(schema=schema, n=n, top1=sum(r["rank"] == 1 for r in rs), loose1=sum(r["loose1"] for r in rs), now1=sum(r["now"] == 1 for r in rs),
                        top5=sum(1 <= r["rank"] <= 5 for r in rs), score=100 * sum(weight(r["rank"]) for r in rs) / n,
                        wait_p50_ms=waits[n // 2] / 1000, wait_p95_ms=waits[int(0.95 * (n - 1))] / 1000,
                        key_p50_ms=keys[n // 2] / 1000, key_p95_ms=keys[int(0.95 * (n - 1))] / 1000))
    return out


def sign_p(better, worse):
    n = better + worse
    if n == 0:
        return 1.0
    k = min(better, worse)
    return min(1.0, 2 * sum(math.comb(n, i) for i in range(k + 1)) / 2 ** n)


def main():
    cmd, keys = sys.argv[1], sys.argv[2]
    text = {l.split("\t")[0]: l.split("\t")[1] for l in open(keys, encoding="utf-8")}
    group = {l.split("\t")[0]: l.rstrip("\n").split("\t")[4] for l in open(keys, encoding="utf-8")}
    if cmd == "summary":
        for s in summary(load(sys.argv[3:]), text):
            print(f"{NAMES[s['schema']]}\t{s['n']} 句\t首选对 {s['top1']}（{100 * s['top1'] / s['n']:.1f}%）\t"
                  f"宽 {s['loose1']}（{100 * s['loose1'] / s['n']:.1f}%）\t"
                  f"不停顿 {s['now1']}\t前 5 {s['top5']}\t加权 {s['score']:.1f}\t等待 中位 {s['wait_p50_ms']:.0f} p95 {s['wait_p95_ms']:.0f} ms\t"
                  f"每键 中位 {s['key_p50_ms']:.1f} p95 {s['key_p95_ms']:.1f} ms")
        return
    base, new = load(sys.argv[3].split(",")), load(sys.argv[4].split(","))
    show = int(sys.argv[sys.argv.index("--list") + 1]) if "--list" in sys.argv else 0
    for schema in NAMES:
        keys_ = sorted(k for k in base if k[0] == schema and k in new)
        if not keys_:
            continue
        up = [k for k in keys_ if base[k]["rank"] != 1 and new[k]["rank"] == 1]
        down = [k for k in keys_ if base[k]["rank"] == 1 and new[k]["rank"] != 1]
        b = sum(base[k]["rank"] == 1 for k in keys_)
        w0 = 100 * sum(weight(base[k]["rank"]) for k in keys_) / len(keys_)
        w1 = 100 * sum(weight(new[k]["rank"]) for k in keys_) / len(keys_)
        print(f"{NAMES[schema]}\t{len(keys_)} 句\t首选对 {b} → {b + len(up) - len(down)}\t变对 {len(up)}\t变错 {len(down)}\t"
              f"p={sign_p(len(up), len(down)):.3g}\t加权 {w0:.1f} → {w1:.1f}")
        # build_middle_set.py: kinds of cases, not lengths.
        for kind in ("any", "gap", "start"):
            some = [k for k in keys_ if group.get(k[1]) == kind]
            if some:
                before, after = sum(base[k]["rank"] == 1 for k in some), sum(new[k]["rank"] == 1 for k in some)
                print(f"  {kind}\t{len(some)}\t首选对 {before}（{100 * before / len(some):.1f}%） → {after}（{100 * after / len(some):.1f}%）")
        # The same words after another context are not another sentence (context-cases.tsv: 推荐您去 288 times): each counts once.
        texts = defaultdict(list)
        for k in keys_:
            texts[text.get(k[1], k[1])].append((base[k]["rank"] == 1, new[k]["rank"] == 1))
        if len(texts) < len(keys_):
            shares = [(sum(x for x, _ in v) / len(v), sum(y for _, y in v) / len(v)) for v in texts.values()]
            more, less = sum(y > x for x, y in shares), sum(y < x for x, y in shares)
            print(f"  不同的句子 {len(shares)}\t首选对 {100 * sum(x for x, _ in shares) / len(shares):.2f}% → "
                  f"{100 * sum(y for _, y in shares) / len(shares):.2f}%\t变好 {more}\t变差 {less}\tp={sign_p(more, less):.3g}")
        for k in down[:show]:
            print(f"  变错 {k[1]} {text.get(k[1], '')}: {base[k]['first']} → {new[k]['first']}（{new[k]['rank']}）")


if __name__ == "__main__":
    main()
