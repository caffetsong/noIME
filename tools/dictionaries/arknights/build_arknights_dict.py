"""Build the bundled Arknights cell dictionary (Rime dict.yaml, full-pinyin codes).

Inputs are read-only local snapshots; nothing is downloaded here:
  --rime-ice   a rime_ice user directory containing cn_dicts/ (readings + duplicate check)
  --gamedata   ArknightsGameData zh_CN/gamedata/excel (characters, skills, enemies, sub-professions,
               materials, autochess/garrison, roguelike relics/squads/endings, teams, NPCs, crisis, retro;
               also reads enemy_database.json in the same directory if present)
  --arkrec     directory with arkrec category-definitions.json and menu.json
  --aliases    directory with MIT-licensed operator nickname tables: Arkfans/ArknightsAlias data.json,
               gxy12345/arknights-plugin resources/charProfile/nickname.yaml (as gxy.yaml),
               ahuai114514/astrbot_plugin_wordle2 data/operator_aliases.json (as wordle.json)
  --operators  optional legacy ArknightsResearch operators.json (falls back to character_table.json)
  --community  optional legacy ArknightsResearch community.sqlite (falls back to gamedata tables)
  --garrison   optional separate activity_table.json (falls back to gamedata/activity_table.json)
Curated terms come from core_terms.txt, community_terms.txt, world_terms.txt and slang.txt next to this script.

Weights: curated terms of three or more characters outrank same-code everyday words so they
appear first; two-character curated terms and generated proper nouns stay at a modest weight
and never displace an existing everyday word. Words rime_ice already ranks at least that high
are skipped; lower-ranked duplicates are lifted (the schemas' uniquifier hides the repeat).
"""
import argparse
import json
import re
import sqlite3
from pathlib import Path

HERE = Path(__file__).resolve().parent
HAN = re.compile(r"^[㐀-䶿一-鿿0-9Aa]{2,12}$")
STRIP_PUNCT = re.compile(r'[·“”"「」『』《》]')
DIGITS = dict(zip("0123456789", "ling yi er san si wu liu qi ba jiu".split()))
# Game readings that differ from rime-ice's most frequent reading (重装 is zhòng zhuāng, Defender).
READING_FIXES = {"重装": "zhong zhuang", "降防": "jiang fang", "降攻": "jiang gong", "降抗": "jiang kang",
                 "维什": "wei shi", "梅什": "mei shi", "卡子": "ka zi", "左乐": "zuo le",
                 "重岳": "chong yue", "朝陇山": "zhao long shan", "长角": "chang jiao",
                 "乐部": "yue bu", "弹巢": "dan chao", "橡胶弹": "xiang jiao dan",
                 "公差": "gong cha", "长盒": "chang he", "长冬": "chang dong",
                 "先知长角": "xian zhi chang jiao", "一个乐部": "yi ge yue bu",
                 "损坏的左轮弹巢": "sun huai de zuo lun dan chao",
                 "橡胶弹狙击手": "xiang jiao dan ju ji shou",
                 "无公差切割": "wu gong cha qie ge", "无封长盒": "wu feng chang he",
                 "长冬初青": "chang dong chu qing"}
# Names whose game reading is uncertain or commonly typed both ways get a second code line.
ALT_READINGS = {"裁度": "cai du", "柏喙": "bai hui", "刻俄柏": "ke e bai", "维什戴尔": "wei shen dai er",
                "莎草": "sha cao", "三模": "san mo", "专三满模": "zhuan san man mo"}
CORE_MIN, CORE_MAX, NOUN, SLANG = 1200, 20000, 600, 800
VERSION = "3"


def read_dict(path):
    in_body = False
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not in_body:
                in_body = line == "..."
                continue
            if not line or line.startswith("#"):
                continue
            yield line.split("\t")


class Readings:
    def __init__(self, rime_dir):
        base = Path(rime_dir) / "cn_dicts"
        self.chars, self.words, self.known = {}, {}, {}
        for text, code, *rest in read_dict(base / "8105.dict.yaml"):
            weight = int(rest[0]) if rest else 0
            if weight >= self.chars.get(text, ("", -1))[1]:
                self.chars[text] = (code, weight)
        for name in ("base", "ext"):
            for row in read_dict(base / f"{name}.dict.yaml"):
                if len(row) < 2:
                    continue
                text, code = row[0], row[1]
                weight = int(row[2]) if len(row) > 2 else 0
                if weight >= self.words.get(text, ("", -1))[1]:
                    self.words[text] = (code, weight)
        for row in read_dict(base / "tencent.dict.yaml"):
            self.known[row[0]] = int(row[1]) if len(row) > 1 else 0
        self.by_code = {}
        for text, (code, weight) in self.words.items():
            if weight > self.by_code.get(code, 0):
                self.by_code[code] = weight
        self.known.update({k: v[1] for k, v in self.words.items()})
        for text, code in READING_FIXES.items():
            self.words[text] = (code, self.words.get(text, ("", 0))[1])

    def code(self, text):
        """Fewest-segment reading using rime_ice words, then single-character readings."""
        if text in self.words:
            return self.words[text][0]
        n = len(text)
        best = [None] * (n + 1)
        best[0] = (0, [])
        for i in range(n):
            if best[i] is None:
                continue
            for j in range(min(n, i + 6), i, -1):
                piece = text[i:j]
                if j - i == 1:
                    ch = piece
                    reading = DIGITS.get(ch) or ("a" if ch in "Aa" else None) or (self.chars.get(ch) or (None,))[0]
                else:
                    reading = (self.words.get(piece) or (None,))[0]
                if reading is None:
                    continue
                cand = (best[i][0] + 1, best[i][1] + [reading])
                if best[j] is None or cand[0] < best[j][0]:
                    best[j] = cand
        return " ".join(best[n][1]) if best[n] else None


def lines(path):
    for raw in Path(path).read_text(encoding="utf-8").splitlines():
        raw = raw.strip()
        if raw and not raw.startswith("#"):
            yield raw.split("\t")


def generated(args):
    names = {}
    gd = Path(args.gamedata)

    def add(kind, value, max_len=12, no_leading_digit=False):
        value = STRIP_PUNCT.sub("", (value or "").strip())
        if len(value) > max_len:
            return
        if no_leading_digit and value and value[0].isdigit():
            return
        if HAN.match(value) and not value.isdigit() and value not in names:
            names[value] = kind

    # Operators, summons, and operator-referenced skills from character_table.json (or legacy operators.json)
    op_skill_ids = set()
    char_table_path = gd / "character_table.json"
    if char_table_path.is_file():
        chars = json.loads(char_table_path.read_text(encoding="utf-8"))
        for cid, c in chars.items():
            prof = c.get("profession")
            if prof == "TRAP":
                continue
            for s in c.get("skills") or []:
                if s.get("skillId"):
                    op_skill_ids.add(s["skillId"])
            if prof == "TOKEN":
                add("summon", c.get("name"))
            else:
                add("operator", c.get("name"))
    patch_path = gd / "char_patch_table.json"
    if patch_path.is_file():
        patches = (json.loads(patch_path.read_text(encoding="utf-8")).get("patchChars") or {})
        for c in patches.values():
            for s in c.get("skills") or []:
                if s.get("skillId"):
                    op_skill_ids.add(s["skillId"])
            add("operator", c.get("name"))
    if args.operators:
        ops = json.loads(Path(args.operators).read_text(encoding="utf-8"))["operators"]
        for op in ops:
            add("operator", op.get("干员名称"))

    sub = json.loads((gd / "uniequip_table.json").read_text(encoding="utf-8"))["subProfDict"]
    for item in sub.values():
        if not item["subProfessionName"].startswith("预留"):
            add("class", item["subProfessionName"])

    # Skills, enemies, summons from gamedata (and optional legacy community.sqlite)
    skill_path = gd / "skill_table.json"
    if skill_path.is_file() and op_skill_ids:
        skills = json.loads(skill_path.read_text(encoding="utf-8"))
        for sid, sv in skills.items():
            if sid not in op_skill_ids:
                continue
            levels = sv.get("levels") or []
            if levels:
                add("skill", levels[0].get("name"), max_len=6)
    enemy_hb_path = gd / "enemy_handbook_table.json"
    if enemy_hb_path.is_file():
        eh = json.loads(enemy_hb_path.read_text(encoding="utf-8"))
        for item in (eh.get("enemyData") or {}).values():
            add("enemy", item.get("name"))
        for item in (eh.get("raceData") or {}).values():
            add("world", item.get("raceName"))
    enemy_db_path = gd / "enemy_database.json"
    if enemy_db_path.is_file():
        edb = json.loads(enemy_db_path.read_text(encoding="utf-8"))
        for entry in edb.get("enemies") or []:
            for level in entry.get("Value") or []:
                name = ((level.get("enemyData") or {}).get("name") or {}).get("m_value")
                add("enemy", name)
    if args.community:
        db = sqlite3.connect(f"file:{args.community}?mode=ro", uri=True)
        for kind, name in db.execute("select kind, name from records where kind in ('skill','enemy','summon','operator')"):
            if kind == "skill" and len(name) > 6:
                continue
            add(kind, name)

    items = json.loads((gd / "item_table.json").read_text(encoding="utf-8"))["items"]
    for item in items.values():
        # Per-operator tokens and personal letters are noise; the bare 信物 lives in community_terms.txt.
        name = item.get("name") or ""
        if item.get("classifyType") == "MATERIAL" and not name.endswith(("的信物", "的中坚信物", "的私人信件")):
            add("material", name)

    # Factions, NPCs, Crisis seasons, Retro side stories, Roguelike topics/squads/endings/relics
    team_path = gd / "handbook_team_table.json"
    if team_path.is_file():
        for item in json.loads(team_path.read_text(encoding="utf-8")).values():
            if item.get("powerName") != "无团队":
                add("world", item.get("powerName"))
    hb_path = gd / "handbook_info_table.json"
    if hb_path.is_file():
        for item in (json.loads(hb_path.read_text(encoding="utf-8")).get("npcDict") or {}).values():
            add("npc", item.get("name"))
    crisis_path = gd / "crisis_v2_table.json"
    if crisis_path.is_file():
        for item in (json.loads(crisis_path.read_text(encoding="utf-8")).get("seasonInfoDataMap") or {}).values():
            add("event", item.get("name"))
    retro_path = gd / "retro_table.json"
    if retro_path.is_file():
        for item in (json.loads(retro_path.read_text(encoding="utf-8")).get("retroActList") or {}).values():
            add("event", item.get("name"))
    rl_path = gd / "roguelike_topic_table.json"
    if rl_path.is_file():
        rl = json.loads(rl_path.read_text(encoding="utf-8"))
        for topic in (rl.get("topics") or {}).values():
            add("roguelike", topic.get("name"))
        for detail in (rl.get("details") or {}).values():
            for item in (detail.get("items") or {}).values():
                itype = item.get("type")
                if itype == "BAND":
                    add("roguelike", item.get("name"), max_len=10)
                elif itype == "RELIC":
                    add("roguelike", item.get("name"), max_len=8, no_leading_digit=True)
            for ending in (detail.get("endings") or {}).values():
                add("roguelike", ending.get("name"), max_len=8)

    menu = json.loads((Path(args.arkrec) / "menu.json").read_text(encoding="utf-8"))

    def walk(node):
        add("event", node.get("episode"))
        add("zone", node.get("zone"))
        if len(node.get("cn_name") or "") <= 6:
            add("stage", node.get("cn_name"))
        for child in node.get("childNodes") or []:
            walk(child)
    walk(menu)

    def add_autochess_block(block):
        for mode in (block.get("modeDataDict") or {}).values():
            add("garrison", mode.get("name"))
        for bond in (block.get("bondInfoDict") or {}).values():
            add("garrison", bond.get("name"))
        for effect in (block.get("effectInfoDataDict") or {}).values():
            name = re.sub("[“”\"！!]", "", (effect.get("effectName") or "").split("·")[0])
            add("garrison", name)

    garrison_path = Path(args.garrison) if args.garrison else (gd / "activity_table.json")
    if garrison_path.is_file():
        activity = json.loads(garrison_path.read_text(encoding="utf-8")).get("activity") or {}
        for season in (activity.get("AUTOCHESS_SEASON") or {}).values():
            if isinstance(season, dict):
                add_autochess_block(season)
        for season in (activity.get("AUTOCHESS") or {}).values():
            if isinstance(season, dict):
                for ver in season.values():
                    if isinstance(ver, dict):
                        add_autochess_block(ver)

    for item in json.loads((Path(args.arkrec) / "category-definitions.json").read_text(encoding="utf-8")):
        add("category", item.get("name"))
    return names


def aliases(directory):
    """Nicknames only (values), never the operator names they point to."""
    directory = Path(directory)
    found = []
    alias = json.loads((directory / "data.json").read_text(encoding="utf-8"))
    found += [key for key, target in alias.items() if key != target]
    for values in json.loads((directory / "wordle.json").read_text(encoding="utf-8")).values():
        found += values
    for line in (directory / "gxy.yaml").read_text(encoding="utf-8").splitlines():
        if line.startswith("  - "):
            found.append(line[4:].strip().strip("'\""))
    return [name for name in dict.fromkeys(found) if HAN.match(name) and len(name) <= 6 and not name.isdigit()]


def main():
    parser = argparse.ArgumentParser()
    for key in ("rime-ice", "gamedata", "arkrec", "aliases", "output"):
        parser.add_argument(f"--{key}", required=True)
    for key in ("operators", "community", "garrison"):
        parser.add_argument(f"--{key}", required=False)
    args = parser.parse_args()
    readings = Readings(args.rime_ice)
    entries, missing = {}, []

    def put(text, code, weight):
        if text in entries:
            return
        code = code or readings.code(text)
        if not code:
            missing.append(text)
            return
        entries[text] = (code, weight)

    def core_weight(text, code):
        competitor = readings.by_code.get(code or readings.code(text) or "", 0)
        # Two-character terms often share a code with everyday words (棘刺/几次); never displace those.
        boost = len(text) >= 3 and competitor <= CORE_MAX
        return max(CORE_MIN, competitor + 1) if boost else CORE_MIN

    curated_files = [HERE / "core_terms.txt", HERE / "community_terms.txt"]
    if (HERE / "world_terms.txt").is_file():
        curated_files.append(HERE / "world_terms.txt")
    for path in curated_files:
        for row in lines(path):
            code = row[1] if len(row) > 1 else None
            put(row[0], code, core_weight(row[0], code))
    for row in lines(HERE / "slang.txt"):
        if readings.known.get(row[0], 0) < SLANG:
            put(row[0], row[1] if len(row) > 1 else None, SLANG)
    for name in aliases(args.aliases):
        if readings.known.get(name, 0) < SLANG:
            put(name, None, SLANG)
    counts = {}
    for text, kind in generated(args).items():
        # Operator and NPC names rank like curated terms (德克萨斯 over 得克萨斯); other nouns stay modest.
        weight = core_weight(text, None) if kind in ("operator", "npc") else NOUN
        if readings.known.get(text, 0) >= weight:
            continue
        before = len(entries)
        put(text, None, weight)
        if len(entries) > before:
            counts[kind] = counts.get(kind, 0) + 1

    out = Path(args.output)
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write("# CyIME 明日方舟词库：少人/极限圈说法、干员、召唤物、技能、敌人、NPC、肉鸽、关卡、材料与世界观专有名词。\n")
        f.write("# 由 tools/dictionaries/arknights/build_arknights_dict.py 生成，请勿手改。\n")
        f.write("# 来源：wiki.arkrec.com 流派定义与关卡目录；ArknightsGameData 游戏表；\n")
        f.write("# 干员外号取自 Arkfans/ArknightsAlias、gxy12345/arknights-plugin、\n")
        f.write("# ahuai114514/astrbot_plugin_wordle2（均为 MIT 许可）；玩家聊天与世界观常用说法。读音取自 rime-ice。\n")
        f.write(f'---\nname: cell_builtin_arknights\nversion: "{VERSION}"\nsort: by_weight\nuse_preset_vocabulary: false\n...\n')
        for text, (code, weight) in entries.items():
            f.write(f"{text}\t{code}\t{weight}\n")
            if ALT_READINGS.get(text, code) != code:
                f.write(f"{text}\t{ALT_READINGS[text]}\t{weight}\n")
    print(f"entries={len(entries)} generated={counts} missing={len(missing)} {missing[:20]}")


if __name__ == "__main__":
    main()
