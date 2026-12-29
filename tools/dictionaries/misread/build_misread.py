#!/usr/bin/env python3
"""rules.txt + 生成好的雾凇词库目录 -> app/data/cyime_misread.tsv（词、误读的拼音、权重）。

    python3 build_misread.py RIME_ICE_DIR [OUT.tsv]      # RIME_ICE_DIR：prepareChineseDictionaries 的输出（带 cn_dicts）

规则说哪个字常被读成什么；词从基础、扩展词库和我们自己补的词（优惠券）里取，词频够的才补，词库里已经有这个读音、权重也够的不动。
权重：原词的 SHARE 倍，再压到同一串拼音，九键、14 键同一串键上读对的词下面（读对的常用词永远在前，词频不到 100 的生僻同音词不管），见 weigh()。
"""
import collections, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
T9 = {c: d for d, cs in zip("23456789", ("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz")) for c in cs}
OUT = HERE.parents[2] / "app/data/cyime_misread.tsv"
K14 = {c: g[0] for g in ("qw", "er", "ty", "ui", "op", "as", "df", "gh", "jk", "l", "zx", "cv", "bn", "m") for c in g}
SKIP = {"扑街", "仆街", "扑街仔", "仆街仔"}  # 雾凇 others 里的骂人话，不往前提
LEAST, SHARE = 300, 0.1  # 词频到多少才补；念错的读法占原词几成


def rules():
    for line in (HERE / "rules.txt").read_text(encoding="utf-8").splitlines():
        fields = line.split()
        if fields and not line.startswith("#"):
            yield fields[0], fields[1], fields[2], set(fields[3:])


def entries(root):
    # cyime_terms：我们自己补的词（restored_words 里手写的 105 个念错也在里面）；这张表自己上次补的不算「已有」。
    own = {tuple(line.split("\t")[:2]) for line in OUT.read_text(encoding="utf-8").splitlines()} if OUT.exists() else set()
    for name, path in [(n, root / f"cn_dicts/{n}.dict.yaml") for n in ("8105", "base", "ext", "others")] + [("terms", root / "cyime_terms.dict.yaml")]:
        body = False
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.strip() == "...":
                body = True; continue
            fields = line.split("\t")
            if body and len(fields) >= 2 and not line.startswith("#") and not (name == "terms" and tuple(fields[:2]) in own):
                yield name, fields[0], fields[1], int(fields[2]) if len(fields) > 2 and fields[2].isdigit() else 0


def expand(root):
    known, words = {}, collections.defaultdict(dict)
    by_code, by_digits = collections.Counter(), collections.Counter()  # by_digits：九键、14 键上撞成同一串的
    for name, text, code, weight in entries(root):
        known[(text, code)] = max(weight, known.get((text, code), 0))
        joined = code.replace(" ", "")
        by_code[joined] = max(by_code[joined], weight)
        for keys in merged(joined):
            by_digits[keys] = max(by_digits[keys], weight)
        if name in ("base", "ext", "terms") and 2 <= len(text) <= 6 and len(code.split()) == len(text):
            words[text][code] = max(weight, words[text].get(code, 0))
    by_char = collections.defaultdict(set)
    for text in words:
        for c in set(text): by_char[c].add(text)
    found, unused = {}, []
    for char, right, wrong, only in rules():
        hit = 0
        for text in (only or by_char[char]):
            readings = words.get(text, {})
            for code, weight in readings.items():
                if weight * 5 < max(readings.values()): continue  # 本来就是收进来的念错（嗜血 shi xie），不在它上面再错一次
                syllables = code.split()
                changed = [wrong if c == char and s == right else s for c, s in zip(text, syllables)]
                if changed == syllables or (weight < LEAST and not only): continue
                hit += 1
                key = (text, " ".join(changed))
                found[key] = max(found.get(key, (0,))[0], weight), code, char
        if not hit: unused.append((char, right, wrong, *sorted(only)))
    return known, by_code, by_digits, found, unused


def plain(code):
    """不分平翘舌、前后鼻音：只差这些的（应该 yin gai、结束 jie su）归「模糊音」开关管，不收。"""
    return code.replace("zh", "z").replace("ch", "c").replace("sh", "s").replace("ng", "n")


def merged(joined):
    return ["".join(keys.get(c, c) for c in joined) for keys in (T9, K14)]


def weigh(weight, code, by_code, by_digits):
    joined = code.replace(" ", "")
    limit = weight * SHARE
    # 和 restored_words.py 手写的那 105 个一样，同音的到 100 才让；九键、14 键上同一串键的到 300 才让，让得多一些：
    # 那两种键盘的先后不只看词频，压到一半时仓皇、消停还会被膀胱、暂停抢掉。
    if by_code[joined] >= 100: limit = min(limit, by_code[joined] * 0.5)
    for keys in merged(joined):
        if by_digits[keys] >= 300: limit = min(limit, by_digits[keys] * 0.2)
    return max(1, int(limit))


if __name__ == "__main__":
    root = Path(sys.argv[1])
    known, by_code, by_digits, found, unused = expand(root)
    for rule in unused: print("没有词：", *rule, file=sys.stderr)
    # 雾凇 others 表里手收的错音（主角 zhu jiao、馄饨 hun dun）没写词频，等于 0，九键上翻不到、整句里出不来：一起提上来。
    best = {}
    for (text, code), weight in known.items():
        if weight > best.get(text, (0, ""))[0]: best[text] = weight, code
    for name, text, code, _ in entries(root):
        if name == "others" and text not in SKIP and known[(text, code)] == 0 and best.get(text, (0,))[0] > 0 and plain(code) != plain(best[text][1]):
            found.setdefault((text, code), (*best[text], "others"))
    rows, rowed = [], {}
    for (text, code), (weight, right, _) in sorted(found.items(), key=lambda item: "哪" in item[0][0]):  # 那 先算好
        mine = weigh(weight, code, by_code, by_digits)
        if "哪" in text:  # 那个 在 哪个 前面（作者定的），nei ge 也一样
            that = text.replace("哪", "那")
            that = max(known.get((that, code), 0), rowed.get((that, code), 0))
            if that: mine = min(mine, max(1, int(that * 0.9)))
        if known.get((text, code), 0) * 3 < mine:
            rows.append((text, code, mine, weight, right)); rowed[(text, code)] = mine
    print(f"配出 {len(found)} 条，词库已有、权重也够的 {len(found) - len(rows)} 条", file=sys.stderr)
    rows.sort(key=lambda r: (-r[3], r[0], r[1]))
    if len(sys.argv) > 2:
        head = ("# 常被读错、口语异读的词（词、人们也这样打的读音、权重）。tools/dictionaries/misread/build_misread.py 生成，不要手改；\n"
                "# 哪个字读成什么写在同目录 rules.txt。权重压在同一串拼音，九键、14 键同一串键上读对的词下面。\n")
        Path(sys.argv[2]).write_text(head + "".join(f"{t}\t{c}\t{w}\n" for t, c, w, _, _ in rows), encoding="utf-8")
    else:
        for r in rows: print(*r, sep="\t")
