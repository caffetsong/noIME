"""Build the public evaluation set of everyday spoken Chinese (平常说话): family, friends, work, quarrels, comforting.

CrossWOZ and KdConv are task and topic talk (hotels, films), build_formal_set.py is written text; neither says how the
keyboard does on what people say to each other all day. Source: the subtitles of CPED (github.com/scutcyr/CPED,
Apache-2.0, Chen et al. 2022: 12 thousand dialogues of 40 television series), used for measurement only: nothing from it
may go into a dictionary, a model's training text or the app. The shipped sentence models are trained on LCCC, the second
one on CLUECorpusSmall; CPED is in neither.

A subtitle line marks pauses with spaces, so a case is a run of Han characters between spaces or punctuation, 2-20
characters, without a character's name (speakers.txt and what the lines call them by: the two-character given name),
whose dictionary reading equals pypinyin's (as in build_set.py). Halves by the same hash.

    python3 -I build_spoken_set.py CPED_REPO DICT_DIR OUT_DIR

Writes OUT_DIR/spoken-cases.tsv: id, half, group, text, pinyin, context. The group is the length: a 2-3, b 4-6, c 7-10,
d 11-14, e 15-20 characters. The context column is what the same speaker said just before in the same turn or, when the
run opens the turn, nothing: the text a phone user would have in the box.
"""
import csv
import re
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import HAN, contextual_reading, dictionary_reading, half, readings  # noqa: E402

MIN_CHARS, MAX_CHARS, CONTEXT = 2, 20, 48
RUN = re.compile(rf"(?<![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}])[{HAN}]+(?![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}])")
TITLES = {"老师", "医生", "校长", "表姐", "舍友", "朋友", "果然"}  # called by a word everybody says
GROUPS = ((3, "a"), (6, "b"), (10, "c"), (14, "d"), (20, "e"))


def names(repo):
    """Full names, and the given names of three-character ones (莫愁 of 罗莫愁), that the series' characters go by."""
    out = set()
    for part in ("train", "valid", "test"):
        with open(repo / f"data/CPED/{part}_split.csv", encoding="utf-8-sig", newline="") as f:
            for r in csv.DictReader(f):
                name = "".join(re.findall(f"[{HAN}]", r["Speaker"]))
                if len(name) >= 2 and r["Speaker"] != "其他":
                    out.add(name)
                    if len(name) == 3:
                        out.add(name[1:])
    return out - TITLES


def main():
    repo, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    called = names(repo)
    named = re.compile("|".join(sorted(map(re.escape, called), key=len, reverse=True)))
    seen, rows, stats = set(), [], Counter()
    for part in ("train", "valid", "test"):
        with open(repo / f"data/CPED/{part}_split.csv", encoding="utf-8-sig", newline="") as f:
            for r in csv.DictReader(f):
                text = r["Utterance"].strip()
                stats["utterances"] += 1
                for m in RUN.finditer(text):
                    run = m.group()
                    if not MIN_CHARS <= len(run) <= MAX_CHARS:
                        continue
                    stats["runs"] += 1
                    if run in seen:
                        stats["duplicate"] += 1
                        continue
                    seen.add(run)
                    if named.search(run):
                        stats["name"] += 1
                        continue
                    mine = dictionary_reading(run, words, chars)
                    if mine is None or mine != contextual_reading(run):
                        stats["reading"] += 1
                        continue
                    group = next(g for n, g in GROUPS if len(run) <= n)
                    context = re.sub(r"\s+", "，", text[:m.start()].strip())[-CONTEXT:]
                    rows.append((half(run), group, run, "'".join(mine), context + "，" if context else ""))
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "spoken-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"sp{k:06}\t" + "\t".join(row) + "\n")
    print(dict(stats), len(rows), sorted(Counter((r[0], r[1]) for r in rows).items()))


if __name__ == "__main__":
    main()
