"""内置补字字体：主词库里系统字体常常没有字形的字（扩展 B 区以后、URO 尾部 9FA6–9FFF），从遍黑体（Plangothic）
源文件里只取这些字做成一个小字体，候选栏在手机字体缺字形时用它画（ui/keyboard/ExtHanGlyphs.kt）。

缘由（他 12-14「biang 打不出来」）：词库早就有 𰻝 biang（简体，繁体输出转 𰻞），但三星等手机的系统字体没有扩展 G 区，
候选是方框，等于打不出。不逐字补：每次词库更新跑一遍，Gradle 缺字门禁（tasks-char-coverage.gradle.kts）查
主词库里每个这类字都在这个字体里，不在就构建失败。

用法（uv）：
  uv run --with fonttools --with ufo2ft --with ufoLib2 --with opencc \
    tools/fonts/build_han_ext_font.py --ufo PlangothicP1-Regular.ufoz --ufo PlangothicP2-Regular.ufoz \
    --dict-root app/build/generated/chinese-assets/rime_ice --out app/src/main/assets/cyime_han_ext.ttf

ufoz 在 https://github.com/Fitzgerald-Porthmouth-Koenigsegg/Plangothic-Project 的 sources/ 下（SIL OFL 1.1）。
OFL 规定改过的字体不能用保留名「Plangothic」「遍黑」，所以这里改名 CyIME Han Ext，许可证照带。
"""
from __future__ import annotations

import argparse
import re
import shutil
import tempfile
import zipfile
from pathlib import Path

from fontTools.ufoLib import UFOReader
import ufoLib2
import ufo2ft

FAMILY = "CyIME Han Ext"
POSTSCRIPT = "CyIMEHanExt-Regular"


def risky(cp: int) -> bool:
    """系统字体可能没有字形的汉字：URO 末尾后加的字和补充平面（扩展 B–J）。"""
    return 0x9FA6 <= cp <= 0x9FFF or 0x20000 <= cp <= 0x3FFFF


def main_dictionary_chars(root: Path) -> set[int]:
    """rime_ice.dict.yaml 的 import_tables（主词库，不含默认关的生僻字表）里出现的这类字。"""
    index = (root / "rime_ice.dict.yaml").read_text(encoding="utf-8")
    tables = re.findall(r"(?m)^  - ([^\s#]+)", index.split("import_tables:", 1)[1].split("\n...", 1)[0])
    found: set[int] = set()
    for name in tables:
        body = False
        with (root / f"{name}.dict.yaml").open(encoding="utf-8") as stream:
            for line in stream:
                if not body:
                    body = line.strip() == "..."
                    continue
                if line.startswith("#"):
                    continue
                found.update(ord(c) for c in line.split("\t", 1)[0] if risky(ord(c)))
    return found


def with_variants(chars: set[int]) -> set[int]:
    """简繁输出（OpenCC）会把候选换成另一个字形（𰻝 → 𰻞），换出来的也要有。"""
    try:
        import opencc
    except ImportError:
        raise SystemExit("需要 opencc（uv run --with opencc）")
    out = set(chars)
    for config in ("s2t", "s2tw", "s2hk", "t2s"):
        converter = opencc.OpenCC(config)
        for cp in chars:
            out.update(ord(c) for c in converter.convert(chr(cp)) if risky(ord(c)))
    return out


def open_ufo(path: Path, scratch: Path) -> Path:
    if path.suffix == ".ufoz":
        target = scratch / path.stem
        with zipfile.ZipFile(path) as archive:
            archive.extractall(target)
        inner = [p for p in target.iterdir() if p.suffix == ".ufo"]
        return inner[0] if len(inner) == 1 and not (target / "fontinfo.plist").exists() else target
    return path


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--ufo", action="append", required=True, type=Path)
    parser.add_argument("--dict-root", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()

    wanted = with_variants(main_dictionary_chars(args.dict_root))
    with tempfile.TemporaryDirectory() as tmp:
        scratch = Path(tmp)
        sources = [open_ufo(p, scratch) for p in args.ufo]
        result = ufoLib2.Font()
        first = ufoLib2.Font.open(sources[0], lazy=True)
        info = first.info
        for attr in ("unitsPerEm", "ascender", "descender", "capHeight", "xHeight",
                     "openTypeHheaAscender", "openTypeHheaDescender", "openTypeHheaLineGap",
                     "openTypeOS2TypoAscender", "openTypeOS2TypoDescender", "openTypeOS2TypoLineGap",
                     "openTypeOS2WinAscent", "openTypeOS2WinDescent"):
            setattr(result.info, attr, getattr(info, attr))
        result.info.familyName = FAMILY
        result.info.styleName = "Regular"
        result.info.postscriptFontName = POSTSCRIPT
        result.info.versionMajor, result.info.versionMinor = 1, 0
        result.info.copyright = ("Glyphs from the Plangothic Project "
                                 "(https://github.com/Fitzgerald-Porthmouth-Koenigsegg/Plangothic-Project), SIL OFL 1.1")
        result.info.openTypeNameLicense = "SIL Open Font License, Version 1.1"
        result.info.openTypeNameLicenseURL = "https://openfontlicense.org"
        result.info.openTypeOS2Type = []  # installable
        missing = set(wanted)
        for source in sources:
            reader = UFOReader(source, validate=False)
            names = {cp: glyphs[0] for cp, glyphs in reader.getCharacterMapping().items()}
            font = ufoLib2.Font.open(source, lazy=True)
            todo = [names[cp] for cp in sorted(missing) if cp in names]
            if ".notdef" not in result and ".notdef" in font:
                result.layers.defaultLayer.insertGlyph(font[".notdef"].copy(), ".notdef")
            seen = set()
            while todo:
                name = todo.pop()
                if name in seen or name in result:
                    continue
                seen.add(name)
                glyph = font[name]
                result.layers.defaultLayer.insertGlyph(glyph.copy(), name)
                todo.extend(c.baseGlyph for c in glyph.components)
            missing -= {cp for cp in missing if cp in names}
        # 只留词库要的码位，部件字形不挂 Unicode。
        for glyph in result:
            glyph.unicodes = [u for u in glyph.unicodes if u in wanted]
        ttf = ufo2ft.compileTTF(result, removeOverlaps=False, useProductionNames=False,
                                featureWriters=[], inplace=True)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    ttf.save(str(args.out))
    print(f"{args.out}: {len(wanted) - len(missing)} chars, {args.out.stat().st_size} bytes")
    if missing:
        # 遍黑体本身不收思源黑体已有的字（多是 9FA6–9FFF），系统字体一般有，报出来即可。
        print("not in Plangothic:", "".join(chr(c) for c in sorted(missing)))


if __name__ == "__main__":
    main()
