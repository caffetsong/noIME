"""照误读、口语读音打的整句评测题：从已有的题（build_set.py 的 cases.tsv、build_spoken_set.py 的 spoken-cases.tsv）改打法，字不变。

app/data/cyime_misread.tsv 里的词（东莞 dong wan、着急 zhuo ji、这个 zhei ge）在句子里出现时，这个词照误读打，别的字照原来的打；
一句只换一处。每个词每种读法最多 LIMIT 句（按文字的哈希挑，稳定），免得「这个」占掉一大半。只用来量，不进词库、训练文本或安装包。

    python3 -I build_misread_set.py MISREAD.tsv OUT.tsv CASES.tsv...

输出 id half group text pinyin，group 是那个词。
"""
import collections
import hashlib
import sys

LIMIT = 12


def main():
    table, out, sources = sys.argv[1], sys.argv[2], sys.argv[3:]
    words = collections.defaultdict(list)
    for line in open(table, encoding="utf-8"):
        if not line.startswith("#"):
            text, code, _ = line.rstrip("\n").split("\t")
            words[text].append(code.split())
    longest = max(map(len, words))
    found, seen = collections.defaultdict(list), set()
    for source in sources:
        for line in open(source, encoding="utf-8").read().split("\n")[1:]:
            r = line.split("\t")
            if len(r) < 5 or r[3] in seen or len(r[3]) < 4:
                continue
            seen.add(r[3])
            text, syllables = r[3], r[4].split("'")
            at = 0
            while at < len(text):
                n = next((n for n in range(min(longest, len(text) - at), 1, -1) if text[at:at + n] in words), 0)
                for code in words.get(text[at:at + n], []) if n else []:
                    if code != syllables[at:at + n]:
                        found[text[at:at + n], " ".join(code)].append((r[1], text, syllables[:at] + code + syllables[at + n:]))
                at += n or 1
    count = 0
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write("id\thalf\tgroup\ttext\tpinyin\n")
        for (word, code), rows in sorted(found.items()):
            rows.sort(key=lambda row: hashlib.sha256(("misread" + row[1]).encode()).digest())
            for half, text, syllables in rows[:LIMIT]:
                count += 1
                f.write(f"m{count:05}\t{half}\t{word}\t{text}\t{chr(39).join(syllables)}\n")
    print(count, "cases,", len(found), "readings")


if __name__ == "__main__":
    main()
