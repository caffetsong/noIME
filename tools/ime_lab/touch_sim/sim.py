"""Touch simulation for CyIME 26-key without a device.
sim.py cases PLAN.jsonl OUT.tsv [--sigma S] [--cap C] [--slip C] [--oracle]
  columns: id, typed letters (what the taps hit), target, touch string, intended keys
sim.py neighbors GEOM.json  -> cyime_neighbors string (same formula as LetterNeighbors.kt encodeKeyNeighbors)
Touch string: one entry per typed letter, ';'-separated: typed letter, then <letter><cost in tenths of a nat> for every
other letter whose cost < cap. cost = log P(touch|typed) - log P(touch|letter) under a 2-D Gaussian around key centres
with sd = S x key pitch (S default 0.26). --slip C (default 4.6, 0 = off): a finger may also have aimed at the wrong key
and hit it squarely, so a measured neighbour of the typed key never costs more than about C. --oracle: the entry holds only the intended letter at cost 0 where it was missed.
"""
import json, math, os, sys

def caps(geom):
    out = {}
    for row in geom["cj"]["rows"]:
        y0, y1 = row["y"]
        for k, (x0, x1) in row["keys"].items():
            if k.islower(): out[k] = (x0, y0, x1 - x0, y1 - y0)
    return out

def neighbors(rects):
    res = []
    for a in sorted(rects):
        ax, ay, aw, ah = rects[a]
        near = []
        for b, (bx, by, bw, bh) in rects.items():
            if b == a: continue
            dx = ((bx + bw / 2) - (ax + aw / 2)) / ((aw + bw) / 2)
            dy = ((by + bh / 2) - (ay + ah / 2)) / ((ah + bh) / 2)
            d = math.hypot(dx, dy)
            if 0.01 <= d <= 1.3: near.append((d, b))
        res.append(a + ":" + "".join(b for _, b in sorted(near)[:6]))
    return ";".join(res)

PX, PY = 184.4, 172.5
SLIP = 4.6
_near = {}

def near(typed):
    """The measured neighbours of a key, as the engine gets them (cyime_neighbors)."""
    if not _near:
        geom = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "geom.json")))
        for part in neighbors(caps(geom)).split(";"): _near[part[0]] = part[2:]
    return _near[typed]

def touch_entry(x, y, typed, centers, sigma, cap, slip=None):
    slip = SLIP if slip is None else slip
    def e(k):
        cx, cy = centers[k]
        return ((x - cx) / (sigma * PX)) ** 2 / 2 + ((y - cy) / (sigma * PY)) ** 2 / 2
    base = e(typed)
    def cost(k):
        c = e(k) - base
        if slip > 0 and k in near(typed): c = -math.log(math.exp(-c) + math.exp(-slip))
        return max(0.0, c)
    alts = sorted((cost(k), k) for k in centers if k != typed)
    return typed + "".join(f"{k}{min(99, round(c * 10))}" for c, k in alts if c < cap)

def main():
    cmd = sys.argv[1]
    geom = None
    if cmd == "neighbors":
        print(neighbors(caps(json.load(open(sys.argv[2])))))
        return
    plan, out = sys.argv[2], sys.argv[3]
    args = sys.argv[4:]
    sigma = float(args[args.index("--sigma") + 1]) if "--sigma" in args else 0.26
    cap = float(args[args.index("--cap") + 1]) if "--cap" in args else 9.2
    slip = float(args[args.index("--slip") + 1]) if "--slip" in args else None
    oracle = "--oracle" in args
    meta = json.load(open(os.path.join(os.path.dirname(os.path.abspath(plan)), "meta.json")))
    centers = {k: tuple(v) for k, v in meta["centers"].items()}
    with open(out, "w") as fo:
        for line in open(plan):
            d = json.loads(line)
            ents = []
            for (x, y), h, k in zip(d["taps"], d["hits"], d["keys"]):
                if oracle: ents.append(h + (k + "0" if k != h else ""))
                else: ents.append(touch_entry(x, y, h, centers, sigma, cap, slip))
            fo.write("\t".join([d["id"], d["hits"], d["target"], ";".join(ents), d["keys"], "|".join(d.get("accepted") or [])]) + "\n")

if __name__ == "__main__":
    main()
