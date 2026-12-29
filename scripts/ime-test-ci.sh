#!/usr/bin/env bash
# GitHub Actions 模拟器里跑一个仪器测试类，把测试自己的日志留下来。用法：ime-test-ci.sh <完整类名>
set -uo pipefail
out=app/build/reports/ime-test
mkdir -p "$out"
adb="adb -s emulator-5554"
$adb shell settings put global window_animation_scale 0
$adb shell settings put secure show_ime_with_hard_keyboard 1
$adb shell settings put global hide_error_dialogs 1
$adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null
app=$(find app/build/outputs/apk/debug -name '*x86_64*.apk' | head -1)
test_apk=$(find app/build/outputs/apk/androidTest/debug -name '*.apk' | head -1)
$adb install -r -g "$app" && $adb install -r -g "$test_apk" || exit 1
runner=$($adb shell pm list instrumentation | tr -d '\r' | sed -n 's/^instrumentation:\([^ ]*\) (target=com.cyletix.cyime.*/\1/p' | head -1)
echo "$app $test_apk $runner"
$adb logcat -G 16M
status=0
run() {
  $adb logcat -c
  $adb shell am instrument -w -r -e realIme true -e class "$2" "$runner" | tr -d '\r' > "$out/instrument-$1.txt"
  grep -v "^INSTRUMENTATION_STATUS: \(class\|current\|id\|numtests\|test\)=" "$out/instrument-$1.txt" | tail -60
  $adb logcat -d > "$out/logcat-$1.txt"
  grep -E "${2##*.}|SpaceAfterTyping|candidate tap" "$out/logcat-$1.txt" | grep -v "TestRunner: *at " | cut -c1-400 | tail -400
  grep -q "^OK (" "$out/instrument-$1.txt" || status=1
}
echo "== 不带整句模型"; run plain "$1"
# 安装包自带的整句模型不在调试包里：从公开的模型发布里取同一份，放进应用自己的目录，再跑一遍。
models=https://github.com/Cyletix/CyIME/releases/download/models
put() { curl -fsSL -o /tmp/model "$models/$1" && $adb push /tmp/model "/data/local/tmp/$2" > /dev/null &&
  $adb shell "run-as com.cyletix.cyime sh -c 'cat /data/local/tmp/$2 > files/rime/$2'" && $adb shell "rm /data/local/tmp/$2"; }
put t9_ngram-model-v10d-p1e-08.c3.lm t9_ngram.lm && put t9_rerank-r6-pro.onnx t9_rerank.onnx && put t9_rerank-v1.vocab t9_rerank.vocab || status=1
$adb shell run-as com.cyletix.cyime ls -la files/rime | grep "t9_\(ngram\|rerank\)"
echo "== 带整句模型"; run models "$1"
$adb exec-out screencap -p > "$out/last-screen.png"
$adb logcat -d -b crash | tail -80 | tee "$out/crash.log"
exit $status
