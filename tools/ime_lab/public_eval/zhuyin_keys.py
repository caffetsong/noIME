#!/usr/bin/env python3
"""Keys of the 注音 (大千) schema for the sentence sets: adds, to a file of keys.py, what a typist on that keyboard presses.

    python3 -I zhuyin_keys.py KEYS.tsv OUT.tsv --schema cyime_zhuyin.schema.yaml --mcbopomofo McBopomofo/Source/Data \
        --opencc app/src/main/assets/rime_chinese/opencc/cyime_s2tw.json

OUT: id, keys with every tone (space = first tone), keys without tones, keys with the tones of 普通话. SentenceEvalProbe reads
it with -Dzhuyin.keys=OUT -Dzhuyin.tones=typed|none|mainland, schema cyime_zhuyin.
Tones: the reading McBopomofo lists for the word (BPMFMappings.txt; of several the one nearest to pypinyin's), and for a
character in no such word pypinyin's tone when BPMFBase.txt has it for that syllable, else its first one there.
"""
import argparse
import collections
import re
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0] + "/../../zhuyin")
MARK = {"ˊ": 2, "ˇ": 3, "ˋ": 4, "˙": 5}
TONE_KEYS = {1: " ", 2: "6", 3: "3", 4: "4", 5: "7"}


def speller(schema):
    """The schema's own spelling rules, without the ones that add tones and initials: 拼音 -> 大千 keys."""
    text = open(schema, encoding="utf-8").read()
    rules = re.findall(r"^    - xform/(.*)/(.*)/$", text, re.M)
    source, keys = re.search(r"xlit\|([^|]+)\|([^|]+)\|'", text).groups()
    table = str.maketrans(source, keys)
    rules = [(re.compile(a), re.sub(r"\$(\d)", r"\\\1", b)) for a, b in rules]

    def spell(syllable):
        for a, b in rules:
            syllable = a.sub(b, syllable)
        return syllable.translate(table)
    return spell


def main():
    p = argparse.ArgumentParser()
    p.add_argument("keys")
    p.add_argument("out")
    p.add_argument("--schema", required=True)
    p.add_argument("--mcbopomofo", required=True)
    p.add_argument("--opencc", required=True)
    a = p.parse_args()
    import opencc
    from build_cyime_tw import pinyin
    from pypinyin import Style, lazy_pinyin
    s2tw = opencc.OpenCC(a.opencc)
    spell = speller(a.schema)
    same = lambda s: s.replace("lue", "lve").replace("nue", "nve")

    def tone(b):
        return MARK.get(b[-1], MARK.get(b[0], 1))
    chars, words = collections.defaultdict(list), collections.defaultdict(list)
    for line in open(a.mcbopomofo + "/BPMFBase.txt", encoding="utf-8"):
        f = line.split()
        if len(f) >= 2 and len(f[0]) == 1 and pinyin(f[1]):
            chars[f[0], same(pinyin(f[1]))].append(tone(f[1]))
    for line in open(a.mcbopomofo + "/BPMFMappings.txt", encoding="utf-8"):
        f = line.split()
        if 2 <= len(f[0]) <= 6 and len(f) == len(f[0]) + 1 and all(pinyin(b) for b in f[1:]):
            words[f[0]].append(([same(pinyin(b)) for b in f[1:]], [tone(b) for b in f[1:]]))
    rows = [l.rstrip("\n").split("\t") for l in open(a.keys, encoding="utf-8")][1:]
    kept = 0
    with open(a.out, "w", encoding="utf-8", newline="\n") as out:
        out.write("id\ttyped\tnone\tmainland\n")
        for r in rows:
            syllables = [same(s) for s in r[2].split("'")]
            text = s2tw.convert(r[1])
            if len(text) != len(syllables):
                continue
            said = [int(t[-1]) if t[-1].isdigit() else 5 for t in
                    lazy_pinyin(r[1], style=Style.TONE3, neutral_tone_with_five=True, errors=lambda x: ["x5"] * len(x))]
            if len(said) != len(text):
                continue
            tones, i = [], 0
            while i < len(text):
                for n in range(min(6, len(text) - i), 1, -1):
                    found = [t for s, t in words.get(text[i:i + n], ()) if s == syllables[i:i + n]]
                    if found:
                        tones += max(found, key=lambda t: sum(x == y for x, y in zip(t, said[i:i + n])))
                        i += n
                        break
                else:
                    known = chars.get((text[i], syllables[i]), [])
                    tones.append(said[i] if said[i] in known or not known else known[0])
                    i += 1
            codes = [spell(s) for s in syllables]
            out.write("\t".join([r[0], "".join(c + TONE_KEYS[t] for c, t in zip(codes, tones)), "".join(codes),
                                 "".join(c + TONE_KEYS[t] for c, t in zip(codes, said))]) + "\n")
            kept += 1
    print(kept, "of", len(rows), file=sys.stderr)


if __name__ == "__main__":
    main()
