"""一段一段打的时候，两三个字拼出来的说法（地址是、景点吗、首歌是）停一下要能当首选：26 键、14 键、九键，真引擎，约一分钟。

2026-12-24。以前停一下按前文重挑首选，只在候选栏里已有的词里挑；九键短输入只显示一句，字母键盘有词典词读得通时根本不拼句子，
所以「这个景点的｜地址是」14 键出「辅助式」，想要的翻多少页都没有。现在没显示的几句也交给挑首选那一步（t9_unlisted.h）。看三件事：
  想要的      接着前文打，停一下排第一
  不乱换      词典词本来就对的，照旧排第一；没挑中的拼句不多占候选栏
  学得会      动手改选过的词，同样的前文下次排第一
  不消失      打字时看见的首选被换下来以后，还排在前三
  翻得到      词典里没有的说法（没关火、有点懒）不当首选，也要排在读满所有键的词后面，不能哪一页都没有；选两次以后排第一

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/piece_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from learning_effect import LAYOUTS
import mixed_word_check as probe

ALL = "26键 14键 九键"
# 前文、拼音、说法、哪几种键盘。
FIRST = [("这个景点的", "dizhishi", "地址是", ALL), ("他们家人均", "xiaofeishi", "消费是", ALL),
         ("附近有什么好吃的", "canguanya", "餐馆呀", ALL), ("我想知道这个景点的", "youwanshichang", "游玩时长", ALL),
         ("周边还有其他", "jingdianma", "景点吗", "九键"), ("那么周边的景点有", "naxiene", "哪些呢", "九键"),
         ("你可以帮我找", "geanpai", "个安排", "26键 九键"), ("而且这", "shougeshi", "首歌是", "九键")]
# 前面什么都没有，或者逗号后面。
START = [("", "jiageshi", "价格是", "26键 14键"), ("", "nadangshi", "那当时", "26键 14键"), ("", "gongsishi", "公司是", "14键"),
         ("你好，", "jiudianshi", "酒店是", "26键 14键")]
# 前面没有字时，几个单字拼出来的人名、碎片（开哥、手哥、艺兴、古耐）不压着词库里更常用的词；数字后面照旧（3 天了），自己选过的照旧。
ALONE = [("", code, word, "九键") for code, word in (("laige", "来个"), ("shouge", "首歌"), ("zixing", "自行"), ("huobi", "货币"),
         ("gonghui", "工会"), ("jvlie", "剧烈"), ("menglie", "猛烈"), ("dange", "单个"), ("huohua", "火花"), ("nitu", "泥土"))]
ALONE += [("明天要去3", "tianle", "天了", "九键")]
KEPT = [("", "buyiding", "不一定", ALL), ("", "youmeiyou", "有没有", ALL), ("", "naliyou", "哪里有", "26键"),
        ("我们明天", "xiawu", "下午", "26键 14键"), ("他是一个", "yanyuan", "演员", ALL),
        ("今天晚上", "chishenme", "吃什么", ALL), ("我们一起去", "tushuguan", "图书馆", ALL),
        ("你们学校的", "yundonghui", "运动会", ALL), ("这个周末去", "dongwuyuan", "动物园", ALL)]

# 打字时排第一、停一下被换下来的那句，还要翻得到（以前整个从候选里消失），排前三。
SEEN = [("很好，多谢。另外", "womenhaiding", "我们还定", "14键"), ("你好，我想问一下", "youshenmetuijiancai", "有什么推荐才", "14键"),
        ("你好，我想问一下", "zhoubiandecanguanyou", "周边的参观有", "14键"), ("抱歉，", "fujinbing", "附近并", "14键"),
        ("", "zhoubianbing", "周边并", "14键")]

# 词典里没有的说法，不是首选也要翻得到（2026-12-25，以前哪一页都没有）。
LISTED = [("", "meiguanhuo", "没关火", ALL), ("", "youdianlan", "有点懒", "26键 14键"), ("", "tarangwo", "他让我", "26键 14键"),
          ("", "tousuwo", "投诉我", "九键"), ("", "ninazou", "你拿走", ALL), ("", "zuonaer", "坐哪儿", ALL)]


def main() -> int:
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    work, bad, count = Path(sys.argv[1]).resolve(), 0, 0
    with tempfile.TemporaryDirectory(dir=work) as directory:
        run_dir = Path(directory)
        (run_dir / "classes").mkdir()
        subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(run_dir / "classes"),
                        str(probe.ROOT / "tools/ime_lab/android_replay/RimeEngine.java"),
                        str(probe.ROOT / "tools/ime_lab/host_replay/LearnScriptProbe.java")], check=True, stderr=subprocess.DEVNULL)
        for name, (schema, keys) in LAYOUTS.items():
            rows = []
            for left, reading, text, where in FIRST + START + ALONE + KEPT:
                if name in where:
                    rows += ["C" + "\t" * bool(left) + left, f"M\t1\t{keys(reading)}\t{text}"]
            for left, reading, text, where in SEEN:
                if name in where:
                    rows += ["C" + "\t" * bool(left) + left, f"M\t3\t{keys(reading)}\t{text}"]
            for left, reading, text, where in LISTED:
                if name in where:
                    code = keys(reading)
                    rows += ["C" + "\t" * bool(left) + left, f"M\t12\t{code}\t{text}", f"R\t2\t{code}\t{text}", f"M\t1\t{code}\t{text}"]
            # 动手选过两次别的词，同样的前文下次就是它（前文要是在这里打的，选词记录才按它记）。
            code = keys("dizhishi")
            rows += ["C\t这个", f"T\t{keys('jingdian')}\t景点", "C\t这个景点", f"R\t2\t{code}\t地质师",
                     "C\t这个景点", f"M\t1\t{code}\t地质师"]
            if name == "九键":
                rows += ["C", f"R\t2\t{keys('kaige')}\t开哥", "C", f"M\t1\t{keys('kaige')}\t开哥"]
            for row in probe.run(work, run_dir, schema, "\n".join(rows) + "\n"):
                count += 1
                if not 1 <= int(row[4]) <= int(row[1]):
                    bad += 1
                    print(f"{name} {row[2]} 的「{row[3]}」排第 {row[4]}，应排前 {row[1]}：{row[5]}")
                elif "-v" in sys.argv:
                    print(name, *row[2:], sep="\t")
        # 滑出过一个字母、左栏选过读音以后，翻得到的说法也要合得上（PieceListProbe.java）。
        subprocess.run([str(work / "hostcache/dependencies/javac"), "-d", str(run_dir / "classes"),
                        str(probe.ROOT / "tools/ime_lab/android_replay/RimeEngine.java"),
                        str(probe.ROOT / "tools/ime_lab/host_replay/PieceListProbe.java")], check=True, stderr=subprocess.DEVNULL)
        libraries, user = json.loads((work / "paths.json").read_text(encoding="utf-8")), run_dir / "fixed"
        shutil.copytree(work / "tpl", user, symlinks=True)
        result = subprocess.run(["java", "-Dfile.encoding=UTF-8", "-cp", str(run_dir / "classes"), "PieceListProbe",
                                 libraries["engine"], str(user)], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                env={**os.environ, "LC_ALL": "C.UTF-8", "LD_LIBRARY_PATH": ":".join(libraries.values())})
        rows = [row for row in result.stdout.decode("utf-8", "replace").splitlines() if row[:5] in ("PASS ", "FAIL ")]
        failed = [row for row in rows if row.startswith("FAIL")]
        count, bad = count + 8, bad + len(failed) + 8 - len(rows)
        print(*failed, sep="\n", end="\n" * bool(failed))
    print(f"{count - bad} / {count} 条对")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
