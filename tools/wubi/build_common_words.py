#!/usr/bin/env python3
"""五笔 86、98 码表里没有的常用词，各做成一张码表
app/src/main/assets/rime_chinese/cyime_wubi86_words.dict.yaml、cyime_wubi98_words.dict.yaml。

两张码表没有「我要、你在、一个人、什么时候」这类日常组合，打全四码什么都不出。这里取雾凇 base 词库
（GPL-3.0，本仓库已在用）里权重最高的 20000 个两字以上的词，按五笔取码规则编码，**只补原来四码是空的**：
原来四码出得来的、四码唯一自动上屏的都不变；只打前三码时，原来的首选也不变。

不写进 wubi86_extra：那是给用户自己加词的文件，换掉它就丢了用户的词。安装时由 RimeConfigHelper.importWubiWords
在主码表的 import_tables 里加一行。

    python3 tools/wubi/build_common_words.py <雾凇 cn_dicts/base.dict.yaml> [--check]

取码规则在原码表六万多个词上核对过，算出来的和表里一致的不到 99.9% 就停下。
"""
import argparse
import collections
import sys
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[2] / "app/src/main/assets"
UPSTREAM = {"86": ("wubi86.dict.yaml", "wubi86_extra.dict.yaml"), "98": ("wubi98.dict.yaml",)}
HEAD = """# 五笔 {v} 原码表里没有的常用词，tools/wubi/build_common_words.py 生成，不要手改。
# 词和次序来自雾凇拼音 base 词库（iDvel/rime-ice，GPL-3.0），编码按五笔取码规则算。只补原来四码是空的。
---
name: cyime_wubi{v}_words
version: "1"
sort: original
...
"""
TOP = 20000
# 比没写权重的（librime 按 2.2e-16 算）还低：只打前两三码时，补的词靠后。
WEIGHT = "1e-30"


def rows(path):
    body = False
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("..."):
            body = True
        elif body and line and not line.startswith("#"):
            fields = line.split("\t")
            if len(fields) >= 2 and fields[1].strip().isalpha():
                yield fields[0], fields[1].strip()


def word_code(codes):
    if len(codes) == 2:
        return codes[0][:2] + codes[1][:2]
    if len(codes) == 3:
        return codes[0][0] + codes[1][0] + codes[2][:2]
    return codes[0][0] + codes[1][0] + codes[2][0] + codes[-1][0]


def char_codes(table):
    """每个字的全码。有几个全码（容错码）的，看码表里的词按哪个编；看不出来的不用。"""
    full = {t: [c for c in codes if not any(o != c and o.startswith(c) for o in codes)]
            for t, codes in table.items() if len(t) == 1}
    votes = collections.defaultdict(collections.Counter)
    for text, codes in table.items():
        if len(text) == 2 and all(c in full for c in text):
            for i, char in enumerate(text):
                for own in full[char]:
                    votes[char][own] += sum(len(c) == 4 and c[2 * i:2 * i + 2] == own[:2] for c in codes)
    result = {}
    for char, own in full.items():
        if len({c[:2] for c in own}) == 1:
            result[char] = max(own, key=len)
        else:
            (best, n), (_, m) = votes[char].most_common(2) if len(votes[char]) > 1 else ((own[0], 0), ("", 0))
            if n and n >= 5 * m:
                result[char] = best
    return {c: code for c, code in result.items() if len(code) >= 2}


def build(version, base):
    table = collections.defaultdict(list)
    for name in UPSTREAM[version]:
        for text, code in rows(ASSETS / "rime" / name):
            table[text].append(code)
    taken = {code for codes in table.values() for code in codes}
    chars = char_codes(table)
    same = other = 0
    for text, codes in table.items():
        if len(text) > 1 and all(c in chars for c in text) and any(len(c) == 4 for c in codes):
            if word_code([chars[c] for c in text]) in codes:
                same += 1
            else:
                other += 1
    if same < 50000 or other * 1000 > same:
        sys.exit(f"五笔 {version}：取码规则和原码表对不上：一致 {same}，不一致 {other}")

    weight = {}
    for line in base.read_text(encoding="utf-8").splitlines():
        fields = line.split("\t")
        if len(fields) == 3 and fields[2].isdigit() and 2 <= len(fields[0]) <= 8:
            weight[fields[0]] = max(weight.get(fields[0], 0), int(fields[2]))
    # 只打三码时排第一的那个词是按编码先后定的（librime 的第一项不看权重）：补的词会把它顶掉的，不补。
    first = {}
    for code in taken:
        if len(code) >= 3:
            first[code[:3]] = min(first.get(code[:3], code), code)
    added = []
    for text in sorted(weight, key=lambda t: (-weight[t], t))[:TOP]:
        if text not in table and all(c in chars for c in text):
            code = word_code([chars[c] for c in text])
            if code not in taken and code > first.get(code[:3], ""):
                added.append(f"{text}\t{code}\t{WEIGHT}")
    print(f"五笔 {version}：取码核对一致 {same}，不一致 {other}；补 {len(added)} 个词")
    return HEAD.replace("{v}", version) + "\n".join(added) + "\n"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("base", type=Path)
    parser.add_argument("--check", action="store_true", help="只比对，不写文件")
    args = parser.parse_args()
    for version in UPSTREAM:
        text = build(version, args.base)
        out = ASSETS / f"rime_chinese/cyime_wubi{version}_words.dict.yaml"
        if not args.check:
            out.write_text(text, encoding="utf-8", newline="\n")
        elif out.read_text(encoding="utf-8") != text:
            sys.exit(f"{out.name} 和重新生成的不一样")


if __name__ == "__main__":
    main()
