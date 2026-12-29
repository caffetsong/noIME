"""整句里夹着简拼的评测题：从已有的题（build_set.py 的 cases.tsv、build_dialog_set.py 的 dialog-cases.tsv）改打法，字不变。

以前的题每个字都把拼音打全；真人常把最常用的词只打首字母（wm jintian qu chifan）、最后一个字只打声母（xianzaij）。
每题出一种打法（按文字的哈希定，稳定）：
  word  句里一个常用两字词只打首字母（zh ch sh 也只打一个字母）
  two   两个常用词都只打首字母（句里要有两个）
  tail  最后一个字只打声母
没有常用词的句子只出 tail。没有声母的字（a、o、e 开头）不缩。只用来量，不进词库、训练文本或安装包。

    python3 -I build_shorthand_set.py CASES.tsv BASE_DICT.yaml OUT.tsv

输出和 CASES 同样的列，group 是打法；拼音里缩过的音节只剩一个字母，keys.py 要加 --short；只能给全拼、14 键、九键用（双拼没有这种打法）。
"""
import hashlib
import re
import sys

TOP = 300


def common_words(path):
    """The TOP most frequent two-character words of the base table."""
    rows = {}
    body = False
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if not body:
            body = line == "..."
            continue
        f = line.split("\t")
        if line.startswith("#") or len(f) < 3 or not re.fullmatch("[一-鿿]{2}", f[0]) or not f[2].strip().isdigit():
            continue
        rows[f[0]] = max(rows.get(f[0], 0), int(f[2]))
    return set(sorted(rows, key=lambda w: -rows[w])[:TOP])


def pick(text, n, salt):
    return int.from_bytes(hashlib.sha256((salt + text).encode()).digest()[:4], "big") % n


def shorten(syllables, places):
    return [s[0] if i in places and s[0] not in "aoe" else s for i, s in enumerate(syllables)]


def main():
    cases, table, out = sys.argv[1:4]
    common = common_words(table)
    lines = open(cases, encoding="utf-8").read().split("\n")
    head, counts = lines[0], {}
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write(head + "\n")
        for line in lines[1:]:
            if not line:
                continue
            r = line.split("\t")
            text, syllables = r[3], r[4].split("'")
            at, i = [], 0
            while i < len(text) - 1:
                if text[i:i + 2] in common:
                    at.append(i)
                    i += 2
                else:
                    i += 1
            kinds = ["tail"] + (["word"] * 2 if at else []) + (["two"] if len(at) > 1 else [])
            kind = kinds[pick(text, len(kinds), "kind")]
            if kind == "tail":
                places = {len(text) - 1}
            else:
                k = pick(text, len(at), "word")
                chosen = [at[k]] + ([at[(k + 1) % len(at)]] if kind == "two" else [])
                places = {p + d for p in chosen for d in (0, 1)}
            typed = shorten(syllables, places)
            if typed == syllables:
                continue
            r[2], r[4] = kind, "'".join(typed)
            f.write("\t".join(r) + "\n")
            counts[r[1] + "/" + kind] = counts.get(r[1] + "/" + kind, 0) + 1
    print(counts)


if __name__ == "__main__":
    main()
