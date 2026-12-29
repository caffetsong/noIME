"""被 70/30 聊天混合误压的常用词，成批找出来，生成 app/data/cyime_chat_floor.tsv（只往上提）。

起因：2026-12-23 用户实测九键 6342 打不出「没啊」。chat_base_weights.py 按聊天次数把雾凇词频混了 30%，聊天次数表里没有的词
按 1 次算，权重一下掉到原来的几十分之一。没有次数的有两种，都不是真的没人说：分词时总被切开的（来|了、点|赞、没|啊），
和做次数表时整类漏掉的（日本、操作、合同、混蛋）。结果九键打 riben 先出「私奔」，laile 先出「开了、开课、来客」。

这里改用词组模型（公开语料，安装包里那一份 .lm）估每个词在聊天里有多常说：模型里的整词概率，加上切成两三段时的概率
（只算语料里真的接在一起出现过的）。换到雾凇词频的总数上，记作 n。两条规则，只提不降：

  1. 两个字、单独说得出口的词（整条消息就是它的占三成以上，或 jieba 词典里有）：权重至少 n / 10。
  2. 雾凇原来 5000 以上、jieba 词典里有的词：本该混成 原权重^0.7 × n^0.3，现在不到它三分之一的，提到它的六成。
  3. 词典里根本没有的「单字 + 语气词」（赞啊、早呀、对哇、谁了、哎呦）：九键两个音节只出词典里的词，没有就整个打不出来，
     只能一个字一个字点。单字要是动词、形容词、代词、叹词（号、斤、岁 这类跟在数字后面的不算），单独说得出口。补进去，最多 3000，
     和 cyime_user_fixes.tsv 里「没啊、在呢」那批一样：打得出来，不抢更常说的词。

  4. 单独打一个两字词时的先后（2026-12-24）：同一串键上，聊天里明显更常说的两字词（至少 1.5 倍）还排在后面的，权重提到
     1.76 × 原权重^0.4 × n^0.6（多半是六成看聊天、四成看书面），够不着就不动。前三条先做完，这一条只在它们的结果上加，不改它们。
     只有提了能越过别人（九键或 14 键）才提。书面里常用得多的（jieba 词频三倍以上：小组、建立、概括）不让，除非聊天里
     差八倍以上；不让的，提到它的三成为止（九键上权重差不到 2.7 倍的由词组模型定先后）。人名、专名不提；难听的、出人命的不主动换到第一个。

  5. 词典里没有、常常整条单独发出去的两字说法（生快、好赞、为毛、哦豁；数字后面的 年了、岁的）：九键两个音节只出词典里的词，
     不补就整个打不出来。照第 3 条补，最多 3000。同音词更常说的（多半是错别字）、人名、作者删掉的词不补；
     九键本来就拼得出来排第一的（天了、个赞、得瑟、起的）不补，补进词典反而靠后。

不越过更常说的：同一串九键数字、字数相同的词里，谁的 n 不比它小，就排在谁后面。三个字以上的词在 14 键、26 键上还常打首字母，
首字母在 14 键上按同样几个键的也这样比（不然 起来时 会被 浅蓝色、快去吧 被 狂犬病 顶掉）。
不提的（照旧打得出，只是不主动往前放）：骂人、粗俗和身体部位的、自杀自残的、的/了/吗 开头的碎片、「…得/地/着」（另有规则，见 particle_weights.py），还有雾凇里权重明显
不是词频的（1000 万以上）。

    pip install jieba==0.42.1            # MIT，只用词典判断是不是一个词
    python3 -I tools/ime_lab/chat_floor_table.py 整句模型.lm 雾凇压缩包.zip 生成好的rime_ice目录 app/data/cyime_chat_floor.tsv

雾凇压缩包是 tasks-chinese.gradle.kts 里固定的那一版；rime_ice 目录是没有这张表时 prepareChineseDictionaries 的产物。
"""
from __future__ import annotations

import collections
import io
import math
import re
import struct
import sys
import zipfile
from pathlib import Path

import jieba
import jieba.posseg

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE / "ngram"))
from ext_weights import FastModel  # noqa: E402

SHARE, MESSAGE, MIN_WORD, MIN_NEW = 0.1, 0.3, 2e-7, 1e-6
PARTICLES = {"啊": "a", "吗": "ma", "吧": "ba", "呢": "ne", "呀": "ya", "啦": "la", "嘛": "ma", "哦": "o", "哇": "wa", "呗": "bei",
             "咯": "lo", "诶": "ei", "哈": "ha", "噢": "o", "喔": "o", "哟": "yo", "耶": "ye", "了": "le", "么": "me", "呐": "na",
             "嘞": "lei", "哒": "da", "呦": "you"}
BEFORE, ALSO = "varep", set("真约别不妈")  # jieba's tags of the characters a particle follows, and a few it tags otherwise
MIN_SPOKEN, SPOKEN_ALONE, SPOKEN_TOP = 1e-6, 0.25, 3000
FIRST_ALREADY = set("真哒 出吗 怕啊 转啊".split())  # nine keys already spell these first; as a word they fell behind 真大, 出马…
BLEND, GAP, MIN_FORMAL, FORMAL_BASE = 0.6, 3, 1e-7, 5000
CHAT, LEVEL, MIN_CHAT = 0.6, 1.76, 2e-6  # LEVEL: the median of now / (weight^0.4 × n^0.6) over the common two-character words
CLEARLY, WRITTEN, SPOKEN_ANYWAY = 1.5, 3, 8
BEHIND = 0.3  # nine keys let the word model order words whose weights are within e (whole_word_weight_margin)
NOT_FIRST = re.compile("几把|撒尿|毒品|擦边|投敌|腐女|快滚|滚出|狗贼|约炮|裤裆|黑鬼|[拉狗]屎|尸体|俘虏|囚犯|沙雕|诈骗")  # rule 4 only
SCALE = 1.08  # 聊天次数正常的 3 万个两字词，现在的权重和 原^0.7 × n^0.3 之比的中位数
VULGAR = re.compile("[屄肏屌艹婊]|[傻煞牛装苦撕逗懵二沙]逼|逼[逼叨]|[我日]操|操[你他她它蛋逼]|[卧握我]草|[卧握]槽|煞笔|傻比|沙比|尼玛|妈的|鸡巴|狗日|贱人|去死|撒币|[乳胸臀]|屁股|阴[茎道部唇]|处女|性[交爱欲奴]|做爱|裸体|强奸|卖淫|嫖|色情|淫"
                    "|[轮鸡通]奸|贱[货人种]|[下犯]贱|妓|智障|白痴|脑残|基佬|鬼子|裸[体照]|赤裸|全裸|毒龙|自杀|自残|跳楼|割腕|上吊")
FRAGMENT = re.compile("^[的了啊吗呢吧嘛啦呀着地得]")
OWN_RULE = re.compile("[得地着]$")
HAN = re.compile("[\u4e00-\u9fff]{2,4}")
KEYS = {c: str(d) for d, letters in enumerate(("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz"), 2) for c in letters}
KEYS14 = {c: group for group in ("qw", "er", "ty", "ui", "op", "as", "df", "gh", "jk", "l", "zx", "cv", "bn", "m") for c in group}
NOT_A_COUNT = 10_000_000
HEADER = """\
# 被 70/30 聊天混合误压的常用词，和同一串键上聊天里明显更常说却排在后面的两字词（2026-12-24），tools/ime_lab/chat_floor_table.py 生成，不要手改。
# 和 cyime_user_fixes.tsv 一样只往上提：现在的权重不到这个数才提到。text<TAB>code<TAB>weight
"""


def rows(lines):
    body = False
    for line in lines:
        line = line.rstrip("\n")
        if line.strip() == "...":
            body = True
        elif body and not line.startswith("#"):
            fields = line.split("\t")
            if len(fields) >= 3 and fields[2].strip().isdigit():
                yield fields[0], fields[1], int(fields[2])


class Usage:
    """How often chat writes a text: as a word of the model, or as two or three words seen next to each other."""

    def __init__(self, path):
        self.m = FastModel(str(path))

    def seen(self, history, word):
        if history is None or word is None:
            return None
        begin, end = struct.unpack_from("<II", self.m.m, self.m.begin_offset + 4 * history)
        k = self.m._find(self.m.next_offset, begin, end, word)
        return None if k is None else self.m._value(self.m.logp_offset, k)

    def splits(self, text):
        m = self.m
        for k in range(1, len(text)):
            ids = m.id(text[:k]), m.id(text[k:])
            if self.seen(*ids) is not None:
                yield ids
        if len(text) == 3:
            ids = tuple(m.id(c) for c in text)
            if self.seen(*ids[:2]) is not None and self.seen(*ids[1:]) is not None:
                yield ids

    def of(self, text):
        m, total, whole = self.m, 0.0, self.m.id(text)
        if whole is not None:
            total += math.exp(m.ml(whole))
        for ids in self.splits(text):
            p = m.ml(ids[0]) + m.logp(ids[0], ids[1])
            total += math.exp(p + (m.logp3(*ids) if len(ids) == 3 else 0))
        return total

    def alone(self, text):
        """P that a whole message is this text."""
        m, total, whole = self.m, 0.0, self.m.id(text)
        ways = [(whole,)] if whole is not None else []
        for ids in ways + list(self.splits(text)):
            p, before = 0.0, (m.bos,)
            for word in ids + (m.eos,):
                p += m.logp(before[-1], word) if len(before) == 1 else m.logp3(before[-2], before[-1], word)
                before += (word,)
            total += math.exp(p)
        return total


def spoken(characters, texts, usage, tag):
    """{(text, code): P} of a character and a particle said on their own and in no dictionary.
    characters: {character: its most used reading}; texts: every word of every dictionary."""
    found = {}
    for character, reading in characters.items():
        if not (tag(character)[:1] in BEFORE or character in ALSO):
            continue
        for particle, code in PARTICLES.items():
            text = character + particle
            if character == particle or text in texts or text in FIRST_ALREADY or VULGAR.search(text) or FRAGMENT.search(text):
                continue
            used = usage.of(text)
            if used >= MIN_SPOKEN and usage.alone(text) >= SPOKEN_ALONE * used:
                found[text, reading + " " + code] = used
    return found


def floors(original, current, usage, is_word, added=()):
    """{(text, code): weight} to raise to. original: rime-ice's base weights; current: the built ones."""
    total = sum(original.values())
    readings = collections.defaultdict(list)
    for (text, code), weight in original.items():
        if HAN.fullmatch(text) and (text, code) in current:
            readings[text].append((code, max(weight, 1)))
    chat, result = {}, {}
    for text, codes in readings.items():
        used = usage.of(text)
        if used < 3e-8:
            continue
        whole = sum(weight for _, weight in codes)
        for code, weight in codes:
            n = used * total * weight / whole
            chat[text, code] = n
            if VULGAR.search(text) or weight >= NOT_A_COUNT:
                continue
            now, goal, known = current[text, code], 0, is_word(text)
            fragment = FRAGMENT.search(text) and len(set(text)) > 1 or OWN_RULE.search(text) or code.endswith(" yo")
            if len(text) == 2 and used >= (MIN_WORD if known else MIN_NEW) and not fragment:
                alone = known and text[-1] != "的" or usage.alone(text) >= MESSAGE * used
                if alone and SHARE * n > max(1.5 * now, 100):
                    goal = int(SHARE * n)
            blended = SCALE * weight ** 0.7 * n ** 0.3
            if known and weight >= FORMAL_BASE and used >= MIN_FORMAL and blended > GAP * now:
                goal = max(goal, int(BLEND * blended))
            if goal:
                result[text, code] = goal
    for key, used in dict(added).items():
        chat[key] = used * total
        result[key] = min(int(SHARE * chat[key]), SPOKEN_TOP)

    def groups(key):
        text, code = key
        yield len(text), "".join(KEYS.get(c, "") for c in code)
        if len(text) > 2:
            yield len(text), "initials", " ".join(KEYS14.get(syllable[0], "") for syllable in code.split())

    # Most used first, so that a rival's own new weight is settled before it limits others. Only words now ahead limit:
    # one that is behind already (a fragment nobody raises) stays behind.
    ahead = collections.defaultdict(list)
    for key in sorted(chat, key=lambda k: (-chat[k], k)):
        now = weight = current.get(key, 0)
        if key in result:
            limits = [new - 1 for group in groups(key) for old, new, text in ahead[group] if old > now and text != key[0]]
            weight = min([result[key]] + limits)
            # Too small a raise is none, and must not limit others as if it had been made.
            if weight > max(1.3 * now, 50):
                result[key] = weight
            else:
                del result[key]
                weight = now
        for group in groups(key):
            ahead[group].append((now, weight, key[0]))
    return result


SAYINGS = """年了 nian le|生快 sheng kuai|年的 nian de|好赞 hao zan|换吗 huan ma|赞我 zan wo|晚好 wan hao
为毛 wei mao|破音 po yin|孩纸 hai zhi|已赞 yi zan|啊呸 a pei|啊哦 a o|哦豁 o huo|秒赞 miao zan|岁的 sui de
天呢 tian ne|好牛 hao niu|哦吼 o hou|分的 fen de|债见 zhai jian|哦对 o dui|号去 hao qu|哇偶 wa ou|我快 wo kuai|年啊 nian a|哟呵 yo he
哟喂 yo wei|互赞 hu zan|欧耶 ou ye|真滴 zhen di|丑拒 chou ju|必过 bi guo|求图 qiu tu|你帅 ni shuai
我丢 wo diu|求送 qiu song|诶我 ei wo|我帅 wo shuai|噗嗤 pu chi|借楼 jie lou|你瘦 ni shou|别介 bie jie
一哈 yi ha|必火 bi huo|求回 qiu hui|更了 geng le|人了 ren le|哦天 o tian|混球 hun qiu|么事 me shi|寸的 cun de|米有 mi you|赞你 zan ni
忧桑 you sang|开森 kai sen|你丑 ni chou|度的 du de|哇啊 wa a|你出 ni chu|考的 kao de|好暖 hao nuan"""


def sayings(texts, usage):
    """Rule 5: SAYINGS was chosen from the two-character whole messages the word model gives P >= 4e-6 (say_list.py)."""
    rows = (row.split(" ", 1) for line in SAYINGS.split("\n") for row in line.split("|"))
    return {(text, code): usage.of(text) for text, code in rows if text not in texts}


def clearer(original, current, usage, is_word, books, is_name):
    """Rule 4: {(text, code): weight}. current: the built weights with the first three rules' raises."""
    total, whole, same_keys = sum(original.values()), collections.Counter(), collections.defaultdict(list)
    for (text, code), weight in original.items():
        if len(text) == 2 and (text, code) in current:
            whole[text] += max(weight, 1)
    chat = {}
    for text, code in current:
        if len(text) == 2 and HAN.fullmatch(text):
            share = max(original.get((text, code), 0), 1) / whole[text] if whole[text] else 1
            chat[text, code] = usage.of(text) * total * share
            for keys in (KEYS, KEYS14):
                same_keys[group(keys, code)].append((text, code))
    new = dict(current)
    for key in sorted(chat, key=lambda k: (-chat[k], k)):  # most said first: a rival's own raise is settled before
        text, code = key
        if chat[key] < MIN_CHAT * total or key not in original or VULGAR.search(text) or NOT_FIRST.search(text) \
                or original[key] >= NOT_A_COUNT or FRAGMENT.search(text) and len(set(text)) > 1 or OWN_RULE.search(text) \
                or code.endswith(" yo") or is_name(text) or not is_word(text) and usage.alone(text) < MESSAGE * usage.of(text):
            continue
        now, goal = current[key], int(LEVEL * max(original[key], 1) ** (1 - CHAT) * chat[key] ** CHAT)
        rivals = {rival for keys in (KEYS, KEYS14) for rival in same_keys[group(keys, code)] if rival[0] != text}
        for rival in rivals:
            far = SPOKEN_ANYWAY if books(rival[0]) + 5 > WRITTEN * (books(text) + 5) else CLEARLY
            if new[rival] >= now and chat[key] < far * chat[rival]:
                goal = min(goal, int(BEHIND * new[rival]))
            elif new[rival] < now and chat[key] < chat[rival]:  # 主唱, said more than the heavier 主场: do not pull further away
                goal = min(goal, int(new[rival] / (BEHIND * 1.3)))
        if goal > max(1.3 * now, 50) and any(now <= new[rival] < goal for rival in rivals):
            new[key] = goal
    return {key: weight for key, weight in new.items() if weight != current[key]}


def group(keys, code):
    return "".join(keys.get(c, "") for c in code)


def main():
    model, archive, built, output = map(Path, sys.argv[1:5])
    with zipfile.ZipFile(archive) as z:
        name = next(n for n in z.namelist() if n.endswith("cn_dicts/base.dict.yaml"))
        original = {(t, c): w for t, c, w in rows(io.TextIOWrapper(z.open(name), "utf-8"))}
    with open(built / "cn_dicts/base.dict.yaml", encoding="utf-8") as f:
        current = {(t, c): w for t, c, w in rows(f)}
    characters, texts = {}, {text for text, _ in current}
    for name in ("8105", "ext", "tencent"):
        with open(built / f"cn_dicts/{name}.dict.yaml", encoding="utf-8") as f:
            if name == "8105":
                for text, code, weight in sorted(rows(f), key=lambda row: row[2]):
                    characters[text] = code
            else:
                texts |= {line.split("\t")[0] for line in f}
    with open(built / "cyime_terms.dict.yaml", encoding="utf-8") as f:
        texts |= {line.split("\t")[0] for line in f}
    jieba.posseg.initialize()
    usage = Usage(model)
    added = spoken(characters, texts, usage, lambda c: jieba.posseg.dt.word_tag_tab.get(c, "-"))
    added.update(sayings(texts, usage))
    result = floors(original, current, usage, lambda text: jieba.dt.FREQ.get(text, 0) > 0, added)
    tags = jieba.posseg.dt.word_tag_tab
    first = {key: max(weight, result.get(key, 0)) for key, weight in current.items()}
    swaps = clearer(original, first, usage, lambda text: jieba.dt.FREQ.get(text, 0) > 0, lambda text: jieba.dt.FREQ.get(text) or 0,
                    lambda text: tags.get(text, "").startswith(("nr", "nz")))
    result.update(swaps)
    with open(output, "w", encoding="utf-8", newline="\n") as f:
        f.write(HEADER)
        for (text, code), weight in sorted(result.items(), key=lambda item: (-item[1], item[0])):
            f.write(f"{text}\t{code}\t{weight}\n")
    print(len(result), "of them new", sum(key in result for key in added), "rule 4", len(swaps), "->", output)


if __name__ == "__main__":
    main()
