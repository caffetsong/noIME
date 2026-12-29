"""Build the public sentence evaluation set (独立整句评测) from CrossWOZ dialogue text.

Source: the CrossWOZ user and system utterances that ConvLab-3 ships as NLG templates
(PyPI `convlab` 3.0.1 sdist, Apache-2.0; CrossWOZ itself is Apache-2.0, Zhu et al. 2020).
Slot placeholders such as [Inform+酒店+名称] are cut out; only the Han clauses between
punctuation and placeholders are kept. Used for measurement only: nothing from it may go
into a dictionary, a model's training text or the app.

A clause is kept when
  * it is 4-14 Han characters, not touching a digit or Latin letter (so "1小时-3" pieces are dropped);
  * every character has a reading, and the dictionary's greedy reading (prepare_data.readings, the same
    as the older public sets) agrees with pypinyin's contextual reading for every syllable, so the
    gold pinyin is not a polyphone guess;
  * it was not seen before (exact text).
Clauses are split into "tune" and "final" halves by a hash of the text (tune for choosing parameters,
final for the before/after numbers only).

    python3 -I build_set.py CONVLAB_SDIST.tar.gz DICT_DIR OUT_DIR

DICT_DIR: the prepared rime_ice tables (WORK/chinese/build/generated/chinese-assets/rime_ice of
host_replay/cloud_setup.sh: base/ext/8105.dict.yaml under cn_dicts). OUT_DIR gets cases.tsv
(id, half, group, text, pinyin with ' between syllables) and manifest.json, and long-cases.tsv: whole messages of
several clauses typed without the punctuation between them, 15-28 characters, as people do on a phone; longer-cases.tsv:
the same of 29-60 characters (2026-12-26: past 36 the pause used to refine nothing, and no set was long enough to show it).
"""
import hashlib
import json
import re
import sys
import tarfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "ngram"))
from prepare_data import greedy_tokens, readings  # noqa: E402

from pypinyin import Style, lazy_pinyin  # noqa: E402

HAN = r"㐀-䶿一-鿿〇"
RUN = re.compile(rf"(?<![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}])[{HAN}]+(?![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}])")
PLACEHOLDER = re.compile(r"\[[^\]]*\]")
FILES = {
    "user": ("auto_user_template_nlg.json", "manual_user_template_nlg.json"),
    "system": ("auto_system_template_nlg.json", "manual_system_template_nlg.json"),
}
MIN_CHARS, MAX_CHARS, SEED = 4, 14, "20261222"
LONG_MIN, LONG_MAX = 15, 28
LONGER_MIN, LONGER_MAX = 29, 60
# Not beside a placeholder: "[酒店]的评分是" without the name is no message anyone types.
WHOLE = re.compile(rf"(?<![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}|])[{HAN}]+(?![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}|])")
BETWEEN = re.compile(rf"(?<=[{HAN}])[，。、！？；：,!?;:~～…\s]+(?=[{HAN}])")


def utterances(sdist):
    with tarfile.open(sdist) as tar:
        names = {Path(m.name).name: m for m in tar.getmembers() if "/nlg/template/crosswoz/" in m.name}
        for group, files in FILES.items():
            for name in files:
                data = json.load(tar.extractfile(names[name]))
                for items in data.values():
                    for text in items if isinstance(items, list) else ():
                        yield group, text


def dictionary_reading(text, words, chars):
    out = []
    for token in greedy_tokens(text, words):
        if token in words:
            out += words[token][0].split()
        elif token in chars:
            out.append(chars[token][0])
        else:
            return None
    return out if len(out) == len(text) else None


def contextual_reading(text):
    out = lazy_pinyin(text, style=Style.NORMAL, v_to_u=False, errors=lambda s: [None] * len(s))
    return [s.replace("ü", "v") if s else None for s in out]


def half(text):
    return "tune" if hashlib.sha256((SEED + text).encode()).digest()[0] % 2 == 0 else "final"


def long_cases(sdist, words, chars, path, fewest, most, prefix):
    seen, rows = set(), []
    for group, text in utterances(sdist):
        for run in WHOLE.findall(BETWEEN.sub("", PLACEHOLDER.sub("|", text))):
            if not fewest <= len(run) <= most or run in seen:
                continue
            seen.add(run)
            mine = dictionary_reading(run, words, chars)
            if mine is not None and mine == contextual_reading(run):
                rows.append((half(run), group, run, "'".join(mine)))
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\n")
        for k, row in enumerate(rows, 1):
            f.write(f"{prefix}{k:05}\t" + "\t".join(row) + "\n")
    return len(rows)


def main():
    sdist, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    seen, rows = set(), []
    stats = {"utterances": 0, "clauses": 0, "duplicate": 0, "no_reading": 0, "reading_disagrees": 0}
    for group, text in utterances(sdist):
        stats["utterances"] += 1
        for run in RUN.findall(PLACEHOLDER.sub("|", text)):
            if not MIN_CHARS <= len(run) <= MAX_CHARS:
                continue
            stats["clauses"] += 1
            if run in seen:
                stats["duplicate"] += 1
                continue
            seen.add(run)
            mine = dictionary_reading(run, words, chars)
            if mine is None:
                stats["no_reading"] += 1
                continue
            if mine != contextual_reading(run):
                stats["reading_disagrees"] += 1
                continue
            rows.append((half(run), group, run, "'".join(mine)))
    out_dir.mkdir(parents=True, exist_ok=True)
    counts = {}
    with open(out_dir / "cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\n")
        for k, (part, group, run, pinyin) in enumerate(rows, 1):
            f.write(f"cw{k:05}\t{part}\t{group}\t{run}\t{pinyin}\n")
            counts[f"{part}/{group}"] = counts.get(f"{part}/{group}", 0) + 1
    long = long_cases(sdist, words, chars, out_dir / "long-cases.tsv", LONG_MIN, LONG_MAX, "cl")
    longer = long_cases(sdist, words, chars, out_dir / "longer-cases.tsv", LONGER_MIN, LONGER_MAX, "cx")
    digest = hashlib.sha256((out_dir / "cases.tsv").read_bytes()).hexdigest()
    manifest = {"source": "CrossWOZ via ConvLab-3 3.0.1 sdist (PyPI convlab, Apache-2.0)",
                "sdist_sha256": hashlib.sha256(sdist.read_bytes()).hexdigest(), "seed": SEED,
                "chars": [MIN_CHARS, MAX_CHARS], "stats": stats, "kept": len(rows), "counts": counts, "long": long, "longer": longer,
                "cases_sha256": digest}
    (out_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(json.dumps(manifest, ensure_ascii=False))


if __name__ == "__main__":
    main()
