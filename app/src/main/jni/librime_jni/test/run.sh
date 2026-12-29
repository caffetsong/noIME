#!/bin/sh
# 编译并运行引擎小测试：sh app/src/main/jni/librime_jni/test/run.sh [编译目录]
# Ubuntu 要装：cmake ninja-build g++ pkg-config libboost-dev libboost-regex-dev libleveldb-dev libyaml-cpp-dev libmarisa-dev libopencc-dev
# librime 子模块先复制一份再打补丁，不动仓库里的那份（Gradle 打过补丁的也认）。
set -eu
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../../../../.." && pwd)
build=${1:-$root/app/build/rime-jni-tests}
[ -f "$root/app/src/main/jni/librime/src/rime_api.cc" ] && [ -f "$root/app/src/main/jni/librime-octagram/src/gram_db.h" ] || { echo "先拉子模块：git submodule update --init app/src/main/jni/librime app/src/main/jni/librime-octagram" >&2; exit 1; }
# 安卓编译时 CMake 用的是另一份，两份必须一样，不然小测试过了、安装包编不出来。
cmp "$root/patches/cyime-librime.patch" "$root/app/src/main/jni/cmake/RimeDictionary.patch" >&2 || { echo "两份 librime 补丁不一样" >&2; exit 1; }
rm -rf "$build/librime"; mkdir -p "$build/librime"
(cd "$root/app/src/main/jni/librime" && tar --exclude=.git -cf - src include) | tar -xf - -C "$build/librime"
cd "$build/librime"
git init -q .   # 单独当一个仓库，git apply 才按这里的路径找文件
if git apply --check --include='src/*' "$root/patches/cyime-librime.patch" 2>/dev/null; then
  git apply --include='src/*' "$root/patches/cyime-librime.patch"
elif ! git apply -R --check --include='src/*' "$root/patches/cyime-librime.patch"; then
  echo "patches/cyime-librime.patch 打不上" >&2; exit 1
fi
# 语法模型那一层（librime-octagram）同样复制一份再打补丁。
rm -rf "$build/octagram"; mkdir -p "$build/octagram"
(cd "$root/app/src/main/jni/librime-octagram" && tar --exclude=.git -cf - src) | tar -xf - -C "$build/octagram"
cd "$build/octagram"
git init -q .
if git apply --check "$root/app/src/main/jni/cmake/OctagramT9.patch" 2>/dev/null; then
  git apply "$root/app/src/main/jni/cmake/OctagramT9.patch"
elif ! git apply -R --check "$root/app/src/main/jni/cmake/OctagramT9.patch"; then
  echo "OctagramT9.patch 打不上" >&2; exit 1
fi
cmake -S "$here" -B "$build/out" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCYIME_LIBRIME="$build/librime" -DCYIME_OCTAGRAM="$build/octagram" >/dev/null
cmake --build "$build/out" --parallel "${JOBS:-4}"
ctest --test-dir "$build/out" --output-on-failure
