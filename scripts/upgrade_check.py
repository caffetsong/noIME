#!/usr/bin/env python3
"""从旧的正式版升级到现在的代码，个人数据一样不能少；再把手机上会遇到的意外各来一遍。只在模拟器上跑。

  python3 scripts/upgrade_check.py --serial emulator-5554 --old <旧版 x86_64 包> --new <新版 x86_64 包> --old-ref 1.16.13

两个包用同一把临时密钥签名（正式签名只在作者电脑上），旧包从发版的标签现编。要模拟器有 root（system-images 的
default，不是 google_play），要 plyvel 读选词记录。

做三件事：
  1. 升级：旧版上打字、选词学几个词，再放进一个用了很久的人会有的东西（几千条选词记录、几百条剪贴板、我的短语、
     方案设置），旧版自己跑一遍之后拍下全部个人数据；覆盖安装新版，再拍一次，逐条比；学过的词照旧第一。
  2. 设置：把旧版源码里每个开关都拨到和默认相反的一边，升级后一个都不许变。
  3. 意外（新版）：打到一半杀进程、转屏、切应用，以及断电写坏文件：每种之后都要能再打出「你好」，不闪退。

比出来的差异分两种：个人数据少了、变了算没过；程序自己的文件换新只列数目。结果写在
app/build/reports/upgrade-check/result.json，不是发版回执。
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import sqlite3
import subprocess
import sys
import tarfile
import time
import traceback
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
import p0_gate  # noqa: E402
from p0_gate import PACKAGE, GateError  # noqa: E402

DATA = f"/data/data/{PACKAGE}"
OUT = ROOT / "app/build/reports/upgrade-check"
# 同音、第二个候选也常用的编码；连选八次之后它应当排到第一。
LEARN = ("shishi", "jiaoyi", "yishi", "gongshi")
LEARN_TIMES = 8
PHRASE = ("cysjcs", "升级测试短语")
# 换版本本来就要变、不是用户设的。
VOLATILE_PREFS = {
    "kime_settings/deployment_hash": "编好的词库对应哪份配置",
    "kime_settings/rime_deployment_parts": "同上，按文件记",
    "kime_settings/rime_deployment_hash_at": "上面两项算出来的时间",
    "kime_settings/rime_deployed_apk_stamp": "编词库的是哪次安装",
    "kime_settings/incognito_initialized_install": "无痕开关上次按哪次安装、哪一版重置过（程序写的）",
    "kime_settings/keyboard_bottom_diagnostic": "键盘上次量到的底部诊断行（程序量的，不是设置）",
}
# 无痕每次换版本都从关闭开始（SettingsPreferences.initializeIncognitoForVersion，同版本重启才保留）：版本号变了时，
# 开着的无痕升级后是关的，这是这个程序说好的；没变版本号却关了，照旧算没过。
INCOGNITO = "kime_settings/incognito_mode"
INCOGNITO_STAMP = "kime_settings/incognito_initialized_install"
# 加在程序也会改写的方案补丁里的一行：程序更新自己写的部分时，用户加的要留着。
OWN_PATCH = '"cyime_upgrade_check/keep": "我自己加的"'
# 上屏后马上按退格是「这个词不要学」（引擎三秒内退回那次学习），清空输入框前要等过去。
LEARN_SETTLES = 3.3


def personal(path: str) -> bool:
    """files/ 下哪些是用户自己的东西；和 BackupManager.isRimePersonalFile、isRimeSettingsFile、isCellEntry 一致。"""
    if path.startswith("rime/"):
        rel = path[5:]
        if ".userdb/" in rel:
            return False  # 另外逐条比
        if rel.startswith(("azookey/memory/", "themes/")):
            return True
        if "/" in rel:
            return False
        return (rel.endswith((".userdb.txt", ".custom.yaml")) or
                rel.startswith("custom_phrase") and rel.endswith(".txt") or
                rel.startswith("custom_pinyin_") and rel.endswith(".schema.yaml") or
                rel in ("cyime_pins.txt", "cyime-hidden-candidates.txt") or
                rel.startswith("user_") and not rel.startswith("user_cyime_cells_") and rel.endswith(".dict.yaml"))
    if path.startswith("cell-dictionaries/"):
        name = path.split("/", 1)[1]
        return "/" not in name and not name.startswith("cell_builtin_") and name.startswith(("cell_", "word-updates-"))
    return path == "custom-keyboard-layouts.json"


def read_prefs(folder: Path) -> dict[str, dict[str, tuple]]:
    result = {}
    for file in sorted(folder.glob("*.xml")):
        values = {}
        # 安卓照写 &#31; 这类控制字符，标准 XML 不认：换成看得见的写法，两边一样换，不影响比较。
        text = re.sub(r"&#(x?[0-9a-fA-F]+);", r"[\1]", file.read_text(encoding="utf-8", errors="replace"))
        text = re.sub(r"[\x00-\x08\x0b\x0c\x0e-\x1f]", lambda m: f"[{ord(m.group())}]", text)
        text = re.sub(r"^\s*<\?xml[^>]*\?>", "", text)
        for node in ET.fromstring(text) if text.strip() else ():
            value = tuple(sorted(s.text or "" for s in node)) if node.tag == "set" else node.get("value", node.text or "")
            values[node.get("name")] = (node.tag, value)
        result[file.stem] = values
    return result


def version_changed(old, new) -> bool:
    """无痕的重置记号里的版本号（「安装时间/版本号」）升级前后不一样。"""
    stamp = lambda prefs: str((prefs.get("kime_settings", {}).get("incognito_initialized_install") or ("", ""))[1])
    return stamp(old).rpartition("/")[2] != stamp(new).rpartition("/")[2]


def compare_prefs(old, new) -> list[str]:
    lost = []
    reset = version_changed(old, new)
    for name, values in old.items():
        for key, value in values.items():
            now = new.get(name, {}).get(key)
            if f"{name}/{key}" == INCOGNITO and reset and now in (None, ("boolean", "false")):
                continue
            if now != value and f"{name}/{key}" not in VOLATILE_PREFS:
                lost.append(f"{name}/{key}：{str(value)[:80]} → {str(now)[:80]}")
    return lost


def read_clipboard(folder: Path) -> dict[int, tuple]:
    file = folder / "clipboard_history.db"
    if not file.is_file():
        return {}
    db = sqlite3.connect(file)
    try:
        rows = db.execute("SELECT id, text, code, timestamp, isPinned, isQuickSend, fromDevice, sensitive, grouped "
                          "FROM clipboard_entries").fetchall()
    finally:
        db.close()
    return {row[0]: row[1:] for row in rows}


def clipboard_salvage_problem(whole: dict[int, tuple], left: dict[int, tuple]) -> str | None:
    """剪贴板库坏了一半以后：读得出的记录要留下，留下的一字不变。一条不剩就是整个库被删了。"""
    changed = [i for i in left if i in whole and left[i] != whole[i]]
    if changed:
        return f"救回来的记录有 {len(changed)} 条和原来不一样，如编号 {changed[0]}"
    if whole and not set(left) & set(whole):
        return f"原来的 {len(whole)} 条记录一条也没留下"
    return None


def read_userdb(folder: Path) -> dict[bytes, bytes]:
    import plyvel
    copy = folder.with_name(folder.name + ".read")  # 打开会写日志、合并文件，只碰副本
    shutil.rmtree(copy, ignore_errors=True)
    shutil.copytree(folder, copy)
    try:
        db = plyvel.DB(str(copy))
    except plyvel.Error:
        plyvel.repair_db(str(copy))
        db = plyvel.DB(str(copy))
    try:
        return {k: v for k, v in db if not k.startswith(b"\x01")}
    finally:
        db.close()


def count_userdb(folder: Path) -> str:
    """写坏以后还读得出多少条；有读不了的块时说明，读得出的照数。"""
    import plyvel
    try:
        return str(len(read_userdb(folder)))
    except plyvel.Error as exc:
        copy = folder.with_name(folder.name + ".read")
        try:
            plyvel.repair_db(str(copy))
            db = plyvel.DB(str(copy))
            left = sum(not k.startswith(b"\x01") for k, _ in db)
            db.close()
        except plyvel.Error:
            left = 0
        return f"{left}（库里还有坏块：{exc}）"


def commits(value: bytes) -> int:
    m = re.match(rb"c=(-?\d+)", value)
    return int(m.group(1)) if m else 0


def compare_userdb(old, new) -> list[str]:
    """一条都不许少，次数不许变小。"""
    lost = []
    for key, value in old.items():
        now = new.get(key)
        if now is None:
            lost.append(f"没了：{key.decode(errors='replace')} {value.decode(errors='replace')}")
        elif abs(commits(now)) < abs(commits(value)):
            lost.append(f"次数少了：{key.decode(errors='replace')} {value.decode()} → {now.decode()}")
    return lost


def flipped_switches(source: str) -> dict[str, bool]:
    """设置源码里每个 getBoolean(键, 默认值) 的相反值；默认值不是写死的 true、false 的跳过。"""
    constants = dict(re.findall(r'const val (\w+)\s*=\s*"([^"]+)"', source))
    result = {}
    for key, default in re.findall(r'getBoolean\(\s*("[^"$]+"|\w+)\s*,\s*(true|false)\s*\)', source):
        name = key.strip('"') if key.startswith('"') else constants.get(key)
        if name:
            result[name] = default == "false"
    return result


def flip(xml: str, flips: dict[str, bool]) -> str:
    """在设置文件原文上改，别的内容一个字节不动。"""
    for name in flips:
        xml = re.sub(rf'\s*<boolean name="{re.escape(name)}" value="\w+" />', "", xml)
    added = "".join(f'    <boolean name="{name}" value="{str(value).lower()}" />\n' for name, value in flips.items())
    if xml.rstrip().endswith("<map />"):
        return xml.replace("<map />", f"<map>\n{added}</map>")
    return re.sub(r"\s*</map>\s*$", f"\n{added}</map>\n", xml)


class Check(p0_gate.EmulatorGate):
    def __init__(self, serial: str, old: Path, new: Path, old_ref: str, adb: str):
        super().__init__(ROOT, serial, [], adb=adb)
        self.old, self.new, self.old_ref = old, new, old_ref
        self.notes: list[str] = []
        self.first_choice: dict[str, str] = {}

    # -- 设备 ---------------------------------------------------------------
    def adb_run(self, *args, timeout=300, check=True) -> str:
        return self.r.run([self.adb, "-s", self.serial, *args], timeout=timeout, check=check).stdout

    def note(self, text: str) -> None:
        self.notes.append(text)
        self.log("    " + text)

    def root_shell(self) -> None:
        self.adb_run("root")
        self.adb_run("wait-for-device")
        if "uid=0" not in self.sh("id"):
            raise GateError("模拟器没有 root，读不到个人数据")

    def stop(self) -> None:
        self.sh("am", "force-stop", PACKAGE)
        time.sleep(1)

    def start(self) -> None:
        ime = self.find_ime()
        self.sh("ime", "enable", ime)
        self.sh("am", "start", "-W", "-n", f"{PACKAGE}/com.kingzcheung.xime.MainActivity", timeout=90)
        self.sh("ime", "set", ime)
        time.sleep(2)

    def focus(self) -> None:
        field = self.open_field()
        self.sh("input", "tap", str(field[0]), str(field[1]))
        if not self.wait_keyboard_shown(20):
            raise GateError("点输入框，键盘没弹出来")

    def ready(self) -> None:
        """等到能打出「你好」，再打一遍还是「你好」（type_nihao 里有上限）。"""
        self.focus()
        typed = self.type_nihao()
        if "你好" not in typed:
            raise GateError(f"打 nihao 出来的是「{typed}」")
        self.clear_field(typed)

    def keys(self, text: str) -> None:
        for ch in text:
            self.sh("input", "keyevent", "KEYCODE_" + ("SPACE" if ch == " " else ch.upper()))
            time.sleep(0.12)

    def commit(self, text: str, learn=False) -> str:
        """清空输入框，打 text，返回上屏的内容。learn：等引擎记住了再清空（见 LEARN_SETTLES）。"""
        self.clear_field(self.edit_text_value())
        self.keys(text)
        time.sleep(0.8)
        value = self.edit_text_value()
        if learn:
            time.sleep(LEARN_SETTLES)
        self.clear_field(value)
        return value.strip()

    def crashes(self, since: str) -> None:
        log = self.sh("logcat", "-d", "-T", since, "-b", "crash,main", timeout=60, check=False)
        bad = [line for line in log.splitlines() if PACKAGE in line and
               ("ANR in" in line or "Process: " + PACKAGE in line or "pid:" in line and ">>> " in line)]
        if bad:
            raise GateError("期间有崩溃或没有响应：\n" + "\n".join(bad[:8]))

    def now(self) -> str:
        return self.sh("date", "+%m-%d %H:%M:%S.000").strip()

    def pull(self, name: str) -> Path:
        """停下输入法，把个人数据拍一份到电脑上。"""
        self.stop()
        target = OUT / name
        shutil.rmtree(target, ignore_errors=True)
        target.mkdir(parents=True)
        self.sh(f"cd {DATA} && tar -cf /data/local/tmp/up.tar shared_prefs databases $(ls -d files/rime/*.userdb files/rime/*.custom.yaml)", timeout=300)
        self.adb_run("pull", "/data/local/tmp/up.tar", str(target / "up.tar"))
        with tarfile.open(target / "up.tar") as tar:
            tar.extractall(target, filter="data")
        (target / "up.tar").unlink()
        listing = self.sh(f"cd {DATA}/files && find . -type f -exec sha256sum {{}} +", timeout=300)
        (target / "files.txt").write_text(listing, encoding="utf-8")
        return target

    def push(self, local: Path, relative: str) -> None:
        owner = self.sh("stat", "-c", "%u:%g", DATA).strip()
        remote = f"{DATA}/{relative}"
        self.sh("rm", "-rf", "/data/local/tmp/up.in")
        self.adb_run("push", str(local), "/data/local/tmp/up.in")
        self.sh(f"rm -rf {remote} && mkdir -p $(dirname {remote}) && cp -r /data/local/tmp/up.in {remote} && "
                f"chown -R {owner} {remote} && chmod -R u+rwX {remote} && restorecon -RDF {remote}")

    # -- 1. 升级 -------------------------------------------------------------
    def seed(self, snap: Path) -> None:
        """一个用了很久的人会有的东西。"""
        import plyvel
        words = [w for w in (ROOT / "app/src/main/assets/glide_pinyin_words.txt").read_text(encoding="utf-8").split("\n")
                 if len(w) in (2, 3) and re.fullmatch(r"[\u4e00-\u9fff]+", w)][:4000]
        db = plyvel.DB(str(snap / "files/rime/rime_ice.userdb"))
        for i, word in enumerate(words):
            # 编码随便给一个合法的音节串：这里只查记录在不在，不查排序。
            code = " ".join(("ce", "shi", "ku")[: len(word)])
            db.put(f"{code} \t{word}".encode(), f"c={i % 9 + 1} d={1 + i % 5} t={i + 1}".encode())
        db.close()
        self.push(snap / "files/rime/rime_ice.userdb", "files/rime/rime_ice.userdb")
        clip = sqlite3.connect(snap / "databases/clipboard_history.db")
        now = int(time.time() * 1000)
        clip.executemany("INSERT INTO clipboard_entries (text, code, timestamp, isPinned, grouped) VALUES (?,?,?,?,?)",
                         [(f"升级前复制的第 {i} 条\n第二行 https://example.com/{i}", f"k{i}" if i % 50 == 0 else "",
                           now - i * 60000, i % 20 == 0, i % 33 == 0) for i in range(300)])
        clip.commit()
        clip.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        clip.close()
        self.push(snap / "databases/clipboard_history.db", "databases/clipboard_history.db")
        self.sh(f"rm -f {DATA}/databases/clipboard_history.db-wal {DATA}/databases/clipboard_history.db-shm")
        phrase = snap / "phrase.txt"
        self.sh(f"cat {DATA}/files/rime/custom_phrase.txt > /data/local/tmp/phrase.txt 2>/dev/null || true")
        self.adb_run("pull", "/data/local/tmp/phrase.txt", str(phrase), check=False)
        head = phrase.read_text(encoding="utf-8") if phrase.is_file() else ""
        head = head or "# Rime table\n# coding: utf-8\n#@/db_name\tcustom_phrase\n#@/db_type\ttabledb\n#\n"
        phrase.write_text(head.rstrip("\n") + f"\n{PHRASE[1]}\t{PHRASE[0]}\t1\n", encoding="utf-8")
        self.push(phrase, "files/rime/custom_phrase.txt")
        custom = snap / "custom.yaml"
        custom.write_text("# 我自己写的\npatch:\n  menu/page_size: 7\n", encoding="utf-8")
        self.push(custom, "files/rime/stroke.custom.yaml")
        self.adb_run("pull", f"{DATA}/files/rime/rime_ice.custom.yaml", str(custom), check=False)
        text = custom.read_text(encoding="utf-8")
        custom.write_text(re.sub(r"(?m)^patch:.*$", lambda m: m.group() + "\n  " + OWN_PATCH, text, count=1), encoding="utf-8")
        self.push(custom, "files/rime/rime_ice.custom.yaml")

    def upgrade(self) -> str:
        self.root_shell()
        self.adb_run("uninstall", PACKAGE, check=False)
        self.adb_run("install", str(self.old), timeout=600)
        self.start()
        self.ready()
        for code in LEARN:
            before = after = self.commit(code + " ")
            picks = 0
            while after == before and picks < LEARN_TIMES:
                self.commit(code + "2", learn=True)
                picks += 1
                after = self.commit(code + " ")
            self.commit((code + " ") * LEARN_TIMES, learn=True)  # 已经排第一，再直接上屏几次，成了习惯
            after = self.commit(code + " ")
            self.first_choice[code] = after
            self.note(f"旧版 {code}：原来第一「{before}」，选第二个 {picks} 次、再打 {LEARN_TIMES} 次后第一是「{after}」")
        self.sh("input", "keyevent", "KEYCODE_BACK")
        self.seed(self.pull("seed"))
        self.start()
        self.ready()
        phrase = self.commit(PHRASE[0] + " ")
        self.note(f"旧版 我的短语 {PHRASE[0]} → 「{phrase}」")
        before = self.pull("before")
        since = self.now()
        self.adb_run("install", "-r", str(self.new), timeout=600)
        self.start()
        self.ready()
        problems = []
        for code, want in self.first_choice.items():
            got = self.commit(code + " ")
            if got != want:
                problems.append(f"学过的词 {code}：升级前第一是「{want}」，升级后是「{got}」")
        got = self.commit(PHRASE[0] + " ")
        if got != phrase:
            problems.append(f"我的短语 {PHRASE[0]}：升级前「{phrase}」，升级后「{got}」")
        self.crashes(since)
        after = self.pull("after")
        problems += self.compare(before, after)
        if problems:
            raise GateError(f"升级后有 {len(problems)} 处不对：\n" + "\n".join(problems[:60]))
        return "个人数据都在"

    def compare(self, before: Path, after: Path) -> list[str]:
        old_prefs, new_prefs = read_prefs(before / "shared_prefs"), read_prefs(after / "shared_prefs")
        problems = compare_prefs(old_prefs, new_prefs)
        self.note(f"设置 {sum(map(len, old_prefs.values()))} 项（{len(old_prefs)} 个文件），变了 {len(problems)} 项")
        old_clip, new_clip = read_clipboard(before / "databases"), read_clipboard(after / "databases")
        lost = [f"剪贴板 {i}：{row} → {new_clip.get(i)}" for i, row in old_clip.items() if new_clip.get(i) != row]
        self.note(f"剪贴板 {len(old_clip)} 条，少了或变了 {len(lost)} 条")
        problems += lost
        for folder in sorted((before / "files/rime").glob("*.userdb")):
            old = read_userdb(folder)
            there = after / "files/rime" / folder.name
            lost = compare_userdb(old, read_userdb(there) if there.is_dir() else {})
            self.note(f"选词记录 {folder.name} {len(old)} 条，少了 {len(lost)} 条")
            problems += [f"{folder.name} {line}" for line in lost]
        def listing(folder):
            lines = (folder / "files.txt").read_text(encoding="utf-8").splitlines()
            return {line.split(maxsplit=1)[1].strip()[2:]: line.split()[0] for line in lines if line.strip()}
        old, new = listing(before), listing(after)
        mine = [p for p in old if personal(p)]
        for path in (p for p in mine if new.get(p) != old[p]):
            if path not in new or not path.endswith(".custom.yaml"):
                problems.append(f"文件 {path}：{'没了' if path not in new else '内容变了'}")
                continue
            # 方案补丁里有程序自己写的部分，换版本会更新；原来有、现在没有的行逐条列出来。
            was, now = ((folder / "files" / path).read_text(encoding="utf-8").splitlines() for folder in (before, after))
            gone = [line.strip() for line in was if line.strip() and not line.strip().startswith("#") and line not in now]
            self.note(f"{path} 改了：少了 {gone[:6]}，多了 {[line.strip() for line in now if line not in was][:6]}")
            if any(OWN_PATCH in line for line in gone):
                problems.append(f"文件 {path}：用户自己加的一行没了")
        rest = [p for p in old if not personal(p) and ".userdb/" not in p]
        self.note(f"用户自己的文件 {len(mine)} 个；其余 {len(rest)} 个里没了 {sum(p not in new for p in rest)} 个："
                  + "、".join([p for p in rest if p not in new][:15]))
        return problems

    # -- 2. 设置 -------------------------------------------------------------
    def settings(self) -> str:
        self.root_shell()
        source = self.git("show", f"{self.old_ref}:app/src/main/java/com/kingzcheung/xime/settings/SettingsPreferences.kt")
        flips = flipped_switches(source)
        self.adb_run("uninstall", PACKAGE, check=False)
        self.adb_run("install", str(self.old), timeout=600)
        self.start()
        self.ready()
        snap = self.pull("flip")
        file = snap / "shared_prefs/kime_settings.xml"
        file.write_text(flip(file.read_text(encoding="utf-8"), flips), encoding="utf-8")
        self.push(file, "shared_prefs/kime_settings.xml")
        self.start()
        time.sleep(20)
        before = read_prefs(self.pull("flip-before") / "shared_prefs")
        kept = sum(before["kime_settings"].get(k) == ("boolean", str(v).lower()) for k, v in flips.items())
        since = self.now()
        self.adb_run("install", "-r", str(self.new), timeout=600)
        self.start()
        time.sleep(40)
        self.crashes(since)
        problems = compare_prefs(before, read_prefs(self.pull("flip-after") / "shared_prefs"))
        if problems:
            raise GateError(f"拨过的设置升级后变了 {len(problems)} 项：\n" + "\n".join(problems[:60]))
        return f"{len(flips)} 个开关拨到反面（旧版自己跑过一遍后还留着 {kept} 个），升级后一项没变"

    # -- 3. 意外 -------------------------------------------------------------
    def still_types(self, what: str) -> None:
        self.ready()
        for code, want in self.first_choice.items():
            got = self.commit(code + " ")
            if got != want:
                self.note(f"{what}之后，学过的 {code} 第一是「{got}」，之前是「{want}」")

    def accidents(self) -> str:
        """接着升级完的那台（有个人数据）做。"""
        since = self.now()
        self.start()
        self.ready()
        for _ in range(3):
            self.keys("nih")
            self.sh(f"kill -9 $(pidof {PACKAGE})", check=False)
            time.sleep(3)
            self.ready()
        self.still_types("打到一半杀进程")
        self.sh("settings", "put", "system", "accelerometer_rotation", "0")
        for turn in ("1", "0"):
            self.keys("nih")
            self.sh("settings", "put", "system", "user_rotation", turn)
            time.sleep(3)
            self.ready()
        for _ in range(3):
            self.keys("nih")
            self.sh("input", "keyevent", "KEYCODE_HOME")
            time.sleep(1)
            self.ready()
        self.crashes(since)
        return "杀进程 3 次、转屏 2 次、切走 3 次，回来都能打"

    # (说明, 路径通配, 怎么坏)：half 只剩前一半，zero 后一半全是 0（长度写了、内容没落盘），empty 空文件
    DAMAGE = (
        ("设置文件只剩一半", "shared_prefs/kime_settings.xml", "half"),
        ("剪贴板库后一半没落盘", "databases/clipboard_history.db", "zero"),
        ("选词记录的 CURRENT 空了", "files/rime/rime_ice.userdb/CURRENT", "empty"),
        ("选词记录的清单只剩一半", "files/rime/rime_ice.userdb/MANIFEST-*", "half"),
        ("选词记录的数据文件后一半没落盘", "files/rime/rime_ice.userdb/*.ldb", "zero"),
        ("选词记录的日志只剩一半", "files/rime/rime_ice.userdb/*.log", "half"),
        ("我的短语只剩一半", "files/rime/custom_phrase.txt", "half"),
        ("编好的词库只剩一半", "files/rime/build/rime_ice.table.bin", "half"),
        ("编好的词库后一半没落盘", "files/rime/build/rime_ice.table.bin", "zero"),
        ("编好的音节表后一半没落盘", "files/rime/build/*.prism.bin", "zero"),
        ("编好的方案只剩一半", "files/rime/build/*.schema.yaml", "half"),
        ("编好的方案列表空了", "files/rime/build/default.yaml", "empty"),
    )

    def damaged(self) -> str:
        self.stop()
        self.sh(f"rm -rf /data/local/tmp/keep && cp -a {DATA} /data/local/tmp/keep", timeout=300)
        kept = self.pull("whole")
        whole = {p.name: count_userdb(p) for p in (kept / "files/rime").glob("*.userdb")}
        whole_clip = read_clipboard(kept / "databases")
        failed = []
        for index, (what, pattern, how) in enumerate(self.DAMAGE):
            self.stop()
            self.sh(f"for d in shared_prefs databases files; do rm -rf {DATA}/$d; cp -a /data/local/tmp/keep/$d {DATA}/$d; done; restorecon -RDF {DATA}",
                    timeout=300)
            hit = self.sh(f"cd {DATA} && ls {pattern}", check=False).split()
            for path in hit:
                size = int(self.sh("stat", "-c", "%s", f"{DATA}/{path}").strip())
                keep = 0 if how == "empty" else size // 2
                self.sh("truncate", "-s", str(keep), f"{DATA}/{path}")
                if how == "zero":
                    self.sh("truncate", "-s", str(size), f"{DATA}/{path}")
            if not hit:
                self.note(f"{what}：没有这个文件，跳过")
                continue
            since = self.now()
            try:
                self.start()
                self.still_types(what)
                self.crashes(since)
                snap = self.pull(f"damage-{index}")
                left = {p.name: count_userdb(p) for p in (snap / "files/rime").glob("*.userdb")}
                clip = None
                if "clipboard" in pattern:
                    left_clip = read_clipboard(snap / "databases")
                    clip = len(left_clip)
                    lost = clipboard_salvage_problem(whole_clip, left_clip)
                    if lost:
                        raise GateError(lost)
                self.note(f"{what}：能打字；选词记录 {left.get('rime_ice.userdb')}/{whole.get('rime_ice.userdb')} 条"
                          + (f"，剪贴板剩 {clip} 条，旁边留了 " + (self.sh(f"ls {DATA}/databases | grep kept", check=False).strip().replace(chr(10), "、") or "无")
                             if clip is not None else ""))
            except (GateError, subprocess.SubprocessError) as exc:
                failed.append(f"{what}：{str(exc)[:600]}")
                self.note("没过 " + failed[-1])
        self.stop()
        self.sh(f"for d in shared_prefs databases files; do rm -rf {DATA}/$d; cp -a /data/local/tmp/keep/$d {DATA}/$d; done; restorecon -RDF {DATA}", timeout=300)
        if failed:
            raise GateError(f"{len(failed)} 种写坏之后不能照常打字：\n" + "\n".join(failed))
        return f"{len(self.DAMAGE)} 种都能照常打字"

    @staticmethod
    def guarded(fn) -> str:
        """脚本自己出错也只算这一步没过，后面的照做：一次云端运行要四十分钟。"""
        try:
            return fn()
        except (GateError, subprocess.SubprocessError, OSError):
            raise
        except Exception as exc:
            raise GateError("检查脚本出错：" + "".join(traceback.format_exception(exc))[-1500:]) from exc

    def run_all(self) -> bool:
        self.require_device()
        OUT.mkdir(parents=True, exist_ok=True)
        for name, fn in (("upgrade", self.upgrade), ("accidents", self.accidents),
                         ("damaged", self.damaged), ("settings", self.settings)):
            self.step(name, lambda fn=fn: self.guarded(fn))
        passed = all(s["status"] == "passed" for s in self.steps.values())
        (OUT / "result.json").write_text(json.dumps(
            {"kind": "upgrade-check", "from": self.old_ref, "commit": self.git("rev-parse", "HEAD"), "passed": passed,
             "steps": self.steps, "notes": self.notes}, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
        return passed


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--serial", required=True)
    ap.add_argument("--old", required=True, type=Path)
    ap.add_argument("--new", required=True, type=Path)
    ap.add_argument("--old-ref", required=True, help="旧包是哪个标签编的")
    ap.add_argument("--adb", default=shutil.which("adb") or "adb")
    a = ap.parse_args(argv)
    try:
        passed = Check(a.serial, a.old.resolve(), a.new.resolve(), a.old_ref, a.adb).run_all()
    except GateError as exc:
        print(f"升级检查没跑完：{exc}", file=sys.stderr)
        return 2
    print("升级检查", "通过" if passed else "没过")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
