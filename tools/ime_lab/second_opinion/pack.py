"""Pack the pools of public_eval/run.sh (POOL=1) for models.py: per sentence what the pause could choose among.

    python3 -I pack.py KEYS.tsv OUT.tsv[,OUT2] POOL.tsv[,POOL2] KEYBOARD:WEIGHT:MARGIN[,...] FILE.json.xz

Kept: the best 6 by today's choice (word model + ln P(end) + weight * sentence model, the first by the word model has the margin
on its side) within 8 of the best. A row: [text, today's score]. Public dialogue and review texts only (public_eval/README.md).
"""
import json
import lzma
import sys
from collections import defaultdict

keys, outs, pools, boards, target = sys.argv[1:6]
want = {f[0]: f[1] for f in (l.rstrip("\n").split("\t") for l in open(keys, encoding="utf-8"))}
result = {}
for board in boards.split(","):
    name, weight, margin = board.split(":")
    weight, margin = float(weight), float(margin)
    cases, pool = [], {}
    for path in outs.split(","):
        for line in open(path, encoding="utf-8"):
            f = line.rstrip("\n").split("\t")
            if len(f) >= 9 and f[0] == name:
                cases.append((f[1], f[2], f[5]))
    needed = {c[1] for c in cases}
    for path in pools.split(","):
        for line in open(path, encoding="utf-8", errors="replace"):
            f = line.rstrip("\n").split("\t")
            if len(f) != 7 or f[0] not in needed:
                continue
            if f[1] == "0":
                pool[f[0]] = []
            pool[f[0]].append((float(f[2]) + float(f[3]), float(f[4]), f[5]))
    rows = []
    for case, typed, first in cases:
        some = pool.get(typed)
        if not some or len(some) < 2:
            rows.append([case, want[case], [[first, 0.0]]])
            continue
        lead = max(range(len(some)), key=lambda i: (some[i][0], -i))
        scored = [(round(s + weight * n + (margin if i == lead else 0), 3), t) for i, (s, n, t) in enumerate(some) if n == n]
        scored.sort(key=lambda r: -r[0])
        rows.append([case, want[case], [[t, s] for s, t in scored[:6] if s >= scored[0][0] - 8]])
    result[name] = rows
    print(name, len(rows), "first right", sum(r[1] == r[2][0][0] for r in rows), "in the pack", sum(any(r[1] == x[0] for x in r[2]) for r in rows))
with lzma.open(target, "wt", encoding="utf-8", preset=9) as f:
    json.dump(result, f, ensure_ascii=False, separators=(",", ":"))
