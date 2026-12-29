"""生成英文滑行和英文下一词的双词表 app/src/main/assets/english_bigrams.txt。

滑行连着划两个词时，用它给“前一个词 + 这个词”整对打分（i 划到 m、n 之间再划 done → im done，上屏 I'm done）；
英文下一词（EnglishNextWords）按它给出常跟在前一个词后面的词。
词与 english.txt 一样去掉撇号、全小写（i'm → im、don't → dont），只收两个词都在滑行词表里的词对
（english.txt 加上插进去的缩写词和补充词，见同时生成的 english_contractions.txt、english_glide_words.txt）。

来源（原始文件不进仓库，路径用参数给）：
- Tatoeba 英文句子 eng_sentences.tsv（CC BY 2.0 FR，https://tatoeba.org/en/terms_of_use），
  https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2
  只存统计出的词频和词对频率，不存句子。
- Taskmaster-1 对话 self-dialogs.json（Google，CC BY 4.0，https://github.com/google-research-datasets/Taskmaster），
  订餐、订票、叫车这类日常对话，比例句更像聊天打字，每句算两次（TASKMASTER_WEIGHT）。
2026-12-14 换数据：原来混的 Cornell 电影对白（没有再分发许可）和 Norvig count_1w/count_2w
（Google Web 1T 的摘录）来源说不清，换掉（Windows 同时换）。

前面每行「词 分数」是单词概率 -ln P(词) × 10（语料词频加上按 english.txt 排名的估算）；后面每行「前词 后词 分数」，
分数是 -ln P(后|前) × 10，P 为语料条件概率 × 0.9 再加 0.1 的后词单词概率；只存比没见过的估算至少高 1 个 nat 的词对，
表里没有的词对由应用按 0.1 × 单词概率估算（见 EnglishBigrams.kt）。

滑行词表另补 english.txt 没有的常用词（english_glide_words.txt，只给滑行用，英文补全不用）：
english.txt 是去掉脏话的网页常用词，fuck、shit、god、huh、alright、goodbye、kidding 都没有，一笔划不出来（2026-11-06 fuck 全落到 duck）。
补的是 Tatoeba 里出现至少 EXTRA_MIN_COUNT 次的词（句中多半大写的人名、多数带撇号的写法、goin 这类丢 g 的写法、
侮辱性称呼不收），加上 tools/glide_lab/english_glide_extra.txt 手写的聊天用词（lol、omg、wtf）；按语料词频插进 english.txt 的排名。

用法：python -B tools/glide_lab/build_english_bigrams.py --tatoeba <eng_sentences.tsv> --taskmaster <self-dialogs.json> [--holdout <测试句输出>]
--holdout 时按句子编号（Taskmaster 按对话编号）留出十分之一不参与统计，写成测试句（对话的用户句另写一份 .taskmaster），供下一词和滑行评估（tools/glide_lab/eval_english_next_words.py）。
"""
import argparse
import bisect
import collections
import json
import math
import pathlib
import re
import zlib

ROOT = pathlib.Path(__file__).resolve().parents[2]
VOCAB = ROOT / "app/src/main/assets/english.txt"
OUTPUT = ROOT / "app/src/main/assets/english_bigrams.txt"
CONTRACTIONS_OUTPUT = ROOT / "app/src/main/assets/english_contractions.txt"
EXTRA_OUTPUT = ROOT / "app/src/main/assets/english_glide_words.txt"
EXTRA_LIST = ROOT / "tools/glide_lab/english_glide_extra.txt"
EXTRA_MIN_COUNT = 25  # 1600 万词的 Tatoeba 里 25 次，约等于原来 300 多万词对白里的 5 次
EXTRA_HAND_RANK = 8000
# 句子里会有、但不该出现在候选里的侮辱性称呼（脏话照收）。
BLOCKED = set("""nigger niggers nigga niggas faggot faggots fag fags retard retards chink chinks spic spics kike kikes
wetback wetbacks tranny trannies gook gooks dyke dykes retarded homo homos queers wop wops dago dagos honky honkies
coon coons squaw squaws midget midgets""".split())
ARTIFACTS = {"quot", "amp", "nbsp"}
# 滑行能划出的缩写（只收真正的缩写，不收所有格）。词表里没有去撇号写法的，按句子里的频率插进词表。
CONTRACTIONS = """i'm i've i'll i'd you're you've you'll you'd he's he'll he'd she's she'll she'd it's it'll
we're we've we'll we'd they're they've they'll they'd that's that'll what's what're what'd who's who'd
where's where'd how's how'd there's here's let's don't doesn't didn't can't couldn't won't wouldn't
shouldn't isn't aren't wasn't weren't haven't hasn't hadn't ain't c'mon y'know o'clock ma'am""".split()
# 去撇号写法本身也是常用词（were、well、ill）时：缩写在句子里至少是原词 5 倍才直接换，至少 1/5 才排进候选。
REPLACE_RATIO, OFFER_RATIO = 5, 0.2
TOKEN = re.compile(r"[a-z]+(?:'[a-z]+)?")
CASED_TOKEN = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)?")
PAIR_WEIGHT, UNIGRAM_WEIGHT = 0.9, 0.1
# 词对至少见过 4 次才存：表比旧表还小（约 4 MB，旧表 5 MB）。2026-12-14 Taskmaster-2 用户句前 10 命中 2 次 42.9%、3 次 42.8%、
# 4 次 42.6%（2 次时表 7.8 MB）。
MIN_PAIR = 4
CORPUS_UNIGRAM, RANK_UNIGRAM = 0.6, 0.4
SKEW = 10
# Taskmaster-1 对话每句算两次：它比 Tatoeba 例句更像聊天打字。2026-12-14 两套表都没见过的 Taskmaster-2 用户句（82,597 句）
# 前 10 命中：算一次 41.6%，两次 42.8%，四次 43.1%；Tatoeba 留出句 43.4% / 42.9% / 42.2%（旧表 38.9% / 39.4%）。取两次。
TASKMASTER_WEIGHT = 2
MIN_GAIN = 10  # 比没见过的估算（0.1 × 单词概率）至少高 1 个 nat 才存，差不多的不存


def tokens(line: str) -> list[str]:
    return [token.replace("'", "") for token in TOKEN.findall(line.lower().replace("’", "'"))]


def tatoeba_texts(path: pathlib.Path, holdout: bool = False, held: bool = False):
    """(句子编号, 句子)。holdout 时按编号留出十分之一：held=False 给不留出的，held=True 只给留出的。"""
    with path.open(encoding="utf-8") as lines:
        for line in lines:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            if holdout and (zlib.crc32(parts[0].encode()) % 10 == 0) != held:
                continue
            yield parts[0], parts[2]


def taskmaster_texts(path: pathlib.Path, holdout: bool = False, held: bool = False, speaker: str | None = None):
    """(对话编号, 一句话)：Taskmaster-1 self-dialogs.json 每段对话的每句（订餐、订票、叫车这类日常对话，两边都收）。
    holdout 时按对话编号留出十分之一，同一段对话不会一半统计、一半测试。"""
    for dialog in json.loads(path.read_text(encoding="utf-8")):
        dialog_id = dialog["conversation_id"]
        if holdout and (zlib.crc32(dialog_id.encode()) % 10 == 0) != held:
            continue
        for utterance in dialog["utterances"]:
            if speaker is None or utterance["speaker"] == speaker:
                yield dialog_id, utterance["text"]


def corpus_texts(corpus, holdout: bool = False, held: bool = False):
    """统计用的全部句子：Tatoeba 例句，加上 Taskmaster-1 对话（给了的话）。"""
    tatoeba, taskmaster = corpus
    yield from tatoeba_texts(tatoeba, holdout, held)
    if taskmaster:
        for _ in range(TASKMASTER_WEIGHT):
            yield from taskmaster_texts(taskmaster, holdout, held)


def contraction_table(corpus, english: list[str], holdout: bool) -> list[tuple[str, str, object]]:
    """(去撇号写法, 缩写, 插入排名（english.txt 已有为 None）, 是否只排进候选)，不够常用的不收。"""
    plain: collections.Counter[str] = collections.Counter()
    forms: collections.Counter[str] = collections.Counter()
    for _, text in corpus_texts(corpus, holdout):
        for token in TOKEN.findall(text.lower().replace("’", "'")):
            (forms if "'" in token else plain)[token.replace("'", "")] += 1
    known = set(english)
    counts = sorted((plain[word] + forms[word] for word in english), reverse=True)
    table = []
    for form in CONTRACTIONS:
        stem = form.replace("'", "")
        used, alone = forms[stem], plain[stem]
        if used < OFFER_RATIO * alone:
            continue
        rank = None if stem in known else sum(1 for count in counts if count > used + alone)
        table.append((stem, form, rank, used < REPLACE_RATIO * alone))
    return table


def english_ranks(counts: dict[str, int], english: list[str]):
    """词频 → 插进 english.txt 的排名：english.txt 里比它常用的词有几个。"""
    ordered = sorted(-counts.get(word, 0) for word in english)
    return lambda count: bisect.bisect_left(ordered, -count)


def extra_words(corpus, english: list[str], contractions, holdout: bool) -> list[tuple[str, int]]:
    """(词, 插入排名)：english.txt 没有、Tatoeba 里常用的词，加上手写的聊天用词。--holdout 时不看留出的句子。"""
    plain: collections.Counter[str] = collections.Counter()
    apostrophe: collections.Counter[str] = collections.Counter()
    capital: collections.Counter[str] = collections.Counter()
    middle: collections.Counter[str] = collections.Counter()
    for _, text in corpus_texts(corpus, holdout):
        text = text.replace("’", "'")
        for match in CASED_TOKEN.finditer(text):
            token = match.group()
            word = token.lower().replace("'", "")
            (apostrophe if "'" in token else plain)[word] += 1
            # 句中大写的多半是人名、地名（Sami、Mennad）。句首不算：Goodbye、Hello 多在句首，大写不说明什么。
            before = text[:match.start()].rstrip(" \"'“‘(")
            if before and before[-1] not in ".!?:":
                middle[word] += 1
                if token[0].isupper():
                    capital[word] += 1
    known = set(english) | {stem for stem, *_ in contractions}
    total = lambda word: plain[word] + apostrophe[word]
    picked = {word for word in plain if word not in known and word not in BLOCKED and word.isascii() and word.isalpha()
              and len(word) >= 2 and total(word) >= EXTRA_MIN_COUNT
              and apostrophe[word] * 2 < total(word) and capital[word] * 2 < middle[word]}
    # goin、nothin：丢 g 的写法与 going 划法几乎一样；didn：didn`t 断开的半截；quot：网页转义。都不收。
    picked = {word for word in picked if not (word.endswith("in") and (word + "g" in known or word + "g" in picked))
              and word + "t" not in known and word not in ARTIFACTS}
    hand = [line.split("#")[0].strip().lower() for line in EXTRA_LIST.read_text(encoding="utf-8").splitlines()]
    hand = {word for word in hand if word and word.isascii() and word.isalpha() and word not in known}
    corpus_rank = english_ranks({word: total(word) for word in english}, english)
    # 都按 Tatoeba 词频排；手写的聊天用词（lol、omg）句子里少见，至少排到第 EXTRA_HAND_RANK 名，免得一笔划不出来。
    ranked = [(corpus_rank(total(word)), word) for word in picked - hand] + \
        [(min(corpus_rank(total(word)), EXTRA_HAND_RANK), word) for word in hand]
    return [(word, rank) for rank, word in sorted(ranked)]


def skewed_names(corpus, holdout: bool, vocab: list[str], counts: collections.Counter) -> set[str]:
    """例句偏爱的专名：句中（前一个词小写、中间只隔空格）多半首字母大写的词里，Tatoeba 词频比按 english.txt 排名估的
    高出 SKEW 倍以上的（Tom 349 倍、Mary 105 倍、Algeria 48 倍、Boston 13 倍）。I'm、I'll 不算。Monday、English、John 这类不到 2 倍的照常收。"""
    upper: collections.Counter[str] = collections.Counter()
    seen: collections.Counter[str] = collections.Counter()
    for _, text in corpus_texts(corpus, holdout):
        text = text.replace("’", "'")
        previous = None
        for match in CASED_TOKEN.finditer(text):
            token = match.group()
            if previous is not None and previous.group()[0].islower() and text[previous.end():match.start()].strip() == "" \
                    and not token.lower().startswith("i'"):
                word = token.lower().replace("'", "")
                seen[word] += 1
                if token[0].isupper() and token[1:].islower():
                    upper[word] += 1
            previous = match
    total = sum(counts.values())
    norm = sum(1.0 / (rank + 10) for rank in range(len(vocab)))
    rank = {word: index for index, word in enumerate(vocab)}
    # 只看 english.txt 里的词：不在里面的（Sami、Layla）本来就不进滑行词表，词对自然不存。
    return {word for word, count in upper.items() if word in rank and count * 2 >= seen[word] and
            counts[word] / total / (1.0 / (rank[word] + 10) / norm) >= SKEW}


def vocabulary(english: list[str], contractions, extras=()) -> list[str]:
    """english.txt 加上插进去的缩写词和补充词（同一排名时插进去的在前，缩写又在补充词前），
    与 EnglishContractions.vocabulary 一致。"""
    inserted = [(rank, 0, stem) for stem, _, rank, _ in contractions if rank is not None] + \
        [(rank, 0, word) for word, rank in extras]
    return [word for _, _, word in sorted([(rank, 1, word) for rank, word in enumerate(english)] + inserted,
                                          key=lambda item: (item[0], item[1]))]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tatoeba", required=True, type=pathlib.Path, help="eng_sentences.tsv（解压后的）")
    parser.add_argument("--taskmaster", type=pathlib.Path, help="Taskmaster-1 self-dialogs.json")
    parser.add_argument("--holdout", type=pathlib.Path)
    parser.add_argument("--output", type=pathlib.Path, default=OUTPUT)
    parser.add_argument("--contractions-output", type=pathlib.Path, default=CONTRACTIONS_OUTPUT)
    parser.add_argument("--extra-output", type=pathlib.Path, default=EXTRA_OUTPUT)
    args = parser.parse_args()
    holdout = bool(args.holdout)
    corpus = (args.tatoeba, args.taskmaster)

    # 与 EnglishContractions.kt 同一套排名：去空白、小写，重复的词按第一次出现。
    english = list(dict.fromkeys(line.strip().lower() for line in VOCAB.read_text(encoding="utf-8").splitlines() if line.strip()))
    contractions = contraction_table(corpus, english, holdout)
    args.contractions_output.write_text("# 滑行用的英文缩写，由 tools/glide_lab/build_english_bigrams.py 从 Tatoeba 英文句子和 Taskmaster-1 对话统计生成。\n"
        "# 去撇号写法 缩写 [插入排名] [?]：有排名的是 english.txt 没有的词，按排名插进滑行词表；? 表示原词也常用，缩写只排进候选。\n" +
        "".join(" ".join([stem, form] + ([str(rank)] if rank is not None else []) + (["?"] if offer else [])) + "\n"
                for stem, form, rank, offer in contractions),
        encoding="utf-8", newline="\n")
    extras = extra_words(corpus, english, contractions, holdout)
    args.extra_output.write_text("# 滑行词表补充词（english.txt 没有的常用词），由 tools/glide_lab/build_english_bigrams.py 从 Tatoeba 英文句子和 Taskmaster-1 对话统计生成。\n"
        "# 词 插入排名：按排名插进滑行词表，只给滑行和滑行双词表用。\n" +
        "".join(f"{word} {rank}\n" for word, rank in extras), encoding="utf-8", newline="\n")
    vocab = vocabulary(english, contractions, extras)
    known = set(vocab)
    pairs_count: collections.Counter[tuple[str, str]] = collections.Counter()
    first: collections.Counter[str] = collections.Counter()
    words_count: collections.Counter[str] = collections.Counter()
    sentences = [tokens(text) for _, text in corpus_texts(corpus, holdout)]
    for words in sentences:
        words_count.update(words)
    # 例句偏爱的专名（Tom、Mary 占全部词的百分之四）：带上它们的词对不存，for 后面不该出 tom、that 后面不该出 mary；
    # 前一个词的总数照算，别的词对的概率不被抬高。
    skewed = skewed_names(corpus, holdout, english, words_count)
    print(f"skewed names: {sorted(skewed)}")
    for words in sentences:
        for a, b in zip(words, words[1:]):
            first[a] += 1
            if a not in skewed and b not in skewed:
                pairs_count[(a, b)] += 1

    # 单词概率：Tatoeba 词频 0.6，english.txt 排名估算 0.4（Tatoeba 是例句，Tom、Mary 这类例句人名偏多，排名那份拉回来），
    # 两边都没出现的词也有一个很小的概率。
    rank_prob = {word: 1.0 / (rank + 10) for rank, word in enumerate(vocab)}
    sums = [sum(table[word] for word in vocab) for table in (words_count, rank_prob)]
    unigram = {word: CORPUS_UNIGRAM * words_count[word] / sums[0] + RANK_UNIGRAM * rank_prob[word] / sums[1] for word in vocab}

    rows = []
    for (a, b), count in pairs_count.items():
        if count < MIN_PAIR or a not in known or b not in known:
            continue
        p = UNIGRAM_WEIGHT * unigram[b] + PAIR_WEIGHT * count / first[a]
        score = round(-math.log(p) * 10)
        if round(-math.log(UNIGRAM_WEIGHT * unigram[b]) * 10) - score >= MIN_GAIN:
            rows.append((a, b, score))
    rows.sort()
    singles = "".join(f"{word} {min(255, round(-math.log(unigram[word]) * 10))}\n" for word in vocab)
    args.output.write_text(singles + "".join(f"{a} {b} {score}\n" for a, b, score in rows), encoding="utf-8", newline="\n")
    print(f"{len(extras)} extra words -> {args.extra_output}")
    print(f"{len(rows)} pairs -> {args.output} ({args.output.stat().st_size} bytes)")
    if holdout:
        held = [" ".join(words) for _, text in tatoeba_texts(args.tatoeba, True, held=True)
                if 2 <= len(words := tokens(text)) <= 12 and all(word in known for word in words)]
        args.holdout.write_text("\n".join(held) + "\n", encoding="utf-8")
        print(f"{len(held)} held-out lines -> {args.holdout}")
        if args.taskmaster:
            # 对话测试句只取用户说的话（打字的人是用户），写在留出文件旁边。
            path = args.holdout.with_name(args.holdout.name + ".taskmaster")
            held = [" ".join(words) for _, text in taskmaster_texts(args.taskmaster, True, held=True, speaker="USER")
                    if 2 <= len(words := tokens(text)) <= 12 and all(word in known for word in words)]
            path.write_text("\n".join(held) + "\n", encoding="utf-8")
            print(f"{len(held)} held-out dialog lines -> {path}")


if __name__ == "__main__":
    main()
