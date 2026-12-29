#!/usr/bin/env python3
"""发版前 P0 门禁：没跑过、没过，就发不出去（发布脚本只认这里写的回执）。

12-13 起。1.16.10 首帧宽 0 闪退、1.16.11 点手写闪退都是发出去才被用户发现；当时的发布检查
允许「测试没跑」（layoutGate: not-run）照样发。现在发布前必须对同一个提交、同一个安装包跑完：

  1. lint      scripts/p0_lint.py：会在边界条件下崩的写法只许减不许增，remember 放在 && 后面一处都不许有
  2. scripts   scripts/test_p0_lint.py、test_p0_gate.py、test_latency_gate.py：检查脚本和门禁本身没坏
  3. unit      scripts/p0_tests.txt 里的单元测试（每个历史 P0 的回归测试 + 布局尺寸属性测试 + 故障注入）
  4. native    整句模型文件损坏的故障注入（librime-t9 NgramModel 测试）；学过的词没打全不压打全的词（LearnedSpelling，12-14 九键 9474）。
               Windows 上用 SDK 里的 NDK 编，推到测试设备上跑（run_t9_tests.sh --android）
  5. latency   把要发的包（给了两版时测大的那个，即完整版）装到测试设备，按固定按键流打字录每键耗时，
               scripts/latency_gate.py 判：先算没生效、超过 latency_budget.json、比上一版慢，都不过
  6. smoke     Release 包装到测试设备上：切到本输入法、点输入框弹键盘、打字上屏、收起再弹 5 次、
               查崩溃/ANR，最后切回原来的输入法。不转屏、不清数据、不卸载、不降级。

回执：app/build/reports/p0-gate/<提交>.json，延迟另有 app/build/reports/latency-gate/<提交>.json。scripts/auto-deliver.py 和打包脚本发布前读它：
提交对不上、有一步没过、要发的安装包没在这台设备上冒烟过、延迟没测过或测的不是要发的包，一律不发。没有跳过开关。

用法（工作区必须干净）：
  python -I scripts/p0_gate.py --serial <测试设备> --apk <Release 安装包> [--apk <另一版>]
不允许的设备（例如他自己正在用的手机）放在环境变量 CYIME_P0_FORBIDDEN_SERIALS（逗号分隔），
门禁拒绝在这些设备上安装或操作。录延迟的驱动脚本和按键流只在本机（默认 tools/latency/latency_drive.py，
不进仓库；也可用 CYIME_LATENCY_DRIVER 或 --latency-driver 给路径），没有就算没过。只用标准库。

模拟器替代检查（2026-12-21 起，手上没有测试设备的时候用）：
  python -I scripts/p0_gate.py --emulator-substitute --serial emulator-5554 --apk <x86_64 Release 包>
除了延迟，其余几步照跑，冒烟在模拟器上做。延迟不测：模拟器的数和平板不可比。结果写在另一个文件
app/build/reports/p0-gate-substitute/<提交>.json，里面标明 kind=emulator-substitute。**它不是发版回执**，
发布脚本不读它，被挪到正式回执的位置也不认。真机触摸、按键延迟、厂商系统差异它都查不出来。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "com.cyletix.cyime"
GATE_VERSION = 2  # 2：加了 latency，旧回执不认
NATIVE_FILTER = "*NgramModel*:*LearnedSpelling*:*LearnedEvidence*"
SHOW_HIDE_ROUNDS = 5
SUBSTITUTE_KIND = "emulator-substitute"
# 模拟器上是全新安装：第一次要现编词库，编完之前打不出汉字。最多等这么久，再久就算没过。
FIRST_START_SECONDS = 300
# 预算里的方案名 -> 驱动写的日志名（latency-<名>.log、meta-<名>.json）
LATENCY_RUNS = {"26键": "full", "14键": "k14", "小鹤": "flypy", "九键": "t9"}


class GateError(RuntimeError):
    pass


def digest(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def receipt_path(root: Path, commit: str) -> Path:
    return root / "app/build/reports/p0-gate" / f"{commit}.json"


def substitute_path(root: Path, commit: str) -> Path:
    return root / "app/build/reports/p0-gate-substitute" / f"{commit}.json"


def latency_receipt_path(root: Path, commit: str) -> Path:
    return root / "app/build/reports/latency-gate" / f"{commit}.json"


def check_latency_receipt(root: Path, commit: str, shas) -> dict:
    """这个提交测过延迟、过了，而且测的就是 [shas] 里的某个安装包。"""
    path = latency_receipt_path(root, commit)
    if not path.is_file():
        raise GateError(f"没有延迟回执 {path.relative_to(root).as_posix()}：按键延迟没测过，不发")
    receipt = json.loads(path.read_text(encoding="utf-8"))
    if receipt.get("commit") != commit:
        raise GateError("延迟回执不是这个提交的，重测")
    if receipt.get("passed") is not True:
        raise GateError("按键延迟没过：" + "；".join(receipt.get("failures") or ["未知"]))
    if receipt.get("apkSha256") not in shas:
        raise GateError("延迟测的不是要发的安装包，重测")
    return receipt


def read_tests(path: Path) -> list[str]:
    out = []
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if line:
            out.append(line)
    if not out:
        raise GateError(f"{path} 里没有测试")
    return out


def check_receipt(root: Path, commit: str, artifacts: list[dict]) -> dict:
    """发布脚本调用：这个提交的门禁过了，而且每个要发的安装包都冒烟过。不满足就抛 GateError。"""
    path = receipt_path(root, commit)
    if not path.is_file():
        raise GateError(f"没有 P0 门禁回执 {path.relative_to(root)}：先跑 python -I scripts/p0_gate.py")
    receipt = json.loads(path.read_text(encoding="utf-8"))
    if receipt.get("kind"):
        raise GateError(f"这是「{receipt['kind']}」的结果，不是测试设备上的 P0 门禁回执，不发")
    if receipt.get("commit") != commit or receipt.get("gateVersion") != GATE_VERSION:
        raise GateError("P0 门禁回执不是这个提交的，重跑门禁")
    if receipt.get("passed") is not True:
        failed = [name for name, step in receipt.get("steps", {}).items() if step.get("status") != "passed"]
        raise GateError("P0 门禁没过：" + "、".join(failed or ["未知"]))
    smoked = receipt.get("apks", {})
    for artifact in artifacts:
        sha = artifact["sha256"].lower()
        if smoked.get(sha, {}).get("smoke") != "passed":
            raise GateError(f"{Path(artifact['path']).name} 没在测试设备上冒烟过（sha256 {sha[:12]}），不发")
    # 两版可以分开发：认门禁这一轮一起冒烟过的包，延迟测的是其中一个就行。
    check_latency_receipt(root, commit, set(smoked))
    return receipt


class Runner:
    def __init__(self, root: Path):
        self.root = root

    def run(self, args, timeout=600, check=True, cwd=None) -> subprocess.CompletedProcess:
        proc = subprocess.run(args, cwd=cwd or self.root, capture_output=True, text=True,
                              encoding="utf-8", errors="replace", timeout=timeout)
        if check and proc.returncode != 0:
            tail = (proc.stdout + proc.stderr).strip().splitlines()[-30:]
            raise GateError(f"{' '.join(map(str, args[:4]))}… 失败（{proc.returncode}）\n" + "\n".join(tail))
        return proc


class Gate:
    def __init__(self, root: Path, serial: str, apks: list[Path], runner=None, adb="adb", log=print,
                 latency_driver: Path | None = None):
        self.root, self.serial, self.apks = root, serial, apks
        self.r = runner or Runner(root)
        self.adb = adb
        self.log = log
        self.latency_driver = latency_driver
        self.steps: dict[str, dict] = {}
        self.smoked: dict[str, dict] = {}

    # -- helpers -----------------------------------------------------------
    def git(self, *args) -> str:
        return self.r.run(["git", *args]).stdout.strip()

    def uncommitted(self) -> str:
        # 子模块里的改动是构建时打进去的引擎补丁（补丁文件本身在主仓库里、已提交），和打包脚本的判断一致；子模块换了提交仍算改动。
        return self.git("status", "--porcelain", "--untracked-files=no", "--ignore-submodules=dirty")

    def sh(self, *args, timeout=60, check=True) -> str:
        return self.r.run([self.adb, "-s", self.serial, "shell", *args], timeout=timeout, check=check).stdout

    def step(self, name, fn):
        started = time.time()
        self.log(f"[P0] {name} …")
        try:
            detail = fn() or ""
            self.steps[name] = {"status": "passed", "detail": detail, "seconds": round(time.time() - started, 1)}
            self.log(f"[P0] {name} 通过 {detail}")
        except (GateError, subprocess.SubprocessError, OSError) as exc:
            self.steps[name] = {"status": "failed", "detail": str(exc)[:4000], "seconds": round(time.time() - started, 1)}
            self.log(f"[P0] {name} 没过：{exc}")

    # -- steps -------------------------------------------------------------
    def lint(self):
        self.r.run([sys.executable, "-I", "scripts/p0_lint.py"])
        return ""

    def learning(self):
        # 带真实学习记录回放的回执（scripts/learning_gate.py）：学习不能把首选带得比新装差。回放在 Linux 本地引擎上
        # 跑，这里只核对回执是给现在这份引擎源码出的、三种布局都过了。
        proc = self.r.run([sys.executable, "-I", "scripts/learning_gate.py", "check"])
        return proc.stdout.strip().splitlines()[-1] if proc.stdout.strip() else ""

    def script_tests(self):
        for script in ("scripts/test_p0_lint.py", "scripts/test_p0_gate.py", "scripts/test_latency_gate.py",
                       "scripts/test_learning_gate.py"):
            self.r.run([sys.executable, "-I", script])
        return ""

    def unit(self):
        tests = read_tests(self.root / "scripts/p0_tests.txt")
        gradle = str(self.root / ("gradlew.bat" if os.name == "nt" else "gradlew"))
        args = [gradle, "--no-daemon", "--max-workers=2", "--console=plain", ":app:testDebugUnitTest"]
        for t in tests:
            args += ["--tests", t]
        self.r.run(args, timeout=3600)
        return f"{len(tests)} 组"

    def native(self):
        script = self.root / "app/src/main/jni/librime-t9/run_t9_tests.sh"
        if os.name == "nt":
            # 只用 Git Bash：Windows 上裸 bash 会进 WSL（他的规矩：WSL 不碰）。
            bash = Path(os.environ.get("ProgramFiles", r"C:\Program Files")) / "Git" / "bin" / "bash.exe"
            if not bash.is_file():
                raise GateError(f"没有 Git Bash（{bash}），跑不了原生测试")
            shell = str(bash)
        else:
            shell = shutil.which("bash") or "bash"
        args = [shell, str(script), "-f", NATIVE_FILTER]
        if os.name == "nt":
            # Windows 电脑上没有本机 C++ 编译器（以前的 build_test 是 WSL 编的）：用 SDK 里的 NDK 编，推到测试设备的
            # /data/local/tmp 跑，跑完删掉；不碰应用和设置。
            self.require_device()
            args += ["--android", self.serial]
        self.r.run(args, timeout=3600)
        return NATIVE_FILTER + ("（设备上跑）" if os.name == "nt" else "")

    def require_device(self):
        forbidden = {s.strip() for s in os.environ.get("CYIME_P0_FORBIDDEN_SERIALS", "").split(",") if s.strip()}
        if not self.serial or self.serial in forbidden:
            raise GateError(f"设备 {self.serial or '（没给）'} 不许用来跑门禁")
        devices = self.r.run([self.adb, "devices"]).stdout
        if not re.search(rf"^{re.escape(self.serial)}\s+device\s*$", devices, re.M):
            raise GateError(f"设备 {self.serial} 没连上")

    def latency_baseline(self, commit: str) -> Path | None:
        """上一个发布版（打了标签的提交）的延迟回执；还没有发布版测过就用最近一个过了的祖先提交。"""
        tagged = set(self.git("log", "--tags", "--no-walk", "--format=%H").split())
        nearest = None
        for sha in self.git("log", "--format=%H", commit).split():
            path = latency_receipt_path(self.root, sha)
            if sha == commit or not path.is_file():
                continue
            if json.loads(path.read_text(encoding="utf-8")).get("passed") is not True:
                continue
            if sha in tagged:
                return path
            nearest = nearest or path
        return nearest

    def latency(self):
        commit = self.git("rev-parse", "HEAD")
        out = latency_receipt_path(self.root, commit)
        out.unlink(missing_ok=True)  # 上一次的回执不算这一次的
        self.require_device()
        driver = self.latency_driver
        if not driver or not driver.is_file():
            raise GateError(f"没有录延迟的驱动脚本（{driver or '没给'}）：设 CYIME_LATENCY_DRIVER 或 --latency-driver")
        if "mInputShown=true" in self.sh("dumpsys", "input_method"):
            raise GateError("设备上键盘正弹着，可能有人在用，不装不测")
        apk = max(self.apks, key=lambda p: p.stat().st_size)  # 大的是带模型的完整版
        sha = digest(apk)
        self.r.run([self.adb, "-s", self.serial, "install", "-r", str(apk)], timeout=600)
        self.sh("cmd", "package", "compile", "-m", "speed", "-f", PACKAGE, timeout=900)
        logs = self.root / "app/build/reports/latency-gate" / f"{commit}-logs"
        shutil.rmtree(logs, ignore_errors=True)  # 这一轮没录成时不能拿上一轮的日志判
        logs.mkdir(parents=True)
        self.r.run([sys.executable, "-I", str(driver), "--serial", self.serial, "--out-dir", str(logs), *LATENCY_RUNS],
                   timeout=3600)
        args = [sys.executable, "-I", "scripts/latency_gate.py", "--budget", "scripts/latency_budget.json",
                "--out", str(out)]
        for name, short in LATENCY_RUNS.items():
            meta = logs / f"meta-{short}.json"
            measured = json.loads(meta.read_text(encoding="utf-8")).get("apk_sha256") if meta.is_file() else None
            if measured != sha:
                raise GateError(f"{name} 录的不是要发的安装包（{str(measured)[:12]}，应为 {sha[:12]}）")
            args += ["--run", f"{name}={logs / f'latency-{short}.log'}", "--meta", f"{name}={meta}"]
        baseline = self.latency_baseline(commit)
        if baseline:
            args += ["--baseline", str(baseline)]
        proc = self.r.run(args, check=False)
        if not out.is_file():
            raise GateError("latency_gate.py 没写回执：\n" + (proc.stdout + proc.stderr)[-2000:])
        receipt = json.loads(out.read_text(encoding="utf-8"))
        receipt.update(commit=commit, apk=apk.name, apkSha256=sha, baseline=baseline.stem if baseline else None)
        out.write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        check_latency_receipt(self.root, commit, {sha})
        if proc.returncode != 0:
            raise GateError(f"latency_gate.py 退出码 {proc.returncode}")
        return "；".join(f"{n} 中位 {r['all']['median_ms']} p90 {r['all']['p90_ms']} ms" for n, r in receipt["runs"].items())

    def smoke(self):
        self.require_device()
        before = self.sh("settings", "get", "secure", "default_input_method").strip()
        results = []
        try:
            for apk in self.apks:
                results.append(self.smoke_one(apk))
        finally:
            if before and before != "null":
                self.sh("ime", "set", before, check=False)
        return "；".join(results)

    def smoke_one(self, apk: Path) -> str:
        sha = digest(apk)
        self.r.run([self.adb, "-s", self.serial, "install", "-r", str(apk)], timeout=600)  # -r：不卸载、不降级
        ime = self.find_ime()
        self.sh("ime", "enable", ime)
        self.sh("ime", "set", ime)
        since = self.sh("date", "+%m-%d %H:%M:%S.000").strip()
        self.sh("am", "force-stop", PACKAGE)
        self.sh("am", "start", "-W", "-n", f"{PACKAGE}/com.kingzcheung.xime.MainActivity", timeout=60)
        time.sleep(2)
        # 强行停止默认输入法后，三星系统会自己把默认切回三星键盘，后面的字就打不进本输入法；重新打开后再设一次。
        self.sh("ime", "set", ime)
        time.sleep(1)
        current = self.sh("settings", "get", "secure", "default_input_method").strip()
        if current != ime:
            raise GateError(f"默认输入法没切到本输入法，现在是 {current}")
        field = self.open_field()
        typed = ""
        for round_no in range(SHOW_HIDE_ROUNDS):
            self.sh("input", "tap", str(field[0]), str(field[1]))
            if not self.wait_keyboard_shown():
                raise GateError(f"第 {round_no + 1} 次点输入框，键盘没弹出来")
            if round_no == 0:
                typed = self.type_nihao()
                # 要有汉字：输入法没起来时按键会直接落进输入框变成「nihao」，那不算打字能用。
                if not re.search(r"[\u4e00-\u9fff]", typed):
                    raise GateError(f"打 nihao + 空格后输入框是「{typed}」，没有汉字上屏"
                                    "（输入法没接住按键，或设备停在英文状态：切回中文再跑）")
            self.sh("input", "keyevent", "KEYCODE_BACK")
            time.sleep(0.5)
        if not self.sh("pidof", PACKAGE, check=False).strip():
            raise GateError("收起再弹几次后输入法进程没了")
        crash = self.sh("logcat", "-d", "-T", since, "-b", "crash,main",
                        "-s", "AndroidRuntime:E", "ActivityManager:E", timeout=60, check=False)
        bad = [line for line in crash.splitlines()
               if PACKAGE in line and ("FATAL" in line or "ANR in" in line or "Process:" in line)]
        if bad:
            raise GateError("冒烟期间有崩溃/ANR：\n" + "\n".join(bad[:10]))
        self.sh("am", "force-stop", PACKAGE)
        self.smoked[sha] = {"path": apk.name, "smoke": "passed", "typed": typed[:40]}
        return f"{apk.name} 打出「{typed[:20]}」"

    def find_ime(self, seconds=30) -> str:
        deadline = time.time() + seconds  # 第一次装上时，系统过一会儿才把它收进输入法列表
        while True:
            for line in self.sh("ime", "list", "-a", "-s").splitlines():
                if line.strip().startswith(PACKAGE + "/"):
                    return line.strip()
            if time.time() > deadline:
                raise GateError("装完在输入法列表里找不到本输入法")
            time.sleep(1)

    def open_field(self) -> tuple[int, int]:
        return self.find_edit_text()  # 设置首页的搜索框

    def type_nihao(self) -> str:
        for key in ("KEYCODE_N", "KEYCODE_I", "KEYCODE_H", "KEYCODE_A", "KEYCODE_O", "KEYCODE_SPACE"):
            self.sh("input", "keyevent", key)
            time.sleep(0.15)
        time.sleep(1)
        return self.edit_text_value()

    def dump(self) -> str:
        self.sh("uiautomator", "dump", "/sdcard/cyime-p0-dump.xml", timeout=60)
        return self.sh("cat", "/sdcard/cyime-p0-dump.xml", timeout=60)

    def find_edit_text(self) -> tuple[int, int]:
        for _ in range(5):
            for node in re.finditer(r"<node [^>]*class=\"android\.widget\.EditText\"[^>]*>", self.dump()):
                b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node.group(0))
                if b:
                    x1, y1, x2, y2 = map(int, b.groups())
                    if x2 > x1 and y2 > y1:
                        return (x1 + x2) // 2, (y1 + y2) // 2
            time.sleep(1)
        raise GateError("设置页里找不到输入框（搜索框）")

    def edit_text_value(self) -> str:
        node = re.search(r"<node [^>]*class=\"android\.widget\.EditText\"[^>]*>", self.dump())
        if not node:
            return ""
        text = re.search(r'text="([^"]*)"', node.group(0))
        return text.group(1) if text else ""

    def wait_keyboard_shown(self, seconds=8) -> bool:
        deadline = time.time() + seconds
        while time.time() < deadline:
            state = self.sh("dumpsys", "input_method", timeout=30)
            if re.search(r"mInputShown=true|isInputViewShown=true", state):
                return True
            time.sleep(0.5)
        return False

    # -- run ---------------------------------------------------------------
    def run(self) -> dict:
        if self.uncommitted():
            raise GateError("工作区有没提交的改动：门禁只给提交过的源码出回执")
        commit = self.git("rev-parse", "HEAD")
        for apk in self.apks:
            if not apk.is_file():
                raise GateError(f"没有安装包 {apk}")
        self.step("lint", self.lint)
        self.step("scripts", self.script_tests)
        self.step("unit", self.unit)
        self.step("native", self.native)
        self.step("learning", self.learning)
        self.step("latency", self.latency)
        self.step("smoke", self.smoke)
        if self.git("rev-parse", "HEAD") != commit or self.uncommitted():
            raise GateError("门禁跑的过程中源码变了，回执作废，重跑")
        passed = all(s["status"] == "passed" for s in self.steps.values())
        receipt = {"gateVersion": GATE_VERSION, "commit": commit, "passed": passed,
                   "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "serial": self.serial,
                   "host": platform.node(), "steps": self.steps,
                   "apks": self.smoked if passed else {}}
        path = receipt_path(self.root, commit)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(receipt, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
        return receipt


class EmulatorGate(Gate):
    """模拟器替代检查：见文件开头。写自己的结果文件，不写、也不冒充发版回执。"""

    def require_device(self):
        super().require_device()
        # 真机上跑了却记成模拟器，或者反过来，都会让人看错结果。
        if not self.serial.startswith("emulator-") or self.sh("getprop", "ro.kernel.qemu", check=False).strip() != "1" \
                and self.sh("getprop", "ro.boot.qemu", check=False).strip() != "1":
            raise GateError(f"{self.serial} 不是模拟器，替代检查只在模拟器上跑")

    # 全新安装的应用先出新手引导，没有搜索框；改用系统应用里的输入框。引导页照样打开过，闪退查得出来。
    FIELDS = (("-a", "android.intent.action.INSERT", "-t", "vnd.android.cursor.dir/contact"),
              ("-a", "android.settings.APP_SEARCH_SETTINGS"))

    def open_field(self) -> tuple[int, int]:
        seen = []
        for intent in self.FIELDS:
            self.sh("am", "start", "-W", *intent, timeout=60, check=False)
            time.sleep(3)
            try:
                return self.find_edit_text()
            except GateError:
                # 云端拿不到截图时，靠界面上的字看停在了哪里。
                seen.append(" ".join(re.findall(r'(?:package|text)="([^"]+)"', self.dump()))[:600])
        raise GateError("系统应用里找不到输入框，看到的是：" + " ‖ ".join(seen))

    def type_nihao(self) -> str:
        # 第一次启动要先编词库：编好的那一刻正打到一半，前几个字母落空，出来的是「哦」（2026-12-22）。那不算能打字，
        # 也不能就此放过：等到出「你好」，再打一遍还得是「你好」；两遍里有一遍不是，就是打着打着丢了字母。
        started = time.time()
        while True:
            typed = super().type_nihao()
            waited = time.time() - started
            if "你好" in typed or waited > FIRST_START_SECONDS:
                break
            self.clear_field(typed)
            time.sleep(5)
        self.first_start = round(waited)
        if "你好" not in typed:
            if re.search(r"[\u4e00-\u9fff]", typed):
                raise GateError(f"等了 {self.first_start} 秒，打 nihao 出来的还是「{typed}」，不是「你好」")
            return typed
        self.clear_field(typed)
        again = super().type_nihao()
        if "你好" not in again:
            raise GateError(f"第一遍打出「{typed}」，紧接着再打一遍是「{again}」：打字过程中丢了字母")
        return again

    def clear_field(self, typed: str) -> None:
        for _ in range(max(len(typed), 6) + 2):
            self.sh("input", "keyevent", "KEYCODE_DEL")

    def run(self) -> dict:
        if self.uncommitted():
            raise GateError("工作区有没提交的改动：只给提交过的源码出结果")
        commit = self.git("rev-parse", "HEAD")
        path = substitute_path(self.root, commit)
        path.unlink(missing_ok=True)
        for apk in self.apks:
            if not apk.is_file():
                raise GateError(f"没有安装包 {apk}")
        self.step("smoke", self.smoke)
        self.step("lint", self.lint)
        self.step("scripts", self.script_tests)
        self.step("unit", self.unit)
        self.step("native", self.native)
        self.step("learning", self.learning)
        if self.git("rev-parse", "HEAD") != commit or self.uncommitted():
            raise GateError("检查的过程中源码变了，结果作废，重跑")
        passed = all(s["status"] == "passed" for s in self.steps.values())
        self.steps["latency"] = {"status": "not-run", "detail": "没有测试设备；模拟器的延迟和平板不可比"}
        result = {"kind": SUBSTITUTE_KIND, "commit": commit, "substitutePassed": passed,
                  "time": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "serial": self.serial,
                  "note": "模拟器上的替代检查，没有在真机上跑过，不能当发版回执；安装包是给模拟器编的，不是要发的那个文件",
                  "firstStartSeconds": getattr(self, "first_start", None),
                  "steps": self.steps, "smokedOnEmulator": self.smoked}
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
        return result


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--serial", required=True, help="测试设备（不能是他自己在用的手机）")
    ap.add_argument("--apk", action="append", required=True, type=Path, help="要发的 Release 安装包，可多次")
    ap.add_argument("--adb", default=shutil.which("adb") or "adb")
    ap.add_argument("--latency-driver", type=Path, default=os.environ.get("CYIME_LATENCY_DRIVER")
                    or ROOT / "tools/latency/latency_drive.py",
                    help="在设备上打字录延迟的脚本（默认读 CYIME_LATENCY_DRIVER，再就是 tools/latency/latency_drive.py）")
    ap.add_argument("--emulator-substitute", action="store_true",
                    help="没有测试设备时在模拟器上做替代检查；结果不是发版回执")
    a = ap.parse_args(argv)
    if a.emulator_substitute:
        try:
            result = EmulatorGate(ROOT, a.serial, [p.resolve() for p in a.apk], adb=a.adb).run()
        except GateError as exc:
            print(f"[P0] 替代检查没跑完：{exc}", file=sys.stderr)
            return 2
        print(f"[P0] 模拟器替代检查{'通过' if result['substitutePassed'] else '没过'}（不是发版回执，没测延迟），"
              f"结果 {substitute_path(ROOT, result['commit']).relative_to(ROOT)}")
        return 0 if result["substitutePassed"] else 1
    try:
        receipt = Gate(ROOT, a.serial, [p.resolve() for p in a.apk], adb=a.adb,
                       latency_driver=Path(a.latency_driver).resolve()).run()
    except GateError as exc:
        print(f"[P0] 门禁没跑完：{exc}", file=sys.stderr)
        return 2
    print(f"[P0] {'全部通过' if receipt['passed'] else '没过'}，回执 {receipt_path(ROOT, receipt['commit']).relative_to(ROOT)}")
    return 0 if receipt["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
