"""九键常用双字词排第几：常用词不能被少见切分压到后面（2026-12-21「5324 打不出可爱」）。

起因：群友九键按 5324 想打「可爱」，整页候选都没有。查下来新装引擎上「可爱」就是第一个，他手机上是被
旧版长按删除写进了屏蔽名单（见 DEVELOPMENT.md）。但「常用词打不出来」这一类要有人一直看着：这里把词库里
最常用的双字词（每串数字只取最常用的那个词）逐个在新装引擎上按一遍，要求排进前 LIMIT 名；已知排得靠后的
（同一串数字也能读成一个整音节、单字排到了前面，例如西安 9426）记在基线里，只许变好、不许变差。

三步：
  python tools/ime_lab/common_word_rank.py make --dict <rime_ice/cn_dicts/base.dict.yaml> --output CASES.tsv
  python tools/ime_lab/common_word_rank.py run --run <t9_replay run 的输出目录> --cases CASES.tsv --output OUT.tsv
  python tools/ime_lab/common_word_rank.py check --results OUT.tsv --baseline BASELINE.json [--edition 名字]

run 用 t9_replay.py run 已经编好、部署好的那一份引擎和资源（只复制它的 native-run/user，不碰原目录，不用手机上的数据），
只按键、不上屏、不学习。有没有整句模型（t9_ngram.lm）排序不同，基线按版本分开记，并记下模型的 sha256：
换了模型要重新记基线，不能拿别的模型的基线来比。只用标准库。
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
LIMIT = 3
KEYMAP = {letter: str(digit) for digit, letters in
          enumerate(("abc", "def", "ghi", "jkl", "mno", "pqrs", "tuv", "wxyz"), 2) for letter in letters}


def digits(pinyin):
    return "".join(KEYMAP[letter] for letter in pinyin.replace(" ", ""))


def dictionary_rows(path):
    """(词, 拼音, 权重)：只要两个字、两个音节、带权重的行。"""
    body = False
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            if line.startswith("..."):
                body = True
                continue
            if not body or line.startswith("#"):
                continue
            fields = line.rstrip("\n").split("\t")
            if len(fields) < 3 or len(fields[0]) != 2 or len(fields[1].split()) != 2:
                continue
            if not all(letter in KEYMAP for letter in fields[1].replace(" ", "")):
                continue
            try:
                weight = int(fields[2])
            except ValueError:
                continue
            yield fields[0], fields[1], weight


def make_cases(rows, count):
    """每串数字只留权重最高的那个词（同一串数字的别的词排在它后面是对的），再按权重取前 count 个。"""
    best = {}
    for text, pinyin, weight in rows:
        code = digits(pinyin)
        if code not in best or weight > best[code][2]:
            best[code] = (text, pinyin, weight)
    ranked = sorted(best.items(), key=lambda item: (-item[1][2], item[0]))[:count]
    return [(code, text, pinyin) for code, (text, pinyin, _) in ranked]


def read_results(path):
    results = {}
    with open(path, encoding="utf-8") as stream:
        for line in stream:
            if not line.strip():
                continue
            code, text, rank, top = (line.rstrip("\n").split("\t") + [""])[:4]
            results[code + "\t" + text] = dict(code=code, text=text, rank=int(rank), top=top)
    return results


def evaluate(results, edition, limit=LIMIT):
    """edition：{"model_sha256": ..., "known": {"数字串\\t词": 当前名次}}。返回 (问题, 变好)。"""
    known = edition.get("known", {})
    problems, improved = [], []
    for key in sorted(set(known) - set(results)):
        problems.append(f"基线里的 {key.replace(chr(9), ' ')} 这次没有按")
    for key, item in sorted(results.items()):
        rank, label = item["rank"], f"{item['code']} {item['text']}"
        if key in known:
            before = known[key]
            if rank < 0 or rank > before:
                problems.append(f"{label}：排第 {rank}，基线第 {before}（前几个：{item['top']}）")
            elif rank < before:
                improved.append(f"{label}：第 {before} → 第 {rank}")
        elif rank < 0 or rank > limit:
            problems.append(f"{label}：排第 {rank}，应在前 {limit}（前几个：{item['top']}）")
    return problems, improved


def file_sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def model_sha256(user_dir):
    model = Path(user_dir) / "t9_ngram.lm"
    return file_sha256(model) if model.is_file() else None


def run_probe(run_dir, cases, output):
    run_dir = Path(run_dir).resolve()
    build = json.loads((run_dir / "build-result.txt").read_text(encoding="utf-8").strip().splitlines()[-1])
    source_user = run_dir / "native-run/user"
    if not (source_user / "build/t9_pinyin.schema.yaml").is_file():
        raise ValueError("不是跑完的 t9_replay 输出目录（没有已部署的 native-run/user）：" + str(run_dir))
    with tempfile.TemporaryDirectory(prefix="cyime-word-rank-") as scratch:
        scratch = Path(scratch)
        user = scratch / "user"
        # 只用副本：探针不上屏、不学习，但引擎打开时仍会写日志和用户词库文件。
        shutil.copytree(source_user, user, ignore=shutil.ignore_patterns("*.userdb", "logs"))
        classes = scratch / "classes"
        classes.mkdir()
        subprocess.run([build.get("javac", "javac"), "-encoding", "UTF-8", "-nowarn", "-d", str(classes),
                        str(HERE / "android_replay/RimeEngine.java"),
                        str(HERE / "host_replay/CommonWordRankProbe.java")], check=True)
        subprocess.run([build.get("java", "java"), "-Dfile.encoding=UTF-8", "-cp", str(classes), "CommonWordRankProbe",
                        build["library_dir"], str(user), str(Path(cases).resolve()), str(Path(output).resolve())],
                       check=True, stderr=subprocess.DEVNULL)
    return model_sha256(source_user)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    make = commands.add_parser("make", help="从词库生成要按的词")
    make.add_argument("--dict", type=Path, required=True)
    make.add_argument("--count", type=int, default=3000)
    make.add_argument("--output", type=Path, required=True)
    run = commands.add_parser("run", help="在 t9_replay 部署好的引擎上逐个按")
    run.add_argument("--run", type=Path, required=True)
    run.add_argument("--cases", type=Path, required=True)
    run.add_argument("--output", type=Path, required=True)
    check = commands.add_parser("check", help="和基线比")
    check.add_argument("--results", type=Path, required=True)
    check.add_argument("--baseline", type=Path, required=True)
    check.add_argument("--edition", help="基线里的版本名；不给时按结果旁边记下的整句模型 sha256 找")
    check.add_argument("--model-sha256", help="这次用的整句模型 sha256（没有模型写 none）；run 会把它写在结果旁边")
    args = parser.parse_args(argv)
    if args.command == "make":
        cases = make_cases(dictionary_rows(args.dict), args.count)
        with open(args.output, "w", encoding="utf-8") as stream:
            stream.write("# 数字串\t词\t拼音（common_word_rank.py make 生成，每串数字只取词库里最常用的双字词）\n")
            for case in cases:
                stream.write("\t".join(case) + "\n")
        print(f"{len(cases)} 个词 -> {args.output}")
        return 0
    if args.command == "run":
        sha = run_probe(args.run, args.cases, args.output)
        Path(str(args.output) + ".model").write_text((sha or "none") + "\n", encoding="utf-8")
        print(json.dumps({"output": str(args.output), "model_sha256": sha}, ensure_ascii=False))
        return 0
    baseline = json.loads(args.baseline.read_text(encoding="utf-8"))
    sha = args.model_sha256
    marker = Path(str(args.results) + ".model")
    if sha is None and marker.is_file():
        sha = marker.read_text(encoding="utf-8").strip()
    if args.edition:
        name = args.edition
    else:
        matches = [key for key, value in baseline["editions"].items() if (value.get("model_sha256") or "none") == sha]
        if len(matches) != 1:
            print(f"基线里没有整句模型 {sha} 对应的版本，先重新记基线（不能拿别的模型的基线来比）", file=sys.stderr)
            return 2
        name = matches[0]
    edition = baseline["editions"][name]
    if sha is not None and (edition.get("model_sha256") or "none") != sha:
        print(f"{name} 的基线是整句模型 {edition.get('model_sha256')} 记的，这次是 {sha}", file=sys.stderr)
        return 2
    results = read_results(args.results)
    problems, improved = evaluate(results, edition, baseline.get("limit", LIMIT))
    ranks = [item["rank"] for item in results.values()]
    print(f"{name}：{len(results)} 个词，第一 {sum(r == 1 for r in ranks)}，前 {baseline.get('limit', LIMIT)} "
          f"{sum(0 < r <= baseline.get('limit', LIMIT) for r in ranks)}，已知靠后 {len(edition.get('known', {}))}")
    for line in improved:
        print("变好：" + line + "（可以把基线改成新名次）")
    for line in problems:
        print("不过：" + line)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
