"""把扩展商店和模型文件同步到魔搭仓库 Cyletix/cyime-model，给国内用户一条能下的线路。

在电脑上运行（Python 3.10+）。只需要一次准备：
  py -3 -m pip install -U modelscope
  在 https://modelscope.cn/my/myaccesstoken 新建访问令牌，存成用户环境变量 MODELSCOPE_API_TOKEN

用法（在仓库根目录）：
  py -3 -B scripts\\store\\sync_modelscope.py store            # 商店目录 store/ → 魔搭 store/
  py -3 -B scripts\\store\\sync_modelscope.py mirror           # 商店里引用的 GitHub 文件 → 魔搭 store/mirror/<主机>/<路径>
  py -3 -B scripts\\store\\sync_modelscope.py models <文件>...  # 模型文件（Release models 里的同名文件）→ 魔搭 models/<分类>/
      上传名和本地文件名不同时写成 本地路径=上传名，例如 ch_PP-OCRv5_det_mobile.onnx=ocr-ppocr-v5-det-mobile.onnx
  py -3 -B scripts\\store\\sync_modelscope.py app [版本]        # 已公开的 GitHub Release 安装包 → 魔搭 app/<版本>/，再写 app/releases.json
      版本默认取 app/build.gradle.kts；优先用本机 app/build/outputs 里哈希相同的包，没有再从 GitHub 下载。打包器发布后自动运行。
  py -3 -B scripts\\store\\sync_modelscope.py check            # 逐个下载魔搭上的副本，核对 sha256
  加 --dry-run 只列出要传的文件，不上传。

规则和 App 一样（StoreMirrors.kt）：只有写了 sha256 的文件才转存，App 下载后照样校验。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import sys
import tempfile
import urllib.request
from pathlib import Path

REPO_ID = "Cyletix/cyime-model"
RESOLVE = f"https://www.modelscope.cn/models/{REPO_ID}/resolve/master/"
ROOT = Path(__file__).resolve().parents[2]
STORE = ROOT / "store"
CURATED = ROOT / "app/src/main/java/com/kingzcheung/xime/settings/CuratedRimeSchemes.kt"
CATALOG = ROOT / "app/src/main/java/com/kingzcheung/xime/model/BuiltinModelCatalog.kt"
CATALOG_FILES = [
    CATALOG,
    ROOT / "app/src/main/java/com/kingzcheung/xime/model/CandidateModelCatalog.kt",
    ROOT / "app/src/main/java/com/kingzcheung/xime/speech/SpeechModelCatalog.kt",
]
MIRROR_HOSTS = {"raw.githubusercontent.com", "github.com"}
GITHUB_REPO = "Cyletix/CyIME"
# 与 AppUpdateCatalog.MODELSCOPE_PAGE / apkName 相同。
MODELSCOPE_PAGE = f"https://www.modelscope.cn/models/{REPO_ID}/files"
APP_MANIFEST = "app/releases.json"
APK_NAME = re.compile(r"^CyIME-\d+(?:\.\d+)*(-full)?-(.+)\.apk$")
ANDROID_TAG = re.compile(r"^v?(\d+\.\d+\.\d+)$")
SHA = re.compile(r"[0-9a-fA-F]{64}")


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def mirror_path(url: str) -> str | None:
    """与 StoreMirrors.mirrorPath 相同：主机名 + 原路径。"""
    if not url.startswith("https://"):
        return None
    rest = url[len("https://"):]
    host, _, path = rest.partition("/")
    path = path.split("?")[0].split("#")[0]
    if host not in MIRROR_HOSTS or not path or ".." in path:
        return None
    return f"{host}/{path}"


def external_files() -> list[tuple[str, str]]:
    """商店方案/插件目录和内置方案目录里写了 sha256 的 GitHub 文件：(地址, sha256)。"""
    found: dict[str, str] = {}
    for index in (STORE / "rimes/index.yaml", STORE / "plugins/index.yaml"):
        if not index.is_file():
            continue
        text = index.read_text(encoding="utf-8")
        for m in re.finditer(r'url:\s*"?([^"\s]+)"?\s*\n\s*sha256:\s*"?([0-9a-fA-F]{64})', text):
            found[m.group(1)] = m.group(2).lower()
    text = CURATED.read_text(encoding="utf-8")
    consts = {m.group(1): m.group(2).lower()
              for m in re.finditer(r'const\s+val\s+([A-Z0-9_]+)\s*=\s*"([0-9a-fA-F]{64})"', text)}
    for m in re.finditer(r'url\s*=\s*"([^"]+)",\s*\n\s*sha256\s*=\s*(?:"([0-9a-fA-F]{64})"|([A-Z0-9_]+))', text):
        digest = (m.group(2) or consts.get(m.group(3) or "", "")).lower()
        if SHA.fullmatch(digest):
            found[m.group(1)] = digest
    own = ("https://raw.githubusercontent.com/Cyletix/CyIME/main/store/",)
    return [(u, s) for u, s in sorted(found.items()) if mirror_path(u) and not u.startswith(own)]


def catalog_hash(name: str) -> str | None:
    """模型目录里登记过的 Release 文件名 → sha256（防止传错文件）。
    按每个 ModelFile( 到下一个 ModelFile( 之间找：参数可以分好几行写，Release 上的名字也可以只出现在备用地址里。"""
    text = "\n".join(p.read_text(encoding="utf-8") for p in CATALOG_FILES if p.is_file())
    # 压缩包（按需下载的原生库）登记在 ModelVersion 里：archiveUrl = RELEASE + "<名字>", sha256 = "<哈希>"。
    archive = re.search(re.escape(name) + r'",\s*sha256\s*=\s*"([0-9a-fA-F]{64})"', text)
    if archive:
        return archive.group(1).lower()
    starts = [m.start() for m in re.finditer(r"ModelFile\(", text)]
    for i, start in enumerate(starts):
        chunk = text[start:starts[i + 1] if i + 1 < len(starts) else len(text)]
        if f'{name}"' in chunk or f"/{name}" in chunk:
            m = SHA.search(chunk)
            if m:
                return m.group(0).lower()
    return None


def download(url: str, target: Path) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    req = urllib.request.Request(url, headers={"User-Agent": "cyime-store-sync"})
    with urllib.request.urlopen(req, timeout=600) as src, open(target, "wb") as dst:
        shutil.copyfileobj(src, dst)


def fetch_json(url: str, headers: dict | None = None):
    req = urllib.request.Request(url, headers={"User-Agent": "cyime-store-sync", **(headers or {})})
    with urllib.request.urlopen(req, timeout=60) as src:
        return json.load(src)


def version_key(text: str) -> tuple[int, ...]:
    m = ANDROID_TAG.match(text)
    return tuple(int(x) for x in m.group(1).split(".")) if m else ()


def app_version() -> str:
    m = re.search(r'versionName\s*=\s*"([^"]+)"', (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8-sig"))
    if not m:
        sys.exit("app/build.gradle.kts 里找不到 versionName")
    return m.group(1)


def release_apks(release: dict) -> list[dict]:
    """Release 里 App 会挑的安装包（不含 debug）；每个都必须有 GitHub 给的 sha256。"""
    apks = []
    for asset in release.get("assets", []):
        name = asset.get("name", "")
        if not APK_NAME.match(name) or "-debug-" in name:
            continue
        digest = asset.get("digest") or ""
        if not digest.startswith("sha256:"):
            sys.exit(f"GitHub 没给 {name} 的 sha256，停止")
        apks.append({"name": name, "size": int(asset["size"]), "sha256": digest[len("sha256:"):].lower(),
                     "github": asset["browser_download_url"]})
    return apks


def earlier_notes(tag: str, limit: int = 10) -> list[dict]:
    """这一版之前几个正式版的发布说明。App 更新前先给用户看这一版和中间跳过的几版改了什么，
    国内用户只连得上魔搭，说明也得放进清单。取不到时只写这一版。"""
    try:
        releases = fetch_json(f"https://api.github.com/repos/{GITHUB_REPO}/releases?per_page=30",
                              {"Accept": "application/vnd.github+json"})
    except Exception as e:  # noqa: BLE001
        print("取不到之前各版的说明，清单里只写这一版：", e)
        return []
    older = [r for r in releases if isinstance(r, dict) and not r.get("draft") and not r.get("prerelease")
             and version_key(r.get("tag_name", "")) and version_key(r["tag_name"]) < version_key(tag)
             and (r.get("body") or "").strip()]
    older.sort(key=lambda r: version_key(r["tag_name"]), reverse=True)
    return older[:limit]


def app_manifest(release: dict, apks: list[dict], earlier: list[dict] | None = None) -> list[dict]:
    """格式和 GitHub 发布列表相同，App 用同一个解析器。安装包只放这一版；
    之前几版只带说明（body）不带安装包，App 照样挑版本号最大的这一版。"""
    tag = release["tag_name"]
    entries = [{
        "tag_name": tag, "name": release.get("name") or f"CyIME {tag}", "draft": False, "prerelease": False,
        "published_at": release.get("published_at"), "html_url": MODELSCOPE_PAGE,
        "github_url": release.get("html_url"), "body": release.get("body") or "",
        "assets": [{"name": a["name"], "size": a["size"], "digest": "sha256:" + a["sha256"],
                    "browser_download_url": f"{RESOLVE}app/{tag}/{a['name']}"} for a in apks],
    }]
    for r in earlier or []:
        entries.append({
            "tag_name": r["tag_name"], "name": r.get("name") or f"CyIME {r['tag_name']}", "draft": False,
            "prerelease": False, "published_at": r.get("published_at"), "html_url": MODELSCOPE_PAGE,
            "github_url": r.get("html_url"), "body": r["body"], "assets": [],
        })
    return entries


def local_apk(name: str, digest: str) -> Path | None:
    for path in sorted((ROOT / "app/build/outputs/apk").rglob(name)):
        if path.is_file() and sha256(path) == digest:
            return path
    return None


def place(src: Path, target: Path) -> None:
    """暂存目录和构建输出在同一个盘时用硬链接，不多占空间（只读，不改原文件）。"""
    target.parent.mkdir(parents=True, exist_ok=True)
    try:
        os.link(src, target)
    except OSError:
        shutil.copy2(src, target)


def upload(staging: Path, message: str, dry_run: bool) -> None:
    files = [p for p in staging.rglob("*") if p.is_file()]
    for p in files:
        print("  ", p.relative_to(staging).as_posix(), f"{p.stat().st_size:,} B")
    if dry_run:
        print(f"--dry-run：{len(files)} 个文件未上传")
        return
    token = os.environ.get("MODELSCOPE_API_TOKEN", "").strip()
    if not token:
        sys.exit("缺少环境变量 MODELSCOPE_API_TOKEN（魔搭 → 账号设置 → 访问令牌）")
    from modelscope.hub.api import HubApi
    api = HubApi()
    api.login(token)
    api.upload_folder(repo_id=REPO_ID, folder_path=str(staging), path_in_repo="",
                      commit_message=message, repo_type="model")
    print(f"已上传 {len(files)} 个文件到 {REPO_ID}")


def cmd_store(args) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        staging = Path(tmp)
        shutil.copytree(STORE, staging / "store")
        upload(staging, "sync store/ from CyIME main", args.dry_run)


def cmd_mirror(args) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        staging = Path(tmp)
        for url, digest in external_files():
            target = staging / "store/mirror" / mirror_path(url)
            download(url, target)
            actual = sha256(target)
            if actual != digest:
                sys.exit(f"sha256 不一致，停止：{url}\n  目录 {digest}\n  实际 {actual}")
            print("ok", url)
        upload(staging, "mirror store files from GitHub", args.dry_run)


def model_subpath(name: str) -> str:
    """按文件名前缀映射到魔搭 models/<分类>/<文件名>。"""
    if "/" in name:
        return name if name.startswith("models/") else f"models/{name}"
    if name.startswith(("t9_ngram", "t9_rerank", "t9_second", "sentence-model")):
        return f"models/sentence/{name}"
    if name.startswith(("sensevoice-", "paraformer-", "zipformer-", "sherpa-onnx-", "3dspeaker_", "whisper-", "qwen3-asr-", "silero_vad", "speech-engine-")):
        return f"models/speech/{name}"
    if name.startswith(("ochwpro-", "cyink-zh-", "handwriting-", "japanese-handwriting-", "formula-handwriting-")):
        return f"models/handwriting/{name}"
    if name.startswith("ocr-"):
        return f"models/ocr/{name}"
    if name.startswith(("translate-", "libcytranslate-")):
        return f"models/translate/{name}"
    if name.startswith(("cyime-words-", "cyime_gloss-", "japanese-dictionary-", "japanese-engine-", "azookey-", "libCyAzooKey-")):
        return f"models/words/{name}"
    sys.exit(f"无法按前缀识别模型分类：{name}")


def cmd_models(args) -> None:
    with tempfile.TemporaryDirectory() as tmp:
        staging = Path(tmp)
        for arg in args.files:
            local, _, remote = arg.partition("=")
            src = Path(local)
            name = remote or src.name
            base = Path(name).name
            expected = catalog_hash(base)
            if expected is None:
                sys.exit(f"模型目录里没有登记 {base}，先改 BuiltinModelCatalog.kt 或 CandidateModelCatalog.kt")
            if sha256(src) != expected:
                sys.exit(f"sha256 和模型目录不一致：{src}")
            rel = model_subpath(name)
            dst = staging / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(src, dst)
            print("ok", rel)
        upload(staging, "add model files", args.dry_run)


def cmd_app(args) -> None:
    tag = args.version or app_version()
    if not version_key(tag):
        sys.exit(f"不是 Android 版本号：{tag}")
    release = fetch_json(f"https://api.github.com/repos/{GITHUB_REPO}/releases/tags/{tag}",
                         {"Accept": "application/vnd.github+json"})
    if release.get("draft") or release.get("prerelease"):
        sys.exit(f"GitHub 上的 {tag} 还是草稿或预发布，公开后再传魔搭")
    apks = release_apks(release)
    if not apks:
        sys.exit(f"GitHub Release {tag} 里没有安装包")
    try:
        current = fetch_json(RESOLVE + APP_MANIFEST)
        newest = max((r.get("tag_name", "") for r in current if isinstance(r, dict)), key=version_key, default="")
    except Exception:  # noqa: BLE001  还没有清单或暂时下不了：照常上传
        newest = ""
    if version_key(newest) > version_key(tag) and not args.force:
        sys.exit(f"魔搭上已经是更新的 {newest}，不会退回 {tag}（确实要退回加 --force）")
    work = ROOT / "app/build"
    work.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="modelscope-app-", dir=work) as tmp:
        staging = Path(tmp) / "apks"
        for apk in apks:
            target = staging / "app" / tag / apk["name"]
            src = local_apk(apk["name"], apk["sha256"])
            if src:
                place(src, target)
                print("本机", src)
            elif args.dry_run:
                print("要从 GitHub 下载", apk["github"])
                continue
            else:
                download(apk["github"], target)
                print("GitHub", apk["github"])
            if not args.dry_run and (target.stat().st_size != apk["size"] or sha256(target) != apk["sha256"]):
                sys.exit(f"{apk['name']} 和 GitHub Release 不一致，停止")
        upload(staging, f"CyIME {tag} 安装包", args.dry_run)
        # 安装包传完再写清单，App 不会先看到新版本却下不到文件。
        meta = Path(tmp) / "manifest"
        (meta / "app").mkdir(parents=True)
        (meta / APP_MANIFEST).write_text(json.dumps(app_manifest(release, apks, earlier_notes(tag)), ensure_ascii=False, indent=1) + "\n",
                                         encoding="utf-8")
        upload(meta, f"CyIME {tag} 版本清单", args.dry_run)
    if not args.dry_run:
        print(f"国内下载页：{MODELSCOPE_PAGE}（app/{tag}/）")


def active_catalog_expectations() -> tuple[dict[str, str], dict[str, str]]:
    """从模型目录源码提取所有未停用（retired != true）的 GitHub Release `models` 文件与魔搭 models/<分类>/ 文件及预期 sha256。"""
    gh_rel = f"https://github.com/{GITHUB_REPO}/releases/download/models/"
    gh_expected: dict[str, str] = {}
    ms_expected: dict[str, str] = {}
    for path in CATALOG_FILES:
        if not path.is_file():
            continue
        text = path.read_text(encoding="utf-8")
        text = text.replace('RELEASE + "', f'"{gh_rel}')
        text = text.replace('DownloadMirrors.CYIME_MODELSCOPE + "', f'"{RESOLVE}')
        for hm in re.finditer(r"private\s+fun\s+(\w+)\(\)\s*=\s*(ModelFile\([^)]+\))", text, flags=re.S):
            text = text.replace(f"{hm.group(1)}()", hm.group(2))
        # 按 ModelVersion( 分段，跳过 retired = true 的历史兼容条目
        parts = [m.start() for m in re.finditer(r"ModelVersion\(", text)]
        for i, start in enumerate(parts):
            chunk = text[start:parts[i + 1] if i + 1 < len(parts) else len(text)]
            head = chunk.split("files =", 1)[0]
            if re.search(r"\bretired\s*=\s*true\b", head):
                continue
            arch_sha = re.search(r'sha256\s*=\s*"([0-9a-fA-F]{64})"', head)
            if arch_sha:
                digest = arch_sha.group(1).lower()
                for u in re.findall(r'"(https://[^"]+)"', head):
                    if u.startswith(gh_rel):
                        gh_expected[u[len(gh_rel):]] = digest
                    elif u.startswith(RESOLVE):
                        ms_expected[u[len(RESOLVE):]] = digest
            fstarts = [m.start() for m in re.finditer(r"ModelFile\(", chunk)]
            for j, fs in enumerate(fstarts):
                fchunk = chunk[fs:fstarts[j + 1] if j + 1 < len(fstarts) else len(chunk)]
                fsha = SHA.search(fchunk)
                if not fsha:
                    continue
                digest = fsha.group(0).lower()
                for u in re.findall(r'"(https://[^"]+)"', fchunk):
                    if u.startswith(gh_rel):
                        gh_expected[u[len(gh_rel):]] = digest
                    elif u.startswith(RESOLVE):
                        ms_expected[u[len(RESOLVE):]] = digest
    return gh_expected, ms_expected


def cmd_check(args) -> None:
    bad = 0
    pairs = [(RESOLVE + "store/mirror/" + mirror_path(u), s) for u, s in external_files()]
    for store_file in sorted(STORE.rglob("*")):
        if store_file.is_file():
            rel = store_file.relative_to(ROOT).as_posix()
            pairs.append((RESOLVE + rel, sha256(store_file)))
    word_updates = ROOT / "app/src/main/assets/cell_dictionaries/word_updates.json"
    if word_updates.is_file():
        rel = word_updates.relative_to(ROOT).as_posix()
        pairs.append((RESOLVE + rel, sha256(word_updates)))

    # 核对 GitHub Release `models` 与魔搭仓库文件树上的全部在用模型/补全词表（秒级校验存在性与 sha256）。
    gh_expected, ms_expected = active_catalog_expectations()
    try:
        gh_rel = fetch_json(f"https://api.github.com/repos/{GITHUB_REPO}/releases/tags/models",
                            {"Accept": "application/vnd.github+json"})
        gh_map = {a["name"]: (a.get("digest") or "")[7:].lower()
                  for a in gh_rel.get("assets", []) if (a.get("digest") or "").startswith("sha256:")}
        for name, digest in sorted(gh_expected.items()):
            ok = gh_map.get(name) == digest
            print("ok " if ok else "BAD", f"github-models:{name}")
            bad += 0 if ok else 1
    except Exception as e:  # noqa: BLE001
        print("BAD github-models release API:", e)
        bad += 1

    try:
        ms_tree = fetch_json(f"https://www.modelscope.cn/api/v1/models/{REPO_ID}/repo/files?Recursive=true")
        ms_map = {f["Path"]: (f.get("Sha256") or "").lower()
                  for f in ms_tree.get("Data", {}).get("Files", []) if f.get("Type") != "tree"}
        for rel, digest in sorted(ms_expected.items()):
            ok = ms_map.get(rel) == digest
            print("ok " if ok else "BAD", f"modelscope:{rel}")
            bad += 0 if ok else 1
    except Exception as e:  # noqa: BLE001
        print("BAD modelscope tree API:", e)
        bad += 1

    # 安装包很大，只看清单里的每个文件能不能开始下载；内容在上传前已核对过 sha256。
    try:
        for release in fetch_json(RESOLVE + APP_MANIFEST):
            for asset in release.get("assets", []):
                url = asset["browser_download_url"]
                try:
                    req = urllib.request.Request(url, headers={"User-Agent": "cyime-store-sync", "Range": "bytes=0-0"})
                    with urllib.request.urlopen(req, timeout=60) as src:
                        ok = src.status in (200, 206)
                except Exception as e:  # noqa: BLE001
                    print("下载失败", url, e)
                    ok = False
                print("ok " if ok else "BAD", url)
                bad += 0 if ok else 1
    except Exception as e:  # noqa: BLE001
        print("没有安装包清单", RESOLVE + APP_MANIFEST, e)
    with tempfile.TemporaryDirectory() as tmp:
        for url, digest in pairs:
            target = Path(tmp) / "f"
            try:
                download(url, target)
                ok = sha256(target) == digest
            except Exception as e:  # noqa: BLE001
                print("下载失败", url, e)
                ok = False
            print("ok " if ok else "BAD", url)
            bad += 0 if ok else 1
    sys.exit(1 if bad else 0)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--dry-run", action="store_true")
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("store").set_defaults(fn=cmd_store)
    sub.add_parser("mirror").set_defaults(fn=cmd_mirror)
    m = sub.add_parser("models")
    m.add_argument("files", nargs="+")
    m.set_defaults(fn=cmd_models)
    a = sub.add_parser("app")
    a.add_argument("version", nargs="?")
    a.add_argument("--force", action="store_true", help="魔搭上已有更新的版本时仍写这一版的清单")
    a.set_defaults(fn=cmd_app)
    sub.add_parser("check").set_defaults(fn=cmd_check)
    args = parser.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
