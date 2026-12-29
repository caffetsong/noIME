"""句子里夹一个英文词的评测题（中英混输）：真人对话里原样写的，不是编的。

来源：CPED 的电视剧对白（github.com/scutcyr/CPED，Apache-2.0）和 KdConv 的对话（github.com/thu-coai/KdConv，Apache-2.0）。
只用来量，不进词库、训练文本或安装包。

一条 = 标点、空格之间的一小句，正好一个两个字母以上的英文词，三到十六个汉字；汉字部分词库读音和 pypinyin 一致才留
（多音字不冤枉）。英文词要在随包英文词表里：词表里没有的（人名、歌名）谁也拼不出来，另记个数。按文字的哈希分两半。

    python3 -I build_mixed_set.py CPED_REPO DIALOGS_DIR DICT_DIR ENGLISH_DICT OUT_DIR

写 OUT_DIR/mixed-cases.tsv：id half group text pinyin context；pinyin 里英文词小写、自己一段，全拼、14 键能用。
打的时候用 SentenceEvalProbe 的 -Dmixed=true，比的时候英文不分大小写（rank_mixed.py）。
"""
import csv
import json
import re
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import HAN, contextual_reading, dictionary_reading, half, readings  # noqa: E402

CLAUSE = re.compile(rf"[{HAN}A-Za-z]+")
ENGLISH = re.compile(r"[A-Za-z]+")


def lines(cped, dialogs):
    for part in ("train", "valid", "test"):
        with open(cped / f"data/CPED/{part}_split.csv", encoding="utf-8-sig", newline="") as f:
            for r in csv.DictReader(f):
                yield "cped", r["Utterance"]
    for path in sorted((dialogs / "KdConv/data").glob("*/*.json")):
        for dialog in json.loads(path.read_text(encoding="utf-8")):
            if isinstance(dialog, dict):
                for m in dialog.get("messages", ()):
                    yield "kd", m["message"]


def english_words(path):
    body, words = False, set()
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if not body:
            body = line == "..."
        elif line and line[0] != "#":
            words.add(line.split("\t")[0].lower())
    return words


def main():
    cped, dialogs, dict_dir, english, out_dir = map(Path, sys.argv[1:6])
    words, chars = readings(dict_dir / "cn_dicts")
    known = english_words(english)
    seen, rows, stats = set(), [], Counter()
    for group, text in lines(cped, dialogs):
        for m in CLAUSE.finditer(text):
            clause = m.group()
            found = ENGLISH.findall(clause)
            if len(found) != 1 or len(found[0]) < 2 or not 3 <= len(clause) - len(found[0]) <= 16:
                continue
            if clause.lower() in seen:
                stats["duplicate"] += 1
                continue
            seen.add(clause.lower())
            if found[0].lower() not in known:
                stats["unknown_word"] += 1
                continue
            at = clause.index(found[0])
            keys = []
            for part in (clause[:at], clause[at + len(found[0]):]):
                mine = dictionary_reading(part, words, chars) if part else []
                if mine is None or part and mine != contextual_reading(part):
                    keys = None
                    break
                keys.append(mine)
            if keys is None:
                stats["reading"] += 1
                continue
            rows.append((half(clause), group, clause, "'".join(keys[0] + [found[0].lower()] + keys[1]), ""))
    with open(out_dir / "mixed-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"mx{k:05}\t" + "\t".join(row) + "\n")
    print(dict(stats), len(rows), sorted(Counter((r[0], r[1]) for r in rows).items()))


if __name__ == "__main__":
    main()
