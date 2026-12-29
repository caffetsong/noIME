"""Build the 「一段一段打」 sentence set: a piece of a message (1-6 Han characters), typed after the message's text before it.

People do not type whole sentences only: 我们去｜那边｜的餐馆吗. Same sources and licence as build_dialog_set.py (KdConv,
CrossWOZ; measurement only: nothing from it may go into a dictionary, training text or the app), the same reading filters.
One place of each message, cut at word boundaries (jieba), the text before it ending in a Han character, a phrase at most
TIMES times. The half goes by the message.

    pip install jieba==0.42.1 pypinyin
    python3 -I build_piece_set.py REPOS_DIR DICT_DIR OUT_DIR [LENGTHS]      LENGTHS: e.g. 2,3,4 (default 1-6)

OUT_DIR gets piece-cases.tsv, the columns of build_context_set.py; group is the length (L3).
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

RUN = re.compile(rf"[{HAN}]+")
TIMES = 12


def main():
    repos, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    lengths = [int(n) for n in sys.argv[4].split(",")] if len(sys.argv) > 4 else [1, 2, 3, 4, 5, 6]
    jieba.setLogLevel(logging.ERROR)
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    rows, times = [], collections.Counter()
    for message in sorted({m for _, turns in dialogues(repos) for m in turns}):
        digest = hashlib.sha256(("piece" + message).encode()).digest()
        choose = random.Random(digest)
        want, places = choose.choice(lengths), []
        for run in RUN.finditer(message):
            pieces, at = jieba.lcut(run.group()), run.start()
            starts = [at + sum(map(len, pieces[:k])) for k in range(len(pieces) + 1)]
            ends = set(starts)
            places += [(s, s + want) for s in starts[1:] if s + want in ends]
        if not places:
            continue
        start, end = choose.choice(places)
        text = message[start:end]
        if times[text] >= TIMES:
            continue
        reading = dictionary_reading(text, words, chars)
        if reading is None or reading != contextual_reading(text):
            continue
        times[text] += 1
        rows.append(("tune" if digest[0] % 2 else "final", f"L{len(text)}", text, "'".join(reading),
                     re.sub(r"\s", " ", message[:start])))
    random.Random(1).shuffle(rows)
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "piece-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"pc{k:05}\t" + "\t".join(row) + "\n")
    print(json.dumps({"kept": len(rows), "counts": collections.Counter(r[0] + "/" + r[1] for r in rows)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
