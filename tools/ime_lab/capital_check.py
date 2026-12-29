"""中文 26 键、小鹤双拼里带大写字母打的东西出不出得来（pH、mL、PayPal、怕T），真引擎，约半分钟。

2026-12-26 #1298：邻键纠错开着（默认），打 p、Shift+H，候选里有「噢H」（p 当成按偏的 o），pT、pHs 的首选就是它；
关着中英混输（默认）时，不常见的英文按大小写打全了也不出（PayPal 首选是「P呀P阿里」）；单位只有 GHz、pH。
规则在 librime_jni/candidate_policy.cc 的 TypedWithCapitals、InitialReadAsVowel，单位表 app/data/cyime_units.txt。
小写打的不许变：冷门英文照旧不出，ml、kw 照旧是中文。

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/capital_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile

from mixed_word_check import FLYPY, ROOT, run

# 编码、词、最多排第几（0 = 前五个里不许有）。
FULL = [("pH", "pH", 1), ("pH", "噢H", 0), ("pT", "怕T", 1), ("pHs", "怕H是", 1), ("pHhao", "怕H好", 1), ("pHzhi", "pH值", 1),
        ("sT", "是T", 1), ("sT", "啊", 0), ("nihaoH", "你好H", 1), ("woyaopT", "我要跑T", 3),
        ("mL", "mL", 1), ("kW", "kW", 1), ("kWh", "kWh", 1), ("dB", "dB", 1), ("mAh", "mAh", 1), ("MB", "MB", 1),
        ("GB", "GB", 1), ("KB", "KB", 1), ("TB", "TB", 1), ("Hz", "Hz", 1), ("mmHg", "mmHg", 1), ("GHz", "GHz", 1), ("mL", "没L", 2),
        ("Nintendo", "Nintendo", 1), ("PayPal", "PayPal", 1), ("LaTeX", "LaTeX", 1), ("mRNA", "mRNA", 1),
        ("HTTPS", "HTTPS", 1), ("MV", "MV", 1), ("OK", "OK", 1), ("iPhone", "iPhone", 1),
        ("ml", "买了", 1), ("ml", "mL", 0), ("kw", "kW", 0), ("db", "dB", 0), ("mb", "明白", 1), ("gb", "GB", 0), ("mb", "MB", 0), ("ph", "配合", 1), ("ph", "pH", 0),
        ("whose", "whose", 0), ("nintendo", "Nintendo", 0), ("ok", "ok", 1), ("google", "Google", 1)]
DOUBLE = [("mL", "mL", 1), ("kWh", "kWh", 1), ("PayPal", "PayPal", 1), ("Nintendo", "Nintendo", 1), ("paypal", "PayPal", 0)]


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
        for name, schema, cases in (("26键", "rime_ice", FULL), ("小鹤双拼", FLYPY, DOUBLE)):
            text = "".join(f"M\t{most}\t{keys}\t{word}\n" for keys, word, most in cases)
            for _, most, keys, word, place, first in run(work, run_dir, schema, text):
                count += 1
                good = not 1 <= int(place) <= 5 if most == "0" else 1 <= int(place) <= int(most)
                if not good:
                    bad += 1
                    print(f"{name} {keys} 的「{word}」排第 {place}，应{'不在前五' if most == '0' else '在前 ' + most}：{first}")
    print(f"{count - bad} / {count} 条对")
    return 1 if bad or count != len(FULL) + len(DOUBLE) else 0


if __name__ == "__main__":
    raise SystemExit(main())
