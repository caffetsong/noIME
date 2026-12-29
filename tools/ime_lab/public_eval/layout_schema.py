"""把自建合并键布局的方案写进评测用的用户目录，照 App 的做法从 26 键方案生成（CustomKeyboardLayout.schema、
DoublePinyinScheme.layoutSchema 的 Python 版；那两处改了这里要跟着改）。

    python3 -I layout_schema.py USER [--groups we,rt,io,sd,fg,jk,xc,bn] [--old]

写出 eval_layout.schema.yaml（全拼）、它的英文拼写表、小鹤双拼在这个布局上的版本 eval_layout_flypy、ing 在分号上的小鹤 eval_semicolon，并加进 default.custom.yaml。
之后部署一次（SentenceEvalProbe -Ddeploy.only=true）。--old：停一下还不整理时的样子（2026-12-25 以前的方案）。
"""
import argparse
import re
from pathlib import Path

ID = "eval_layout"
FLYPY = "eval_layout_flypy"
SEMICOLON = "eval_semicolon"
SECTION = r"(?ms)^%s:\n.*?(?=^[a-zA-Z_][a-zA-Z_0-9]*:|\Z)"


def exact_letters(groups, speller):
    reserved = "".join(m.split(" #")[0] for m in re.findall(r"(?m)^[ \t]*(?:alphabet|initials|delimiter):[ \t]*([^\r\n]*)", speller))
    return list(zip((g[0] for g in groups), (c for c in "!%+,-.:<=>?@^~_" if c not in reserved)))


def exact_derives(pairs, positions):
    return [f"derive/^(.{{{p}}}){letter}(.*)$/$1{alias}$2/" for p in range(positions) for letter, alias in pairs]


def merged_rules(groups):
    return "".join(f"    - derive/[{g[1:]}]/{g[0]}/\n" for g in groups)


def refine_only(text):
    """停一下只整理、不补查：合并键上一个键是几个字母，按每键一个字母编的纠错索引对不上。"""
    text = re.sub(r"(?m)^cyime_edit_schema:.*\n", "", text)
    text, n = re.subn(r"(?m)^cyime_omission_schema:.*$", 'cyime_omission_schema: ""', text)
    return text if n else text.rstrip("\n") + '\n\ncyime_omission_schema: ""\n'


def full(base, groups, old):
    text = base.replace("schema_id: rime_ice", f"schema_id: {ID}").replace("name: 雾凇拼音", 'name: "评测布局"')
    text = text.replace("abbrev/^[-=](.+)$/", "abbrev/^-(.+)$/")  # 儿化的少见词不给合并键
    m = re.search(SECTION % "speller", text)
    speller = m.group(0)
    pairs = exact_letters(groups, speller)
    at = speller.index("- abbrev/^(.*[A-Z].*)$/\\L$1/")
    end = speller.index("\n", at)
    rules = speller[:end] + re.sub(r"(?m)^(\s*)- derive/", r"\1- fuzz/", speller[end:])
    rules = rules.replace("speller:", 'speller:\n  cyime_exact_letters: "' + "".join(a + b for a, b in pairs) + '"', 1)
    exact = "".join(f'    - "{r}"\n' for r in exact_derives(pairs, 6))
    text = text[:m.start()] + rules.rstrip() + "\n" + exact + merged_rules(groups) + "\n" + text[m.end():]
    text = re.sub(r"(?m)^  prism:.*$", f"  prism: {ID}", text)
    if f"  prism: {ID}" not in text:
        text = text.replace("translator:\n", f"translator:\n  prism: {ID}\n")
    letters = "abcdefghijklmnopqrstuvwxyz"
    encoded = "".join(next((g[0] for g in groups if c in g), c) for c in letters)
    text = text.replace(f"cyime_particle_shortcuts:/common\n  alphabet: {letters}", f"cyime_particle_shortcuts:/common\n  alphabet: {encoded}")
    english = f"cyime_layout_eng_{ID}"
    m = re.search(SECTION % "melt_eng", text)
    body = re.sub(r"(?m)^  (?:prism|enable_completion):.*\n", "", m.group(0).split("\n", 1)[1])
    text = text[:m.start()] + f"melt_eng:\n  prism: {english}\n  enable_completion: false\n{body}" + text[m.end():]
    text = re.sub(r"(?m)^  dependencies:[ \t]*\n", f"  dependencies:\n    - {english}\n", text, count=1)
    spelling = (f'schema:\n  schema_id: {english}\n  name: "评测布局 English"\n  version: "1"\n'
                "speller:\n  alphabet: zyxwvutsrqponmlkjihgfedcbaZYXWVUTSRQPONMLKJIHGFEDCBA\n  delimiter: \" '\"\n"
                "  algebra:\n    __include: melt_eng.schema:/algebra_rime_ice\n    __append:\n"
                + merged_rules(groups).replace("    - ", "      - ")
                + f"translator:\n  dictionary: melt_eng\n  prism: {english}\n")
    return {ID: text if old else refine_only(text), english: spelling}


def double(base, groups, old):
    text = re.sub(r"(?m)^  schema_id: .*$", f"  schema_id: {FLYPY}", base, count=1)
    m = re.search(SECTION % "speller", text)
    speller = m.group(0)
    pairs = exact_letters(groups, speller)
    merged = exact_derives(pairs, 2) + [f"derive/^(.{{{p}}})[{g[1:]}](.*)$/$1{g[0]}$2/" for p in (0, 1) for g in groups]
    algebra = re.search(r"(?m)^  algebra:[^\n]*\n(?:    [^\n]*\n)*", speller)
    speller = speller[:algebra.end()] + "".join(f'    - "{r}"\n' for r in merged) + speller[algebra.end():]
    speller = speller.replace("speller:", 'speller:\n  cyime_exact_letters: "' + "".join(a + b for a, b in pairs) + '"', 1)
    text = text[:m.start()] + speller + text[m.end():]
    m = re.search(SECTION % "translator", text)
    block = re.sub(r"(?m)^  (enable_correction|cyime_neighbor_correction|spelling_hints|always_show_comments):.*\n", "", m.group(0))
    block = re.sub(r"(?m)^  preedit_format:[^\n]*\n(?:    [^\n]*\n)*", "  preedit_format: []\n", block)
    block, n = re.subn(r"(?m)^  prism: \S+.*$", f"  prism: {FLYPY}\n  spelling_hints: 8\n  always_show_comments: true", block, count=1)
    assert n
    text = text[:m.start()] + block + text[m.end():]
    text = re.sub(r"(?m)^    - cyime_pause_\S+[ \t]*\n", "", text)
    text = re.sub(r"(?m)^cyime_omission_schema:.*\n", "", text)
    text = re.sub(r"(?m)^cyime_pause_correction:[ \t]*\n(?:  .*\n)*", "", text)
    return {FLYPY: text if old else refine_only(text)}


def semicolon(base):
    """小鹤双拼，只把 ing 挪到分号上（微软双拼那样）：量停一下整理带分号的编码。补漏键、打反的索引还是小鹤那份。"""
    text = re.sub(r"(?m)^  schema_id: .*$", f"  schema_id: {SEMICOLON}", base, count=1)
    text, a = re.subn(r"(?m)^(  alphabet: \S+)$", r"\1;", text, count=1)
    text, b = re.subn(r"(?m)^    - xform/ing\$\|uai\$/Ⓚ/$", "    - xform/ing$/;/\n    - xform/uai$/Ⓚ/", text)
    text, c = re.subn(r"(?m)^  prism: \S+.*$", f"  prism: {SEMICOLON}", text, count=1)
    assert a and b and c, (a, b, c)
    return {SEMICOLON: text}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("user", type=Path)
    p.add_argument("--groups", default="we,rt,io,sd,fg,jk,xc,bn")
    p.add_argument("--old", action="store_true")
    a = p.parse_args()
    groups = a.groups.split(",")
    read = lambda name: (a.user / f"{name}.schema.yaml").read_text(encoding="utf-8").replace("\r\n", "\n")
    files = full(read("rime_ice"), groups, a.old) | double(read("double_pinyin_flypy"), groups, a.old) | semicolon(read("double_pinyin_flypy"))
    for name, text in files.items():
        (a.user / f"{name}.schema.yaml").write_text(text, encoding="utf-8", newline="\n")
    custom = a.user / "default.custom.yaml"
    listed = custom.read_text(encoding="utf-8")
    for name in (ID, FLYPY, SEMICOLON):
        if f"schema: {name}\n" not in listed:
            listed = listed.replace("    - schema: rime_ice\n", f"    - schema: rime_ice\n    - schema: {name}\n", 1)
    assert FLYPY in listed
    custom.write_text(listed, encoding="utf-8", newline="\n")
    print(*files)


if __name__ == "__main__":
    main()
