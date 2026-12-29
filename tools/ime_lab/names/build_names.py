#!/usr/bin/env python3
"""人名题（2026-12-25）：联系人那种名字打不打得出来，挑过一次以后记不记得住、写进句子里出不出得来。

  git clone --depth 1 https://github.com/psychbruce/ChineseNames 别处
  python3 -I build_names.py 别处/ChineseNames/data-csv OUT [--three 240] [--two 120] [--called 120]     需要 pypinyin

名字是随机拼的，不是照着任何人写的：姓按公开的姓氏人口比例抽（Faker zh_CN 的表，MIT）；名按人数比例，一半从全国最常见的
一千个名里抽，一半从八十年代到零零年代各年代最常见的一百个里抽（ChineseNames，Bao 2023，1930–2008 年的汇总人数）。
那份数据只许非商业用途：只在这里拿来出题，**不进仓库、不进词库**，补词的单子（tools/dictionaries/given_names/）也没有照着它写。
三种：三个字的（张梓涵）、两个字的（李娜）、姓加称呼（王总、陈老师、小李）。
OUT/names.tsv 一行一个：编号、一半（tune / final，按文字哈希）、种类、文字、拼音（' 隔开）、名（三个字的才有）。
OUT/lines.tsv 带名字的句子：编号、名字编号、文字、拼音。只用来量，不进词库。
"""
import argparse
import csv
import hashlib
import random
from pathlib import Path

SURNAMES = {"王": 7.17, "李": 7.0, "张": 6.74, "刘": 5.1, "陈": 4.61, "杨": 3.22, "黄": 2.45, "吴": 2.0, "赵": 2.0, "周": 1.9,
            "徐": 1.45, "孙": 1.38, "马": 1.29, "朱": 1.28, "胡": 1.16, "林": 1.13, "郭": 1.13, "何": 1.06, "高": 1.0, "罗": 0.95,
            "郑": 0.93, "梁": 0.85, "谢": 0.76, "宋": 0.7, "唐": 0.69, "许": 0.66, "邓": 0.62, "冯": 0.62, "韩": 0.61, "曹": 0.6,
            "彭": 0.58, "蔡": 0.53, "潘": 0.52, "田": 0.52, "董": 0.51, "袁": 0.5, "于": 0.48, "余": 0.48, "叶": 0.48, "蒋": 0.48,
            "杜": 0.47, "苏": 0.46, "魏": 0.45, "程": 0.45, "吕": 0.45, "丁": 0.43, "沈": 0.41, "姚": 0.4, "卢": 0.4, "钟": 0.4,
            "崔": 0.38, "谭": 0.38, "陆": 0.36, "汪": 0.36, "范": 0.36, "廖": 0.34, "石": 0.34, "金": 0.31, "韦": 0.3, "贾": 0.3}
CALLED = """{}总 {}哥 {}姐 {}老师 {}经理 {}主任 {}医生 {}叔 {}阿姨 {}工 {}律师 {}教授 {}师傅 {}老板 {}局 {}队 {}校长 {}先生 {}女士 {}同学
小{} 老{} 小{} 老{}""".split()
LINES = ["{}明天来吗", "你问一下{}", "我跟{}说过了", "{}还没回我", "把文件发给{}", "{}你在吗", "晚上和{}一起吃饭", "这个是{}负责的"]


def main():
    p = argparse.ArgumentParser()
    p.add_argument("source")
    p.add_argument("out")
    for name, n in (("--three", 240), ("--two", 120), ("--called", 120)):
        p.add_argument(name, type=int, default=n)
    a = p.parse_args()
    from pypinyin import lazy_pinyin
    table = lambda name: csv.DictReader(open(Path(a.source) / name, encoding="utf-8-sig"))
    everyone = {r["name"]: int(r["n.male"]) + int(r["n.female"]) for r in table("top1000name.prov.csv")}
    young = {}
    for r in table("top100name.year.csv"):
        for year in ("1980", "1990", "2000"):
            young[r["name.all." + year]] = young.get(r["name.all." + year], 0) + int(r["n.all." + year])
    # 表里混着「王氏」这样的登记，不是名。
    pools = {n: [({k: v for k, v in t.items() if len(k) == n and "氏" not in k}) for t in (everyone, young)] for n in (1, 2)}
    pick = lambda n, i: rng.choices(*zip(*pools[n][i % 2].items()))[0]
    one = lambda text: [x.replace("ü", "v") for x in lazy_pinyin(text, v_to_u=True)]
    rng, seen, rows = random.Random(20261225), set(), []
    surname = lambda: rng.choices(list(SURNAMES), list(SURNAMES.values()))[0]
    for kind, count in (("three", a.three), ("two", a.two), ("called", a.called)):
        n = 0
        while n < count:
            s = surname()
            given = pick(2, n) if kind == "three" else pick(1, n) if kind == "two" else ""
            pattern = rng.choice(CALLED) if kind == "called" else "{}"
            text = pattern.format(s + given)
            if text in seen:
                continue
            seen.add(text)
            n += 1
            # 姓单独读（"曾、单"这类多音姓不在表里），名和称呼按词读。
            left, right = pattern.split("{}")
            code = (one(left) if left else []) + one(s) + (one(given) if given else []) + (one(right) if right else [])
            half = "final" if int(hashlib.sha256(text.encode()).hexdigest(), 16) % 2 else "tune"
            rows.append((f"{kind}{n:03}", half, kind, text, "'".join(code), given))
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    (out / "names.tsv").write_text("".join("\t".join(r) + "\n" for r in rows), encoding="utf-8")
    lines = []
    for i, r in enumerate(rows):
        for k in range(2):
            left, right = LINES[(i * 3 + k * 2) % len(LINES)].split("{}")
            code = (one(left) if left else []) + r[4].split("'") + (one(right) if right else [])
            lines.append((f"{r[0]}-{k}", r[0], left + r[3] + right, "'".join(code)))
    (out / "lines.tsv").write_text("".join("\t".join(r) + "\n" for r in lines), encoding="utf-8")
    print(len(rows), "个名字", len(lines), "句")


if __name__ == "__main__":
    main()
