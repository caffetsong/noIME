"""Build the 「带前文」 sentence set: CrossWOZ clauses that follow other text of the same utterance.

Same source, filters and tune/final split as build_set.py (a clause here has the same half as there). For each kept clause
that is not the first piece of its utterance, the context is the utterance's text before it, back to the nearest slot
placeholder, with its punctuation ("你好，我想找一家餐馆，" before "最好在三里屯附近"). Kept when the context has at least
4 Han characters. Measurement only, like build_set.py: nothing from it may go into a dictionary, training text or the app.

    python3 -I build_context_set.py CONVLAB_SDIST.tar.gz DICT_DIR OUT_DIR

OUT_DIR gets context-cases.tsv: id, half, group, text, pinyin, context (keys.py passes the context column through).
"""
import hashlib
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import (HAN, MAX_CHARS, MIN_CHARS, PLACEHOLDER, RUN, SEED, contextual_reading,  # noqa: E402
                       dictionary_reading, half, readings, utterances)

MIN_CONTEXT = 4


def main():
    sdist, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    seen, rows = set(), []
    stats = {"utterances": 0, "clauses": 0, "first_piece": 0, "short_context": 0, "duplicate": 0, "no_reading": 0,
             "reading_disagrees": 0}
    han = re.compile(f"[{HAN}]")
    for group, text in utterances(sdist):
        stats["utterances"] += 1
        flat = PLACEHOLDER.sub("|", text)
        for m in RUN.finditer(flat):
            run = m.group(0)
            if not MIN_CHARS <= len(run) <= MAX_CHARS:
                continue
            stats["clauses"] += 1
            before = flat[:m.start()]
            context = before[before.rfind("|") + 1:].strip()
            if not context:
                stats["first_piece"] += 1
                continue
            if len(han.findall(context)) < MIN_CONTEXT:
                stats["short_context"] += 1
                continue
            if (context, run) in seen:
                stats["duplicate"] += 1
                continue
            seen.add((context, run))
            mine = dictionary_reading(run, words, chars)
            if mine is None:
                stats["no_reading"] += 1
                continue
            if mine != contextual_reading(run):
                stats["reading_disagrees"] += 1
                continue
            rows.append((half(run), group, run, "'".join(mine), re.sub(r"\s+", " ", context).strip()))
    out_dir.mkdir(parents=True, exist_ok=True)
    counts = {}
    with open(out_dir / "context-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, (part, group, run, pinyin, context) in enumerate(rows, 1):
            f.write(f"cx{k:05}\t{part}\t{group}\t{run}\t{pinyin}\t{context}\n")
            counts[f"{part}/{group}"] = counts.get(f"{part}/{group}", 0) + 1
    manifest = {"source": "CrossWOZ via ConvLab-3 3.0.1 sdist (PyPI convlab, Apache-2.0)",
                "sdist_sha256": hashlib.sha256(sdist.read_bytes()).hexdigest(), "seed": SEED,
                "chars": [MIN_CHARS, MAX_CHARS], "min_context": MIN_CONTEXT, "stats": stats, "kept": len(rows),
                "counts": counts,
                "cases_sha256": hashlib.sha256((out_dir / "context-cases.tsv").read_bytes()).hexdigest()}
    (out_dir / "context-manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1) + "\n",
                                                   encoding="utf-8")
    print(json.dumps(manifest, ensure_ascii=False))


if __name__ == "__main__":
    main()
