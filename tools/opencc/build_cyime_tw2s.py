"""Build assets/rime_chinese/opencc/CyimeTWRev.txt: what 繁体输出 shows, back to the words the dictionary has.

OpenCC's t2s knows nothing of the forms only Taiwan writes: 看著, 睡著了, 揹包, 暱稱, 想像 stay as they are. The keyboard turns
its traditional text back into simplified text to learn a pick, to look up associations and to give the models the text
before the cursor, and 注音 and 仓颉 show simplified text with the same table, so 看着 came out as 看著.

Every word of rime_ice goes to traditional (cyime_s2tw.json) and back (cyime_t2s.json without this table); where that does not
return the word, the pair is needed:
- a character that no simplified word of any weight has (揹 暱 簷) or that is nearly always the other one (著 -> 着) is one
  line for the character, and the words that keep it (著作, 名著) are lines of their own;
- the rest are words of at least MIN_WEIGHT.
Two simplified words that look the same in traditional: the more common one.

    pip install opencc; python3 tools/opencc/build_cyime_tw2s.py [--check]
"""
from __future__ import annotations

import argparse
import collections
import gzip
import json
import shutil
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "app/src/main/assets/rime_chinese/opencc"
TABLE = "CyimeTWRev.txt"
MIN_WEIGHT = 300
# 仓颉、注音 type the character itself: both stay on offer there, the first is what a text gets.
BOTH = {"著": "着 著"}


def words() -> dict[str, int]:
    weights: dict[str, int] = {}
    for name in ("base", "ext"):
        with gzip.open(ROOT / f"app/data/rime_ice_{name}_weights.tsv.gz", "rt", encoding="utf-8") as lines:
            for line in lines:
                fields = line.rstrip("\n").split("\t")
                if len(fields) == 3:
                    weights[fields[0]] = max(weights.get(fields[0], 0), int(float(fields[2])))
    return weights


def table() -> dict[str, str]:
    import opencc

    weights = words()
    order = sorted(weights, key=lambda word: (-weights[word], word))
    with tempfile.TemporaryDirectory() as work:
        for path in OUT.iterdir():
            if path.is_file():
                shutil.copy(path, work)
        config = json.loads((OUT / "cyime_t2s.json").read_text(encoding="utf-8"))
        text = json.dumps(config).replace(json.dumps({"type": "text", "file": TABLE}) + ", ", "")
        assert TABLE not in text
        (Path(work) / "plain_t2s.json").write_text(text, encoding="utf-8")
        shown = opencc.OpenCC(str(OUT / "cyime_s2tw.json")).convert("\n".join(order)).split("\n")
        back = opencc.OpenCC(str(Path(work) / "plain_t2s.json")).convert("\n".join(shown)).split("\n")
    assert len(order) == len(shown) == len(back)
    source: dict[str, str] = {}  # traditional -> the most common word that shows so
    for word, form in zip(order, shown):
        source.setdefault(form, word)
    got = dict(zip(shown, back))

    pairs, kept = collections.Counter(), collections.Counter()
    for form, word in source.items():
        for character in set(word):
            kept[character] += weights[word]
        if got[form] != word and len(got[form]) == len(word):
            for a, b in zip(got[form], word):
                if a != b:
                    pairs[a, b] += weights[word]
    characters: dict[str, str] = {}
    for (a, b), count in pairs.most_common():
        if a not in characters and count >= MIN_WEIGHT and count > 20 * kept[a]:
            characters[a] = b
    result = {a: BOTH.get(a, b) for a, b in characters.items()}

    def by_table(form: str) -> str:
        text, i = "", 0
        while i < len(form):
            for length in range(min(8, len(form) - i), 0, -1):
                if form[i:i + length] in result:
                    text += result[form[i:i + length]].split(" ")[0]
                    break
            else:
                length = 1
                text += got.get(form, "")[i:i + 1] if len(got.get(form, "")) == len(form) else form[i]
            i += length
        return text

    # Misspelled words of the dictionary, 着 for 著; 看着书, 要着急 are right.
    wrong = ("显着", "编着", "名着", "原着", "土着", "卓着", "昭着", "巨着", "专着")
    for form in sorted(source, key=lambda f: (len(f), f)):
        word = source[form]
        if any(bad in word for bad in wrong):
            continue
        if len(form) > 1 and weights[word] >= (1 if any(c in characters for c in form) else MIN_WEIGHT) and by_table(form) != word:
            result[form] = word
    # Text already simplified stays (显著, 著称), whatever is asked twice or was typed before 繁体输出 was on.
    for word in sorted(weights, key=lambda w: (len(w), w)):
        if len(word) > 1 and "著" in word and word not in source and by_table(word) != got.get(word, word):
            result[word] = word
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true", help="only compare with the table in the assets")
    args = parser.parse_args()
    entries = table()
    text = "".join(f"{key}\t{value}\n" for key, value in sorted(entries.items(), key=lambda item: item[0].encode()))
    if args.check:
        if (OUT / TABLE).read_text(encoding="utf-8") != text:
            raise SystemExit(f"{TABLE} is out of date")
        return
    (OUT / TABLE).write_text(text, encoding="utf-8")
    print(len(entries), "lines")


if __name__ == "__main__":
    main()
