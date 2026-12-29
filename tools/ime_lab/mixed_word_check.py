"""字母加汉字的词（装B、J盘、B站）和只打了末音节声母的中文词谁在前：26 键全拼、小鹤双拼（开双拼简拼），真引擎，约半分钟。

2026-12-22 群友：zhuangb 首选是装B，jpj 首选是 J盘，装备、姐姐选过多少次都没用。规则在 librime_jni/mixed_word_rank.h。
看三件事：大家认得的混合词打全了仍是首选；几乎没人用的不压常用词，选过的中文词在它前面；混合词自己也学得会、改得回来。

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/mixed_word_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
FLYPY = "double_pinyin_flypy"
# 编码、词、最多排第几。
FULL = [("bzhan", "B站", 1), ("txu", "T恤", 1), ("cluo", "C罗", 1), ("bchao", "B超", 1), ("cpan", "C盘", 1), ("qbi", "Q币", 5),
        ("zhuangb", "装备", 1), ("jpan", "键盘", 1), ("weid", "味道", 1), ("jiaq", "假期", 1),
        ("zhuangb", "装B", 6), ("jpan", "J盘", 6),
        # 12-26：读不通的英文以前拆成单个字母当字（帮我打开我I放I、把这个发I了删掉），压在对的前面。
        ("bangwodakaiwifi", "帮我打开WiFi", 1), ("bazhegefileshandiao", "把这个file删掉", 1)]
DOUBLE = [("bvj", "B站", 1), ("txu", "T恤", 1), ("clo", "C罗", 1), ("bic", "B超", 1), ("dav", "大V", 1), ("qbi", "Q币", 1),
          ("cpj", "C盘", 1), ("vlb", "装备", 1), ("jpj", "姐姐", 1), ("dzb", "都不", 1), ("wwd", "味道", 1),
          ("vlb", "装B", 6), ("jpj", "J盘", 6)]


def script(cases, learned: list[str]) -> str:
    # 中英混输关着时冷门混合词本来就不出，所以打开了量。
    rows = ["O\tcyime_mixed_input\t1"] + [f"M\t{most}\t{keys}\t{text}" for keys, text, most in cases] + learned
    return "\n".join(rows) + "\n"


def abbreviations(user: Path) -> None:
    """双拼简拼打开时 SpellingPatches.abbreviationRules 写的那一段（小鹤的 zh ch sh 在 v i u）。"""
    schema = (user / f"{FLYPY}.schema.yaml").read_text(encoding="utf-8")
    block = re.search(r"(?ms)^speller:.*?^  algebra:\n((?:    .*\n|\s*#.*\n)+)", schema).group(1)
    rules = [line for line in block.splitlines() if line.startswith("    - ")]
    first = [r"abbrev/^([a-z]).*$/$1#/", "abbrev/^zh.+$/v#/", "abbrev/^ch.+$/i#/", "abbrev/^sh.+$/u#/"]
    lines = [f'    - "{rule}"' for rule in first] + rules + ['    - "xform/#$//"']
    (user / f"{FLYPY}.custom.yaml").write_text('patch:\n  "speller/algebra":\n' + "\n".join(lines) + "\n", encoding="utf-8")


def run(work: Path, run_dir: Path, schema: str, text: str) -> list[list[str]]:
    user = run_dir / schema
    shutil.copytree(work / "tpl", user, symlinks=True, ignore=shutil.ignore_patterns("*.userdb"))
    if schema == FLYPY:
        shutil.rmtree(user / "build", ignore_errors=True)
        settings = user / "default.custom.yaml"
        settings.write_text(settings.read_text(encoding="utf-8").replace(
            "    - schema: rime_ice\n", f"    - schema: rime_ice\n    - schema: {FLYPY}\n"), encoding="utf-8")
        abbreviations(user)
    libraries = json.loads((work / "paths.json").read_text(encoding="utf-8"))
    env = {**os.environ, "LC_ALL": "C.UTF-8", "LD_LIBRARY_PATH": ":".join(libraries.values())}
    java = ["java", "-Xmx2g", "-Dfile.encoding=UTF-8", "-cp"]
    if schema == FLYPY:  # 换过拼写规则，先部署
        subprocess.run(java + [str(work / "classes"), "SeedReplay", libraries["engine"], str(user), "deploy"], env=env,
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    lines, output = run_dir / f"{schema}.tsv", run_dir / f"{schema}.out"
    lines.write_text(text, encoding="utf-8")
    subprocess.run(java + [str(run_dir / "classes"), "LearnScriptProbe", libraries["engine"], str(user), schema, str(lines),
                           str(output)], env=env, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return [line.split("\t") for line in output.read_text(encoding="utf-8").splitlines() if line.startswith("M\t")]


def main() -> int:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    work, bad, count = Path(sys.argv[1]).resolve(), 0, 0
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run_dir = Path(directory)
        (run_dir / "classes").mkdir()
        subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(run_dir / "classes"),
                        str(ROOT / "tools/ime_lab/android_replay/RimeEngine.java"),
                        str(ROOT / "tools/ime_lab/host_replay/LearnScriptProbe.java")], check=True, stderr=subprocess.DEVNULL)
        # 选一次装B 不翻过来；一直选到了前面；再选几次装备回得来。
        full = ["R\t1\tzhuangb\t装B", "M\t1\tzhuangb\t装备", "R\t15\tzhuangb\t装B", "M\t1\tzhuangb\t装B",
                "R\t10\tzhuangb\t装备", "M\t1\tzhuangb\t装备"]
        # 自己选过的名字夹着英文打，停一下不许被更常见的同音字顶掉（王子选的WiFi）。
        full += ["R\t2\twangzixuan\t王梓萱", "R\t2\txiaoyuanzi\t小圆籽", "M\t1\twangzixuandewifi\t王梓萱的WiFi",
                 "M\t1\txiaoyuanzikanlezhegevideo\t小圆籽看了这个video"]
        # 双拼：打全学过的几个词，只打末音节的声母时都在 J盘 前面。
        double = [f"R\t3\t{keys}\t{text}" for keys, text in (("jpjp", "姐姐"), ("jpjt", "解决"), ("jpju", "结局"))]
        double += ["M\t3\tjpj\t姐姐", "M\t3\tjpj\t解决", "M\t3\tjpj\t结局"]
        for name, schema, text in (("26键", "rime_ice", script(FULL, full)), ("小鹤双拼", FLYPY, script(DOUBLE, double))):
            for _, most, keys, word, place, first in run(work, run_dir, schema, text):
                count += 1
                if not 1 <= int(place) <= int(most):
                    bad += 1
                    print(f"{name} {keys} 的「{word}」排第 {place}，应在前 {most}：{first}")
    print(f"{count - bad} / {count} 条对")
    return 1 if bad or count != len(FULL) + len(DOUBLE) + 8 else 0


if __name__ == "__main__":
    raise SystemExit(main())
