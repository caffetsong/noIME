"""学习门禁里公开的那一半，不用手机、不用任何人的学习记录，在普通 Linux 上约一分钟。

scripts/learning_gate.py 有两种回放：一种要用本人的真实学习记录（私人数据，只在他的电脑上），一种用预置用户词库
（fixtures/user_dict_seed_20261009.userdb.txt，随机选的词，不含任何人的数据）。这里只做后一种：同样的 130 段聊天、
同样的打字步骤（host_replay/SeedReplay.java），用门禁自己的 score_seed 打分，再和回执里上次发版的数字比。

**它不是发版回执**：不写 scripts/learning_gate_receipt.json，真实学习记录那一半仍要在本人电脑上跑。

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录（编引擎、备词库和模型），然后
    python3 tools/ime_lab/seed_check.py 工作目录
退出码 0 = 三种布局都过。
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import learning_gate  # noqa: E402

FIXTURES = ROOT / "tools/ime_lab/fixtures"
SEED = FIXTURES / "user_dict_seed_20261009.userdb.txt"
LAYOUTS = (("26键", "rime_ice"), ("14键", "pinyin_14jian"), ("九键", "t9_pinyin"))


def replay(work: Path, run: Path, cases: Path, schema: str, seeded: bool) -> Path:
    output = run / f"{schema}-{'seeded' if seeded else 'fresh'}.jsonl"
    user = run / "user"  # 回放会写用户目录，每次用新的一份
    shutil.copytree(work / "tpl", user, symlinks=True)
    libraries = json.loads((work / "paths.json").read_text(encoding="utf-8"))
    env = {**os.environ, "LC_ALL": "C.UTF-8", "LD_LIBRARY_PATH": ":".join(libraries.values())}
    command = ["java", "-Xmx2g", "-Dfile.encoding=UTF-8", "-cp", str(work / "classes"), "SeedReplay",
               libraries["engine"], str(user), schema, str(cases), str(output)] + ([str(SEED)] if seeded else [])
    result = subprocess.run(command, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    shutil.rmtree(user)
    if result.returncode:
        raise SystemExit(f"{schema} 回放失败：\n" + result.stdout.decode("utf-8", "replace")[-2000:])
    return output


def main() -> int:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    work = Path(sys.argv[1]).resolve()
    receipt = json.loads((ROOT / learning_gate.RECEIPT).read_text(encoding="utf-8"))["layouts"]
    picks = learning_gate.load_seed_picks(SEED)
    corpus = json.loads((FIXTURES / "daily_chat_20261003.json").read_text(encoding="utf-8"))["cases"]
    passed = True
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run = Path(directory)
        cases = run / "cases.tsv"
        cases.write_text("".join(f"{c['id']}\t{c['text']}\t{' '.join(c['pinyin'])}\n" for c in corpus), encoding="utf-8")
        for name, schema in LAYOUTS:
            fresh, seeded = (learning_gate.load_first_choices(replay(work, run, cases, schema, s)) for s in (False, True))
            result, before = learning_gate.score_seed(fresh, seeded, picks), receipt[name]["seed"]
            passed = passed and result["passed"]
            print(f"{name} {'过' if result['passed'] else '没过'}：{result['events']} 处里新装首选对 "
                  f"{sum(rank == 1 for rank, _, _ in fresh.values())}，带预置词库被顶掉 {result['lost']}（回执 {before['lost']}）、"
                  f"变对 {result['won']}（回执 {before['won']}）")
            for label, count in result["lostTo"].items():
                print(f"    {label} {count} 处" + ("  ← 不许" if label in result["lostToFewPicks"] else ""))
    print("只是公开的那一半；发版前仍要在本人电脑上跑完整的 scripts/learning_gate.py")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
