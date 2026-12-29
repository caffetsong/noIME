"""最常整条单独发出去的短句（两到五个字）：从公开的词组模型里数，不碰任何人的聊天。

词组模型（安装包里那一份 .lm，公开语料训的）记着每个词后面接什么、一条消息在哪里结束。从消息开头一路走到结尾，只走语料里真的
接在一起出现过的，就得到「哈哈、是的、我也是、睡不着」这样一张带概率的表。用来看九键、14 键、26 键打这些话排第几（2026-12-24）。

    python3 -I tools/ime_lab/say_list.py 整句模型.lm 雾凇词库目录/cn_dicts 8e-7 5 > say.tsv      # 文字<TAB>概率，约 6 万条，半分钟

模型里只有词的哈希，词的写法从雾凇四张表（8105、base、ext、tencent）里对回来，对不上的（约一成，多是英文）跳过。
"""
import collections
import math
import re
import struct
import sys
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE / "ngram")]
from ext_weights import FastModel  # noqa: E402

HAN = re.compile("[\u4e00-\u9fff]{1,5}$")


class Messages:
    def __init__(self, model, dictionaries, least, longest):
        self.m, self.least, self.longest, self.found = FastModel(str(model)), math.log(least), longest, collections.defaultdict(float)
        self.bytes = np.frombuffer(self.m.m, dtype=np.uint8)
        self.text, self.length = [None] * self.m.words, np.full(self.m.words, 99, dtype=np.int32)
        for name in ("8105", "base", "ext", "tencent"):
            body = False
            for line in open(Path(dictionaries) / f"{name}.dict.yaml", encoding="utf-8"):
                if line.strip() == "...":
                    body = True
                elif body and not line.startswith("#"):
                    word = line.split("\t")[0].strip()
                    ident = self.m.id(word) if HAN.match(word) else None
                    if ident is not None and 0 <= ident < self.m.words:
                        self.text[ident], self.length[ident] = word, len(word)

    def ids(self, offset, begin, end):
        a = self.bytes[offset + 3 * begin:offset + 3 * end].reshape(-1, 3).astype(np.uint32)
        return a[:, 0] | (a[:, 1] << 8) | (a[:, 2] << 16)

    def values(self, offset, begin, end):
        return np.frombuffer(self.m.m, dtype="<i2", count=end - begin, offset=offset + 2 * begin) / 1024.0

    def walk(self, bigram, word, logp, text):
        """word: the last word; bigram: where (the word before it, word) is stored, None at the start."""
        m = self.m
        begin, stop = struct.unpack_from("<II", m.m, m.begin_offset + 4 * word)
        after, p = self.ids(m.next_offset, begin, stop), self.values(m.logp_offset, begin, stop).copy()
        at = np.searchsorted(after, m.eos)
        end = float(p[at]) if at < len(after) and after[at] == m.eos else m.entry(word)[2] + m.lower(m.eos)
        if bigram is not None:
            backoff = m._value(m.backoff_offset, bigram)
            p, end = p + backoff, end + backoff
            t0, t1 = m._tri_begin(bigram), m._tri_begin(bigram + 1)
            if t1 > t0:
                third, q = self.ids(m.tri_next_offset, t0, t1), self.values(m.tri_logp_offset, t0, t1)
                where = np.searchsorted(after, third)
                known = where < len(after)
                known[known] &= after[where[known]] == third[known]
                p[where[known]] = q[known]
                at = np.searchsorted(third, m.eos)
                if at < len(third) and third[at] == m.eos:
                    end = float(q[at])
        if len(text) >= 2 and logp + end > self.least - 1:
            self.found[text] += math.exp(logp + end)
        room = self.longest - len(text)
        if room > 0:
            for i in np.nonzero((p + logp > self.least) & (after < m.words))[0]:
                nxt = int(after[i])
                if self.length[nxt] <= room:
                    self.walk(begin + int(i), nxt, logp + float(p[i]), text + self.text[nxt])


def main():
    model, dictionaries, least, longest = sys.argv[1], sys.argv[2], float(sys.argv[3]), int(sys.argv[4])
    messages = Messages(model, dictionaries, least, longest)
    messages.walk(None, messages.m.bos, 0.0, "")
    for text, p in sorted(messages.found.items(), key=lambda item: (-item[1], item[0])):
        if p > least:
            print(f"{text}\t{p:.3e}")


if __name__ == "__main__":
    main()
