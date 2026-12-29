"""The public evaluation set of the Nova input method (github.com/nova-ime/nova-eval, 5736 sentences of 23 domains, with the
text before each) as cases for SentenceEvalProbe. Only for before/after numbers and for comparing with what others publish:
never for choosing a parameter, and nothing of it goes into a dictionary, a model's training text or this repository.

    python3 -I build_nova_set.py CORPUS_DIR OUT_DIR

Writes OUT_DIR/nova-cases.tsv (every case in the half "final"; group = domain). nova_same() is Nova's own way to compare
(她、它 as 他; 地、得 as 的; 其它 as 其他).
"""
import csv
import subprocess
import sys
from pathlib import Path

REVISION = "548065dc900821a39224f5d7f3cd856e48ebebee"


def nova_same(text):
    return text.replace("其它", "其他").translate(str.maketrans("她它地得", "他他的的"))


def main():
    corpus, out_dir = Path(sys.argv[1]), Path(sys.argv[2])
    repo = corpus / "nova-eval"
    if not repo.is_dir():
        corpus.mkdir(parents=True, exist_ok=True)
        subprocess.check_call(["git", "clone", "-q", "https://github.com/nova-ime/nova-eval", str(repo)])
        subprocess.check_call(["git", "checkout", "-q", REVISION], cwd=repo)
    out_dir.mkdir(parents=True, exist_ok=True)
    with open(repo / "data/nova-eval.tsv", encoding="utf-8", newline="") as f, \
         open(out_dir / "nova-cases.tsv", "w", encoding="utf-8", newline="\n") as out:
        out.write("id\thalf\tgroup\ttext\tpinyin\tcontext\n")
        n = 0
        for r in csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            out.write("\t".join([f"nv{int(r['id']):05}", "final", r["domain"], r["sentence"], r["pinyin"].replace(" ", "'"), r["context"][-48:]]) + "\n")
            n += 1
    print(n, "cases")


if __name__ == "__main__":
    main()
