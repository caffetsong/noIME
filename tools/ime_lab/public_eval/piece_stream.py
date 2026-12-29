"""一个人的话按对话顺序、一段一段打（一到四个字一段），错了动手改，学习开着：首选对多少段。

    python3 -I piece_stream.py script REPOS_DIR DICT_DIR OUT.txt SCHEMA [PIECES [ta]]    写 LearnScriptProbe 的脚本；ta：只打带他/她/它的段
    python3 -I piece_stream.py score BASE.tsv NEW.tsv                      比两次的结果

语料、许可同 build_dialog_set.py，只用来量。每段对话只取说话的一方；换一段对话像在同一个应用里换了聊天（N 0）。
每段先看候选（M）再上屏（T）；光标前的字是这条消息已经打的。
"""
import hashlib
import logging
import re
import sys
from pathlib import Path

sys.path[:0] = [str(Path(__file__).resolve().parent), str(Path(__file__).resolve().parents[1])]
from build_dialog_set import dialogues  # noqa: E402
from build_set import HAN, contextual_reading, dictionary_reading, readings  # noqa: E402
from learning_effect import LAYOUTS  # noqa: E402
from score import sign_p  # noqa: E402

PRONOUN = re.compile("[他她它]")


def script(repos, dict_dir, out, schema, most, only):
    import jieba
    jieba.setLogLevel(logging.ERROR)
    keys = {name: k for name, k in LAYOUTS.values()}[schema]
    words, chars = readings(dict_dir / "cn_dicts" if (dict_dir / "cn_dicts").is_dir() else dict_dir)
    talks = sorted((hashlib.sha256("\n".join(t).encode()).hexdigest(), t) for _, t in dialogues(repos))
    lines, count = [], 0
    for digest, turns in talks:
        if int(digest[:2], 16) % 2 or count >= most:  # the half not tuned on
            continue
        lines.append("N\t0")
        for turn in turns[::2]:
            turn = re.sub(r"\s+", " ", turn).strip()
            for run in re.finditer(rf"[{HAN}]+", turn):
                piece, at = "", run.start()
                cut = jieba.lcut(run.group())
                for n, word in enumerate(cut):
                    piece += word
                    # 一到四个字一段：两个字以上就上屏，后面还接得下一个字的词就一起。
                    if n + 1 < len(cut) and (len(piece) < 2 or len(piece) < 4 and len(cut[n + 1]) == 1):
                        continue
                    reading = dictionary_reading(piece, words, chars)
                    if (not only or PRONOUN.search(piece)) and reading is not None and reading == contextual_reading(piece) and len(piece) <= 6:
                        code = keys("".join(reading))
                        lines += [f"C\t{turn[:at]}", f"M\t{count}\t{code}\t{piece}", f"T\t{code}\t{piece}"]
                        count += 1
                    at += len(piece)
                    piece = ""
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(count, "段")


def score(base, new):
    rows = [{r[1]: r for r in (l.rstrip("\n").split("\t") for l in open(p, encoding="utf-8")) if r[0] == "M"} for p in (base, new)]
    for name, keep in (("全部", lambda t: True), ("带他她它", PRONOUN.search), ("不带", lambda t: not PRONOUN.search(t))):
        ids = [k for k, r in rows[0].items() if k in rows[1] and keep(r[3])]
        up = [k for k in ids if rows[0][k][4] != "1" and rows[1][k][4] == "1"]
        down = [k for k in ids if rows[0][k][4] == "1" and rows[1][k][4] != "1"]
        first = sum(rows[0][k][4] == "1" for k in ids)
        print(f"{name}\t{len(ids)} 段\t{first} → {first + len(up) - len(down)}\t变对 {len(up)}\t变错 {len(down)}\tp={sign_p(len(up), len(down)):.2g}")
        if name != "带他她它":
            for k in down[:12]:
                print("   变错", rows[1][k][3], rows[1][k][5])


if __name__ == "__main__":
    if sys.argv[1] == "script":
        script(Path(sys.argv[2]), Path(sys.argv[3]), Path(sys.argv[4]), sys.argv[5], int(sys.argv[6]) if len(sys.argv) > 6 else 1500,
               len(sys.argv) > 7)
    else:
        score(sys.argv[2], sys.argv[3])
