"""Build the OpenCC tables that ship in assets/rime_chinese/opencc.

librime compiles OpenCC but its data (configs and .ocd2 tables) was never bundled,
so the 简/繁 switch converted nothing. This copies the needed upstream configs,
the matching .ocd2 tables built from the same OpenCC submodule, and adds
CyimeTWPhrases: Taiwan's everyday forms where s2tw picks another one
(臺灣 -> 台灣, 計劃 -> 計畫, 瞭解 -> 了解).

The Taiwan forms come from McBopomofo's phrase counts (Source/Data/phrase.occ,
commit 18e2060dd5d0b511753ad79a8fe0d112e944f1af). A word W replaces the s2tw
form X of its simplified text only when W is at least three times as common as X
in those counts, so a form Taiwan also uses is never rewritten.

Usage (Linux):
  cmake -S app/src/main/jni/librime/deps/opencc -B /tmp/occ -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DBUILD_DOCUMENTATION=OFF -DENABLE_GTEST=OFF -DBUILD_PYTHON=OFF
  ninja -C /tmp/occ Dictionaries
  python3 tools/opencc/build_cyime_opencc.py --build /tmp/occ --occ phrase.occ
"""
from __future__ import annotations

import argparse
import itertools
import json
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "app/src/main/jni/librime/deps/opencc/data/config"
OUT = ROOT / "app/src/main/assets/rime_chinese/opencc"
PHRASES = Path(__file__).resolve().parent / "cyime_tw_phrases.txt"
CONFIGS = ("s2t.json", "s2tw.json", "s2hk.json")
TOP = 60000
# Single characters Taiwan writes differently from s2tw everywhere, counted in phrase.occ
# (臺 0 vs 台 53731; 汙 255 vs 污 1621).
CHARACTERS = {"臺": "台", "汙": "污"}
# Counted from news text, these pairs are both in everyday Taiwan use, or the simplified
# text means two different words (自制 self-control / 自製 self-made, 海里 nautical mile /
# 海裡 in the sea); OpenCC's own choice stays.
KEEP = {"吃茶", "名錶", "碼錶", "水錶", "吸菸者", "紙菸", "禁菸", "鼻菸", "鼻菸壺", "菸斗", "菸灰", "菸頭",
        "自制", "海里", "格里", "里加", "市裡", "相沖", "幹了", "整出", "几几", "鬱郁"}


def convert(build: Path, config: str, lines: list[str]) -> list[str]:
    tool = build / "src/tools/opencc"
    with tempfile.TemporaryDirectory() as work:
        work = Path(work)
        shutil.copy(SOURCE / config, work / config)
        for table in (build / "data").glob("*.ocd2"):
            shutil.copy(table, work / table.name)
        (work / "in.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
        subprocess.run([tool, "-c", work / config, "-i", work / "in.txt", "-o", work / "out.txt"], check=True)
        result = (work / "out.txt").read_text(encoding="utf-8").split("\n")[:len(lines)]
    if len(result) != len(lines):
        raise ValueError("OpenCC changed the line count")
    return result


def taiwan_phrases(build: Path, occ_path: Path) -> dict[str, str]:
    occ = {}
    for line in occ_path.read_text(encoding="utf-8").splitlines():
        parts = line.split()
        if len(parts) == 2 and parts[1].isdigit():
            occ[parts[0]] = int(parts[1])
    words = [w for w, c in sorted(occ.items(), key=lambda item: -item[1])[:TOP] if len(w) >= 2 and c > 0]
    simplified = convert(build, "t2s.json", words)
    back = convert(build, "s2tw.json", simplified)
    chosen: dict[str, tuple[int, str]] = {}
    for word, form in zip(words, back):
        if form == word or form in KEEP or occ.get(form, 0) * 3 > occ[word]:
            continue
        if "".join(CHARACTERS.get(c, c) for c in form) == word:
            continue  # the character table already covers it
        if form not in chosen or chosen[form][0] < occ[word]:
            chosen[form] = (occ[word], word)
    table = dict(CHARACTERS)
    table.update({form: word for form, (_, word) in chosen.items()})
    return table


SURNAMES = "CyimeSurnames.txt"
USER_KEEP = "CyimeUserKeep.txt"
MIXED_FORMS = "CyimeMixedForms.txt"


def first_values(path: Path) -> dict[str, str]:
    pairs = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith("#"):
            key, values = line.split("\t")
            pairs[key] = values.split()[0]
    return pairs


def mixed_forms() -> dict[str, str]:
    """Preserve a phrase's contextual spelling if some of its other letters were already converted."""
    dictionaries = SOURCE.parent / "dictionary"
    characters = first_values(dictionaries / "STCharacters.txt")
    phrases = first_values(dictionaries / "STPhrases.txt")
    surnames = first_values(OUT / SURNAMES)
    known = {**phrases, **surnames}
    # The label uses this spelling on its own Simplified and Traditional pages:
    # https://www.jvrmusic.com/about?lang=zh_TW
    added = {"杰威尔": "杰威爾"}
    candidates: dict[str, set[str]] = {}
    for source, target in (known | added).items():
        if len(source) != len(target) or source == target:
            continue
        if not any(a == b and characters.get(a, a) != a for a, b in zip(source, target)):
            continue
        # Only alternate the positions already decided by this dictionary entry.
        # The ambiguous character itself stays exactly as supplied.
        for letters in itertools.product(*(tuple(dict.fromkeys((a, b))) for a, b in zip(source, target))):
            variant = "".join(letters)
            if variant not in known:
                candidates.setdefault(variant, set()).add(target)
    return {key: next(iter(values)) for key, values in sorted(candidates.items()) if len(values) == 1}


def mixed_forms_text() -> str:
    return "".join(f"{k}\t{v}\n" for k, v in mixed_forms().items())


TW_FORMS = "CyimeTWForms.txt"
TW_REV = "CyimeTWRev.txt"
TW_ONLY = "CyimeTWOnly.txt"
# Characters only Taiwan writes, which no simplified character of the dictionary turns into: without a line here they cannot
# be typed at all with 繁体输出 on (#1287, 妳). The first form is what a sentence gets, the others follow it in the candidates.
# (叡 is left out: names of the dictionary have it, 林柏叡.) Every other character of cyime_tw.dict.yaml that has another way to be written there and is not in a table of OpenCC's.
CHARACTER_FORMS = {"你": "你 妳", "炮": "炮 砲", "侄": "姪 侄", "寸": "寸 吋", "尺": "尺 呎", "眯": "瞇 眯", "捶": "捶 搥", "丘": "丘 坵"}
WORD_FORMS = {"你们": "你們 妳們"}
# 砲 where a gun is meant (鞭炮, 炮製 keep theirs); 姪 for a brother's children.
WORD_FORMS |= {word: word.translate(str.maketrans("炮弹开轰击侄儿", "砲彈開轟擊姪兒")) for word in (
    "大炮", "炮弹", "炮火", "炮兵", "火炮", "开炮", "炮台", "高射炮", "迫击炮", "炮击", "炮轰", "嘴炮", "炮口",
    "侄子", "侄女", "侄儿", "侄孙")}
WORD_FORMS["侄孙"] = "姪孫"
# 讚 for a like on a page and for praise in chat; 贊 stays in 贊成, 贊同, 贊助, also after the same words.
_LIKES = {"按": "按", "点": "點", "好": "好", "超": "超", "很": "很", "太": "太", "真": "真", "给": "給", "求": "求", "个": "個"}
WORD_FORMS |= {a + "赞": b + "讚" for a, b in _LIKES.items()}
WORD_FORMS |= {a + "赞" + c: b + "贊" + d for a, b in _LIKES.items() for c, d in {"同": "同", "成": "成", "助": "助", "许": "許", "比亚": "比亞"}.items()}
WORD_FORMS |= {a + "赞" + c: b + "讚" + d for a, b in _LIKES.items() for c, d in {"美": "美", "扬": "揚", "叹": "歎", "赏": "賞"}.items()}
WORD_FORMS |= {"赞" + c: "讚" + d for c, d in {"喔": "喔", "哦": "哦", "啦": "啦", "耶": "耶", "赞": "讚", "数": "數", "爆": "爆"}.items()}
# 乾 for hair, clothes, a floor; 喂 as a greeting.
WORD_FORMS |= {"头发干了": "頭髮乾了", "头发还没干": "頭髮還沒乾", "衣服干了": "衣服乾了", "衣服还没干": "衣服還沒乾", "地板干了": "地板乾了",
               "干透": "乾透", "喂你好": "喂你好"}
WORD_FORMS |= {a + "干了什么": b + "幹了什麼" for a, b in {"头发": "頭髮", "衣服": "衣服", "地板": "地板"}.items()}
WORD_FORMS |= {"点" + c + "赞": "點" + d + "讚" for c, d in {"个": "個", "了": "了", "过": "過", "了个": "了個", "一个": "一個"}.items()}
# Only for text read back (learning, the text before the cursor), not for what 仓颉 and 注音 show: there 妳 is what was typed.
ONLY_TAIWAN = {"妳": "你", "砲": "炮", "姪": "侄", "吋": "寸", "呎": "尺", "瞇": "眯", "搥": "捶", "坵": "丘"}


def table_text(table: dict[str, str]) -> str:
    return "".join(f"{key}\t{value}\n" for key, value in sorted(table.items(), key=lambda item: item[0].encode()))


def write_simplified_configs() -> None:
    """cyime_t2s.json: OpenCC's t2s (without TSCharactersExt) and the Taiwan forms of CyimeTWRev.txt (build_cyime_tw2s.py), for
    仓颉 and 注音 showing simplified text. cyime_tw2s.json: the same and CyimeTWOnly.txt, to read traditional text back."""
    for name, tables in (("cyime_t2s.json", (TW_REV,)), ("cyime_tw2s.json", (TW_REV, TW_ONLY))):
        phrases = {"type": "group", "match_policy": "union",
                   "dicts": [{"type": "text", "file": table} for table in tables] + [{"type": "ocd2", "file": "TSPhrases.ocd2"}]}
        config = {
            "name": "Traditional Chinese to Simplified Chinese (OpenCC t2s, CyIME: no TSCharactersExt, Taiwan forms)",
            "normalization": [{"dict": {"type": "ocd2", "file": "CJK_Compatibility_Ideographs.ocd2"}}],
            "segmentation": {"type": "mmseg", "dict": phrases},
            "conversion_chain": [{"dict": {"type": "group", "match_policy": "short_circuit",
                                           "dicts": [phrases, {"type": "ocd2", "file": "TSCharacters.ocd2"}]}}],
        }
        (OUT / name).write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def write_cyime_configs(config: dict) -> None:
    """cyime_s2tw.json plus the surname table (余先生, 姓范, 余秋雨: tools/opencc/build_cyime_surnames.py), and
    cyime_s2tw_user.json for the user's own phrases: same, but 余 with no phrase around it stays as written."""
    for group in (config["segmentation"]["dict"]["dicts"], config["conversion_chain"][0]["dict"]["dicts"][0]["dicts"]):
        group.append({"type": "text", "file": SURNAMES})
        group.append({"type": "text", "file": MIXED_FORMS})
        group.append({"type": "text", "file": TW_FORMS})
    (OUT / "cyime_s2tw.json").write_text(json.dumps(config, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    user = json.loads(json.dumps(config))
    user["name"] = "Simplified Chinese to Traditional Chinese (Taiwan everyday forms, CyIME, user phrases)"
    user["conversion_chain"][0]["dict"]["dicts"].insert(1, {"type": "text", "file": USER_KEEP})
    (OUT / "cyime_s2tw_user.json").write_text(json.dumps(user, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def write_ours() -> None:
    config = json.loads((SOURCE / "s2tw.json").read_text(encoding="utf-8"))
    config["name"] = "Simplified Chinese to Traditional Chinese (Taiwan everyday forms, CyIME)"
    config["conversion_chain"].append({"dict": {"type": "ocd2", "file": "CyimeTWPhrases.ocd2"}})
    (OUT / MIXED_FORMS).write_text(mixed_forms_text(), encoding="utf-8")
    (OUT / TW_FORMS).write_text(table_text(CHARACTER_FORMS | WORD_FORMS), encoding="utf-8")
    (OUT / TW_ONLY).write_text(table_text(ONLY_TAIWAN), encoding="utf-8")
    write_cyime_configs(config)
    write_simplified_configs()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--build", type=Path, help="OpenCC CMake build dir with Dictionaries built")
    parser.add_argument("--occ", type=Path, help="McBopomofo Source/Data/phrase.occ")
    parser.add_argument("--forms", action="store_true", help="only rewrite the text tables and configs of ours (no OpenCC build needed)")
    parser.add_argument("--check-mixed-forms", action="store_true", help="verify mixed-form coverage against the bundled sources")
    args = parser.parse_args()
    if args.check_mixed_forms:
        if (OUT / MIXED_FORMS).read_text(encoding="utf-8") != mixed_forms_text():
            raise SystemExit(f"{MIXED_FORMS} is out of date")
        return
    if args.forms:
        write_ours()
        return
    if not args.build or not args.occ:
        parser.error("--build and --occ are required to rebuild all tables")
    table = taiwan_phrases(args.build, args.occ)
    PHRASES.write_text("".join(f"{k}\t{v}\n" for k, v in sorted(table.items())), encoding="utf-8")
    OUT.mkdir(parents=True, exist_ok=True)
    needed = set()
    for config in CONFIGS:
        shutil.copy(SOURCE / config, OUT / config)
        needed |= {m for m in (SOURCE / config).read_text(encoding="utf-8").split('"') if m.endswith(".ocd2")}
    for name in sorted(needed):
        shutil.copy(args.build / "data" / name, OUT / name)
    subprocess.run([args.build / "src/tools/opencc_dict", "-i", PHRASES, "-o", OUT / "CyimeTWPhrases.ocd2",
                    "-f", "text", "-t", "ocd2"], check=True)
    write_ours()
    print(f"{len(table)} Taiwan forms, {len(needed) + 1} tables in {OUT}")


if __name__ == "__main__":
    main()
