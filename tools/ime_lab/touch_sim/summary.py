"""summary.py CASES TAG=OUT.tsv[,OUT.tsv...] ... [--list N]: first choices of touch replays by how many keys fell on another key.
CASES: gen_merged.py / gen2.py (typed codes column 2, intended codes column 5). OUT: MergedTouchProbe. The first TAG is what the
others are compared with. A sentence that differs only in 他/她/它 counts as right, as the 宽 of public_eval/score.py."""
import sys


def table(paths):
    return {f[0]: f for p in paths.split(",") for f in (x.rstrip("\n").split("\t") for x in open(p, encoding="utf-8")) if len(f) > 4}


def loose(text):
    return text.replace("她", "他").replace("它", "他")


def main():
    args = sys.argv[1:]
    listed = 0
    if "--list" in args:
        i = args.index("--list")
        listed = int(args[i + 1])
        del args[i:i + 2]
    cases, first = table(args[0]), None
    for item in args[1:]:
        tag, paths = item.split("=", 1)
        out, groups, right = table(paths), {}, {}
        for key, case in cases.items():
            if key not in out: continue
            off = 0 if not case[4] else sum(a != b for a, b in zip(case[1], case[4])) if len(case[1]) == len(case[4]) else 1
            right[key] = loose(out[key][4]) == loose(case[2])
            group = groups.setdefault("全打对" if not off else "偏一下" if off == 1 else "偏几下", [0, 0, 0])
            group[0] += 1
            group[1] += right[key]
            group[2] += loose(case[2]) in [loose(t) for t in out[key][10].split("|")[:3]]
        waits = sorted(int(o[6]) / 1000 for o in out.values())
        keys = sum(len(o[1]) for o in out.values())
        line = f"{tag:12s} 首选对 {sum(right.values())} / {len(right)}"
        line += "".join(f"；{g} {v[1]}/{v[0]}={v[1] / v[0]:.1%}（前三 {v[2] / v[0]:.1%}）" for g, v in sorted(groups.items()))
        line += f"；停一下 p50 {waits[len(waits) // 2]:.0f} p95 {waits[int(len(waits) * .95)]:.0f} ms；每键 {sum(int(o[11]) for o in out.values()) / 1000 / keys:.2f} ms"
        if first:
            both = [k for k in right if k in first[0]]
            up, down = [k for k in both if right[k] and not first[0][k]], [k for k in both if first[0][k] and not right[k]]
            line += f"；变对 {len(up)} 变错 {len(down)}"
        print(line, flush=True)
        if first and listed:
            for k in down[:listed]:
                print(f"    变错 {cases[k][2]}：{first[1][k][4]} → {out[k][4]}")
        first = first or (right, out)


if __name__ == "__main__":
    main()
