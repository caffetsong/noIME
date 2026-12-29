"""九键：一串数字既能读成一个字、又能读成一个双字词时，两边各有多常用（西安 9426 被 险、占、鲜 压在第 25）。

词库里单字的权重数的是这个字出现的次数，夹在词里的也算（险、占、鲜 几乎不单独说），整词数的是整个词，所以单字天然占便宜。
这里给两边算同一把尺的「单独出现的常用度」：词库权重^0.25 × 分词后的次数^0.75，次数取随包整句模型（聊天、字幕，按词切开）的
一元概率，按词库总量折算。只写会撞在一起的数字串，九键的候选规则（candidate_policy.cc 的 WordsAmongCharacters）按它把
打全了的词往前插；第一个候选、单字之间的顺序不变。

    python tools/ime_lab/nine_key_alone.py 雾凇目录（有 cn_dicts） t9_ngram-model-*.lm app/src/main/assets/rime_chinese/cyime_t9_alone.txt

换词库权重或整句模型后重新生成。每行「数字串<TAB>字词<TAB>ln(常用度 / 10^8)<TAB>字词<TAB>…」，和引擎里候选权重同一单位。
"""
import collections
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "ngram"))
from ngram_query import Model  # noqa: E402

KEYS = {letter: str(digit) for digit, letters in
        enumerate(("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz"), 2) for letter in letters}
SHARE = 0.75          # 次数占多少，其余是词库权重
MIN_WORD = 3000.0     # 常用度比这还低的词不写：它前面不会有更少见的单字
UNSEEN_CHAR = 300.0   # 模型里没有单独出现过的字


def rows(path):
    body = False
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            if line.strip() == "...":
                body = True
                continue
            fields = line.rstrip("\n").split("\t")
            if body and not line.startswith("#") and len(fields) >= 3 and fields[2].isdigit():
                yield fields[0], fields[1], int(fields[2])


def digits(pinyin):
    return "".join(KEYS.get(letter, "?") for letter in pinyin.replace(" ", ""))


def main():
    root, model, output = Path(sys.argv[1]) / "cn_dicts", Model(sys.argv[2]), Path(sys.argv[3])

    def probability(text):
        ident = model.id(text)
        value = model.ml(ident) if ident is not None else -math.inf
        return math.exp(value) if math.isfinite(value) and value < 0 else 0.0

    chars = collections.defaultdict(dict)
    for text, pinyin, weight in rows(root / "8105.dict.yaml"):
        if len(text) == 1 and weight > 0:
            chars[text][pinyin] = max(weight, chars[text].get(pinyin, 0))
    words, total, spoken = {}, 0.0, 0.0
    for name in ("base", "ext"):
        for text, pinyin, weight in rows(root / f"{name}.dict.yaml"):
            if len(text) != 2 or len(pinyin.split()) != 2 or weight <= 0 or (text, pinyin) in words:
                continue
            p = probability(text)
            if p <= 0:
                continue
            words[text, pinyin] = (weight, p)
            if name == "base":
                total += weight
                spoken += p
    scale = total / spoken
    alone = lambda weight, count: weight ** (1 - SHARE) * max(count, UNSEEN_CHAR) ** SHARE
    table = collections.defaultdict(dict)
    syllables = {digits(pinyin) for readings in chars.values() for pinyin in readings}
    for (text, pinyin), (weight, p) in words.items():
        value, code = alone(weight, p * scale), digits(pinyin)
        if code in syllables and value >= MIN_WORD:
            table[code][text] = max(value, table[code].get(text, 0.0))
    for text, readings in chars.items():
        whole, p = sum(readings.values()), probability(text)
        for pinyin, weight in readings.items():
            code = digits(pinyin)
            if code in table:
                value = alone(weight, p * scale * weight / whole)
                table[code][text] = max(value, table[code].get(text, 0.0))
    with open(output, "w", encoding="utf-8") as stream:
        stream.write("# 九键里既能读成一个字、又能读成双字词的数字串，字和词单独出现的常用度。tools/ime_lab/nine_key_alone.py 生成，不要手改。\n")
        for code in sorted(table):
            entries = sorted(table[code].items(), key=lambda item: (-item[1], item[0]))
            stream.write(code + "".join(f"\t{text}\t{math.log(value / 1e8):.2f}" for text, value in entries) + "\n")
    print(f"{len(table)} 串，{sum(map(len, table.values()))} 项，{output.stat().st_size} 字节")


if __name__ == "__main__":
    main()
