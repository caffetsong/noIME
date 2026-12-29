#!/usr/bin/env python3
"""words.txt + 生成好的雾凇词库目录 -> app/data/cyime_erhua.tsv（词、拼音、权重）：儿化的 儿 只打一个 r。

    python3 build_erhua.py RIME_ICE_DIR [OUT.tsv]      # RIME_ICE_DIR：prepareChineseDictionaries 的输出（带 cn_dicts）

拼音里 -hui 是一个音节，打 huir，读作「会儿」：连字符是记号，不开这条拼写规则的方案打不出来，也就不受影响。=tou（头儿）一样，
只是只有 26 键开这条规则。
权重用词库里规范读音（yi hui er）的，太高的（雾凇有些 9999、几十万是占位的）按 CAP 封顶；词库没有的给 LEAST。
"""
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
LEAST, CAP = 2000, 100000


def dictionary(root):
    words, chars = {}, {}
    for name in ("8105", "base", "ext", "others"):
        body = False
        for line in (root / f"cn_dicts/{name}.dict.yaml").read_text(encoding="utf-8").splitlines():
            if line.strip() == "...":
                body = True; continue
            f = line.split("\t")
            if not body or len(f) < 2 or line.startswith("#"): continue
            weight = int(f[2]) if len(f) > 2 and f[2].isdigit() else 0
            table = chars if name == "8105" else words
            if weight >= table.get(f[0], ("", -1))[1]: table[f[0]] = f[1], weight
    return words, chars


def main():
    words, chars = dictionary(Path(sys.argv[1]))
    rows, guessed = [], []
    for line in (HERE / "words.txt").read_text(encoding="utf-8").splitlines():
        if line.startswith("#"): continue
        for text in line.split():
            mark, text = ("=", text[1:]) if text[0] == "=" else ("-", text)
            text, _, floor = text.partition(":")
            code, weight = words.get(text, ("", 0))
            if not code:  # 词库没有：去掉 儿 按词库读，再没有就逐字读
                parts = [words.get(p, (" ".join(chars[c][0] for c in p), 0))[0] for p in text.split("儿") if p]
                assert text.count("儿") == 1
                code = (" ".join(parts[:1]) + " er" + "".join(" " + p for p in parts[1:])).strip()
                guessed.append((text, code))
            syllables, at = code.split(), text.index("儿")
            assert len(syllables) == len(text) and syllables[at] == "er" and at, (text, code)
            code = " ".join(syllables[:at - 1] + [mark + syllables[at - 1]] + syllables[at + 1:])
            rows.append((text, code, min(CAP, max(LEAST, weight, int(floor or 0)))))
    assert len({r[0] for r in rows}) == len(rows), "重复"
    rows.sort(key=lambda r: (-r[2], r[0]))
    print(len(rows), "词；", len({s for r in rows for s in r[1].split() if s[0] in "-="}), "个儿化音节；自己配的拼音：", guessed, file=sys.stderr)
    out = "".join("\t".join(map(str, r)) + "\n" for r in rows)
    if len(sys.argv) > 2:
        Path(sys.argv[2]).write_text("# 儿化只打一个 r 的词（词、拼音、权重）。tools/dictionaries/erhua/build_erhua.py 生成，不要手改。-hui 是一个音节，打 huir；=tou 只有 26 键能打。\n" + out, encoding="utf-8")
    else:
        print(out, end="")


if __name__ == "__main__":
    main()
