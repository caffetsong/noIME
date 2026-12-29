"""What the pause refinement chose among: where the right sentences are lost, and what other weights would choose.

    python3 -I pool.py KEYS.tsv OUT.tsv[,OUT2...] POOL.tsv[,POOL2...]

POOL rows come from sentence_dump.h (POOL=1 run.sh): keys, number, word model score, ln P(end), sentence model score, text, words.
The choice is the engine's: the word model's first sentence stays unless another one's (word model + end + weight * sentence model)
passes it by the margin. Offline numbers rank ideas; the engine run decides.
"""
import sys
from collections import Counter, defaultdict

NAMES = {"t9_pinyin": "九键", "pinyin_14jian": "14 键", "rime_ice": "26 键全拼", "double_pinyin_flypy": "小鹤双拼"}


def choose(rows, weight, margin, end):
    """Index of the sentence chosen. The first by word model + end is the one to beat."""
    scores = [r[0] + end * r[1] for r in rows]
    first = max(range(len(rows)), key=lambda i: (scores[i], -i))
    best, winner = margin, first
    for i, r in enumerate(rows):
        gain = scores[i] - scores[first] + weight * (r[2] - rows[first][2])
        if i != first and gain > best:
            best, winner = gain, i
    return winner


def main():
    text = {}
    for line in open(sys.argv[1], encoding="utf-8"):
        f = line.rstrip("\n").split("\t")
        if len(f) > 1:
            text[f[0]] = f[1]
    pools = defaultdict(list)
    for path in sys.argv[3].split(","):
        for line in open(path, encoding="utf-8", errors="replace"):
            f = line.rstrip("\n").split("\t")
            if len(f) != 7:
                continue
            if f[1] == "0":  # the same keys refined again: the last time counts
                pools[f[0]] = []
            pools[f[0]].append((float(f[2]), float(f[3]), float(f[4]), f[5], f[6]))
    by = defaultdict(list)
    for path in sys.argv[2].split(","):
        for line in open(path, encoding="utf-8"):
            f = line.rstrip("\n").split("\t")
            if len(f) >= 9:
                by[f[0]].append((f[1], f[2], int(f[4]), f[5]))
    for schema, cases in by.items():
        have = [(text[i], pools[k], rank, first) for i, k, rank, first in cases if k in pools]
        no_pool = [(rank == 1) for i, k, rank, first in cases if k not in pools]
        n = len(cases)
        inside = [c for c in have if any(r[3] == c[0] for r in c[1])]
        print(f"[{NAMES.get(schema, schema)}] {n} 句；停顿时有整句可挑的 {len(have)}，没有的 {len(no_pool)}（其中首选对 {sum(no_pool)}）")
        print(f"  正确答案在里面 {len(inside)}（{100 * len(inside) / n:.1f}%）；引擎首选对 {sum(c[2] == 1 for c in have) + sum(no_pool)}（{100 * (sum(c[2] == 1 for c in have) + sum(no_pool)) / n:.1f}%）")
        places = Counter(next(j for j, r in enumerate(c[1]) if r[3] == c[0]) for c in inside)
        total, line = 0, []
        for cut in (1, 2, 4, 8, 12, 16, 24, 32, 64):
            line.append(f"前{cut} {sum(v for k, v in places.items() if k < cut)}")
        print("  按词组模型的名次：" + "  ".join(line))
        # Of the sentences lost before the choice: would the right one have scored above the last one kept?
        rows = []
        for end in (0, 0.5, 1):
            for weight in (1.0, 1.5, 2.05, 3, 4, 6):
                for margin in (0, 0.5, 1.0, 1.7, 2.5):
                    right = sum(c[1][choose(c[1], weight, margin, end)][3] == c[0] for c in have)
                    rows.append((right, end, weight, margin))
        now = {(e, w, m): r for r, e, w, m in rows}
        for end in (0, 0.5, 1):
            print(f"  句尾权重 {end}（行：重排权重；列：门槛 0 / 0.5 / 1 / 1.7 / 2.5）")
            for weight in (1.0, 1.5, 2.05, 3, 4, 6):
                print(f"    {weight:<5}" + "".join(f"{now[(end, weight, m)] + sum(no_pool):7d}" for m in (0, 0.5, 1.0, 1.7, 2.5)))
        # Characters most often confused in the wrong first choices of equal length.
        pairs = Counter()
        lengths = Counter()
        for c in have:
            if c[2] == 1:
                continue
            lengths["同长" if len(c[0]) == len(c[3]) else "不同长"] += 1
            if len(c[0]) == len(c[3]):
                for a, b in zip(c[0], c[3]):
                    if a != b:
                        pairs[a + "→" + b] += 1
        print("  首选错：", dict(lengths), "  ".join(f"{k} {v}" for k, v in pairs.most_common(40)))
        outside = [c for c in have if all(r[3] != c[0] for r in c[1])][:40]
        print("  正确答案没进去的例子：")
        for want, rows_, rank, first in outside:
            print(f"    {want}  首选 {first}  词组模型第一 {rows_[0][4]} {rows_[0][0]:.1f}，最后 {rows_[-1][0]:.1f}（{len(rows_)} 句）")


if __name__ == "__main__":
    main()
