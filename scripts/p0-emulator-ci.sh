#!/usr/bin/env bash
# GitHub Actions 模拟器里跑 P0 门禁的替代检查，把结果、截图和崩溃日志留下来。用法：p0-emulator-ci.sh <x86_64 Release 包>
set -uo pipefail
out=app/build/reports/p0-gate-substitute
mkdir -p "$out"
adb -s emulator-5554 shell settings put global window_animation_scale 0
# 模拟器带实体键盘，默认不弹屏幕键盘。
adb -s emulator-5554 shell settings put secure show_ime_with_hard_keyboard 1
# 机器慢，刚开机时系统自己的程序（桌面、电话）会弹「没有响应」盖住界面。只关弹窗；本输入法的崩溃和无响应门禁照样从日志里查。
adb -s emulator-5554 shell settings put global hide_error_dialogs 1
adb -s emulator-5554 shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null
sleep 30
adb -s emulator-5554 logcat -c
python3 -I scripts/p0_gate.py --emulator-substitute --serial emulator-5554 --apk "$1"
status=$?
adb -s emulator-5554 exec-out screencap -p > "$out/last-screen.png"
adb -s emulator-5554 logcat -d -b crash > "$out/crash.log"
tail -60 "$out/crash.log"
adb -s emulator-5554 logcat -d | grep -i -E "cyime|xime|rime|AndroidRuntime" | tail -400 > "$out/app.log"
{
  echo "## P0 门禁的模拟器替代检查（不是发版回执，没测按键延迟）"
  for f in "$out"/*.json; do [ -f "$f" ] && python3 - "$f" <<'P'
import json, sys
r = json.load(open(sys.argv[1], encoding="utf-8"))
print("通过" if r["substitutePassed"] else "没过", "· 提交", r["commit"][:9], "· 首次启动到能打字约", r["firstStartSeconds"], "秒")
print()
for name, s in r["steps"].items():
    print(f"- {name}：{s['status']} {s.get('detail', '')[:600]}")
P
  done
} | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
exit $status
