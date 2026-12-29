#!/usr/bin/env bash
# GitHub Actions 模拟器里跑升级检查。用法：upgrade-emulator-ci.sh <旧包> <新包> <旧版标签>
set -uo pipefail
out=app/build/reports/upgrade-check
mkdir -p "$out"
s=emulator-5554
adb -s $s shell settings put global window_animation_scale 0
adb -s $s shell settings put secure show_ime_with_hard_keyboard 1
adb -s $s shell settings put global hide_error_dialogs 1
adb -s $s logcat -G 16M
sleep 30
python3 scripts/upgrade_check.py --serial $s --old "$1" --new "$2" --old-ref "$3"
status=$?
adb -s $s exec-out screencap -p > "$out/last-screen.png"
adb -s $s logcat -d -b crash | tail -300 | tee "$out/crash.log"
adb -s $s logcat -d | grep -i -E "cyime|xime|rime|AndroidRuntime" | tail -3000 > "$out/app.log"
# 拍下来的整份个人数据是模拟器里编的假数据，但不用留。
find "$out" -mindepth 1 -maxdepth 1 -type d -exec rm -rf {} +
[ -f "$out/result.json" ] && python3 - "$out/result.json" <<'P' | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
import json, sys
r = json.load(open(sys.argv[1], encoding="utf-8"))
print("## 从", r["from"], "升级到", r["commit"][:9], "：", "通过" if r["passed"] else "没过")
for name, s in r["steps"].items():
    print(f"\n- {name}：{s['status']} {s.get('detail', '')}")
print()
print("\n".join("  - " + n for n in r["notes"]))
P
exit $status
