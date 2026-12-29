"""Build the 「他/她/它」 sentence set: clauses with one of them, and which one the same person used last.

Same sources, filters and tune/final split as build_dialog_set.py (KdConv and CrossWOZ, Apache-2.0, measurement only: nothing
from them may go into a dictionary, training text or the app). A clause is 4-14 Han characters between marks, anywhere in a
turn, with 他, 她 or 它 as a word of its own (not 其他, 其它, 吉他).

    python3 -I build_pronoun_set.py REPOS_DIR DICT_DIR OUT_DIR

OUT_DIR gets pronoun-cases.tsv: id, half, group, text, pinyin, context, last. context is what the keyboard has before the
clause: the last 16 characters of the same turn, or in an empty box the last 32 of the person's previous message with U+001D
after them (PreviousMessage.kt). last is the 他/她/它 this person typed last in the dialogue before the clause, "-" for none.
"""
import json
import re
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_dialog_set import dialogues  # noqa: E402
from build_set import HAN, MAX_CHARS, MIN_CHARS, contextual_reading, dictionary_reading, half, readings  # noqa: E402

RUN = re.compile(rf"(?<![0-9A-Za-z{HAN}])[{HAN}]+(?![0-9A-Za-z{HAN}])")
OWN = re.compile("(?<![吉维排利])(?<!(?<![尤与极])其)[他她它](?![人乡]|妈(?!妈))")  # as PronounAt in recent_pronoun.h


def main():
    repos, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    seen, rows = set(), []
    for group, turns in dialogues(repos):
        last = ["-", "-"]
        for i, turn in enumerate(turns):
            turn = re.sub(r"\s+", " ", turn).strip()
            for m in RUN.finditer(turn):
                text = m.group(0)
                own = OWN.findall(text)
                if own and MIN_CHARS <= len(text) <= MAX_CHARS:
                    before = turn[:m.start()][-16:] or (turns[i - 2].strip()[-32:] + "\x1d" if i > 1 else "")
                    key = (text, last[i % 2])
                    if key not in seen:  # one copy of a sentence for each 他/她/它 before it
                        seen.add(key)
                        mine = dictionary_reading(text, words, chars)
                        if mine is not None and mine == contextual_reading(text):
                            rows.append((half(text), group, text, "'".join(mine), re.sub(r"[\t\r\n]", " ", before), last[i % 2]))
                if own:
                    last[i % 2] = own[-1]
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "pronoun-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\tlast\n")
        for k, row in enumerate(rows, 1):
            f.write(f"pr{k:05}\t" + "\t".join(row) + "\n")
    kinds = Counter((r[0], r[1], "none" if r[5] == "-" else "same" if r[5] == OWN.findall(r[2])[0] else "other") for r in rows)
    print(len(rows), {"/".join(k): v for k, v in sorted(kinds.items())})


if __name__ == "__main__":
    main()
