#!/usr/bin/env python3
"""生成一份合成 tiny GGUF（qwen2 架构），用于在普通 Linux 主机上验证纯 C11 解码内核。

不是生产权重：所有数值都是脚本内确定性构造的，只为了验证
GGUF 解析 / Q4_K·Q4_0·F16 反量化 / 分词 / 前向 / 流式输出这条链路真的跑得通。
"""
from __future__ import annotations

import json
import math
import pathlib
import random
import struct

QK_K = 256
QK = 32

# GPT-2/Qwen byte ↔ unicode 双射，与 C 侧 init_byte_maps 完全一致
def _byte_maps() -> dict[int, int]:
    printable = [(b >= 33 and b <= 126) or (b >= 161 and b <= 172) or (b >= 174 and b <= 255)
                 for b in range(256)]
    out = {}
    n = 0
    for b in range(256):
        if printable[b]:
            out[b] = b
        else:
            out[b] = 256 + n
            n += 1
    return out


B2U = _byte_maps()


def bstr(raw: bytes) -> str:
    return "".join(chr(B2U[b]) for b in raw)


def fp16_bits(v: float) -> int:
    """float32 → float16 位模式（截断法即可，测试数值都在可精确表示范围）。"""
    bits = struct.unpack("<I", struct.pack("<f", v))[0]
    sign = (bits >> 16) & 0x8000
    exp = ((bits >> 23) & 0xFF) - 127 + 15
    man = bits & 0x7FFFFF
    if exp <= 0:
        return sign
    if exp >= 31:
        return sign | 0x7C00
    return sign | (exp << 10) | (man >> 13)


class Builder:
    def __init__(self) -> None:
        self.kv: list[tuple[str, int, object]] = []
        self.tensors: list[tuple[str, list[int], int, bytes]] = []

    def add_scalar(self, key: str, kind: int, value) -> None:
        self.kv.append((key, kind, value))

    def add_array_str(self, key: str, values: list[str]) -> None:
        self.kv.append((key, 9, (8, values)))

    def add_array_i32(self, key: str, values: list[int]) -> None:
        self.kv.append((key, 9, (5, values)))

    def add_tensor(self, name: str, dims: list[int], ggml_type: int, data: bytes) -> None:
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
            elif kind == 5:
                out += struct.pack("<i", int(value))
            elif kind == 6:
                out += struct.pack("<f", float(value))
            elif kind == 7:
                out += struct.pack("<B", 1 if value else 0)
            elif kind == 9:
                inner, values = value
                out += struct.pack("<I", inner)
                out += struct.pack("<Q", len(values))
                for item in values:
                    if inner == 8:
                        wstr(str(item))
                    elif inner == 5:
                        out += struct.pack("<i", int(item))
                    else:
                        raise SystemExit(f"不支持的数组内类型 {inner}")

        offsets = []
        cursor = 0
        for name, dims, ggml_type, data in self.tensors:
            wstr(name)
            out += struct.pack("<I", len(dims))
            for d in dims:
                out += struct.pack("<Q", d)
            out += struct.pack("<I", ggml_type)
            out += struct.pack("<Q", cursor)
            offsets.append(cursor)
            cursor += len(data)
        while len(out) % align != 0:
            out += b"\x00"
        for (name, dims, ggml_type, data), _ in zip(self.tensors, offsets):
            out += data
        path.write_bytes(bytes(out))


def q4_0_block(values: list[float], d: float) -> bytes:
    """d 与量化值一起构造：值 = d*(nibble-8)，用于与 C 侧反量化逐元素对账。"""
    q = [max(0, min(15, int(round(v / d + 8)))) for v in values]
    out = bytearray(struct.pack("<H", fp16_bits(d)))
    for j in range(16):
        out.append((q[j] & 0xF) | ((q[j + 16] & 0xF) << 4))
    return bytes(out)


def q4_0_expected(values: list[float], d: float) -> list[float]:
    q = [max(0, min(15, int(round(v / d + 8)))) for v in values]
    return [d * (v - 8) for v in q]


def q4_k_block(scales: list[int], mins: list[int], nibbles: list[int], d: float,
               dmin: float) -> bytes:
    """按 ggml Q4_K 布局打包 8 个子块（各 32 值）。"""
    assert len(scales) == 8 and len(mins) == 8 and len(nibbles) == 256
    out = bytearray()
    out += struct.pack("<H", fp16_bits(d))
    out += struct.pack("<H", fp16_bits(dmin))
    packed = [0] * 12
    for j in range(4):
        # 前 8 字节：低 6 位存 scale_j / min_j，高 2 位存 scale_{j+4} / min_{j+4} 的第 4-5 位
        packed[j] = (scales[j] & 63) | (((scales[j + 4] >> 4) & 3) << 6)
        packed[j + 4] = (mins[j] & 63) | (((mins[j + 4] >> 4) & 3) << 6)
        # 后 4 字节：低半字节存 scale_{j+4} 的低 4 位，高半字节存 min_{j+4} 的低 4 位
        packed[j + 8] = (scales[j + 4] & 0xF) | ((mins[j + 4] & 0xF) << 4)
    out += bytes(packed)
    # qs：每 32 字节覆盖两个子块（低半字节 = 前 32 值，高半字节 = 后 32 值）
    for pair in range(4):
        for l in range(32):
            lo = nibbles[pair * 64 + l] & 0xF
            hi = nibbles[pair * 64 + 32 + l] & 0xF
            out.append(lo | (hi << 4))
    return bytes(out)


def q4_k_expected(scales: list[int], mins: list[int], nibbles: list[int], d: float,
                  dmin: float) -> list[float]:
    out = []
    for j in range(8):
        for l in range(32):
            raw = nibbles[j * 32 + l]
            out.append(d * scales[j] * raw - dmin * mins[j])
    assert len(out) == 256
    return out


def main() -> int:
    root = pathlib.Path(__file__).resolve().parent
    out_gguf = root / "tiny_qwen.gguf"
    out_expect = root / "tiny_expect.json"

    rng = random.Random(20260513)
    n_embd, n_ff, n_layer, n_head, n_head_kv, n_ctx = 64, 256, 1, 2, 1, 128
    specials = ["<|im_start|>", "<|im_end|>", "<|endoftext|>"]
    multi = [" hello", " world", "你好", "世界"]
    tokens = [bstr(bytes([b])) for b in range(256)] + specials + [bstr(s.encode()) for s in multi]
    merges = ["h e", "l l", "he l", "hel l", "hell o"]
    n_vocab = len(tokens)
    eos = tokens.index("<|im_end|>")

    b = Builder()
    b.add_scalar("general.architecture", 8, "qwen2")
    b.add_scalar("general.name", 8, "shadow-tiny-test")
    b.add_scalar("qwen2.block_count", 4, n_layer)
    b.add_scalar("qwen2.embedding_length", 4, n_embd)
    b.add_scalar("qwen2.feed_forward_length", 4, n_ff)
    b.add_scalar("qwen2.attention.head_count", 4, n_head)
    b.add_scalar("qwen2.attention.head_count_kv", 4, n_head_kv)
    b.add_scalar("qwen2.attention.layer_norm_rms_epsilon", 6, 1e-6)
    b.add_scalar("qwen2.rope.freq_base", 6, 10000.0)
    b.add_scalar("qwen2.context_length", 4, n_ctx)
    b.add_scalar("tokenizer.ggml.eos_token_id", 4, eos)
    b.add_scalar("tokenizer.ggml.bos_token_id", 4, 1)
    b.add_array_str("tokenizer.ggml.tokens", tokens)
    b.add_array_str("tokenizer.ggml.merges", merges)
    b.add_array_i32("tokenizer.ggml.token_type", [1] * n_vocab)

    # 反量化对账张量：Q4_K / Q4_0 / F16 各 256 个元素
    scales = [rng.randint(1, 40) for _ in range(8)]
    mins = [rng.randint(0, 30) for _ in range(8)]
    nibbles = [rng.randint(0, 15) for _ in range(256)]
    q4k = q4_k_block(scales, mins, nibbles, 0.5, 0.25)
    exp_k = q4_k_expected(scales, mins, nibbles, 0.5, 0.25)
    b.add_tensor("probe_q4k.weight", [256], 12, q4k)

    vals0 = [rng.uniform(-1.0, 1.0) for _ in range(256)]
    q40 = b"".join(q4_0_block(vals0[i:i + 32], 0.125) for i in range(0, 256, 32))
    exp0 = []
    for i in range(0, 256, 32):
        exp0.extend(q4_0_expected(vals0[i:i + 32], 0.125))
    b.add_tensor("probe_q40.weight", [256], 2, q40)

    vals16 = [rng.uniform(-2.0, 2.0) for _ in range(256)]
    f16 = b"".join(struct.pack("<H", fp16_bits(v)) for v in vals16)
    exp16 = [struct.unpack("<e", struct.pack("<H", fp16_bits(v)))[0] for v in vals16]
    b.add_tensor("probe_f16.weight", [256], 1, f16)

    def q4k_matrix(rows: int, cols: int) -> bytes:
        data = bytearray()
        for _ in range(rows * cols // QK_K):
            sc = [rng.randint(1, 30) for _ in range(8)]
            mn = [0] * 8
            nb = [rng.randint(0, 15) for _ in range(256)]
            data += q4_k_block(sc, mn, nb, 0.05, 0.0)
        return bytes(data)

    def q40_matrix(rows: int, cols: int) -> bytes:
        data = bytearray()
        for _ in range(rows * cols // QK):
            data += q4_0_block([rng.uniform(-0.05, 0.05) for _ in range(32)], 0.01)
        return bytes(data)

    def f32_vec(n: int) -> bytes:
        return b"".join(struct.pack("<f", 1.0) for _ in range(n))

    b.add_tensor("token_embd.weight", [n_embd, n_vocab], 2, q40_matrix(n_vocab, n_embd))
    for layer in range(n_layer):
        b.add_tensor(f"blk.{layer}.attn_norm.weight", [n_embd], 0, f32_vec(n_embd))
        b.add_tensor(f"blk.{layer}.attn_q.weight", [n_embd, n_embd], 12, q4k_matrix(n_embd, n_embd))
        b.add_tensor(f"blk.{layer}.attn_k.weight", [n_embd, n_head_kv * (n_embd // n_head)], 12,
                     q4k_matrix(n_head_kv * (n_embd // n_head), n_embd))
        b.add_tensor(f"blk.{layer}.attn_v.weight", [n_embd, n_head_kv * (n_embd // n_head)], 12,
                     q4k_matrix(n_head_kv * (n_embd // n_head), n_embd))
        b.add_tensor(f"blk.{layer}.attn_output.weight", [n_embd, n_embd], 2,
                     q40_matrix(n_embd, n_embd))
        b.add_tensor(f"blk.{layer}.ffn_norm.weight", [n_embd], 0, f32_vec(n_embd))
        b.add_tensor(f"blk.{layer}.ffn_gate.weight", [n_embd, n_ff], 12, q4k_matrix(n_ff, n_embd))
        b.add_tensor(f"blk.{layer}.ffn_up.weight", [n_embd, n_ff], 12, q4k_matrix(n_ff, n_embd))
        b.add_tensor(f"blk.{layer}.ffn_down.weight", [n_ff, n_embd], 12, q4k_matrix(n_embd, n_ff))
    b.add_tensor("output_norm.weight", [n_embd], 0, f32_vec(n_embd))
    b.add_tensor("output.weight", [n_embd, n_vocab], 1,
                 b"".join(struct.pack("<H", fp16_bits(rng.uniform(-0.1, 0.1))) for _ in range(n_vocab)))
    # output.weight 每个 token 需要 n_embd 个值
    b.tensors[-1] = ("output.weight", [n_embd, n_vocab], 1,
                     b"".join(struct.pack("<H", fp16_bits(rng.uniform(-0.1, 0.1)))
                              for _ in range(n_vocab * n_embd)))

    b.write(out_gguf)
    out_expect.write_text(json.dumps({
        "n_embd": n_embd,
        "n_vocab": n_vocab,
        "probe_q4k": exp_k,
        "probe_q40": exp0,
        "probe_f16": exp16,
    }), encoding="utf-8")
    print(f"已生成 {out_gguf}（{out_gguf.stat().st_size} 字节），对账文件 {out_expect}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
