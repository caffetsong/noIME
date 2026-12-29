"""内置分类词库整表在线更新发布工具（Android + Windows 共用）。

把每个内置分类词库的整份基底表按各自版本号发布到公开仓库与魔搭，
让已安装的 Android 与 Windows 用户脱离安装包独立更新整份词库（不再受 word_updates.json 4096 条限制）。

用法（在 CyIME 仓库根目录，Python 用 uv）：
  uv run --no-project python scripts/dict/publish_builtin_dicts.py --windows-repo D:/GitHub/CyIME-Windows --local
  uv run --no-project python scripts/dict/publish_builtin_dicts.py --windows-repo D:/GitHub/CyIME-Windows --dry-run
  uv run --no-project --with modelscope python scripts/dict/publish_builtin_dicts.py --windows-repo D:/GitHub/CyIME-Windows

产物：
  store/dictionaries/index.json                         双端共用清单（format: cyime.builtin-dicts.v1）
  store/dictionaries/windows/cell_builtin_<id>.dict.yaml Windows 纯 CC-BY-4.0 词库（万象读音，无 GPL）
  store/dictionaries/windows/NOTICE.md                  万象拼音 CC-BY-4.0 署名声明
Android 端词库直接引用 app/src/main/assets/cell_dictionaries/cell_builtin_<id>.dict.yaml（不重复存副本），
发布时会同步上传到魔搭 Cyletix/cyime-model 相同路径。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CATALOG = ROOT / "app/src/main/java/com/kingzcheung/xime/settings/CellDictionaryCatalog.kt"
ASSETS = ROOT / "app/src/main/assets/cell_dictionaries"
STORE_DIR = ROOT / "store/dictionaries"
WIN_DIR = STORE_DIR / "windows"
INDEX_PATH = STORE_DIR / "index.json"
FORMAT = "cyime.builtin-dicts.v1"
REPO_ID = "Cyletix/cyime-model"
CATALOG_RE = re.compile(r'BuiltinCellDictionary\("builtin_([a-z0-9]+)",\s*"([^"]+)"')
VERSION_RE = re.compile(r'^version:\s*"?([0-9]+)"?\s*$', re.MULTILINE)
SYLLABLE_RE = re.compile(r"^[a-z]{1,8}$")
MAX_DICT_BYTES = 4 * 1024 * 1024
MAX_ENGLISH_BYTES = 256 * 1024
MAX_INDEX_BYTES = 256 * 1024

NOTICE_MD = """# 词库读音来源与许可声明（Windows 内置分类词库）

本目录下的 `cell_builtin_*.dict.yaml` 供 CyIME Windows 离线/在线更新使用，不含任何 GPL / LGPL / AGPL 内容：

- **词表与排序权重**：由 CyIME 作者（Cyletix）整理维护。
- **汉语拼音读音**：取自万象拼音词库（`amzxyz/rime_wanxiang`，许可 **CC-BY-4.0**），由 `CyIME-Windows/scripts/import-cell-dictionaries.py` 在移除原 Android 版 `rime-ice` 读音后按万象字词表重新注音生成；明日方舟少量游戏专有读音与异读由作者手写覆盖。
- 许可证全文见：https://creativecommons.org/licenses/by/4.0/
"""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_and_validate_dict(path: Path, dict_id: str) -> tuple[int, int]:
    """Validate Rime cell_builtin_<id>.dict.yaml and return (version, row_count)."""
    raw = path.read_bytes()
    if not (0 < len(raw) <= MAX_DICT_BYTES):
        sys.exit(f"{path}: 大小异常（{len(raw)} 字节）")
    text = raw.decode("utf-8")
    if f"\nname: cell_{dict_id}\n" not in text and not text.startswith(f"name: cell_{dict_id}\n"):
        sys.exit(f"{path}: 缺少 name: cell_{dict_id}")
    if "\n...\n" not in text:
        sys.exit(f"{path}: 缺少 Rime 表头分隔符 ...")
    header, body = text.split("\n...\n", 1)
    m = VERSION_RE.search(header)
    if not m or int(m.group(1)) <= 0:
        sys.exit(f"{path}: 缺少有效的正整数 version")
    version = int(m.group(1))
    rows = 0
    seen: set[tuple[str, str]] = set()
    for n, line in enumerate(body.splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        fields = line.split("\t")
        if len(fields) != 3:
            sys.exit(f"{path} 表体第 {n} 行：需要 3 列（词、拼音、权重）：{line}")
        word, code, weight = fields
        syls = code.split(" ")
        if not word or len(syls) != len(word) or not all(SYLLABLE_RE.match(s) for s in syls):
            sys.exit(f"{path} 表体第 {n} 行：拼音或字数不匹配：{line}")
        if not weight.isdigit() or int(weight) <= 0:
            sys.exit(f"{path} 表体第 {n} 行：权重无效：{line}")
        key = (word, code)
        if key in seen:
            sys.exit(f"{path} 表体第 {n} 行：重复词条 {key}")
        seen.add(key)
        rows += 1
    if rows == 0:
        sys.exit(f"{path}: 词表为空")
    return version, rows


def validate_english(path: Path) -> tuple[str, int]:
    raw = path.read_bytes()
    if not (0 < len(raw) <= MAX_ENGLISH_BYTES):
        sys.exit(f"{path}: 英文词表大小异常（{len(raw)} 字节）")
    text = raw.decode("utf-8")
    for n, line in enumerate(text.splitlines(), 1):
        if not line or any(ord(c) >= 128 or ord(c) < 32 for c in line):
            sys.exit(f"{path} 第 {n} 行：非 ASCII 或空行：{line!r}")
    return sha256_bytes(raw), len(raw)


def sync_windows_dicts(windows_repo: Path) -> None:
    """Regenerate CC-BY-4.0 (wanxiang) cell_builtin_*.dict.yaml into store/dictionaries/windows/."""
    importer = windows_repo / "scripts/import-cell-dictionaries.py"
    if not importer.is_file():
        sys.exit(f"找不到 {importer}")
    # Run importer into a temporary mirror of CyIME-Windows/data/rime/wanxiang so we don't dirty windows_repo
    # unless it's already in sync; or directly read windows_repo/data/rime/wanxiang using importer's logic.
    sys.path.insert(0, str(importer.parent))
    import importlib.util

    spec = importlib.util.spec_from_file_location("import_cell_dictionaries", importer)
    mod = importlib.util.module_from_spec(spec)
    assert spec and spec.loader
    spec.loader.exec_module(mod)

    data_dir = windows_repo / "data/rime"
    catalog = CATALOG.read_text(encoding="utf-8")
    ids = CATALOG_RE.findall(catalog)
    table = mod.readings(data_dir)
    fixes, alternates = mod.author_readings(ROOT)
    chars = mod.char_readings(data_dir)

    WIN_DIR.mkdir(parents=True, exist_ok=True)
    for short_id, name in ids:
        source = ASSETS / f"cell_builtin_{short_id}.dict.yaml"
        if not source.is_file():
            continue
        lines = source.read_text(encoding="utf-8").splitlines()
        end = lines.index("...")
        head = [
            l.replace("读音取自 rime-ice。", "读音取自万象拼音（CC-BY-4.0）。")
            .replace("读音按 rime-ice 校对。", "读音取自万象拼音（CC-BY-4.0）。")
            for l in lines[: end + 1]
        ]
        head.insert(0, "# Generated by scripts/dict/publish_builtin_dicts.py (CC-BY-4.0 wanxiang readings); do not edit.")
        rows, kept, dropped = {}, [], 0
        words = [
            (f[0], f[1] if len(f) > 1 else "", f[2] if len(f) > 2 else str(mod.UPDATE_WEIGHT))
            for f in mod.body(source)
            if f[0]
        ]
        for text, given, weight in words:
            codes = [mod.read(text, table)]
            if short_id == "arknights":
                codes = [fixes.get(text, codes[0])]
                if text in alternates:
                    syllables = given.split()
                    if len(syllables) == len(text) and all(s in chars.get(c, ()) for s, c in zip(syllables, text)):
                        codes = [given]
            if codes[0] is None:
                dropped += 1
                continue
            for code in codes:
                if (text, code) not in rows:
                    rows[(text, code)] = weight
                    kept.append(f"{text}\t{code}\t{weight}")
        out = WIN_DIR / f"cell_builtin_{short_id}.dict.yaml"
        out.write_text("\n".join(head + kept) + "\n", encoding="utf-8", newline="\n")
    (WIN_DIR / "NOTICE.md").write_text(NOTICE_MD, encoding="utf-8", newline="\n")


def build_index() -> tuple[bytes, dict, list[str]]:
    catalog = CATALOG.read_text(encoding="utf-8")
    ids = CATALOG_RE.findall(catalog)
    if not ids:
        sys.exit("CellDictionaryCatalog.kt 里找不到内置词库")
    dictionaries = {}
    upload_rel_paths = ["store/dictionaries/index.json", "store/dictionaries/windows/NOTICE.md"]
    for short_id, name in ids:
        dict_id = f"builtin_{short_id}"
        and_path = ASSETS / f"cell_{dict_id}.dict.yaml"
        win_path = WIN_DIR / f"cell_{dict_id}.dict.yaml"
        if not and_path.is_file():
            sys.exit(f"缺少 Android 词库：{and_path}")
        if not win_path.is_file():
            sys.exit(f"缺少 Windows 词库：{win_path}（请传 --windows-repo 生成）")
        and_ver, and_count = parse_and_validate_dict(and_path, dict_id)
        win_ver, win_count = parse_and_validate_dict(win_path, dict_id)
        if and_ver != win_ver:
            sys.exit(f"{dict_id}: Android 版本 {and_ver} 与 Windows 版本 {win_ver} 不一致")
        and_rel = and_path.relative_to(ROOT).as_posix()
        win_rel = win_path.relative_to(ROOT).as_posix()
        and_bytes = and_path.read_bytes()
        win_bytes = win_path.read_bytes()
        and_entry: dict = {
            "path": and_rel,
            "sha256": sha256_bytes(and_bytes),
            "bytes": len(and_bytes),
        }
        upload_rel_paths.extend([and_rel, win_rel])
        en_path = ASSETS / f"cell_{dict_id}.en.txt"
        if en_path.is_file():
            en_sha, en_len = validate_english(en_path)
            en_rel = en_path.relative_to(ROOT).as_posix()
            and_entry["englishPath"] = en_rel
            and_entry["englishSha256"] = en_sha
            and_entry["englishBytes"] = en_len
            upload_rel_paths.append(en_rel)
        dictionaries[dict_id] = {
            "version": and_ver,
            "name": name,
            "count": and_count,
            "android": and_entry,
            "windows": {
                "path": win_rel,
                "sha256": sha256_bytes(win_bytes),
                "bytes": len(win_bytes),
                "count": win_count,
            },
        }
    payload = {"format": FORMAT, "dictionaries": dictionaries}
    data = (json.dumps(payload, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    if len(data) > MAX_INDEX_BYTES:
        sys.exit(f"index.json 超过上限：{len(data)} > {MAX_INDEX_BYTES}")
    return data, payload, sorted(set(upload_rel_paths))


def upload_modelscope(rel_paths: list[str], message: str) -> None:
    token = os.environ.get("MODELSCOPE_API_TOKEN", "").strip()
    if not token:
        sys.exit("缺少环境变量 MODELSCOPE_API_TOKEN")
    from modelscope.hub.api import HubApi

    api = HubApi()
    api.login(token)
    with tempfile.TemporaryDirectory() as tmp:
        tmp_root = Path(tmp)
        for rel in rel_paths:
            src = ROOT / rel
            dst = tmp_root / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            dst.write_bytes(src.read_bytes())
        api.upload_folder(
            repo_id=REPO_ID,
            folder_path=tmp,
            path_in_repo="",
            commit_message=message,
            repo_type="model",
        )


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--windows-repo", type=Path, help="CyIME-Windows 仓库路径，用于生成纯 CC-BY-4.0 Windows 词库")
    ap.add_argument("--dry-run", action="store_true", help="只检查并输出摘要，不写 index.json、不上传")
    ap.add_argument("--local", action="store_true", help="只写本地文件，不上传魔搭/GitHub")
    ap.add_argument("--upload-modelscope", action="store_true", help="上传清单和全部内置词库到魔搭")
    args = ap.parse_args()
    if args.windows_repo:
        sync_windows_dicts(args.windows_repo)
    data, payload, rel_paths = build_index()
    print(f"内置词库 {len(payload['dictionaries'])} 个，index.json {len(data):,} 字节，关联文件 {len(rel_paths)} 个：")
    for did, info in payload["dictionaries"].items():
        en = f" +en({info['android']['englishBytes']}B)" if "englishPath" in info["android"] else ""
        print(f"  {did:22s} v{info['version']}  android={info['count']:5d} ({info['android']['bytes']:6d}B{en})  windows={info['windows']['count']:5d} ({info['windows']['bytes']:6d}B)")
    if args.dry_run:
        print("--dry-run：未写入 index.json。")
        return
    INDEX_PATH.parent.mkdir(parents=True, exist_ok=True)
    INDEX_PATH.write_bytes(data)
    print(f"已写入 {INDEX_PATH.relative_to(ROOT).as_posix()}")
    if args.upload_modelscope and not args.local:
        upload_modelscope(rel_paths, "sync builtin dictionaries index and tables")
        print("已上传至魔搭 Cyletix/cyime-model")


if __name__ == "__main__":
    main()
