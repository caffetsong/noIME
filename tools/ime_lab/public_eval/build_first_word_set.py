"""Build the 「标点后面的第一个词」 set: the first word (1-3 characters) of CrossWOZ clauses, with the text before it.

Same source and split as build_set.py; words are cut with jieba (MIT). Measurement only, like build_set.py: nothing from it may go
into a dictionary, training text or the app.

    pip install pypinyin jieba
    python3 -I build_first_word_set.py CONVLAB_SDIST.tar.gz DICT_DIR OUT.tsv [--most N]

--most N: a word at most N times and a (text before, word) once, to see the less common words (12 was used). Without it, 6,000 places as they
come, the common words as often as they are typed. **Look at both**: tuned on the first alone, 14 keys looked better and
were worse on the words people type most. Then keys.py OUT.tsv KEYS.tsv --half tune|final and run.sh.
"""
import argparse
import random
import re
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import HAN, PLACEHOLDER, RUN, contextual_reading, dictionary_reading, half, readings, utterances  # noqa: E402


def main():
    import jieba
    p = argparse.ArgumentParser()
    p.add_argument("sdist", type=Path), p.add_argument("dict_dir", type=Path), p.add_argument("out", type=Path)
    p.add_argument("--most", type=int, default=0)
    a = p.parse_args()
    words, chars = readings(a.dict_dir / "cn_dicts" if (a.dict_dir / "cn_dicts").is_dir() else a.dict_dir)
    han, texts = re.compile(f"[{HAN}]"), list(utterances(a.sdist))
    random.Random(7).shuffle(texts)
    count, seen, rows = Counter(), set(), []
    for _, text in texts:
        flat = PLACEHOLDER.sub("|", text)
        for m in RUN.finditer(flat):
            before = flat[:m.start()]
            before = re.sub(r"\s+", " ", before[before.rfind("|") + 1:]).strip()
            if len(han.findall(before)) < 2 or han.match(before[-1]):
                continue
            cut = list(jieba.cut(m.group(0)))
            word = cut[0]
            if len(word) > 3 or (len(cut) == 1 and flat[m.end():m.end() + 1] == "|"):
                continue
            if a.most and (count[word] >= a.most or (before, word) in seen):
                continue
            reading = dictionary_reading(word, words, chars)
            if reading is None or reading != contextual_reading(word):
                continue
            count[word] += 1
            seen.add((before, word))
            rows.append((half(m.group(0)), "mark", word, "'".join(reading), before))
    if not a.most:
        rows = rows[:6000]
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"fw{k:05}\t" + "\t".join(row) + "\n")
    print(len(rows), "places", len({r[2] for r in rows}), "words")


if __name__ == "__main__":
    main()
