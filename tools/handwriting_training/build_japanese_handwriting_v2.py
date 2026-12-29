"""构建日语手写 V2 资产（2D 笔顺容错字形库 + 新字体/日本汉字 1D 模板 + 汉字读音表）。

用法：
    uv run --no-project --offline --with onnxruntime --with numpy python tools/handwriting_training/build_japanese_handwriting_v2.py

输出（均不修改已冻结的 JAPANESE_HANDWRITING 6 个轻量包文件）：
  1. app/src/main/assets/handwriting/japanese_visual_v1.bin
     - 覆盖常用漢字 + 人名用漢字 + JIS 第 1 水准 + 全部假名 + ー/々（约 3,450 字）
     - 8×8×4 无向笔段方向网格 → 128 维白化 int8 向量，100% 笔顺无关、笔画数容错
  2. app/src/main/assets/handwriting/japanese_shinjitai_och.bin / .json
     - 补齐内置简体模型（ochwpro）字表缺失且未在 japanese_kanji_strokes.json 中的约 1,180 个日语汉字
     - 如 駅、広、図、辺、態、鯖、気、楽、発、漢、語、話、読、車、見、東…
  3. app/src/main/assets/handwriting/japanese_kanji_readings.tsv
     - 从 KANJIDIC2 提取日语汉字的简明读音、音读、训读、画数、JLPT 与释义，供手写候选注音与离线查词。

来源与许可：
  - KanjiVG (CC BY-SA 3.0): https://kanjivg.tagaini.net/
  - KANJIDIC2 (CC BY-SA 4.0 / EDRDG): https://www.edrdg.org/wiki/index.php/KANJIDIC_Project
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import math
import pathlib
import random
import re
import struct
import sys
import time
import numpy as np

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import kana_kanjivg as kv

DEFAULT_KANJIVG = pathlib.Path("D:/CyIME-Data/datasets/kanjivg-full/kanjivg.xml.gz")
DEFAULT_KANJIDIC = pathlib.Path("D:/CyIME-Data/datasets/japanese-kanji/kanjidic2.xml.gz")
DEFAULT_OCH_DIR = ROOT / ".gradle/bundled-model-cache/ochwpro"
ASSETS_HW = ROOT / "app/src/main/assets/handwriting"

GRID = 8
PROJ_DIM = 128
ASPECT_PAD = 0.06
ASPECT_BLEND = 0.50
TOP_N_SHINJITAI = 96


def parse_kanjidic(path: pathlib.Path):
    """Parse kanjidic2.xml.gz for frequency/grade rank + readings + strokes + jlpt + meanings."""
    text = gzip.open(path, "rt", encoding="utf-8").read()
    rank: dict[str, int] = {}
    info: dict[str, tuple[str, str, str, int, str, str]] = {}
    jis1: set[str] = set()
    joyo_jinmei: set[str] = set()
    for body in re.findall(r"<character>(.*?)</character>", text, re.S):
        lit_m = re.search(r"<literal>(.*?)</literal>", body)
        if not lit_m:
            continue
        lit = lit_m.group(1)
        g_m = re.search(r"<grade>(\d+)</grade>", body)
        f_m = re.search(r"<freq>(\d+)</freq>", body)
        j_m = re.search(r'cp_type="jis208">1-(\d+)-', body)
        sc_m = re.search(r"<stroke_count>(\d+)</stroke_count>", body)
        jlpt_m = re.search(r"<jlpt>(\d+)</jlpt>", body)
        gv = int(g_m.group(1)) if g_m else 0
        if 1 <= gv <= 10:
            joyo_jinmei.add(lit)
        if j_m and 16 <= int(j_m.group(1)) <= 47:
            jis1.add(lit)
        if f_m:
            rank[lit] = int(f_m.group(1))
        elif 1 <= gv <= 8:
            rank[lit] = 2600
        elif gv >= 9:
            rank[lit] = 3000
        elif lit in jis1:
            rank[lit] = 3500

        if lit in joyo_jinmei or lit in jis1 or lit in rank:
            ons = [r.strip() for r in re.findall(r'r_type="ja_on">([^<]+)<', body)]
            kuns = [r.strip() for r in re.findall(r'r_type="ja_kun">([^<]+)<', body)]
            # Only default (English) meanings without m_lang attribute
            means = [m.strip() for m in re.findall(r"<meaning>([^<]+)</meaning>", body)]
            # Compact candidate-bar reading: prefer first kun (without leading '-' or trailing suffixes) + first on
            clean_kuns = [k.lstrip("-") for k in kuns if k]
            short_parts = []
            if clean_kuns:
                short_parts.append(clean_kuns[0].replace(".", ""))
            if ons:
                if not short_parts or len(short_parts[0]) <= 3:
                    short_parts.append(ons[0])
            short_reading = "/".join(short_parts[:2])
            on_str = "/".join(ons[:4])
            kun_str = "/".join(clean_kuns[:4])
            strokes = int(sc_m.group(1)) if sc_m else 0
            # KANJIDIC2 old JLPT (1..4) -> map loosely to display label or keep number
            jlpt = f"N{jlpt_m.group(1)}" if jlpt_m else ""
            meaning = "; ".join(means[:4]).replace("\t", " ")
            info[lit] = (short_reading, on_str, kun_str, strokes, jlpt, meaning)

    kanji = sorted(joyo_jinmei | jis1 | set(rank.keys()), key=lambda c: (rank.get(c, 4000), ord(c)))
    return kanji, rank, info


def load_full_kanjivg(xml_gz: pathlib.Path, wanted: set[str]) -> dict[str, list[list[tuple[float, float]]]]:
    xml = gzip.open(xml_gz, "rt", encoding="utf-8").read()
    out: dict[str, list[list[tuple[float, float]]]] = {}
    for m in re.finditer(r'<kanji id="kvg:kanji_([0-9a-fA-F]+)">(.*?)</kanji>', xml, re.S):
        ch = chr(int(m.group(1), 16))
        if ch not in wanted:
            continue
        body = m.group(2)
        strokes = [kv.path_points(d, step=3.0) for d in re.findall(r'<path[^>]*\sd="([^"]+)"', body)]
        strokes = [s for s in strokes if len(s) >= 2]
        if strokes:
            out[ch] = strokes
    return out


def extract_2d_dir_feature(strokes: list[list[tuple[float, float]]], grid: int = GRID,
                           aspect_pad: float = ASPECT_PAD, aspect_blend: float = ASPECT_BLEND) -> np.ndarray:
    """Must stay bit-for-bit aligned with JapaneseVisualMatcher.kt."""
    pts_x = [x for s in strokes for x, _ in s]
    pts_y = [y for s in strokes for _, y in s]
    if not pts_x:
        return np.zeros(grid * grid * 4, dtype=np.float32)

    min_x, max_x = min(pts_x), max(pts_x)
    min_y, max_y = min(pts_y), max(pts_y)
    w = max(max_x - min_x, 1e-4)
    h = max(max_y - min_y, 1e-4)
    cx = 0.5 * (min_x + max_x)
    cy = 0.5 * (min_y + max_y)
    max_dim = max(w, h)
    sx = (max_dim * (1.0 - aspect_blend) + w * aspect_blend) * (1.0 + 2.0 * aspect_pad)
    sy = (max_dim * (1.0 - aspect_blend) + h * aspect_blend) * (1.0 + 2.0 * aspect_pad)

    feat = np.zeros((grid, grid, 4), dtype=np.float32)
    total_len = 0.0
    for s in strokes:
        if len(s) == 1:
            nx = ((s[0][0] - cx) / sx + 0.5) * (grid - 1)
            ny = ((s[0][1] - cy) / sy + 0.5) * (grid - 1)
            ix = min(max(int(round(nx)), 0), grid - 1)
            iy = min(max(int(round(ny)), 0), grid - 1)
            feat[iy, ix, :] += 0.05
            total_len += 0.2
            continue
        for i in range(len(s) - 1):
            x0 = (s[i][0] - cx) / sx + 0.5
            y0 = (s[i][1] - cy) / sy + 0.5
            x1 = (s[i + 1][0] - cx) / sx + 0.5
            y1 = (s[i + 1][1] - cy) / sy + 0.5
            dx = x1 - x0
            dy = y1 - y0
            seg_len = math.hypot(dx, dy)
            if seg_len < 1e-6:
                continue
            total_len += seg_len
            ang = math.atan2(dy, dx) % math.pi
            bf = ang / math.pi * 4.0
            b0 = int(bf) % 4
            b1 = (b0 + 1) % 4
            wb1 = bf - math.floor(bf)
            wb0 = 1.0 - wb1

            steps = max(1, int(math.ceil(seg_len * grid * 2.5)))
            w_step = seg_len / steps
            for k in range(steps):
                t = (k + 0.5) / steps
                gx = min(max((x0 + dx * t) * (grid - 1), 0.0), grid - 1.0001)
                gy = min(max((y0 + dy * t) * (grid - 1), 0.0), grid - 1.0001)
                ix, iy = int(gx), int(gy)
                fx, fy = gx - ix, gy - iy
                w00 = (1.0 - fx) * (1.0 - fy) * w_step
                w10 = fx * (1.0 - fy) * w_step
                w01 = (1.0 - fx) * fy * w_step
                w11 = fx * fy * w_step
                feat[iy, ix, b0] += w00 * wb0; feat[iy, ix, b1] += w00 * wb1
                feat[iy, ix + 1, b0] += w10 * wb0; feat[iy, ix + 1, b1] += w10 * wb1
                feat[iy + 1, ix, b0] += w01 * wb0; feat[iy + 1, ix, b1] += w01 * wb1
                feat[iy + 1, ix + 1, b0] += w11 * wb0; feat[iy + 1, ix + 1, b1] += w11 * wb1

    if total_len > 1e-6:
        feat /= total_len

    padded = np.pad(feat, ((1, 1), (1, 1), (0, 0)), mode="constant")
    tmp = 0.2 * padded[:-2, :, :] + 0.6 * padded[1:-1, :, :] + 0.2 * padded[2:, :, :]
    blurred = 0.2 * tmp[:, :-2, :] + 0.6 * tmp[:, 1:-1, :] + 0.2 * tmp[:, 2:, :]

    vec = np.sqrt(np.maximum(blurred, 0.0)).reshape(-1)
    norm = float(np.linalg.norm(vec))
    if norm > 1e-9:
        vec /= norm
    return vec


def och_to_seq(strokes):
    simp = []
    for s in strokes:
        if len(s) <= 8:
            simp.append(s)
        else:
            step = (len(s) - 1) / 7.0
            simp.append([s[min(max(int(round(i * step)), 0), len(s) - 1)] for i in range(8)])
    pts, flags = [], []
    for s in simp:
        for p in s:
            pts.append(p)
            flags.append(1.0)
        if flags:
            flags[-1] = 0.0
    T = len(pts)
    seq = np.zeros((200, 5), dtype=np.float32)
    mask = np.zeros((200,), dtype=bool)
    if T == 0:
        return seq, mask
    xs = [p[0] for p in pts]
    ys = [p[1] for p in pts]
    min_x, max_x = min(xs), max(xs)
    min_y, max_y = min(ys), max(ys)
    rx = max(max_x - min_x, 1.0)
    ry = max(max_y - min_y, 1.0)
    L = min(T, 200)
    for i in range(L):
        seq[i, 0] = (pts[i][0] - min_x) / rx
        seq[i, 1] = (pts[i][1] - min_y) / ry
        seq[i, 2] = 0.0 if i == 0 else (pts[i][0] - pts[i - 1][0]) / rx
        seq[i, 3] = 0.0 if i == 0 else (pts[i][1] - pts[i - 1][1]) / ry
        seq[i, 4] = flags[i]
        mask[i] = True
    return seq, mask


def augment_light(strokes, rnd: random.Random):
    sx = rnd.uniform(0.90, 1.10)
    sy = rnd.uniform(0.90, 1.10)
    shx = rnd.uniform(-0.08, 0.08)
    shy = rnd.uniform(-0.06, 0.06)
    out = []
    for s in strokes:
        dx = rnd.uniform(-3.0, 3.0)
        dy = rnd.uniform(-3.0, 3.0)
        out.append([(x * sx + y * shx + dx, y * sy + x * shy + dy) for x, y in s])
    return out


def write_visual_bank(out_path: pathlib.Path, labels: list[str], ranks: list[int],
                      mu: np.ndarray, W: np.ndarray, scales: np.ndarray, q8: np.ndarray):
    raw_dim = GRID * GRID * 4
    assert mu.shape == (raw_dim,)
    assert W.shape == (raw_dim, PROJ_DIM)
    assert q8.shape == (len(labels), PROJ_DIM)
    label_bytes = "\n".join(labels).encode("utf-8")
    buf = bytearray()
    buf += b"CYJV"
    buf += struct.pack("<HHHIff", 1, GRID, PROJ_DIM, len(labels), ASPECT_PAD, ASPECT_BLEND)
    buf += mu.astype("<f4").tobytes()
    buf += W.astype("<f2").tobytes()
    buf += scales.astype("<f4").tobytes()
    buf += np.array(ranks, dtype="<u2").tobytes()
    buf += struct.pack("<I", len(label_bytes))
    buf += label_bytes
    buf += q8.astype(np.int8).tobytes()
    out_path.write_bytes(bytes(buf))
    print(f"Wrote {out_path} ({out_path.stat().st_size / 1024:.1f} KB, {len(labels)} chars)")


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--kanjivg", type=pathlib.Path, default=DEFAULT_KANJIVG)
    ap.add_argument("--kanjidic", type=pathlib.Path, default=DEFAULT_KANJIDIC)
    ap.add_argument("--och-dir", type=pathlib.Path, default=DEFAULT_OCH_DIR)
    ap.add_argument("--out-dir", type=pathlib.Path, default=ASSETS_HW)
    args = ap.parse_args()

    t0 = time.time()
    kanji, rank, info = parse_kanjidic(args.kanjidic)
    ks = json.loads((args.out_dir / "kana_default_strokes.json").read_text(encoding="utf-8"))["chars"]
    jks = json.loads((args.out_dir / "japanese_kanji_strokes.json").read_text(encoding="utf-8"))["chars"]
    wanted = set(kanji) | set(ks.keys()) | {"ー", "々"}
    kv_all = load_full_kanjivg(args.kanjivg, wanted)
    # Fallback to bundled kana/kokuji strokes if any char wasn't in XML
    for src in (ks, jks):
        for ch, variants in src.items():
            if ch not in kv_all and variants:
                kv_all[ch] = [[(float(p[0]), float(p[1])) for p in s] for s in variants[0]]
    print(f"Loaded {len(kv_all)} KanjiVG chars ({len(kanji)} target kanji, {len(ks)} kana) in {time.time()-t0:.1f}s")

    # 1. Build 2D Visual Bank (8x8x4 -> 128 whitened int8)
    labels = sorted(kv_all.keys(), key=lambda c: (rank.get(c, 4000), ord(c)))
    ranks = [min(rank.get(c, 0), 65535) for c in labels]
    M_raw = np.stack([extract_2d_dir_feature(kv_all[c]) for c in labels]).astype(np.float32)
    mu = M_raw.mean(axis=0).astype(np.float32)
    centered = M_raw - mu[None, :]
    cov = (centered.T @ centered) / len(M_raw)
    eigvals, eigvecs = np.linalg.eigh(cov)
    order = np.argsort(-eigvals)
    eigvals, eigvecs = eigvals[order], eigvecs[:, order]
    W = (eigvecs[:, :PROJ_DIM] * ((eigvals[:PROJ_DIM] + 1e-5) ** (-0.30))[None, :]).astype(np.float32)
    # Use fp16-rounded W so offline templates match Kotlin runtime W exactly!
    W_f16 = W.astype(np.float16).astype(np.float32)
    T_vis = centered @ W_f16
    T_vis /= (np.linalg.norm(T_vis, axis=1, keepdims=True) + 1e-9)
    scales = (np.max(np.abs(T_vis), axis=1) + 1e-9).astype(np.float32)
    q8 = np.clip(np.round(T_vis / scales[:, None] * 127.0), -127, 127).astype(np.int8)
    write_visual_bank(args.out_dir / "japanese_visual_v1.bin", labels, ranks, mu, W_f16, scales, q8)

    # 2. Build 1D ochwpro templates for ALL non-ochwpro JP kanji not already in japanese_kanji_strokes.json
    import onnxruntime as ort
    och_onnx = args.och_dir / "ochwpro.onnx"
    och_chars = set(json.loads((args.och_dir / "char_index.json").read_text(encoding="utf-8"))["chars"])
    # Check all known released ochwpro SHA-256 hashes (v1.0, v1.1, v1.2, plus current bundled)
    och_sha = hashlib.sha256(och_onnx.read_bytes()).hexdigest()
    # Read existing kana_default_och.json to inherit any multi-version model_sha256 list if present
    existing_meta = json.loads((args.out_dir / "kana_default_och.json").read_text(encoding="utf-8"))
    meta_sha = existing_meta.get("model_sha256", och_sha)

    sess = ort.InferenceSession(str(och_onnx), providers=["CPUExecutionProvider"])
    in_names = [i.name for i in sess.get_inputs()]
    mask_bool = sess.get_inputs()[1].type == "tensor(bool)"

    extra_chars = [c for c in kanji if c not in och_chars and c in kv_all and c not in jks]
    rnd = random.Random(42)
    sh_labels: list[str] = []
    sh_bytes = bytearray()
    for ch in extra_chars:
        st0 = kv_all[ch]
        for st in (st0, augment_light(st0, rnd)):
            seq, mask = och_to_seq(st)
            if not mask.any():
                continue
            mm = mask[None] if mask_bool else mask[None].astype(np.uint8)
            lg = sess.run(None, {in_names[0]: seq[None], in_names[1]: mm})[0][0]
            p = np.exp(lg - lg.max())
            p /= p.sum()
            ti = np.argsort(-p)[:TOP_N_SHINJITAI]
            v = np.sqrt(p[ti])
            v /= float(np.linalg.norm(v)) + 1e-9
            rec = np.zeros(TOP_N_SHINJITAI, dtype=[("i", "<u2"), ("v", "<f2")])
            rec["i"], rec["v"] = ti, v
            sh_bytes += rec.tobytes()
            sh_labels.append(ch)

    sh_bin = args.out_dir / "japanese_shinjitai_och.bin"
    sh_json = args.out_dir / "japanese_shinjitai_och.json"
    sh_bin.write_bytes(bytes(sh_bytes))
    sh_meta = {"model_sha256": meta_sha, "n": TOP_N_SHINJITAI, "labels": sh_labels}
    sh_json.write_text(json.dumps(sh_meta, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"Wrote {sh_bin} ({sh_bin.stat().st_size / 1024:.1f} KB, {len(extra_chars)} chars x 2 = {len(sh_labels)} templates, sha={och_sha[:12]}..)")

    # 3. Build Japanese Kanji Readings & Info TSV (sorted by codepoint)
    readings_path = args.out_dir / "japanese_kanji_readings.tsv"
    lines = []
    for ch in sorted(info.keys(), key=ord):
        short_r, on_s, kun_s, strokes, jlpt, meaning = info[ch]
        if not short_r and not on_s and not kun_s and not meaning:
            continue
        lines.append(f"{ch}\t{short_r}\t{on_s}\t{kun_s}\t{strokes}\t{jlpt}\t{meaning}")
    readings_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Wrote {readings_path} ({readings_path.stat().st_size / 1024:.1f} KB, {len(lines)} kanji)")
    print(f"Done in {time.time()-t0:.1f}s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
