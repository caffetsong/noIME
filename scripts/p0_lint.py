#!/usr/bin/env python3
"""发版前 P0 静态检查：会让键盘在边界条件下直接崩的写法，只许减少不许增加（棘轮）。

12-13 起（1.16.10 首帧宽 0 时 coerceIn(1.dp, maxWidth) 崩、键盘打不开）。规则：
  empty-range   coerceIn(.., X.size - 1 / X.lastIndex / X.length - 1 / count - 1)：集合为空时上界 < 下界，直接抛异常
  var-range     coerceIn 两个界都不是常量：上界可能小于下界（宽 0、动画中间态、窗口变小）
  not-null      !!（动画退出、回调换成 null、异步回来时对象已经没了）
  throwing      .first() / .last() / .single() / .reduce { / .random()：空集合抛异常，用 ...OrNull
  remember-cond && remember… / || remember…：@Composable 记忆调用放在短路后面，槽位错位（1.16.11 手写闪退）。一处都不许有
  remember-elvis ?: remember…：左边由空变非空时同样错位；左边是整个键盘不变的 CompositionLocal 时才安全
  div-size      / X.size、/ X.count()、/ X.length：长度为 0 时整数除零崩、浮点出 NaN/Infinity
  jni-unready   rime_jni.cc 里只判 !rime 就调 librime：引擎还没 setup/initialize 时空指针崩（12-14 读方案列表闪退）。
                要么判 !session_id_（会话只在初始化后才有），要么判 !initialized_。一处都不许有

用法：
  python -I scripts/p0_lint.py              # 检查：任何文件任何规则的数量比基线多就失败（exit 1），列出新增的行
  python -I scripts/p0_lint.py --update     # 只在数量减少或审过新增后重写基线（基线改动在提交里看得见）
同一行写了 `p0-ok:` 加理由的不计数（理由要说清为什么不会越界/为空）。
基线：scripts/p0_lint_baseline.json。只读，标准库。
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BASELINE = ROOT / "scripts" / "p0_lint_baseline.json"
SOURCES = ("app/src/main/java", "plugin-core/src/main/java", "plugins")
NUM = re.compile(r"^-?[0-9][0-9_]*(\.[0-9]+)?[fFLd]?(\.(dp|sp))?$")
CONST = re.compile(r"^-?[A-Z][A-Z0-9_]*(\.(dp|sp))?$")


def coerce_args(text: str, start: int) -> list[str] | None:
    depth, cur, out = 0, "", []
    for ch in text[start:]:
        if ch in "([{":
            depth += 1
            if depth == 1:
                continue
        if ch in ")]}":
            depth -= 1
            if depth == 0:
                out.append(cur.strip())
                return out
        if depth == 1 and ch == ",":
            out.append(cur.strip())
            cur = ""
        else:
            cur += ch
    return None


def is_const(arg: str) -> bool:
    a = arg.replace(" ", "")
    return bool(NUM.match(a) or CONST.match(a))


RULES = {
    "not-null": re.compile(r"!!(?!=)"),
    "throwing": re.compile(r"\.(first|last|single|random)\(\)|\.reduce\s*\{"),
    "div-size": re.compile(r"/\s*\w+(\.\w+)*\.(size|length|count\(\))\b(?!\s*\.coerceAtLeast)"),
}


REMEMBER = r"(?:[A-Za-z_]\w*\.)*remember(?:[A-Z]\w*)?\s*[({]"  # remember { / rememberFoo(，不认 remembersX(
MULTILINE = {
    "remember-cond": re.compile(r"(?:&&|\|\|)\s*\(*\s*" + REMEMBER),
    "remember-elvis": re.compile(r"\?:\s*\(*\s*" + REMEMBER),
}

# librime 入口：只判 API 指针不够，还要判引擎已初始化（或已有会话）。
JNI_SOURCES = ("app/src/main/jni/librime_jni/rime_jni.cc",)
JNI_UNREADY = re.compile(r"\(\s*!rime\b(?!\s*->|::)(?!\s*\|\|\s*!(?:session_id_|initialized_)\b)")

# 一处都不许有的规则（已经清零，再出现就是新写的）。
STRICT = ("remember-cond", "jni-unready")


def scan_file(path: Path) -> dict[str, list[tuple[int, str]]]:
    text = path.read_text(encoding="utf-8", errors="replace")
    lines = text.split("\n")
    hits: dict[str, list[tuple[int, str]]] = {}

    def add(rule: str, line_no: int):
        line = lines[line_no - 1]
        if "p0-ok:" in line:
            return
        stripped = line.strip()
        if stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*"):
            return
        hits.setdefault(rule, []).append((line_no, stripped[:160]))

    for m in re.finditer(r"\.coerceIn\(", text):
        args = coerce_args(text, m.end() - 1)
        line_no = text.count("\n", 0, m.start()) + 1
        if not args or len(args) != 2:
            continue
        lo, hi = args
        if is_const(lo) and is_const(hi):
            continue
        if re.search(r"(\.size|\.length|\bcount|\bsize|\blength)\s*-\s*1\b|lastIndex", hi) and \
                "coerceAtLeast" not in hi and "maxOf" not in hi:
            add("empty-range", line_no)
        else:
            add("var-range", line_no)
    for rule, pattern in RULES.items():
        for no, line in enumerate(lines, 1):
            if pattern.search(line):
                add(rule, no)
    # 跨行：`a &&` 换行接 `pkg.rememberX(...)`、`(rememberX(...) ||`（1.16.11 闪退就是这样写的）。
    for rule, pattern in MULTILINE.items():
        for m in pattern.finditer(text):
            add(rule, text.count("\n", 0, m.end()) + 1)
    return hits


def scan(root: Path = ROOT) -> dict[str, dict[str, list[tuple[int, str]]]]:
    result: dict[str, dict[str, list[tuple[int, str]]]] = {}
    for base in SOURCES:
        for path in sorted((root / base).rglob("*.kt")):
            if "/src/test/" in path.as_posix() or "/src/androidTest/" in path.as_posix():
                continue
            rel = path.relative_to(root).as_posix()
            for rule, items in scan_file(path).items():
                result.setdefault(rule, {})[rel] = items
    for rel in JNI_SOURCES:
        path = root / rel
        if not path.is_file():
            continue
        items = [(no, line.strip()[:160]) for no, line in enumerate(path.read_text(encoding="utf-8").split("\n"), 1)
                 if JNI_UNREADY.search(line) and "p0-ok:" not in line]
        if items:
            result.setdefault("jni-unready", {})[rel] = items
    return result


def counts(found) -> dict[str, dict[str, int]]:
    return {rule: {f: len(items) for f, items in sorted(files.items())} for rule, files in sorted(found.items())}


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--update", action="store_true", help="重写基线")
    ap.add_argument("--summary", action="store_true", help="只打印每条规则的总数")
    a = ap.parse_args(argv)
    found = scan()
    now = counts(found)
    if a.summary:
        for rule, files in now.items():
            print(f"{rule}: {sum(files.values())} 处 / {len(files)} 个文件")
        return 0
    if a.update:
        for rule in STRICT:
            if now.get(rule):
                print(f"[{rule}] 不许进基线，先改掉：{sorted(now[rule])}", file=sys.stderr)
                return 1
            now.pop(rule, None)
        BASELINE.write_text(json.dumps(now, ensure_ascii=False, indent=1, sort_keys=True) + "\n", encoding="utf-8")
        print(f"基线已写：{BASELINE.relative_to(ROOT)}")
        return 0
    if not BASELINE.is_file():
        print("没有基线 scripts/p0_lint_baseline.json：先审一遍再 --update", file=sys.stderr)
        return 2
    base = json.loads(BASELINE.read_text(encoding="utf-8"))
    for rule in STRICT:  # 这些规则不许有基线：一处都不行
        base[rule] = {}
    problems = []
    for rule, files in now.items():
        for f, n in files.items():
            allowed = base.get(rule, {}).get(f, 0)
            if n > allowed:
                problems.append((rule, f, n, allowed, found[rule][f]))
    if problems:
        print("P0 静态检查没过：下面这些写法比基线多了（空集合、宽 0、回调变 null 时会崩）。")
        print("改成安全写法；确实不会出事就在那一行写 `p0-ok: 理由`。\n")
        for rule, f, n, allowed, items in problems:
            print(f"[{rule}] {f}: {n} 处（基线 {allowed}）")
            for line_no, line in items:
                print(f"    {line_no}: {line}")
        return 1
    shrunk = sum(max(0, base.get(r, {}).get(f, 0) - now.get(r, {}).get(f, 0)) for r in base for f in base[r])
    print("P0 静态检查通过" + (f"（比基线少 {shrunk} 处，可 --update 收紧基线）" if shrunk else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
