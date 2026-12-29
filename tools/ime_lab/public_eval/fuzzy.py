"""模糊音评测：按设置页的写法打开几组模糊音，并把用例的按键换成带口音的人打的（引擎、用例都不用另外准备）。

    python3 -I fuzzy.py on USERDIR z_zh,c_ch,s_sh,en_eng,in_ing [SCHEMAS]   写 <方案>.custom.yaml，之后要重新部署
    python3 -I fuzzy.py accent KEYS.tsv OUT.tsv flat|nasal|south|some        只换拼音和双拼键，想要的字不变

口音：flat 平翘舌不分，zh ch sh 一律打成 z c s；nasal 后鼻音打成前鼻音（ing→in、eng→en）；south 两样都有；
some 分得清、偶尔打混：碰得上的音节约三成打成另一个（两个方向，含 n/l），按用例编号和位置固定，每次一样。
ci.py 里：run 写 "fuzzy": "z_zh,…"、"accent": "flat"。
"""
import re
import sys
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from keys import flypy  # noqa: E402

# SpellingPatches.Fuzzy 的 penalized（fuzz/，每个音节 ln 0.5）。
GROUPS = {
    "z_zh": ["^zh/z", "^z([^h])/zh$1"], "c_ch": ["^ch/c", "^c([^h])/ch$1"], "s_sh": ["^sh/s", "^s([^h])/sh$1"],
    "n_l": ["^n/l", "^l/n"], "f_h": ["^f/h", "^h/f"], "r_l": ["^r/l", "^l/r"],
    "an_ang": ["(^|[^iu])ang$/$1an", "(^|[^iu])an$/$1ang"], "en_eng": ["eng$/en", "en$/eng"],
    "in_ing": ["ing$/in", "in$/ing"], "ian_iang": ["iang$/ian", "ian$/iang"], "uan_uang": ["uang$/uan", "uan$/uang"]}
SCHEMAS = "rime_ice,pinyin_14jian,double_pinyin_flypy,double_pinyin_flypy_14jian"
SYLLABLES = set("""a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu ca cai can cang cao ce cen
ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui
cun cuo da dai dan dang dao de dei den deng di dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang
fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo ha hai han hang hao he
hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai
kan kang kao ke ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie
lin ling liu long lou lu luan lun luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai
nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve o ou pa pai pan pang pao pei pen
peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng
ri rong rou ru ruan rui run ruo sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua
shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu
tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang
yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng
zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo""".split())
FLAT = [("^zh", "z"), ("^ch", "c"), ("^sh", "s")]
NASAL = [("ing$", "in"), ("eng$", "en")]
SOME = [("^zh", "z"), ("^ch", "c"), ("^sh", "s"), ("^z(?!h)", "zh"), ("^c(?!h)", "ch"), ("^s(?!h)", "sh"),
        ("ing$", "in"), ("eng$", "en"), ("in$", "ing"), ("en$", "eng"), ("^n", "l"), ("^l", "n")]
ACCENTS = {"flat": FLAT, "nasal": NASAL, "south": FLAT + NASAL, "some": SOME}


def spoken(syllable, accent, key):
    for i, (pattern, to) in enumerate(ACCENTS[accent]):
        if accent == "some" and zlib.crc32(f"{key}/{i}".encode()) % 10 >= 3:
            continue
        typed = re.sub(pattern, to, syllable, count=1)
        # 拼不出来的音节（zua、cua、den 这类）没人这么打，照原样。
        if typed != syllable and (typed in SYLLABLES or typed in ("zua", "cuang", "suang", "zuang", "sua")):
            syllable = typed
            if accent == "some":
                break
    return syllable


def accent(source, target, kind):
    lines = Path(source).read_text(encoding="utf-8").split("\n")
    out, changed, total = [lines[0]], 0, 0
    for line in lines[1:]:
        if not line:
            continue
        f = line.split("\t")
        said = [spoken(s, kind, f"{f[0]}/{i}") for i, s in enumerate(f[2].split("'"))]
        codes = [flypy(s) for s in said]
        total += 1
        if None not in codes and "'".join(said) != f[2]:
            changed += 1
            f[2], f[3] = "'".join(said), "".join(codes)
        out.append("\t".join(f))
    Path(target).write_text("\n".join(out) + "\n", encoding="utf-8")
    print(f"{kind}: {changed} / {total} 句的按键和原来不同")


def algebra_of(text):
    block = re.search(r"(?m)^speller:\n((?:[ #].*\n|\n)*)", text).group(1)
    rows = re.search(r"(?m)^  algebra:.*\n((?:    .*\n| *#.*\n|\n)*)", block).group(1)
    rules = []
    for row in rows.split("\n"):
        m = re.match(r"\s+- (.*)$", row)
        if not m or row.lstrip().startswith("#"):
            continue
        rule = m.group(1).strip()
        if rule[0] in "\"'":
            quote = rule[0]
            rule = rule[1:rule.index(quote, 1)]
        else:
            rule = re.sub(r"\s+#.*$", "", rule)
        rules.append(rule)
    return rules


def patch(user, groups, schemas=SCHEMAS):
    user = Path(user)
    for schema in schemas.split(","):
        text = (user / (schema + ".schema.yaml")).read_text(encoding="utf-8")
        rules = algebra_of(text)
        stage = []
        for rule in rules:
            if rule.startswith(("xform/", "xlit/")):
                break
            stage.append(rule)
        fuzz = ["fuzz/" + r + "/" for g in groups.split(",") for r in GROUPS[g]]
        lines = ["patch:", '  "speller/algebra":']
        lines += ["    - \"%s\"" % r.replace("\\", "\\\\").replace('"', '\\"')
                  for r in [x for x in stage if x.startswith("erase/")] + fuzz + rules]
        lines.append('  "translator/cyime_user_fuzzy": true')
        if re.search(r"(?m)^  cyime_fuzzy_lead_margin:", text):
            lines.append('  "translator/cyime_fuzzy_lead_margin": 0')
        custom = user / (schema + ".custom.yaml")
        if custom.exists() and "speller/algebra" in custom.read_text(encoding="utf-8"):
            raise SystemExit(f"{custom} 已经有拼写规则")
        old = custom.read_text(encoding="utf-8").rstrip("\n") + "\n" if custom.exists() else ""
        custom.write_text(old + "\n".join(lines[1:] if re.search(r"(?m)^patch:", old) else lines) + "\n", encoding="utf-8")
        print(schema, len(rules), "条拼写规则，加", len(fuzz))


if __name__ == "__main__":
    {"on": patch, "accent": accent}[sys.argv[1]](*sys.argv[2:])
