"""从 jaroomaji.jmdict.dict.yaml (JMdict, CC BY-SA 4.0) 提取离线精简日语词典（词条 -> 平假名读音）。

用法：
    uv run --no-project python tools/dictionaries/japanese/build_japanese_core_dict.py

输出：
    app/src/main/assets/gloss/japanese_core_dict.tsv.gz
    格式：每行 `词条\t平假名读音`（按常用词权重筛选、去重并按 UTF-8 顺序排序，约 300 KB）。
"""
from __future__ import annotations

import argparse
import gzip
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[3]
DEFAULT_SRC = pathlib.Path("D:/CyIME-Data/jaroomaji-20261214/jaroomaji.jmdict.dict.yaml")
DEFAULT_OUT = ROOT / "app/src/main/assets/gloss/japanese_core_dict.tsv.gz"

ROMAJI_SYLLABLE_TO_HIRA = {
    "a": "あ", "i": "い", "u": "う", "e": "え", "o": "お",
    "ka": "か", "ki": "き", "ku": "く", "ke": "け", "ko": "こ",
    "sa": "さ", "si": "し", "shi": "し", "su": "す", "se": "せ", "so": "そ",
    "ta": "た", "ti": "ち", "chi": "ち", "tu": "つ", "tsu": "つ", "te": "て", "to": "と",
    "na": "な", "ni": "に", "nu": "ぬ", "ne": "ね", "no": "の",
    "ha": "は", "hi": "ひ", "hu": "ふ", "fu": "ふ", "he": "へ", "ho": "ほ",
    "ma": "ま", "mi": "み", "mu": "む", "me": "め", "mo": "も",
    "ya": "や", "yu": "ゆ", "yo": "よ",
    "ra": "ら", "ri": "り", "ru": "る", "re": "れ", "ro": "ろ",
    "wa": "わ", "wi": "ゐ", "we": "ゑ", "wo": "を", "nn": "ん", "n": "ん",
    "ga": "が", "gi": "ぎ", "gu": "ぐ", "ge": "げ", "go": "ご",
    "za": "ざ", "zi": "じ", "ji": "じ", "zu": "ず", "ze": "ぜ", "zo": "ぞ",
    "da": "だ", "di": "ぢ", "du": "づ", "de": "で", "do": "ど",
    "ba": "ば", "bi": "び", "bu": "ぶ", "be": "べ", "bo": "ぼ",
    "pa": "ぱ", "pi": "ぴ", "pu": "ぷ", "pe": "ぺ", "po": "ぽ",
    "vu": "ゔ", "va": "ゔぁ", "vi": "ゔぃ", "ve": "ゔぇ", "vo": "ゔぉ",
    "xa": "ぁ", "xi": "ぃ", "xu": "ぅ", "xe": "ぇ", "xo": "ぉ",
    "la": "ぁ", "li": "ぃ", "lu": "ぅ", "le": "ぇ", "lo": "ぉ",
    "xya": "ゃ", "xyu": "ゅ", "xyo": "ょ", "xtu": "っ", "xtsu": "っ", "xwa": "ゎ",
    "xka": "ヵ", "xke": "ヶ",
    "kya": "きゃ", "kyu": "きゅ", "kyo": "きょ", "kye": "きぇ", "kyi": "きぃ",
    "sya": "しゃ", "syu": "しゅ", "syo": "しょ", "sye": "しぇ", "sha": "しゃ", "shu": "しゅ", "sho": "しょ", "she": "しぇ",
    "tya": "ちゃ", "tyu": "ちゅ", "tyo": "ちょ", "tye": "ちぇ", "cha": "ちゃ", "chu": "ちゅ", "cho": "ちょ", "che": "ちぇ",
    "nya": "にゃ", "nyu": "にゅ", "nyo": "にょ", "nye": "にぇ",
    "hya": "ひゃ", "hyu": "ひゅ", "hyo": "ひょ", "hye": "ひぇ",
    "mya": "みゃ", "myu": "みゅ", "myo": "みょ", "mye": "みぇ",
    "rya": "りゃ", "ryu": "りゅ", "ryo": "りょ", "rye": "りぇ",
    "gya": "ぎゃ", "gyu": "ぎゅ", "gyo": "ぎょ", "gye": "ぎぇ",
    "zya": "じゃ", "zyu": "じゅ", "zyo": "じょ", "zye": "じぇ", "ja": "じゃ", "ju": "じゅ", "jo": "じょ", "je": "じぇ",
    "dya": "ぢゃ", "dyu": "ぢゅ", "dyo": "ぢょ",
    "bya": "びゃ", "byu": "びゅ", "byo": "びょ", "bye": "びぇ",
    "pya": "ぴゃ", "pyu": "ぴゅ", "pyo": "ぴょ", "pye": "ぴぇ",
    "fa": "ふぁ", "fi": "ふぃ", "fe": "ふぇ", "fo": "ふぉ", "fyu": "ふゅ",
    "thi": "てぃ", "dhi": "でぃ", "thu": "てゅ", "dhu": "でゅ", "twu": "とぅ", "dwu": "どぅ",
    "tsa": "つぁ", "tsi": "つぃ", "tse": "つぇ", "tso": "つぉ",
    "wha": "うぁ", "whi": "うぃ", "whe": "うぇ", "who": "うぉ",
    "kwa": "くぁ", "gwa": "ぐぁ",
    "-": "ー",
}


def romaji_tokens_to_hira(code: str) -> str | None:
    out = []
    for tok in code.strip().split():
        t = tok.lower()
        # Handle doubled consonant sokuon like kk / tt -> っ + k/t
        if t in ROMAJI_SYLLABLE_TO_HIRA:
            out.append(ROMAJI_SYLLABLE_TO_HIRA[t])
        elif len(t) >= 2 and t[0] == t[1] and t[0] in "bcdfghjklmpqrstvwxyz" and t[1:] in ROMAJI_SYLLABLE_TO_HIRA:
            out.append("っ" + ROMAJI_SYLLABLE_TO_HIRA[t[1:]])
        else:
            return None
    return "".join(out) if out else None


def has_kanji(s: str) -> bool:
    return any("\u4e00" <= ch <= "\u9fff" or ch == "々" for ch in s)


def has_japanese(s: str) -> bool:
    return any(("\u3040" <= ch <= "\u30ff") or ("\u4e00" <= ch <= "\u9fff") or ch == "々" for ch in s)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--src", type=pathlib.Path, default=DEFAULT_SRC)
    ap.add_argument("--out", type=pathlib.Path, default=DEFAULT_OUT)
    ap.add_argument("--max-entries", type=int, default=65000)
    args = ap.parse_args()

    best: dict[str, tuple[int, list[str]]] = {}
    body = False
    for line in args.src.open(encoding="utf-8"):
        if not body:
            if line.strip() == "...":
                body = True
            continue
        if not line or line[0] == "#":
            continue
        parts = line.rstrip("\n").split("\t")
        if len(parts) < 2:
            continue
        surf = parts[0].strip()
        if not surf or len(surf) > 12 or not has_japanese(surf):
            continue
        # Skip fullwidth ASCII noise
        if any("\uff01" <= c <= "\uff5e" for c in surf):
            continue
        hira = romaji_tokens_to_hira(parts[1])
        if not hira or hira == surf:
            continue
        w = int(parts[2]) if len(parts) >= 3 and parts[2].isdigit() else 0
        # Prioritize kanji-containing words & higher weight entries
        score = w + (20 if has_kanji(surf) else 0) - len(surf)
        prev = best.get(surf)
        if prev is None:
            best[surf] = (score, [hira])
        else:
            top_score, readings = prev
            if hira not in readings and len(readings) < 3:
                if score > top_score:
                    readings.insert(0, hira)
                    top_score = score
                else:
                    readings.append(hira)
            best[surf] = (top_score, readings)

    ranked = sorted(best.items(), key=lambda kv: (-kv[1][0], len(kv[0]), kv[0]))[: args.max_entries]
    # Sort by surface UTF-8 for clean deterministic diffs and fast scan/binary search
    ranked.sort(key=lambda kv: kv[0])
    args.out.parent.mkdir(parents=True, exist_ok=True)
    payload = "\n".join(f"{surf}\t{'/'.join(readings)}" for surf, (_, readings) in ranked) + "\n"
    with gzip.open(args.out, "wb", compresslevel=9) as gz:
        gz.write(payload.encode("utf-8"))
    print(f"Wrote {args.out} ({args.out.stat().st_size / 1024:.1f} KB gzipped, {len(ranked)} entries)")
    by_s = dict((s, "/".join(r)) for s, (_, r) in ranked)
    for probe in ["込む", "込める", "込み", "態と", "求める", "待遇", "要請", "落語", "不得手", "過熱", "東京", "駅", "広い", "日本語"]:
        print(f"  {probe} -> {by_s.get(probe)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
