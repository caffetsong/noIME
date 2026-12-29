"""Build the 「一句话的第一段」 sentence set: two or three characters at the start of a message or right after a mark.

地址是, 是一张, 价格是: what a message or a clause begins with when it is typed a piece at a time. Same sources, licence,
filters and halves as build_piece_set.py. Group S: nothing before; M: after a mark, the context column has the text before.

    python3 -I build_start_set.py REPOS_DIR DICT_DIR OUT_DIR      (pip install jieba==0.42.1 pypinyin)

OUT_DIR gets start-cases.tsv, the columns of build_context_set.py. Look at the commonest dictionary words of three
characters too (不一定, 有没有, typed alone): this set has few of them, and a rule that suits it may swap those about.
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
MARKS, TIMES = "，。！？、：；,!?~… ", 12


def main():
    repos, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    jieba.setLogLevel(logging.ERROR)
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    rows, times = [], collections.Counter()
    for message in sorted({m for _, turns in dialogues(repos) for m in turns}):
        digest = hashlib.sha256(("start" + message).encode()).digest()
        choose, runs = random.Random(digest), list(RUN.finditer(message))
        if not runs:
            continue
        run = runs[choose.choice(range(len(runs)))]
        before, want, ends, at = message[:run.start()], choose.choice([2, 3, 3]), set(), 0
        for word in jieba.lcut(run.group()):
            at += len(word)
            ends.add(at)
        text = run.group()[:want]
        if (before and before[-1] not in MARKS) or want not in ends or times[text] >= TIMES:
            continue
        reading = dictionary_reading(text, words, chars)
        if reading is None or reading != contextual_reading(text):
            continue
        times[text] += 1
        rows.append(("tune" if digest[0] % 2 else "final", "M" if before else "S", text, "'".join(reading),
                     re.sub(r"\s", " ", before)))
    random.Random(2).shuffle(rows)
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "start-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"st{k:05}\t" + "\t".join(row) + "\n")
    print(json.dumps({"kept": len(rows), "counts": collections.Counter(r[0] + "/" + r[1] for r in rows)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
