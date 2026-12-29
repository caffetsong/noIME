"""Score the pools of pack.py with a file of convert.py (or any t9_rerank-*.onnx): did the conversion keep what the model adds?

    python3 read_onnx.py FILE.onnx t9_rerank.vocab POOL.json.xz[,...] [dump]
"""
import array
import base64
import json
import lzma
import sys

import numpy as np
import onnxruntime as ort


def main():
    session = ort.InferenceSession(sys.argv[1])
    known = {}
    for i, line in enumerate(open(sys.argv[2], encoding="utf-8", newline="\n").read().split("\n")[:8000]):
        known.setdefault(line.rstrip("\r"), i)
    boards = {}
    for path in sys.argv[3].split(","):
        boards.update(json.load(lzma.open(path, "rt", encoding="utf-8")))
    texts = sorted({r[0] for rows in boards.values() for c in rows for r in c[2]})
    shape = session.get_inputs()[3].shape
    past = np.zeros((shape[0], shape[1], 1, shape[3]), np.float32)
    score = {}
    for at in range(0, len(texts), 12):
        ids, pos, tgt, spans = [], [], [], []
        for t in texts[at:at + 12]:
            k = [known.get(c, 3) for c in t]
            spans.append((t, len(ids), len(ids) + len(k)))
            ids += [1] + k[:-1]
            pos += range(len(k))
            tgt += k
        mask = np.full((len(ids), len(ids) + 1), -np.inf, np.float32)
        for _, a, b in spans:
            for u in range(a, b):
                mask[u, a + 1:u + 2] = 0
        p = session.run(["logp"], {"ids": np.array(ids), "pos": np.array(pos), "tgt": np.array(tgt), "past_k": past, "past_v": past, "mask": mask})[0]
        for t, a, b in spans:
            score[t] = float(p[a:b].sum())
    if "dump" in sys.argv[4:]:
        data = base64.b64encode(array.array("h", [max(-32768, round(100 * score[t])) for t in texts]).tobytes()).decode()
        for at in range(0, len(data), 3000):
            print("DUMP", sys.argv[1], at // 3000, data[at:at + 3000])
    print("###", sys.argv[1], len(texts), "sentences")
    for share in (0, 0.25, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0):
        line, total = [], 0
        for board, rows in boards.items():
            right = up = down = 0
            for _, want, some in rows:
                near = [r for r in some[:4] if r[1] >= some[0][1] - 6]
                now, was = max(near, key=lambda r: r[1] + share * score[r[0]])[0] == want, some[0][0] == want
                right, up, down = right + now, up + (now and not was), down + (was and not now)
            total += right
            line.append(f"{board} {right} (+{up} -{down})")
        print(share, total, "  ".join(line))


main()
