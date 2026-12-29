#!/bin/bash
# 给引擎装上内存检查器或线程检查器，随机打字：memory_check.sh address|thread 工作目录 [倍数，默认 1]
# 工作目录是 cloud_setup.sh 备好的那个（词库、模型、部署好的用户目录都从那里拿）。第一次要编约 10 分钟，之后各跑约 5 分钟。
#   address（ASan + UBSan）：用过期内存、越界、空容器取第一个——EveryCallProbe 把按键线程能调的都乱调一遍，RandomTypingProbe 打字选词；
#   thread（TSan）：两个线程同时碰同一份数据——off_lock_check 照 App 的样子，不拿引擎锁的调用和打字一起跑。
# 退出码 0 = 没有报告。报告原样留在 工作目录/memory-*.log。
set -eu
kind=$1; work=$(cd "$2" && pwd); times=${3:-1}
here=$(cd "$(dirname "$0")" && pwd); repo=$(cd "$here/../../.." && pwd); cache=$work/hostcache
CPATH=$(ls -d "$cache"/sources/*/boost/libs/*/include "$cache"/sources/*/boost/libs/numeric/*/include 2>/dev/null | tr '\n' ':')
export CPATH LC_ALL=C.UTF-8
python3 -I "$here/build_host.py" --repo "$repo" --cache "$cache" --sanitize "$kind" > "$work/$kind.json" 2> "$work/$kind.err" || { tail -20 "$work/$kind.err" >&2; exit 1; }
unset CPATH
library=$(python3 -c "import json; print(json.loads(open('$work/$kind.json').read().strip().splitlines()[-1])['library_dir'])")
user=$work/memory-user; bad=0
fresh() { rm -rf "$user"; cp -a "$work/tpl" "$user"; cp -L "$user/t9_rerank.onnx" "$user/t9_second.onnx"; }  # 随便一个当第二个模型，走得到那些代码就行
# marisa 从映射的文件里按 8 字节读，没对齐；x86 和 arm64 都认，上游一直这样。
reports() { grep -E 'ERROR: AddressSanitizer|WARNING: ThreadSanitizer|ThreadSanitizer: SEGV|runtime error|terminate called|Assertion' "$1" | grep -v 'deps/marisa-trie/' | sort | uniq -c | sort -rn | head -40; }
judge() {  # 名字 退出码 日志
  local found; found=$(reports "$3")
  if [ "$2" != 0 ] || [ -n "$found" ]; then
    echo "坏：$1（退出码 $2）"; echo "$found"; grep -m1 -A40 -E 'ERROR: AddressSanitizer|WARNING: ThreadSanitizer' "$3" | cut -c1-240 || true
    tail -5 "$3" | cut -c1-300; bad=1
  else echo "过：$1"; fi
}

if [ "$kind" = thread ]; then
  jni=$(ls -d "$cache"/dependencies/jni-*)
  g++ -std=c++20 -O1 -g -fsanitize=thread -I"$jni" -I"$jni/linux" -o "$work/off_lock_check" "$here/off_lock_check.cc" "$library/librime_jni.so" -Wl,-rpath,"$library" -lpthread
  echo 'called_from_lib:libonnxruntime' > "$work/tsan.supp"
  export TSAN_OPTIONS="suppressions=$work/tsan.supp:ignore_noninstrumented_modules=1:second_deadlock_stack=1:history_size=5"
  for seed in 1 2; do
    fresh; code=0; reopen=6; [ $seed = 2 ] && reopen=1  # 第二遍专门反复关、开引擎（恢复备份就是这样）
    # 线程检查器要求固定的内存布局（setarch -R）；慢约二十倍，停顿的时限跟着放宽。
    CYIME_SEARCH_MS=1500 timeout $((600 * times)) setarch -R "$work/off_lock_check" "$user" $seed $((120 * times)) $reopen > "$work/memory-thread-$seed.log" 2>&1 || code=$?
    grep -a '^按键' "$work/memory-thread-$seed.log" || true
    judge "不拿锁的调用和打字一起跑，种子 $seed" $code "$work/memory-thread-$seed.log"
  done
  exit $bad
fi

"$cache/dependencies/javac" -encoding UTF-8 -cp "$work/classes" -d "$work/classes" "$repo/tools/ime_lab/android_replay/RimeEngine.java" \
  "$here/EveryCallProbe.java" "$here/RandomTypingProbe.java" "$here/UserSwitchProbe.java" "$here/MergedTouchProbe.java" 2> /dev/null
ort=$(python3 -c "import json; print(json.load(open('$work/paths.json'))['onnxruntime'])")
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
probe() {  # 日志名 说明 程序 参数……
  local log=$work/memory-$1.log name=$2 code=0; shift 2
  LD_PRELOAD="$(gcc -print-file-name=libasan.so):$(gcc -print-file-name=libubsan.so):$(gcc -print-file-name=libstdc++.so)" \
    ASAN_OPTIONS=handle_segv=0:allow_user_segv_handler=1:detect_leaks=0 UBSAN_OPTIONS=print_stacktrace=1 LD_LIBRARY_PATH="$library:$ort" \
    timeout $((900 * times)) java -Xmx1g -Dpause=true -Dtrace=true -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$work/classes" "$@" > "$log" 2>&1 || code=$?
  # RandomTypingProbe 查出候选不对也退 1，那归它自己管，这里只看内存。
  case $1 in RandomTypingProbe) [ $code = 1 ] && grep -aq '^VIOLATIONS' "$log" && code=0;; esac
  judge "$name" $code "$log"
}
for seed in 1 2; do
  fresh; probe every-$seed "什么都乱调，种子 $seed" EveryCallProbe "$library" "$user" $seed $((2500 * times)) t9_pinyin pinyin_14jian rime_ice
  [ $bad = 0 ] || tail -c 600 "$user/every-call-trace.txt" 2>/dev/null || true
done
fresh; probe typing "打字、选词、停一下" RandomTypingProbe "$library" "$user" 7 $((2500 * times)) t9_pinyin pinyin_14jian rime_ice
# 停一下按落点找按偏、漏键、打反：随机的字母很少走得到，用 swap_check.py 的句子。慢机器上放宽时限，让它找完。
python3 "$repo/tools/ime_lab/swap_check.py" --cases "$work"
plain=$(python3 -c "import json; print(json.load(open('$work/paths.json'))['engine'])")
for schema in t9_pinyin pinyin_14jian rime_ice double_pinyin_flypy; do
  near=$(python3 -I "$repo/tools/ime_lab/touch_sim/sim.py" neighbors "$repo/tools/ime_lab/touch_sim/geom.json")
  [ $schema = t9_pinyin ] && near=-; [ $schema = pinyin_14jian ] && near=$(python3 -I "$repo/tools/ime_lab/touch_sim/gen_merged.py" neighbors k14)
  fresh
  if [ $schema = double_pinyin_flypy ]; then  # 双拼不在备好的目录里：加进去，用没装检查器的引擎部署
    rm -rf "$user/build"; sed -i "s/^    - schema: rime_ice$/&\n    - schema: $schema/" "$user/default.custom.yaml"
    python3 -I "$repo/tools/ime_lab/public_eval/layout_schema.py" "$user" > /dev/null
    LD_LIBRARY_PATH="$plain:$ort" java -Dfile.encoding=UTF-8 -cp "$work/classes" SeedReplay "$plain" "$user" deploy > "$work/memory-deploy.log" 2>&1
  fi
  CYIME_SEARCH_MS=6000 probe swap-$schema "一句里打错键，$schema" MergedTouchProbe "$library" "$user" "$work/swap-$schema.tsv" "$work/swap-$schema.out" $schema "$near" touch
done
fresh; probe switches "方案里的开关几个线程一起改" UserSwitchProbe "$library" "$user"
exit $bad
