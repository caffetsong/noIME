"""flypy_cases.py PLAN.jsonl OUT.tsv: the 268 sentences of plan/*.jsonl (full pinyin + text) as gen2.py SRC rows in
小鹤双拼 letters (id, letters, text). Sentences whose pypinyin reading differs from the plan's letters are left out.
flypy_cases.code(syllable) gives one syllable's two letters."""
import json, sys
from pypinyin import lazy_pinyin, Style
FIN = {"iu":"q","ei":"w","uan":"r","van":"r","ue":"t","ve":"t","un":"y","u":"u","i":"i","uo":"o","o":"o","ie":"p","a":"a",
       "ong":"s","iong":"s","ai":"d","en":"f","eng":"g","ang":"h","an":"j","ing":"k","uai":"k","iang":"l","uang":"l",
       "ou":"z","ia":"x","ua":"x","ao":"c","ui":"v","v":"v","in":"b","iao":"n","ian":"m","e":"e"}
ZERO = {"a":"aa","o":"oo","e":"ee","ai":"ai","an":"an","ao":"ao","ei":"ei","en":"en","er":"er","ou":"ou","ang":"ah","eng":"eg"}
def code(s):
    if s in ZERO: return ZERO[s]
    for ini, k in (("zh","v"),("ch","i"),("sh","u")):
        if s.startswith(ini): return k + FIN[s[2:]]
    ini, fin = s[0], s[1:]
    if ini in "jqxy" and fin.startswith("u") and fin not in ("u", "uo") and ini != "y" or (ini in "jqx" and fin.startswith("u")):
        fin = "v" + fin[1:] if fin != "u" else "v"
        if ini in "jqx": fin = fin  # ju -> jv? flypy types ju as ju
    if ini in "jqx" and fin.startswith("v"):
        fin = "u" + fin[1:] if fin != "v" else "u"
    if ini == "y":
        m = {"i":"i","a":"a","an":"j","ang":"h","ao":"c","e":"e","in":"b","ing":"k","o":"o","ong":"s","ou":"z","u":"u","uan":"r","ue":"t","un":"y"}
        return "y" + m[fin]
    if ini == "w":
        m = {"a":"a","ai":"d","an":"j","ang":"h","ei":"w","en":"f","eng":"g","o":"o","u":"u"}
        return "w" + m[fin]
    if fin in ("ue", "ve"): return ini + "t"
    return ini + FIN[fin]
if __name__ == "__main__":
    n = bad = 0
    with open(sys.argv[2], "w") as fo:
        for line in open(sys.argv[1]):
            d = json.loads(line)
            if sys.argv[1].endswith(".jsonl"): sid, keys, text = d["id"], d["keys"], d["target"]
            sy = lazy_pinyin(text, style=Style.NORMAL, errors="ignore")
            if "".join(sy) != keys: bad += 1; continue
            try: c = "".join(code(s) for s in sy)
            except KeyError as e: bad += 1; print("skip", text, e, file=sys.stderr); continue
            fo.write(f"{sid}\t{c}\t{text}\n"); n += 1
    print("ok", n, "skipped", bad, file=sys.stderr)
