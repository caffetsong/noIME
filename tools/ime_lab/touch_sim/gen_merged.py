"""Touch cases for keyboards with several letters on a key (14 keys, nine keys), no device needed.
gen_merged.py LAYOUT SRC.tsv OUT.tsv MODE [--k 0.2592] [--seed N] [--sigma 0.26] [--slip C] [--every N]
LAYOUT k14 | t9. SRC: id, full pinyin (no separators), target. MODE clean | slip | wrong, as in gen2.py; drop | extra | swap:
one key left out (not the first), one too many (half the time the same key twice, half a neighbour of it), two neighbouring
different keys in the wrong order, the finger else as in clean. Joined by + (extra+wrong, swap+swap): several in one
sentence, one after the other.
Geometry: the 26-key tablet boxes of plan/meta.json with the letters of one key joined (14 keys); three columns twice as
wide as a letter key on the same rows (nine keys). The finger's spread is the same in pixels as on 26 keys (k x the
26-key pitch), so a key twice as wide is missed sideways far less often, and up or down as often as before.
Output columns as sim.py: id, typed codes, target, touch string, intended codes, accepted. Nine-key codes are digits, so
their entries split letter and cost with commas: "5,412,634" = typed 5; 4 costs 1.2, 6 costs 3.4.
`neighbors LAYOUT` prints the neighbour map (formula of LetterNeighbors.kt encodeKeyNeighbors).
"""
import json, math, os, random, sys

HERE = os.path.dirname(os.path.abspath(__file__))
META = json.load(open(os.path.join(HERE, "plan", "meta.json")))
PX, PY = META["PX"], META["PY"]


def layout(name):
    """code -> box (l, r, t, b), letter -> code"""
    boxes, code = {}, {}
    if name == "k14":
        for group in "qw er ty ui op as df gh jk l zx cv bn m".split():
            c = group[0].upper() if len(group) == 2 else group
            b = [META["boxes"][x] for x in group]
            boxes[c] = (b[0][0], b[-1][1], b[0][2], b[0][3])
            for x in group: code[x] = c
    elif name == "t9":
        for i, group in enumerate(["", "abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz"]):
            l, t = i % 3 * 2 * PX, i // 3 * PY
            boxes[str(i + 1)] = (l, l + 2 * PX, t, t + PY)
            for x in group: code[x] = str(i + 1)
    else:
        raise SystemExit("unknown layout " + name)
    return boxes, code


def center(b):
    return (b[0] + b[1]) / 2, (b[2] + b[3]) / 2


def neighbors(boxes, skip="1"):
    near = {}
    for a, x in boxes.items():
        if a in skip: continue
        found = []
        for b, y in boxes.items():
            if b == a or b in skip: continue
            (ax, ay), (bx, by) = center(x), center(y)
            d = math.hypot((bx - ax) / ((x[1] - x[0] + y[1] - y[0]) / 2), (by - ay) / ((x[3] - x[2] + y[3] - y[2]) / 2))
            if 0.01 <= d <= 1.3: found.append((d, b))
        near[a] = "".join(b for _, b in sorted(found)[:6])
    return near


def entry(x, y, typed, boxes, near, sigma, cap, slip):
    def energy(k):
        cx, cy = center(boxes[k])
        return ((x - cx) / (sigma * PX)) ** 2 / 2 + ((y - cy) / (sigma * PY)) ** 2 / 2
    base = energy(typed)
    def cost(k):
        c = energy(k) - base
        if slip > 0 and k in near[typed]: c = -math.log(math.exp(-c) + math.exp(-slip))
        return max(0.0, c)
    comma = "," if typed.isdigit() else ""
    alts = sorted((cost(k), k) for k in near if k != typed)
    return typed + "".join(f"{comma}{k}{min(99, round(c * 10))}" for c, k in alts if c < cap)


def main():
    if sys.argv[1] == "neighbors":
        print(";".join(f"{k}:{v}" for k, v in sorted(neighbors(layout(sys.argv[2])[0]).items())))
        return
    name, src, out, mode = sys.argv[1:5]
    a = sys.argv[5:]
    opt = lambda key, default: type(default)(a[a.index(key) + 1]) if key in a else default
    k, seed, sigma = opt("--k", 0.2592), opt("--seed", 20261222), opt("--sigma", 0.26)
    slip, every = opt("--slip", 4.6), opt("--every", 1)
    boxes, code = layout(name)
    near = neighbors(boxes)
    rng = random.Random(seed)

    def hit(x, y):
        return next((c for c, (l, r, t, b) in boxes.items() if l <= x < r and t <= y < b), None)

    def draw(aim, exact):
        cx, cy = center(boxes[aim])
        while True:
            x, y = rng.gauss(cx, k * PX), rng.gauss(cy, k * PY)
            h = hit(x, y)
            if h in near and (not exact or h == aim): return x, y, h

    if set(mode.split("+")) - {"clean", "slip", "wrong", "drop", "extra", "swap"}: raise SystemExit("unknown mode " + mode)

    def spoil(aimed, kind):
        """One wrong key put into the keys aimed at. False: the sentence has no place for it."""
        if kind == "wrong":
            i = rng.randrange(len(aimed)); aimed[i] = rng.choice(sorted(near[aimed[i]]))
        i = rng.randrange(1, len(aimed)) if kind in ("drop", "extra") and len(aimed) > 1 else 0
        if kind == "drop" and i: del aimed[i]
        elif kind == "extra":
            aimed.insert(i, aimed[i - 1] if rng.random() < .5 else rng.choice(sorted(near[aimed[i - 1]])))
        elif kind == "swap":
            places = [j for j in range(1, len(aimed)) if aimed[j] != aimed[j - 1]]
            if not places: return False
            i = rng.choice(places); aimed[i - 1], aimed[i] = aimed[i], aimed[i - 1]
        return True

    letters = missed = 0
    with open(out, "w", encoding="utf-8") as fo:
        for n, line in enumerate(open(src, encoding="utf-8")):
            f = line.rstrip("\n").split("\t")
            if n % every or len(f) < 3 or not f[1].isascii() or not f[1].isalpha() or not f[1].islower(): continue
            want = [code[c] for c in f[1]]
            aimed = list(want)
            if not all(spoil(aimed, one) for one in mode.split("+")): continue
            taps = [draw(c, "slip" not in mode.split("+")) for c in aimed]
            hits = "".join(t[2] for t in taps)
            letters += len(want); missed += len(hits) != len(want) or sum(h != w for h, w in zip(hits, want))
            touch = ";".join(entry(x, y, h, boxes, near, sigma, 9.2, slip) for x, y, h in taps)
            fo.write("\t".join([f[0], hits, f[2], touch, "".join(want), ""]) + "\n")
    print(f"{out}: {missed}/{letters} keys missed ({missed / max(1, letters):.1%})")


if __name__ == "__main__":
    main()
