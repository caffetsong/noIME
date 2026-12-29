"""英文下一词、滑行双词打分的离线评测：同一份测试句，比较两套双词表（换数据前后用同一份）。

和应用一样算（EnglishBigrams.next + EnglishNextWords.choose）：打完前一个词，候选栏给出的前 k 个下一词里有没有真正打的下一个词；
另算滑行连划用的代价 EnglishBigrams.cost(前词, 词) 的平均值（nat，越小越好）。

用法：python -B tools/glide_lab/eval_english_next_words.py --sentences <每行一句> --table <目录> [--table <目录> ...]
目录里放 english_bigrams.txt、english_contractions.txt、english_glide_words.txt（应用 assets 目录本身也行）。
测试句不进仓库。2026-12-14 定新表时用的：Taskmaster-2 用户句（google-research-datasets/Taskmaster TM-2-2020 的
music、sports、movies、hotels，人打的对话，两套表都没见过，82,597 句），另看 --holdout 留出的 Tatoeba 例句和 Taskmaster-1 对话。
"""
import argparse
import math
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import build_english_bigrams as build  # noqa: E402

LIMIT = 10          # EnglishNextWords.LIMIT
VOCAB_LIMIT = 1 << 15
UNSEEN = -math.log(0.1)
RANK_SHARE = 0.001
UNKNOWN = 25.0
TOP = (1, 3, 5, 10)


def load(table: pathlib.Path):
    english = list(dict.fromkeys(line.strip().lower() for line in build.VOCAB.read_text(encoding="utf-8").splitlines() if line.strip()))
    contractions = []
    for line in (table / "english_contractions.txt").read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split()
        rank = int(parts[2]) if len(parts) > 2 and parts[2].isdigit() else None
        contractions.append((parts[0], parts[1], rank, parts[-1] == "?"))
    extras = []
    for line in (table / "english_glide_words.txt").read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.startswith("#"):
            word, rank = line.split()[:2]
            extras.append((word, int(rank)))
    vocab = build.vocabulary(english, contractions, extras)
    ids = {}
    for word in vocab:
        if word and word not in ids:
            ids[word] = len(ids)
    total = sum(1.0 / (rank + 10) for rank in range(len(ids)))
    unigram = [-math.log(RANK_SHARE / (rank + 10) / total) for rank in range(len(ids))]
    pairs = {}
    following = {}
    for line in (table / "english_bigrams.txt").read_text(encoding="utf-8").splitlines():
        parts = line.split(" ")
        try:
            score = int(parts[-1])
        except ValueError:
            continue
        if not 0 <= score <= 255:
            continue
        if len(parts) == 2 and parts[0] in ids:
            unigram[ids[parts[0]]] = score / 10
        elif len(parts) == 3 and parts[0] in ids and parts[1] in ids:
            a, b = ids[parts[0]], ids[parts[1]]
            pairs[(a, b)] = score / 10
            following.setdefault(a, []).append((score, b))
    words = [""] * len(ids)
    for word, index in ids.items():
        words[index] = word
    # next()：同一前词按分数从小到大，同分按后词序号（键排好序后稳定排序）。
    nexts = {a: [words[b] for _, b in sorted(items)[:LIMIT * 3]] for a, items in following.items()}
    allowed = set(english)
    return ids, unigram, pairs, nexts, allowed


def choose(candidates, allowed):
    out = []
    for word in candidates:
        if word in allowed and (len(word) > 1 or word in ("a", "i")) and word not in out:
            out.append(word)
    return out[:LIMIT]


def evaluate(table: pathlib.Path, sentences: list[list[str]]):
    ids, unigram, pairs, nexts, allowed = load(table)
    hits = dict.fromkeys(TOP, 0)
    count = 0
    cost = 0.0
    for words in sentences:
        for a, b in zip(words, words[1:]):
            count += 1
            ia = ids.get(a)
            predicted = choose(nexts.get(ia, []), allowed) if ia is not None else []
            if b in predicted:
                rank = predicted.index(b) + 1
                for k in TOP:
                    if rank <= k:
                        hits[k] += 1
            ib = ids.get(b)
            if ib is None:
                cost += UNKNOWN
            elif ia is None:
                cost += unigram[ib]
            else:
                cost += pairs.get((ia, ib), unigram[ib] + UNSEEN)
    return count, {k: hits[k] / count for k in TOP}, cost / count


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--sentences", required=True, type=pathlib.Path)
    parser.add_argument("--table", required=True, action="append", type=pathlib.Path)
    args = parser.parse_args()
    sentences = [words for line in args.sentences.read_text(encoding="utf-8").splitlines() if len(words := build.tokens(line)) >= 2]
    for table in args.table:
        count, rates, cost = evaluate(table, sentences)
        print(f"{table}\tpairs {count}\t" + "\t".join(f"top{k} {rates[k] * 100:.2f}%" for k in TOP) + f"\tmean cost {cost:.3f} nat")


if __name__ == "__main__":
    main()
