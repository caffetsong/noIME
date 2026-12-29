"""Words put right, or put in, in the middle of a sentence that stands there already (2026-12-26).

What people do most after a wrong sentence went in: the cursor goes back behind the wrong word, the word is deleted and typed
again. From the cases of build_set.py or build_spoken_set.py (measurement only, as those).

    python3 build_middle_set.py CASES.tsv OUT.tsv [--gap | --start | --all] [--wrong OUT-*.tsv --schema NAME [--tail]]
    python3 build_middle_set.py --sample CASES.tsv SPOKEN-CASES.tsv SENTENCES.tsv    3000 sentences of 6-16 characters of each and half

One word of each sentence (jieba's cut, 1-4 characters, chosen by the sentence's hash, not the last one: something follows it):
the case is the word, its context the text before the cursor, U+001C, and the text after it. Groups: 1, 2, 3 (3 or 4) characters.
--gap: the next word is not there yet either (the first of two words put in): what follows does not follow this one.
--start: the first word of the sentence, with nothing before it. --all: a case of each kind, told apart by the group: any, gap, start.
--wrong: only the words the engine got wrong when the whole sentence was typed (run.sh outputs of SCHEMA over the same cases):
each run of wrong characters, widened to whole words; the text around it is right. What stood there wrong follows after another
U+001C: the user has just deleted it. --tail: the user went back from the end of the sentence instead, deleted everything down to
the first wrong word, and types all of it again.
"""
import argparse
import hashlib
import sys

import jieba

jieba.setLogLevel(60)


def spans(text):
    at, out = 0, []
    for word in jieba.cut(text, HMM=False):
        out.append((at, at + len(word)))
        at += len(word)
    return out


def sample(paths, out):
    rows = []
    for path in paths:
        lines = [line.rstrip("\n").split("\t") for line in open(path, encoding="utf-8")][1:]
        for half in ("tune", "final"):
            fit = [r for r in lines if r[1] == half and 6 <= len(r[3]) <= 16]
            fit.sort(key=lambda r: hashlib.sha256(("1226" + r[0]).encode()).hexdigest())
            rows += [r[:5] + [r[5] if len(r) > 5 else ""] for r in fit[:3000]]
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n" + "".join("\t".join(r) + "\n" for r in rows))
    print(len(rows), "sentences")


def main():
    if sys.argv[1] == "--sample":
        return sample(sys.argv[2:-1], sys.argv[-1])
    p = argparse.ArgumentParser()
    p.add_argument("cases")
    p.add_argument("out")
    p.add_argument("--gap", action="store_true")
    p.add_argument("--start", action="store_true")
    p.add_argument("--all", action="store_true")
    p.add_argument("--schema")
    p.add_argument("--tail", action="store_true")
    p.add_argument("--wrong", nargs="+")
    a = p.parse_args()
    rows = [line.rstrip("\n").split("\t") for line in open(a.cases, encoding="utf-8")][1:]
    first = {}
    if a.wrong:
        for name in a.wrong:
            for line in open(name, encoding="utf-8"):
                f = line.rstrip("\n").split("\t")
                if f[0] == a.schema:
                    first[f[1]] = f[5]
    kept = 0
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for r in rows:
            text, codes, before = r[3], r[4].split("'"), r[5] if len(r) > 5 else ""
            words = spans(text)
            chosen = []
            if a.all:
                for kind in ("any", "gap", "start"):
                    last = len(words) - (2 if kind == "gap" else 1)
                    fit = [k for k in range(kind != "start", 1 if kind == "start" else last) if words[k][1] - words[k][0] <= 4 and k < last]
                    if not fit:
                        continue
                    k = fit[int(hashlib.sha256(text.encode()).hexdigest(), 16) % len(fit)]
                    i, j = words[k]
                    after = text[words[k + 1][1] if kind == "gap" else j:]
                    f.write("\t".join([f"{r[0]}-{i}{kind[0]}", r[1], kind, text[i:j], "'".join(codes[i:j]), before + text[:i] + "\x1c" + after]) + "\n")
                    kept += 1
                continue
            if a.wrong:
                got = first.get(r[0], "")
                if len(got) != len(text) or got == text:
                    continue
                wrong = [i for i in range(len(text)) if got[i] != text[i]]
                at = 0
                while at < len(wrong):
                    end = at
                    while end + 1 < len(wrong) and wrong[end + 1] == wrong[end] + 1:
                        end += 1
                    inside = [w for w in words if w[1] > wrong[at] and w[0] <= wrong[end]]
                    chosen.append((inside[0][0], inside[-1][1]))
                    while at < len(wrong) and wrong[at] < chosen[-1][1]:
                        at += 1
            else:
                least = 0 if a.start else 1
                last = len(words) - (2 if a.gap else 1)
                fit = [k for k in range(least, 1 if a.start else last) if words[k][1] - words[k][0] <= 4 and k < last]
                if not fit:
                    continue
                chosen.append(words[fit[int(hashlib.sha256(text.encode()).hexdigest(), 16) % len(fit)]])
            if a.tail:
                chosen = [(chosen[0][0], len(text))]
            for i, j in chosen:
                after = text[j:]
                if a.gap:
                    after = text[next(w[1] for w in words if w[0] == j):]
                if not (after or a.tail) or j - i > (16 if a.tail else 8):
                    continue
                if a.wrong:
                    after += "\x1c" + got[i:j]
                f.write("\t".join([f"{r[0]}-{i}", r[1], str(min(3, j - i)), text[i:j], "'".join(codes[i:j]),
                                   before + text[:i] + "\x1c" + after]) + "\n")
                kept += 1
    print(kept, "cases")


if __name__ == "__main__":
    sys.exit(main())
