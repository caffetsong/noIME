"""Build the 「数字后面接着打」 sentence set: what follows a number of a message, typed as one piece after the text before it.

People type 3, 10, 25 on the number page and go on in Chinese (3点, 10块, 25岁). Same sources and licence as
build_dialog_set.py (KdConv, CrossWOZ; measurement only), the same reading filters. One place of each message, one to six
Han characters cut at word boundaries, each phrase at most 40 times. The half goes by the message, not by the phrase.

    python3 -I build_number_set.py REPOS_DIR DICT_DIR OUT_DIR      (pip install jieba==0.42.1)

OUT_DIR gets number-cases.tsv, the columns of build_context_set.py. fixtures/after_number_20261224.tsv is a short list of
everyday ones written by hand, in the same columns: keys.py --half all.
"""
import collections
import hashlib
import json
import logging
import random
import re
import sys
from pathlib import Path

import jieba

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_dialog_set import dialogues  # noqa: E402
from build_set import HAN, contextual_reading, dictionary_reading, readings  # noqa: E402

AFTER = re.compile(rf"(?<=[0-9])[{HAN}]+")
LONGEST, TIMES = 6, 40


def main():
    repos, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    jieba.setLogLevel(logging.ERROR)
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    rows, seen, times = [], set(), collections.Counter()
    for message in sorted({m for _, turns in dialogues(repos) for m in turns}):
        digest = hashlib.sha256(("num" + message).encode()).digest()
        choose = random.Random(digest)
        places = list(AFTER.finditer(message))
        if not places:
            continue
        place = choose.choice(places)
        pieces = jieba.lcut(place.group())
        length, text = choose.choice([1, 1, 2, 2, 3, 4, 5]), pieces[0]
        for piece in pieces[1:]:
            if len(text) + len(piece) > length:
                break
            text += piece
        before = re.sub(r"\s", " ", message[:place.start()])
        if len(text) > LONGEST or times[text] >= TIMES or (before[-8:], text) in seen:
            continue
        reading = dictionary_reading(text, words, chars)
        if reading is None or reading != contextual_reading(text):
            continue
        seen.add((before[-8:], text))
        times[text] += 1
        rows.append(("tune" if digest[0] % 2 else "final", f"L{len(text)}", text, "'".join(reading), before))
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "number-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"nu{k:05}\t" + "\t".join(row) + "\n")
    print(json.dumps({"kept": len(rows), "halves": collections.Counter(r[0] for r in rows)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
