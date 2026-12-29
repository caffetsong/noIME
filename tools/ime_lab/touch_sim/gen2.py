"""gen2.py SRC.tsv OUT.tsv MODE [--k 0.2592] [--seed N] [--sigma 0.26] [--slip C] [--bias X,Y] [--known X,Y]
SRC: id, intended letters, target. Taps drawn as in gen.py (tablet SM-X800 26-key boxes, Gaussian sd = k x pitch).
MODE clean: a tap that lands off its key is drawn again (letters typed right, points still spread: tests that typing
right stays first). MODE slip: taps land where they land. MODE
wrong: like clean, but one letter was aimed at a neighbouring key, whose middle the finger hits as well as any other
(the wrong key pressed squarely, where the touch point tells nothing). MODE drop | extra | swap, and several joined by +: as in gen_merged.py. --bias: this person's taps land that many key
pitches right of and below the key's middle (all three modes); --known: the part of it that keyboard/TouchHabit.kt has
learned, taken off the point before the costs are worked out. Output: sim.py case columns."""
import json, random, sys, os
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import sim
meta = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "plan", "meta.json")))
boxes = meta["boxes"]; centers = {k: tuple(v) for k, v in meta["centers"].items()}
PX, PY = meta["PX"], meta["PY"]
def hit(x, y):
    for k, (l, r, t, b) in boxes.items():
        if l <= x < r and t <= y < b: return k
def draw(rng, ch, k, clean):
    cx, cy = centers[ch]
    while True:
        x, y = rng.gauss(cx + bias[0] * PX, k * PX), rng.gauss(cy + bias[1] * PY, k * PY)
        h = hit(x, y)
        if h and (not clean or h == ch): return x, y, h
src, out, mode = sys.argv[1:4]; a = sys.argv[4:]
k = float(a[a.index("--k") + 1]) if "--k" in a else 0.2592
seed = int(a[a.index("--seed") + 1]) if "--seed" in a else 20261221
sigma = float(a[a.index("--sigma") + 1]) if "--sigma" in a else 0.26
slip = float(a[a.index("--slip") + 1]) if "--slip" in a else None
def pair(name): return tuple(float(v) for v in a[a.index(name) + 1].split(",")) if name in a else (0.0, 0.0)
bias, known = pair("--bias"), pair("--known")
rng = random.Random(seed)
if set(mode.split("+")) - {"clean", "slip", "wrong", "drop", "extra", "swap"}: raise SystemExit("unknown mode " + mode)
def spoil(aimed, kind):
    """As in gen_merged.py. False: the sentence has no place for it."""
    if kind == "wrong":
        i = rng.randrange(len(aimed)); aimed[i] = rng.choice(sorted(sim.near(aimed[i])))
    elif kind == "drop":
        if len(aimed) > 1: del aimed[rng.randrange(1, len(aimed))]
    elif kind == "extra":
        i = rng.randrange(1, len(aimed)) if len(aimed) > 1 else 1
        aimed.insert(i, aimed[i - 1] if rng.random() < .5 else rng.choice(sorted(sim.near(aimed[i - 1]))))
    elif kind == "swap":
        places = [j for j in range(1, len(aimed)) if aimed[j] != aimed[j - 1]]
        if not places: return False
        i = rng.choice(places); aimed[i - 1], aimed[i] = aimed[i], aimed[i - 1]
    return True
with open(out, "w") as fo:
    for line in open(src):
        f = line.rstrip("\n").split("\t")
        if len(f) < 3 or not f[1].isalpha() or not f[1].islower(): continue
        aimed = list(f[1])
        if not all(spoil(aimed, one) for one in mode.split("+")): continue
        taps = [draw(rng, c, k, "slip" not in mode.split("+")) for c in aimed]
        hits = "".join(t[2] for t in taps)
        ents = [sim.touch_entry(x - known[0] * PX, y - known[1] * PY, h, centers, sigma, 9.2, slip) for x, y, h in taps]
        fo.write("\t".join([f[0], hits, f[2], ";".join(ents), f[1], ""]) + "\n")
