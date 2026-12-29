"""把魔搭上收到的「问题反馈」拆成一份份文件夹，方便看日志查问题。

sync_contrib.py 下载词库数据集后自动跑；也可以单独跑：
    python tools/feedback/unpack_feedback.py [--cloud D:/CyIME-Data/dict_contrib/cloud/feedback] [--out D:/CyIME-Data/feedback]

输入：feedback/v1/<writer>/<UTC 时间>-<反馈编号>.json.gz（接收端 feedback_report.py 存的）。
输出（每份一个文件夹 <日期>-<反馈编号>/，已经拆过的不再拆）：
    report.md      用户写的问题、怎么弄出来的、机型和系统、版本、几段日志
    settings.tsv   键盘设置（名字、值）
    log-1.txt …    日志正文（各进程按时间排好，后面附系统日志和进程退出记录）
    raw.json       原样
还有 index.md：所有反馈一张表，新的在前，用户在群里说编号时一搜就到。
"""
import argparse
import gzip
import json
import pathlib
import re
import sys

DATA = pathlib.Path("D:/CyIME-Data")
DEFAULT_CLOUD = DATA / "dict_contrib/cloud/feedback"
DEFAULT_OUT = DATA / "feedback"
MODES = {"manual": "手动录", "always": "一直记着", "crash": "出错时自动存"}
# 客户端 FeedbackReport.newCode() 发 6 位大写字母数字；收到别的样子一律不拆（编号会拼进文件夹名，不能带路径）。
ID_PATTERN = re.compile(r"[0-9A-Z]{6}")


def load(cloud: pathlib.Path):
    for path in sorted(cloud.glob("v*/*/*.json.gz")):
        try:
            o = json.loads(gzip.decompress(path.read_bytes()).decode("utf-8"))
        except (OSError, ValueError) as e:
            print(f"跳过坏文件 {path}: {e}", file=sys.stderr)
            continue
        if o.get("format") != "cyime-feedback" or not isinstance(o.get("id"), str):
            continue
        if not ID_PATTERN.fullmatch(o["id"]):
            print(f"跳过编号不对的反馈 {path}: {o['id'][:20]!r}", file=sys.stderr)
            continue
        yield path, o


def folder_name(o) -> str:
    day = str(o.get("sent", ""))[:10].replace("-", "")
    return f"{day if day.isdigit() and day.isascii() else '00000000'}-{o['id']}"


def inside(out: pathlib.Path, target: pathlib.Path) -> bool:
    """目标文件夹必须就是 out 下面的一层，不是链接。"""
    return target.resolve().parent == out.resolve() and not target.is_symlink()


def write_one(o, target: pathlib.Path):
    target.mkdir(parents=True)
    device = o.get("device") or {}
    logs = o.get("logs") or []
    lines = [f"# 问题反馈 {o['id']}", "",
             f"- 发出：{o.get('sent', '')}（UTC）　版本：{o.get('app', '')}　报告人编号：{o.get('writer', '')}", "",
             "## 出了什么问题", "", str(o.get("problem", "")).strip(), ""]
    if str(o.get("steps", "")).strip():
        lines += ["## 怎么弄出来的", "", str(o["steps"]).strip(), ""]
    lines += ["## 机型和系统", "", "| 项 | 值 |", "|---|---|"]
    lines += [f"| {k} | {str(v).replace('|', '/')} |" for k, v in device.items()]
    lines += ["", f"## 日志（{len(logs)} 段）", ""]
    for i, p in enumerate(logs, 1):
        name = f"log-{i}.txt"
        (target / name).write_text(p.get("text", ""), encoding="utf-8")
        crash = f"　{p['crash']}" if p.get("crash") else ""
        lines.append(f"- [{name}]({name})　{MODES.get(p.get('mode'), p.get('mode'))}　{p.get('start', '')} ～ {p.get('end', '')}{crash}"
                     f"　{p.get('text', '').count(chr(10))} 行")
    if not logs:
        lines.append("（没带日志）")
    lines += ["", f"键盘设置 {len(o.get('settings') or {})} 项：[settings.tsv](settings.tsv)", ""]
    (target / "report.md").write_text("\n".join(lines), encoding="utf-8")
    (target / "settings.tsv").write_text(
        "".join(f"{k}\t{v}\n" for k, v in sorted((o.get("settings") or {}).items())), encoding="utf-8")
    (target / "raw.json").write_text(json.dumps(o, ensure_ascii=False, indent=1), encoding="utf-8")


def write_index(out: pathlib.Path, reports):
    by_writer = {}
    for o in sorted(reports, key=lambda o: o.get("sent", "")):
        by_writer.setdefault(o.get("writer"), []).append(o["id"])
    rows = ["# 问题反馈", "", f"共 {len(reports)} 份，新的在前。", "",
            "| 编号 | 发出（UTC） | 版本 | 机型 | 问题 | 日志 | 这个人的第几份 |", "|---|---|---|---|---|---|---|"]
    for o in sorted(reports, key=lambda o: o.get("sent", ""), reverse=True):
        problem = " ".join(str(o.get("problem", "")).split())
        problem = (problem[:40] + "…") if len(problem) > 40 else problem
        nth = by_writer[o.get("writer")].index(o["id"]) + 1
        model = str((o.get("device") or {}).get("机型", "")).split("（")[0]
        rows.append(f"| [{o['id']}]({folder_name(o)}/report.md) | {o.get('sent', '')[:16].replace('T', ' ')} | {o.get('app', '')} "
                    f"| {model.replace('|', '/')} | {problem.replace('|', '/')} | {len(o.get('logs') or [])} 段 "
                    f"| {nth} / {len(by_writer[o.get('writer')])} |")
    (out / "index.md").write_text("\n".join(rows) + "\n", encoding="utf-8")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--cloud", type=pathlib.Path, default=DEFAULT_CLOUD)
    ap.add_argument("--out", type=pathlib.Path, default=DEFAULT_OUT)
    args = ap.parse_args(argv)
    if not args.cloud.is_dir():
        print(f"问题反馈：还没有收到（{args.cloud} 不存在）")
        return 0
    args.out.mkdir(parents=True, exist_ok=True)
    reports, new = [], []
    for _, o in load(args.cloud):
        reports.append(o)
        target = args.out / folder_name(o)
        if not inside(args.out, target):
            print(f"跳过：{target} 不在 {args.out} 里", file=sys.stderr)
            continue
        if not target.exists():
            write_one(o, target)
            new.append(o["id"])
    write_index(args.out, reports)
    print(f"问题反馈：共 {len(reports)} 份，新的 {len(new)} 份" + (f"：{'、'.join(new)}" if new else "") + f" → {args.out / 'index.md'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
