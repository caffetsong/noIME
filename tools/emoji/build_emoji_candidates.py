"""直接上屏的语言打完一个词时候选里给的表情：app/src/main/assets/emoji/emoji_candidates_<语言>.tsv。

    uv run python tools/emoji/build_emoji_candidates.py [--cldr <放 annotations-<语言>.xml 的目录>]

12-14：中文候选里有表情（雾凇表，最多一个、最早第三），英文、西德法意俄越马来韩没有，「中文有的英文没有」。
数据和表情面板搜索同一份：Unicode CLDR release-49 common/annotations/<语言>.xml（Unicode License v3）。
每个词最多给一个表情（同中文候选的规矩）：
- 有表情的读名（type="tts"）正好是这个词：取它（dog → 🐕）；几个都是时取 emoji-test 顺序里最前的。
- 只认读名，不认关键词：关键词表里 that、at、do、work 都挂着表情（🫹 🫵 📋 💦），打这些常用词出表情只会乱，
  宁可少出也不乱出（12-14 看过英文常用前 3000 词的结果后定）。
- 只给常用表情（12-16 Cyletix：中文打 xuanfu 出 🕴，「不常用的全滚蛋」）：和中文候选同一条门槛、同一份数据，
  Unicode 表情使用频率排名（app/data/emoji_frequency_unicode.tsv）第 0–10 档（中位数以上）；排名里没有的（最冷门的、
  2017 年后的新表情）没有常用的证据，也不给。肤色、性别、男女职业算同一个表情。几个都常用时取更常用的。
每行「词<TAB>表情」，词是小写。
"""
import argparse
import pathlib
import re
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
OUT_DIR = ROOT / "app/src/main/assets/emoji"
EMOJI_TEST = ROOT / "tools/emoji/emoji-test-18.0.txt"
RELEASE = "release-49"
SOURCE = f"https://raw.githubusercontent.com/unicode-org/cldr/{RELEASE}/common/annotations/"
RIME_OPENCC = ROOT / "app/src/main/assets/rime_chinese/opencc"
RIME_OPENCC_JA = RIME_OPENCC  # 和中文、英文单词方案的 opencc 表放一起，同一条路装进 Rime 用户目录
RIME_JSON = """{
  "name": "English words to emoji (CyIME, Unicode CLDR names)",
  "segmentation": { "type": "mmseg", "dict": { "type": "text", "file": "cyime_emoji_en.txt" } },
  "conversion_chain": [ { "dict": { "type": "text", "file": "cyime_emoji_en.txt" } } ]
}
"""
LANGUAGES = ["en", "es", "de", "fr", "it", "pt", "ru", "vi", "ms", "ko"]
FREQUENCY = ROOT / "app/data/emoji_frequency_unicode.tsv"
COMMON_GROUP = 10
ANNOTATION = re.compile(r'<annotation cp="([^"]+)"( type="tts")?(?: draft="[^"]*")?>([^<]*)</annotation>')


def unescape(text: str) -> str:
    return text.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", '"').replace("&apos;", "'")


def normalize(emoji: str) -> str:
    return emoji.replace("️", "").replace("︎", "")


def order() -> dict:
    rank = {}
    for line in EMOJI_TEST.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        codes = line.split("\t")[0].split()
        emoji = normalize("".join(chr(int(c, 16)) for c in codes))
        rank.setdefault(emoji, len(rank))
    return rank


def usage_groups() -> dict:
    usage = {}
    for line in FREQUENCY.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#"):
            group, emoji = line.split("\t")
            usage.setdefault(normalize(emoji), int(group))
    assert len(usage) == 1467 and usage["\U0001F602"] == 0, "emoji frequency table changed"
    return usage


USAGE = usage_groups()


def usage_group(emoji: str):
    """频率排名里的档；肤色、性别、男/女/人的同一职业按排名里合并后的那个表情算。没有就是 None。"""
    plain = normalize(emoji)
    untoned = "".join(c for c in plain if not 0x1F3FB <= ord(c) <= 0x1F3FF)
    neutral = re.sub("\u200d[\u2640\u2642]", "", untoned)
    for form in (plain, untoned, neutral, neutral.replace("\U0001F468", "\U0001F469"), neutral.replace("\U0001F9D1", "\U0001F469")):
        if form in USAGE:
            return USAGE[form]
    return None


def common_first(emojis: list, rank: dict):
    """常用的里最常用的一个（同档取 emoji-test 顺序最前的）；一个常用的都没有就是 None。"""
    common = [e for e in emojis if (g := usage_group(e)) is not None and g <= COMMON_GROUP]
    return min(common, key=lambda e: (usage_group(e), rank[e])) if common else None


def build(xml: str, rank: dict) -> dict:
    tts, keywords = {}, {}
    ok = lambda w: w and " " not in w and all(ch.isalpha() or ch in "'’-" for ch in w)
    for cp, is_tts, text in ANNOTATION.findall(xml):
        emoji = normalize(unescape(cp))
        if emoji not in rank:
            continue
        if is_tts:
            name = unescape(text).strip().lower()
            if ok(name):
                tts.setdefault(name, []).append(emoji)
        else:
            for word in (w.strip().lower() for w in unescape(text).split("|")):
                if ok(word):
                    keywords.setdefault(word, set()).add(emoji)
    out = {}
    for word in sorted(set(tts) | set(keywords)):
        if len(word) < 2:
            continue
        if word in tts and (emoji := common_first(tts[word], rank)):
            out[word] = emoji
    return out


def write_rime_japanese(xml: str, rank: dict) -> None:
    """日语（azooKey 候选，Rime simplifier@cyime_emoji_ja）：候选正好是表情的日语读名（ラーメン 🍜、すし 🍣、イヌ 🐕），
    或读名是「词の顔」（お金の顔 🤑、牛の顔 🐮）才给。日语读名多是描述（盲導犬、救急車），只认关键词会乱出，同英文只认读名。
    一个字的词也算（火 🔥、目 👀）。"""
    names = {}
    for cp, is_tts, text in ANNOTATION.findall(xml):
        emoji = normalize(unescape(cp))
        if is_tts and emoji in rank:
            names.setdefault(unescape(text).strip(), []).append(emoji)
    table = {}
    for name, emojis in names.items():
        word = name[:-2] if name.endswith("の顔") else name
        if not word or " " in word or not all(ch.isalpha() or ch == "ー" for ch in word):
            continue
        emoji = common_first(emojis, rank)
        if not emoji:
            continue
        # 读名正好是这个词的优先于「词の顔」。
        if word not in table or name == word:
            table[word] = emoji
    lines = "".join(f"{w}\t{w} {e}\n" for w, e in sorted(table.items()))
    (RIME_OPENCC_JA / "cyime_emoji_ja.txt").write_text(lines, encoding="utf-8")
    (RIME_OPENCC_JA / "cyime_emoji_ja.json").write_text(RIME_JSON.replace("English words", "Japanese words")
                                                       .replace("cyime_emoji_en.txt", "cyime_emoji_ja.txt"), encoding="utf-8")
    print("ja (rime)", len(table))


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--cldr", type=pathlib.Path)
    args = parser.parse_args()
    rank = order()
    for language in LANGUAGES:
        if args.cldr:
            xml = (args.cldr / f"annotations-{language}.xml").read_text(encoding="utf-8")
        else:
            with urllib.request.urlopen(SOURCE + f"{language}.xml", timeout=60) as response:
                xml = response.read().decode("utf-8")
        table = build(xml, rank)
        path = OUT_DIR / f"emoji_candidates_{language}.tsv"
        path.write_text("".join(f"{w}\t{e}\n" for w, e in table.items()), encoding="utf-8")
        print(language, len(table), path.stat().st_size)
        if language == "en":
            write_rime_english(table)
    if args.cldr:
        ja = (args.cldr / "annotations-ja.xml").read_text(encoding="utf-8")
    else:
        with urllib.request.urlopen(SOURCE + "ja.xml", timeout=60) as response:
            ja = response.read().decode("utf-8")
    write_rime_japanese(ja, rank)


def write_rime_english(table: dict) -> None:
    """英文单词方案（Rime cyime_english）用同一份表：simplifier@emoji 的 opencc 表，「词<TAB>词 表情」。
    方案的 lua 先按打的大小写改候选（Dog、DOG），所以三种写法都列上。位置和个数由引擎 emoji_limit 统一管（最多一个、最早第三）。"""
    lines = []
    for word, emoji in table.items():
        for form in dict.fromkeys([word, word[:1].upper() + word[1:], word.upper()]):
            lines.append(f"{form}\t{form} {emoji}\n")
    (RIME_OPENCC / "cyime_emoji_en.txt").write_text("".join(lines), encoding="utf-8")
    (RIME_OPENCC / "cyime_emoji_en.json").write_text(RIME_JSON, encoding="utf-8")


if __name__ == "__main__":
    main()
