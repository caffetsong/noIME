"""读屏念单字候选时用的组词表：「张，张开的张」「章，文章的章」（GitHub #1217）。

    pip install opencc-python-reimplemented==0.1.7
    python tools/candidate_speech/build_char_words.py

每个字、每个读音（不分声调）从随包词库的词频表里取一个最常用的词：先双字词，没有再三、四字词；同一个字出现两次的
（爸爸、看看）听不出是哪个字，排在后面。安装包里删掉的词不用。繁体字另起一行，词按 OpenCC s2t、s2tw 转（張 → 張開）。
写 app/src/main/assets/pinyin/char_words.tsv：每行「字<TAB>读音<TAB>词」，同一个字常用的读音在前。
"""
import gzip
import pathlib

from opencc import OpenCC

ROOT = pathlib.Path(__file__).resolve().parents[2]
DATA = ROOT / "app/data"
OUT = ROOT / "app/src/main/assets/pinyin/char_words.tsv"
# 搭上这些字的多半不是词（一张、做的、你说），听不出是哪个字：有别的词就不用。
LOOSE = set("的了在一不是你我他她它们吗吧呢啊个这那就也都很好有没得着过去来还要会能可么又再被把给和跟为到两几多太最")


def standard_chars() -> dict[str, list[str]]:
    """规范字 → 字典里的读音。"""
    lines = (DATA / "cyime_standard_chars.tsv").read_text(encoding="utf-8").splitlines()
    rows = [line.split("\t") for line in lines if line and not line.startswith("#")]
    return {row[0]: row[1].replace("/", " ").replace(",", " ").split() for row in rows}


def removed_words() -> set[str]:
    words = set((DATA / "cyime_removed_names.txt").read_text(encoding="utf-8").split())
    words |= set((DATA / "cyime_removed_fragments.txt").read_text(encoding="utf-8").split())
    with gzip.open(DATA / "cyime_removed_words.txt.gz", "rt", encoding="utf-8") as stream:
        words |= {line.split("\t")[0].strip() for line in stream}
    return words


def main() -> None:
    chars, removed = standard_chars(), removed_words()
    best: dict[tuple[str, str], tuple[tuple, str]] = {}
    for name in ("base", "ext"):
        with gzip.open(DATA / f"rime_ice_{name}_weights.tsv.gz", "rt", encoding="utf-8") as stream:
            for line in stream:
                fields = line.rstrip("\n").split("\t")
                if len(fields) != 3:
                    continue
                word, syllables, weight = fields[0], fields[1].split(), int(fields[2])
                if not 2 <= len(word) <= 4 or len(syllables) != len(word) or word in removed or not set(word) <= chars.keys():
                    continue
                for char, syllable in zip(word, syllables):
                    if syllable not in chars[char]:
                        continue
                    # 双字词、字不重复、不带「的了在」、词库里靠前的那份、词频高的在前；一样时按字典顺序，每次生成都相同。
                    rank = (len(word) > 2, word.count(char) > 1, any(c in LOOSE for c in word if c != char), len(word), name != "base", -weight, word)
                    key = (char, syllable)
                    if key not in best or rank < best[key][0]:
                        best[key] = (rank, word)
    rows = [(char, syllable, rank, word) for (char, syllable), (rank, word) in best.items()]
    known = {char for char, *_ in rows}
    simplified = list(rows)
    for convert in (OpenCC("s2t").convert, OpenCC("s2tw").convert):  # 裏 / 裡、着 / 著：两种写法都要有
        for char, syllable, rank, word in simplified:
            traditional = convert(word)
            if len(traditional) != len(word):
                continue
            for original, turned in zip(word, traditional):
                if original == char and turned != char and turned not in known:
                    rows.append((turned, syllable, rank, traditional))
                    break
    seen, lines = set(), []
    for char, syllable, _, word in sorted(rows, key=lambda row: (row[0], row[2], row[1])):
        if (char, syllable) not in seen:
            seen.add((char, syllable))
            lines.append(f"{char}\t{syllable}\t{word}\n")
    OUT.write_text("".join(lines), encoding="utf-8")
    print(f"{len(seen)} 行，{len({c for c, _ in seen})} 个字，没有组词的规范字 {len(chars.keys() - {c for c, _ in seen})} 个，{OUT.stat().st_size} 字节")


if __name__ == "__main__":
    main()
