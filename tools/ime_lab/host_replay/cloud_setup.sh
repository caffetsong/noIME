#!/bin/bash
# 在普通 Linux（没有安卓 SDK、没有手机）上备好主机版引擎和部署好的用户目录：cloud_setup.sh 仓库 工作目录
# 第一次约 12 分钟。之后：python3 tools/ime_lab/seed_check.py 工作目录
# 要有 python3、java 17+（带编译器）、gradle、git、g++；要能连 github.com 和 pypi。工作目录放在仓库外面。
set -eu
repo=$(cd "$1" && pwd); mkdir -p "$2"; work=$(cd "$2" && pwd); cache=$work/hostcache
cd "$repo"
git submodule update --init --recursive --depth 1 >/dev/null

# onnxruntime 头文件（仓库忽略这个目录）：官方仓库同版本，只取这一个目录。
include=app/src/main/jni/onnxruntime/include
if [ ! -f "$include/onnxruntime_c_api.h" ]; then
  version=$(sed -n 's/.*"onnxruntime": "\([0-9.]*\)".*/\1/p' tools/ime_lab/host_replay/build_host.py | head -1)
  git clone -q --depth 1 --filter=blob:none --sparse -b "v$version" https://github.com/microsoft/onnxruntime "$work/ort"
  git -C "$work/ort" sparse-checkout set include/onnxruntime/core/session
  mkdir -p "$include"; cp "$work"/ort/include/onnxruntime/core/session/*.h "$include/"; rm -rf "$work/ort"
fi

# 引擎。第一次编会缺 boost 头文件，把下载好的各个库加进 CPATH 再编。
build() { python3 -I tools/ime_lab/host_replay/build_host.py --repo "$repo" --cache "$cache" > "$work/build.json" 2> "$work/build.err"; }
boost_path() { ls -d "$cache"/sources/*/boost/libs/*/include "$cache"/sources/*/boost/libs/numeric/*/include 2>/dev/null | tr '\n' ':'; }
build || CPATH=$(boost_path) build || { tail -20 "$work/build.err" >&2; exit 1; }

# 中文词库：雾凇的压缩包有的环境下不了，用 git 取同一个版本自己打包；校验和不同，只在临时副本里换掉。
chinese=$work/chinese; rm -rf "$chinese"; mkdir -p "$chinese/.gradle/chinese-data"
tasks=app/build-logic/tasks-chinese.gradle.kts
revision=$(sed -n 's/^val chineseRevision = "\(.*\)"/\1/p' $tasks); expected=$(sed -n 's/^val chineseArchiveSha = "\(.*\)"/\1/p' $tasks)
rm -rf "$work/ice"; git init -q "$work/ice"; git -C "$work/ice" fetch -q --depth 1 https://github.com/iDvel/rime-ice "$revision"
git -C "$work/ice" archive --format=zip --prefix="rime-ice-$revision/" -o "$chinese/.gradle/chinese-data/$revision.zip" FETCH_HEAD
rm -rf "$work/ice"
actual=$(sha256sum "$chinese/.gradle/chinese-data/$revision.zip" | cut -d' ' -f1)
ln -s "$repo/app/src" "$chinese/src"; ln -s "$repo/app/data" "$chinese/data"; cp -r "$repo/app/build-logic" "$chinese/build-logic"
sed -i "s/$expected/$actual/" "$chinese/build-logic/tasks-chinese.gradle.kts"
echo 'rootProject.name="chinese"' > "$chinese/settings.gradle.kts"
echo 'apply(from = "build-logic/tasks-chinese.gradle.kts")' > "$chinese/build.gradle.kts"
(cd "$chinese" && ${GRADLE:-gradle} -q --no-daemon prepareChineseDictionaries)

# 安装包内置的整句模型。
mkdir -p "$work/models"
# 重排模型要带词表 t9_rerank.vocab，缺了它引擎读不了重排模型，整句只靠词组模型（12-22 以前在云端量的数都是这样）。
for file in t9_ngram-model-v10d-p1e-08.c3.lm t9_rerank-dr5-pro.onnx t9_rerank-v1.vocab; do
  [ -s "$work/models/$file" ] || curl -fsSL --retry 5 -o "$work/models/$file" "https://github.com/Cyletix/CyIME/releases/download/models/$file"
done

# 用户目录（像 App 首次启动那样摆放）、回放程序，然后部署一次。
python3 -I - "$repo" "$chinese/build/generated/chinese-assets/rime_ice" "$work" <<'PY'
import json, re, shutil, sys
from pathlib import Path
repo, ice, work = map(Path, sys.argv[1:4])
user, assets = work / "tpl", repo / "app/src/main/assets"
shutil.rmtree(user, ignore_errors=True)
for source in (assets / "rime", ice, assets / "rime_chinese"):
    for path in sorted(source.rglob("*")):
        name = path.relative_to(source)
        if not path.is_file() or any(part.startswith(".") for part in name.parts): continue
        if source != assets / "rime" and (name.suffix == ".md" or name.name.startswith("LICENSE") or name.name.endswith(".custom.yaml")): continue
        (user / name).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, user / name)
(user / "t9_ngram.lm").symlink_to(work / "models/t9_ngram-model-v10d-p1e-08.c3.lm")
(user / "t9_rerank.onnx").symlink_to(work / "models/t9_rerank-dr5-pro.onnx")
(user / "t9_rerank.vocab").symlink_to(work / "models/t9_rerank-v1.vocab")
settings = (assets / "default.custom.yaml").read_text(encoding="utf-8")
schemas = "".join(f"    - schema: {name}\n" for name in ("rime_ice", "pinyin_14jian", "t9_pinyin"))
changed = re.sub(r"(?ms)^  schema_list:\s*\n.*?(?=^  [A-Za-z_]|\Z)", "  schema_list:\n" + schemas + "\n", settings)
assert changed != settings
(user / "default.custom.yaml").write_text(changed, encoding="utf-8")
engine = json.loads((work / "build.json").read_text(encoding="utf-8").strip().splitlines()[-1])["library_dir"]
ort = next((work / "hostcache/dependencies").glob("onnxruntime-*/onnxruntime/capi"))
(work / "paths.json").write_text(json.dumps({"engine": engine, "onnxruntime": str(ort)}), encoding="utf-8")
PY
mkdir -p "$work/classes"
"$cache/dependencies/javac" -d "$work/classes" tools/ime_lab/android_replay/RimeEngine.java \
  tools/ime_lab/host_replay/SeedReplay.java
libraries=$(python3 -c "import json; print(':'.join(json.load(open('$work/paths.json')).values()))")
LC_ALL=C.UTF-8 LD_LIBRARY_PATH="$libraries" java -Dfile.encoding=UTF-8 -cp "$work/classes" SeedReplay \
  "${libraries%%:*}" "$work/tpl" deploy > "$work/deploy.log" 2>&1 || { tail -20 "$work/deploy.log" >&2; exit 1; }
echo "备好了：$work"
