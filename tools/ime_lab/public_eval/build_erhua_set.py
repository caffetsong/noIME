"""儿化只打一个 r 的整句评测题：从已有的题（build_spoken_set.py 的 spoken-cases.tsv、build_set.py 的 cases.tsv）改打法，字不变。

句子里读作儿化的 儿（这儿、一会儿、玩儿）打一个 r，别的字照原来的打；儿 自己成一个音节的词（女儿、儿子、婴儿）照旧打 er。
不看 app/data/cyime_erhua.tsv，表里没收的儿化也在题里，所以量得出收得全不全。只用来量，不进词库、训练文本或安装包。

    python3 -I build_erhua_set.py OUT.tsv CASES.tsv...

输出和来源同样的列，group 是儿化的那个字加 儿。跑的时候 request.json 写 "short": true（双拼没有这种打法，那一列是占位的）。
"""
import re
import sys

# 儿 是一个完整音节的词；前面这个字加 儿 就算（女儿、小女儿、男儿）。
WHOLE = re.compile("[女男婴幼胎孤少妻患宠健侄育混灵月仙]儿|^儿|儿[子童女孙媳科时歌戏]|小儿科|托儿所|新生儿|幸运儿|模特儿|罕见儿|我儿|吾儿|孩儿")


def main():
    out, sources = sys.argv[1], sys.argv[2:]
    head, seen, count = None, set(), 0
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        for source in sources:
            lines = open(source, encoding="utf-8").read().split("\n")
            if head is None:
                head = lines[0]
                f.write(head + "\n")
            for line in lines[1:]:
                r = line.split("\t")
                if len(r) < 5 or "儿" not in r[3] or r[3] in seen:
                    continue
                seen.add(r[3])
                whole = {i for m in WHOLE.finditer(r[3]) for i in range(m.start(), m.end())}
                syllables = r[4].split("'")
                at = [i for i, c in enumerate(r[3]) if c == "儿" and i not in whole and syllables[i] == "er"]
                if not at:
                    continue
                for i in at:
                    syllables[i] = "r"
                r[0], r[2], r[4] = "h" + r[0], r[3][at[0] - 1:at[0] + 1], "'".join(syllables)
                f.write("\t".join(r[:len(head.split("\t"))]) + "\n")
                count += 1
    print(count, "cases")


if __name__ == "__main__":
    main()
