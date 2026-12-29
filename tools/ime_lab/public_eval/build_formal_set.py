"""Build the public evaluation set of written, formal text (正式文体): news, translated news / posts / fiction, manuals, law.

CrossWOZ, KdConv and LCCC are all talk; the sentence models are trained on talk too, so a gap in written text is
invisible in them. Sources, all newer than the texts the shipped and the second model were trained on (LCCC 2020,
CLUECorpusSmall 2014-2019), read by git at build time and never copied into this repository, a dictionary, a model's
training text or the app (measurement only):
  news    WMT21, WMT22, WMT23 zh-en source side (news; from 2022 also product texts and manuals), github.com/wmt-conference
  trans   WMT24 en-zh reference A (news, literary, speech, social posts translated by professionals)
  law     national statutes, regulations and judicial interpretations dated 2023 or later, github.com/LawRefBook/Laws
          (laws are in the public domain; the newest version of each file name)

A case is a clause between punctuation, 5-20 Han characters, not touching a digit or Latin letter, whose dictionary
reading equals pypinyin's (as in build_set.py). Halves by the same hash: tune for choosing, final for before/after.

    python3 -I build_formal_set.py CORPUS_DIR DICT_DIR OUT_DIR [PER_GROUP_AND_HALF]

CORPUS_DIR holds blobless clones wmt21-news-systems ... wmt24-news-systems and Laws (missing ones are cloned).
Writes OUT_DIR/formal-cases.tsv (each clause on its own) and formal-context-cases.tsv (the same clauses typed after the
up to 48 characters before them in the paragraph; clauses that open a paragraph are left out there).
"""
import hashlib
import re
import subprocess
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import HAN, contextual_reading, dictionary_reading, half  # noqa: E402
from prepare_data import readings  # noqa: E402

MIN_CHARS, MAX_CHARS, CONTEXT = 5, 20, 48
WMT = {"wmt21-news-systems": ("news", "txt/sources/newstest2021.zh-en.src.zh"),
       "wmt22-news-systems": ("news", "txt/sources/generaltest2022.zh-en.src.zh"),
       "wmt23-news-systems": ("news", "txt/sources/generaltest2023.zh-en.src.zh"),
       "wmt24-news-systems": ("trans", "txt/references/en-zh.refA.txt")}
LAWS = "8d57497a5ccc2961de01be76bde61f8a34dd3589"  # 2026-12; the repository grows, the set must not change with it
CLAUSE = re.compile(rf"(?<![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}])[{HAN}]+(?![0-9A-Za-z０-９Ａ-Ｚａ-ｚ{HAN}])")


def git(repo, *args):
    return subprocess.run(["git", "-c", "gc.auto=0", "-c", "core.quotepath=off", *args], cwd=repo, check=True, capture_output=True).stdout.decode("utf-8", "replace")


def clone(corpus, owner, name):
    if not (corpus / name).is_dir():
        subprocess.check_call(["git", "clone", "-q", "--depth", "1", "--filter=blob:none", "--no-checkout", f"https://github.com/{owner}/{name}", str(corpus / name)])
    return corpus / name


def paragraphs(corpus):
    for name, (group, path) in WMT.items():
        for line in git(clone(corpus, "wmt-conference", name), "show", f"HEAD:{path}").splitlines():
            yield group, line.strip()
    laws = clone(corpus, "LawRefBook", "Laws")
    if git(laws, "rev-parse", "HEAD").strip() != LAWS:
        git(laws, "fetch", "-q", "--depth", "1", "--filter=blob:none", "origin", LAWS)
        git(laws, "update-ref", "--no-deref", "HEAD", LAWS)
    newest = {}
    for path in git(laws, "ls-tree", "-r", "--name-only", "HEAD").splitlines():
        m = re.match(r"(?!DLC|案例|scripts)(.+)\((20(?:2[3-9]|[3-9]\d)-\d\d-\d\d)\)\.md$", path)
        if m and m.group(2) > newest.get(m.group(1), ("",))[0]:
            newest[m.group(1)] = (m.group(2), path)
    paths = sorted(p for _, p in newest.values())
    # One checkout fetches the wanted files together instead of one request each.
    subprocess.run(["git", "-c", "core.quotepath=off", "checkout", "-q", "HEAD", "--pathspec-from-file=-", "--pathspec-file-nul"], cwd=laws, check=True,
                   input="\0".join(":(literal)" + p for p in paths).encode())
    for path in paths:
        body = (laws / path).read_text(encoding="utf-8", errors="replace").split("<!-- INFO END -->")[-1]
        for line in body.splitlines():
            if line.strip() and not line.startswith("#"):
                yield "law", line.strip()


def main():
    corpus, dict_dir, out_dir = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
    limit = int(sys.argv[4]) if len(sys.argv) > 4 else 1500
    corpus.mkdir(parents=True, exist_ok=True)
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    seen, found, stats = set(), {}, Counter()
    for group, text in paragraphs(corpus):
        for m in CLAUSE.finditer(text):
            run = m.group(0)
            if not MIN_CHARS <= len(run) <= MAX_CHARS or run in seen:
                continue
            seen.add(run)
            before = re.sub(r"[\t\r\n]+", " ", text[max(0, m.start() - CONTEXT):m.start()])
            found.setdefault((group, half(run)), []).append((hashlib.sha256(("formal" + run).encode()).hexdigest(), run, before))
    rows = []
    for (group, side), cases in sorted(found.items()):
        kept = 0
        for _, run, before in sorted(cases):  # a fixed pseudo-random order, so a limit is a fair sample
            mine = dictionary_reading(run, words, chars)
            if mine is None or mine != contextual_reading(run):
                stats["reading"] += 1
                continue
            rows.append((side, group, run, "'".join(mine), before))
            kept += 1
            if kept == limit:
                break
        stats[f"{group} {side} of {len(cases)}"] = kept
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(out_dir / "formal-cases.tsv", "w", encoding="utf-8", newline="\n") as a, \
         open(out_dir / "formal-context-cases.tsv", "w", encoding="utf-8", newline="\n") as b:
        a.write("id\thalf\tgroup\ttext\tpinyin\n")
        b.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        for k, row in enumerate(rows, 1):
            a.write(f"fm{k:05}\t" + "\t".join(row[:4]) + "\n")
            if re.search(rf"[{HAN}]", row[4]):
                b.write(f"fc{k:05}\t" + "\t".join(row) + "\n")
    print(len(rows), dict(stats))


if __name__ == "__main__":
    main()
