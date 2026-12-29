"""Turn a character GPT-2 of Hugging Face into a file the engine reads like t9_rerank.onnx (int8, the 8000 characters of
t9_rerank.vocab, 128 places): the second model of the pause (t9_second.onnx).

    python3 convert.py MODEL t9_rerank.vocab OUT.onnx

The engine's own reader (librime-t9/src/t9_rerank_model.cc) checks the graph operation by operation, so the network is written
down the way t9_rerank's was exported. The start of a sentence is [CLS]. What is not among the 8000 characters is left out of
the choice of the next one, as in the engine's vocabulary.
"""
import sys

import onnx
import torch
import torch.nn as nn
from onnxruntime.quantization import QuantType, quantize_dynamic
from transformers import AutoModelForCausalLM, BertTokenizerFast

PLACES, HEAD = 128, 64


class Block(nn.Module):
    def __init__(self, d):
        super().__init__()
        self.h = d // HEAD
        self.ln1, self.ln2 = nn.LayerNorm(d), nn.LayerNorm(d)
        self.qkv, self.proj = nn.Linear(d, 3 * d), nn.Linear(d, d)
        self.ff = nn.Sequential(nn.Linear(d, 4 * d), nn.GELU(), nn.Linear(4 * d, d))


class LM(nn.Module):
    def __init__(self, vocabulary, d, layers):
        super().__init__()
        self.emb, self.pos = nn.Embedding(vocabulary, d), nn.Embedding(PLACES, d)
        self.blocks = nn.ModuleList([Block(d) for _ in range(layers)])
        self.ln, self.head = nn.LayerNorm(d), nn.Linear(d, vocabulary, bias=False)


class Wrap(nn.Module):
    def __init__(self, lm):
        super().__init__()
        self.lm = lm

    def forward(self, ids, pos, tgt, past_k, past_v, mask):
        x = (self.lm.emb(ids) + self.lm.pos(pos))[None]
        keys, values = [], []
        for i, b in enumerate(self.lm.blocks):
            _, t, c = x.shape
            q, k, v = (a.view(1, t, b.h, c // b.h).transpose(1, 2) for a in b.qkv(b.ln1(x)).split(c, dim=-1))
            keys.append(k[0])
            values.append(v[0])
            k, v = torch.cat([past_k[i][None], k], 2), torch.cat([past_v[i][None], v], 2)
            a = (q @ k.transpose(-1, -2)) / 8.0 + mask
            x = x + b.proj((a.softmax(-1) @ v).transpose(1, 2).reshape(1, t, c))
            x = x + b.ff(b.ln2(x))
        p = torch.log_softmax(self.lm.head(self.lm.ln(x))[0], -1)
        return p.gather(1, tgt[:, None])[:, 0], torch.stack(keys), torch.stack(values)


def read_vocabulary(path):
    return [line.rstrip("\r") for line in open(path, encoding="utf-8", newline="\n").read().split("\n")[:8000]]


def build(name, vocabulary):
    source = AutoModelForCausalLM.from_pretrained(name).eval()
    config, known = source.config, BertTokenizerFast.from_pretrained(name).get_vocab()
    assert config.n_embd // config.n_head == HEAD and config.scale_attn_weights and not config.scale_attn_by_inverse_layer_idx
    special = {"<s>": "[CLS]", "</s>": "[SEP]", "<unk>": "[UNK]", "<pad>": "[PAD]"}
    rows = [known.get(special.get(c, c), known["[UNK]"]) for c in vocabulary]
    print("characters the model does not know:", sum(r == known["[UNK]"] for r in rows) - 1, "activation", config.activation_function)
    lm, state = LM(len(rows), config.n_embd, config.n_layer), {}
    old = source.state_dict()
    state["emb.weight"] = old["transformer.wte.weight"][rows]
    state["pos.weight"] = old["transformer.wpe.weight"][:PLACES]
    state["head.weight"] = old["lm_head.weight"][rows]
    for i in range(config.n_layer):
        a, b = f"transformer.h.{i}.", f"blocks.{i}."
        for new, was in (("ln1", "ln_1"), ("ln2", "ln_2")):
            state[b + new + ".weight"], state[b + new + ".bias"] = old[a + was + ".weight"], old[a + was + ".bias"]
        for new, was in (("qkv", "attn.c_attn"), ("proj", "attn.c_proj"), ("ff.0", "mlp.c_fc"), ("ff.2", "mlp.c_proj")):
            state[b + new + ".weight"], state[b + new + ".bias"] = old[a + was + ".weight"].T, old[a + was + ".bias"]
    state["ln.weight"], state["ln.bias"] = old["transformer.ln_f.weight"], old["transformer.ln_f.bias"]
    lm.load_state_dict({k: v.contiguous().clone() for k, v in state.items()})
    return lm.eval()


def main():
    name, vocabulary, out = sys.argv[1], read_vocabulary(sys.argv[2]), sys.argv[3]
    lm = build(name, vocabulary)
    layers, heads = len(lm.blocks), lm.blocks[0].h
    past, places = torch.zeros(layers, heads, 2, HEAD), torch.arange(3)
    axes = {"past_k": {2: "p"}, "past_v": {2: "p"}, "mask": {0: "t", 1: "pt"}, "new_k": {2: "t"}, "new_v": {2: "t"}}
    axes.update({n: {0: "t"} for n in ("ids", "pos", "tgt", "logp")})
    torch.onnx.export(Wrap(lm).eval(), (torch.tensor([1, 100, 200]), places, torch.tensor([100, 200, 300]), past, past, torch.zeros(3, 5)),
                      out + ".fp32", input_names=["ids", "pos", "tgt", "past_k", "past_v", "mask"], output_names=["logp", "new_k", "new_v"],
                      dynamic_axes=axes, opset_version=17, dynamo=False)
    quantize_dynamic(out + ".fp32", out, weight_type=QuantType.QInt8)
    onnx.checker.check_model(out)


main()
