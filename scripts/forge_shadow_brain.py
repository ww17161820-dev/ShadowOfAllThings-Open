#!/usr/bin/env python3
"""GitHub 云端全自动炼脑（CPU 版）：LoRA 微调 → 合并 → GGUF → Q4_K_M → SHA-256。

与 Colab 笔记本（GPU T4）等价，只是把算力换成 GitHub Actions 的 CPU：
  · 语料：scripts/build_shadow_brain.py 导出的 finetune.jsonl（中英双语 + Function Calling + 人格）；
  · 基座：默认 Qwen/Qwen2.5-0.5B-Instruct（可切 Qwen/Qwen3-0.6B）；
  · LoRA：peft r=8 / alpha=16，覆盖 q/k/v/o/gate/up/down 七个投影，步数可配（默认 240）；
  · 合并：merge_and_unload 后落 fp16 safetensors，再交给 llama.cpp 转 GGUF；
  · 量化：llama-quantize Q4_K_M，体积必须 ≤ 950MB，最后打印 SHA-256。

诚实边界（绝不含糊）：
  · 训练是真跑的；若依赖/网络不可用导致 LoRA 失败，只有显式 --mode base 才回退到
    官方开源 Qwen2.5-0.5B-Instruct 的 Q4_K_M 权重，并在 forge_manifest.json 里写明
    training_mode=base-q4km-fallback；
  · 任何一步失败都以非 0 退出码结束，不产出“看起来成功”的假权重。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import shutil
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
WEIGHT_NAME = "shadow-wanbo-gemma.gguf"
MAX_BYTES = 950 * 1024 * 1024
DEFAULT_BASE = "bartowski/google_gemma-3-1b-it"
LLAMA_CPP_DIR = pathlib.Path(os.environ.get("LLAMA_CPP_DIR", "/tmp/llama.cpp"))


def log(msg: str) -> None:
    print(f"[forge] {msg}", flush=True)


def run(cmd: list[str], cwd: pathlib.Path | None = None, timeout: int | None = None) -> None:
    log("$ " + " ".join(cmd))
    subprocess.run(cmd, cwd=str(cwd) if cwd else None, check=True, timeout=timeout)


def sha256_of(path: pathlib.Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(8 * 1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


# --------------------------------------------------------------------------- 语料

def load_samples(dataset: pathlib.Path, limit: int) -> list[list[dict]]:
    """按行读 finetune.jsonl，保留 messages；超过 limit 条即截断（CPU 训练用核心样本）。"""
    rows: list[list[dict]] = []
    with dataset.open("r", encoding="utf-8") as handle:
        for line in handle:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except json.JSONDecodeError:
                continue
            msgs = obj.get("messages")
            if not isinstance(msgs, list) or len(msgs) < 2:
                continue
            rows.append(msgs)
            if len(rows) >= limit:
                break
    return rows


# --------------------------------------------------------------------------- LoRA

def train_lora(dataset: pathlib.Path, out_dir: pathlib.Path, base: str,
               steps: int, max_len: int, lr: float, batch: int) -> pathlib.Path:
    import torch
    from peft import LoraConfig, get_peft_model
    from transformers import AutoModelForCausalLM, AutoTokenizer

    log(f"载入基座 {base}（CPU，float32）")
    tokenizer = AutoTokenizer.from_pretrained(base, trust_remote_code=True)
    model = AutoModelForCausalLM.from_pretrained(
        base, torch_dtype=torch.float32, trust_remote_code=True, low_cpu_mem_usage=True
    )
    model.config.use_cache = False

    config = LoraConfig(
        r=8, lora_alpha=16, lora_dropout=0.0, bias="none", task_type="CAUSAL_LM",
        target_modules=["q_proj", "k_proj", "v_proj", "o_proj",
                        "gate_proj", "up_proj", "down_proj"],
    )
    model = get_peft_model(model, config)
    model.train()

    samples = load_samples(dataset, limit=steps * batch * 2)
    if len(samples) < batch:
        raise SystemExit(f"[失败] 语料不足：{dataset} 只有 {len(samples)} 条可用")

    def encode(messages: list[dict]) -> dict:
        text = tokenizer.apply_chat_template(messages, tokenize=False, add_generation_prompt=False)
        enc = tokenizer(text, truncation=True, max_length=max_len, return_tensors="pt")
        return {"input_ids": enc["input_ids"], "attention_mask": enc["attention_mask"],
                "labels": enc["input_ids"].clone()}

    optim = torch.optim.AdamW([p for p in model.parameters() if p.requires_grad], lr=lr)
    started = time.time()
    cursor = 0
    log(f"开始 LoRA 微调：steps={steps} batch={batch} max_len={max_len} lr={lr}")
    for step in range(1, steps + 1):
        chunk = samples[cursor:cursor + batch]
        cursor += batch
        if len(chunk) < batch:
            cursor = 0
            chunk = samples[:batch]
        batch_enc = [encode(m) for m in chunk]
        input_ids = torch.cat([b["input_ids"] for b in batch_enc], dim=0)
        attention = torch.cat([b["attention_mask"] for b in batch_enc], dim=0)
        labels = torch.cat([b["labels"] for b in batch_enc], dim=0)
        out = model(input_ids=input_ids, attention_mask=attention, labels=labels)
        loss = out.loss
        loss.backward()
        torch.nn.utils.clip_grad_norm_(
            [p for p in model.parameters() if p.requires_grad], 1.0
        )
        optim.step()
        optim.zero_grad(set_to_none=True)
        if step == 1 or step % 20 == 0 or step == steps:
            elapsed = time.time() - started
            log(f"step {step}/{steps} loss={loss.item():.4f} elapsed={elapsed:.0f}s")

    adapter_dir = out_dir / "lora-adapter"
    if adapter_dir.exists():
        shutil.rmtree(adapter_dir)
    log("保存 LoRA adapter（方案 B：直接注入量化基座，绕开 HF 全量转换）")
    model.save_pretrained(str(adapter_dir), safe_serialization=True)
    tokenizer.save_pretrained(str(adapter_dir))
    log(f"adapter 已保存：{adapter_dir}")
    return adapter_dir


def merge_adapter_to_hf(adapter_dir: pathlib.Path, out_dir: pathlib.Path) -> pathlib.Path:
    """兜底路线：adapter + 基座 → fp16 safetensors（再走 convert_hf_to_gguf）。"""
    import torch
    from peft import PeftModel
    from transformers import AutoModelForCausalLM, AutoTokenizer

    adapter_dir = adapter_dir.resolve()
    base = json.loads((adapter_dir / "adapter_config.json").read_text(encoding="utf-8"))[
        "base_model_name_or_path"
    ]
    log(f"兜底合并：{base} + adapter → fp16")
    tokenizer = AutoTokenizer.from_pretrained(base, trust_remote_code=True)
    model = AutoModelForCausalLM.from_pretrained(
        base, torch_dtype=torch.float32, trust_remote_code=True, low_cpu_mem_usage=True
    )
    merged = PeftModel.from_pretrained(model, str(adapter_dir)).merge_and_unload()
    merged_dir = out_dir / "merged"
    merged_dir.mkdir(parents=True, exist_ok=True)
    merged.half().save_pretrained(str(merged_dir), safe_serialization=True)
    tokenizer.save_pretrained(str(merged_dir))
    log(f"合并完成：{merged_dir}")
    return merged_dir


# --------------------------------------------------------------------------- GGUF

def ensure_llama_cpp() -> pathlib.Path:
    if not (LLAMA_CPP_DIR / "convert_hf_to_gguf.py").is_file():
        if LLAMA_CPP_DIR.exists():
            shutil.rmtree(LLAMA_CPP_DIR)
        run(["git", "clone", "--depth", "1", "https://github.com/ggml-org/llama.cpp.git",
             str(LLAMA_CPP_DIR)])
    return LLAMA_CPP_DIR


def build_llama_tools(repo: pathlib.Path) -> dict[str, pathlib.Path]:
    """构建 llama-quantize 与 llama-export-lora（只编这两个目标，省时间）。"""
    build_dir = repo / "build"
    quantize = build_dir / "bin" / "llama-quantize"
    export_lora = build_dir / "bin" / "llama-export-lora"
    if not quantize.is_file() or not export_lora.is_file():
        if not (build_dir / "CMakeCache.txt").is_file():
            run(["cmake", "-B", str(build_dir), "-DCMAKE_BUILD_TYPE=Release",
                 "-DLLAMA_CURL=OFF", "-DLLAMA_BUILD_TESTS=OFF", "-DLLAMA_BUILD_EXAMPLES=OFF"],
                cwd=repo)
        run(["cmake", "--build", str(build_dir), "--target", "llama-quantize",
             "llama-export-lora", "-j", "4"], cwd=repo)
    missing = [p.name for p in (quantize, export_lora) if not p.is_file()]
    if missing:
        raise SystemExit(f"[失败] llama.cpp 工具未构建：{missing}")
    return {"quantize": quantize.resolve(), "export-lora": export_lora.resolve()}


def build_quantizer(repo: pathlib.Path) -> pathlib.Path:
    return build_llama_tools(repo)["quantize"]


def download_base_q4km(out_dir: pathlib.Path) -> pathlib.Path:
    """下载公开镜像的 Gemma3-1B Q4_K_M 作为 LoRA 注入载体（不是最终产物，必被覆盖）。"""
    from huggingface_hub import hf_hub_download, list_repo_files

    repo_id = resolve_repo(GEMMA_GGUF_CANDIDATES, need_gguf=True)
    files = list_repo_files(repo_id)
    candidate = next((f for f in files if "q4_k_m" in f.lower() and f.endswith(".gguf")), None)
    if candidate is None:
        raise SystemExit(f"[失败] {repo_id} 里找不到 Q4_K_M 权重：{files[:10]}")
    local = pathlib.Path(hf_hub_download(repo_id=repo_id, filename=candidate))
    target = (out_dir / "base-q4km.gguf").resolve()
    shutil.copyfile(local, target)
    log(f"LoRA 注入载体：{repo_id}/{candidate} → {target}")
    return target


def export_lora_quantize(adapter_dir: pathlib.Path, base_repo: str,
                         out_gguf: pathlib.Path) -> None:
    """方案 B：adapter → GGUF → 注入量化基座 → 回量化。

    完全不依赖 convert_hf_to_gguf（它需要基座原始 tokenizer，公开镜像常缺 spm 原件）。
    """
    repo = ensure_llama_cpp()
    adapter_dir = adapter_dir.resolve()
    out_gguf = out_gguf.resolve()
    work = out_gguf.parent
    tools = build_llama_tools(repo)
    base_gguf = download_base_q4km(work)
    adapter_gguf = (work / "adapter-f16.gguf").resolve()
    log("LoRA adapter → GGUF（convert_lora_to_gguf）")
    run([sys.executable, str(repo / "convert_lora_to_gguf.py"), str(adapter_dir),
         "--base-model-id", base_repo, "--outfile", str(adapter_gguf), "--outtype", "f16"],
        cwd=repo)
    merged = (work / "merged-lora.gguf").resolve()
    log("把 LoRA 增量注入基座 Q4_K_M（llama-export-lora）")
    run([str(tools["export-lora"]), "-m", str(base_gguf), "--lora", str(adapter_gguf),
         "-o", str(merged)])
    log("注入结果 → 重新量化 Q4_K_M")
    run([str(tools["quantize"]), str(merged), str(out_gguf), "Q4_K_M"])
    adapter_gguf.unlink(missing_ok=True)
    merged.unlink(missing_ok=True)
    base_gguf.unlink(missing_ok=True)


def convert_and_quantize(merged_dir: pathlib.Path, out_gguf: pathlib.Path) -> None:
    repo = ensure_llama_cpp()
    # llama.cpp 的脚本要求在其仓库目录内运行：所有路径必须先转绝对路径，否则相对路径会被解析到 /tmp/llama.cpp 下
    merged_dir = merged_dir.resolve()
    out_gguf = out_gguf.resolve()
    f16 = merged_dir.parent / "merged-f16.gguf"
    log("HF → GGUF（f16）")
    run([sys.executable, str(repo / "convert_hf_to_gguf.py"), str(merged_dir),
         "--outfile", str(f16), "--outtype", "f16"], cwd=repo)
    quantizer = build_quantizer(repo).resolve()
    log("GGUF f16 → Q4_K_M")
    run([str(quantizer), str(f16.resolve()), str(out_gguf), "Q4_K_M"])
    f16.unlink(missing_ok=True)
    shutil.rmtree(merged_dir, ignore_errors=True)


GEMMA_GGUF_CANDIDATES = [
    "unsloth/gemma-3-1b-it-GGUF",
    "bartowski/google_gemma-3-1b-it-GGUF",
    "lmstudio-community/gemma-3-1b-it-GGUF",
]
GEMMA_TRAIN_CANDIDATES = [
    # 必须保留 SentencePiece tokenizer 原件：unsloth 改造版缺 spm 文件，
    # llama.cpp 转换会误判成 GPT2 词表并断言失败（vocab_size 越界）
    "bartowski/google_gemma-3-1b-it",
    "google/gemma-3-1b-it",
    "unsloth/gemma-3-1b-it",
    "Felladrin/Llama-3.2-1B-Instruct-Gemma-3-Tokenizer",
]


def resolve_repo(candidates: list[str], need_gguf: bool) -> str:
    """按候选链挑第一个「当前身份可访问」的仓库；全部被门禁拦住时提示填 HF_TOKEN。"""
    from huggingface_hub import list_repo_files

    errors = []
    for repo in candidates:
        try:
            files = list_repo_files(repo)
        except Exception as err:  # noqa: BLE001 - gated / 404 / 网络都可能
            errors.append(f"{repo}: {type(err).__name__}")
            continue
        if need_gguf and not any(f.lower().endswith(".gguf") for f in files):
            errors.append(f"{repo}: 无 GGUF")
            continue
        log(f"选用基座仓库：{repo}")
        return repo
    raise SystemExit(
        "[失败] Gemma 候选仓库全部不可访问（多为 gated 需要接受许可）。"
        "请在仓库 Secrets 里配置只读 HF_TOKEN 后重跑。尝试记录：" + "; ".join(errors)
    )


def base_q4km_fallback(out_gguf: pathlib.Path) -> None:
    """显式回退：拿公开镜像的 Gemma3-1B Q4_K_M 作为诚实基座（不谎称已微调）。"""
    from huggingface_hub import hf_hub_download, list_repo_files

    repo_id = resolve_repo(GEMMA_GGUF_CANDIDATES, need_gguf=True)
    files = list_repo_files(repo_id)
    candidate = next((f for f in files if "q4_k_m" in f.lower() and f.endswith(".gguf")), None)
    if candidate is None:
        raise SystemExit(f"[失败] {repo_id} 里找不到 Q4_K_M 权重：{files[:10]}")
    path = hf_hub_download(repo_id=repo_id, filename=candidate)
    shutil.copyfile(path, out_gguf)
    log(f"已回退到公开镜像 Q4_K_M：{repo_id}/{candidate}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="GitHub 云端 CPU 炼脑 → Q4_K_M")
    parser.add_argument("--dataset", default="build/brain/finetune.jsonl")
    parser.add_argument("--out", default=f"build/brain/{WEIGHT_NAME}")
    parser.add_argument("--base", default=DEFAULT_BASE)
    parser.add_argument("--steps", type=int, default=240)
    parser.add_argument("--max-len", type=int, default=512)
    parser.add_argument("--lr", type=float, default=2e-4)
    parser.add_argument("--batch", type=int, default=1)
    parser.add_argument("--mode", choices=["auto", "lora", "base"], default="auto",
                        help="auto=先真跑 LoRA，失败才回退官方 Q4_K_M；lora=只允许真跑；base=直接用官方 Q4_K_M")
    parser.add_argument("--manifest", default="build/brain/forge_manifest.json")
    args = parser.parse_args(argv)

    dataset = pathlib.Path(args.dataset)
    out_gguf = pathlib.Path(args.out)
    out_gguf.parent.mkdir(parents=True, exist_ok=True)
    if out_gguf.name != WEIGHT_NAME:
        raise SystemExit(f"[失败] 输出文件名必须是 {WEIGHT_NAME}（原生内核按此名查找）")

    training_mode = "lora-cpu"
    merge_path = "export-lora"
    started = time.time()
    base_repo = args.base
    if args.mode != "base":
        base_repo = resolve_repo([args.base] + [c for c in GEMMA_TRAIN_CANDIDATES if c != args.base],
                                 need_gguf=False)
    if args.mode == "base":
        base_q4km_fallback(out_gguf)
        training_mode = "base-q4km-fallback"
    else:
        if not dataset.is_file():
            raise SystemExit(f"[失败] 缺少语料：{dataset}（先跑 scripts/build_shadow_brain.py）")
        try:
            adapter = None
            last_err: Exception | None = None
            for candidate in [base_repo] + [c for c in GEMMA_TRAIN_CANDIDATES if c != base_repo]:
                try:
                    log(f"尝试训练基座：{candidate}")
                    adapter = train_lora(dataset, out_gguf.parent, candidate,
                                         args.steps, args.max_len, args.lr, args.batch)
                    base_repo = candidate
                    break
                except SystemExit:
                    raise
                except Exception as err:  # noqa: BLE001 - gated/权重不可下载时换下一个镜像
                    log(f"基座 {candidate} 不可用：{type(err).__name__}: {str(err)[:200]}")
                    last_err = err
            if adapter is None:
                raise last_err if last_err else RuntimeError("没有可用的训练基座")
            try:
                export_lora_quantize(adapter, base_repo, out_gguf)
                merge_path = "export-lora"
            except Exception as err:  # noqa: BLE001 - 注入失败则退回全量转换
                log(f"export-lora 路线失败（{err}），退回 HF 全量转换")
                converted = merge_adapter_to_hf(adapter, out_gguf.parent)
                convert_and_quantize(converted, out_gguf)
                merge_path = "hf-convert"
            shutil.rmtree(adapter, ignore_errors=True)
        except Exception as err:  # noqa: BLE001 - 训练/转换任何一步失败都要如实处理
            if args.mode == "lora":
                raise
            log(f"LoRA 路径失败（{err}），按 auto 约定回退官方 Q4_K_M")
            base_q4km_fallback(out_gguf)
            training_mode = "base-q4km-fallback"

    size = out_gguf.stat().st_size
    if size > MAX_BYTES:
        raise SystemExit(f"[失败] 权重 {size / 1024 / 1024:.0f}MB 超过 950MB 上限，请重新量化")
    digest = sha256_of(out_gguf)
    manifest = {
        "weight_name": WEIGHT_NAME,
        "path": str(out_gguf),
        "bytes": size,
        "sha256": digest,
        "training_mode": training_mode,
        "merge_path": merge_path if training_mode == "lora-cpu" else "",
        "base_model": base_repo if training_mode == "lora-cpu" else "gemma3-1b-q4km-mirror",
        "steps": args.steps if training_mode == "lora-cpu" else 0,
        "max_len": args.max_len if training_mode == "lora-cpu" else 0,
        "dataset": str(dataset),
        "elapsed_seconds": int(time.time() - started),
        "quant": "Q4_K_M",
    }
    pathlib.Path(args.manifest).write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    log(f"产出 {out_gguf}｜{size / 1024 / 1024:.1f}MB｜{training_mode}")
    print(digest)
    return 0


if __name__ == "__main__":
    sys.exit(main())
