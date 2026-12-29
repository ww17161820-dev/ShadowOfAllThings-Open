#!/usr/bin/env python3
"""生成合成 tiny Gemma3 GGUF + 参考 logits，用于纯 C11 内核「逐元素数值对账」。

覆盖点（与 qwen_decode.c 的 forward_token_gemma 一一对应）：
  · 四段 RMSNorm（attn_norm / post_attention_norm / ffn_norm / post_ffw_norm）
  · QK-norm（按 head_dim 逐头 RMSNorm）
  · 分层 RoPE（局部层局部基频、全局层全局基频；NEOX 半转）
  · 滑动窗口局部注意力（pattern=[1,0]：第 0 层局部、第 1 层全局）
  · GeGLU（gelu-tanh）+ logit softcap
  · 词嵌入 × sqrt(n_embd)，tied/独立 output 投影
所有权重都是 F32，脚本内确定性生成；参考值用同样的公式在 float64 下算一遍。
"""
from __future__ import annotations

import json
import math
import pathlib
import random
import struct

N_EMBD = 32
N_HEAD = 2
HEAD_DIM = 16
N_KV = 1
N_FF = 64
N_LAYER = 2
N_CTX = 32
WINDOW = 8
PATTERN = [1, 0]
ROPE_GLOBAL = 10000.0
ROPE_LOCAL = 10000.0
RMS_EPS = 1e-6
FINAL_SOFT_CAP = 30.0

EOS = 0
CHARS = ["▁", "h", "e", "l", "o", "w", "r", "d"]
TOKENS = ["<eos>", "<pad>", "▁hello", "▁world"] + CHARS + [f"<u{i}>" for i in range(36)]
N_VOCAB = len(TOKENS)
IDS = [2, 3, 2, 10, 11, 12, 13, 14, 15, 16, 2, 3]


class Builder:
    def __init__(self) -> None:
        self.kv: list[tuple[str, int, object]] = []
        self.tensors: list[tuple[str, list[int], int, bytes]] = []

    def scalar(self, key: str, kind: int, value) -> None:
        self.kv.append((key, kind, value))

    def arr_str(self, key: str, values: list[str]) -> None:
        self.kv.append((key, 9, (8, values)))

    def arr_bool(self, key: str, values: list[bool]) -> None:
        self.kv.append((key, 9, (7, values)))

    def tensor(self, name: str, dims: list[int], data: bytes, ggml_type: int = 0) -> None:
        self.tensors.append((name, dims, ggml_type, data))

    def write(self, path: pathlib.Path, align: int = 32) -> None:
        out = bytearray()
        out += struct.pack("<I", 0x46554747)
        out += struct.pack("<I", 3)
        out += struct.pack("<Q", len(self.tensors))
        out += struct.pack("<Q", len(self.kv))

        def wstr(s: str) -> None:
            raw = s.encode("utf-8")
            out.extend(struct.pack("<Q", len(raw)))
            out.extend(raw)

        for key, kind, value in self.kv:
            wstr(key)
            out += struct.pack("<I", kind)
            if kind == 8:
                wstr(str(value))
            elif kind == 4:
                out += struct.pack("<I", int(value))
            elif kind == 6:
                out += struct.pack("<f", float(value))
            elif kind == 9:
                inner, values = value
                out += struct.pack("<I", inner)
                out += struct.pack("<Q", len(values))
                for item in values:
                    if inner == 8:
                        wstr(str(item))
                    elif inner == 7:
                        out += struct.pack("<B", 1 if item else 0)
                    else:
                        raise SystemExit(f"不支持的数组内类型 {inner}")

        offsets = []
        cursor = 0
        for name, dims, _t, data in self.tensors:
            wstr(name)
            out += struct.pack("<I", len(dims))
            for d in dims:
                out += struct.pack("<Q", d)
            out += struct.pack("<I", _t)
            out += struct.pack("<Q", cursor)
            offsets.append(cursor)
            cursor += len(data)
        while len(out) % align != 0:
            out += b"\x00"
        for (_name, _dims, _t, data) in self.tensors:
            out += data
        path.write_bytes(bytes(out))


def rmsnorm(x, w, eps=RMS_EPS):
    ss = sum(v * v for v in x) / len(x) + eps
    scale = 1.0 / math.sqrt(ss)
    return [w[i] * x[i] * scale for i in range(len(x))]


def rmsnorm_heads(v, w, n_heads, head_dim):
    out = list(v)
    for h in range(n_heads):
        base = v[h * head_dim:(h + 1) * head_dim]
        ss = sum(x * x for x in base) / head_dim + RMS_EPS
        scale = 1.0 / math.sqrt(ss)
        for i in range(head_dim):
            out[h * head_dim + i] = w[i] * base[i] * scale
    return out


def rope(v, theta, pos, n_heads, head_dim):
    out = list(v)
    half = head_dim // 2
    freq = [theta ** (-2.0 * i / head_dim) for i in range(half)]
    for h in range(n_heads):
        off = h * head_dim
        for i in range(half):
            ang = pos * freq[i]
            c, s = math.cos(ang), math.sin(ang)
            x0 = v[off + i]
            x1 = v[off + half + i]
            out[off + i] = x0 * c - x1 * s
            out[off + half + i] = x0 * s + x1 * c
    return out


def gelu_tanh(v):
    c = 0.7978845608 * (v + 0.044715 * v ** 3)
    return 0.5 * v * (1.0 + math.tanh(c))


def matvec(w, x, n_out, n_in):
    return [sum(w[o * n_in + i] * x[i] for i in range(n_in)) for o in range(n_out)]


def main() -> int:
    root = pathlib.Path(__file__).resolve().parent
    rng = random.Random(20260513)
    q_dim = N_HEAD * HEAD_DIM
    kv_dim = N_KV * HEAD_DIM

    def f32(values):
        return b"".join(struct.pack("<f", float(v)) for v in values)

    def mat(rows: int, cols: int, scale: float) -> list[float]:
        return [rng.uniform(-scale, scale) for _ in range(rows * cols)]

    b = Builder()
    b.scalar("general.architecture", 8, "gemma3")
    b.scalar("general.name", 8, "shadow-tiny-gemma")
    b.scalar("gemma3.block_count", 4, N_LAYER)
    b.scalar("gemma3.embedding_length", 4, N_EMBD)
    b.scalar("gemma3.feed_forward_length", 4, N_FF)
    b.scalar("gemma3.attention.head_count", 4, N_HEAD)
    b.scalar("gemma3.attention.head_count_kv", 4, N_KV)
    b.scalar("gemma3.attention.key_length", 4, HEAD_DIM)
    b.scalar("gemma3.attention.value_length", 4, HEAD_DIM)
    b.scalar("gemma3.attention.sliding_window", 4, WINDOW)
    b.scalar("gemma3.attention.layer_norm_rms_epsilon", 6, RMS_EPS)
    b.scalar("gemma3.attention.sliding_window_pattern", 9, (7, [bool(v) for v in PATTERN]))
    b.scalar("gemma3.rope.freq_base", 6, ROPE_GLOBAL)
    b.scalar("gemma3.context_length", 4, N_CTX)
    b.scalar("gemma3.final_logit_softcapping", 6, FINAL_SOFT_CAP)
    b.scalar("tokenizer.ggml.model", 8, "llama")
    b.scalar("tokenizer.ggml.eos_token_id", 4, EOS)
    b.arr_str("tokenizer.ggml.tokens", TOKENS)

    emb = mat(N_VOCAB, N_EMBD, 0.5)
    b.tensor("token_embd.weight", [N_EMBD, N_VOCAB], f32(emb))

    layers = []
    for layer in range(N_LAYER):
        wq = mat(q_dim, N_EMBD, 0.3)
        wk = mat(kv_dim, N_EMBD, 0.3)
        wv = mat(kv_dim, N_EMBD, 0.3)
        wo = mat(N_EMBD, q_dim, 0.3)
        gate = mat(N_FF, N_EMBD, 0.3)
        up = mat(N_FF, N_EMBD, 0.3)
        down = mat(N_EMBD, N_FF, 0.3)
        attn_norm = [rng.uniform(0.6, 1.2) for _ in range(N_EMBD)]
        post_attn = [rng.uniform(0.6, 1.2) for _ in range(N_EMBD)]
        ffn_norm = [rng.uniform(0.6, 1.2) for _ in range(N_EMBD)]
        post_ffw = [rng.uniform(0.6, 1.2) for _ in range(N_EMBD)]
        q_norm = [rng.uniform(0.8, 1.2) for _ in range(HEAD_DIM)]
        k_norm = [rng.uniform(0.8, 1.2) for _ in range(HEAD_DIM)]
        layers.append(dict(wq=wq, wk=wk, wv=wv, wo=wo, gate=gate, up=up, down=down,
                           attn_norm=attn_norm, post_attn=post_attn, ffn_norm=ffn_norm,
                           post_ffw=post_ffw, q_norm=q_norm, k_norm=k_norm))
        b.tensor(f"blk.{layer}.attn_norm.weight", [N_EMBD], f32(attn_norm))
        b.tensor(f"blk.{layer}.attn_q.weight", [N_EMBD, q_dim], f32(wq))
        b.tensor(f"blk.{layer}.attn_k.weight", [N_EMBD, kv_dim], f32(wk))
        b.tensor(f"blk.{layer}.attn_v.weight", [N_EMBD, kv_dim], f32(wv))
        b.tensor(f"blk.{layer}.attn_q_norm.weight", [HEAD_DIM], f32(q_norm))
        b.tensor(f"blk.{layer}.attn_k_norm.weight", [HEAD_DIM], f32(k_norm))
        b.tensor(f"blk.{layer}.attn_output.weight", [q_dim, N_EMBD], f32(wo))
        b.tensor(f"blk.{layer}.post_attention_norm.weight", [N_EMBD], f32(post_attn))
        b.tensor(f"blk.{layer}.ffn_norm.weight", [N_EMBD], f32(ffn_norm))
        b.tensor(f"blk.{layer}.ffn_gate.weight", [N_EMBD, N_FF], f32(gate))
        b.tensor(f"blk.{layer}.ffn_up.weight", [N_EMBD, N_FF], f32(up))
        b.tensor(f"blk.{layer}.ffn_down.weight", [N_FF, N_EMBD], f32(down))
        b.tensor(f"blk.{layer}.post_ffw_norm.weight", [N_EMBD], f32(post_ffw))
    out_norm = [rng.uniform(0.6, 1.2) for _ in range(N_EMBD)]
    out_w = mat(N_VOCAB, N_EMBD, 0.4)
    b.tensor("output_norm.weight", [N_EMBD], f32(out_norm))
    b.tensor("output.weight", [N_EMBD, N_VOCAB], f32(out_w))
    b.write(root / "tiny_gemma.gguf")

    # ---------------- 参考前向（float64） ----------------
    scale = math.sqrt(N_EMBD)
    kcache = [[0.0] * kv_dim for _ in range(N_LAYER * N_CTX)]
    vcache = [[0.0] * kv_dim for _ in range(N_LAYER * N_CTX)]
    x = [0.0] * N_EMBD
    logits = [0.0] * N_VOCAB
    for pos, tid in enumerate(IDS):
        x = [emb[tid * N_EMBD + i] * scale for i in range(N_EMBD)]
        for layer in range(N_LAYER):
            L = layers[layer]
            local = bool(PATTERN[layer]) and WINDOW > 0
            theta = ROPE_LOCAL if local else ROPE_GLOBAL
            xb = rmsnorm(x, L["attn_norm"])
            q = matvec(L["wq"], xb, q_dim, N_EMBD)
            k = matvec(L["wk"], xb, kv_dim, N_EMBD)
            v = matvec(L["wv"], xb, kv_dim, N_EMBD)
            q = rmsnorm_heads(q, L["q_norm"], N_HEAD, HEAD_DIM)
            k = rmsnorm_heads(k, L["k_norm"], N_KV, HEAD_DIM)
            q = rope(q, theta, pos, N_HEAD, HEAD_DIM)
            k = rope(k, theta, pos, N_KV, HEAD_DIM)
            kcache[layer * N_CTX + pos] = k
            vcache[layer * N_CTX + pos] = v
            lo = max(0, pos - WINDOW + 1) if local else 0
            attn_out = [0.0] * q_dim
            for h in range(N_HEAD):
                kvh = h if kvh_ok(N_KV) else 0
                kvh = min(h, N_KV - 1)
                scores = []
                for t in range(lo, pos + 1):
                    kk = kcache[layer * N_CTX + t][kvh * HEAD_DIM:(kvh + 1) * HEAD_DIM]
                    acc = sum(q[h * HEAD_DIM + i] * kk[i] for i in range(HEAD_DIM))
                    scores.append(acc / math.sqrt(HEAD_DIM))
                m = max(scores)
                ex = [math.exp(s - m) for s in scores]
                tot = sum(ex)
                probs = [e / tot for e in ex]
                for t in range(lo, pos + 1):
                    vv = vcache[layer * N_CTX + t][kvh * HEAD_DIM:(kvh + 1) * HEAD_DIM]
                    w = probs[t - lo]
                    for i in range(HEAD_DIM):
                        attn_out[h * HEAD_DIM + i] += w * vv[i]
            proj = matvec(L["wo"], attn_out, N_EMBD, q_dim)
            x = [x[i] + rmsnorm(proj, L["post_attn"])[i] for i in range(N_EMBD)]
            xb = rmsnorm(x, L["ffn_norm"])
            g = matvec(L["gate"], xb, N_FF, N_EMBD)
            u = matvec(L["up"], xb, N_FF, N_EMBD)
            h = [gelu_tanh(g[i]) * u[i] for i in range(N_FF)]
            d = matvec(L["down"], h, N_EMBD, N_FF)
            x = [x[i] + rmsnorm(d, L["post_ffw"])[i] for i in range(N_EMBD)]
        xn = rmsnorm(x, out_norm)
        logits = matvec(out_w, xn, N_VOCAB, N_EMBD)
        logits = [FINAL_SOFT_CAP * math.tanh(v / FINAL_SOFT_CAP) for v in logits]

    root.joinpath("tiny_gemma_expect.txt").write_text(
        "\n".join(f"{v:.8f}" for v in logits) + "\n", encoding="utf-8")
    root.joinpath("tiny_gemma_meta.json").write_text(json.dumps({
        "n_embd": N_EMBD, "n_head": N_HEAD, "head_dim": HEAD_DIM, "n_kv": N_KV,
        "n_ff": N_FF, "n_layer": N_LAYER, "n_vocab": N_VOCAB, "ids": IDS,
        "window": WINDOW, "pattern": PATTERN, "tokens": TOKENS[:4],
        "encode_hello_world": [2, 3],
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"已生成 {root/'tiny_gemma.gguf'}（{(root/'tiny_gemma.gguf').stat().st_size} 字节）")
    return 0


def kvh_ok(n: int) -> bool:
    return n > 0


if __name__ == "__main__":
    raise SystemExit(main())
