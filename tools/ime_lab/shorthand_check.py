"""整句里夹着简拼（我们 = wm、为什么 = wsm，最后一个字只打声母）停一下首选要对，全打全的句子不许被读成简拼：26 键、14 键、九键，
真引擎，约一分钟。

2026-12-25。以前 14 键、九键上「按键能读成拼全的音节」就把首字母的读法整个剪掉（14 键的 qs 是 wa，九键的 sm 是 po），
一句里只要有一个词打首字母，停一下首选多半是乱的。现在停一下另拼一遍留着首字母读法的句子（T9ShorthandSentences），一起挑。
  夹简拼      停一下排第一
  打全的      照旧排第一（「那具体……」的 na 不读成 不是）

用法：先跑一次 host_replay/cloud_setup.sh 仓库 工作目录，然后
    python3 tools/ime_lab/shorthand_check.py 工作目录
退出码 0 = 全过。只读工作目录里的 tpl，用户目录每次新建。
"""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile

from learning_effect import LAYOUTS
import mixed_word_check as probe

ALL = "26键 14键 九键"
# 缩过的音节只写声母。
SHORT = [("wm mingtian qu nali chifan", "我们明天去哪里吃饭", "26键 14键"), ("ta s'm shihou huilai", "他什么时候回来", ALL), ("zhege dongxi z'm yong", "这个东西怎么用", "26键 14键"),
         ("wo j't xiawu youdian shi", "我今天下午有点事", "26键 九键"), ("ni x'z zai nali", "你现在在哪里", "26键 14键"),
         ("wo bu z'd zenme zuo", "我不知道怎么做", ALL), ("mingtian xiawu y'q qu kan dianying", "明天下午一起去看电影", ALL),
         ("n'k'y bang wo na yixia kuaidi ma", "你可以帮我拿一下快递吗", "26键 14键"),
         ("wanshang yiqi chifan b", "晚上一起吃饭吧", "26键 14键"), ("wo yijing dao jia l", "我已经到家了", ALL),
         ("ni zenme hai mei shuijiao n", "你怎么还没睡觉呢", "26键 14键"), ("zhege zhoumo ni you shijian m", "这个周末你有时间吗", "26键 14键"),
         ("women yiqi qu kan dianying b", "我们一起去看电影吧", "26键 14键"), ("jintian tianqi zhen buc", "今天天气真不错", ALL),
         ("wo ye kang", "我也看过", "26键 14键"), ("mama rang wo zaodian huij", "妈妈让我早点回家", ALL),
         ("wo yijing z'd le", "我已经知道了", "26键 14键"), ("tamen shenme shihou k's shangke", "他们什么时候开始上课", ALL),
         ("wo juede h's zhege haokan", "我觉得还是这个好看", ALL), ("h's zhege haokan", "还是这个好看", "26键 九键")]
# 打全的：短音节（那、哇、把）在 14 键、九键上也是两个声母。
FULL = [("na wo xian zou le", "那我先走了", ALL), ("na women mingtian jian", "那我们明天见", ALL), ("wa zhege hao piaoliang", "哇这个好漂亮", ALL),
        ("na tamen shenme shihou lai", "那他们什么时候来", ALL), ("ba men guan shang", "把门关上", ALL), ("ni ba dongxi fang nali le", "你把东西放哪里了", ALL),
        ("wo he ta yiqi qu", "我和他一起去", ALL), ("mingtian jiu yao kaoshi le", "明天就要考试了", ALL), ("ni chi le ma", "你吃了吗", ALL),
        ("xiawu wo qu jie ni", "下午我去接你", ALL), ("da dianhua gei wo", "打电话给我", ALL), ("ta ye bu zhidao", "他也不知道", ALL),
        # 最后一个键单独也是字（九键 6 是 哦），猜的「吗、呢」只跟在后面。
        ("ta de zhiye shi yanyuan o", "他的职业是演员哦", "九键"), ("zhe ge jingdian bu shou menpiao o", "这个景点不收门票哦", "九键")]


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
            for reading, text, where in SHORT + FULL:
                if name in where:
                    rows += ["C", f"M\t1\t{keys(reading.replace(" ", "").replace("'", ""))}\t{text}"]
            for row in probe.run(work, run_dir, schema, "\n".join(rows) + "\n"):
                count += 1
                if not 1 <= int(row[4]) <= int(row[1]):
                    bad += 1
                    print(f"{name} {row[2]} 的「{row[3]}」排第 {row[4]}，应排前 {row[1]}：{row[5]}")
                elif "-v" in sys.argv:
                    print(name, *row[2:], sep="\t")
    print(f"{count - bad} / {count} 条对")
    return 1 if bad else 0


if __name__ == "__main__":
    raise SystemExit(main())
