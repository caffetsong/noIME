#!/usr/bin/env python3
"""雾凇删掉或压到最低的常用词补回来：地名（金华、宜兴、常州、大理）和另一种写法（其它、作出、叫做）。

雾凇拼音把不少两个字的地名注释掉或把权重写成 1（「降频、注释了很多两个字的不常用地名」），打 jinhua 没有「金华」，
changzhou 先出「长轴」「长洲」；异形词只留规范写法，打 qita 没有「其它」。生成 app/data/cyime_restored_words.tsv，
构建时和 cyime_domain_terms.tsv 一样只往上提：词库里有的不到这个权重才提到，没有的才加。

    npm pack china-division@2.7.0 && tar xzf china-division-2.7.0.tgz   # 行政区划（MIT）
    pip install jieba==0.42.1 pypinyin==0.56.0                          # 词频、读音（都是 MIT）
    python3 tools/dictionaries/restored_words.py package/dist <雾凇构建产物目录 rime_ice>

权重（和雾凇词库同一把尺子；绍兴 9.8 万、衢州 2.5 万、余姚 7 千）：
  地级市、州、盟 8000–20000，县、县级市、旗、有名的区 100–2000（别的区词库里没有才补），按 jieba 的词频在里面取；
  同键有常用词（4000 以上）的，压在它下面。
  常见的念错、口语念法（nei ge 那个、hong pei 烘焙）取原词的十分之一，压在同音的常用词下面，名单 tools/dictionaries/misreadings.txt。
  日常词 1000，名单 tools/dictionaries/everyday_words.txt。
  另一种写法取规范写法的十分之一（最少 100，不超过规范写法；名单里第三列写了几就取几分之一），名单 tools/dictionaries/variant_spellings.txt。
读音优先用词库里带「市、县」的整名（六安市 lu an shi），没有的用 pypinyin 按整名注音。
"""
import json
import re
import sys
from pathlib import Path

import jieba
import jieba.posseg
from pypinyin import lazy_pinyin

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "app/data/cyime_restored_words.tsv"
SKIP = re.compile("天衢|渤海|冀南|衡水滨湖|市辖|直辖|开发区|园区|管理区|示范|高新|产业|工业|集聚|度假|合作区|农场|林区|矿区$")
PEOPLES = ("土家|布依|哈尼|朝鲜|蒙古|哈萨克|柯尔克孜|塔吉克|锡伯|达斡尔|鄂温克|鄂伦春|满|回|藏|羌|苗|侗|壮|瑶|彝|傣|白|黎|畲|水|土|"
           "撒拉|东乡|保安|裕固|仡佬|仫佬|毛南|景颇|傈僳|纳西|拉祜|佤|布朗|普米|怒|独龙|各")
READINGS = {"朴朴": "pu pu", "称多": "chen duo", "丹棱": "dan leng", "绥棱": "sui leng", "长泰": "chang tai", "仔姜": "zi jiang", "降重": "jiang chong"}  # 词库和 pypinyin 都不对的
COMMON = 4000  # 同键的词到这个权重才算常用、地名要让；长轴、胡诌这类不让
TAIWAN = {"新北": 1, "桃园": 1, "台中": 1, "台南": 1, "高雄": 1, "基隆": 1, "新竹": 1, "嘉义": 1, "宜兰": 1, "南投": 1, "彰化": 1,
          "云林": 1, "屏东": 1, "花莲": 1, "台东": 1, "澎湖": 1, "苗栗": 1, "金门": 1, "垦丁": 2, "淡水": 2, "九份": 2}


def short_name(full):
    if "自治" in full:
        name = re.sub("自治[州县旗]$", "", full)
        name = re.split(f"(?:{PEOPLES})族", name)[0]
        return re.sub("(蒙古|哈萨克|柯尔克孜|塔吉克|锡伯|东乡|仫佬|裕固)$", "", name) or name
    return re.sub("(回族区|达斡尔族区|地区|新区|特区|[市县区旗盟])$", "", full)


def places(directory):
    jieba.posseg.dt.initialize()
    tags = jieba.posseg.dt.word_tag_tab
    result = {name: (level, name) for name, level in TAIWAN.items()}
    for file, level in (("cities", 1), ("areas", 2)):
        for row in json.loads((directory / f"{file}.json").read_text(encoding="utf-8")):
            full = row["name"]
            name = short_name(full)
            if SKIP.search(full) or not 2 <= len(name) <= 4:
                continue
            # 市辖区多半只跟「区」一起说（新城区、桥东区）；单说也认得的 jieba 标成地名，和县一样。
            # 其余的（萧山、奉化、武进）词库里没有才补，不往上提：和平、友好、前进也是区名。
            if full.endswith("区") and not full.endswith("地区") and not (
                    tags.get(name, "").startswith("ns") and jieba.dt.FREQ.get(name, 0) >= 20):
                result.setdefault(name, (3, full))
                continue
            if name not in result or level < result[name][0]:
                result[name] = (level, full)
    return result


def main():
    divisions, ice = Path(sys.argv[1]), Path(sys.argv[2])
    jieba.initialize()
    dictionary = {}
    for file in ("base", "ext", "tencent"):
        for line in (ice / f"cn_dicts/{file}.dict.yaml").read_text(encoding="utf-8").splitlines():
            fields = line.split("\t")
            if len(fields) == 3 and not line.startswith("#") and fields[2].isdigit():
                dictionary.setdefault(fields[0], {}).setdefault(fields[1], int(fields[2]))

    def best(text):
        return max(dictionary.get(text, {"": 0}).items(), key=lambda item: item[1])

    # 拼音相同、九键上数字相同的词里，各自最常用的那个：山南不该压过烧脑，阜新不该压过负心。
    keys = str.maketrans("abcdefghijklmnopqrstuvwxyz", "22233344455566677778889999")
    names = places(divisions)
    strongest = {}
    for text, codes in dictionary.items():
        if len(text) > 1 and text not in names:
            for code, weight in codes.items():
                typed = code.replace(" ", "")
                for key in (typed, typed.translate(keys)):
                    strongest[key] = max(strongest.get(key, 0), weight)

    rows = []
    for name, (level, full) in sorted(names.items()):
        known = best(name)[0] or " ".join(best(full)[0].split()[:len(name)])
        code = READINGS.get(name) or known or " ".join(lazy_pinyin(full, v_to_u=False)[:len(name)]).replace("ü", "v")
        count = jieba.dt.FREQ.get(name, 0)
        weight = min(20000, max(8000, count * 40)) if level == 1 else min(2000, max(100, count * 6))
        typed = code.replace(" ", "")
        for key in (typed, typed.translate(keys)):
            rival = strongest.get(key, 0)
            if COMMON <= rival <= weight:
                weight = rival - 1
        if level == 3 and name in dictionary:
            continue
        if best(name)[1] < weight:
            rows.append((name, code, weight))
    places_count = len(rows)
    for line in (ROOT / "tools/dictionaries/variant_spellings.txt").read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        variant, standard, share = (line.split() + ["10"])[:3]
        code, weight = best(standard)
        if not code or variant in dictionary:
            sys.exit(f"{variant} {standard}：规范写法不在词库里，或另一种写法已经有了")
        rows.append((variant, code, min(weight, max(100, weight // int(share)))))
    everyday = 0
    for line in (ROOT / "tools/dictionaries/everyday_words.txt").read_text(encoding="utf-8").splitlines():
        for text in [] if line.startswith("#") else line.split():
            if text in dictionary:
                sys.exit(f"{text}：词库里已经有了")
            code = READINGS.get(text) or " ".join(lazy_pinyin(text, v_to_u=False)).replace("ü", "v")
            rows.append((text, code, 1000))
            everyday += 1
    misread = 0
    for line in (ROOT / "tools/dictionaries/misreadings.txt").read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        text, code = line.split(" ", 1)
        if text not in dictionary or code in dictionary[text]:
            sys.exit(f"{line}：词库里没有这个词，或者本来就有这个读音")
        rival = strongest.get(code.replace(" ", ""), 0)
        weight = max(100, best(text)[1] // 10)
        rows.append((text, code, weight if rival < 100 else min(weight, rival - 1)))
        misread += 1
    head = ("# 雾凇删掉或压到最低的常用词：地名、另一种写法、日常词、常见的另一种念法。由 tools/dictionaries/restored_words.py 生成，请勿手改。\n"
            "# 构建时和 cyime_domain_terms.tsv 一样只往上提权重。词<TAB>拼音<TAB>权重\n")
    OUT.write_text(head + "".join(f"{t}\t{c}\t{w}\n" for t, c, w in rows), encoding="utf-8", newline="\n")
    print(f"地名 {places_count} 个，另一种写法 {len(rows) - places_count - everyday - misread} 个，日常词 {everyday} 个，常见的另一种念法 {misread} 个")


if __name__ == "__main__":
    main()
