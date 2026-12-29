"""表情搜索的中文词：app/src/main/assets/emoji/emoji_words_zh.tsv。

    uv run python tools/emoji/build_emoji_words.py

雾凇的表情表（rime_ice/opencc/emoji.txt）只给部分表情配了词：🌚 只有「新月」「朔月」，搜「月亮」「黑脸」找不到；
139 个表情（不分性别的人物、家庭、© ® ™ 等）一个词都没有（12-01）。这里用 Unicode CLDR 的中文表情注释
（每个表情的名字和关键词，含肤色、组合表情）补全，再加几条大家常叫的说法（COLLOQUIAL）。
只给表情面板的搜索用，不进候选里的表情（打字时出表情还是雾凇的表）。

数据：unicode-org/cldr release-49，common/annotations/zh.xml、common/annotationsDerived/zh.xml（Unicode License v3）。
每行「词<TAB>词 表情 表情…」，和雾凇表同一格式（EmojiSearchIndex.build 读）。
"""
import collections
import pathlib
import re
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]
OUT = ROOT / "app/src/main/assets/emoji/emoji_words_zh.tsv"
EMOJI_TEST = ROOT / "tools/emoji/emoji-test-18.0.txt"
RELEASE = "release-49"
SOURCE = f"https://raw.githubusercontent.com/unicode-org/cldr/{RELEASE}/common/"
# 新表情（17.0 起）带 draft="contributed"，也要收。
ANNOTATION = re.compile(r'<annotation cp="([^"]+)"( type="tts")?(?: draft="[^"]*")?>([^<]*)</annotation>')
# 常用叫法（CLDR 没有的），和候选里的表情共用一份：app/data/emoji_colloquial_zh.tsv（「词<TAB>表情」）。
COLLOQUIAL_FILE = ROOT / "app/data/emoji_colloquial_zh.tsv"


def colloquial() -> list:
    return [tuple(line.split("\t")) for line in COLLOQUIAL_FILE.read_text(encoding="utf-8").splitlines()
            if line and not line.startswith("#")]


def fetch(path: str) -> str:
    with urllib.request.urlopen(SOURCE + path, timeout=60) as response:
        return response.read().decode("utf-8")


def unescape(text: str) -> str:
    return text.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", '"').replace("&apos;", "'")


def plain(text: str) -> str:
    return text.replace("\uFE0F", "").replace("\uFE0E", "")


def main() -> None:
    # 只收 Unicode 表情（CLDR 注释里还有 { } ← 这类符号，面板没有，不要）。
    emoji_set = {
        plain("".join(chr(int(cp, 16)) for cp in line.split("\t")[0].split()))
        for line in EMOJI_TEST.read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#")
    }
    words = collections.OrderedDict()  # word → emoji in first-seen order

    def add(word: str, emoji: str) -> None:
        # 词里的空格去掉（「OK 手势」→「OK手势」）：每行第二列按空格切，第一段是词本身。
        word = word.strip().replace(" ", "")
        if not word or "\t" in word:
            return
        words.setdefault(word, [])
        if emoji not in words[word]:
            words[word].append(emoji)

    for path in ("annotations/zh.xml", "annotationsDerived/zh.xml"):
        for emoji, tts, text in ANNOTATION.findall(fetch(path)):
            emoji = unescape(emoji)
            # 带肤色的不收：面板里是黄色原表情，长按才选肤色，搜索只出面板里的表情。
            if any(0x1F3FB <= ord(c) <= 0x1F3FF for c in emoji) or plain(emoji) not in emoji_set:
                continue
            for word in unescape(text).split("|"):
                add(word, emoji)
    for word, emoji in colloquial():
        add(word, emoji)
    rows = [f"{word}\t{word} {' '.join(emoji)}" for word, emoji in words.items()]
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(rows) + "\n", encoding="utf-8")
    print(f"{OUT.relative_to(ROOT)}: {len(rows)} 词")


if __name__ == "__main__":
    main()
