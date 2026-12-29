"""Summarize FixupProbe output: what it takes to put a wrong sentence right.

    python3 -I fixup.py OUT.tsv[,OUT2.tsv ...] [NEW.tsv[,NEW2.tsv ...]] [--list N]

Per layout, over the clauses whose first candidate was wrong: how many needed a pick of part of the clause, and of
those how often the first candidate for the rest was right after the pause (and right after the pick, before the
pause), against the same keys typed afresh behind the same text; picks and places looked through per clause.
「好的变坏」: the rest was already right in the sentence shown before the pick and is wrong after it.
With two runs only clauses both have are counted, and those whose rest got right or wrong are listed.
"""
import sys

NAMES = {"t9_pinyin": "九键", "pinyin_14jian": "14 键", "rime_ice": "26 键全拼", "double_pinyin_flypy": "小鹤双拼", "double_pinyin_flypy_14jian": "14 键小鹤双拼"}
SAME = str.maketrans("她它祂", "他他他")


def load(paths):
    rows = {}
    for path in paths.split(","):
        for line in open(path, encoding="utf-8"):
            f = line.rstrip("\n").split("\t")
            if len(f) == 14:
                rows[f[0], f[1]] = f
    return rows


def picked(f):
    """A part was picked and something was left."""
    return f[3] == "0" and f[7] != ""


def report(rows, keys):
    for schema, name in NAMES.items():
        all_ = [rows[k] for k in keys if k[0] == schema]
        if not all_:
            continue
        wrong = [f for f in all_ if f[3] == "0"]
        part = [f for f in wrong if picked(f)]
        n = max(1, len(part))
        done = [f for f in wrong if int(f[4]) > 0]
        after = sum(f[9] == "1" for f in part)
        spoilt = sum(len(f[13]) == len(f[2]) and f[13].endswith(f[7]) and f[9] != "1" for f in part)
        kept = sum(len(f[13]) == len(f[2]) and f[13].endswith(f[7]) for f in part)
        print(f"{name}\t{len(all_)} 句\t首选错 {len(wrong)}\t先选一段的 {len(part)}\t剩下的首选对：刚选完 {sum(f[8] == '1' for f in part)}"
              f"、停一下 {after}（{100 * after / n:.1f}%）、重新打 {sum(f[11] == '1' for f in part)}\t好的变坏 {spoilt} / {kept}\t"
              f"改对一句平均选 {sum(int(f[4]) for f in done) / max(1, len(done)):.2f} 次、翻 {sum(int(f[5]) for f in done) / max(1, len(done)):.1f} 个\t改不出 {len(wrong) - len(done)}")


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    show = int(sys.argv[sys.argv.index("--list") + 1]) if "--list" in sys.argv else 0
    if show:
        args.remove(str(show))
    runs = [load(a) for a in args]
    keys = sorted(set.intersection(*[set(r) for r in runs]))
    for i, rows in enumerate(runs):
        print(["改前", "改后"][i] if len(runs) == 2 else "")
        report(rows, keys)
    if len(runs) == 2:
        for schema, name in NAMES.items():
            same = [k for k in keys if k[0] == schema and picked(runs[0][k]) and picked(runs[1][k]) and runs[0][k][7] == runs[1][k][7]]
            up = [k for k in same if runs[0][k][9] != "1" and runs[1][k][9] == "1"]
            down = [k for k in same if runs[0][k][9] == "1" and runs[1][k][9] != "1"]
            if same:
                print(f"{name}\t同一段选完，剩下的首选变对 {len(up)}、变错 {len(down)}")
            for word, ks in (("变对", up), ("变错", down)):
                for k in ks[:show]:
                    b, a = runs[0][k], runs[1][k]
                    print(f"  {word} {a[6]}|{a[7]}: {b[10]} → {a[10]}")


if __name__ == "__main__":
    main()
