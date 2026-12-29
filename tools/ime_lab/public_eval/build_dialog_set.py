"""Build the 「聊天，接着上一句」 sentence set: the first clause of a turn, with the turns before it.

Sources, both Apache-2.0 and used for measurement only (nothing from them may go into a dictionary, training text or the
app): the dialogues of KdConv (github.com/thu-coai/KdConv, Zhou et al. 2020: film, music, travel) and CrossWOZ
(github.com/thu-coai/CrossWOZ, Zhu et al. 2020). A phone user sends one message, the text box is empty again, and the
keyboard has no text before the next one; this set asks what the previous messages would be worth as context.

A turn is kept when it opens with a clause of 4-14 Han characters (the same reading filters and tune/final split as
build_set.py) and the same person spoke before in the dialogue with at least 4 Han characters.

    python3 -I build_dialog_set.py REPOS_DIR DICT_DIR OUT_DIR

REPOS_DIR has the clones KdConv/ and CrossWOZ/. OUT_DIR gets dialog-cases.tsv: id, half, group, text, pinyin, context;
the context column holds three texts separated by U+001F: the same person's previous message, the other person's, and
everything the same person said before in the dialogue, joined as if sent one after another, its last HISTORY characters
(SentenceEvalProbe -Dcontext.pick=0, 1 or 2).
"""
import json
import re
import sys
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import HAN, MAX_CHARS, MIN_CHARS, contextual_reading, dictionary_reading, half, readings  # noqa: E402

OPENING = re.compile(rf"\s*([{HAN}]+)(?![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}])")
MIN_CONTEXT = 4
HISTORY = 128


def dialogues(repos):
    for topic in ("film", "music", "travel"):
        for part in ("train", "dev", "test"):
            for d in json.loads((repos / "KdConv/data" / topic / f"{part}.json").read_text(encoding="utf-8")):
                yield "kd", [m["message"] for m in d["messages"]]
    for part in ("train", "val", "test"):
        with zipfile.ZipFile(repos / f"CrossWOZ/data/crosswoz/{part}.json.zip") as z:
            for d in json.loads(z.read(f"{part}.json")).values():
                yield "cw", [m["content"] for m in d["messages"]]


def main():
    repos, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    han = re.compile(f"[{HAN}]")
    clean = lambda s: re.sub(r"\s+", " ", s).strip()
    seen, rows, stats = set(), [], {"turns": 0, "opening": 0, "duplicate": 0, "reading": 0}
    for group, turns in dialogues(repos):
        for i in range(2, len(turns)):
            stats["turns"] += 1
            m = OPENING.match(turns[i])
            if not m or not MIN_CHARS <= len(m.group(1)) <= MAX_CHARS or len(han.findall(turns[i - 2])) < MIN_CONTEXT:
                continue
            text = m.group(1)
            stats["opening"] += 1
            if text in seen:  # one copy of each sentence, as build_set.py
                stats["duplicate"] += 1
                continue
            seen.add(text)
            mine = dictionary_reading(text, words, chars)
            if mine is None or mine != contextual_reading(text):
                stats["reading"] += 1
                continue
            rows.append((half(text), group, text, "'".join(mine), clean(turns[i - 2]) + "\x1f" + clean(turns[i - 1])
                         + "\x1f" + "，".join(clean(t).rstrip("。！？!?.,， ") for t in turns[i % 2:i:2])[-HISTORY:] + "。"))
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "dialog-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            f.write(f"dg{k:05}\t" + "\t".join(row) + "\n")
    counts = {}
    for r in rows:
        counts[f"{r[0]}/{r[1]}"] = counts.get(f"{r[0]}/{r[1]}", 0) + 1
    print(json.dumps({"stats": stats, "kept": len(rows), "counts": counts}, ensure_ascii=False))


if __name__ == "__main__":
    main()
