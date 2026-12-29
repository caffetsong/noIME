#!/usr/bin/env python3
"""候选栏里「在这个位置选过」该算多重：在按顺序打出来的文字上拟合 kMenuPriorOne / kMenuPriorTwo（2026-12-20，待办 A126）。

librime-t9/src/learned_context.h 的 Leads：同一串按键的几个词里，谁排第一 =
    n(前两个字, 词) + M2 * (n(前一个字, 词) + M1 * 这个词在候选栏里本来的份额) / (这几个词在前一个字后面的合计 + M1)
这里不跑引擎，只照引擎的记法模拟：
  * 一句一句按文档顺序、一个词一个词打；同一串拼音对应不止一个词的位置才算；
  * 候选栏本来的份额 = 词库份额（用别的来源的词频当词库）加上这串按键上自己选过的次数（强度 10，t9/learned_code_prior）；
  * 排第一的直接上屏记 0.1，手动选的记 1（kAccepted）；一个位置每选一次留 0.95（kEvidenceKept）。
对每组 (M1, M2) 数：比不看位置多对了几处首选、多错了几处。cold：前一半只攒按键上的次数、位置不记，后一半才开始记
（相当于升级：多年的选择在、位置是空的），只量后一半。

用法：python tools/ime_lab/learning_menu_fit.py CASES.jsonl [cold]
CASES.jsonl 每行 {"src", "doc", "text", "pinyin": [每个字的拼音]}（评测语料，不进仓库）。分词用 rjieba（没有就用 jieba）。

2026-12-20 结果（7 个来源，124,253 处）：不看位置首选 87.28%。M1 2–3、M2 3–10 是一片平地（多对减多错相差 3% 以内，
+1290 到 +1337）；M1 2.5、M2 5：多对 2248、多错 916；cold 62,588 处：多对 889、多错 382，这片里净值最高。
M1 5、M2 2（最先试的）：多对 2028、多错 830；cold 775 / 342。M1 10 以上净值掉到 +1000 以下。
"""
import collections
import json
import sys

try:
    import rjieba
    cut = rjieba.cut
except ImportError:  # pragma: no cover
    import jieba
    cut = jieba.lcut

SETTINGS = [(m1, m2) for m1 in (1, 2, 2.5, 3, 5, 10) for m2 in (1, 2, 5, 10, 20)]
CODE_PRIOR, ACCEPTED, KEPT, MOST = 10.0, 0.1, 0.95, 20.0


def load(path):
    by_src = collections.defaultdict(list)
    for line in open(path, encoding="utf-8"):
        row = json.loads(line)
        by_src[row["src"]].append(row)
    streams, counts = {}, {}
    for src, rows in by_src.items():
        order = {}
        for row in rows:
            order.setdefault(row["doc"], len(order))
        rows.sort(key=lambda row: order[row["doc"]])
        out, count = [], collections.defaultdict(collections.Counter)
        for row in rows:
            at = 0
            for word in cut(row["text"]):
                keys = "".join(row["pinyin"][at:at + len(word)])
                out.append((("^^" + row["text"][:at])[-2:], keys, word))
                at += len(word)
                count[keys][word] += 1
        streams[src], counts[src] = out, count
    return streams, counts


def run(src, streams, counts, cold):
    tokens = streams[src]
    lexicon = collections.defaultdict(collections.Counter)
    for other, count in counts.items():
        if other != src:
            for keys, words in count.items():
                lexicon[keys].update(words)
    picked = collections.defaultdict(dict)
    places = [{1: collections.defaultdict(dict), 2: collections.defaultdict(dict)} for _ in SETTINGS]
    base = total = 0
    won, lost = [0] * len(SETTINGS), [0] * len(SETTINGS)
    half = len(tokens) // 2
    for index, (before, keys, word) in enumerate(tokens):
        words = sorted(set(lexicon[keys]) | set(counts[src][keys]))
        if len(words) < 2:
            continue
        seen = sum(lexicon[keys].values())
        mine = picked[keys]
        mine_sum = sum(mine.values())
        share = {w: (mine.get(w, 0) + CODE_PRIOR * (lexicon[keys][w] + 0.5) / (seen + 0.5 * len(words))) / (mine_sum + CODE_PRIOR)
                 for w in words}
        first = max(words, key=lambda w: share[w])
        measured = index >= half or not cold
        if measured:
            total += 1
            base += first == word
        for i, (m1, m2) in enumerate(SETTINGS):
            one, two = places[i][1].get((before[-1], keys), {}), places[i][2].get((before, keys), {})
            one_sum = sum(one.values())
            best, most = first, None
            for w in [first] + [w for w in words if w != first]:
                value = two.get(w, 0) + m2 * (one.get(w, 0) + m1 * share[w]) / (one_sum + m1)
                if most is None or value > most * (1 + 1e-9):
                    best, most = w, value
            if measured:
                won[i] += best == word and first != word
                lost[i] += best != word and first == word
            if cold and index < half:
                continue
            amount = ACCEPTED if best == word else 1.0
            for level, key in ((1, (before[-1], keys)), (2, (before, keys))):
                place = places[i][level][key]
                for w in list(place):
                    place[w] = min(place[w], MOST) * KEPT ** amount
                place[word] = min(place.get(word, 0) + amount, MOST)
        for w in list(mine):
            mine[w] *= KEPT
        mine[word] = mine.get(word, 0) + 1
    return total, base, won, lost


def main():
    streams, counts = load(sys.argv[1])
    cold = len(sys.argv) > 2 and sys.argv[2] == "cold"
    total = base = 0
    won, lost = [0] * len(SETTINGS), [0] * len(SETTINGS)
    for src in streams:
        n, hit, w, l = run(src, streams, counts, cold)
        print(f"{src}: {n} 处，不看位置首选 {100 * hit / max(1, n):.2f}%")
        total += n
        base += hit
        won = [a + b for a, b in zip(won, w)]
        lost = [a + b for a, b in zip(lost, l)]
    print(f"合计 {total} 处，不看位置首选 {100 * base / max(1, total):.2f}%")
    for (m1, m2), w, l in zip(SETTINGS, won, lost):
        print(f"  M1={m1:<4g} M2={m2:<3g} 多对 {w:5d} 多错 {l:5d} 净 {w - l:+5d}  首选 {100 * (base + w - l) / max(1, total):.2f}%")


if __name__ == "__main__":
    main()
