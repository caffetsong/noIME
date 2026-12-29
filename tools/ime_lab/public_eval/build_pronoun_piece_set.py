"""Build the 「单打他/她/它」 set: a piece of a message (1-3 Han characters) with 他, 她 or 它 in it, typed after the message's text
before it, and which one the same person typed last.

People do not type whole sentences only: 你知道｜她的｜电影吗. build_pronoun_set.py has the whole clauses, build_piece_set.py the pieces of
any kind. Same sources and licence as build_dialog_set.py (KdConv, CrossWOZ; measurement only: nothing from it may go into a
dictionary, training text or the app), the same reading filters. One place of each message, cut at word boundaries (jieba).

    pip install jieba==0.42.1 pypinyin
    python3 -I build_pronoun_piece_set.py REPOS_DIR DICT_DIR OUT_DIR

OUT_DIR gets pronoun-piece-cases.tsv, the columns of build_pronoun_set.py. group: 接 the text before ends in a Han character,
标点 in something else, 开头 the box is empty (context: the person's previous message, with U+001D). The half goes by the dialogue.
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
from build_pronoun_set import OWN  # noqa: E402
from build_set import HAN, contextual_reading, dictionary_reading, readings  # noqa: E402

RUN = re.compile(rf"[{HAN}]+")
TIMES = 150  # of one piece in one group, 他的 她的 它的 together: ta and tade are most of what is typed, but not all of the set


def main():
    repos, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    jieba.setLogLevel(logging.ERROR)
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    rows, times = [], collections.Counter()
    for _, turns in dialogues(repos):
        digest = hashlib.sha256(("ta" + "\n".join(turns)).encode()).digest()
        choose = random.Random(digest)
        last = ["-", "-"]
        for i, turn in enumerate(turns):
            turn = re.sub(r"\s+", " ", turn).strip()
            places = []
            for run in RUN.finditer(turn):
                pieces, at = jieba.lcut(run.group()), run.start()
                cuts = [at + sum(map(len, pieces[:k])) for k in range(len(pieces) + 1)]
                places += [(s, e) for s in cuts for e in cuts if s < e <= s + 3 and OWN.search(turn, s, e)
                           and OWN.search(turn[max(0, s - 1):e + 2]) and OWN.search(turn[s:e])]
            if places:
                start, end = choose.choice(places)
                text, before = turn[start:end], turn[:start]
                group = "开头" if not before else "接" if re.search(rf"[{HAN}]$", before) else "标点"
                typed = OWN.findall(before)
                reading = dictionary_reading(text, words, chars)
                same = group, re.sub("[她它]", "他", text)
                if times[same] < TIMES and reading is not None and reading == contextual_reading(text):
                    times[same] += 1
                    if not before:
                        before = turns[i - 2].strip()[-32:] + "\x1d" if i > 1 else ""
                    rows.append(("tune" if digest[0] % 2 else "final", group, text, "'".join(reading), re.sub(r"\s", " ", before)
                                 if "\x1d" not in before else re.sub(r"[\t\r\n]", " ", before), typed[-1] if typed else last[i % 2]))
            own = OWN.findall(turn)
            if own:
                last[i % 2] = own[-1]
    random.Random(1).shuffle(rows)
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "pronoun-piece-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\tlast\n")
        for k, row in enumerate(rows, 1):
            f.write(f"pp{k:05}\t" + "\t".join(row) + "\n")
    kinds = collections.Counter((r[0], r[1], "none" if r[5] == "-" else "same" if r[5] == OWN.findall(r[2])[-1] else "other") for r in rows)
    print(json.dumps({"kept": len(rows), **{"/".join(k): v for k, v in sorted(kinds.items())}}, ensure_ascii=False))


if __name__ == "__main__":
    main()
