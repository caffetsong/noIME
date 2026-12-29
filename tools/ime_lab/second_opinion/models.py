"""What another language model would add to the choice of the pause: a second opinion between the best few sentences.

    python3 models.py POOL.json.xz[,...] MODEL [ar] [dump]

The pools come from pack.py (today's choice and its scores). MODEL: a masked language model of Hugging Face (every character
masked in turn, the sum of ln P: pseudo log likelihood) or, with `ar`, a left-to-right one. Asked only where a second
sentence is within SPAN of the best, about the best MOST. gain = today's score + share * this model's.
`dump`: every sentence of the pools is read, and the scores go to the log (100ths, 16 bit, base64, sentences sorted) for
trying other rules without the model.
Prints for every share: sentences right first, how many turned right and wrong, on each keyboard and all together.
"""
import array
import base64
import json
import lzma
import sys
import time
from collections import defaultdict

import torch
import transformers
from transformers import AutoModelForCausalLM, AutoModelForMaskedLM, BertTokenizerFast

MOST, SPAN = 4, 6.0
SHARES = (0.25, 0.5, 0.75, 1.0, 1.5, 2.0, 3.0, 4.0)


def main():
    paths, name = sys.argv[1].split(","), sys.argv[2]
    ar, dump = "ar" in sys.argv[3:], "dump" in sys.argv[3:]
    # cls=GPT2LMHeadModel: a model whose config.json names no model_type (CDial-GPT). speaker: CDial-GPT's
    # [speaker1] after [CLS], as one turn of a chat is read in its training.
    kind = next((a[4:] for a in sys.argv[3:] if a.startswith("cls=")), None)
    speaker = "speaker" in sys.argv[3:]
    boards = {}
    for path in paths:
        boards.update(json.load(lzma.open(path, "rt", encoding="utf-8")))
    torch.set_num_threads(4)
    tokenizer = BertTokenizerFast.from_pretrained(name)
    model = (getattr(transformers, kind) if kind else AutoModelForCausalLM if ar else AutoModelForMaskedLM).from_pretrained(name, **({"low_cpu_mem_usage": False} if kind else {})).eval()
    size = sum(p.numel() for p in model.parameters()) / 1e6
    vocabulary = tokenizer.get_vocab()
    unknown, mask, start, end = (vocabulary.get(t, vocabulary.get("[UNK]", 0)) for t in ("[UNK]", "[MASK]", "[CLS]", "[SEP]"))

    def near(rows):
        return [r for r in rows[:MOST] if r[1] >= rows[0][1] - SPAN]

    texts = sorted({r[0] for rows in boards.values() for c in rows if len(near(c[2])) > 1 for r in near(c[2])}
                   | ({r[0] for rows in boards.values() for c in rows for r in c[2]} if dump else set()), key=len)
    score, passes, began = {}, 0, time.time()
    with torch.inference_mode():
        for at in range(0, len(texts), 24):
            batch, rows, where, target = texts[at:at + 24], [], [], []
            lead = [start] + ([vocabulary["[speaker1]"]] if speaker else [])
            longest = max(map(len, batch)) + len(lead) + 1
            for t in batch:
                ids = lead + [vocabulary.get(c, unknown) for c in t] + [end]
                pad = [0] * (longest - len(ids))
                if ar:
                    rows.append(ids + pad)
                    continue
                for i in range(1, len(t) + 1):
                    rows.append(ids[:i] + [mask] + ids[i + 1:] + pad)
                    where.append(i)
                    target.append(ids[i])
            x = torch.tensor(rows)
            attention = torch.zeros_like(x)
            line = 0
            for t in batch:
                for _ in range(1 if ar else len(t)):
                    attention[line, :len(t) + len(lead) + 1] = 1
                    line += 1
            if ar:
                extra = {"token_type_ids": torch.full_like(x, lead[-1])} if speaker else {}
                logits = model(input_ids=x, attention_mask=attention, **extra).logits.log_softmax(-1)
                for b, t in enumerate(batch):
                    # The end of the sentence counts: [SEP] after the last character.
                    score[t] = sum(float(logits[b, i, rows[b][i + 1]]) for i in range(len(lead) - 1, len(lead) + len(t)))
                passes += len(batch)
                continue
            head = model
            hidden = head.base_model(input_ids=x, attention_mask=attention)[0]
            picked = hidden[torch.arange(len(rows)), torch.tensor(where)]
            logits = (head.cls(picked) if hasattr(head, "cls") else head.lm_head(picked)).log_softmax(-1)
            values = logits[torch.arange(len(rows)), torch.tensor(target)].tolist()
            passes += len(rows)
            line = 0
            for t in batch:
                score[t] = sum(values[line:line + len(t)])
                line += len(t)
    took = time.time() - began
    if dump:
        data = base64.b64encode(array.array("h", [max(-32768, round(100 * score[t])) for t in sorted(score)]).tobytes()).decode()
        for at in range(0, len(data), 3000):
            print("DUMP", name, at // 3000, data[at:at + 3000])
    print(f"### {name}{' (ar)' if ar else ''}: {size:.1f} M parameters, {len(texts)} sentences, {passes} passes, {took:.0f} s")
    for share in (0.0,) + SHARES:
        line, total, better, worse, parts = [], 0, 0, 0, defaultdict(int)
        for board, rows in boards.items():
            right = up = down = 0
            for case, want, some in rows:
                pool = near(some)
                first = max(pool, key=lambda r: r[1] + share * score[r[0]])[0] if len(pool) > 1 and share else some[0][0]
                was, now = some[0][0] == want, first == want
                right += now
                up += now and not was
                down += was and not now
                parts[case.split(":")[0]] += now - was
            line.append(f"{board} {right} (+{up} -{down})")
            total, better, worse = total + right, better + up, worse + down
        print(f"{share:4.2f}  {total}  +{better} -{worse}  |  " + "  ".join(line) + "  |  " + " ".join(f"{k}{v:+d}" for k, v in parts.items()))


main()
