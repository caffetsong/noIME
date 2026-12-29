import sys, collections
W = [1, .5, .25, .125]
def load(p):
    rows = {}
    for l in open(p):
        f = l.rstrip("\n").split("\t")
        rows[f[0]] = f
    return rows
def score(out, cases):
    c = {l.split("\t")[0]: l.rstrip("\n").split("\t") for l in open(cases)}
    r = load(out)
    n = top1 = 0; w = 0.0; slipped = [0, 0, 0.0]; clean = [0, 0, 0.0]; present = 0
    for k, f in r.items():
        cs = c[k]; ok = {cs[2]} | set(x for x in (cs[5].split("|") if len(cs) > 5 else []) if x)
        top = f[10].split("|")
        rank = next((i for i, t in enumerate(top) if t in ok), -1)
        if rank < 0 and int(f[3]) >= 0: rank = int(f[3])
        s = W[rank] if 0 <= rank < 4 else 0
        slip = len(cs) > 4 and cs[1] != cs[4]
        b = slipped if slip else clean
        b[0] += 1; b[1] += rank == 0; b[2] += s
        n += 1; top1 += rank == 0; w += s; present += rank >= 0
    return n, top1, w, slipped, clean, present
for p in sys.argv[2:]:
    n, t, w, s, c, pr = score(p, sys.argv[1] if sys.argv[1] != "auto" else "c-" + p.split("-")[-1].replace(".tsv", "") + ".tsv")
    print(f"{p}\tN={n}\ttop1={t}\tw4={w:.2f}\tin100={pr}\tslipped: n={s[0]} top1={s[1]} w4={s[2]:.2f}\tclean: n={c[0]} top1={c[1]} w4={c[2]:.2f}")
