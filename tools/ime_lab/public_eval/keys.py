"""Make the probe's input from cases.tsv: id, text, full pinyin, 小鹤双拼 keys (9/14-key digits are made in Java).

    python3 -I keys.py CASES.tsv OUT.tsv [--half final|tune|all] [--every N]

--every N keeps every N-th case (quick runs); the full set is the default.
"""
import argparse

INITIALS = {"zh": "v", "ch": "i", "sh": "u"}
FINALS = {"iu": "q", "ei": "w", "uan": "r", "ue": "t", "ve": "t", "un": "y", "uo": "o", "ie": "p",
          "ong": "s", "iong": "s", "ai": "d", "en": "f", "eng": "g", "ang": "h", "an": "j", "ing": "k",
          "uai": "k", "iang": "l", "uang": "l", "ou": "z", "ia": "x", "ua": "x", "ao": "c", "ui": "v", "v": "v",
          "in": "b", "iao": "n", "ian": "m", "a": "a", "o": "o", "e": "e", "i": "i", "u": "u"}


def flypy(syllable, short=False):
    if syllable[0] in "aeo":  # no initial: a→aa, ai→ai, ang→ah, er→er
        if len(syllable) == 1:
            return syllable * 2
        if len(syllable) == 2:
            return syllable
        return syllable[0] + FINALS[syllable]
    initial = syllable[:2] if syllable[:2] in INITIALS else syllable[0]
    final = syllable[len(initial):]
    if short and not final:  # build_shorthand_set.py: a syllable typed by its initial has no 双拼 code; a filler keeps the column's width
        return initial[0] * 2
    if final not in FINALS:  # n, ng, m (嗯, 呒): no 双拼 code
        return None
    return INITIALS.get(initial, initial) + FINALS[final]  # ju, que, xuan, yun: written u is ü, same key


def main():
    p = argparse.ArgumentParser()
    p.add_argument("cases")
    p.add_argument("out")
    p.add_argument("--half", default="final")
    p.add_argument("--every", type=int, default=1)
    p.add_argument("--short", action="store_true")
    p.add_argument("--mixed", action="store_true")  # build_mixed_set.py: English words have no 双拼 code; full pinyin and 14 keys only
    a = p.parse_args()
    rows = [l.rstrip("\n").split("\t") for l in open(a.cases, encoding="utf-8")][1:]
    rows = [r for r in rows if a.half == "all" or r[1] == a.half][::a.every]
    kept = 0
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        context = len(rows[0]) > 5 if rows else False  # build_context_set.py: the text before the clause; build_pronoun_set.py: and the pronoun before it
        f.write("id\ttext\tpinyin\tflypy\tgroup" + ("\tcontext" if context else "") + ("\tlast" if rows and len(rows[0]) > 6 else "") + "\n")
        for r in rows:
            codes = ["xx" if a.mixed else flypy(s, a.short) for s in r[4].split("'")]
            if None in codes:
                continue
            f.write("\t".join([r[0], r[3], r[4], "".join(codes), r[2]] + r[5:7]) + "\n")
            kept += 1
    print(kept, "cases")


if __name__ == "__main__":
    main()
