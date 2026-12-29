"""Blend rime-ice phrase weights with the 万象 (rime_wanxiang) base dictionary frequencies.

He 12-01 (群友建议): 词库源加万象拼音词库. Adding the words 万象 has and rime-ice lacks made every layout worse
(12-14, cloud engine + v10d, 3000 test sentences each: 26 键 -2, 九键 -10, 双拼 -3; they are mostly variants and
fragments: 其它 甚么 两化 乙说). Its frequencies help: each phrase of rime_ice_base/ext_weights keeps 3/4 of its
own log weight and takes 1/4 from 万象's count for the same text, put on rime-ice's scale by quantile (the median
rime-ice weight of the 1,000 shared words nearest in 万象 count). Single characters and tencent keep theirs.

    uv run python tools/ime_lab/wanxiang_blend.py --jichu jichu.dict.yaml --data app/data [--alpha 0.25]

jichu.dict.yaml: https://raw.githubusercontent.com/amzxyz/rime_wanxiang/<COMMIT>/dicts/jichu.dict.yaml
(CC BY 4.0; COMMIT and SHA256 below). Rewrites rime_ice_base_weights.tsv.gz and rime_ice_ext_weights.tsv.gz
in place, deterministically; run it on the original tables only once (it refuses tables it already blended).
"""
from __future__ import annotations

import argparse
import bisect
import gzip
import hashlib
import math
from pathlib import Path

COMMIT = "b8d9cb3934ecf7d1fd91ba97d7f64b3770d53b55"
SHA256 = "66ea65073cc04f25b54d330d05e0272a971fe969592ded81e55ae27d02fb73cc"
MARK = "#wanxiang-blend"
TABLES = ("base", "ext")
ALL = ("8105", "base", "ext", "tencent")


def read_jichu(path: Path) -> dict[str, int]:
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != SHA256:
        raise SystemExit(f"{path}: not the pinned 万象 jichu.dict.yaml ({COMMIT})")
    counts: dict[str, int] = {}
    body = False
    for line in data.decode("utf-8").splitlines():
        if not body:
            body = line.startswith("...")
            continue
        fields = line.split("\t")
        if len(fields) >= 3 and fields[2].isdigit() and len(fields[0]) >= 2:
            counts[fields[0]] = max(counts.get(fields[0], 0), int(fields[2]))
    return counts


def read_table(path: Path) -> list[tuple[str, int]]:
    rows = []
    with gzip.open(path, "rt", encoding="utf-8") as stream:
        for line in stream:
            line = line.rstrip("\n")
            if not line:
                continue
            if line.startswith(MARK):
                raise SystemExit(f"{path} is already blended")
            key, weight = line.rsplit("\t", 1)
            rows.append((key, int(weight)))
    return rows


def write_table(path: Path, rows: list[tuple[str, int]], alpha: float) -> None:
    tmp = path.with_suffix(".tmp")
    # mtime 0: the same input gives the same bytes.
    with open(tmp, "wb") as raw, gzip.GzipFile(fileobj=raw, mode="wb", mtime=0) as stream:
        stream.write(f"{MARK} {COMMIT} alpha={alpha}\n".encode("utf-8"))
        for key, weight in rows:
            stream.write(f"{key}\t{weight}\n".encode("utf-8"))
    tmp.replace(path)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jichu", type=Path, required=True)
    parser.add_argument("--data", type=Path, required=True)
    parser.add_argument("--alpha", type=float, default=0.25)
    args = parser.parse_args(argv)
    wanxiang = read_jichu(args.jichu)
    tables = {name: read_table(args.data / f"rime_ice_{name}_weights.tsv.gz") for name in ALL}
    ice: dict[str, int] = {}
    for rows in tables.values():
        for key, weight in rows:
            text = key.split("\t", 1)[0]
            if weight > ice.get(text, 0):
                ice[text] = weight
    shared = sorted((wanxiang[text], weight) for text, weight in ice.items() if text in wanxiang and weight > 0)
    counts = [count for count, _ in shared]
    scale: dict[int, int] = {}

    def on_ice_scale(count: int) -> int:
        if count not in scale:
            at = bisect.bisect_left(counts, count)
            near = sorted(weight for _, weight in shared[max(0, at - 500):at + 500])
            scale[count] = max(1, near[len(near) // 2])
        return scale[count]

    for name in TABLES:
        changed = 0
        rows = []
        for key, weight in tables[name]:
            text = key.split("\t", 1)[0]
            if weight > 0 and text in wanxiang:
                blended = max(1, round(math.exp((1 - args.alpha) * math.log(weight) +
                                                args.alpha * math.log(on_ice_scale(wanxiang[text])))))
                changed += blended != weight
                weight = blended
            rows.append((key, weight))
        write_table(args.data / f"rime_ice_{name}_weights.tsv.gz", rows, args.alpha)
        print(f"{name}: {changed} of {len(rows)} weights changed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
