"""Build the 「发出上一条消息以后，单打第一个词」 set: the first word (2-3 characters) of a chat turn, with the messages before it.

Same dialogues as build_dialog_set.py (KdConv, CrossWOZ; Apache-2.0, measurement only: nothing from it may go into a dictionary,
training text or the app). A phone user sends one message, the text box is empty again, and types the next one a word at a
time; the keyboard knows only the message sent before (PreviousMessage.kt). Words are cut with jieba (MIT), as
build_first_word_set.py.

    pip install pypinyin jieba==0.42.1
    python3 -I build_first_word_dialog_set.py REPOS_DIR DICT_DIR OUT.tsv [--most N]

The context column holds the same person's previous message and the other person's, separated by U+001F, as
dialog-cases.tsv (SentenceEvalProbe -Dcontext.previous=true -Dcontext.pick=0). --most N: a word at most N times. Without it
the words come as often as they are typed. Halves by the text of the turn's opening, as build_set.py.
"""
import argparse
import re
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import HAN, contextual_reading, dictionary_reading, half, readings  # noqa: E402
from build_dialog_set import MIN_CONTEXT, dialogues  # noqa: E402

OPENING = re.compile(rf"\s*([{HAN}]+)")


def main():
    import jieba
    p = argparse.ArgumentParser()
    p.add_argument("repos", type=Path), p.add_argument("dict_dir", type=Path), p.add_argument("out", type=Path)
    p.add_argument("--most", type=int, default=0)
    a = p.parse_args()
    words, chars = readings(a.dict_dir / "cn_dicts" if (a.dict_dir / "cn_dicts").is_dir() else a.dict_dir)
    han = re.compile(f"[{HAN}]")
    clean = lambda s: re.sub(r"\s+", " ", s).strip()
    count, seen, rows = Counter(), set(), []
    for group, turns in dialogues(a.repos):
        for i in range(2, len(turns)):
            m = OPENING.match(turns[i])
            if not m or len(han.findall(turns[i - 2])) < MIN_CONTEXT:
                continue
            opening = m.group(1)
            word = next(iter(jieba.cut(opening)))
            # Two or three characters: a word of one is left as it is (ChooseWord), and a word that is the whole turn
            # (好的, 谢谢) is typed with nothing after it either way, so it stays in.
            if not 2 <= len(word) <= 3:
                continue
            context = clean(turns[i - 2]) + "\x1f" + clean(turns[i - 1])
            if (context, word) in seen or (a.most and count[word] >= a.most):
                continue
            reading = dictionary_reading(word, words, chars)
            if reading is None or reading != contextual_reading(word):
                continue
            seen.add((context, word))
            count[word] += 1
            rows.append((half(opening), group, word, "'".join(reading), context))
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"mw{k:05}\t" + "\t".join(row) + "\n")
    print(len(rows), "places", len({r[2] for r in rows}), "words", Counter(r[0] for r in rows))


if __name__ == "__main__":
    main()
