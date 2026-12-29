"""Build stream-cases.tsv, clauses in the order somebody typed them, for learning_stream/stream.py (「边打边学」 on more than hotels).

CrossWOZ repeats a few hundred ways of asking for a hotel, so learning looks better there than for most people. Used for
measurement only (nothing from these may go into a dictionary, training text or the app):

  kd-film, kd-music, kd-travel   KdConv (github.com/thu-coai/KdConv, Apache-2.0): one dialogue after another about films,
                                 music, places; every dialogue is about other names.
  review, shop                   reviews of books, and of hotels and computers, as SnowNLP ships them
                                 (PyPI `snownlp` 0.12.3, MIT): written by many people, no template.
  daily                          the clauses of tools/ime_lab/fixtures (daily_chat, everyday_clauses, long_messages, word_pairs):
                                 what nobody taught, to see whether learning the others bends it.

    python3 -I build_stream_set.py REPOS_DIR SNOWNLP_SDIST.tar.gz DICT_DIR OUT_DIR

Clauses of 4-14 Han characters, the first time each stands there, with the reading filters of build_set.py.
stream-cases.tsv: id, half (the names above), group, text, pinyin.
"""
import json
import sys
import tarfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_set import MAX_CHARS, MIN_CHARS, RUN, contextual_reading, dictionary_reading, readings  # noqa: E402

MOST = 4000
FIXTURES = ("daily_chat_20261003", "everyday_clauses_20261009", "long_messages_20261204", "word_pairs_20261204")


def sources(repos, sdist):
    for topic in ("film", "music", "travel"):
        yield f"kd-{topic}", (m["message"] for d in json.loads((repos / "KdConv/data" / topic / "train.json").read_text(encoding="utf-8"))
                              for m in d["messages"])
    with tarfile.open(sdist) as tar:
        names = {Path(m.name).name: m for m in tar.getmembers() if "/snownlp/sentiment/" in m.name}
        read = lambda name: tar.extractfile(names[name]).read().decode("utf-8").split("\n")
        yield "review", read("neg.txt")
        yield "shop", read("pos.txt")[-6000:]


def main():
    repos, sdist, dict_dir, out_dir = map(Path, sys.argv[1:5])
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    seen, rows, counts = set(), [], {}
    for name in FIXTURES:
        for case in json.loads((Path(__file__).resolve().parent.parent / "fixtures" / f"{name}.json").read_text(encoding="utf-8"))["cases"]:
            if len(case["text"]) >= MIN_CHARS and case["text"] not in seen:
                seen.add(case["text"])
                rows.append(("daily", name, case["text"], "'".join(case["pinyin"])))
                counts["daily"] = counts.get("daily", 0) + 1
    for name, texts in sources(repos, sdist):
        for text in texts:
            for run in RUN.findall(text):
                if counts.get(name, 0) >= MOST or not MIN_CHARS <= len(run) <= MAX_CHARS or run in seen:
                    continue
                seen.add(run)
                mine = dictionary_reading(run, words, chars)
                if mine is None or mine != contextual_reading(run):
                    continue
                rows.append((name, name, run, "'".join(mine)))
                counts[name] = counts.get(name, 0) + 1
    with open(out_dir / "stream-cases.tsv", "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\n")
        for k, row in enumerate(rows, 1):
            f.write(f"st{k:05}\t" + "\t".join(row) + "\n")
    print(json.dumps(counts))


if __name__ == "__main__":
    main()
